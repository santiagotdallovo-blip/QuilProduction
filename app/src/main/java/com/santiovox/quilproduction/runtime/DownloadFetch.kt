package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.data.freeBytes
import okhttp3.Call
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * O que se sabe sobre um parcial (`<destino>.part.meta`). Só se retoma o MESMO endereço, e quando dá para garantir que o
 * arquivo do servidor não mudou: por um validador (ETag forte ou Last-Modified, enviado em `If-Range`) ou pelo SHA-256
 * que o app informou. Sem isso, juntar os pedaços poderia produzir um arquivo corrompido sem ninguém perceber.
 */
internal class PartMeta(val url: String, val validator: String?) {
    fun save(f: File) = f.writeText(JSONObject().put("url", url).put("validator", validator ?: "").toString(), Charsets.UTF_8)

    companion object {
        fun fileFor(part: File) = File(part.path + ".meta")

        fun load(f: File): PartMeta? = if (!f.isFile) null else runCatching {
            val o = JSONObject(f.readText(Charsets.UTF_8))
            PartMeta(o.getString("url"), o.optString("validator", "").ifEmpty { null })
        }.getOrNull()

        /** ETag forte; senão Last-Modified. ETag fraco (`W/`) não vale em `If-Range`. */
        fun validatorOf(etag: String?, lastModified: String?): String? =
            etag?.takeIf { it.isNotEmpty() && !it.startsWith("W/") } ?: lastModified?.takeIf { it.isNotEmpty() }

        /** Quantos bytes do parcial podem ser aproveitados (0 = recomeçar do zero). */
        fun usableBytes(part: File, url: String, hasChecksum: Boolean): Long {
            if (!part.isFile || part.length() == 0L) return 0L
            val meta = load(fileFor(part)) ?: return 0L
            return if (meta.url == url && (meta.validator != null || hasChecksum)) part.length() else 0L
        }
    }
}

internal class DownloadRequest(
    val url: String,
    val headers: Map<String, String>,
    val timeoutMs: Long,
    val resume: Boolean,
    val maxBytes: Long,
    val hasChecksum: Boolean,
    val secretHeaders: Set<String> = emptySet(),
)

/** Baixa para o arquivo parcial, retomando quando é seguro. Bloqueante: roda numa thread própria. */
internal object DownloadFetch {
    private const val FREE_SPACE_MARGIN = 64L * 1024 * 1024

    fun run(
        http: NativeHttp,
        req: DownloadRequest,
        policy: NetPolicy,
        part: File,
        cancelled: () -> Boolean,
        onCall: (Call) -> Unit,
        onProgress: (bytes: Long, total: Long) -> Unit,
    ) {
        val metaFile = PartMeta.fileFor(part)
        val ownRange = req.headers.keys.any { it.equals("range", true) }
        var attempt = 0
        while (true) {
            // Segunda tentativa = o parcial não serviu: do zero.
            val have = if (req.resume && attempt == 0) PartMeta.usableBytes(part, req.url, req.hasChecksum) else 0L
            val validator = if (have > 0) PartMeta.load(metaFile)?.validator else null
            if (have == 0L) {
                part.delete()
                metaFile.delete()
            }
            val headers = LinkedHashMap(req.headers)
            if (have > 0) {
                headers["Range"] = "bytes=$have-"
                if (validator != null) headers["If-Range"] = validator
            }
            var restart = false
            val spec = HttpRequestSpec(req.url, "GET", headers, null, req.timeoutMs, secretHeaders = req.secretHeaders)
            http.performStreaming(spec, policy, onCall = onCall) { r, _ ->
                if (r.code == 416 && have > 0) { restart = true; return@performStreaming }
                if (r.code !in 200..299) throw NetException("http_error", "O servidor respondeu ${r.code}")
                val now = PartMeta.validatorOf(r.header("ETag"), r.header("Last-Modified"))
                val append = r.code == 206 && have > 0 && r.header("Content-Range")?.startsWith("bytes $have-") == true &&
                    (validator == null || now == null || now == validator)
                if (r.code == 206 && !append) {
                    if (have > 0) { restart = true; return@performStreaming }
                    if (!ownRange) throw NetException("http_error", "O servidor devolveu um pedaço que não foi pedido (206)")
                }
                val body = r.body ?: throw NetException("network_error", "Resposta sem conteúdo")
                val start = if (append) have else 0L
                val length = body.contentLength()
                val total = if (length >= 0) start + length else -1L
                if (total > req.maxBytes) throw NetException("response_too_large", "Arquivo maior que o limite")
                if (total > 0 && total - start > (part.parentFile?.freeBytes ?: Long.MAX_VALUE) - FREE_SPACE_MARGIN) {
                    throw NetException("no_space", "Espaço insuficiente")
                }
                PartMeta(req.url, now ?: validator.takeIf { append }).save(metaFile)
                FileOutputStream(part, append).use { out ->
                    val input = body.byteStream()
                    val buf = ByteArray(128 * 1024)
                    var written = start
                    var lastEvent = 0L
                    while (true) {
                        if (cancelled()) throw NetException("cancelled", "Cancelado")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        if (written > req.maxBytes) throw NetException("response_too_large", "Arquivo maior que o limite")
                        val t = System.currentTimeMillis()
                        if (t - lastEvent >= 250) {
                            lastEvent = t
                            onProgress(written, total)
                        }
                    }
                    if (total >= 0 && written != total) throw NetException("network_error", "Download incompleto ($written de $total bytes); chame de novo para retomar")
                    onProgress(written, total)
                }
            }
            if (!restart) return
            if (attempt > 0) throw NetException("http_error", "O servidor não permitiu retomar nem recomeçar o download")
            attempt++
        }
    }
}
