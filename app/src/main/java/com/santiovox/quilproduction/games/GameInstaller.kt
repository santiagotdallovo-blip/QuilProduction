package com.santiovox.quilproduction.games

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.ArchiveLimits
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.DownloadFetch
import com.santiovox.quilproduction.runtime.DownloadRequest
import com.santiovox.quilproduction.runtime.ForeignArchives
import com.santiovox.quilproduction.runtime.Libarchive
import com.santiovox.quilproduction.runtime.NetException
import com.santiovox.quilproduction.runtime.NetPolicy
import com.santiovox.quilproduction.runtime.OpenApps
import com.santiovox.quilproduction.runtime.WebDataCleaner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.files

class InstallStopped : Exception("parado")

/**
 * Um pedido de instalação. [kind] é a rota: `pasta` (copiada de uma pasta da pessoa), `pacote` (zip, 7z, rar… aberto aqui) ou `link` (baixado de um
 * endereço que ela colou). Não há rota que baixe jogo de loja sem o programa oficial dela.
 */
data class InstallJob(
    val id: String, val gameId: String, val title: String, val kind: String, val source: String, val sub: String, val main: String?, val sha256: String, val updateOf: String?,
    val state: State, val done: Long, val total: Long, val note: String, val at: Long,
) {
    enum class State(val label: String, val live: Boolean) {
        WAITING("Na fila", true), LISTING("Lendo os arquivos", true), COPYING("Copiando", true), EXTRACTING("Abrindo o pacote", true), CHECKING("Conferindo", true), INSTALLING("Instalando", true),
        PAUSED("Pausado", false), FAILED("Parou com erro", false), DONE("Pronto", false)
    }

    fun json(): JSONObject = JSONObject().put("id", id).put("gameId", gameId).put("title", title).put("kind", kind).put("source", source).put("sub", sub).put("main", main ?: "").put("sha256", sha256).put("updateOf", updateOf ?: "")
        .put("state", state.name).put("done", done).put("total", total).put("note", note).put("at", at)

    companion object {
        fun of(o: JSONObject) = InstallJob(o.getString("id"), o.getString("gameId"), o.getString("title"), o.getString("kind"), o.getString("source"), o.optString("sub"), o.optString("main").ifEmpty { null }, o.optString("sha256"),
            o.optString("updateOf").ifEmpty { null }, runCatching { State.valueOf(o.getString("state")) }.getOrDefault(State.PAUSED), o.optLong("done"), o.optLong("total"), o.optString("note"), o.optLong("at"))
    }
}

/**
 * Instala, atualiza, confere e repara jogos a partir de arquivos que a pessoa já tem (AD-10).
 *
 * Tudo é montado em `files/jogos/instalacoes/<pedido>/`, um arquivo por vez, com o SHA-256 de cada um anotado assim que ele termina. Pausar, perder a
 * pasta ou o Android matar o processo não estraga nada: ao continuar, o que já está anotado e do mesmo tamanho não é copiado de novo. O jogo só passa
 * a existir para a pessoa no fim, por uma troca de pasta; numa atualização a versão antiga continua inteira até esse momento.
 */
class GameInstaller(private val context: Context, private val store: GameStore, private val saves: GameSaves, private val scope: CoroutineScope, /** Só nos testes: aceita um servidor deste aparelho. */ private val loopback: Boolean = false) {
    private val root = File(context.filesDir, "jogos/instalacoes")
    private val turn = Mutex()
    private val stops = ConcurrentHashMap<String, Boolean>()
    private val passwords = ConcurrentHashMap<String, String>()
    private val state = MutableStateFlow(load())
    val jobs: StateFlow<List<InstallJob>> = state

    private fun dir(id: String) = File(root, id)
    /** Um pedido que estava andando quando o processo morreu volta como pausado, com o que já foi copiado. */
    private fun load(): List<InstallJob> = root.listFiles()?.mapNotNull { d -> runCatching { InstallJob.of(JSONObject(File(d, "pedido.json").readText())) }.getOrNull() }
        ?.map { if (it.state.live) it.copy(state = InstallJob.State.PAUSED, note = "Interrompido. Toque em Continuar.") else it }?.sortedBy { it.at }.orEmpty()

