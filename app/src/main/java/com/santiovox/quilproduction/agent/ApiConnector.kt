package com.santiovox.quilproduction.agent

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit

/**
 * Chama uma API descrita por OpenAPI. Leituras se recuperam sozinhas (queda de rede, 429 e 503 com espera curta); o que escreve nunca é repetido, porque
 * o primeiro pedido pode ter chegado. A chave entra só aqui, não segue redirecionamento e nunca aparece na resposta nem no erro.
 */
class ApiConnector(private val base: String, private val auth: OpenApi.Auth, private val key: () -> String?, private val sleep: (Long) -> Unit = Thread::sleep) {
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).callTimeout(120, TimeUnit.SECONDS)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).dns(Endpoint.dnsFor(base.startsWith("http://", true))).build()

    fun call(op: OpenApi.Op, args: JSONObject): JSONObject {
        val p = OpenApi.prepare(op, base, args)
        var tries = 0
        while (true) {
            val r = try { once(p) } catch (e: IOException) {
                if (op.reads && tries < RETRIES) { sleep(WAITS[tries++]); continue }
                throw AgentException("network", (e.message ?: "sem resposta") + if (op.reads) "" else ". O pedido pode ter chegado ao servidor: confira antes de repetir")
            }
            if (r.status in listOf(429, 503) && op.reads && tries < RETRIES && r.wait <= MAX_WAIT_S) { sleep((r.wait * 1000).coerceAtLeast(WAITS[tries])); tries++; continue }
            return finish(r)
        }
    }

    private class Raw(val status: Int, val type: String, val text: String, val cut: Boolean, val wait: Long, val link: String, val location: String)

    private fun once(p: OpenApi.Prepared): Raw {
        val k = key().orEmpty()
        val url = if (auth.kind == "query" && k.isNotEmpty()) p.url + (if ('?' in p.url) "&" else "?") + java.net.URLEncoder.encode(auth.name, "UTF-8") + "=" + java.net.URLEncoder.encode(k, "UTF-8") else p.url
        val b = Request.Builder().url(url).header("Accept", "application/json, text/*;q=0.8, */*;q=0.1"); p.headers.forEach { (n, v) -> b.header(n, v) }
        if (k.isNotEmpty()) when (auth.kind) {
            "bearer" -> b.header("Authorization", "Bearer $k")
            "basic" -> b.header("Authorization", "Basic " + Base64.getEncoder().encodeToString(k.toByteArray()))
            "header" -> b.header(auth.name, k)
        }
        val body: RequestBody? = p.body?.toRequestBody(p.type!!.toMediaType()) ?: if (p.method in listOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody(null) else null
        http.newCall(b.method(p.method, body).build()).execute().use { r ->
            val type = r.header("Content-Type").orEmpty(); val textual = type.isEmpty() || Regex("json|text|xml|html|csv|yaml|javascript|form-urlencoded", RegexOption.IGNORE_CASE).containsMatchIn(type)
            val src = r.body!!.source(); src.request(MAX_BYTES + 1L); val n = src.buffer.size
            val text = if (textual) src.buffer.readString(minOf(n, MAX_BYTES.toLong()), Charsets.UTF_8) else ""
            return Raw(r.code, type, hide(text, k), n > MAX_BYTES, r.header("Retry-After")?.trim()?.toLongOrNull() ?: 1, hide(r.header("Link").orEmpty(), k), r.header("Location").orEmpty())
        }
    }

    /** Muitas APIs devolvem o endereço do pedido, com a chave dentro, no link da próxima página. O parâmetro sai do link (é posto de novo no pedido) e o resto vira [HIDDEN]. */
    private fun hide(text: String, k: String): String {
        if (k.length < 6 || text.isEmpty()) return text
        val forms = listOf(k, java.net.URLEncoder.encode(k, "UTF-8"), java.net.URLEncoder.encode(k, "UTF-8").replace("+", "%20"), Base64.getEncoder().encodeToString(k.toByteArray())).distinct()
        var t = text
        if (auth.kind == "query") for (f in forms) { val p = Regex.escape(java.net.URLEncoder.encode(auth.name, "UTF-8")) + "=" + Regex.escape(f); t = t.replace(Regex("(?<=[?&])$p(&|(?=[^A-Za-z0-9%._~+-]|$))"), "") }
        for (f in forms) t = t.replace(f, HIDDEN)
        return t
    }

    private fun finish(r: Raw): JSONObject {
        if (r.status in 300..399 && r.status != 304) throw AgentException("redirect", "A API mandou para outro endereço (${r.location.substringBefore('?').take(160)}). Ajuste o endereço da conexão.")
        if (r.status >= 400) {
            val said = httpFailure(r.status, r.text).message.orEmpty()
            throw when (r.status) {
                401 -> AgentException("unauthorized", "A API recusou a chave. Troque-a em Ajustes. $said".trim())
                403 -> AgentException("forbidden", "A chave não tem permissão para isto. $said".trim())
                429 -> AgentException("rate_limited", "Limite de pedidos da API. Espere ${r.wait} s e tente de novo. $said".trim())
                else -> AgentException("http_${r.status}", said.ifEmpty { "a API respondeu ${r.status}" })
            }
        }
        val out = JSONObject().put("status", r.status)
        val data = r.text.trim().takeIf { it.isNotEmpty() && !r.cut && ('j' in r.type || it[0] in "{[") }?.let { t -> runCatching { JSONTokener(t).nextValue() }.getOrNull()?.takeIf { it is JSONObject || it is JSONArray } }
        if (data != null) out.put("data", data) else if (r.text.isNotEmpty()) out.put("text", r.text)
        if (r.cut) out.put("truncated", true)
        if (r.text.isEmpty() && r.type.isNotEmpty()) out.put("contentType", r.type)
        Regex("""<([^>]+)>\s*;[^,]*\brel="?next"?""").find(r.link)?.let { out.put("next", it.groupValues[1]) }
        return out
    }

    companion object {
        const val MAX_BYTES = 1024 * 1024
        const val HIDDEN = "[chave]"
        private const val RETRIES = 2
        private const val MAX_WAIT_S = 30L
        private val WAITS = longArrayOf(500, 1_500)
    }
}
