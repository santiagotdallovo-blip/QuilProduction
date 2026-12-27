package com.santiovox.quilproduction.runtime

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** `Quil.archive`: compactar, listar e extrair nos arquivos do app (ou no armazenamento com storage.all). */
object ArchiveModule {
    private const val DEFAULT_MAX_BYTES = 1L shl 30 // 1 GB
    private const val MAX_BYTES = 8L shl 30

    private fun limits(p: JSONObject) = ArchiveLimits(
        maxBytes = p.optLong("maxBytes", DEFAULT_MAX_BYTES).coerceIn(1024, MAX_BYTES),
        maxEntries = p.optInt("maxEntries", 20_000).coerceIn(1, 200_000),
    )

    private fun scoped(p: JSONObject, key: String, value: String, scopeKey: String = "scope") =
        JSONObject().put("scope", p.optString(scopeKey, p.optString("scope", "private"))).put(key, value)

    /** O leitor dos formatos que o Java não lê, num processo isolado por chamada. */
    fun foreign(c: android.content.Context) = ForeignArchives { volumes, mode, password, keepGoing, reader -> Libarchive.read(c, volumes, mode, password, null, keepGoing, reader) }

    private fun password(p: JSONObject) = p.optString("password", "").takeIf { it.isNotEmpty() && !p.isNull("password") }

    private fun result(r: ExtractResult) = JSONObject().put("files", r.files).put("bytes", r.bytes).put("skipped", JSONArray(r.skipped))

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["archive.list"] = BridgeMethod { ctx, p ->
            val f = FsModule.resolve(ctx, p)
            val l = limits(p)
            withContext(Dispatchers.IO) {
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                val items = Archives.list(f, l, password(p), foreign(ctx.services.context)) { isActive }
                JSONObject().put("entries", JSONArray(items.take(5000).map { JSONObject().put("name", it.name).put("size", it.size).put("isDir", it.isDir).put("encrypted", it.encrypted).put("modified", it.time) }))
                    .put("count", items.size).put("format", Archives.detect(f).name.lowercase()).put("truncated", items.size > 5000)
                    .put("encrypted", items.any { it.encrypted }).put("bytes", items.sumOf { it.size.coerceAtLeast(0) }).put("volumes", Archives.volumes(f).size)
            }
        }

        // lê tudo e confere as somas do formato, sem gravar nada
        m["archive.test"] = BridgeMethod { ctx, p ->
            val f = FsModule.resolve(ctx, p); val l = limits(p)
            withContext(Dispatchers.IO) {
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                try { result(Archives.test(f, l, password(p), foreign(ctx.services.context)) { isActive }).put("ok", true).put("format", Archives.detect(f).name.lowercase()) }
                catch (e: BridgeException) { if (e.code != "bad_archive" && e.code != "sandbox_error") throw e; JSONObject().put("ok", false).put("error", e.message) }
            }
        }

        m["archive.extract"] = BridgeMethod { ctx, p ->
            val f = FsModule.resolve(ctx, p)
            val dest = FsModule.resolve(ctx, scoped(p, "path", p.optString("to", ""), "toScope"), allowRoot = true)
            val l = limits(p)
            val overwrite = p.optBoolean("overwrite", false)
            withContext(Dispatchers.IO) {
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                checkSpace(dest)
                result(Archives.extract(f, dest, overwrite, l, password(p), p.optJSONArray("only")?.let { a -> (0 until minOf(a.length(), 10_000)).map { a.optString(it) }.toSet() }, foreign(ctx.services.context)) { isActive })
            }
        }

        m["archive.create"] = BridgeMethod { ctx, p ->
            val names = p.optJSONArray("paths")?.let { a -> (0 until minOf(a.length(), 1000)).map { a.optString(it) } }.orEmpty()
            if (names.isEmpty()) throw BridgeException("bad_args", "Informe paths")
            val sources = names.map { FsModule.resolve(ctx, scoped(p, "path", it), allowRoot = true) }
            val out: File = FsModule.resolve(ctx, scoped(p, "path", p.optString("to", ""), "toScope"))
            val format = p.optString("format", if (out.name.endsWith(".tar.gz") || out.name.endsWith(".tgz")) "tar.gz" else if (out.name.endsWith(".tar")) "tar" else if (out.name.endsWith(".7z")) "7z" else "zip")
            val l = limits(p)
            withContext(Dispatchers.IO) {
                if (out.isDirectory) throw BridgeException("is_directory", "O destino é uma pasta")
                if (out.exists() && !p.optBoolean("overwrite", false)) throw BridgeException("exists", "O destino já existe")
                checkSpace(out.parentFile ?: out)
                result(Archives.create(sources, out, format, l, password(p)) { isActive }).put("size", out.length())
            }
        }
    }

    private fun checkSpace(dir: File) {
        var d: File? = dir
        while (d != null && !d.exists()) d = d.parentFile
        if (d != null && d.usableSpace < 128L * 1024 * 1024) throw BridgeException("no_space", "Pouco espaço livre no aparelho")
    }
}
