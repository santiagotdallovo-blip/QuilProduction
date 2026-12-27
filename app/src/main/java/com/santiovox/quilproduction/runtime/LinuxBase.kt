package com.santiovox.quilproduction.runtime

import android.content.Context
import android.os.Build
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * O Linux do Quil (AD-01): o ambiente padrão do Linux nativo, sem nada do Termux. A raiz oficial da Alpine e um repositório de pacotes nosso, assinado,
 * vêm dentro do APK (`tools/linux-base/preparar.py`); a primeira vez instala um shell completo e um compilador C sem internet, e `pkg`, `apt`, `$PREFIX`
 * e os caminhos `/data/data/com.termux/files/...` dos apps antigos continuam valendo (assets/linux-base).
 *
 * `files/termux/apps/<id>/linux` guarda a raiz de cada app; `files/termux/comum/base-<versão>` guarda o repositório, um para todos, visto como /opt/quil.
 * Quem já tinha o ambiente do Termux (até a 4.12) continua nele até [migrate]: ela copia, confere e só então troca; o antigo fica para [rollback] até [forget].
 */
object LinuxBase {
    const val NAME = "quil-linux"
    /** Onde o repositório e as ferramentas do Quil aparecem dentro da raiz. */
    const val TOOLS = "/opt/quil"
    private const val ASSETS = "linux-base"
    private val PACKAGE = Regex("[A-Za-z0-9][A-Za-z0-9._+-]{0,99}")
    private val locks = ConcurrentHashMap<String, Mutex>()

    val arch: String? get() = when (Build.SUPPORTED_ABIS.firstOrNull()) { "arm64-v8a" -> "aarch64"; "x86_64" -> "x86_64"; "armeabi-v7a" -> "armv7"; "x86" -> "x86"; else -> null }

    @Volatile private var manifest: JSONObject? = null

    /** base.json: a primeira entrada do pacote da arquitetura; null se ela não veio no APK. */
    fun manifest(c: Context): JSONObject? = manifest ?: runCatching {
        TarArchiveInputStream(c.assets.open("linux/$arch.tar")).use { t -> check(t.nextEntry.name == "base.json"); JSONObject(t.readBytes().decodeToString()) }
    }.getOrNull()?.also { manifest = it }

