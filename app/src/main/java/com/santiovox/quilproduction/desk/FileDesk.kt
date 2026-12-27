package com.santiovox.quilproduction.desk

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.ArchiveLimits
import com.santiovox.quilproduction.runtime.ArchiveModule
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.BridgeException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import com.santiovox.quilproduction.runtime.wipe

/** O que um arquivo é, para a central de arquivos escolher o ícone e o que fazer ao tocar. */
enum class FileKind { FOLDER, ARCHIVE, TEXT, DOCUMENT, IMAGE, AUDIO, VIDEO, PROGRAM, PAGE, OTHER }

/**
 * A central de arquivos do Quil (V5 AD-23). Trabalha em dois lugares: a pasta «Arquivos do Quil», que não pede permissão nenhuma, e a memória do
 * aparelho (e cartões), se a pessoa liberar no Android. Nada é executado aqui, e nenhuma operação deixa um arquivo pela metade.
 */
object FileDesk {
    class Place(val id: String, val title: String, val note: String, val dir: File)

    fun own(c: Context): File = File(c.filesDir, "arquivos").apply { mkdirs() }

    /** O Android deixa ver a memória do aparelho? No Android 10 não existe esse acesso para apps novos: lá só o seletor do sistema. */
    fun allowed(c: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 30 -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT == 29 -> false
        else -> c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
    }
    fun canAsk(): Boolean = Build.VERSION.SDK_INT != 29

    fun places(c: Context): List<Place> {
        val out = arrayListOf(Place("quil", "Arquivos do Quil", "Só o Quil vê o que está aqui.", own(c)))
        if (!allowed(c)) return out
        @Suppress("DEPRECATION") val main = Environment.getExternalStorageDirectory()
        out += Place("aparelho", "Memória do aparelho", "Fotos, downloads e documentos.", main)
        File(main, Environment.DIRECTORY_DOWNLOADS).takeIf { it.isDirectory }?.let { out += Place("downloads", "Downloads", "O que o navegador baixou.", it) }
        if (Build.VERSION.SDK_INT >= 30) c.getSystemService(StorageManager::class.java).storageVolumes.filter { it.isRemovable }.forEach { v -> v.directory?.takeIf { it.canRead() }?.let { out += Place("cartao:" + it.name, v.getDescription(c), "Cartão ou pen drive.", it) } }
        else c.getExternalFilesDirs(null).drop(1).filterNotNull().forEach { d -> File(d.path.substringBefore("/Android/")).takeIf { it.canRead() }?.let { out += Place("cartao:" + it.name, "Cartão de memória", "Cartão ou pen drive.", it) } }
        return out
    }

