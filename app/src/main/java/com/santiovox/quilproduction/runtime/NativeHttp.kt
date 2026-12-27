package com.santiovox.quilproduction.runtime

import kotlin.coroutines.resumeWithException
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.Dispatchers
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Falha "esperada" da rede nativa; [code] vai para o JavaScript. */
class NetException(val code: String, message: String) : IOException(message)

/**
 * Resolução de nomes que confere CADA endereço resolvido contra a política. É a defesa contra DNS rebinding:
 * um nome que hoje aponta para a internet e amanhã para 192.168.x.x. Se qualquer endereço não for permitido,
 * a conexão inteira é recusada (nada de "escolher só o bom").
 */
private class GuardedDns(private val policy: NetPolicy, private val cleartext: Boolean) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        for (a in all) {
            if (!policy.allows(NetGuard.classify(a), cleartext, a.isLoopbackAddress)) {
                throw BlockedHostException("$hostname resolve para um endereço não permitido")
            }
        }
        return all
    }
}

private class BlockedHostException(message: String) : UnknownHostException(message)

class HttpRequestSpec(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    val timeoutMs: Long = 30_000,
    val redirect: String = "follow", // follow | manual | error
    /** Cabeçalhos com segredos: nunca seguem um redirecionamento para outra origem. */
    val secretHeaders: Set<String> = emptySet(),
) {
    fun withHeaders(headers: Map<String, String>, secret: Set<String>) =
        HttpRequestSpec(url, method, headers, body, timeoutMs, redirect, secret)
}

/** A rede falhou, em qualquer ponto do pedido: dá para tentar de novo. O tempo total esgotado do OkHttp é InterruptedIOException; o de leitura, a filha SocketTimeoutException. */
internal fun lost(e: IOException) = when (e) {
    is NetException -> e
    is java.io.InterruptedIOException -> NetException("timeout", "Tempo esgotado")
    is UnknownHostException -> NetException("network_error", "Não foi possível resolver o endereço")
    else -> NetException("network_error", e.message?.take(160) ?: "Falha de rede")
}

/** Só as exceções que nascem na rede: um IOException qualquer pode ser do armazenamento. */
internal fun netFailure(e: Throwable): NetException? = when (e) {
    is java.net.SocketException, is java.net.ProtocolException, is java.io.InterruptedIOException, is UnknownHostException, is javax.net.ssl.SSLException -> lost(e as IOException)
    else -> null
}


class HttpResult(
    val status: Int,
    val statusText: String,
    val url: String,
    val redirected: Boolean,
    val headers: Map<String, String>,
    val body: ByteArray,
)

/**
 * Cliente HTTP do `Quil.http.fetch`. Contorna CORS e mixed content (não há origem nem cookies), por isso:
 *  - internet pública só por https; http puro apenas para a rede local (e só com `network.local`);
 *  - o próprio aparelho (loopback) e faixas reservadas nunca são permitidos;
 *  - redirecionamentos são seguidos AQUI, um a um, validando cada destino ANTES de conectar
 *    (um 302 para http://192.168.0.1 não pode furar a regra);
 *  - nomes são validados no DNS; IPs literais, antes da conexão;
 *  - sem cookies, sem cache compartilhado, tamanho de resposta limitado.
 */