    /**
     * O Linux e o Node embutidos vêm prontos da Alpine. Em ARM64 ela os alinha a 64 KB; em x86_64, só a 4 KB: num aparelho x86_64 com páginas de 16 KB
     * (hoje, só emuladores) o sistema não consegue carregá-los. Ali eles contam como ausentes, e o Quil usa a máquina virtual e o motor da página.
     */
    fun fits(abi: String? = Build.SUPPORTED_ABIS.firstOrNull(), page: Long = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)) = abi != "x86_64" || page <= 4096

    fun available(c: Context) = fits() && manifest(c) != null

    /** Por que não há Linux aqui, em palavras; null quando há. */
    fun missing(c: Context): String? = when {
        !fits() -> "O Linux do Quil não abre neste aparelho: ele usa páginas de memória de 16 KB, e os programas da Alpine para x86_64 exigem 4 KB."
        manifest(c) == null -> "O Linux do Quil não veio para este processador."
        else -> null
    }
    fun version(c: Context): String = manifest(c)?.optString("versao") ?: "?"

    /** A versão em palavras: "Alpine 3.25.1". A de cima leva o resumo do conteúdo e serve para comparar bases. */
    fun label(c: Context): String = label(version(c))
    fun label(version: String): String = Regex("""^([a-z]+)-(\d+(?:\.\d+)*)""").find(version)?.let { m -> m.groupValues[1].replaceFirstChar { it.uppercase() } + " " + m.groupValues[2] } ?: version

    // ------------------------------------------------------------------ qual ambiente vale para o app

    private fun state(base: File): JSONObject? = File(base, "ambiente.json").takeIf { it.isFile }?.let { f -> runCatching { JSONObject(f.readText()) }.getOrNull() }

    private fun setState(base: File, o: JSONObject) {
        val n = File(base, "ambiente.json.novo"); n.writeText(o.toString())
        if (!n.renameTo(File(base, "ambiente.json"))) throw IOException("não foi possível gravar a escolha do ambiente")
    }

    /** A pasta pessoal do Linux do Quil: a mesma de sempre, ou a cópia feita na migração. */
    fun home(base: File) = File(base, if (state(base)?.optString("home") == "casa") "casa" else "home")

    /** Há um ambiente do Termux instalado (de uma versão até a 4.12)? */
    fun hasOld(base: File) = File(base, "bootstrap.json").isFile && Files.exists(File(base, "usr/bin/bash").toPath(), LinkOption.NOFOLLOW_LINKS)

    /** O app ainda roda no ambiente antigo? */
    fun usesOld(base: File) = hasOld(base) && state(base)?.optString("ativo") != "quil"

    // ------------------------------------------------------------------ repositório e ferramentas (/opt/quil)

    /** Extrai o repositório do APK na primeira vez de cada versão. Um só para todos os apps: os pacotes têm assinatura, conferida em cada raiz. */
    @Synchronized
    fun tools(c: Context): File {
        val m = manifest(c) ?: throw BridgeException("unsupported", "O Linux do Quil não veio para este processador (${Build.SUPPORTED_ABIS.firstOrNull()})")
        val names = c.assets.list("$ASSETS/bin")!!.map { "bin/$it" } + listOf("nomes.txt", "preparar.sh")
        val texts = names.associateWith { n -> c.assets.open("$ASSETS/$n").use { it.readBytes() } }
        val mark = MessageDigest.getInstance("SHA-256").run { texts.forEach { (n, b) -> update(n.toByteArray()); update(b) }; digest() }.take(4).joinToString("") { "%02x".format(it) }
        val all = File(c.filesDir, "termux/comum")
        val dir = File(all, "base-${m.getString("versao")}-$mark")
        if (File(dir, "pronto").isFile) return dir
        val fresh = File(all, "base.nova"); TermuxInternal.deleteTree(fresh); fresh.mkdirs()
        TarArchiveInputStream(c.assets.open("linux/$arch.tar")).use { t ->
            while (true) {
                val e = t.nextEntry ?: break
                val f = TermuxInternal.safeChild(fresh, e.name) ?: throw IOException("entrada recusada: ${e.name.take(120)}")
                f.parentFile!!.mkdirs(); FileOutputStream(f).use { t.copyTo(it, 128 * 1024) }
            }
        }
        for ((n, b) in texts) File(fresh, n).run { parentFile!!.mkdirs(); writeBytes(b); if (n != "nomes.txt") Os.chmod(path, 493) }
        File(fresh, "local.txt").writeText("$TOOLS/repo\n")
        File(fresh, "repositorios.txt").writeText("$TOOLS/repo\n${m.getString("site")}/main\n${m.getString("site")}/community\n")
        File(fresh, "pronto").writeText("")
        TermuxInternal.deleteTree(dir)
        if (!fresh.renameTo(dir)) throw IOException("não foi possível guardar o repositório do Linux")
        all.listFiles()?.filter { it.name.startsWith("base-") && it != dir }?.forEach { runCatching { TermuxInternal.deleteTree(it) } }
        return dir
    }

    // ------------------------------------------------------------------ instalação

    /** A raiz do app, pronta. Demora só na primeira vez (extrai a Alpine e instala os programas de início, sem internet). */
    suspend fun ensure(c: Context, appId: String): TermuxInternal.Paths {
        val p = TermuxInternal.paths(c, appId, NAME)
        if (!p.distro!!.installed) locks.getOrPut(appId) { Mutex() }.withLock { if (!p.distro.installed) withContext(Dispatchers.IO) { install(c, appId, p) } }
        return p
    }

    private suspend fun install(c: Context, appId: String, p: TermuxInternal.Paths) {
        val m = manifest(c) ?: throw BridgeException("unsupported", "O Linux do Quil não veio para este processador")
        val started = System.currentTimeMillis(); val tree = p.distro!!
        val tools = tools(c)
        // uma restauração traz só a lista do que o app tinha instalado; o resto da raiz é refeito aqui
        val had = world(tree.root) - m.getJSONArray("inicio").let { a -> (0 until a.length()).map(a::getString) }.toSet()
        val fresh = File(tree.dir, "raiz.nova")
        TermuxInternal.deleteTree(fresh); TermuxInternal.deleteTree(tree.root); fresh.mkdirs()
        LinuxDistro.extract(File(tools, "raiz.tar.gz"), fresh, { false }) {}
        LinuxDistro.adapt(fresh); File(fresh, TOOLS.trim('/')).mkdirs()
        if (!fresh.renameTo(tree.root)) throw IOException("não foi possível ativar o Linux do Quil")
        listOf(p.home, p.cache, p.tmp).forEach { it.mkdirs() }
        val first = m.getJSONArray("inicio").let { a -> (0 until a.length()).joinToString(" ") { a.getString(it) } }
        val r = TermuxInternal.runCapture(c, appId, listOf("/bin/sh", "$TOOLS/preparar.sh", first, had.joinToString(" ")), "/", emptyMap(), false, null, 10 * 60_000L, "preparar o Linux do Quil", distro = NAME)
        if (r.code != 0) {
            TermuxInternal.deleteTree(tree.root)
            throw BridgeException("linux_install_failed", "O Linux do Quil não ficou pronto (código ${r.code}): " + (String(r.stdout) + String(r.stderr)).trim().takeLast(800))
        }
        val missing = String(r.stderr).lines().mapNotNull { it.removePrefix("falta: ").takeIf { n -> n != it } }
        tree.marker.writeText(JSONObject().put("base", m.getString("versao")).put("arch", m.getString("arch")).put("installedAt", System.currentTimeMillis())
            .put("ms", System.currentTimeMillis() - started).put("missing", JSONArray(missing)).toString())
    }

    /** Os pacotes pedidos pelo app (/etc/apk/world), lidos sem seguir links. */
    fun world(root: File): Set<String> {
        val f = File(root, "etc/apk/world")
        if (listOf(File(root, "etc"), File(root, "etc/apk"), f).any { Files.isSymbolicLink(it.toPath()) } || !f.isFile || f.length() > 256 * 1024) return emptySet()
        return f.readText().split(Regex("\\s+")).map { it.substringBefore('=').substringBefore('~').substringBefore('<').substringBefore('>') }.filter { PACKAGE.matches(it) }.toSet()
    }

    // ------------------------------------------------------------------ do ambiente antigo para o novo

    /** O que a passagem fez, para a tela e para o app. */
    class Report(val json: JSONObject) { val ok get() = json.optBoolean("ok") }

    private const val OLD_LIST = """export LC_ALL=C; B="${'$'}PREFIX/var/lib/dpkg/status.quil-bootstrap"
apt-mark showmanual 2>/dev/null | sort -u > "${'$'}TMPDIR/m"; { awk '/^Package:/{print ${'$'}2}' "${'$'}B" 2>/dev/null; } | sort -u > "${'$'}TMPDIR/b"; echo '##pacotes'; comm -23 "${'$'}TMPDIR/m" "${'$'}TMPDIR/b"; rm -f "${'$'}TMPDIR/m" "${'$'}TMPDIR/b"
echo '##venv'; find "${'$'}HOME" -name pyvenv.cfg -maxdepth 6 2>/dev/null | while read -r f; do d=${'$'}{f%/pyvenv.cfg}; echo "@${'$'}{d#"${'$'}HOME"/}"; "${'$'}d/bin/python" -m pip --disable-pip-version-check freeze --local 2>/dev/null; done"""

    // confere cada arquivo pelo resumo; os links, pelo destino
    private const val SUM = """cd "${'$'}1" && { find . -type f -print0 | sort -z | xargs -0 -r sha256sum; find . -type l -printf '%p %l\n' | sort; } | sha256sum; find . -type f | wc -l; du -sk . | cut -f1"""

    /**
     * Passa o app do ambiente do Termux para o Linux do Quil: copia a pasta pessoal, confere arquivo por arquivo, reinstala os pacotes pelos nomes da Alpine
     * e refaz os ambientes do Python. O antigo não é alterado; a troca é a última coisa, e só com [activate]. Sem [network], só entra o que veio no APK.
     */
    suspend fun migrate(c: Context, appId: String, network: Boolean, activate: Boolean = true, tell: (String) -> Unit = {}): Report = withContext(Dispatchers.IO) {
        val old = TermuxInternal.paths(c, appId); val base = old.base
        if (!hasOld(base)) throw BridgeException("not_found", "Este app não tem um ambiente antigo para passar")
        if (!usesOld(base)) throw BridgeException("already", "Este app já usa o Linux do Quil")
        TermuxInternal.stopApp(appId)
        val started = System.currentTimeMillis(); val out = JSONObject()
        suspend fun inOld(script: String, vararg args: String) = TermuxInternal.runCapture(c, appId, listOf("${TermuxInternal.GUEST_PREFIX}/bin/bash", "-c", script, "quil") + args, TermuxInternal.GUEST_HOME, emptyMap(), false, null, 30 * 60_000L, "ler o ambiente antigo")
        tell("Lendo o ambiente antigo")
        val list = inOld(OLD_LIST)
        if (list.code != 0) throw BridgeException("migrate_failed", "Não foi possível ler o ambiente antigo: ${String(list.stderr).takeLast(300)}")
        val packages = ArrayList<String>(); val venvs = LinkedHashMap<String, MutableList<String>>(); var part = ""
        for (l in String(list.stdout).lines().map(String::trim)) when {
            l.startsWith("##") -> part = l
            l.isEmpty() -> {}
            part == "##pacotes" && PACKAGE.matches(l) -> packages += l
            part == "##venv" && l.startsWith("@") -> venvs[l.drop(1)] = ArrayList()
            part == "##venv" -> venvs.values.lastOrNull()?.add(l)
        }
        tell("Preparando o Linux do Quil")
        // a cópia já nasce como a pasta pessoal do ambiente novo; o app só passa para ele na última linha
        val casa = File(base, "casa"); TermuxInternal.deleteTree(casa); casa.mkdirs()
        setState(base, JSONObject().put("ativo", "termux").put("home", "casa"))
        var kept = false
        try {
            ensure(c, appId)
            suspend fun inNew(script: String, net: Boolean, vararg args: String) = TermuxInternal.runCapture(c, appId, listOf("/bin/bash", "-c", script, "quil") + args, LinuxDistro.HOME, emptyMap(), net, null, 60 * 60_000L,
                "passar para o Linux do Quil", distro = NAME, binds = listOf(old.home to "/antigo"))
            tell("Copiando os arquivos")
            val copy = inNew("cp -a /antigo/. /root/", false)
            if (copy.code != 0) throw BridgeException("migrate_failed", "A cópia dos arquivos falhou (o ambiente antigo continua valendo): ${String(copy.stderr).takeLast(300)}")
            tell("Conferindo a cópia")
            val a = inNew(SUM, false, "/antigo"); val b = inNew(SUM, false, "/root")
            val from = String(a.stdout).trim().lines(); val to = String(b.stdout).trim().lines()
            if (a.code != 0 || b.code != 0 || from.size < 3 || from.take(2) != to.take(2)) throw BridgeException("migrate_failed", "A cópia não ficou igual ao original: nada mudou, o ambiente antigo continua valendo")
            out.put("files", from[1].trim().toIntOrNull() ?: 0).put("kib", from[2].trim().toLongOrNull() ?: 0)
            tell("Instalando ${packages.size} pacotes")
            val done = JSONArray(); val missing = JSONArray()
            if (packages.isNotEmpty()) {
                if (inNew("pkg install -y \"\$@\"", network, *packages.toTypedArray()).code == 0) packages.forEach(done::put)
                else for (n in packages) if (inNew("pkg install -y \"\$1\"", network, n).code == 0) done.put(n) else missing.put(n)
            }
            out.put("packages", done).put("missing", missing)
            val envs = JSONArray()
            for ((dir, wants) in venvs) {
                tell("Refazendo o ambiente Python $dir")
                // o antigo aponta para o Python do Termux (a pasta antiga ainda o tem inteiro): aqui ele é refeito com o da Alpine
                val r = inNew("set -e; v=\"/root/\$1\"; shift; rm -rf -- \"\$v\"; command -v python3 >/dev/null || pkg install -y python; python3 -m venv \"\$v\"; [ \$# -eq 0 ] || \"\$v/bin/python\" -m pip --disable-pip-version-check install \"\$@\"", network, dir, *wants.toTypedArray())
                envs.put(JSONObject().put("path", dir).put("packages", JSONArray(wants)).put("ok", r.code == 0).put("detail", if (r.code == 0) "" else String(r.stderr).trim().takeLast(300)))
            }
            out.put("venvs", envs)
            tell("Procurando programas que precisam ser recompilados")
            // ELF ligado à libc do Android (a da Alpine se chama libc.musl-<arch>.so.1): não roda na base nova
            val scan = inNew("find /root -type f -size +1k \\( -perm -u+x -o -name '*.so*' -o -name '*.node' \\) -print0 | while IFS= read -r -d '' f; do [ \"\$(head -c4 \"\$f\" | tr -d '\\0' | cut -c2-4)\" = ELF ] && grep -qa 'libc\\.so' \"\$f\" && ! grep -qa 'libc\\.musl-' \"\$f\" && echo \"\$f\"; done 2>/dev/null | head -50; true", false)
            out.put("rebuild", JSONArray(String(scan.stdout).lines().map { it.trim().removePrefix("/root/") }.filter { it.isNotEmpty() }))
            out.put("ok", true).put("ms", System.currentTimeMillis() - started).put("activated", activate)
            File(base, "migracao.json").writeText(out.toString())
            if (activate) { setState(base, JSONObject().put("ativo", "quil").put("home", "casa").put("desde", System.currentTimeMillis())); kept = true }
            Report(out)
        } finally {
            if (!kept) { setState(base, JSONObject().put("ativo", "termux")); TermuxInternal.deleteTree(casa) }
        }
    }

    /** Volta ao ambiente antigo, que ficou inteiro. O que foi feito no novo continua guardado até a próxima passagem. */
    fun rollback(c: Context, appId: String): Boolean {
        val base = TermuxInternal.paths(c, appId).base
        if (!hasOld(base) || usesOld(base)) return false
        TermuxInternal.stopApp(appId); setState(base, JSONObject().put("ativo", "termux").put("desde", System.currentTimeMillis())); return true
    }

    /** Apaga o ambiente antigo depois da passagem. Devolve os bytes liberados. */
    fun forget(c: Context, appId: String): Long {
        val base = TermuxInternal.paths(c, appId).base
        if (!hasOld(base) || usesOld(base)) return 0
        val old = listOf("usr", "cache", "raiz") + if (home(base).name == "casa") listOf("home") else emptyList()
        val bytes = old.sumOf { TermuxInternal.sizeBytes(File(base, it)) }
        File(base, "bootstrap.json").delete(); old.forEach { TermuxInternal.deleteTree(File(base, it)) }
        return bytes
    }
}
