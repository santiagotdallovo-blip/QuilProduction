package com.santiovox.quilproduction.runtime

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.system.Os
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import kotlin.concurrent.thread

/**
 * Distribuições Linux completas (Ubuntu, Debian, Fedora, Alpine, Arch...) dentro do Linux nativo do Quil (V5 M-07): a raiz oficial de cada uma roda com
 * o mesmo proot de [TermuxInternal], com `apt`/`dnf`/`apk`/`pacman` de verdade e programas glibc comuns (rodas manylinux do Python, binários prontos do
 * GitHub), que o ambiente do Termux não aceita.
 *
 * Mesma regra do Linux nativo: roda na identidade do Quil, dentro da barreira do app onde o aparelho a tem ([NativeWall]), só com o Modo de código confiável e a permissão `termux` em Permitir. A imagem
 * vem do servidor oficial por HTTPS e só é aberta se o SHA-256 conferir (fixo no Quil, do índice oficial ou informado pelo app).
 *
 * A extração é feita pelo Quil numa pasta nova, antes de qualquer programa rodar: os links são criados por último e nenhum arquivo é gravado através deles.
 */
object LinuxDistro {
    private const val IMAGES = "https://images.linuxcontainers.org/"
    private const val INDEX = IMAGES + "streams/v1/images.json"
    const val HOME = "/root"
    private val OWN_VAR = listOf("var/lib/xkb", "var/tmp", "var/log")
    /** A pasta pessoal do Linux nativo do app, vista também de dentro de cada distribuição. */
    const val SHARED = "/quil"
    private const val MAX_IMAGE = 4L * 1024 * 1024 * 1024
    private const val MAX_TREE = 16L * 1024 * 1024 * 1024
    private const val MAX_ENTRIES = 1_000_000
    private const val SMALL_LINK = 64L * 1024
    private const val PATH = "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    private val NAME = Regex("[a-z0-9][a-z0-9._-]{0,39}")
    private val PROOT_ONLY = listOf("LD_LIBRARY_PATH", "PROOT_LOADER", "PROOT_LOADER_32", "PROOT_TMP_DIR", "PROOT_NO_SECCOMP", "PROOT_MAX_TASKS")

    private class Image(val id: String, val label: String, val url: String, val sha256: String, val bytes: Long)

    /** Bases mínimas oficiais do Ubuntu, com o resumo fixo aqui; as outras vêm do índice do Linux Containers. */
    private val UBUNTU = mapOf(
        "ubuntu" to Triple("26.04", "26.04.1", mapOf("amd64" to "a496a960472ce474a59590b8987d3a1135d3cbef1991f3b1abe8cacfea8bf85a", "arm64" to "5a1906794ced63a71a8119c3f211ef5f0bbe0a243001b4bbd41fdf80c5b219fd", "armhf" to "a40848e9c4ed72c22bdcb6a7bc9832e1ca8a30e5a3e2a0543dc56ed14e2e38b7")),
        "ubuntu-24.04" to Triple("24.04", "24.04.5", mapOf("amd64" to "e77b6f10c2590cef872b33ee9f635a0e3fd1f57fb074c0e52b5c7f56147a0c86", "arm64" to "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2", "armhf" to "4fcee4d278f1c5232e085a021a85e4c6cef3853557a88d98ff380b5e5d5841bb")),
    )
    private val SHORT = mapOf("debian" to "debian/trixie", "alpine" to "alpine/3.25", "fedora" to "fedora/44", "arch" to "archlinux/current", "archlinux" to "archlinux/current", "kali" to "kali/current", "void" to "voidlinux/current", "opensuse" to "opensuse/tumbleweed")

    val arch: String get() = when (Build.SUPPORTED_ABIS.firstOrNull()) { "arm64-v8a" -> "arm64"; "x86_64" -> "amd64"; "armeabi-v7a" -> "armhf"; else -> "i386" }

    /** Motores do Quil: uma instalação para todos os apps (o Wine com a Debian passa de 1 GB); cada app tem a sua pasta pessoal, /tmp e /run. */
    val ENGINES = mapOf("quil-windows" to "o Windows de 64 bits do Quil (Wine)")

    /** Uma distribuição instalada (ou o lugar dela). */
    class Tree(base: File, val name: String) {
        val shared = name in ENGINES
        /** O ambiente padrão do app ([LinuxBase]), e não uma distribuição pedida por ele. */
        val standard = name == LinuxBase.NAME
        val dir = if (shared) File(base.parentFile!!.parentFile!!, "comum/$name") else if (standard) File(base, "linux") else File(base, "distros/$name")
        val root = File(dir, "raiz")
        /** Nos motores e no ambiente padrão: a pasta pessoal deste app. */
        val home = if (shared) File(base, "casas/$name/pessoal") else if (standard) LinuxBase.home(base) else null
        /** O que é de cada app, fora da raiz. */
        val own = if (shared) File(base, "casas/$name") else dir
        val conf = File(own, "conf")
        /** Fora do que os programas enxergam: eles não forjam "instalada". */
        val marker = File(dir, "distro.json")
        val installed get() = marker.isFile && root.isDirectory
    }

