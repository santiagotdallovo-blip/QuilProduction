package com.santiovox.quilproduction.games

import com.santiovox.quilproduction.runtime.isLink
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.santiovox.quilproduction.runtime.Archives
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** Uma pasta de onde um jogo é copiado: escolhida pela pessoa (SAF) ou um caminho do próprio Quil. */
interface GameFolder {
    class Item(val path: String, val size: Long, val time: Long)

    fun list(keepGoing: () -> Boolean = { true }): List<Item>
    fun open(path: String): InputStream
    /** Os nomes do primeiro nível, sem descer: basta para reconhecer o que a pasta é. */
    fun top(path: String = ""): List<Pair<String, Boolean>>
    fun sub(path: String): GameFolder
}

class DiskFolder(private val root: File) : GameFolder {
    override fun list(keepGoing: () -> Boolean) = root.walkTopDown().onEnter { keepGoing() && (it == root || !it.isLink()) }.filter { it.isFile && !it.isLink() }.map { GameFolder.Item(it.relativeTo(root).invariantSeparatorsPath, it.length(), it.lastModified()) }.toList()
    override fun open(path: String): InputStream = FileInputStream(File(root, path))
    override fun top(path: String) = File(root, path).listFiles()?.map { it.name to it.isDirectory }.orEmpty()
    override fun sub(path: String) = DiskFolder(File(root, path))
}

/** Pasta do Android escolhida no seletor do sistema. Lê pelos identificadores de documento, uma consulta por pasta. */
class TreeFolder(private val context: Context, private val tree: Uri, private val rootId: String = DocumentsContract.getTreeDocumentId(tree)) : GameFolder {
    private class Doc(val id: String, val name: String, val dir: Boolean, val size: Long, val time: Long)
    private val ids = HashMap<String, String>().apply { put("", rootId) }

    private fun children(id: String): List<Doc> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
        val c = try { context.contentResolver.query(uri, arrayOf("document_id", "_display_name", "mime_type", "_size", "last_modified"), null, null, null) } catch (e: SecurityException) { throw IOException("O acesso à pasta expirou. Escolha a pasta de novo.") } ?: throw IOException("A pasta não respondeu.")
        return c.use { generateSequence { if (it.moveToNext()) Doc(it.getString(0), it.getString(1) ?: "", it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, it.getLong(3), it.getLong(4)) else null }.toList() }
    }

    internal fun docId(path: String) = idOf(path)

    private fun idOf(path: String): String {
        ids[path]?.let { return it }
        val parent = idOf(path.substringBeforeLast('/', "")); val name = path.substringAfterLast('/')
        children(parent).forEach { ids[(path.substringBeforeLast('/', "") + "/" + it.name).trimStart('/')] = it.id }
        return ids[path] ?: throw IOException("«$name» não está mais na pasta.")
    }

    override fun list(keepGoing: () -> Boolean): List<GameFolder.Item> {
        val out = ArrayList<GameFolder.Item>(); val queue = ArrayDeque(listOf("" to rootId))
        while (queue.isNotEmpty()) {
            if (!keepGoing()) throw InstallStopped()
            val (path, id) = queue.removeFirst()
            for (d in children(id)) { val p = if (path.isEmpty()) d.name else "$path/${d.name}"; ids[p] = d.id; if (d.dir) queue += p to d.id else out += GameFolder.Item(p, d.size, d.time) }
        }
        return out
    }

    override fun open(path: String): InputStream = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, idOf(path))) ?: throw IOException("Não foi possível abrir «$path».")
    override fun top(path: String) = runCatching { children(idOf(path)).map { it.name to it.dir } }.getOrDefault(emptyList())
    override fun sub(path: String) = TreeFolder(context, tree, idOf(path))
}

/** Um jogo encontrado numa pasta: de que loja é, como se chama e qual é o programa principal, quando os arquivos dizem. */
class FoundGame(val shop: Shop, val shopId: String, val title: String, val path: String, val bytes: Long, val main: String?, val complete: Boolean)

object GameFinder {
    private val NOT_MAIN = Regex("(^|/)([^/]*(setup|install|redist|crash|report|unins|update|patch|config|vc_?redist|dxsetup|dotnet|oalinst|helper|service|cef|webhelper)[^/]*)$", RegexOption.IGNORE_CASE)

    private fun text(f: GameFolder, path: String, max: Int = 512 * 1024): String? = runCatching { f.open(path).use { String(it.readNBytesCompat(max), Charsets.UTF_8).removePrefix("\uFEFF") } }.getOrNull()

