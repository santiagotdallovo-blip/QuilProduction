package com.santiovox.quilproduction.runtime

import android.os.Environment
import android.os.Build
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.santiovox.quilproduction.permissions.QuilPermission
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/** [doc]: arquivo escolhido pelo usuário que o app pode ler de novo e regravar enquanto estiver aberto ([FileSession.openDocument]). */
class FileInfo(val handle: String, val name: String, val size: Long, val mime: String, val doc: String? = null)
class WriteInfo(val handle: String, val name: String, val path: String?, val doc: String? = null)

/**
 * Tudo o que um app tem aberto no lado nativo: arquivos escolhidos (leitura em pedaços) e arquivos sendo
 * gravados. Os "handles" são tokens aleatórios válidos SÓ para este WebView/app; o JavaScript nunca vê
 * um caminho nem um Uri, então não há como apontar para um arquivo que o usuário não escolheu.
 */
class FileSession(private val context: Context, private val appName: String) {

    private class ReadH(
        val channel: FileChannel,
        val pfd: ParcelFileDescriptor,
        val size: Long,
        val deleteOnClose: File?,
        /** Permissão que autorizou o handle: se for revogada, o handle morre. */
        val tag: QuilPermission?,
        val name: String = "arquivo",
        val mime: String = "application/octet-stream",
    )

    private class WriteH(
        val out: OutputStream,
        val onFinish: () -> String?,
        val onAbort: () -> Unit,
        val tag: QuilPermission?,
    )

    private val reads = ConcurrentHashMap<String, ReadH>()
    private val writes = ConcurrentHashMap<String, WriteH>()
    private val random = SecureRandom()

    private fun newHandle(): String {
        val b = ByteArray(12)
        random.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    // ------------------------------------------------------------------ leitura

    fun openRead(uri: Uri): FileInfo {
        check(reads.size < MAX_HANDLES) { "Arquivos abertos demais" }
        val resolver = context.contentResolver
        var name = "arquivo"
        var size = -1L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = SafeNames.fileName(it) }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val pfd = resolver.openFileDescriptor(uri, "r") ?: throw IOException("Não foi possível abrir o arquivo")
        if (size < 0) size = pfd.statSize
        return register(pfd, name, size, resolver.getType(uri) ?: "application/octet-stream", null, QuilPermission.STORAGE_FILES)
            .let { FileInfo(it.handle, it.name, it.size, it.mime, document(uri, it.name)) }
    }

    // ------------------------------------------------------------------ documentos (o "abrir" e o "salvar" de um editor)

    private class Doc(val uri: Uri, val name: String)