    fun name(s: String): String {
        val n = s.lowercase().replace('/', '-')
        if (!NAME.matches(n) || (n.startsWith("quil-") && n !in ENGINES)) throw BridgeException("bad_args", "Nome de distribuição inválido: use letras minúsculas, números, ponto e hífen")
        return n
    }

    /** As distribuições do app; com [engine], só o motor do Quil de mesmo nome. */
    fun list(c: Context, appId: String, engine: String? = null): JSONArray {
        val base = TermuxInternal.paths(c, appId).base
        return JSONArray((engine?.let { listOf(File(it)) } ?: File(base, "distros").listFiles()?.toList() ?: emptyList()).map { Tree(base, it.name) }.filter { it.installed }.sortedBy { it.name }.map {
            (runCatching { JSONObject(it.marker.readText()) }.getOrNull() ?: JSONObject()).put("name", it.name)
        })
    }

    /** Pronta para rodar: as mesmas portas do Linux nativo, e a distribuição instalada. */
    suspend fun prepare(ctx: BridgeContext, requested: String): TermuxInternal.Paths {
        TermuxInternal.ensureAllowed(ctx)
        val p = TermuxInternal.paths(ctx.services.context, ctx.app.id, name(requested))
        if (!p.distro!!.installed) throw BridgeException("not_found", "A distribuição \"${p.distro.name}\" não está instalada: use Quil.linux.distro('${p.distro.name}')")
        (listOf(p.home, p.cache, p.tmp) + listOfNotNull(p.distro.home)).forEach { it.mkdirs() }
        return p
    }

    // ------------------------------------------------------------------ comando

    /** Servidores DNS da rede atual do Android; os programas glibc os leem de /etc/resolv.conf. */
    private fun resolvers(c: Context): List<String> = runCatching {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        cm.getLinkProperties(cm.activeNetwork)!!.dnsServers.mapNotNull { it.hostAddress }
    }.getOrDefault(emptyList())

    /** O Android esconde estes arquivos dos apps; sem eles, Java, Node e htop falham. Os números são de enfeite, menos o tempo ligado. */
    private fun fakeProc(cpus: Int): Map<String, String> {
        val up = SystemClock.elapsedRealtime() / 1000.0
        val cpu = "1000 0 1000 100000 0 0 0 0 0 0"
        return mapOf(
            "loadavg" to "0.10 0.10 0.10 1/200 1000\n",
            "uptime" to "%.2f %.2f\n".format(java.util.Locale.US, up, up * cpus),
            "version" to "Linux version ${System.getProperty("os.version")} (quil@quil) #1 SMP PREEMPT\n",
            "stat" to "cpu  $cpu\n" + (0 until cpus).joinToString("") { "cpu$it $cpu\n" } + "intr 0\nctxt 0\nbtime ${(System.currentTimeMillis() / 1000 - up).toLong()}\nprocesses 1000\nprocs_running 1\nprocs_blocked 0\nsoftirq 0 0 0 0 0 0 0 0 0 0 0\n",
            "vmstat" to "nr_free_pages 100000\npgpgin 0\npgpgout 0\npswpin 0\npswpout 0\n",
        )
    }

