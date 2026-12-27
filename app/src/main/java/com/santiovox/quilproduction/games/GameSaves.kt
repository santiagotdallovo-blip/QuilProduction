package com.santiovox.quilproduction.games

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.OpenApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.copyTree
import com.santiovox.quilproduction.runtime.files

/** Uma foto do progresso: quando, por que, em que aparelho e quais arquivos. [kept]: não sai com a limpeza automática. */
class SavePoint(val id: String, val at: Long, val why: String, val device: String, val files: Int, val bytes: Long, val hash: String, val kept: Boolean)

/** Uma pasta em que também se grava: a do outro lado da sincronização. */
interface SaveFolder : GameFolder {
    fun write(path: String, input: InputStream)
    fun delete(path: String)
}

class DiskSaveFolder(private val root: File) : SaveFolder, GameFolder by DiskFolder(root) {
    override fun write(path: String, input: InputStream) { val f = File(root, path); f.parentFile?.mkdirs(); val t = File(f.path + ".parte"); input.use { i -> t.outputStream().use { i.copyTo(it) } }; if (!t.renameTo(f)) throw IOException("não foi possível gravar $path") }
    override fun delete(path: String) { File(root, path).delete() }
}

class TreeSaveFolder(private val context: Context, private val tree: Uri, private val base: String) : SaveFolder {
    private var folder = TreeFolder(context, tree)
    private fun full(p: String) = if (p.isEmpty()) base else "$base/$p"
    private fun uri(id: String) = DocumentsContract.buildDocumentUriUsingTree(tree, id)
    override fun list(keepGoing: () -> Boolean): List<GameFolder.Item> = if (folder.top("").none { it.first == base }) emptyList() else TreeFolder(context, tree).sub(base).list(keepGoing)
    override fun open(path: String) = folder.open(full(path))
    override fun top(path: String) = folder.top(full(path))
    override fun sub(path: String) = folder.sub(full(path))
    override fun write(path: String, input: InputStream) {
        var parent = ""; for (part in full(path).split('/').dropLast(1)) { val next = if (parent.isEmpty()) part else "$parent/$part"; if (folder.top(parent).none { it.first == part && it.second }) { DocumentsContract.createDocument(context.contentResolver, uri(folder.docId(parent)), DocumentsContract.Document.MIME_TYPE_DIR, part) ?: throw IOException("A pasta não deixou criar «$part»."); folder = TreeFolder(context, tree) }; parent = next }
        val name = path.substringAfterLast('/'); val old = folder.top(parent).firstOrNull { it.first == name }
        val target = if (old != null) uri(folder.docId("$parent/$name")) else DocumentsContract.createDocument(context.contentResolver, uri(folder.docId(parent)), "application/octet-stream", name) ?: throw IOException("A pasta não deixou gravar «$name».")
        input.use { i -> (context.contentResolver.openOutputStream(target, "wt") ?: throw IOException("A pasta não deixou gravar «$name».")).use { i.copyTo(it) } }
        folder = TreeFolder(context, tree)
    }
    override fun delete(path: String) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri(folder.docId(full(path)))) }; folder = TreeFolder(context, tree) }
}

/**
 * Progresso dos jogos (AD-15). Três coisas diferentes, que a tela nunca mistura: a cópia de segurança do Quil (leva tudo), o progresso DESTE jogo
 * (aqui, com histórico) e a nuvem da loja (a Steam Cloud só é acessível pelo programa da Steam; o Quil não finge que a alcança).
 *
 * Sincroniza com uma pasta que a pessoa escolhe (do Drive, do Syncthing, de um pendrive, compartilhada com o PC): os arquivos ficam soltos em
 * `<jogo>/saves/`, então o PC os usa sem nenhum programa. A decisão compara os dois lados com a última vez em que eram iguais. Se só um mudou, ele vale;
 * se os dois mudaram, é conflito e a pessoa escolhe. Antes de qualquer troca, o que vai ser substituído entra no histórico.
 */
class GameSaves(private val context: Context, private val store: GameStore) {
    private val root = File(context.filesDir, "jogos/saves")
    private val lock = Mutex()
    private val conflicts = MutableStateFlow<Map<String, Conflict>>(emptyMap())
    val conflictsFlow: StateFlow<Map<String, Conflict>> = conflicts