    private fun save(j: InstallJob) {
        val d = dir(j.id); d.mkdirs(); val t = File(d, "pedido.tmp"); t.writeText(j.json().toString()); t.renameTo(File(d, "pedido.json"))
        synchronized(this) { state.value = (state.value.filter { it.id != j.id } + j).sortedBy { it.at } }
    }
    private fun show(j: InstallJob) = synchronized(this) { state.value = state.value.map { if (it.id == j.id) j else it } }
    fun job(id: String) = state.value.firstOrNull { it.id == id }

    /** [source]: endereço da pasta (`content://…/tree/…` ou caminho do Quil), do pacote ou `https://…`. [updateOf]: o app que recebe a versão nova. */
    fun start(gameId: String, title: String, kind: String, source: String, sub: String = "", main: String? = null, sha256: String = "", updateOf: String? = null, password: String? = null): InstallJob {
        require(kind in setOf("pasta", "pacote", "link"))
        if (kind == "link" && !loopback && !source.startsWith("https://")) throw IllegalArgumentException("O endereço precisa começar com https://")
        if (sha256.isNotEmpty() && !Regex("[0-9a-fA-F]{64}").matches(sha256)) throw IllegalArgumentException("O SHA-256 tem 64 letras e números.")
        if (state.value.any { it.gameId == gameId && it.state.live }) throw IllegalStateException("Este jogo já está sendo instalado.")
        if (source.startsWith("content://")) runCatching { context.contentResolver.takePersistableUriPermission(Uri.parse(source), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val j = InstallJob(UUID.randomUUID().toString().take(8), gameId, title, kind, source, sub, main, sha256.lowercase(), updateOf, InstallJob.State.WAITING, 0, 0, "", System.currentTimeMillis())
        if (password != null) passwords[j.id] = password
        save(j); go(j.id); return j
    }

    fun pause(id: String) { stops[id] = true; job(id)?.takeIf { it.state == InstallJob.State.WAITING }?.let { save(it.copy(state = InstallJob.State.PAUSED, note = "")) } }
    fun resume(id: String, password: String? = null) { val j = job(id) ?: return; if (j.state.live) return; if (password != null) passwords[id] = password; save(j.copy(state = InstallJob.State.WAITING, note = "")); go(id) }
    /** Desiste e apaga o que foi copiado. O jogo instalado, se era uma atualização, não muda. */
    fun discard(id: String) {
        stops[id] = true; val idle = job(id)?.state?.live != true
        fun drop() { synchronized(this) { state.value = state.value.filter { it.id != id } }; dir(id).wipe(); passwords.remove(id); stops.remove(id) }
        scope.launch(Dispatchers.IO) { if (idle) drop() else turn.withLock { drop() } } // parado: não espera a instalação de outro jogo acabar
    }

    private fun go(id: String) {
        stops.remove(id)
        scope.launch(Dispatchers.IO) {
            turn.withLock {
                val j = job(id)?.takeIf { it.state == InstallJob.State.WAITING } ?: return@withLock
                val held = context.container.keeper.acquire("quil:jogos", "Instalando ${j.title}")
                try { run(j) } catch (_: InstallStopped) { job(id)?.let { save(it.copy(state = InstallJob.State.PAUSED, note = "")) } }
                // pausar corta a rede no meio: o erro que ela devolve é a própria pausa, não uma falha
                catch (e: Throwable) { job(id)?.let { save(if (stops[id] == true) it.copy(state = InstallJob.State.PAUSED, note = "") else it.copy(state = InstallJob.State.FAILED, note = explain(e))) } }
                finally { if (held) context.container.keeper.release("quil:jogos") }
            }
        }
    }

    private fun explain(e: Throwable): String = when {
        e is BridgeException && (e.code == "password_required" || e.code == "bad_password") -> PASSWORD
        e is NetException && e.code == "no_space" || e.message?.contains("ENOSPC") == true -> "O espaço acabou. Libere espaço e toque em Continuar: o que já foi copiado fica."
        e is NetException -> "O download parou: ${e.message}. Toque em Continuar para retomar."
        else -> e.message ?: e.javaClass.simpleName
    }

    // ------------------------------------------------------------------------------------------------ o trabalho
    private class Line(val path: String, val size: Long, val time: Long, val hash: String) { fun json() = JSONObject().put("p", path).put("s", size).put("t", time).put("h", hash).toString() }
    private fun lines(f: File): LinkedHashMap<String, Line> { val m = LinkedHashMap<String, Line>(); if (f.isFile) f.forEachLine { l -> runCatching { JSONObject(l) }.getOrNull()?.let { o -> m[o.getString("p")] = Line(o.getString("p"), o.getLong("s"), o.getLong("t"), o.getString("h")) } }; return m }

    private suspend fun run(job: InstallJob) {
        var j = job; val d = dir(j.id); val files = File(d, Wrap.FOLDER); files.mkdirs()
        fun live() { if (stops[j.id] == true) throw InstallStopped() }
        fun step(s: InstallJob.State, done: Long = j.done, total: Long = j.total) { j = j.copy(state = s, done = done, total = total); save(j) }
        var shown = 0L
        fun progress(done: Long, total: Long = j.total) { val now = System.currentTimeMillis(); j = j.copy(done = done, total = total); if (now - shown > 200) { shown = now; show(j) } }

        val inventory = File(d, INVENTORY); var main = j.main
        if (j.kind == "pasta") {
            step(InstallJob.State.LISTING, 0, 0)
            val folder = open(j.source).let { if (j.sub.isEmpty()) it else it.sub(j.sub) }
            val items = folder.list { stops[j.id] != true }.filter { Archives.safeName(it.path) == it.path }
            if (items.isEmpty()) throw IOException("A pasta está vazia.")
            if (main == null) main = GameFinder.guessMain(items, j.title)
            copyFolder(j, folder, items, files, inventory, ::live, { step(InstallJob.State.COPYING, 0, it) }) { progress(it) }
        } else {
            val pack = pack(j, d, ::live, { done, total -> if (j.state != InstallJob.State.COPYING) step(InstallJob.State.COPYING, done, total) else progress(done, total) })
            if (Archives.detectOrNull(pack) != null) {
                if (!File(d, "aberto").isFile) {
                    step(InstallJob.State.EXTRACTING, 0, 0); files.wipe(); files.mkdirs()
                    val foreign = ForeignArchives { v, m, p, keep, r -> Libarchive.read(context, v, m, p, null, keep, r) }
                    Archives.extract(pack, files, true, ArchiveLimits(d.freeBytes - RESERVE, 400_000), passwords[j.id], null, foreign, { progress(it, 0) }) { stops[j.id] != true }
                    live(); File(d, "aberto").writeText(""); pack.delete()
                }
            } else if (pack.exists()) { val name = Archives.safeName(File(j.sub.ifEmpty { Uri.parse(j.source).lastPathSegment ?: "programa.exe" }).name) ?: "programa.exe"; if (!pack.renameTo(File(files, name))) throw IOException("Não foi possível guardar $name") ; File(d, "aberto").writeText("") }
            flatten(files)
            val list = DiskFolder(files).list(); if (list.isEmpty()) throw IOException("O pacote está vazio.")
            if (main == null) main = GameFinder.guessMain(list, j.title)
        }
        // cada arquivo é lido de volta do armazenamento: uma cópia que não gravou direito não vira jogo instalado
        val known = lines(inventory); val all = DiskFolder(files).list(); val total = all.sumOf { it.size }; var seen = 0L
        step(InstallJob.State.CHECKING, 0, total)
        val fresh = File(d, "$INVENTORY.novo")
        fresh.bufferedWriter().use { w ->
            for (i in all) {
                val h = hash(File(files, i.path)) { n -> live(); seen += n; progress(seen) }; val was = known[i.path]
                if (was != null && was.hash != h) { File(files, i.path).delete(); inventory.writeText(known.values.filter { it.path != i.path }.joinToString("") { it.json() + "\n" }); throw IOException("«${i.path}» não foi gravado direito. Toque em Continuar para copiá-lo de novo.") }
                w.write(Line(i.path, i.size, i.time, h).json()); w.newLine()
            }
        }
        live(); step(InstallJob.State.INSTALLING, total, total)
        install(j, files, fresh, main, total)
        passwords.remove(j.id); save(j.copy(state = InstallJob.State.DONE, done = total, total = total, note = "")); d.listFiles()?.filter { it.name != "pedido.json" }?.forEach { it.wipe() }
    }

    private fun open(source: String): GameFolder = if (source.startsWith("content://")) TreeFolder(context, Uri.parse(source)) else DiskFolder(File(source).also { require(it.canonicalPath.startsWith(context.filesDir.canonicalPath) || it.canonicalPath.startsWith(context.cacheDir.canonicalPath)) { "pasta fora do Quil" } })

    /** Copia o que falta. Numa atualização, o que não mudou vem da versão instalada (que tem o SHA-256 anotado), e só a diferença vem da origem. */
    private fun copyFolder(j: InstallJob, from: GameFolder, items: List<GameFolder.Item>, to: File, inventory: File, live: () -> Unit, begin: (Long) -> Unit, progress: (Long) -> Unit) {
        val done = lines(inventory); val total = items.sumOf { it.size }
        val old = j.updateOf?.let { lines(File(appFolder(it), INVENTORY)) }.orEmpty(); val oldDir = j.updateOf?.let { File(context.container.repository.wwwDir(it), Wrap.FOLDER) }
        val have = items.sumOf { File(to, it.path).takeIf { f -> f.isFile }?.length() ?: 0L }; needSpace(to, total - have)
        begin(total); var copied = 0L
        val wanted = items.mapTo(HashSet()) { it.path }; to.files().filter { it.relativeTo(to).invariantSeparatorsPath !in wanted }.toList().forEach { it.delete() } // sobra de outra tentativa
        FileOutputStream(inventory, true).bufferedWriter().use { log ->
            for (i in items) {
                live(); val out = File(to, i.path); val was = done[i.path]
                if (was != null && was.size == i.size && was.time == i.time && out.length() == i.size) { copied += i.size; progress(copied); continue }
                out.parentFile?.mkdirs(); val before = old[i.path]?.takeIf { it.size == i.size && it.time == i.time }; val local = before?.let { File(oldDir, i.path) }?.takeIf { it.length() == i.size }
                var h = copy(if (local != null) local.inputStream() else from.open(i.path), out, live) { progress(copied + it) }
                if (local != null && h != before.hash) h = copy(from.open(i.path), out, live) { progress(copied + it) } // a cópia instalada estragou: vale a da origem
                if (i.size > 0 && out.length() != i.size) throw IOException("«${i.path}» mudou enquanto era copiado (${out.length()} de ${i.size} bytes).")
                if (i.time > 0) out.setLastModified(i.time)
                log.write(Line(i.path, out.length(), i.time, h).json()); log.newLine(); log.flush(); copied += out.length(); progress(copied)
            }
        }
    }

    private fun copy(input: InputStream, out: File, live: () -> Unit, progress: (Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256"); var n = 0L
        input.use { i -> FileOutputStream(out).use { o -> val b = ByteArray(1 shl 18); while (true) { live(); val r = i.read(b); if (r < 0) break; o.write(b, 0, r); md.update(b, 0, r); n += r; progress(n) }; runCatching { o.fd.sync() } } }
        return md.hex()
    }
    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }
    private fun hash(f: File, progress: (Long) -> Unit): String { val md = MessageDigest.getInstance("SHA-256"); f.inputStream().use { i -> val b = ByteArray(1 shl 18); while (true) { val r = i.read(b); if (r < 0) break; md.update(b, 0, r); progress(r.toLong()) } }; return md.hex() }
    private fun needSpace(at: File, bytes: Long) { val free = at.freeBytes; if (bytes + RESERVE > free) throw IOException("Faltam ${mb(bytes + RESERVE - free)}: o jogo precisa de ${mb(bytes)} e há ${mb(free)} livres.") }
    private fun mb(b: Long) = if (b >= 1L shl 30) "%.1f GB".format(b / 1073741824.0) else "${b / 1048576} MB"

    /** Traz o pacote para o Quil (de um arquivo da pessoa ou de um link), retomando de onde parou. */
    private fun pack(j: InstallJob, d: File, live: () -> Unit, progress: (Long, Long) -> Unit): File {
        val pack = File(d, "pacote"); if (File(d, "aberto").isFile || File(d, "inteiro").isFile) return pack
        if (j.kind == "link") {
            val part = File(d, "pacote.parte")
            DownloadFetch.run(context.container.http, DownloadRequest(j.source, emptyMap(), 30_000, resume = true, maxBytes = Long.MAX_VALUE, hasChecksum = j.sha256.isNotEmpty()), NetPolicy(allowPublic = true, allowLan = false, allowLoopback = loopback), part, { stops[j.id] == true }, {}, progress)
            if (!part.renameTo(pack)) throw IOException("Não foi possível guardar o download.")
        } else {
            val uri = Uri.parse(j.source); val size = if (uri.scheme == "content") context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1 else File(j.source).length()
            if (size > 0) needSpace(d, size)
            val from = if (uri.scheme == "content") context.contentResolver.openInputStream(uri) ?: throw IOException("Não foi possível abrir o arquivo.") else File(j.source).inputStream()
            copy(from, pack, live) { progress(it, size) }
            if (size > 0 && pack.length() != size) throw IOException("O arquivo chegou incompleto.")
        }
        if (j.sha256.isNotEmpty()) { val h = hash(pack) { live() }; if (h != j.sha256) { pack.delete(); throw IOException("O arquivo não confere com o SHA-256 informado e foi descartado.") } }
        File(d, "inteiro").writeText(""); return pack
    }

    /** Um pacote com uma pasta só dentro: a pasta é o jogo. */
    private fun flatten(files: File) { while (true) { val only = files.listFiles()?.singleOrNull()?.takeIf { it.isDirectory } ?: return; val t = File(files.parentFile, "dentro"); if (!only.renameTo(t)) return; files.delete(); if (!t.renameTo(files)) throw IOException("Não foi possível arrumar as pastas.") } }

    private suspend fun install(j: InstallJob, files: File, inventory: File, main: String?, bytes: Long) {
        val c = context.container; val stage = File(files.parentFile, "app"); stage.wipe(); stage.mkdirs()
        if (!files.renameTo(File(stage, Wrap.FOLDER))) throw IOException("Não foi possível montar o app.")
        try {
            val staged = c.stager.stageFolder(stage, j.title, "jogo." + j.gameId.replace(Regex("[^a-z0-9]+"), ".").trim('.'), main)
            // a cópia de antes já fica de reserva durante a troca; guardar outra versão de um jogo de vários GB encheria o aparelho
            if (j.updateOf != null) saves.keep(j.gameId, j.updateOf, "antes da atualização")
            if (j.updateOf != null && OpenApps.isOpen(context, j.updateOf)) throw IOException("Feche o jogo e toque em Continuar: ele não pode ser trocado enquanto está aberto.")
            val app = c.repository.install(staged.request, j.updateOf?.let { InstallMode.Update(it) } ?: InstallMode.New, emptySet(), keepVersion = false)
            val f = appFolder(app.id); f.mkdirs(); inventory.copyTo(File(f, INVENTORY), overwrite = true)
            File(f, "jogo.json").writeText(JSONObject().put("gameId", j.gameId).put("kind", j.kind).put("source", j.source).put("sub", j.sub).put("at", System.currentTimeMillis()).toString())
            store.link(j.gameId, app.id, bytes); store.record(j.gameId, app.id, CompatState.INSTALLED, "", JSONObject().put("rota", j.kind), Compat.device(context), 0, "", false)
            if (j.updateOf == null) saves.restoreKept(j.gameId, app.id)
        } catch (e: Throwable) { if (!files.exists()) File(stage, Wrap.FOLDER).renameTo(files); throw e }
    }

    // ------------------------------------------------------------------------------------------------ depois de instalado
    private fun appFolder(appId: String) = File(context.container.repository.appDir(appId), "jogo")
    /** O jogo veio desta camada? (Um programa que entrou pelo Importar comum não tem o inventário.) */
    fun origin(appId: String): JSONObject? = runCatching { JSONObject(File(appFolder(appId), "jogo.json").readText()) }.getOrNull()

    class Check(val files: Int, val bad: List<String>, val fixed: Int, val note: String)

    /** Confere cada arquivo com o SHA-256 da instalação. Com [repair], traz de novo da origem só o que está errado. */
    suspend fun check(appId: String, repair: Boolean, progress: (Long, Long) -> Unit = { _, _ -> }): Check = withContext(Dispatchers.IO) {
        val inv = lines(File(appFolder(appId), INVENTORY)); if (inv.isEmpty()) throw IOException("Este jogo não foi instalado pela biblioteca: não há com o que comparar.")
        val dir = File(context.container.repository.wwwDir(appId), Wrap.FOLDER); val total = inv.values.sumOf { it.size }; var seen = 0L
        val bad = inv.values.filter { l -> val f = File(dir, l.path); val ok = f.length() == l.size && f.isFile && hash(f) { seen += it; progress(seen, total) } == l.hash; !ok }
        if (bad.isEmpty() || !repair) return@withContext Check(inv.size, bad.map { it.path }, 0, "")
        val o = origin(appId); if (o == null || o.optString("kind") != "pasta") return@withContext Check(inv.size, bad.map { it.path }, 0, "Para consertar, instale por cima com o mesmo pacote: os saves ficam.")
        var fixed = 0; var note = ""
        val from = try { open(o.getString("source")).let { if (o.optString("sub").isEmpty()) it else it.sub(o.optString("sub")) } } catch (e: IOException) { return@withContext Check(inv.size, bad.map { it.path }, 0, e.message.orEmpty()) }
        for (l in bad) try {
            val t = File(dir, l.path + ".quil-reparo"); t.parentFile?.mkdirs(); val h = copy(from.open(l.path), t, {}) {}
            if (h == l.hash && t.renameTo(File(dir, l.path))) fixed++ else { t.delete(); note = "A origem tem outra versão de «${l.path}»: use Atualizar." }
        } catch (e: IOException) { note = e.message.orEmpty() }
        Check(inv.size, bad.map { it.path }, fixed, note)
    }

    /** Tira o jogo do aparelho. [keepSaves]: o progresso fica guardado e volta sozinho numa instalação futura. */
    suspend fun uninstall(appId: String, keepSaves: Boolean) {
        val gameId = store.byApp(appId); if (keepSaves && gameId != null) saves.keep(gameId, appId, "ao desinstalar", kept = true)
        if (OpenApps.isOpen(context, appId)) throw IOException("Feche o jogo antes de desinstalar.")
        withContext(Dispatchers.Main) { WebDataCleaner.clear(context, appId) }; com.santiovox.quilproduction.runtime.Shortcuts.disable(context, appId)
        AppCleanup.onRemove(context, appId); context.container.repository.remove(appId); store.unlink(appId)
        if (!keepSaves && gameId != null) saves.forget(gameId)
    }

    companion object {
        private const val INVENTORY = "inventario.jsonl"
        private const val RESERVE = 256L * 1024 * 1024
        const val PASSWORD = "Este pacote tem senha."
    }

    private object Wrap { const val FOLDER = com.santiovox.quilproduction.importer.Wrappers.FOLDER }
}