    private val ARCHIVES = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "tbz2", "xz", "txz", "cab", "iso", "lha", "lzh", "cpio", "jar", "cbz", "cbr", "quil", "quilpatch")
    private val TEXTS = setOf("txt", "md", "log", "csv", "tsv", "srt", "vtt", "json", "xml", "yml", "yaml", "ini", "cfg", "conf", "properties", "js", "ts", "css", "kt", "java", "py", "c", "h", "cpp", "sh", "sql", "tex")
    private val DOCUMENTS = setOf("pdf", "docx", "odt", "epub", "rtf", "pptx")

    fun kind(f: File): FileKind = if (f.isDirectory) FileKind.FOLDER else kind(f.name)
    fun kind(name: String): FileKind {
        val e = name.substringAfterLast('.', "").lowercase()
        return when {
            e in ARCHIVES || Regex("(r\\d\\d|\\d{3})").matches(e) && Regex(".*\\.(7z|zip|rar|part\\d+)\\..*|.*\\.r\\d\\d", RegexOption.IGNORE_CASE).matches(name) -> FileKind.ARCHIVE
            e == "html" || e == "htm" -> FileKind.PAGE
            e in TEXTS -> FileKind.TEXT
            e in DOCUMENTS -> FileKind.DOCUMENT
            e in setOf("exe", "msi", "bat", "cmd", "com") -> FileKind.PROGRAM
            e in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "heic", "svg") -> FileKind.IMAGE
            e in setOf("mp3", "wav", "ogg", "opus", "m4a", "aac", "flac", "mid", "midi") -> FileKind.AUDIO
            e in setOf("mp4", "mkv", "webm", "avi", "mov", "3gp") -> FileKind.VIDEO
            else -> FileKind.OTHER
        }
    }

    enum class Order(val label: String) { NAME("Nome"), DATE("Mais novos"), SIZE("Maiores"), KIND("Tipo") }

    /** Pastas primeiro; os nomes na ordem que a pessoa espera («parte 2» antes de «parte 10»). */
    fun list(dir: File, order: Order, hidden: Boolean): List<File>? {
        val all = dir.listFiles()?.filter { hidden || !it.name.startsWith(".") } ?: return null
        val byName = Comparator<File> { a, b -> natural(a.name, b.name) }
        val inside = when (order) { Order.NAME -> byName; Order.DATE -> compareByDescending<File> { it.lastModified() }.then(byName); Order.SIZE -> compareByDescending<File> { if (it.isDirectory) 0 else it.length() }.then(byName); Order.KIND -> compareBy<File> { kind(it).ordinal }.then(byName) }
        return all.sortedWith(compareByDescending<File> { it.isDirectory }.then(inside))
    }

    internal fun natural(a: String, b: String): Int {
        var i = 0; var j = 0
        while (i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                val x = a.substring(i).takeWhile { it.isDigit() }; val y = b.substring(j).takeWhile { it.isDigit() }
                val p = x.trimStart('0'); val q = y.trimStart('0')
                if (p.length != q.length) return p.length - q.length
                p.compareTo(q).let { if (it != 0) return it }
                i += x.length; j += y.length
            } else { a[i].lowercaseChar().compareTo(b[j].lowercaseChar()).let { if (it != 0) return it }; i++; j++ }
        }
        return (a.length - i) - (b.length - j)
    }

    /** «foto.jpg» -> «foto (2).jpg», se já existir; «pacote.tar.gz» -> «pacote (2).tar.gz». */
    fun free(dir: File, name: String): File {
        var f = File(dir, name); if (!f.exists()) return f
        val dot = if (name.lowercase().endsWith(".tar.gz")) name.length - 7 else name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        var n = 2; while (f.exists()) f = File(dir, name.take(dot) + " ($n)" + name.drop(dot)).also { n++ }
        return f
    }

    /** O nome que a pessoa digitou, ou o motivo de não servir. */
    fun checkName(s: String): String? = when { s.isBlank() -> "Escreva um nome."; s.length > 200 -> "O nome está comprido demais."; s == "." || s == ".." || s.any { it in "/\\:*?\"<>|" || it.code < 32 } -> "O nome não pode ter / \\ : * ? \" < > |"; else -> null }

    private fun live(go: () -> Boolean) { if (!go()) throw BridgeException("cancelled", "Cancelado") }

    /** Bytes de uma seleção, sem seguir links. */
    fun size(f: File): Long = if (Files.isSymbolicLink(f.toPath())) 0 else if (f.isDirectory) f.listFiles()?.sumOf { size(it) } ?: 0 else f.length()

    /** Copia para um nome provisório e só então troca: uma cópia interrompida não deixa meio arquivo com o nome certo. */
    fun copy(from: File, dir: File, progress: (Long) -> Unit, go: () -> Boolean): File {
        if (from.isDirectory && (dir.canonicalPath + File.separator).startsWith(from.canonicalPath + File.separator)) throw IOException("Não dá para copiar «${from.name}» para dentro dela mesma.")
        val to = free(dir, from.name); val tmp = File(dir, ".quil-copiando-" + System.nanoTime())
        try { tree(from, tmp, progress, go); if (!tmp.renameTo(to)) throw IOException("Não foi possível gravar «${to.name}» aqui."); return to } finally { if (tmp.exists()) tmp.wipe() }
    }

    private fun tree(from: File, to: File, progress: (Long) -> Unit, go: () -> Boolean) {
        live(go); if (Files.isSymbolicLink(from.toPath())) return
        if (from.isDirectory) { if (!to.mkdirs() && !to.isDirectory) throw IOException("Não foi possível criar a pasta «${from.name}»."); (from.listFiles() ?: throw IOException("O Android não deixou ler «${from.name}».")).forEach { tree(it, File(to, it.name), progress, go) } }
        else from.inputStream().use { i -> to.outputStream().use { o -> val b = ByteArray(256 * 1024); while (true) { live(go); val n = i.read(b); if (n < 0) break; o.write(b, 0, n); progress(n.toLong()) } } }
        to.setLastModified(from.lastModified())
    }

    /** Dentro do mesmo disco é só trocar o nome; entre discos, copia, confere o tamanho e só então apaga a origem. */
    fun move(from: File, dir: File, progress: (Long) -> Unit, go: () -> Boolean): File {
        if (from.parentFile?.canonicalPath == dir.canonicalPath) return from
        if (from.isDirectory && (dir.canonicalPath + File.separator).startsWith(from.canonicalPath + File.separator)) throw IOException("Não dá para mover «${from.name}» para dentro dela mesma.")
        val to = free(dir, from.name); if (from.renameTo(to)) return to
        val made = copy(from, dir, progress, go)
        if (size(made) != size(from)) { made.wipe(); throw IOException("A cópia de «${from.name}» não ficou igual; a original continua no lugar.") }
        if (!from.wipe()) throw IOException("«${from.name}» foi copiado, mas o Android não deixou apagar o original.")
        return made
    }

    /** Traz para a pasta do Quil um arquivo escolhido no seletor do Android. */
    fun bring(c: Context, uri: Uri, dir: File, progress: (Long) -> Unit, go: () -> Boolean): File {
        val name = c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }?.map { if (checkName(it.toString()) == null || it == ' ') it else '_' }?.joinToString("")?.take(180)?.ifBlank { null } ?: "arquivo"
        val tmp = File(dir, ".quil-copiando-" + System.nanoTime())
        try {
            (c.contentResolver.openInputStream(uri) ?: throw IOException("O outro app não entregou o arquivo.")).use { i -> tmp.outputStream().use { o -> val b = ByteArray(256 * 1024); while (true) { live(go); val n = i.read(b); if (n < 0) break; o.write(b, 0, n); progress(n.toLong()) } } }
            val to = free(dir, name); if (!tmp.renameTo(to)) throw IOException("Não foi possível gravar «${to.name}»."); return to
        } finally { tmp.delete() }
    }

    /** O limite é o espaço livre de agora, com uma folga para o Android. */
    fun limits(dir: File) = ArchiveLimits((generateSequence(dir) { it.parentFile }.first { it.exists() }.usableSpace - 256L * 1024 * 1024).coerceAtLeast(1L shl 20), 200_000)

    /** Endereço para outro app abrir ou para compartilhar. O que está num cartão é copiado antes: o Quil não expõe cartões inteiros. */
    fun uri(c: Context, f: File): Uri = runCatching { FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f) }.getOrElse {
        val d = File(c.cacheDir, "share").apply { mkdirs() }; val copy = File(d, f.name); f.copyTo(copy, overwrite = true); FileProvider.getUriForFile(c, c.packageName + ".fileprovider", copy)
    }

    // ------------------------------------------------------------------ o trabalho em andamento

    /** [total] 0 = não dá para saber antes. */
    class Work(val title: String, val done: Long, val total: Long, val cancelling: Boolean = false, val note: String? = null)
    /** Como terminou o último: [password] quando só falta a senha de [archive]. */
    class End(val text: String, val ok: Boolean, val at: File? = null, val password: Boolean = false, val archive: File? = null, val retry: ((String) -> Unit)? = null, val id: Long = System.nanoTime())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = MutableStateFlow<Work?>(null); private val last = MutableStateFlow<End?>(null)
    val work: StateFlow<Work?> = running
    val end: StateFlow<End?> = last
    /** Muda quando algo no disco mudou por aqui: as listas se refazem. */
    val changes = MutableStateFlow(0L)
    private var job: Job? = null; private var stop = AtomicBoolean(false)

    fun cancel() { stop.set(true); running.value?.let { running.value = Work(it.title, it.done, it.total, true) } }
    /** O passo de agora, em palavras. */
    fun note(text: String) { running.value?.let { running.value = Work(it.title, it.done, it.total, it.cancelling, text) } }
    fun seen() { last.value = null }

    /** Uma operação por vez, que continua mesmo se a pessoa sair da tela. [block] recebe quem soma os bytes e quem diz se é para continuar. */
    fun start(c: Context, title: String, total: Long = 0, retry: ((String) -> Unit)? = null, archive: File? = null, block: suspend ((Long) -> Unit, () -> Boolean) -> Pair<String, File?>): Boolean {
        synchronized(this) {
            if (running.value != null) return false
            val flag = AtomicBoolean(false); stop = flag; last.value = null; running.value = Work(title, 0, total)
            val app = c.applicationContext
            job = scope.launch {
                val held = app.container.keeper.acquire("quil:arquivos", title); var done = 0L; var shown = 0L; var end: End? = null
                try {
                    val (text, at) = block({ n -> done += n; val now = System.nanoTime(); if (now - shown > 100_000_000) { shown = now; running.value = Work(title, done, total, flag.get()) } }, { !flag.get() })
                    end = End(text, true, at)
                } catch (e: BridgeException) {
                    end = if (e.code == "cancelled") End("Cancelado. Nada foi deixado pela metade.", true) else End(e.message.orEmpty(), false, password = e.code == "password" && retry != null, archive = archive, retry = retry)
                } catch (e: Exception) { end = End(e.message ?: "Não foi possível terminar (${e.javaClass.simpleName}).", false) } catch (_: OutOfMemoryError) { end = End("Este arquivo é grande demais para a memória livre agora.", false) }
                finally { changes.value++; if (held) app.container.keeper.release("quil:arquivos"); running.value = null; last.value = end } // o resultado por último: ele oferece "tentar de novo", e isso só vale com a vez livre
            }
            return true
        }
    }

    /** Extrai para uma pasta nova com o nome do arquivo, ao lado dele. [only]: só estes itens. */
    fun extract(c: Context, archive: File, to: File, only: Set<String>? = null, password: String? = null): Boolean {
        val base = archive.name.replace(Regex("\\.(part\\d+\\.rar|tar\\.[a-z0-9]+|7z\\.\\d{3}|zip\\.\\d{3}|[^.]+)$", RegexOption.IGNORE_CASE), "").ifBlank { "conteudo" }
        val app = c.applicationContext
        return start(app, "Extraindo ${archive.name}", retry = { p -> extract(app, archive, to, only, p) }, archive = archive) { add, go ->
            val dest = free(to, base); var before = 0L
            val r = Archives.extract(archive, dest, false, limits(to), password, only, ArchiveModule.foreign(app), { add(it - before); before = it }, go)
            "${count(r.files, "arquivo extraído", "arquivos extraídos")} em «${dest.name}»." + (if (r.skipped.isNotEmpty()) " ${count(r.skipped.size, "item recusado", "itens recusados")} por apontar para fora da pasta: ${r.skipped.take(3).joinToString()}." else "") to dest
        }
    }

    fun compress(c: Context, items: List<File>, out: File, format: String, password: String?): Boolean {
        val app = c.applicationContext
        return start(app, "Criando ${out.name}") { _, go ->
            val r = Archives.create(items, out, format, ArchiveLimits(limits(out).maxBytes, 200_000), password?.takeIf { it.isNotEmpty() }, go)
            "«${out.name}» criado com ${count(r.files, "arquivo", "arquivos")}." to out
        }
    }

    fun test(c: Context, archive: File, password: String? = null): Boolean {
        val app = c.applicationContext
        return start(app, "Conferindo ${archive.name}", retry = { p -> test(app, archive, p) }, archive = archive) { _, go ->
            val r = Archives.test(archive, ArchiveLimits(Long.MAX_VALUE, 200_000), password, ArchiveModule.foreign(app), go)
            "«${archive.name}» está inteiro: ${count(r.files, "arquivo conferido", "arquivos conferidos")}." to null
        }
    }

    internal fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
}
