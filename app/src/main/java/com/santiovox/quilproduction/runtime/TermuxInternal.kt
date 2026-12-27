package com.santiovox.quilproduction.runtime

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Base64
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Linux nativo do Quil: programas Linux comuns rodando sem root e sem nenhum outro app, com o `proot` (compilado das fontes em `native/proot`, no APK como
 * `libquilproot.so`) traduzindo os caminhos e trocando cada `execve` pelo carregador dele — o Android proíbe executar arquivos gravados pelo app, mas deixa
 * mapeá-los. O ambiente de cada app é o Linux do Quil ([LinuxBase], Alpine) ou uma distribuição que ele instalou ([LinuxDistro]); os nomes `termux` ficam
 * na ponte e nas pastas por compatibilidade. Quem instalou o ambiente do Termux até a 4.12 (`usr`, `home`, `cache` e `raiz` em `files/termux/apps/<id>/`,
 * vistos como `/data/data/com.termux/files/...`) continua nele até passar para o novo: este arquivo ainda sabe rodá-lo, mas não instala outro.
 *
 * Roda na identidade do Quil (não num processo isolado: ele não alcançaria arquivo nenhum). O proot NÃO é fronteira de
 * segurança: por isso a permissão `termux` precisa estar em Permitir e o usuário confirma o risco na primeira vez. O
 * filtro seccomp ([NativeSpawn.HARDEN] e, sem a permissão de internet, [NativeSpawn.NO_INET]) é aplicado pelo kernel.
 *
 * Código do Quil que mexe nessas pastas NUNCA segue links simbólicos (os programas podem criar qualquer link): leitura e
 * escrita de arquivos do app passam por programas dentro do proot, e a remoção usa [deleteTree].
 */
object TermuxInternal {
    const val GUEST_PREFIX = "/data/data/com.termux/files/usr"
    const val GUEST_HOME = "/data/data/com.termux/files/home"
    const val GUEST_CACHE = "/data/data/com.termux/cache"
    const val PROOT_VERSION = "5.1.107.105"
    const val KIND = "termux-internal"
    private const val PROOT = "libquilproot.so"
    private const val LOADER = "libquilprootloader.so"
    private const val LOADER32 = "libquilprootloader32.so"
    private const val PREFS = "termux_interno"
    private const val MAX_RUNNING_PER_APP = 12
    private const val MAX_SERVICES_PER_APP = 8
    /** Processos e tarefas ao mesmo tempo num programa (com os filhos): passou disso, o proot o encerra. O Wine e o Java ficam bem abaixo. */
    private const val MAX_TASKS = 1000
    const val MAX_OUTPUT = 16 * 1024 * 1024
    private const val MAX_STDIN = 32 * 1024 * 1024
    private val ENV_NAME = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")
    private val RESERVED_ENV = setOf("LD_LIBRARY_PATH", "PROOT_LOADER", "PROOT_LOADER_32", "PROOT_TMP_DIR", "PROOT_NO_SECCOMP", "PROOT_MAX_TASKS")
    private val SERVICE_NAME = Regex("[A-Za-z0-9_-]{1,40}")
    // /dev/full e a pasta /linkerconfig não são legíveis por apps (medido no Android 17: o proot recusa a montagem);
    // do /linkerconfig basta o arquivo que o linker lê, como no termux-chroot.
    private val DEV_NODES = listOf("null", "zero", "random", "urandom", "tty", "ptmx", "ashmem")
    internal val SYSTEM_DIRS = listOf("/system", "/apex", "/vendor", "/product", "/system_ext", "/odm")
    private val SYSTEM_FILES = listOf("/linkerconfig/ld.config.txt", "/property_contexts", "/plat_property_contexts", "/nonplat_property_contexts")

    /**
     * Kernel anterior ao 4.8 (Android 8/9 de vários aparelhos; o emulador Android 8 usa 3.18): a ordem entre seccomp e
     * ptrace era outra e a aceleração por seccomp do proot quebra (medido: assertion "IS_IN_SYSENTER").
     */
    val oldKernel: Boolean by lazy {
        val v = Regex("^(\\d+)\\.(\\d+)").find(System.getProperty("os.version").orEmpty())
        val major = v?.groupValues?.get(1)?.toIntOrNull() ?: 99
        val minor = v?.groupValues?.get(2)?.toIntOrNull() ?: 0
        major < 4 || (major == 4 && minor < 8)
    }

    /** Só para diagnóstico em teste (medir o proot sem o filtro). Nunca definido pelo app. */
    @androidx.annotation.VisibleForTesting
    @Volatile
    var flagsOverride: Int? = null

    private val running = ConcurrentHashMap<String, AtomicInteger>()

    /** [distro]: a raiz em que os programas rodam ([LinuxBase] ou uma [LinuxDistro]); null = o ambiente do Termux que uma versão até a 4.12 instalou. */
    class Paths(val base: File, val distro: LinuxDistro.Tree? = null) {
        val usr = File(base, "usr")
        val home = if (distro == null) File(base, "home") else LinuxBase.home(base)
        val cache = File(base, "cache")
        val root = File(base, "raiz")
        /** Pasta curta para os sockets: o caminho de um socket cabe em 107 letras, e a raiz falsa sozinha já passa disso. */
        val short = shortDir(base, distro?.name ?: "")
        val tmp = File(short, "p")
        /** Pastas do app a mais, por pedido ({appFiles: true}): os arquivos do pacote em /app e os do Quil.fs em /dados. */
        var binds: List<Pair<File, String>> = emptyList()
        /** O próprio Quil instalando ou atualizando um motor comum ([LinuxDistro.prepareEngine]): só então a raiz comum aceita gravação. */
        var maintain = false
        /** Fora das pastas que os programas enxergam: eles não conseguem forjar "instalado". */
        val marker = File(base, "bootstrap.json")
    }

    /** `<dados do Quil>/q/xxxxxx`: X11, Wine, PostgreSQL, tmux e D-Bus criam sockets em /tmp e /run, que ficam aqui. */
    private fun shortDir(base: File, distro: String): File {
        val h = java.security.MessageDigest.getInstance("SHA-256").digest("${base.name}/$distro".toByteArray())
        val name = java.math.BigInteger(1, h.copyOf(5)).toString(36).padStart(6, '0').takeLast(6)
        val data = base.parentFile!!.parentFile!!.parentFile!!.parentFile!! // files/termux/apps/<id>
        // /data/data é a mesma pasta de /data/user/0, com duas letras a menos
        val root = File("/data/data/${data.name}").takeIf { data.path.startsWith("/data/user/0/") && it.canWrite() } ?: data
        return File(root, "q/$name")
    }

    /** Cria a pasta curta e anota de quem ela é, para a limpeza achar as que ficaram sem dono. */
    internal fun prepareShort(p: Paths) {
        if (!File(p.short, "dono").isFile) { p.tmp.mkdirs(); File(p.short, "dono").writeText((p.distro?.takeIf { !it.shared }?.dir ?: p.base).path) } else p.tmp.mkdirs()
    }

    fun libDir(c: Context) = File(c.applicationInfo.nativeLibraryDir)

    /** Os arquivos desta arquitetura vieram no APK? */
    fun available(c: Context): Boolean = listOf(PROOT, LOADER).all { File(libDir(c), it).isFile } && LinuxBase.available(c)

    fun paths(c: Context, appId: String, distro: String? = null): Paths {
        require(VirtualHost.isValidId(appId)) { "id de app inválido" }
        val base = File(c.filesDir, "termux/apps/$appId")
        return Paths(base, distro?.let { LinuxDistro.Tree(base, it) })
    }

    internal fun prootPath(c: Context) = File(libDir(c), PROOT).path

    /** O ambiente que vale para o app: o Linux do Quil, ou o do Termux que ele ainda não deixou. */
    fun current(c: Context, appId: String): Paths = paths(c, appId).let { if (LinuxBase.usesOld(it.base)) it else paths(c, appId, LinuxBase.NAME) }

