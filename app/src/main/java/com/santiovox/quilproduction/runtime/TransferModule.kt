package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Uma transferência em andamento; fechar cancela a chamada de rede. */
internal class TransferStream(private val release: () -> Unit) : Closeable {
    val call = AtomicReference<Call?>()

    @Volatile
    var cancelled = false

    override fun close() {
        cancelled = true
        call.get()?.cancel()
        release()
    }
}

/**
 * Transferências longas:
 *  - `http.stream`: resposta em fluxo (SSE, APIs de IA, arquivos médios) com as mesmas regras de rede do fetch;
 *  - `download.start`: download grande para um arquivo, com retomada, progresso, cancelamento e verificação SHA-256.
 */
object TransferModule {
    private const val MAX_STREAMS_PER_APP = 4
    private const val MAX_DOWNLOADS_PER_APP = 4
    private const val MAX_STREAM_BYTES = 256L * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 16L * 1024 * 1024 * 1024
    private val streams = ConcurrentHashMap<String, AtomicInteger>()
    private val downloads = ConcurrentHashMap<String, AtomicInteger>()

    private fun slot(map: ConcurrentHashMap<String, AtomicInteger>, appId: String, max: Int): () -> Unit {
        val c = map.getOrPut(appId) { AtomicInteger() }
        if (c.incrementAndGet() > max) {
            c.decrementAndGet()
            throw BridgeException("busy", "No máximo $max transferências deste tipo ao mesmo tempo")
        }
        val once = java.util.concurrent.atomic.AtomicBoolean()
        return { if (once.compareAndSet(false, true)) c.decrementAndGet() }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["http.stream"] = BridgeMethod { ctx, p ->
            val raw = HttpRequests.parse(p)
            val url = raw.url.toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida")
            NetAccess.throttle(ctx.app.id)
            val route = NetAccess.routeFor(ctx, url.host, cleartext = url.scheme == "http")
            val spec = SecretsModule.inject(ctx, raw)
            val release = slot(streams, ctx.app.id, MAX_STREAMS_PER_APP)
            val sid = ctx.streams.newId("hs")
            val hub = ctx.streams
            val stream = TransferStream(release)
            hub.registerOrClose(sid, stream, route.permission)
            val head = CompletableDeferred<JSONObject>()
            val http = ctx.services.http
            thread(isDaemon = true, name = "quil-http-stream") {
                try {
                    http.performStreaming(spec, route.policy, onCall = { stream.call.set(it); if (stream.cancelled) it.cancel() }) { r, redirected ->
                        val headers = JSONObject()
                        for (name in r.headers.names()) headers.put(name.lowercase(), r.headers.values(name).joinToString(", "))
                        head.complete(
                            JSONObject().put("status", r.code).put("statusText", r.message.ifEmpty { "-" })
                                .put("url", r.request.url.toString()).put("redirected", redirected).put("headers", headers),
                        )
                        val input = r.body?.byteStream() ?: return@performStreaming
                        val buf = ByteArray(32 * 1024)
                        var total = 0L
                        while (!stream.cancelled) {
                            val n = input.read(buf) // devolve assim que chega algo (bom para SSE)
                            if (n < 0) break
                            total += n
                            if (total > MAX_STREAM_BYTES) throw NetException("response_too_large", "Fluxo maior que 256 MB: use Quil.download")
                            hub.emitBytes(sid, "http.chunk", JSONObject(), buf, n)
                        }
                    }
                    hub.emit(sid, "http.end")
                } catch (e: Exception) {
                    val code = (e as? NetException)?.code ?: "network_error"
                    val message = e.message?.take(160) ?: "Falha de rede"
                    if (!head.completeExceptionally(BridgeException(code, message))) {
                        hub.emit(sid, "http.error", JSONObject().put("code", code).put("message", message))
                    }
                } finally {
                    head.completeExceptionally(BridgeException("cancelled", "Cancelado"))
                    release()
                    hub.close(sid)
                }
            }
            try {
                head.await().put("sid", sid)
            } catch (e: Throwable) {
                hub.close(sid)
                throw e
            }
        }

        m["download.start"] = BridgeMethod { ctx, p ->
            val urlText = p.optString("url", "")
            val url = urlText.toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida")
            NetAccess.throttle(ctx.app.id)
            val route = NetAccess.routeFor(ctx, url.host, cleartext = url.scheme == "http")
            val expected = p.optString("sha256", "").lowercase().takeIf { it.isNotEmpty() }
            if (expected != null && !Regex("[0-9a-f]{64}").matches(expected)) throw BridgeException("bad_args", "sha256 deve ter 64 caracteres hexadecimais")
            val publicName = p.optString("downloadName", "").takeIf { it.isNotEmpty() }
            val maxBytes = p.optLong("maxBytes", MAX_DOWNLOAD_BYTES).coerceIn(1, MAX_DOWNLOAD_BYTES)
            val context = ctx.services.context
            val target: File
            if (publicName != null) {
                NetAccess.need(ctx, QuilPermission.STORAGE_FILES)
                LegacyStorage.ensure(ctx)
                val name = SafeNames.fileName(publicName, "download")
                val key = MessageDigest.getInstance("SHA-256").digest("$urlText|$name".toByteArray())
                    .joinToString("") { "%02x".format(it) }.take(24)
                target = File(File(context.cacheDir, "downloads/${ctx.app.id}").apply { mkdirs() }, "$key-$name")
            } else {
                target = FsModule.resolve(ctx, JSONObject().put("scope", p.optString("scope", "private")).put("path", p.optString("path", "")))
                if (target.isDirectory) throw BridgeException("is_directory", "O destino é uma pasta")
            }
            val typed = LinkedHashMap<String, String>()
            p.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> (h.opt(k) as? String)?.let { v -> typed[k] = v } } }
            val injected = SecretsModule.inject(ctx, HttpRequestSpec(urlText, headers = typed))
            val headers = injected.headers
            val resume = p.optBoolean("resume", true)
            val release = slot(downloads, ctx.app.id, MAX_DOWNLOADS_PER_APP)
            val sid = ctx.streams.newId("dl")
            val hub = ctx.streams
            // Continua com o Quil em segundo plano só se o usuário já permitiu "background" (com a notificação fixa).
            val keeperKey = "${ctx.app.id}:dl:$sid"
            val keeper = ctx.services.keeper
            if (ctx.gate.peek(QuilPermission.BACKGROUND) == PermState.ALLOW) keeper.acquire(keeperKey, "Download: ${target.name}")
            val done = { release(); keeper.release(keeperKey) }
            val stream = TransferStream { done() }
            // Download para a pasta pública depende também de storage.files: revogar qualquer uma cancela.
            val also = if (publicName != null) arrayOf(QuilPermission.STORAGE_FILES) else emptyArray()
            hub.registerOrClose(sid, stream, route.permission, *also)
            ctx.audit("download", "${url.host}${url.encodedPath.take(120)}")