    private fun key(gameId: String) = gameId.replace(Regex("[^A-Za-z0-9-]"), "_")
    private fun home(gameId: String) = File(root, key(gameId))
    private val device get() = android.os.Build.MODEL ?: "este aparelho"
    /** Onde os programas do Windows e do DOS deixam o que gravam; um jogo feito de página usa a pasta de dados inteira. */
    private fun live(appId: String): File = File(context.container.repository.dataDir(appId), "programas").let { p -> if (p.exists() || context.container.registry.get(appId)?.runtimes?.contains("abridor") == true) p else context.container.repository.dataDir(appId) }

    private fun sha(i: InputStream): String { val md = MessageDigest.getInstance("SHA-256"); i.use { val b = ByteArray(1 shl 16); while (true) { val n = it.read(b); if (n < 0) break; md.update(b, 0, n) } }; return md.digest().joinToString("") { "%02x".format(it) } }
    private fun map(f: GameFolder): Map<String, String> = f.list().filter { !it.path.endsWith(".parte") }.associate { it.path to sha(f.open(it.path)) }.toSortedMap()
    private fun map(d: File): Map<String, String> = if (d.isDirectory) map(DiskFolder(d)) else emptyMap()
    private fun mark(m: Map<String, String>): String = sha(m.entries.joinToString("\n") { it.key + "\u0000" + it.value }.byteInputStream())

    // ------------------------------------------------------------------------------------------------ histórico
    suspend fun history(gameId: String): List<SavePoint> = withContext(Dispatchers.IO) { points(gameId) }
    private fun points(gameId: String): List<SavePoint> = home(gameId).listFiles()?.mapNotNull { d ->
        runCatching { val o = JSONObject(File(d, "salvo.json").readText()); SavePoint(d.name, o.getLong("at"), o.getString("why"), o.optString("device"), o.getInt("files"), o.getLong("bytes"), o.getString("hash"), o.optBoolean("kept")) }.getOrNull()
    }?.sortedByDescending { it.at }.orEmpty()

    /** Guarda o progresso atual no histórico. Se nada mudou desde a última foto, devolve a que já existe. */
    suspend fun keep(gameId: String, appId: String, why: String, kept: Boolean = false): SavePoint? = lock.withLock { withContext(Dispatchers.IO) { keepNow(gameId, live(appId), why, device, kept) } }

    private fun keepNow(gameId: String, from: File, why: String, who: String, kept: Boolean): SavePoint? {
        val m = map(from); if (m.isEmpty()) return null
        val hash = mark(m); val last = points(gameId)
        last.firstOrNull { it.hash == hash }?.let { p -> if (kept && !p.kept) File(home(gameId), "${p.id}/salvo.json").let { f -> f.writeText(JSONObject(f.readText()).put("kept", true).put("why", why).toString()) }; return p }
        val bytes = from.files().sumOf { it.length() }
        if (bytes + 64L * 1024 * 1024 > context.filesDir.freeBytes) throw IOException("Sem espaço para guardar o progresso antes de trocar: nada foi alterado.")
        var at = System.currentTimeMillis(); while (File(home(gameId), at.toString()).exists()) at++
        val tmp = File(home(gameId), "$at.tmp"); tmp.wipe(); from.copyTree(File(tmp, "arquivos"))
        if (mark(map(File(tmp, "arquivos"))) != hash) { tmp.wipe(); throw IOException("O jogo estava gravando. Feche o jogo e tente de novo.") }
        File(tmp, "salvo.json").writeText(JSONObject().put("at", at).put("why", why).put("device", who).put("files", m.size).put("bytes", bytes).put("hash", hash).put("kept", kept).toString())
        if (!tmp.renameTo(File(home(gameId), at.toString()))) throw IOException("Não foi possível guardar o progresso.")
        points(gameId).filter { !it.kept }.drop(KEEP).forEach { File(home(gameId), it.id).wipe() }
        return points(gameId).first { it.hash == hash }
    }