class NativeHttp(
    private val base: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .build(),
) {
    private val concurrency = Semaphore(MAX_CONCURRENT)

    /** Resposta inteira em memória (limite de [MAX_RESPONSE_BYTES]). */
    fun fetch(spec: HttpRequestSpec, policy: NetPolicy, onCall: (okhttp3.Call) -> Unit = {}): HttpResult =
        perform(spec, policy, onCall) { r, redirected ->
            val bytes = if (r.request.method == "HEAD") ByteArray(0) else try { readCapped(r.body?.byteStream(), MAX_RESPONSE_BYTES) } catch (e: IOException) { throw lost(e) }
            val hdr = LinkedHashMap<String, String>()
            for (name in r.headers.names()) hdr[name.lowercase()] = r.headers.values(name).joinToString(", ")
            HttpResult(r.code, r.message.ifEmpty { "-" }, r.request.url.toString(), redirected, hdr, bytes)
        }

    /** Mesmas regras de [fetch], mas entrega a resposta a [consume] (ex.: gravar um download em disco). */
    fun <T> perform(spec: HttpRequestSpec, policy: NetPolicy, onCall: (okhttp3.Call) -> Unit = {}, consume: (okhttp3.Response, Boolean) -> T): T {
        if (!concurrency.tryAcquire()) throw NetException("too_many_requests", "Requisições simultâneas demais")
        try {
            return execute(spec, policy, consume, onCall = onCall)
        } finally {
            concurrency.release()
        }
    }

    /**
     * Para respostas longas (fluxo e download): mesmas regras de destino, sem tempo total máximo (só o de inatividade)
     * e sem ocupar as vagas do fetch. Quem chama limita a quantidade. [onCall] permite cancelar.
     */
    fun <T> performStreaming(
        spec: HttpRequestSpec,
        policy: NetPolicy,
        onCall: (okhttp3.Call) -> Unit,
        consume: (okhttp3.Response, Boolean) -> T,
    ): T = execute(spec, policy, consume, streaming = true, onCall = onCall)

    private fun <T> execute(
        spec: HttpRequestSpec,
        policy: NetPolicy,
        consume: (okhttp3.Response, Boolean) -> T,
        streaming: Boolean = false,
        onCall: (okhttp3.Call) -> Unit = {},
    ): T {
        val method = spec.method.uppercase()
        if (method !in ALLOWED_METHODS) throw NetException("bad_method", "Método não permitido: $method")
        if ((method == "GET" || method == "HEAD") && spec.body != null) {
            throw NetException("bad_request", "GET/HEAD não aceitam corpo")
        }
        if (spec.body != null && spec.body.size > MAX_REQUEST_BYTES) {
            throw NetException("body_too_large", "Corpo maior que ${MAX_REQUEST_BYTES / 1024} KB")
        }
        val timeout = spec.timeoutMs.coerceIn(1_000, 120_000)
        // A resolução de nomes depende do esquema (http só pode ir para a rede local), então o cliente é
        // montado a cada salto; o pool de conexões e o resto continuam compartilhados.
        fun clientFor(u: HttpUrl) = base.newBuilder()
            .dns(GuardedDns(policy, cleartext = u.scheme == "http"))
            .callTimeout(if (streaming) 0L else timeout, TimeUnit.MILLISECONDS)
            .readTimeout(if (streaming) maxOf(timeout, 120_000L) else timeout, TimeUnit.MILLISECONDS)
            .build()

        var url = checkUrl(spec.url, policy)
        var curMethod = method
        var curBody = spec.body
        var headers = sanitizeHeaders(spec.headers)
        var redirected = false

        for (hop in 0..MAX_REDIRECTS) {
            val request = Request.Builder().url(url).method(curMethod, requestBody(curMethod, curBody, headers))
                .apply {
                    headers.forEach { (k, v) -> header(k, v) }
                    if (headers.keys.none { it.equals("user-agent", true) }) header("User-Agent", USER_AGENT)
                }.build()

            val response = try {
                clientFor(url).newCall(request).also(onCall).execute()
            } catch (e: BlockedHostException) {
                throw NetException("network_blocked", BLOCKED_MESSAGE)
            } catch (e: IOException) {
                if (e.cause is BlockedHostException) throw NetException("network_blocked", BLOCKED_MESSAGE)
                throw lost(e)
            }

            response.use { r ->
                val code = r.code
                val location = r.header("Location")
                val isRedirect = code in setOf(301, 302, 303, 307, 308) && location != null
                if (isRedirect && spec.redirect == "follow") {
                    if (hop == MAX_REDIRECTS) throw NetException("too_many_redirects", "Redirecionamentos demais")
                    val next = r.request.url.resolve(location!!) ?: throw NetException("bad_redirect", "Redirecionamento inválido")
                    val checked = checkUrl(next.toString(), policy)
                    if (code == 303 || ((code == 301 || code == 302) && curMethod == "POST")) {
                        curMethod = if (curMethod == "HEAD") "HEAD" else "GET"
                        curBody = null
                        headers = headers.filterKeys { !it.equals("content-type", true) }
                    }
                    if (!checked.host.equals(url.host, true) || checked.port != url.port || checked.scheme != url.scheme) {
                        // Outra origem: não leva credenciais (Authorization, Cookie e chaves de API customizadas).
                        headers = headers.filterKeys { k -> !isCredentialHeader(k) && spec.secretHeaders.none { it.equals(k, true) } }
                    }
                    url = checked
                    redirected = true
                    return@use
                }
                if (isRedirect && spec.redirect == "error") throw NetException("redirect_blocked", "Redirecionamento recusado")

                return consume(r, redirected)
            }
        }
        throw NetException("too_many_redirects", "Redirecionamentos demais")
    }

    /** Em quais classes de rede [host] cai (resolve o DNS se for um nome). Bloqueante: chame fora da thread principal. */
    fun classify(host: String): Set<NetClass> {
        val literal = NetGuard.literalAddress(host)
        if (literal != null) return setOf(NetGuard.classify(literal))
        val h = host.lowercase()
        if (h == "localhost" || h.endsWith(".localhost") || h.endsWith(".invalid")) return setOf(NetClass.NEVER)
        return try {
            Dns.SYSTEM.lookup(host).map { NetGuard.classify(it) }.toSet()
        } catch (_: UnknownHostException) {
            throw NetException("network_error", "Não foi possível resolver o endereço")
        }
    }

    /**
     * WebSocket cliente com as MESMAS regras de destino do fetch (ws:// só para a rede local, wss:// para a internet;
     * cada endereço resolvido é conferido). Sem tempo limite de leitura; ping a cada 30 s.
     */
    fun webSocket(url: String, policy: NetPolicy, headers: Map<String, String>, listener: WebSocketListener): WebSocket {
        val httpForm = when {
            url.startsWith("wss://", ignoreCase = true) -> "https://" + url.substring(6)
            url.startsWith("ws://", ignoreCase = true) -> "http://" + url.substring(5)
            else -> throw NetException("bad_url", "Use ws:// ou wss://")
        }
        val checked = checkUrl(httpForm, policy)
        val client = base.newBuilder()
            .dns(GuardedDns(policy, cleartext = checked.scheme == "http"))
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
        val request = Request.Builder().url(checked).apply {
            sanitizeHeaders(headers).forEach { (k, v) -> header(k, v) }
        }.build()
        return client.newWebSocket(request, listener)
    }

    private fun checkUrl(raw: String, policy: NetPolicy): HttpUrl {
        val url = raw.toHttpUrlOrNull() ?: throw NetException("bad_url", "URL inválida")
        val cleartext = url.scheme == "http"
        val host = url.host
        val toSelf = policy.allowLoopback && NetAccess.isLoopbackHost(host)
        // http puro nunca vai para a internet pública. Sem network.local (nem network.loopback), nem tentamos.
        if (cleartext && !policy.allowLan && !toSelf) {
            throw NetException("cleartext_blocked", "Só https é permitido para a internet (http só na rede local, com network.local, ou no próprio aparelho, com network.loopback)")
        }
        if (host.equals("localhost", true) || host.endsWith(".localhost", true) || host.endsWith(".invalid", true)) {
            if (!policy.allowLoopback) throw NetException("network_blocked", BLOCKED_MESSAGE)
        }
        val literal = NetGuard.literalAddress(host)
        if (literal != null) {
            if (!policy.allows(NetGuard.classify(literal), cleartext, literal.isLoopbackAddress)) {
                throw NetException(if (cleartext && NetGuard.classify(literal) == NetClass.PUBLIC) "cleartext_blocked" else "network_blocked", BLOCKED_MESSAGE)
            }
        }
        return url
    }

    private fun requestBody(method: String, body: ByteArray?, headers: Map<String, String>): RequestBody? {
        val needsBody = method in BODY_REQUIRED_METHODS // o OkHttp recusa estes métodos sem corpo (ex.: PROPPATCH)
        if (body == null) return if (needsBody) ByteArray(0).toRequestBody(null) else null
        val type = headers.entries.firstOrNull { it.key.equals("content-type", true) }?.value
        return body.toRequestBody((type ?: "application/octet-stream").toMediaTypeOrNull())
    }

    private fun readCapped(input: InputStream?, cap: Int): ByteArray {
        input ?: return ByteArray(0)
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        input.use {
            while (true) {
                val n = it.read(buf)
                if (n < 0) break
                if (out.size() + n > cap) throw NetException("response_too_large", "Resposta maior que ${cap / 1024 / 1024} MB")
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    companion object {
        const val USER_AGENT = "Quil/3.0 (Android)"
        const val BLOCKED_MESSAGE =
            "Destino bloqueado pela política de rede do app: internet pública exige network.internet (só https), " +
            "rede local exige network.local, e o próprio aparelho (localhost) exige network.loopback"
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        const val MAX_REQUEST_BYTES = 700 * 1024
        private const val MAX_REDIRECTS = 10
        private const val MAX_CONCURRENT = 4
        // Inclui os de WebDAV/CalDAV/CardDAV (Nextcloud, Synology, servidores de agenda e contatos).
        private val ALLOWED_METHODS = setOf(
            "GET", "HEAD", "POST", "PUT", "PATCH", "DELETE", "OPTIONS",
            "PROPFIND", "PROPPATCH", "MKCOL", "COPY", "MOVE", "LOCK", "UNLOCK", "REPORT", "SEARCH", "MKCALENDAR",
        )
        private val BODY_REQUIRED_METHODS = setOf("POST", "PUT", "PATCH", "PROPPATCH", "REPORT")
        private val FORBIDDEN_HEADERS = setOf(
            "host", "content-length", "connection", "transfer-encoding", "upgrade", "te", "trailer",
            "expect", "keep-alive", "proxy-authorization", "proxy-connection",
        )

        /** Cabeçalhos que carregam credencial e não podem seguir um redirecionamento para outra origem. */
        fun isCredentialHeader(name: String): Boolean {
            val n = name.lowercase()
            return n == "authorization" || n == "cookie" || n == "proxy-authorization" ||
                n.startsWith("x-api") || n.endsWith("-key") || n.endsWith("-token") || n.contains("secret") || n.contains("auth")
        }

        fun sanitizeHeaders(input: Map<String, String>): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for ((k, v) in input) {
                val name = k.trim()
                if (name.isEmpty() || name.length > 100 || name.lowercase() in FORBIDDEN_HEADERS) continue
                if (name.any { it.code <= 32 || it.code >= 127 || it == ':' }) continue
                if (v.length > 4096 || v.any { it == '\r' || it == '\n' || it == '\u0000' }) continue
                out[name] = v
            }
            return out
        }
    }
}

/** Executa um pedido bloqueante de forma cancelável: cancelar a corrotina (ex.: revogação) derruba a conexão. */
suspend fun <T> cancellableHttp(block: (onCall: (okhttp3.Call) -> Unit) -> T): T = suspendCancellableCoroutine { c ->
    val current = java.util.concurrent.atomic.AtomicReference<okhttp3.Call?>()
    c.invokeOnCancellation { current.get()?.cancel() }
    Dispatchers.IO.asExecutor().execute {
        try {
            c.resume(block { call -> current.set(call); if (!c.isActive) call.cancel() })
        } catch (e: Throwable) {
            c.resumeWithException(e)
        }
    }
}