    /** Aceita a pasta da Steam inteira, a `steamapps`, a de um jogo da GOG ou da Epic, uma pasta com vários jogos ou um jogo solto. */
    fun find(folder: GameFolder, name: String): List<FoundGame> {
        val top = folder.top(); val names = top.associate { it.first.lowercase() to it.first }
        names["steamapps"]?.let { steam(folder, "$it/").ifEmpty { null } }?.let { return it }
        steam(folder, "").ifEmpty { null }?.let { return it }
        one(folder, "", name)?.let { return listOf(it) }
        // uma pasta de jogos: um por subpasta que se reconheça
        val inside = top.filter { it.second && !it.first.startsWith(".") }.take(400).mapNotNull { one(folder, it.first, it.first) }
        if (inside.isNotEmpty()) return inside
        return if (top.any { !it.second }) listOf(FoundGame(Shop.LOCAL, slug(name), name, "", 0, null, true)) else emptyList()
    }

    private fun steam(folder: GameFolder, prefix: String): List<FoundGame> = folder.top(prefix.trimEnd('/')).filter { !it.second && Regex("appmanifest_\\d+\\.acf").matches(it.first) }.mapNotNull { (file, _) ->
        val app = text(folder, prefix + file)?.let { runCatching { Vdf.parse(it)["AppState"] }.getOrNull() } ?: return@mapNotNull null
        val dir = app.string("installdir")?.takeIf { Archives.safeName(it) == it && '/' !in it } ?: return@mapNotNull null
        val id = app.string("appid")?.takeIf { it.all(Char::isDigit) } ?: return@mapNotNull null
        if (id == "228980") return@mapNotNull null // "Steamworks Common Redistributables" não é um jogo
        val path = "${prefix}common/$dir"; if (folder.top(path).isEmpty()) return@mapNotNull null
        FoundGame(Shop.STEAM, id, app.string("name").orEmpty(), path, app.string("SizeOnDisk")?.toLongOrNull() ?: 0, null, ((app.string("StateFlags")?.toIntOrNull() ?: 4) and 4) != 0)
    }

    private fun one(folder: GameFolder, path: String, name: String): FoundGame? {
        val top = folder.top(path); val p = if (path.isEmpty()) "" else "$path/"
        top.firstOrNull { Regex("goggame-\\d+\\.info", RegexOption.IGNORE_CASE).matches(it.first) }?.let { (f, _) ->
            val o = text(folder, p + f)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return@let
            val tasks = o.optJSONArray("playTasks"); val play = tasks?.let { t -> (0 until t.length()).map { t.getJSONObject(it) }.let { l -> l.firstOrNull { it.optBoolean("isPrimary") } ?: l.firstOrNull() } }
            return FoundGame(Shop.GOG, o.optString("rootGameId").ifEmpty { o.optString("gameId") }.ifEmpty { slug(name) }, o.optString("name").ifEmpty { name }, path, 0, play?.optString("path")?.replace('\\', '/')?.takeIf { it.isNotEmpty() && Archives.safeName(it) == it }, true)
        }
        if (top.any { it.second && it.first == ".egstore" }) {
            val id = folder.top("$p.egstore").firstOrNull { it.first.endsWith(".mancpn") }?.let { text(folder, "$p.egstore/${it.first}") }?.let { runCatching { JSONObject(it).optString("AppName") }.getOrNull() }
            return FoundGame(Shop.EPIC, id?.ifEmpty { null } ?: slug(name), name, path, 0, null, folder.top("$p.egstore").none { it.first.equals("bps", true) || it.first.equals("Pending", true) })
        }
        if (top.any { !it.second && Regex(".*\\.(exe|bat|com)", RegexOption.IGNORE_CASE).matches(it.first) }) return FoundGame(Shop.LOCAL, slug(name), name, path, 0, null, true)
        return null
    }

    private fun slug(s: String) = com.santiovox.quilproduction.data.LibraryView.fold(s).replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60).ifEmpty { "jogo" }

    /** O executável que mais parece ser o jogo: nome parecido com o título, perto da raiz, maior; nunca instalador, atualizador ou relatório de falha. */
    fun guessMain(items: List<GameFolder.Item>, title: String): String? {
        val exes = items.filter { it.path.endsWith(".exe", true) && !NOT_MAIN.containsMatchIn(it.path) }; if (exes.isEmpty()) return null
        val want = com.santiovox.quilproduction.data.LibraryView.fold(title).filter { it.isLetterOrDigit() }
        fun score(i: GameFolder.Item): Double {
            val n = com.santiovox.quilproduction.data.LibraryView.fold(i.path.substringAfterLast('/').dropLast(4)).filter { it.isLetterOrDigit() }
            val initials = title.split(' ', ':', '-').filter { it.isNotEmpty() }.joinToString("") { it.take(1) }.lowercase()
            val same = when { n.isEmpty() -> 0.0; n == want -> 6.0; want.startsWith(n) && n.length > 2 || n.startsWith(want) && want.length > 2 -> 4.0; n.contains(want) || want.contains(n) && n.length > 3 -> 3.0; n == initials && n.length > 1 -> 3.0; else -> 0.0 }
            return same - i.path.count { it == '/' } * 0.8 + Math.log10(i.size.coerceAtLeast(1).toDouble()) * 0.4 - (if ("launcher" in n) 1.0 else 0.0)
        }
        return exes.maxByOrNull(::score)?.path
    }
}