    /** Troca o progresso do jogo pelo de [folder], de uma vez só: a pasta nova é montada ao lado. */
    private fun swap(appId: String, folder: File) {
        if (running(appId)) throw IOException("Feche o jogo antes: ele gravaria por cima.")
        val to = live(appId); val next = File(to.parentFile, to.name + ".novo"); next.wipe(); next.mkdirs(); if (folder.isDirectory) folder.copyTree(next)
        val old = File(to.parentFile, to.name + ".antes"); old.wipe(); if (to.exists() && !to.renameTo(old)) throw IOException("Não foi possível trocar o progresso.")
        if (!next.renameTo(to)) { old.renameTo(to); throw IOException("Não foi possível trocar o progresso.") }
        old.wipe()
        // a cópia de trabalho do Windows de 64 bits é refeita a partir daqui
        com.santiovox.quilproduction.runtime.LinuxDistro.forgetPrograms(context, appId)
    }
    private fun running(appId: String) = OpenApps.isOpen(context, appId)

    suspend fun restore(gameId: String, appId: String, pointId: String) = lock.withLock { withContext(Dispatchers.IO) {
        require(Regex("\\d+").matches(pointId)); val d = File(home(gameId), "$pointId/arquivos"); if (!d.isDirectory) throw IOException("Este progresso não está mais guardado.")
        keepNow(gameId, live(appId), "antes de voltar", device, false); swap(appId, d)
    } }

    suspend fun restoreKept(gameId: String, appId: String): Boolean = lock.withLock { withContext(Dispatchers.IO) { val p = points(gameId).firstOrNull { it.kept } ?: return@withContext false; if (map(live(appId)).isNotEmpty()) return@withContext false; swap(appId, File(home(gameId), "${p.id}/arquivos")); true } }
    suspend fun delete(gameId: String, pointId: String) = withContext(Dispatchers.IO) { require(Regex("\\d+").matches(pointId)); File(home(gameId), pointId).wipe() }
    fun forget(gameId: String) { home(gameId).wipe(); conflicts.value -= gameId }

    // ------------------------------------------------------------------------------------------------ sincronização
    enum class Outcome { SAME, SENT, RECEIVED, CONFLICT }
    /** Os dois lados mudaram desde a última vez em que eram iguais. Nada é trocado até a pessoa decidir. */
    class Conflict(val gameId: String, val appId: String, val hereAt: Long, val hereFiles: Int, val thereAt: Long, val thereFiles: Int, val thereDevice: String, val different: List<String>)
    enum class Choice { HERE, THERE }