    internal fun command(c: Context, p: TermuxInternal.Paths, program: List<String>, cwd: String, env: Map<String, String>, network: Boolean, tty: Boolean): TermuxInternal.Cmd {
        val t = p.distro!!
        val args = arrayListOf(TermuxInternal.prootPath(c), "--kill-on-exit", "--link2symlink", "--sysvipc", "-0", "-r", t.root.path)
        fun bind(host: String, guest: String = host) { args += "-b"; args += if (host == guest) host else "$host:$guest" }
        bind("/proc"); bind("/sys")
        for (n in listOf("null", "zero", "random", "urandom", "tty", "ptmx")) if (File("/dev/$n").canRead()) bind("/dev/$n")
        if (File("/dev/pts").isDirectory) bind("/dev/pts")
        t.conf.mkdirs()
        fun conf(name: String, text: String, guest: String) {
            val f = File(t.conf, name)
            if (runCatching { f.readText() }.getOrNull() != text) { val n = File(t.conf, "$name.${Thread.currentThread().id}"); n.writeText(text); n.renameTo(f) }
            bind(f.path, guest)
        }
        for ((n, text) in fakeProc(Runtime.getRuntime().availableProcessors())) if (runCatching { FileInputStream("/proc/$n").use { it.read() } }.isFailure) conf("proc-$n", text, "/proc/$n")
        val dns = if (network) resolvers(c).ifEmpty { listOf("1.1.1.1", "8.8.8.8") } else emptyList()
        conf("resolv.conf", "# da rede atual do Android\n" + dns.joinToString("") { "nameserver $it\n" }, "/etc/resolv.conf")
        conf("hosts", "127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n", "/etc/hosts")
        TermuxInternal.prepareShort(p)
        val run = File(p.short, "run"); val tmp = File(p.short, "tmp")
        if (!run.isDirectory) { File(run, "user/0").mkdirs(); File(run, "lock").mkdirs(); Os.chmod(File(run, "user/0").path, 448) }
        if (!tmp.isDirectory) { tmp.mkdirs(); Os.chmod(tmp.path, 1023) }
        bind(run.path, "/run"); bind(tmp.path, "/tmp")
        bind(File(t.own, "shm").apply { mkdirs() }.path, "/dev/shm")
        // A raiz do motor comum é só leitura para os programas; o que os serviços gravam fora de /tmp e /root (o mapa de teclado que o Xvnc compila, por exemplo) é de cada app
        if (t.shared) refreshPieces(c, t.root)
        if (t.shared && !p.maintain) for (d in OWN_VAR) { File(t.root, d).mkdirs(); bind(File(t.own, d.replace('/', '-')).apply { mkdirs() }.path, "/$d") }
        t.home?.let { it.mkdirs(); bind(it.path, HOME) }
        bind(p.home.path, SHARED)
        if (t.standard) bind(LinuxBase.tools(c).path, LinuxBase.TOOLS)
        for ((host, guest) in p.binds) { File(t.root, guest.trim('/')).mkdirs(); bind(host.path, guest) }
        args += "-w"; args += cwd
        // o env da própria distribuição tira as variáveis do proot e acha o programa no PATH
        args += "/usr/bin/env"
        for (k in PROOT_ONLY) { args += "-u"; args += k }
        // LD_PRELOAD vale para o programa, nunca para o proot: por isso entra aqui, e não no ambiente dele
        listOfNotNull(if (t.standard) "${LinuxBase.TOOLS}/lib/quilmem.so" else null, env["LD_PRELOAD"]).takeIf { it.isNotEmpty() }?.let { args += "LD_PRELOAD=" + it.joinToString(":") }
        args += program
        val e = linkedMapOf(
            "HOME" to HOME, "USER" to "root", "LOGNAME" to "root", "SHELL" to "/bin/sh", "PATH" to PATH, "LANG" to "C.UTF-8", "TMPDIR" to "/tmp",
            "TZ" to java.util.TimeZone.getDefault().id, "DEBIAN_FRONTEND" to "noninteractive", "QUIL_LINUX" to t.name,
        )
        if (t.standard) { // os apps feitos para o Termux usam $PREFIX, bash e as ferramentas do Quil (pkg, apt, cc)
            e["PREFIX"] = "/usr"; e["SHELL"] = "/bin/bash"; e["PATH"] = "$PATH:${LinuxBase.TOOLS}/bin"; e["QUIL_TERMUX"] = "internal"
        }
        if (t.shared) e["QUIL_GPU_ID"] = LinuxGpu.driverId
        if (tty) { e["TERM"] = "xterm-256color"; e["COLORTERM"] = "truecolor" }
        return TermuxInternal.finish(c, p, args, e, env - "LD_PRELOAD", network)
    }