    fun installed(c: Context, appId: String): Boolean = current(c, appId).let { it.distro?.installed ?: true }

    fun status(c: Context, appId: String): JSONObject {
        val p = current(c, appId); val old = p.distro == null
        val info = runCatching { JSONObject((p.distro?.marker ?: p.marker).readText()) }.getOrNull()
        return JSONObject()
            .put("available", available(c))
            .put("barrier", if (NativeSpawn.walled) "kernel" else "none") // V5 AD-24: quem impede o programa de ler os outros apps
            .put("installed", installed(c, appId))
            .put("environment", if (old) "termux" else "quil")
            .put("packages", if (old) "dpkg" else "apk")
            .put("libc", if (old) "bionic" else "musl")
            .put("canMigrate", old).put("oldKept", !old && LinuxBase.hasOld(p.base))
            .put("bootstrap", LinuxBase.version(c))
            .put("installedBootstrap", info?.let { it.optString("base").ifEmpty { it.optString("bootstrap") } } ?: JSONObject.NULL)
            .put("proot", PROOT_VERSION)
            .put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "?")
            .put("consent", hasConsent(c, appId))
            .put("trustedMode", TrustedMode.enabled(c))
            .put("everyRun", TrustedMode.everyRun(c, appId))
            .put("engine", "Quil Native Linux Engine")
            .put("running", ProcessRegistry.list(appId).count { it.kind == KIND })
            .put("prefix", if (old) GUEST_PREFIX else "/usr")
            .put("home", if (old) GUEST_HOME else LinuxDistro.HOME)
    }

    // ------------------------------------------------------------------ consentimento forte

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun hasConsent(c: Context, appId: String) = prefs(c).contains("consent:$appId")
    private fun clearConsent(c: Context, appId: String) = prefs(c).edit().remove("consent:$appId").apply()

    /**
     * Exige `termux` em Permitir (a decisão salva, não "só desta vez") e a confirmação do risco na primeira vez. Chame
     * depois da porta de permissão normal do método (BridgeMethod(QuilPermission.TERMUX)).
     */
    suspend fun ensureAllowed(ctx: BridgeContext) {
        val c = ctx.services.context
        if (!available(c)) throw BridgeException("unsupported", "O Linux nativo do Quil não veio para este processador (${Build.SUPPORTED_ABIS.firstOrNull()})")
        // V5 §09: sem o modo de código confiável ligado pelo usuário em Ajustes, nada roda com a identidade do Quil.
        if (!TrustedMode.enabled(c)) {
            throw BridgeException(
                "trusted_mode_off",
                "O Linux nativo roda com a identidade do Quil e só existe com o Modo de código " +
                    "confiável ligado em Ajustes. Sem ele, use a máquina virtual (backend 'linux') ou os motores isolados de Python e Node.",
            )
        }
        if (ctx.gate.saved(QuilPermission.TERMUX) != PermState.ALLOW) {
            throw BridgeException(
                "termux_internal_needs_allow",
                "O Linux nativo roda com a identidade do Quil: só funciona com a permissão \"${QuilPermission.TERMUX.title}\" em " +
                    "Permitir (não vale \"só desta vez\"). Mude em Detalhes do app > Permissões.",
            )
        }
        if (hasConsent(c, ctx.app.id)) {
            if (!TrustedMode.everyRun(c, ctx.app.id)) return
            val again = ctx.services.host.confirm(
                "Código confiável",
                "«${ctx.app.name}» vai rodar um programa no Linux do Quil. ${NativeWall.inWords} " +
                    "Você pediu para confirmar a cada execução.",
                "Rodar agora",
            )
            if (!again) throw BridgeException("cancelled", "O usuário não confirmou esta execução")
            ctx.audit("termux", "execução confirmada (código confiável, a cada vez)")
            return
        }
        val net = ctx.gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW
        val ok = ctx.services.host.confirm(
            "Código confiável: Linux nativo",
            "«${ctx.app.name}» quer usar o Linux nativo do Quil: um shell, um compilador e os programas dos repositórios do Quil e " +
                "da Alpine, rodando neste aparelho.\n\n" +
                (if (NativeSpawn.walled) "• O Android deste aparelho só deixa os programas abrirem os arquivos deste app: os dos outros apps e os do Quil " +
                    "ficam bloqueados pelo próprio sistema.\n"
                else "• Os programas rodam com a identidade do próprio Quil Production, não num processo isolado. O Quil esconde " +
                    "deles as pastas do Quil e dos outros apps, mas neste aparelho essa barreira não é uma proteção de segurança (ela " +
                    "exige Linux 5.19 ou mais novo): um programa mal-intencionado pode contorná-la, ler os dados de todos os apps do " +
                    "Quil e usar as permissões do Android dadas ao Quil.\n") +
                (if (net) "• Com a permissão Internet deste app, os programas alcançam a internet, a sua rede local e serviços " +
                    "deste aparelho, e podem abrir servidores.\n"
                else "• Sem a permissão Internet deste app, os programas ficam sem rede (o Quil corta no próprio sistema).\n") +
                "• Este app terá um Linux só dele (cerca de 70 MB, mais os pacotes que instalar).\n\n" +
                "Só permita para apps em que você confia totalmente.",
            "Permitir o Linux nativo",
        )
        if (!ok) throw BridgeException("cancelled", "O usuário não permitiu o Linux nativo")
        prefs(c).edit().putLong("consent:${ctx.app.id}", System.currentTimeMillis()).apply()
        ctx.audit("termux", "Linux nativo permitido (confirmação do risco)")
    }

    // ------------------------------------------------------------------ instalação

    /** O ambiente do app, pronto para rodar. */
    suspend fun ensureInstalled(c: Context, appId: String): Paths {
        val p = current(c, appId)
        return if (p.distro == null) p else LinuxBase.ensure(c, appId)
    }

    /** Caminho relativo seguro dentro de [root] (sem "..", sem absoluto), ou null. */
    internal fun safeChild(root: File, name: String): File? {
        val n = name.removePrefix("./")
        if (n.isEmpty() || n.startsWith("/") || n.contains('\\') || n.contains('\u0000')) return null
        if (n.split('/').any { it == ".." }) return null
        return File(root, n)
    }

    /** Apaga sem seguir links simbólicos ([wipe]). */
    fun deleteTree(f: File) { f.wipe() }

    /** Tamanho em disco sem seguir links. */
    fun sizeBytes(f: File): Long {
        var total = 0L
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return 0
        Files.walkFileTree(f.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) total += attrs.size()
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
        })
        return total
    }

    // ------------------------------------------------------------------ montagem do comando

    class Cmd(val path: String, val argv: Array<String>, val envp: Array<String>, val cwd: String, val flags: Int, /** Tudo o que o kernel deixa o programa alcançar; null = este aparelho não tem a barreira. */ val dirs: Array<String>?, private val wall: String = "") {
        private inline fun begin(crossinline f: (Int) -> Int): Int = if (dirs == null) f(-1) else NativeWall.start(wall, dirs) { f(it) }
        fun start(fds: IntArray): Int = begin { NativeSpawn.spawnFiltered(path, argv, envp, fds, cwd, flags, it) }
        fun startPty(rows: Int, cols: Int, out: IntArray): Int = begin { NativeSpawn.spawnPty(path, argv, envp, cwd, flags, it, rows, cols, out) }
    }

    /** Pontos de montagem precisam existir na raiz falsa (o Quil cria; nada aqui segue link). */
    private fun placeholder(root: File, guest: String, dir: Boolean) {
        val f = File(root, guest.trimStart('/'))
        if (Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        f.parentFile?.mkdirs()
        if (dir) f.mkdirs() else runCatching { f.createNewFile() }
    }

    /**
     * Atalho na raiz falsa (`/usr`, `/bin`, `/lib`...) como LINK para o caminho do Termux, nunca como montagem: com duas
     * montagens da mesma pasta, o proot devolve ao programa o caminho curto (`/lib/libz.so`) e o linker do Android, que
     * põe tudo em /data no namespace isolado "system" do ld.config.txt, recusa bibliotecas fora de /data — medido: os
     * programas fora de `bin/` (git-remote-https, ~/a.out) não achavam bibliotecas que estavam lá.
     * Troca a pasta vazia que a 4.5.0 (55) criava como ponto de montagem (nada aqui segue link).
     */
    private fun alias(root: File, name: String, target: String) {
        val l = File(root, name).toPath()
        repeat(2) {
            if (Files.isSymbolicLink(l)) {
                if (runCatching { Files.readSymbolicLink(l).toString() }.getOrNull() == target) return
                runCatching { Files.delete(l) }
            } else if (Files.exists(l, LinkOption.NOFOLLOW_LINKS)) {
                deleteTree(l.toFile())
            }
            if (runCatching { Os.symlink(target, l.toString()) }.isSuccess) return
        }
    }

    /** Variáveis só do proot: o programa não as recebe (e um proot dentro do Termux interno, como o proot-distro, funciona). */
    private val PROOT_ONLY_ENV = listOf("LD_LIBRARY_PATH", "PROOT_LOADER", "PROOT_LOADER_32", "PROOT_TMP_DIR", "PROOT_NO_SECCOMP", "PROOT_MAX_TASKS")

    private fun bootId(): String? = runCatching { File("/proc/sys/kernel/random/boot_id").readText().trim() }.getOrNull()

    internal fun command(
        c: Context, p: Paths, program: List<String>, cwd: String, env: Map<String, String>, network: Boolean, tty: Boolean,
    ): Cmd {
        val lib = libDir(c).path
        // o env do sistema leria "a=b" como variável, não como o programa
        if (program.firstOrNull()?.contains('=') != false) throw BridgeException("bad_args", "Nome de programa vazio ou com '=' não é aceito")
        if (p.distro != null) return LinuxDistro.command(c, p, program, cwd, env, network, tty)
        val args = ArrayList<String>()
        args += "$lib/$PROOT"
        args += "--kill-on-exit"
        args += "-r"; args += p.root.path
        fun bind(host: String, guest: String = host, dir: Boolean = File(host).isDirectory) {
            placeholder(p.root, guest, dir)
            args += "-b"; args += if (host == guest) host else "$host:$guest"
        }
        // Só isDirectory: /apex não é listável por apps (canRead() = false), mas atravessável — e o /system/bin/linker64
        // é um link para dentro dele (Android 10+).
        for (d in SYSTEM_DIRS) if (File(d).isDirectory) bind(d, dir = true)
        for (f in SYSTEM_FILES) if (File(f).isFile && File(f).canRead()) bind(f, dir = false)
        bind("/proc", dir = true)
        bind("/sys", dir = true)
        val dev = DEV_NODES + listOfNotNull(bootId()?.let { "ashmem$it" })
        for (n in dev) if (File("/dev/$n").let { it.exists() && it.canRead() }) bind("/dev/$n", dir = false)
        if (File("/dev/pts").isDirectory) bind("/dev/pts", dir = true)
        if (File("/dev/__properties__").exists()) bind("/dev/__properties__")
        // /dev/fd, stdin... como links na raiz falsa (o proot resolve /proc/self para o programa que pergunta)
        File(p.root, "dev").mkdirs()
        for ((name, target) in listOf("fd" to "/proc/self/fd", "stdin" to "/proc/self/fd/0", "stdout" to "/proc/self/fd/1", "stderr" to "/proc/self/fd/2")) {
            val l = File(p.root, "dev/$name")
            if (!Files.exists(l.toPath(), LinkOption.NOFOLLOW_LINKS)) runCatching { Os.symlink(target, l.path) }
        }
        // DNS e marcação de rede do Android (dnsproxyd, fwmarkd): só com rede — sem eles também não há consulta DNS para
        // vazar dados. A pasta inteira: no Android 8 o app não pode examinar os sockets em si (o proot recusa a montagem
        // de cada um; medido), só conectar. Os sockets continuam protegidos pelo Android como para o próprio Quil.
        if (network && File("/dev/socket").isDirectory) bind("/dev/socket", dir = true)
        bind(p.usr.path, GUEST_PREFIX, dir = true)
        bind(p.home.path, GUEST_HOME, dir = true)
        bind(p.cache.path, GUEST_CACHE, dir = true)
        // `#!/usr/bin/env python`, `/bin/sh`, `/tmp`... funcionam sem termux-exec
        alias(p.root, "usr", GUEST_PREFIX)
        for (d in listOf("bin", "etc", "lib", "share", "tmp", "var")) alias(p.root, d, "$GUEST_PREFIX/$d")
        alias(p.root, "home", GUEST_HOME)
        args += "-w"; args += cwd
        // O env do sistema (toybox) tira as variáveis do proot antes do programa: mesmo pid, uma troca de programa a mais.
        args += "/system/bin/env"
        for (k in PROOT_ONLY_ENV) { args += "-u"; args += k }
        args += program

        val e = LinkedHashMap<String, String>()
        for (k in listOf("ANDROID_ROOT", "ANDROID_DATA", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT", "ANDROID_TZDATA_ROOT", "ANDROID_RUNTIME_ROOT")) {
            System.getenv(k)?.let { e[k] = it }
        }
        e["HOME"] = GUEST_HOME
        e["PREFIX"] = GUEST_PREFIX
        e["TMPDIR"] = "$GUEST_PREFIX/tmp"
        e["PATH"] = "$GUEST_PREFIX/bin"
        e["LANG"] = "en_US.UTF-8"
        e["SHELL"] = "$GUEST_PREFIX/bin/bash"
        e["TERMUX_VERSION"] = "0.118.3"
        e["TERMUX_APP_PACKAGE_MANAGER"] = "apt"
        e["TERMUX_MAIN_PACKAGE_FORMAT"] = "debian"
        e["TERMUX_PKG_NO_MIRROR_SELECT"] = "1" // não sonda dezenas de espelhos: fica no oficial do bootstrap
        e["QUIL_TERMUX"] = "internal"
        if (tty) {
            e["TERM"] = "xterm-256color"
            e["COLORTERM"] = "truecolor"
        }
        return finish(c, p, args, e, env, network)
    }

    private const val TASKSET = "/system/bin/taskset"

    /** O fim comum: variáveis do app conferidas, as do proot e o filtro do kernel. */
    internal fun finish(c: Context, p: Paths, args: List<String>, e: MutableMap<String, String>, env: Map<String, String>, network: Boolean): Cmd {
        val lib = libDir(c).path
        prepareShort(p)
        for ((k, v) in env) {
            if (!ENV_NAME.matches(k) || k in RESERVED_ENV || v.contains('\u0000') || v.length > 32_768) {
                throw BridgeException("bad_args", "Variável de ambiente recusada: ${k.take(64)}")
            }
            e[k] = v
        }
        // Para o próprio proot (os programas não enxergam essa pasta do APK: o caminho não existe na raiz falsa).
        e["PROOT_LOADER"] = "$lib/$LOADER"
        if (File(lib, LOADER32).isFile) e["PROOT_LOADER_32"] = "$lib/$LOADER32"
        e["PROOT_TMP_DIR"] = p.tmp.path
        e["PROOT_MAX_TASKS"] = MAX_TASKS.toString()
        if (oldKernel) e["PROOT_NO_SECCOMP"] = "1"
        val flags = flagsOverride ?: (NativeSpawn.HARDEN or (if (network) 0 else NativeSpawn.NO_INET))
        // Perfil de desempenho com limite: os programas (e os filhos deles) só enxergam os núcleos permitidos, e quem pergunta por variável recebe o mesmo número
        val limit = com.santiovox.quilproduction.perf.PerfProfiles.limits(c, p.base.name)
        if (limit != null) {
            for (k in listOf("OMP_NUM_THREADS", "OPENBLAS_NUM_THREADS", "GOMAXPROCS", "RAYON_NUM_THREADS", "UV_THREADPOOL_SIZE", "NUMBER_OF_PROCESSORS")) if (k !in e) e[k] = limit.threads.toString()
            if (File(TASKSET).exists()) {
                val pinned = listOf(TASKSET, java.lang.Long.toHexString(com.santiovox.quilproduction.perf.PerfProfiles.cores(limit, HardwareProfile.coreFrequencies()))) + args
                return Cmd(pinned[0], pinned.toTypedArray(), e.map { "${it.key}=${it.value}" }.toTypedArray(), p.home.path, flags, wall(c, p, args), File(libDir(c), NativeWall.PROGRAM).path)
            }
        }
        return Cmd(args[0], args.toTypedArray(), e.map { "${it.key}=${it.value}" }.toTypedArray(), p.home.path, flags, wall(c, p, args), File(libDir(c), NativeWall.PROGRAM).path)
    }

    /**
     * O que o proot mostra é o que o kernel permite: as pastas montadas para este programa, o ambiente deste app e o sistema (que já é só leitura). Fora
     * disso, nem um programa que contorne o proot abre: os outros apps, os cofres, os bancos do Quil e o /dev/binder (as permissões do Android). O que é
     * de todos os apps (os motores, as ferramentas do Quil) e o pacote do app (/app) são só leitura, ou um app alteraria o que os outros executam.
     */
    internal fun wall(c: Context, p: Paths, args: List<String>): Array<String>? {
        if (!NativeSpawn.walled) return null
        val own = listOfNotNull(p.base.path, p.short.path, p.distro?.own?.path)
        val fixed = SYSTEM_DIRS + listOfNotNull("/linkerconfig", libDir(c).path, p.distro?.takeIf { it.shared && !p.maintain }?.root?.path, p.distro?.takeIf { it.standard }?.let { LinuxBase.tools(c).path }) + p.binds.filter { it.second == "/app" }.map { it.first.path }
        val shown = args.zipWithNext().filter { it.first == "-b" || it.first == "-r" }.map { it.second.substringBefore(':') }
        return ((own + shown + listOf("/proc", "/sys", "/dev/__properties__", "/dev/pts") + DEV_NODES.map { "/dev/$it" }).distinct() - fixed.toSet() + fixed.distinct().map { "-$it" }).toTypedArray()
    }

    /** "python" -> `$PREFIX/bin/python` (se existir) ou `/system/bin/...`; `$PREFIX/` e `~/` viram os caminhos de dentro. */
    fun resolveProgram(p: Paths, command: String): String? {
        val c = command.trim()
        if (c.isEmpty() || c.length > 4096 || c.any { it == '\u0000' || it == '\n' }) throw BridgeException("bad_args", "command inválido")
        if (p.distro != null) return LinuxDistro.program(c) // o env da distribuição procura no PATH dela (e responde 127 se não achar)
        val g = guestPath(c)
        if (g.contains('/')) return g
        if (Files.exists(File(p.usr, "bin/$g").toPath(), LinkOption.NOFOLLOW_LINKS)) return "$GUEST_PREFIX/bin/$g"
        if (File("/system/bin/$g").exists()) return "/system/bin/$g"
        return null
    }

    /** `~`, `~/x`, `$PREFIX/x` e `$HOME/x` nos caminhos de dentro; o resto como veio. */
    fun guestPath(s: String): String = when {
        s == "~" || s == "\$HOME" -> GUEST_HOME
        s.startsWith("~/") -> GUEST_HOME + s.substring(1)
        s.startsWith("\$HOME/") -> GUEST_HOME + s.substring(5)
        s == "\$PREFIX" -> GUEST_PREFIX
        s.startsWith("\$PREFIX/") -> GUEST_PREFIX + s.substring(7)
        else -> s
    }

    fun guestCwd(cwd: String?, p: Paths? = null): String {
        val home = homeOf(p)
        if (cwd.isNullOrBlank()) return home
        if (cwd.length > 4096 || cwd.contains('\u0000')) throw BridgeException("bad_args", "cwd inválido")
        val g = pathIn(p, cwd)
        return if (g.startsWith("/")) g else "$home/$g"
    }

    private fun homeOf(p: Paths?) = if (p?.distro != null) LinuxDistro.HOME else GUEST_HOME
    private fun pathIn(p: Paths?, s: String) = if (p?.distro != null) LinuxDistro.guestPath(s) else guestPath(s)
    /** Um programa básico (cat, sh, tail) no motor pedido: a distribuição pode não ter bash. */
    private fun tool(p: Paths, name: String) = when {
        p.distro == null -> "$GUEST_PREFIX/bin/${if (name == "sh") "bash" else name}"
        name == "sh" -> "/bin/sh"
        else -> name
    }

    // ------------------------------------------------------------------ processos

    /** Um processo iniciado (proot e tudo o que ele rodar, no mesmo grupo). */
    class Proc(val pid: Int, val network: Boolean) {
        val exit = CompletableDeferred<Int>()
        @Volatile var entry: ProcessRegistry.Entry? = null
        private val dead = AtomicBoolean()

        init {
            thread(name = "quil-termux-wait-$pid", isDaemon = true) {
                val code = NativeWall.waitFor(pid)
                dead.set(true)
                entry?.let { ProcessRegistry.remove(it.id) }
                exit.complete(code)
            }
        }

        /** SIGKILL no grupo, só enquanto o processo não foi recolhido (o número pode ser reutilizado depois). */
        fun kill() {
            if (!dead.get()) NativeSpawn.killGroup(pid)
        }

        fun signal(sig: Int): Int = if (dead.get()) -OsConstants.ESRCH else NativeSpawn.signalGroup(pid, sig)

        val alive get() = !dead.get()
    }

    private fun acquire(appId: String): () -> Unit {
        val n = running.getOrPut(appId) { AtomicInteger() }
        if (n.incrementAndGet() > MAX_RUNNING_PER_APP) {
            n.decrementAndGet()
            throw BridgeException("busy", "Programas demais ao mesmo tempo no Linux nativo (máx. $MAX_RUNNING_PER_APP)")
        }
        val released = AtomicBoolean()
        return { if (released.compareAndSet(false, true)) n.decrementAndGet() }
    }

    private fun register(appId: String, proc: Proc, label: String, service: String?) {
        val e = ProcessRegistry.add(appId, KIND, label, proc.pid, proc.network, service) { proc.kill() }
        proc.entry = e
        if (!proc.alive) ProcessRegistry.remove(e.id)
    }

    /** Lê vários descritores (sem bloquear para sempre): para quando todos fecham ou [stop] diz que basta. */
    internal fun pump(fds: List<ParcelFileDescriptor>, onData: (Int, ByteArray, Int) -> Unit, stop: () -> Boolean) {
        val open = BooleanArray(fds.size) { true }
        val buf = ByteArray(256 * 1024)
        while (open.any { it }) {
            val idx = fds.indices.filter { open[it] }
            val polls = idx.map { i -> StructPollfd().apply { fd = fds[i].fileDescriptor; events = OsConstants.POLLIN.toShort() } }.toTypedArray()
            val n = try {
                Os.poll(polls, 250)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EINTR) continue else break
            }
            if (n == 0) {
                if (stop()) break
                continue
            }
            for ((k, i) in idx.withIndex()) {
                if (polls[k].revents.toInt() == 0) continue
                val one = arrayOf(StructPollfd().apply { fd = fds[i].fileDescriptor; events = OsConstants.POLLIN.toShort() })
                var r = 0
                try { // junta o que já chegou: um pedaço grande custa o mesmo que um pequeno para atravessar até a página
                    do { val n1 = Os.read(fds[i].fileDescriptor, buf, r, buf.size - r); if (n1 <= 0) break; r += n1 } while (r < buf.size && Os.poll(one, 0) > 0 && one[0].revents.toInt() and OsConstants.POLLIN != 0)
                } catch (e: ErrnoException) { // EIO no PTY: o último programa fechou o terminal
                    if (r == 0 && (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN)) continue
                }
                if (r <= 0) open[i] = false else onData(i, buf, r)
            }
        }
    }

    private class Capture(private val max: Int) {
        val out = ByteArrayOutputStream()
        var total = 0L
        fun add(b: ByteArray, n: Int) {
            total += n
            val room = max - out.size()
            if (room > 0) out.write(b, 0, minOf(room, n))
        }
    }

    class Result(
        val code: Int, val stdout: ByteArray, val stderr: ByteArray, val stdoutTotal: Long, val stderrTotal: Long,
        val timedOut: Boolean, val ms: Long,
    )

    /** Roda e espera (saídas guardadas até [MAX_OUTPUT] cada). Cancelar a corrotina mata o processo. */
    suspend fun runCapture(
        c: Context, appId: String, program: List<String>, cwd: String, env: Map<String, String>, network: Boolean,
        stdin: ByteArray?, timeoutMs: Long, label: String, maxOutput: Int = MAX_OUTPUT, distro: String? = null, binds: List<Pair<File, String>> = emptyList(),
    ): Result = withContext(Dispatchers.IO) {
        val p = paths(c, appId, distro).also { it.binds = binds }
        val cmd = command(c, p, program, cwd, env, network, tty = false)
        val release = acquire(appId)
        val inP = ParcelFileDescriptor.createPipe()
        val outP = ParcelFileDescriptor.createPipe()
        val errP = ParcelFileDescriptor.createPipe()
        val started = System.currentTimeMillis()
        val pid = try {
            cmd.start(intArrayOf(inP[0].fd, outP[1].fd, errP[1].fd))
        } finally {
            inP[0].close(); outP[1].close(); errP[1].close()
        }
        if (pid < 0) {
            release()
            inP[1].close(); outP[0].close(); errP[0].close()
            throw BridgeException("spawn_failed", "Não foi possível iniciar o proot (erro ${-pid})")
        }
        val proc = Proc(pid, network)
        register(appId, proc, label, null)
        val out = Capture(maxOutput)
        val err = Capture(maxOutput)
        val exitAt = java.util.concurrent.atomic.AtomicLong()
        val writer = thread(name = "quil-termux-in-$pid", isDaemon = true) {
            runCatching { ParcelFileDescriptor.AutoCloseOutputStream(inP[1]).use { o -> if (stdin != null) o.write(stdin) } }
        }
        val reader = thread(name = "quil-termux-out-$pid", isDaemon = true) {
            try {
                pump(listOf(outP[0], errP[0]), { i, b, n -> if (i == 0) out.add(b, n) else err.add(b, n) }) {
                    exitAt.get() > 0 && System.currentTimeMillis() - exitAt.get() > 2_000
                }
            } finally {
                outP[0].close(); errP[0].close()
            }
        }
        var timedOut = false
        try {
            val code = withTimeoutOrNull(timeoutMs) { proc.exit.await() } ?: run {
                timedOut = true
                proc.kill()
                proc.exit.await()
            }
            exitAt.set(System.currentTimeMillis())
            reader.join(5_000)
            writer.join(500)
            Result(code, out.out.toByteArray(), err.out.toByteArray(), out.total, err.total, timedOut, System.currentTimeMillis() - started)
        } catch (e: CancellationException) {
            proc.kill()
            throw e
        } finally {
            if (proc.alive) proc.kill()
            release()
        }
    }

    // ------------------------------------------------------------------ ponte

    /** Liga a rede dos programas? Só com `network.internet` em Permitir (ou pedida agora com {network: true}); {offline: true} desliga. */
    private suspend fun networkFor(ctx: BridgeContext, p: JSONObject): Boolean {
        // {offline: true}: sem rede nesta execução mesmo que o app tenha a permissão (restauração a partir do depósito do app)
        if (p.optBoolean("offline", false)) return false
        if (p.optBoolean("network", false)) NetAccess.need(ctx, QuilPermission.NETWORK_INTERNET)
        return ctx.gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW
    }

    private fun envOf(p: JSONObject): Map<String, String> {
        val o = p.optJSONObject("env") ?: return emptyMap()
        if (o.length() > 64) throw BridgeException("bad_args", "Variáveis de ambiente demais (máx. 64)")
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    private fun stdinOf(p: JSONObject): ByteArray? {
        val b = when {
            p.has("stdinB64") && !p.isNull("stdinB64") -> Base64.decode(p.optString("stdinB64"), Base64.DEFAULT)
            p.has("stdin") && !p.isNull("stdin") -> p.optString("stdin").toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (b != null && b.size > MAX_STDIN) throw BridgeException("too_large", "Entrada maior que 32 MB")
        return b
    }

    private fun argsOf(p: JSONObject): List<String> {
        val a = p.optJSONArray("args") ?: JSONArray()
        val list = (0 until a.length()).map { a.opt(it)?.toString() ?: "" }
        return TermuxProtocol.checkArgs(list)
    }

    /** Onde o pedido roda: a distribuição de {distro: 'ubuntu'} ou o ambiente do Termux. */
    private suspend fun target(ctx: BridgeContext, p: JSONObject): Paths =
        p.optString("distro", "").takeIf { it.isNotEmpty() && !p.isNull("distro") }?.let { LinuxDistro.prepare(ctx, it) }?.also { t ->
            if (p.optBoolean("appFiles")) t.binds = listOf(ctx.services.repo.wwwDir(ctx.app.id) to "/app", ctx.services.repo.dataDir(ctx.app.id).also { it.mkdirs() } to "/dados")
        } ?: prepare(ctx).also { t ->
            if (p.optBoolean("appFiles") && t.distro != null) t.binds = listOf(ctx.services.repo.wwwDir(ctx.app.id) to "/app", ctx.services.repo.dataDir(ctx.app.id).also { it.mkdirs() } to "/dados")
        }

    /** Pronto para rodar: permissão forte, consentimento e o ambiente instalado. */
    suspend fun prepare(ctx: BridgeContext): Paths {
        ensureAllowed(ctx)
        return ensureInstalled(ctx.services.context, ctx.app.id)
    }

    /**
     * Apaga os .deb baixados por `pkg` (cada app tem o próprio Termux interno, então o cache do apt só ocupa espaço).
     * Melhor esforço: devolve os bytes liberados, ou 0.
     */
    suspend fun cleanPackageCache(ctx: BridgeContext): Long {
        val paths = prepare(ctx)
        if (paths.distro != null) return 0 // o apk não guarda o que baixa
        val program = resolveProgram(paths, "apt-get") ?: return 0
        val before = runCatching { sizeBytes(paths.cache) }.getOrDefault(0)
        runCatching {
            runCapture(ctx.services.context, ctx.app.id, listOf(program, "clean"), GUEST_HOME, emptyMap(), false, null, 120_000, "apt-get clean")
        }
        return (before - runCatching { sizeBytes(paths.cache) }.getOrDefault(before)).coerceAtLeast(0)
    }

    /** `Quil.termux.run` com o Termux interno (mesmo formato do Termux externo, sem o corte de ~51 mil caracteres). */
    suspend fun run(ctx: BridgeContext, p: JSONObject): JSONObject {
        val paths = target(ctx, p)
        val command = p.optString("command", "")
        val args = argsOf(p)
        val program = resolveProgram(paths, command)
            ?: return JSONObject().put("ok", false).put("exitCode", 127).put("stdout", "")
                .put("stderr", "${command.take(200)}: comando não encontrado no Linux do app (instale com Quil.packages.install)\n")
                .put("truncated", false).put("timedOut", false).put("backend", "internal")
        return runJson(ctx, paths, listOf(program) + args, p, "${command.take(80)} ${args.joinToString(" ").take(120)}")
    }

    /** Roda um TermuxSpec (scripts de pacotes do Termux externo, reaproveitados como estão). */
    suspend fun runSpec(ctx: BridgeContext, spec: TermuxSpec, timeoutMs: Long, forceNetwork: Boolean): JSONObject {
        val paths = prepare(ctx)
        val program = resolveProgram(paths, spec.path) ?: throw BridgeException("not_found", "Programa ausente no Linux do app: ${spec.path}")
        val p = JSONObject().put("timeout", timeoutMs).put("cwd", spec.workdir ?: JSONObject.NULL)
        if (forceNetwork) p.put("network", true)
        spec.stdin?.let { p.put("stdin", it) }
        return runJson(ctx, paths, listOf(program) + spec.args, p, spec.label ?: spec.path)
    }

    private suspend fun runJson(ctx: BridgeContext, paths: Paths, program: List<String>, p: JSONObject, label: String): JSONObject {
        val network = networkFor(ctx, p)
        val timeout = p.optLong("timeout", 60_000).coerceIn(1_000, 6 * 3_600_000L)
        val binary = p.optBoolean("binary", false)
        val where = paths.distro?.name; val asked = paths.distro?.takeIf { !it.standard }?.name
        ctx.audit("termux", "${asked ?: "Linux nativo"}: ${label.take(200)}")
        val r = runCapture(
            ctx.services.context, ctx.app.id, program, guestCwd(p.optString("cwd", "").takeIf { !p.isNull("cwd") }, paths), envOf(p), network,
            stdinOf(p), timeout, asked?.let { "[$it] $label" } ?: label, distro = where, binds = paths.binds,
        )
        val truncated = r.stdoutTotal > r.stdout.size || r.stderrTotal > r.stderr.size
        return JSONObject()
            .put("ok", r.code == 0 && !r.timedOut)
            .put("exitCode", r.code)
            .put("timedOut", r.timedOut)
            .put("truncated", truncated)
            .put("stdoutLength", r.stdoutTotal)
            .put("stderrLength", r.stderrTotal)
            .put("ms", r.ms)
            .put("network", network)
            .put("backend", "internal")
            .apply {
                if (asked != null) put("distro", asked)
                if (binary) {
                    put("stdoutB64", Base64.encodeToString(r.stdout, Base64.NO_WRAP))
                    put("stderrB64", Base64.encodeToString(r.stderr, Base64.NO_WRAP))
                } else {
                    put("stdout", String(r.stdout, Charsets.UTF_8))
                    put("stderr", String(r.stderr, Charsets.UTF_8))
                }
            }
    }

    /** Processo com saída em fluxo, entrada e sinais; com {pty: true}, num terminal real. */
    private class TermuxStream(
        val proc: Proc,
        private val input: ParcelFileDescriptor?,
        val master: ParcelFileDescriptor?,
        private val release: () -> Unit,
    ) : Closeable {
        private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "quil-termux-w-${proc.pid}").apply { isDaemon = true } }
        private val out = (master ?: input)?.let { ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(it.fileDescriptor)) }
        private val closed = AtomicBoolean()

        fun write(data: ByteArray?, eof: Boolean) {
            if (closed.get()) throw BridgeException("bad_handle", "O programa já terminou")
            writer.execute {
                runCatching {
                    if (data != null && data.isNotEmpty()) { out?.write(data); out?.flush() }
                    if (eof && master == null) { out?.close(); input?.close() }
                }
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            proc.kill()
            writer.shutdown()
            runCatching { out?.close() }
            runCatching { input?.close() }
            runCatching { master?.close() }
            release()
        }
    }

    private fun spawnStream(ctx: BridgeContext, paths: Paths, program: List<String>, p: JSONObject, network: Boolean, label: String): JSONObject {
        val c = ctx.services.context
        val pty = p.optBoolean("pty", false)
        val rows = p.optInt("rows", 24).coerceIn(2, 500)
        val cols = p.optInt("cols", 80).coerceIn(2, 1000)
        // V5 AD-12: {gpu: true} liga o servidor gráfico do app; sem ele o programa roda no processador e a resposta diz por quê
        var gpuWhy = ""
        val gpu = if (p.optBoolean("gpu") && paths.distro != null) LinuxGpu.lease(c, paths) { gpuWhy = it } else null
        val cmd: Cmd; val free: () -> Unit
        try {
            cmd = command(c, paths, program, guestCwd(p.optString("cwd", "").takeIf { !p.isNull("cwd") }, paths), gpu?.env.orEmpty() + envOf(p), network, tty = pty)
            free = acquire(ctx.app.id)
        } catch (e: Throwable) { gpu?.close(); throw e }
        val release = { free(); gpu?.close(); Unit }
        val sid = ctx.streams.newId("tx")
        val hub = ctx.streams
        val proc: Proc
        val stream: TermuxStream
        val readFds: List<ParcelFileDescriptor>
        try {
            if (pty) {
                val m = IntArray(1)
                val pid = cmd.startPty(rows, cols, m)
                if (pid < 0) throw BridgeException("spawn_failed", "Não foi possível abrir o terminal (erro ${-pid})")
                val master = ParcelFileDescriptor.adoptFd(m[0])
                proc = Proc(pid, network)
                stream = TermuxStream(proc, null, master, release)
                readFds = listOf(ParcelFileDescriptor.dup(master.fileDescriptor))
            } else {
                val inP = ParcelFileDescriptor.createPipe()
                val outP = ParcelFileDescriptor.createPipe()
                val errP = ParcelFileDescriptor.createPipe()
                val pid = try {
                    cmd.start(intArrayOf(inP[0].fd, outP[1].fd, errP[1].fd))
                } finally {
                    inP[0].close(); outP[1].close(); errP[1].close()
                }
                if (pid < 0) {
                    inP[1].close(); outP[0].close(); errP[0].close()
                    throw BridgeException("spawn_failed", "Não foi possível iniciar o proot (erro ${-pid})")
                }
                proc = Proc(pid, network)
                stream = TermuxStream(proc, inP[1], null, release)
                readFds = listOf(outP[0], errP[0])
            }
        } catch (e: Throwable) {
            release()
            throw e
        }
        register(ctx.app.id, proc, label, null)
        // Com rede, revogar a internet também encerra: o filtro do sistema não pode ser religado num processo que já roda.
        if (network) hub.registerOrClose(sid, stream, QuilPermission.TERMUX, QuilPermission.NETWORK_INTERNET)
        else hub.registerOrClose(sid, stream, QuilPermission.TERMUX)
        stdinOf(p)?.let { stream.write(it, eof = p.optBoolean("eof", false)) }
        val timeout = p.optLong("timeout", 6 * 3_600_000L).coerceIn(500, 24 * 3_600_000L)
        val exitAt = java.util.concurrent.atomic.AtomicLong()
        thread(name = "quil-termux-pump-${proc.pid}", isDaemon = true) {
            try {
                pump(readFds, { i, b, n ->
                    hub.emitBytes(sid, "termux.out", JSONObject().put("stream", i + 1), b, n)
                }) { exitAt.get() > 0 && System.currentTimeMillis() - exitAt.get() > 1_500 }
            } finally {
                readFds.forEach { runCatching { it.close() } }
            }
        }
        thread(name = "quil-termux-exit-${proc.pid}", isDaemon = true) {
            var timedOut = false
            val code = kotlinx.coroutines.runBlocking {
                withTimeoutOrNull(timeout) { proc.exit.await() } ?: run { timedOut = true; proc.kill(); proc.exit.await() }
            }
            exitAt.set(System.currentTimeMillis())
            Thread.sleep(300) // a última saída chega antes do fim
            hub.emit(sid, "termux.exit", JSONObject().put("exitCode", code).put("timedOut", timedOut))
            hub.close(sid)
        }
        ctx.audit("termux", "interno (fluxo${if (pty) ", terminal" else ""}): ${label.take(200)}")
        return JSONObject().put("sid", sid).put("pid", proc.pid).put("network", network).put("backend", "internal").put("gpu", gpu != null).apply { if (gpuWhy.isNotEmpty()) put("gpuReason", gpuWhy) }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // Sem permissão: só descreve (nada é instalado nem executado).
        m["termux.internal.status"] = BridgeMethod { ctx, _ -> status(ctx.services.context, ctx.app.id) }

        m["termux.internal.install"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            val t0 = System.currentTimeMillis()
            val was = installed(ctx.services.context, ctx.app.id)
            prepare(ctx)
            status(ctx.services.context, ctx.app.id).put("alreadyInstalled", was).put("ms", System.currentTimeMillis() - t0)
        }

        // Apaga o usr (e o cache); a pasta pessoal só com {home: true}. Encerra os programas antes.
        m["termux.internal.reset"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val c = ctx.services.context
            val home = p.optBoolean("home", false)
            val ok = ctx.services.host.confirm(
                "Linux nativo",
                "Apagar o Linux nativo de «${ctx.app.name}» (pacotes instalados${if (home) " e TODOS os arquivos da pasta pessoal" else "; a pasta pessoal fica"})?",
                "Apagar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            stopApp(ctx.app.id)
            withContext(Dispatchers.IO) {
                val paths = current(c, ctx.app.id)
                if (paths.distro != null) { paths.distro.marker.delete(); deleteTree(paths.distro.dir); deleteTree(paths.short) }
                else { paths.marker.delete(); deleteTree(paths.usr); deleteTree(paths.cache); deleteTree(paths.root); deleteTree(paths.tmp) }
                if (home) deleteTree(paths.home)
            }
            ctx.audit("termux", "Linux nativo apagado${if (home) " (com a pasta pessoal)" else ""}")
            status(c, ctx.app.id)
        }

        // Do ambiente do Termux (de versões até a 4.12) para o Linux do Quil: copia, confere, reinstala e só então troca.
        m["termux.internal.migrate"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            ensureAllowed(ctx)
            val c = ctx.services.context; val trial = p.optBoolean("dryRun", false)
            val ok = ctx.services.host.confirm("Passar para o Linux do Quil", "Copiar os arquivos do Linux de «${ctx.app.name}» para o ambiente novo do Quil, reinstalar os pacotes e ${if (trial) "só mostrar o resultado" else "passar a usar o novo"}?\n\nO ambiente antigo fica guardado e dá para voltar.", if (trial) "Testar" else "Passar")
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            ctx.audit("termux", if (trial) "teste da passagem para o Linux do Quil" else "passagem para o Linux do Quil")
            LinuxBase.migrate(c, ctx.app.id, networkFor(ctx, p), activate = !trial).json
        }

        m["termux.internal.rollback"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            ensureAllowed(ctx)
            val back = LinuxBase.rollback(ctx.services.context, ctx.app.id)
            if (back) ctx.audit("termux", "voltou ao ambiente antigo do Linux")
            status(ctx.services.context, ctx.app.id).put("changed", back)
        }

        m["termux.internal.forgetOld"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            ensureAllowed(ctx)
            if (!ctx.services.host.confirm("Apagar o ambiente antigo", "Apagar o ambiente antigo do Linux de «${ctx.app.name}», com os pacotes e a pasta pessoal que ficaram nele? Isto não tem volta; o ambiente novo não muda.", "Apagar")) throw BridgeException("cancelled", "Cancelado pelo usuário")
            val freed = withContext(Dispatchers.IO) { LinuxBase.forget(ctx.services.context, ctx.app.id) }
            ctx.audit("termux", "ambiente antigo do Linux apagado")
            JSONObject().put("freedBytes", freed)
        }

        m["termux.internal.usage"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            val paths = current(ctx.services.context, ctx.app.id)
            withContext(Dispatchers.IO) {
                JSONObject().put("usrBytes", sizeBytes(paths.distro?.root ?: paths.usr)).put("homeBytes", sizeBytes(paths.home)).put("cacheBytes", sizeBytes(paths.cache))
            }
        }

        m["termux.internal.spawn"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val paths = target(ctx, p)
            val network = networkFor(ctx, p)
            // a preparação de um motor comum: o roteiro vem do APK, nunca do app
            p.optJSONObject("engine")?.let { return@BridgeMethod spawnStream(ctx, paths, LinuxDistro.prepareEngine(ctx.services.context, paths, it), JSONObject().put("timeout", 3_600_000).put("gpu", it.optBoolean("video")), network, "[${paths.distro?.name}] preparar o motor") }
            val program: List<String> = if (p.optBoolean("pty", false) && p.optString("command", "").isEmpty()) {
                if (paths.distro != null) listOf("/bin/sh", "-c", "command -v bash >/dev/null && exec bash -l; exec sh -l") else listOf("$GUEST_PREFIX/bin/bash", "-l")
            } else {
                val command = p.optString("command", "")
                val prog = resolveProgram(paths, command) ?: throw BridgeException("not_found", "${command.take(200)}: comando não encontrado no Linux do app")
                listOf(prog) + argsOf(p)
            }
            spawnStream(ctx, paths, program, p, network, (paths.distro?.takeIf { !it.standard }?.let { "[${it.name}] " } ?: "") + program.joinToString(" ").take(200))
        }

        m["termux.internal.write"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? TermuxStream ?: throw BridgeException("bad_handle", "Programa não está rodando")
            val data = when {
                p.has("b64") -> Base64.decode(p.optString("b64"), Base64.DEFAULT)
                p.has("text") -> p.optString("text").toByteArray(Charsets.UTF_8)
                else -> null
            }
            if (data != null && data.size > MAX_STDIN) throw BridgeException("too_large", "Entrada maior que 32 MB")
            s.write(data, p.optBoolean("eof", false))
            JSONObject()
        }

        m["termux.internal.resize"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? TermuxStream ?: throw BridgeException("bad_handle", "Terminal não está aberto")
            val master = s.master ?: throw BridgeException("bad_args", "Só processos com pty: true")
            NativeSpawn.setWindowSize(master.fd, p.optInt("rows", 24).coerceIn(2, 500), p.optInt("cols", 80).coerceIn(2, 1000))
            JSONObject()
        }

        // SIGINT (2), SIGTERM (15), SIGKILL (9), SIGHUP (1), SIGQUIT (3), SIGUSR1/2, SIGSTOP/SIGCONT.
        m["termux.internal.signal"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? TermuxStream ?: throw BridgeException("bad_handle", "Programa não está rodando")
            val sig = p.optInt("signal", 15)
            if (sig !in setOf(1, 2, 3, 9, 10, 12, 15, 18, 19)) throw BridgeException("bad_args", "Sinal não aceito")
            JSONObject().put("ok", s.proc.signal(sig) == 0)
        }

        // Arquivos do app no Termux interno: lidos e gravados POR programas dentro do proot (nunca pelo Quil direto).
        m["termux.internal.readFile"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val paths = target(ctx, p)
            val path = pathIn(paths, p.optString("path", "")).also { if (it.isBlank()) throw BridgeException("bad_args", "path") }
            val max = p.optInt("maxBytes", 8 * 1024 * 1024).coerceIn(1, MAX_OUTPUT)
            val r = runCapture(
                ctx.services.context, ctx.app.id, listOf(tool(paths, "cat"), "--", path), homeOf(paths), emptyMap(), false, null, 120_000,
                "ler ${path.take(120)}", maxOutput = max + 1, distro = paths.distro?.name,
            )
            if (r.code != 0) throw BridgeException("not_found", String(r.stderr, Charsets.UTF_8).trim().take(300).ifEmpty { "Não foi possível ler $path" })
            if (r.stdoutTotal > max) throw BridgeException("too_large", "Arquivo maior que $max bytes")
            JSONObject().put("b64", Base64.encodeToString(r.stdout, Base64.NO_WRAP)).put("size", r.stdout.size)
        }

        m["termux.internal.writeFile"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val paths = target(ctx, p)
            val path = pathIn(paths, p.optString("path", "")).also { if (it.isBlank()) throw BridgeException("bad_args", "path") }
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > MAX_STDIN) throw BridgeException("too_large", "Arquivo maior que 32 MB")
            val append = p.optBoolean("append", false)
            val script = "mkdir -p -- \"\$(dirname -- \"\$1\")\" && cat ${if (append) ">>" else ">"} \"\$1\""
            val r = runCapture(
                ctx.services.context, ctx.app.id, listOf(tool(paths, "sh"), "-c", script, "quil", path), homeOf(paths), emptyMap(), false,
                data, 120_000, "gravar ${path.take(120)}", distro = paths.distro?.name,
            )
            if (r.code != 0) throw BridgeException("io_error", String(r.stderr, Charsets.UTF_8).trim().take(300).ifEmpty { "Não foi possível gravar $path" })
            JSONObject().put("bytes", data.size)
        }

        // Serviços em segundo plano: processos próprios (um `nohup ... &` dentro de um run morreria com --kill-on-exit).
        m["termux.internal.service.start"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val name = p.optString("name", "")
            if (!SERVICE_NAME.matches(name)) throw BridgeException("bad_args", "Nome de serviço: letras, números, _ e - (até 40)")
            val command = p.optString("command", "")
            if (command.isBlank() || command.length > 60_000) throw BridgeException("bad_args", "command")
            val paths = target(ctx, p)
            ProcessRegistry.list(ctx.app.id).firstOrNull { it.kind == KIND && it.service == name }?.let {
                return@BridgeMethod JSONObject().put("name", name).put("state", "running").put("pid", it.pid)
            }
            if (ProcessRegistry.list(ctx.app.id).count { it.kind == KIND && it.service != null } >= MAX_SERVICES_PER_APP) {
                throw BridgeException("busy", "Serviços demais deste app (máx. $MAX_SERVICES_PER_APP)")
            }
            val network = networkFor(ctx, p)
            val script = "D=\"\$HOME/quil/\$1/services\"; mkdir -p \"\$D\"; exec >>\"\$D/\$2.log\" 2>&1 </dev/null; exec ${if (paths.distro != null) "sh" else "bash"} -c \"\$3\""
            val cmd = command(
                ctx.services.context, paths, listOf(tool(paths, "sh"), "-c", script, "quil", ctx.app.id, name, command),
                guestCwd(p.optString("cwd", "").takeIf { !p.isNull("cwd") }, paths), envOf(p), network, tty = false,
            )
            val nul = ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_WRITE)
            val pid = try {
                cmd.start(intArrayOf(nul.fd, nul.fd, nul.fd))
            } finally {
                nul.close()
            }
            if (pid < 0) throw BridgeException("spawn_failed", "Não foi possível iniciar o serviço (erro ${-pid})")
            val proc = Proc(pid, network)
            register(ctx.app.id, proc, "serviço $name: ${command.take(150)}", name)
            ctx.audit("termux", "interno: serviço $name iniciado")
            kotlinx.coroutines.delay(400)
            if (!proc.alive) {
                val log = runCatching { readLog(ctx, name, 40, paths) }.getOrDefault("")
                throw BridgeException("exit_nonzero", "O serviço $name terminou logo ao iniciar: ${log.takeLast(800)}")
            }
            JSONObject().put("name", name).put("state", "started").put("pid", pid).put("network", network)
        }

        m["termux.internal.service.status"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val name = p.optString("name", "")
            val e = ProcessRegistry.list(ctx.app.id).firstOrNull { it.kind == KIND && it.service == name }
            JSONObject().put("name", name).put("running", e != null).put("pid", e?.pid ?: JSONObject.NULL)
        }

        m["termux.internal.service.stop"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val name = p.optString("name", "")
            val list = ProcessRegistry.list(ctx.app.id).filter { it.kind == KIND && it.service == name }
            for (e in list) {
                NativeSpawn.signalGroup(e.pid, OsConstants.SIGTERM)
            }
            if (list.isNotEmpty()) kotlinx.coroutines.delay(500)
            list.forEach { it.kill() }
            JSONObject().put("name", name).put("stopped", true)
        }

        m["termux.internal.service.list"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            JSONObject().put("services", JSONArray(ProcessRegistry.list(ctx.app.id).filter { it.kind == KIND && it.service != null }.map {
                JSONObject().put("name", it.service).put("pid", it.pid).put("startedAt", it.startedAt).put("network", it.network)
            }))
        }

        m["termux.internal.service.logs"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val name = p.optString("name", "")
            if (!SERVICE_NAME.matches(name)) throw BridgeException("bad_args", "Nome de serviço inválido")
            val paths = target(ctx, p)
            JSONObject().put("name", name).put("text", readLog(ctx, name, p.optInt("lines", 200).coerceIn(1, 5000), paths))
        }

        m["termux.internal.processes"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            JSONObject().put("processes", JSONArray(ProcessRegistry.list(ctx.app.id).filter { it.kind == KIND }.map { it.json() }))
        }
    }

    private suspend fun readLog(ctx: BridgeContext, name: String, lines: Int, paths: Paths): String {
        val r = runCapture(
            ctx.services.context, ctx.app.id,
            listOf(tool(paths, "sh"), "-c", "tail -n \"\$3\" \"\$HOME/quil/\$1/services/\$2.log\" 2>/dev/null || true", "quil", ctx.app.id, name, lines.toString()),
            homeOf(paths), emptyMap(), false, null, 30_000, "registro do serviço $name", maxOutput = 2 * 1024 * 1024, distro = paths.distro?.name,
        )
        return String(r.stdout, Charsets.UTF_8)
    }

    // ------------------------------------------------------------------ revogação e remoção

    /** Encerra os programas do app no Termux interno ([onlyNetworked]: só os que rodam com rede). */
    fun stopApp(appId: String, onlyNetworked: Boolean = false): Int =
        ProcessRegistry.killApp(appId) { it.kind == KIND && (!onlyNetworked || it.network) }

    /** `termux` revogada: encerra tudo e esquece a confirmação (voltar a permitir pergunta de novo). */
    fun revoke(c: Context, appId: String) {
        stopApp(appId)
        clearConsent(c, appId)
    }

    /**
     * App removido: encerra, esquece e apaga a árvore inteira (sem seguir links). A árvore vai primeiro para a lixeira
     * (renomear é instantâneo); se o processo morrer no meio da remoção, [purge] termina na próxima abertura do Quil.
     */
    fun removeApp(c: Context, appId: String) {
        stopApp(appId)
        clearConsent(c, appId)
        if (!VirtualHost.isValidId(appId)) return
        val base = paths(c, appId).base
        shorts(c).filter { (_, owner) -> owner == base.path || owner.startsWith(base.path + "/") }.forEach { (d, _) -> runCatching { deleteTree(d) } }
        if (!Files.exists(base.toPath(), LinkOption.NOFOLLOW_LINKS)) return
        val trash = File(c.filesDir, "termux/lixo").apply { mkdirs() }
        val dest = File(trash, "$appId-${System.nanoTime()}")
        val target = if (base.renameTo(dest)) dest else base
        thread(name = "quil-termux-rm", isDaemon = true) { runCatching { deleteTree(target) } }
    }

    private fun shorts(c: Context) = File(c.filesDir.parentFile, "q").listFiles().orEmpty().map { it to (runCatching { File(it, "dono").readText() }.getOrNull() ?: "") }

    /**
     * Na abertura do Quil: apaga árvores de apps que não existem mais (remoções interrompidas) e esvazia a lixeira. Cada pasta
     * é conferida em [exists] na hora e sai do lugar por renomeação (instantânea); a parte demorada, apagar, fica por último.
     */
    suspend fun purge(c: Context, exists: suspend (String) -> Boolean) {
        val trash = File(c.filesDir, "termux/lixo")
        File(c.filesDir, "termux/apps").listFiles()?.forEach { d ->
            if (!exists(d.name)) {
                stopApp(d.name)
                trash.mkdirs()
                if (!d.renameTo(File(trash, "${d.name}-${System.nanoTime()}"))) runCatching { deleteTree(d) }
            }
        }
        trash.listFiles()?.forEach { runCatching { deleteTree(it) } }
        for ((d, owner) in shorts(c)) if (!File(owner).isDirectory) runCatching { deleteTree(d) }
    }
}