            val http = ctx.services.http
            val files = ctx.files
            thread(isDaemon = true, name = "quil-download") {
                val part = File(target.path + ".part")
                try {
                    target.parentFile?.mkdirs()
                    DownloadFetch.run(
                        http, DownloadRequest(urlText, headers, p.optLong("timeout", 60_000), resume, maxBytes, expected != null, injected.secretHeaders),
                        route.policy, part,
                        cancelled = { stream.cancelled },
                        onCall = { stream.call.set(it); if (stream.cancelled) it.cancel() },
                    ) { written, total -> hub.emit(sid, "download.progress", JSONObject().put("bytes", written).put("total", total)) }
                    val digest = CryptoModule.hashFile(part, "SHA-256")
                    if (expected != null && digest != expected) {
                        part.delete()
                        PartMeta.fileFor(part).delete()
                        throw NetException("integrity", "SHA-256 diferente do esperado")
                    }
                    val size = part.length()
                    val path: String
                    if (publicName != null) {
                        if (stream.cancelled || ctx.gate.peek(QuilPermission.STORAGE_FILES) != PermState.ALLOW) {
                            throw NetException("permission_denied", "Permissão 'storage.files' revogada antes de publicar o arquivo")
                        }
                        val w = files.openDownload(publicName, MimeTypes.forName(publicName))
                        try {
                            part.inputStream().use { input ->
                                val buf = ByteArray(256 * 1024)
                                while (true) { val n = input.read(buf); if (n < 0) break; files.write(w.handle, buf.copyOf(n)) }
                            }
                            path = files.finish(w.handle, abort = false) ?: w.path ?: publicName
                        } catch (e: Exception) {
                            runCatching { files.finish(w.handle, abort = true) }
                            throw e
                        }
                        part.delete()
                    } else {
                        if (target.exists() && !target.delete()) throw NetException("io_error", "Não foi possível substituir o arquivo")
                        if (!part.renameTo(target)) throw NetException("io_error", "Não foi possível finalizar o arquivo")
                        path = p.optString("path")
                    }
                    PartMeta.fileFor(part).delete()
                    hub.emit(sid, "download.done", JSONObject().put("path", path).put("bytes", size).put("sha256", digest))
                } catch (e: Exception) {
                    val code = if (stream.cancelled) "cancelled" else (e as? NetException)?.code ?: (e as? BridgeException)?.code
                        ?: if (e is IOException) "network_error" else "internal"
                    hub.emit(
                        sid, "download.error",
                        JSONObject().put("code", code).put("message", e.message?.take(200) ?: "Falha")
                            .put("resumable", PartMeta.usableBytes(part, urlText, expected != null) > 0),
                    )
                } finally {
                    done()
                    hub.close(sid)
                }
            }
            JSONObject().put("sid", sid)
        }

        m["download.discard"] = BridgeMethod { ctx, p ->
            val f = FsModule.resolve(ctx, JSONObject().put("scope", p.optString("scope", "private")).put("path", p.optString("path", "")))
            JSONObject().put(
                "removed",
                withContext(Dispatchers.IO) {
                    val part = File(f.path + ".part")
                    PartMeta.fileFor(part).delete()
                    part.delete()
                },
            )
        }
    }
}