    /**
     * V5 AD-24: instala ou atualiza as peças de um motor comum. O programa é o roteiro do próprio Quil (assets), com opções fechadas: o app só diz se precisa
     * do .NET. É a única vez em que a raiz comum aceita gravação; para os programas dos apps ela é só leitura ([TermuxInternal.wall]).
     */
    internal fun prepareEngine(c: Context, p: TermuxInternal.Paths, o: JSONObject): List<String> {
        val t = p.distro?.takeIf { it.shared } ?: throw BridgeException("bad_args", "Só os motores do Quil são preparados assim")
        fun asset(n: String) = c.assets.open("runtimes/windows/linux/$n").use { it.readBytes() }
        File(t.root, "opt/quil").mkdirs(); refreshPieces(c, t.root); p.maintain = true
        // {video: true}: mede a cena de referência em cada caminho gráfico deste aparelho e anota o resultado para todos os programas
        if (o.optBoolean("video")) return listOf("/bin/sh", "-c", String(asset("medir.sh")).replace("\r", ""), "medir", ENGINE_VERSION, if (o.optBoolean("denovo")) "1" else "0")
        return listOf("/bin/sh", "-c", String(asset("preparar.sh")).replace("\r", ""), "preparar", ENGINE_VERSION, if (o.optBoolean("net")) "modelo-net" else "modelo", if (o.optBoolean("bits32")) "1" else "0")
    }
    private val refreshed = mutableSetOf<String>()
    /** As peças do Quil dentro do motor acompanham o app: uma vez por processo, as que mudaram numa atualização são trocadas, sem refazer o Windows. */
    @Synchronized internal fun refreshPieces(c: Context, root: File) {
        val dir = File(root, "opt/quil"); if (!dir.isDirectory || (root.path in refreshed && File(dir, "quilsom").isFile)) return
        fun asset(n: String) = c.assets.open("runtimes/windows/linux/$n").use { it.readBytes() }
        fun put(n: String, b: ByteArray, run: Boolean = false) {
            val f = File(dir, n)
            if (!f.isFile || !f.readBytes().contentEquals(b)) { val x = File(dir, "$n.novo"); x.writeBytes(b); if (!x.renameTo(f)) throw BridgeException("no_space", "Não foi possível atualizar o motor do Windows ($n)") }
            if (run && !f.canExecute()) f.setExecutable(true)
        }
        put("quilexec.so", runCatching { asset("quilexec-$arch.so") }.getOrElse { throw BridgeException("unsupported", "O Windows de 64 bits não existe para este processador ($arch)") })
        put("quilsom", asset("quilsom-$arch"), run = true); put("cena3d.exe", asset("cena3d.exe")); put("ambiente.sh", String(asset("ambiente.sh")).replace("\r", "").toByteArray())
        refreshed += root.path
    }
    /** Muda quando preparar.sh precisa rodar de novo num motor já instalado (igual a VERSAO em assets/runtimes/windows/linux.js). */
    private const val ENGINE_VERSION = "2"

    fun guestPath(s: String): String = when {
        s == "~" || s == "\$HOME" -> HOME
        s.startsWith("~/") -> HOME + s.substring(1)
        s.startsWith("\$HOME/") -> HOME + s.substring(5)
        s == "\$PREFIX" -> "/usr"
        s.startsWith("\$PREFIX/") -> "/usr" + s.substring(7)
        else -> s
    }

    private val OLD_PROGRAM = Regex("""(?:\${'$'}PREFIX|/data/data/com\.termux/files/usr)/s?bin/([^/]+)""")

    /** Um programa: pelo nome, ele é procurado no PATH; `$PREFIX/bin/x` e o caminho do Termux também viram só o nome. */
    fun program(s: String): String = OLD_PROGRAM.matchEntire(s)?.groupValues?.get(1) ?: guestPath(s)

    // ------------------------------------------------------------------ imagem

    private suspend fun index(ctx: BridgeContext): JSONObject {
        val policy = NetAccess.routeFor(ctx, "images.linuxcontainers.org", cleartext = false).policy
        val f = File(ctx.services.context.cacheDir, "linux-imagens.json")
        return withContext(Dispatchers.IO) {
            if (!f.isFile || System.currentTimeMillis() - f.lastModified() > 6 * 3_600_000L) {
                val part = File.createTempFile("linux-imagens", ".part", ctx.services.context.cacheDir)
                try {
                    DownloadFetch.run(ctx.services.http, DownloadRequest(INDEX, emptyMap(), 60_000, false, 32L * 1024 * 1024, false), policy, part, { false }, {}, { _, _ -> })
                    JSONObject(part.readText()).getJSONObject("products")
                    part.renameTo(f)
                } catch (e: Exception) {
                    if (!f.isFile) throw BridgeException((e as? NetException)?.code ?: "network_error", "Não foi possível ler a lista oficial de distribuições: ${e.message?.take(120)}")
                } finally {
                    part.delete(); PartMeta.fileFor(part).delete()
                }
            }
            JSONObject(f.readText()).getJSONObject("products")
        }
    }

    private fun images(products: JSONObject): List<Image> = products.keys().asSequence().mapNotNull { key ->
        val o = products.getJSONObject(key)
        // NixOS não tem /usr/bin/env com `-u` nem /bin/sh nos lugares comuns; BusyBox e OpenWrt não são ambientes de programação
        if (o.optString("arch") != arch || o.optString("variant") != "default" || o.optString("os").lowercase() in setOf("nixos", "busybox", "openwrt")) return@mapNotNull null
        val versions = o.getJSONObject("versions")
        val last = versions.keys().asSequence().maxOrNull() ?: return@mapNotNull null
        val item = versions.getJSONObject(last).getJSONObject("items").optJSONObject("root.tar.xz") ?: return@mapNotNull null
        Image("${o.getString("os").lowercase()}/${o.getString("release").lowercase()}", "${o.getString("os")} ${o.optString("release_title")}", IMAGES + item.getString("path"), item.getString("sha256").lowercase(), item.getLong("size"))
    }.sortedBy { it.id }.toList()