    private val prefs = context.getSharedPreferences("jogos-saves", Context.MODE_PRIVATE)
    fun folderUri(): Uri? = prefs.getString("pasta", null)?.let(Uri::parse)
    fun setFolder(uri: Uri?) {
        folderUri()?.let { old -> if (old != uri) runCatching { context.contentResolver.releasePersistableUriPermission(old, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } }
        if (uri != null) context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        prefs.edit().apply { if (uri == null) remove("pasta") else putString("pasta", uri.toString()) }.apply()
    }
    private fun remote(title: String): SaveFolder = TreeSaveFolder(context, folderUri() ?: throw IOException("Escolha a pasta de sincronização."), folderName(title))
    private fun baseFile(gameId: String) = File(home(gameId), "base.json")
    private fun base(gameId: String, target: String): Map<String, String>? = runCatching { JSONObject(baseFile(gameId).readText()) }.getOrNull()?.takeIf { it.optString("target") == target }?.getJSONObject("files")?.let { o -> o.keys().asSequence().associateWith { o.getString(it) }.toSortedMap() }
    private fun setBase(gameId: String, target: String, m: Map<String, String>) { home(gameId).mkdirs(); val t = File(home(gameId), "base.tmp"); t.writeText(JSONObject().put("target", target).put("at", System.currentTimeMillis()).put("files", JSONObject(m)).toString()); t.renameTo(baseFile(gameId)) }

    suspend fun sync(gameId: String, appId: String, title: String, choice: Choice? = null, to: SaveFolder? = null, target: String = folderUri().toString()): Outcome = lock.withLock { withContext(Dispatchers.IO) {
        if (running(appId)) throw IOException("Feche o jogo antes de sincronizar.")
        val side = to ?: remote(title); val here = live(appId); val mine = map(here); val all = map(side)
        val theirs = all.filterKeys { it.startsWith("saves/") && Archives.safeName(it) == it }.mapKeys { it.key.removePrefix("saves/") }.toSortedMap()
        val info = if ("quil-save.json" in all) runCatching { JSONObject(side.open("quil-save.json").use { String(it.readNBytesCompat(4 shl 20)) }) }.getOrNull() else null
        val base = base(gameId, target)
        fun done(o: Outcome, m: Map<String, String>): Outcome { setBase(gameId, target, m); conflicts.value -= gameId; return o }
        // um envio daqui que parou no meio: o outro lado não tem um progresso novo, tem um pedaço do nosso
        val half = info?.optBoolean("gravando") == true && info.optString("deviceId") == deviceId()
        if (info?.optBoolean("gravando") == true && !half) throw IOException("“${info.optString("device")}” ainda está enviando o progresso (ou parou no meio). Sincronize naquele aparelho e tente de novo.")
        if (mine == theirs && !half) return@withContext done(Outcome.SAME, mine)
        val decide = when {
            half -> Choice.HERE
            choice != null -> choice
            theirs.isEmpty() && base.isNullOrEmpty() -> Choice.HERE
            mine.isEmpty() && base.isNullOrEmpty() -> Choice.THERE
            base != null && theirs == base -> Choice.HERE
            base != null && mine == base -> Choice.THERE
            else -> null
        }
        when (decide) {
            null -> {
                val diff = (mine.keys + theirs.keys).filter { mine[it] != theirs[it] }.sorted()
                conflicts.value += gameId to Conflict(gameId, appId, here.files().maxOfOrNull { it.lastModified() } ?: 0, mine.size, info?.optLong("at") ?: side.list().maxOfOrNull { it.time } ?: 0, theirs.size, info?.optString("device").orEmpty(), diff.take(200))
                Outcome.CONFLICT
            }
            Choice.HERE -> {
                if (theirs.isNotEmpty() && theirs != base && !half) { val t = fetch(side, theirs); try { keepNow(gameId, t, "do outro lado, substituído", info?.optString("device").orEmpty(), false) } finally { t.wipe() } }
                send(side, here, mine, theirs); done(Outcome.SENT, mine)
            }
            Choice.THERE -> {
                val t = fetch(side, theirs)
                try { keepNow(gameId, here, "antes de receber o progresso de fora", device, false); swap(appId, t) } finally { t.wipe() }
                done(Outcome.RECEIVED, theirs)
            }
        }
    } }

    private fun fetch(side: SaveFolder, files: Map<String, String>): File {
        val t = File(context.cacheDir, "save-" + System.nanoTime()); t.mkdirs()
        try { for ((p, h) in files) { val f = File(t, p); f.parentFile?.mkdirs(); side.open("saves/$p").use { i -> f.outputStream().use { i.copyTo(it) } }; if (sha(f.inputStream()) != h) throw IOException("«$p» mudou enquanto era lido. Tente de novo.") } } catch (e: Throwable) { t.wipe(); throw e }
        return t
    }

    private fun send(side: SaveFolder, here: File, mine: Map<String, String>, theirs: Map<String, String>) {
        fun note(busy: Boolean) = side.write("quil-save.json", JSONObject().put("gravando", busy).put("device", device).put("deviceId", deviceId()).put("at", System.currentTimeMillis()).put("files", JSONObject(mine)).toString(1).byteInputStream())
        note(true)
        for ((p, h) in mine) if (theirs[p] != h) side.write("saves/$p", File(here, p).inputStream())
        for (p in theirs.keys - mine.keys) side.delete("saves/$p")
        val after = map(side).filterKeys { it.startsWith("saves/") }.mapKeys { it.key.removePrefix("saves/") }
        if (after != mine) throw IOException("A pasta não guardou tudo. O próximo envio termina o que faltou.")
        note(false)
    }
    private fun deviceId(): String = prefs.getString("aparelho", null) ?: java.util.UUID.randomUUID().toString().also { prefs.edit().putString("aparelho", it).commit() }

    companion object {
        private const val KEEP = 20
        fun folderName(title: String) = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]+"), " ").trim().trim('.').take(80).ifEmpty { "jogo" }
    }
}