    /** Os mais antigos sem uso saem primeiro: abrir muitos arquivos não pode tirar do editor o que está em uso. */
    private class Recent<T>(private val max: Int) {
        private val map = object : LinkedHashMap<String, T>(16, 0.75f, true) { override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, T>) = size > max }
        @Synchronized operator fun get(k: String): T? = map[k]
        @Synchronized fun keyOf(new: () -> String, value: T, same: (T) -> Boolean): String = map.entries.firstOrNull { same(it.value) }?.key ?: new().also { map[it] = value }
        @Synchronized fun clear() = map.clear()
    }

    private val docs = Recent<Doc>(MAX_DOCS)

    private fun document(uri: Uri, name: String): String {
        return docs.keyOf(::newHandle, Doc(uri, name)) { it.uri == uri }
    }

    // ------------------------------------------------------------------ pastas escolhidas pelo usuário (o app só enxerga o que está dentro delas)

    class Entry(val uri: Uri, val name: String, val folder: Boolean, val size: Long, val mime: String, val modified: Long)

    private val folders = Recent<Uri>(MAX_DOCS)

    private fun folder(id: String) = folders[id] ?: throw BridgeException("not_found", "Esta pasta não está mais aberta; peça para escolher de novo")
    private fun folderToken(uri: Uri) = folders.keyOf(::newHandle, uri) { it == uri }

    /** A pasta que a pessoa escolheu na tela do Android: (código, nome). */
    fun openFolder(tree: Uri): Pair<String, String> {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val name = context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        return folderToken(uri) to (name ?: "pasta")
    }

    private fun children(parent: Uri): List<Entry> {
        val out = ArrayList<Entry>()
        val d = DocumentsContract.Document.COLUMN_DOCUMENT_ID
        val columns = arrayOf(d, DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        context.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent)), columns, null, null, null)?.use { c ->
            while (c.moveToNext() && out.size < MAX_ENTRIES) {
                val mime = c.getString(2).orEmpty()
                out += Entry(DocumentsContract.buildDocumentUriUsingTree(parent, c.getString(0)), c.getString(1) ?: continue, mime == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3), mime, if (c.isNull(4)) 0 else c.getLong(4))
            }
        } ?: throw IOException("O programa que guarda esta pasta não respondeu")
        return out
    }

    fun listFolder(id: String): List<Entry> = children(folder(id))

    /** Um item da pasta pelo nome: (código da pasta ou do documento, item). Com [create], cria se faltar. */
    fun folderEntry(id: String, name: String, wantFolder: Boolean, create: Boolean): Pair<String, Entry> {
        val parent = folder(id)
        if (name.isBlank() || name == "." || name == ".." || name.length > 200 || name.any { it == '/' || it == '\\' || it < ' ' }) throw BridgeException("bad_args", "Nome inválido: $name")
        var e = children(parent).firstOrNull { it.name == name }
        if (e == null) {
            if (!create) throw BridgeException("not_found", "Não existe: $name")
            val mime = if (wantFolder) DocumentsContract.Document.MIME_TYPE_DIR else android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
            val uri = DocumentsContract.createDocument(context.contentResolver, parent, mime, name) ?: throw IOException("Esta pasta não aceita itens novos")
            // o provedor pode trocar o nome (acrescentar extensão, por exemplo): vale o que ficou gravado
            e = children(parent).firstOrNull { it.uri == uri } ?: Entry(uri, name, wantFolder, 0, mime, 0)
        }
        if (e.folder != wantFolder) throw BridgeException("type_mismatch", if (e.folder) "$name é uma pasta" else "$name é um arquivo")
        return (if (wantFolder) folderToken(e.uri) else document(e.uri, e.name)) to e
    }

    fun removeEntry(id: String, name: String, recursive: Boolean) {
        val parent = folder(id)
        val e = children(parent).firstOrNull { it.name == name } ?: throw BridgeException("not_found", "Não existe: $name")
        if (e.folder && !recursive && children(e.uri).isNotEmpty()) throw BridgeException("not_empty", "A pasta $name não está vazia")
        if (!DocumentsContract.deleteDocument(context.contentResolver, e.uri)) throw IOException("Não foi possível apagar $name")
    }

    /** Lê de novo um documento já escolhido (o conteúdo pode ter mudado). */
    fun openDocument(doc: String): FileInfo = openRead((docs[doc] ?: throw IOException("Este arquivo não está mais aberto; peça para escolher de novo")).uri)

    /** Regrava um documento já escolhido. O conteúdo novo só entra no fim, inteiro: um erro no meio não estraga o arquivo do usuário. */
    fun rewriteDocument(doc: String): WriteInfo {
        val d = docs[doc] ?: throw IOException("Este arquivo não está mais aberto; peça para escolher de novo")
        check(writes.size < MAX_HANDLES) { "Arquivos abertos demais" }
        val temp = File.createTempFile("doc", ".part", File(context.cacheDir, "documentos").apply { mkdirs() })
        val handle = newHandle()
        writes[handle] = WriteH(
            temp.outputStream(),
            onFinish = {
                try {
                    val out = context.contentResolver.openOutputStream(d.uri, "wt") ?: throw IOException("Este arquivo não aceita gravação")
                    out.use { o -> temp.inputStream().use { it.copyTo(o) } }
                } catch (e: SecurityException) {
                    throw IOException("O programa que guarda este arquivo não deixa regravar; use Salvar como")
                } finally { temp.delete() }
                null
            },
            onAbort = { temp.delete() },
            tag = QuilPermission.STORAGE_FILES,
        )
        return WriteInfo(handle, d.name, null, doc)
    }

    /** Arquivo local (foto gerada pelo Quil, arquivo do armazenamento do app...). Com [deleteOnClose], some ao fechar. */
    fun openReadFile(file: File, mime: String, deleteOnClose: Boolean = true, tag: QuilPermission? = null): FileInfo {
        check(reads.size < MAX_HANDLES) { "Arquivos abertos demais" }
        val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        return register(pfd, file.name, file.length(), mime, if (deleteOnClose) file else null, tag)
    }

    /** Abre [file] para gravação sequencial (criando as pastas). Com [append], continua do fim. */
    fun openWriteFile(file: File, append: Boolean, tag: QuilPermission? = null): WriteInfo {
        check(writes.size < MAX_HANDLES) { "Arquivos abertos demais" }
        file.parentFile?.mkdirs()
        val out = java.io.FileOutputStream(file, append)
        val handle = newHandle()
        writes[handle] = WriteH(out, onFinish = { null }, onAbort = { if (!append) runCatching { file.delete() } }, tag = tag)
        return WriteInfo(handle, file.name, null)
    }

    private fun register(pfd: ParcelFileDescriptor, name: String, size: Long, mime: String, del: File?, tag: QuilPermission?): FileInfo {
        val handle = newHandle()
        reads[handle] = ReadH(FileInputStream(pfd.fileDescriptor).channel, pfd, size, del, tag, name, mime)
        return FileInfo(handle, name, size, mime)
    }

    /** Nome, tamanho e tipo de um arquivo aberto (o Nexus os mostra à ferramenta que recebe o arquivo emprestado). null = handle inválido. */
    fun info(handle: String): FileInfo? = reads[handle]?.let { FileInfo(handle, it.name, it.size, it.mime) }

    /** Lê até [length] bytes a partir de [offset]. Devolve os bytes e se chegou ao fim. */
    fun read(handle: String, offset: Long, length: Int): Pair<ByteArray, Boolean> {
        val h = reads[handle] ?: throw IOException("handle inválido")
        val len = length.coerceIn(1, MAX_READ_BYTES)
        val buf = ByteBuffer.allocate(len)
        var pos = offset
        try {
            while (buf.hasRemaining()) {
                val n = h.channel.read(buf, pos)
                if (n < 0) break
                pos += n
            }
        } catch (e: IOException) {
            throw IOException("Este arquivo não permite leitura por partes (provedor de nuvem?)")
        }
        val bytes = buf.array().copyOf(buf.position())
        val eof = buf.hasRemaining() || (h.size in 0..pos)
        return bytes to eof
    }

    fun closeRead(handle: String) {
        reads.remove(handle)?.let { release(it) }
    }

    private fun release(h: ReadH) {
        runCatching { h.channel.close() }
        runCatching { h.pfd.close() }
        h.deleteOnClose?.delete()
    }

    // ------------------------------------------------------------------ escrita

    /** Destino escolhido pelo usuário (CreateDocument). */
    fun openWrite(uri: Uri, name: String): WriteInfo {
        check(writes.size < MAX_HANDLES) { "Arquivos abertos demais" }
        val out = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Não foi possível gravar")
        val handle = newHandle()
        writes[handle] = WriteH(
            out, onFinish = { null }, onAbort = { runCatching { context.contentResolver.delete(uri, null, null) } },
            tag = QuilPermission.STORAGE_FILES,
        )
        return WriteInfo(handle, name, null, document(uri, name))
    }

    /** Pasta Download/<App>/: MediaStore no Android 10+ (sem permissão); arquivo direto no 8 e 9 (ver [LegacyStorage]). */
    fun openDownload(rawName: String, mime: String?): WriteInfo {
        check(writes.size < MAX_HANDLES) { "Arquivos abertos demais" }
        if (Build.VERSION.SDK_INT < 29) return openDownloadLegacy(SafeNames.fileName(rawName, "download"), mime)
        val resolver = context.contentResolver
        val name = SafeNames.fileName(rawName, "download")
        val folder = SafeNames.fileName(appName, "Quil")
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, mime?.takeIf { it.matches(MIME_RE) } ?: "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/$folder")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: throw IOException("Não foi possível criar o arquivo em Download")
        val out = try {
            resolver.openOutputStream(uri) ?: throw IOException("Não foi possível gravar")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        val handle = newHandle()
        writes[handle] = WriteH(
            out,
            onFinish = {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
                val finalName = resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: name
                "Download/$folder/$finalName"
            },
            onAbort = { runCatching { resolver.delete(uri, null, null) } },
            tag = QuilPermission.STORAGE_FILES,
        )
        return WriteInfo(handle, name, "Download/$folder/$name")
    }

    private fun openDownloadLegacy(name: String, mime: String?): WriteInfo {
        LegacyStorage.check(context)
        val folder = SafeNames.fileName(appName, "Quil")
        val target = LegacyStorage.reserve("${Environment.DIRECTORY_DOWNLOADS}/$folder", name)
        val part = File(target.parentFile, ".${target.name}.part")
        val out = part.outputStream()
        val handle = newHandle()
        writes[handle] = WriteH(
            out,
            onFinish = {
                if (!part.renameTo(target)) { part.copyTo(target, overwrite = true); part.delete() }
                LegacyStorage.scan(context, target, mime)
                "Download/$folder/${target.name}"
            },
            onAbort = { part.delete(); target.delete() },
            tag = QuilPermission.STORAGE_FILES,
        )
        return WriteInfo(handle, target.name, "Download/$folder/${target.name}")
    }

    fun write(handle: String, bytes: ByteArray) {
        val h = writes[handle] ?: throw IOException("handle inválido")
        h.out.write(bytes)
    }

    /** Fecha a gravação. Com [abort], apaga o arquivo parcial. Devolve o caminho final, se houver. */
    fun finish(handle: String, abort: Boolean): String? {
        val h = writes.remove(handle) ?: throw IOException("handle inválido")
        return try {
            if (abort) {
                runCatching { h.out.close() }
                h.onAbort()
                null
            } else {
                h.out.flush()
                h.out.close()
                h.onFinish()
            }
        } catch (e: Exception) {
            h.onAbort()
            throw e
        }
    }

    /** Permissão revogada: fecha o que dependia dela (gravações incompletas são apagadas). Devolve quantos. */
    fun closeByPermission(p: QuilPermission): Int {
        val r = reads.entries.filter { it.value.tag == p }.map { it.key }
        val w = writes.entries.filter { it.value.tag == p }.map { it.key }
        r.forEach { closeRead(it) }
        w.forEach { runCatching { finish(it, abort = true) } }
        if (p == QuilPermission.STORAGE_FILES) { docs.clear(); folders.clear() }
        return r.size + w.size
    }

    /** Chamado quando o app fecha: nada fica aberto e nenhum arquivo parcial sobra. */
    fun close() {
        reads.keys.toList().forEach { closeRead(it) }
        writes.keys.toList().forEach { runCatching { finish(it, abort = true) } }
        docs.clear(); folders.clear()
    }

    companion object {
        const val MAX_HANDLES = 64
        const val MAX_DOCS = 1_000
        const val MAX_ENTRIES = 20_000
        const val MAX_READ_BYTES = 768 * 1024
        val MIME_RE = Regex("^[\\w.+-]+/[\\w.+*-]+$")

        /** Fotos antigas que sobraram de um processo encerrado. */
        fun purgeCache(context: Context) {
            val limit = System.currentTimeMillis() - 60 * 60 * 1000L
            listOf("photos", "documentos").forEach { d -> File(context.cacheDir, d).listFiles()?.filter { it.lastModified() < limit }?.forEach { it.delete() } }
        }
    }
}