    private suspend fun find(ctx: BridgeContext, p: JSONObject): Image {
        val id = p.optString("id", "").trim().lowercase()
        p.optString("url", "").takeIf { it.isNotEmpty() }?.let { u ->
            val url = u.toHttpUrlOrNull()?.takeIf { it.isHttps } ?: throw BridgeException("bad_url", "A imagem precisa de um endereço https")
            val sha = p.optString("sha256", "").lowercase()
            if (!Regex("[0-9a-f]{64}").matches(sha)) throw BridgeException("bad_args", "Informe o sha256 da imagem (64 caracteres), publicado por quem a fez")
            return Image(id.ifEmpty { "propria" }, "imagem de ${url.host}", u, sha, 0)
        }
        UBUNTU[id]?.let { (series, version, sums) ->
            sums[arch]?.let { return Image(id, "Ubuntu $version", "https://cdimage.ubuntu.com/ubuntu-base/releases/$series/release/ubuntu-base-$version-base-$arch.tar.gz", it, 0) }
        }
        val want = SHORT[id] ?: id
        val all = images(index(ctx))
        return all.firstOrNull { it.id == want }
            ?: SHORT[id]?.let { s -> all.lastOrNull { it.id.substringBefore('/') == s.substringBefore('/') } } // o atalho apontava para uma versão que saiu do ar
            ?: throw BridgeException("not_found", "Distribuição desconhecida para $arch: ${id.take(60)}. Veja Quil.linux.distro.available()")
    }

    private class Counting(input: InputStream) : FilterInputStream(input) {
        @Volatile var count = 0L
        override fun read(): Int = super.read().also { if (it >= 0) count++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) count += it }
    }

    /** Segue, só no texto, os links que o próprio arquivo declarou, sem sair da raiz (`bin/x` com `bin -> usr/bin` vira `usr/bin/x`). */
    internal fun resolveIn(links: Map<String, String>, path: String): String? {
        var todo = path.split('/').filter { it.isNotEmpty() && it != "." }
        val done = ArrayList<String>()
        var hops = 0
        while (todo.isNotEmpty()) {
            val part = todo.first(); todo = todo.drop(1)
            if (part == "..") { if (done.isNotEmpty()) done.removeAt(done.size - 1); continue }
            done += part
            val target = if (todo.isNotEmpty()) links[done.joinToString("/")] else null
            if (target != null) {
                if (++hops > 40) return null
                if (target.startsWith("/")) done.clear() else done.removeAt(done.size - 1)
                todo = target.split('/').filter { it.isNotEmpty() && it != "." } + todo
            }
        }
        return done.joinToString("/").ifEmpty { null }
    }

    /** Extrai o tar(.gz/.xz) em [root] (pasta nova). Devolve quantos arquivos gravou. */
    internal fun extract(image: File, root: File, stop: () -> Boolean, progress: (Long) -> Unit): Int {
        val raw = Counting(FileInputStream(image))
        val buffered = BufferedInputStream(raw, 256 * 1024)
        buffered.mark(8); val b0 = buffered.read(); val b1 = buffered.read(); buffered.reset()
        val tar = when {
            b0 == 0x1f && b1 == 0x8b -> GZIPInputStream(buffered, 64 * 1024)
            b0 == 0xfd && b1 == 0x37 -> XZCompressorInputStream(buffered, true, 192 * 1024)
            else -> buffered
        }
        val links = LinkedHashMap<String, String>()
        val hard = ArrayList<Triple<String, String, Int>>()
        val rootPath = root.canonicalPath
        var files = 0; var entries = 0; var written = 0L; var told = 0L
        fun place(rel: String): File {
            val f = File(root, rel)
            val parent = f.parentFile!!
            parent.mkdirs()
            val pc = parent.canonicalPath
            if (pc != rootPath && !pc.startsWith("$rootPath/")) throw IOException("caminho fora da raiz: ${rel.take(120)}")
            return f
        }
        TarArchiveInputStream(tar, 10240, 512, "UTF-8").use { t ->
            while (true) {
                val e = t.nextEntry ?: break
                if (stop()) throw BridgeException("cancelled", "Cancelado")
                if (++entries > MAX_ENTRIES) throw IOException("entradas demais na imagem")
                if (e.name.split('/').any { it == ".." } || e.name.contains('\u0000')) throw IOException("nome recusado: ${e.name.take(120)}")
                val rel = resolveIn(links, e.name) ?: continue
                when {
                    e.isDirectory -> { val d = place(rel); d.mkdirs(); Os.chmod(d.path, (e.mode and 511) or 448) }
                    e.isSymbolicLink -> links[rel] = e.linkName
                    e.isLink -> hard += Triple(rel, e.linkName, e.mode)
                    e.isFile -> {
                        written += e.size
                        if (written > MAX_TREE) throw IOException("a imagem passa de 16 GB")
                        val f = place(rel)
                        FileOutputStream(f).use { o -> t.copyTo(o, 128 * 1024) }
                        Os.chmod(f.path, (e.mode and 511) or 384)
                        files++
                    }
                } // dispositivos e filas não são criados: os que importam vêm do Android por montagem
                if (raw.count - told > 2 * 1024 * 1024) { told = raw.count; progress(told) }
            }
            drainTar(tar) { if (stop()) throw BridgeException("cancelled", "Cancelado") } // a soma da imagem inteira só é comparada no fim
        }
        // O Android não deixa apps criarem links físicos: os pequenos viram cópias e os grandes, links relativos. (O Ubuntu 26.04 tem um programa de
        // ~10 MB com mais de cem nomes; copiado para cada um, passava de 1 GB.)
        val first = HashMap<String, String>() // um link para outro link aponta direto para o arquivo
        for ((rel, target, mode) in hard) {
            val real = resolveIn(links, target)?.let { first[it] ?: it }?.takeIf { it != rel } ?: continue
            val from = File(root, real)
            if (!Files.isRegularFile(from.toPath(), LinkOption.NOFOLLOW_LINKS)) continue
            val f = place(rel)
            Files.deleteIfExists(f.toPath())
            if (from.length() <= SMALL_LINK) { from.copyTo(f, overwrite = true); Os.chmod(f.path, (mode and 511) or 384) }
            else { Os.symlink("../".repeat(rel.count { it == '/' }) + real, f.path); first[rel] = real }
            files++
        }
        for ((rel, target) in links) {
            val f = place(rel)
            if (Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) { if (f.isDirectory && f.list()?.isEmpty() == true) f.delete() else continue }
            Os.symlink(target, f.path)
        }
        return files
    }

    /** Ajustes para rodar num app do Android, feitos antes de qualquer programa da distribuição existir como processo. */
    internal fun adapt(root: File) {
        fun file(path: String, text: String, mode: Int = 420) {
            val f = File(root, path)
            if (f.parentFile?.isDirectory != true || Files.isSymbolicLink(f.parentFile!!.toPath())) return
            Files.deleteIfExists(f.toPath()); f.writeText(text); Os.chmod(f.path, mode)
        }
        listOf("proc", "sys", "dev/pts", "dev/shm", "tmp", "root", SHARED.trim('/')).forEach { File(root, it).mkdirs() }
        Os.chmod(File(root, "tmp").path, 1023)
        for ((n, target) in listOf("fd" to "/proc/self/fd", "stdin" to "/proc/self/fd/0", "stdout" to "/proc/self/fd/1", "stderr" to "/proc/self/fd/2")) {
            val l = File(root, "dev/$n"); Files.deleteIfExists(l.toPath()); Os.symlink(target, l.path)
        }
        for (n in listOf("null", "zero", "random", "urandom", "tty", "ptmx")) File(root, "dev/$n").createNewFile()
        file("etc/resolv.conf", ""); file("etc/hosts", "")
        // o apt troca para o usuário _apt, que não existe para o Android; os serviços não sobem sem systemd
        file("etc/apt/apt.conf.d/99quil", "APT::Sandbox::User \"root\";\nAcquire::Retries \"3\";\nDpkg::Use-Pty \"0\";\n")
        if (File(root, "etc/apt").isDirectory) file("usr/sbin/policy-rc.d", "#!/bin/sh\nexit 101\n", 493)
        File(root, "etc/pacman.conf").takeIf { it.isFile }?.let { f -> f.writeText(f.readText().replace("[options]", "[options]\nDisableSandbox").replace(Regex("(?m)^CheckSpace"), "#CheckSpace")) }
        // os grupos do Android aparecem no usuário: sem nome, `id` e `groups` reclamam a cada shell
        File(root, "etc/group").takeIf { it.isFile }?.let { g ->
            val known = g.readLines().mapNotNull { it.split(':').getOrNull(2) }.toSet()
            val mine = File("/proc/self/status").readLines().firstOrNull { it.startsWith("Groups:") }?.substringAfter(':')?.trim()?.split(Regex("\\s+")).orEmpty()
            g.appendText(mine.filter { it.toIntOrNull() != null && it !in known }.joinToString("") { "android_$it:x:$it:\n" })
        }
    }

    /** Encerra o Linux de todo app que tenha pasta pessoal neste motor. */
    private fun stopEngine(c: Context, name: String) { File(c.filesDir, "termux/apps").listFiles()?.filter { File(it, "casas/$name").isDirectory }?.forEach { TermuxInternal.stopApp(it.name) } }

    /** Para Ajustes: os motores instalados e quanto ocupam. */
    fun engines(c: Context): List<Triple<String, String, Long>> = ENGINES.mapNotNull { (n, label) ->
        val d = File(c.filesDir, "termux/comum/$n"); if (File(d, "distro.json").isFile) Triple(n, label, TermuxInternal.sizeBytes(d)) else null
    }

    /** Esquece a cópia de trabalho dos programas deste app: na próxima abertura ela é refeita com o que está em `data/programas`. */
    fun forgetPrograms(c: Context, appId: String) { File(c.filesDir, "termux/apps/$appId/casas").listFiles()?.forEach { h -> File(h, "pessoal/programas").takeIf { it.isDirectory }?.let { TermuxInternal.deleteTree(it) } } }

    fun removeEngine(c: Context, name: String) {
        if (name !in ENGINES) return
        stopEngine(c, name)
        val d = File(c.filesDir, "termux/comum/$name"); File(d, "distro.json").delete(); TermuxInternal.deleteTree(d)
        File(c.filesDir, "termux/apps").listFiles()?.forEach { a -> File(a, "casas/$name").takeIf { it.isDirectory }?.let { TermuxInternal.deleteTree(it) } }
    }

    private val busy = ConcurrentHashMap.newKeySet<String>()

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["distro.list"] = BridgeMethod { ctx, p -> JSONObject().put("distros", list(ctx.services.context, ctx.app.id, p.optString("name", "").takeIf { it in ENGINES })).put("arch", arch) }

        m["distro.available"] = BridgeMethod(QuilPermission.TERMUX) { ctx, _ ->
            val all = images(index(ctx))
            val out = JSONArray()
            for ((id, v) in UBUNTU) if (arch in v.third) out.put(JSONObject().put("id", id).put("label", "Ubuntu ${v.second} (base mínima)").put("bytes", 0).put("source", "cdimage.ubuntu.com"))
            for (i in all) out.put(JSONObject().put("id", i.id).put("label", i.label).put("bytes", i.bytes).put("source", "images.linuxcontainers.org"))
            JSONObject().put("arch", arch).put("images", out).put("shortcuts", JSONObject(SHORT))
        }

        // Confirma, baixa, confere e extrai. O andamento e o fim chegam pelo canal devolvido.
        m["distro.install"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            TermuxInternal.ensureAllowed(ctx)
            val c = ctx.services.context
            val tree = Tree(TermuxInternal.paths(c, ctx.app.id).base, name(p.optString("name", "").ifEmpty { p.optString("id", "") }))
            if (tree.installed) return@BridgeMethod JSONObject().put("name", tree.name).put("already", true)
            // um motor é de todos os apps: a imagem é sempre a do Quil, nunca uma escolhida por quem pediu
            val image = find(ctx, if (tree.shared) JSONObject().put("id", "debian") else p)
            val route = NetAccess.routeFor(ctx, image.url.toHttpUrlOrNull()!!.host, cleartext = false)
            val key = tree.dir.path
            val ok = ctx.services.host.confirm(
                if (tree.shared) "Instalar o Windows de 64 bits" else "Instalar ${image.label}",
                (if (tree.shared) "«${ctx.app.name}» precisa de ${ENGINES[tree.name]}: a ${image.label} mais os programas dela, uma vez só para todos os apps.\n\n• No total: cerca de 330 MB para baixar e 1,3 GB no aparelho\n"
                    else "«${ctx.app.name}» quer instalar ${image.label} no Linux nativo deste app.\n\n") + "• Origem: ${image.url.toHttpUrlOrNull()!!.host}\n" +
                    (if (image.bytes > 0) "• Download: ${image.bytes / 1_000_000} MB; no aparelho ocupa de 3 a 5 vezes isso, mais o que for instalado depois\n" else "• Download: em geral de 30 a 100 MB\n") +
                    "• Os programas são de verdade e alcançam os arquivos deste app. ${NativeWall.inWords}",
                "Instalar",
            )
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            if (!busy.add(key)) throw BridgeException("busy", "Esta distribuição já está sendo instalada")
            ctx.audit("termux", "instalar a distribuição ${image.label} (${image.url.take(160)})")
            val hub = ctx.streams
            val sid = hub.newId("di")
            val stream = TransferStream { busy.remove(key) }
            hub.registerOrClose(sid, stream, QuilPermission.TERMUX, QuilPermission.NETWORK_INTERNET)
            val http = ctx.services.http
            thread(isDaemon = true, name = "quil-distro") {
                val started = System.currentTimeMillis()
                val part = File(tree.dir, "imagem.part")
                val staging = File(tree.dir, "raiz.nova")
                fun tell(phase: String, bytes: Long, total: Long) = hub.emit(sid, "distro.progress", JSONObject().put("phase", phase).put("bytes", bytes).put("total", total))
                try {
                    tree.dir.mkdirs()
                    DownloadFetch.run(http, DownloadRequest(image.url, emptyMap(), 60_000, true, MAX_IMAGE, true), route.policy, part, { stream.cancelled }, { stream.call.set(it); if (stream.cancelled) it.cancel() }) { b, t -> tell("download", b, t) }
                    val size = part.length()
                    tell("verify", size, size)
                    if (CryptoModule.hashFile(part, "SHA-256") != image.sha256) { part.delete(); throw BridgeException("checksum_mismatch", "A imagem baixada não confere com o SHA-256 publicado: foi apagada") }
                    if (c.filesDir.usableSpace < size * 5 + 200_000_000L) throw BridgeException("no_space", "Espaço insuficiente: libere pelo menos ${(size * 5 + 200_000_000L) / 1_000_000} MB")
                    TermuxInternal.deleteTree(staging); TermuxInternal.deleteTree(tree.root); staging.mkdirs()
                    val files = extract(part, staging, { stream.cancelled }) { tell("extract", it, size) }
                    if (!File(staging, "usr/bin/env").let { Files.exists(it.toPath(), LinkOption.NOFOLLOW_LINKS) }) throw BridgeException("unsupported", "A imagem não tem /usr/bin/env: não é uma raiz Linux comum")
                    adapt(staging)
                    val os = runCatching { File(staging, "etc/os-release").let { if (Files.isSymbolicLink(it.toPath())) File(staging, "usr/lib/os-release") else it }.readLines() }.getOrDefault(emptyList())
                        .mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim('"') } }.toMap()
                    val manager = listOf("apt-get" to "apt", "dnf" to "dnf", "zypper" to "zypper", "pacman" to "pacman", "apk" to "apk", "xbps-install" to "xbps")
                        .firstOrNull { (bin, _) -> listOf("usr/bin", "sbin", "usr/sbin").any { d -> Files.exists(File(staging, "$d/$bin").toPath(), LinkOption.NOFOLLOW_LINKS) } }?.second
                    if (!staging.renameTo(tree.root)) throw IOException("não foi possível ativar a distribuição")
                    part.delete(); PartMeta.fileFor(part).delete()
                    val info = JSONObject().put("id", image.id).put("label", os["PRETTY_NAME"] ?: image.label).put("manager", manager ?: JSONObject.NULL).put("arch", arch).put("files", files)
                        .put("sha256", image.sha256).put("source", image.url).put("installedAt", System.currentTimeMillis()).put("ms", System.currentTimeMillis() - started)
                    tree.marker.writeText(info.toString())
                    hub.emit(sid, "distro.done", info.put("name", tree.name))
                } catch (e: Throwable) {
                    TermuxInternal.deleteTree(staging)
                    val code = (e as? BridgeException)?.code ?: (e as? NetException)?.code ?: if (stream.cancelled) "cancelled" else "io_error"
                    hub.emit(sid, "distro.error", JSONObject().put("code", code).put("message", e.message?.take(300) ?: e.javaClass.simpleName))
                } finally {
                    hub.close(sid)
                }
            }
            JSONObject().put("sid", sid).put("name", tree.name).put("label", image.label)
        }

        m["distro.remove"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val c = ctx.services.context
            val tree = Tree(TermuxInternal.paths(c, ctx.app.id).base, name(p.optString("name", "")))
            if (!Files.exists(tree.dir.toPath(), LinkOption.NOFOLLOW_LINKS)) throw BridgeException("not_found", "Distribuição não instalada: ${tree.name}")
            if (tree.dir.path in busy) throw BridgeException("busy", "Esta distribuição está sendo instalada")
            val ok = if (tree.shared) ctx.services.host.confirm("Apagar o motor", "Apagar ${ENGINES[tree.name]}? Ele é usado por todos os apps que abrem programas de 64 bits; o que os programas gravaram fica guardado, e o motor pode ser baixado de novo.", "Apagar")
                else ctx.services.host.confirm("Apagar ${tree.name}", "Apagar a distribuição ${tree.name} de «${ctx.app.name}», com todos os programas e arquivos dentro dela? A pasta compartilhada $SHARED fica.", "Apagar")
            if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
            if (tree.shared) stopEngine(c, tree.name) else TermuxInternal.stopApp(ctx.app.id)
            val short = TermuxInternal.paths(c, ctx.app.id, tree.name).short
            withContext(Dispatchers.IO) { tree.marker.delete(); TermuxInternal.deleteTree(tree.dir); TermuxInternal.deleteTree(short) }
            ctx.audit("termux", "distribuição ${tree.name} apagada")
            JSONObject().put("name", tree.name)
        }

        m["distro.usage"] = BridgeMethod(QuilPermission.TERMUX) { ctx, p ->
            val tree = Tree(TermuxInternal.paths(ctx.services.context, ctx.app.id).base, name(p.optString("name", "")))
            JSONObject().put("bytes", withContext(Dispatchers.IO) { TermuxInternal.sizeBytes(tree.root) })
        }
    }
}
