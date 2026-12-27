package com.santiovox.quilproduction.agent

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.NetClass
import com.santiovox.quilproduction.runtime.NetGuard
import okhttp3.Call
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Regras de destino do agente (V5 §40): https sempre; http só se o usuário marcou "permitir http" na conexão E o
 * destino for local (loopback ou rede privada), conferido também no momento da conexão (contra DNS que aponte para a
 * internet). Validação de certificado nunca é desligada.
 */
object Endpoint {
    fun normalizeBase(raw: String): String {
        var u = raw.trim().trimEnd('/')
        if (!u.contains("://")) u = "https://$u"
        val uri = URI(u)
        val path = uri.rawPath.orEmpty()
        return if (path.isEmpty()) "$u/v1" else u
    }

    fun check(url: String, allowHttp: Boolean) {
        val uri = runCatching { URI(url) }.getOrNull() ?: throw BridgeException("bad_args", "Endereço inválido")
        val host = uri.host ?: throw BridgeException("bad_args", "Endereço sem servidor")
        when (uri.scheme?.lowercase()) {
            "https" -> Unit
            "http" -> {
                if (!allowHttp) throw BridgeException("bad_args", "http sem criptografia: marque \"permitir http\" só para um servidor da sua rede local")
                if (!localName(host)) throw BridgeException("bad_args", "http só para servidor local (IP privado, localhost, .local ou .lan): $host")
            }
            else -> throw BridgeException("bad_args", "Use https:// (ou http:// para a rede local)")
        }
    }

    /** O nome já indica destino local (o endereço resolvido é conferido de novo na conexão). */
    fun localName(host: String): Boolean {
        val h = host.lowercase().trim('[', ']')
        if (h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") || h.endsWith(".home.arpa") || h.endsWith(".internal")) return true
        if (!h.contains('.') && !h.contains(':')) return true // nome de uma palavra só (rede local)
        val a = NetGuard.literalAddress(h) ?: return false
        return NetGuard.classify(a) != NetClass.PUBLIC
    }

    /** DNS que, para http, recusa nomes que resolvem para a internet pública. */
    fun dnsFor(cleartext: Boolean): Dns = if (!cleartext) Dns.SYSTEM else object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val all = Dns.SYSTEM.lookup(hostname)
            val bad = all.filter { NetGuard.classify(it) == NetClass.PUBLIC }
            if (bad.isNotEmpty()) throw java.net.UnknownHostException("http só para a rede local: $hostname resolve para ${bad.first().hostAddress}")
            return all
        }
    }
}

private val JSON_TYPE = "application/json".toMediaType()

private fun client(url: String, timeoutSec: Int): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(timeoutSec.toLong().coerceIn(10, 900), TimeUnit.SECONDS)
    .followRedirects(false).followSslRedirects(false)
    .dns(Endpoint.dnsFor(url.startsWith("http://", ignoreCase = true)))
    .build()

/** Erro de rede/protocolo do agente, com código estável para a interface e para os testes. */
class AgentException(val code: String, message: String) : Exception(message)

/**
 * Resposta de erro de um servidor de modelo ou MCP, em texto de gente: tira a mensagem de dentro do JSON (OpenAI, llama-server,
 * Ollama, FastAPI) em vez de mostrar o JSON cru, e reconhece "a conversa não cabe no contexto", que tem conserto próprio.
 */
internal fun httpFailure(status: Int, body: String): AgentException {
    val o = runCatching { JSONObject(body) }.getOrNull()
    val e = o?.optJSONObject("error")
    val raw = e?.optString("message")?.ifBlank { null }
        ?: listOf("error", "message", "detail").firstNotNullOfOrNull { k -> (o?.opt(k) as? String)?.ifBlank { null } }
        ?: if (o != null) "" else body.replace(Regex("(?is)<(script|style)\\b.*?</\\1>|<[^>]*>"), " ")
    val text = raw.replace(Regex("\\s+"), " ").trim().take(300)
    if (status == 401 || status == 403) return AgentException("unauthorized", text)
    val kind = listOf(e?.optString("type"), e?.optString("code"), text).joinToString(" ").lowercase()
    if (Regex("exceed_context|context_length_exceeded|context (size|length|window)|maximum context").containsMatchIn(kind)) {
        val need = e?.optInt("n_prompt_tokens") ?: 0
        val has = e?.optInt("n_ctx") ?: 0
        return AgentException("context", if (need > 0 && has > 0) "$need/$has" else "")
    }
    return AgentException("http_$status", text)
}

/** O que dizer ao usuário; vale para a conversa, para o botão Testar e para os avisos de servidores MCP. */
internal fun AgentException.explain(): String {
    val said = message?.takeIf { it.isNotBlank() }?.let { " Ele disse: $it" }.orEmpty()
    return when (code) {
        "unauthorized" -> "O servidor recusou a chave (401/403). Confira a chave da conexão em Ajustes.$said"
        "network" -> "A conexão com o servidor não abriu ou caiu no meio. Confira a rede e o endereço, e tente de novo. Detalhe: $message"
        "cancelled" -> "Interrompido."
        "context" -> "A conversa não cabe no modelo" + (message?.split('/')?.takeIf { it.size == 2 }?.let { " (precisa de ${it[0]} tokens e ele aceita ${it[1]})" } ?: "") +
            ". Aumente o contexto no servidor (no llama-server, a opção -c), use um modelo com contexto maior ou limpe a conversa."
        "http_404" -> "O servidor não achou o endereço ou o modelo (404). Confira a URL e o nome do modelo na conexão.$said"
        "http_429" -> "O servidor recusou por excesso de pedidos ou falta de saldo (429). Espere um pouco e tente de novo.$said"
        else -> if (code.startsWith("http_")) "O servidor respondeu com erro ${code.removePrefix("http_")}.$said" else "Erro ($code): $message"
    }
}

/**
 * Cliente de modelos compatíveis com a API da OpenAI (V5 §39): `/models` e `/chat/completions` com fluxo (SSE) e
 * chamadas de ferramenta (`tools`). [cancel] interrompe a chamada em andamento.
 */
class LlmClient(private val p: AgentStore.Provider, private val apiKey: String?) {
    @Volatile private var current: Call? = null

    fun cancel() { current?.cancel() }

    private fun request(path: String): Request.Builder {
        val b = Request.Builder().url(p.baseUrl.trimEnd('/') + path).header("Accept", "application/json")
        if (!apiKey.isNullOrEmpty()) b.header("Authorization", "Bearer $apiKey")
        return b
    }

    fun models(): List<String> {
        val call = client(p.baseUrl, 30).newCall(request("/models").get().build())
        current = call
        return online(call) { r ->
            val body = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw httpFailure(r.code, body)
            val data = JSONObject(body).optJSONArray("data") ?: JSONArray()
            (0 until data.length()).mapNotNull { data.optJSONObject(it)?.optString("id")?.takeIf(String::isNotEmpty) }
        }
    }

    /** [reasoning]: o "pensamento" de modelos que raciocinam (reasoning_content / reasoning); não volta ao histórico. */
    class Reply(val content: String, val toolCalls: List<ToolCall>, val finish: String, val usage: JSONObject?, val reasoning: String = "")
    class ToolCall(val id: String, val name: String, val arguments: String)

    /**
     * Uma volta do modelo. [onDelta] recebe o texto aos poucos. Com [tools] vazio, não manda `tools` (servidores
     * sem suporte recusam o campo).
     */
    fun chat(messages: JSONArray, tools: JSONArray, onDelta: (String) -> Unit): Reply {
        val body = JSONObject().put("model", p.model).put("messages", messages).put("stream", true)
        p.temperature?.let { body.put("temperature", it) }
        p.topP?.let { body.put("top_p", it) }
        p.maxTokens?.let { body.put("max_tokens", it) }
        if (p.tools && tools.length() > 0) body.put("tools", tools).put("tool_choice", "auto")
        val req = request("/chat/completions").header("Accept", "text/event-stream").post(body.toString().toRequestBody(JSON_TYPE)).build()
        val call = client(p.baseUrl, p.timeoutSec).newCall(req)
        current = call
        return online(call) { r ->
            if (!r.isSuccessful) {
                val text = r.body?.string().orEmpty()
                throw httpFailure(r.code, text)
            }
            val type = r.header("Content-Type").orEmpty()
            val reader = r.body!!.charStream().buffered()
            if (type.contains("event-stream")) SseAccumulator().readAll(reader, onDelta) else parseWhole(reader.readText(), onDelta)
        }
    }

    /** A queda no meio da resposta conta igual à que não deixou a conexão abrir, e parar a pedido da pessoa não é erro. */
    private inline fun <T> online(call: Call, block: (okhttp3.Response) -> T): T = try { call.execute().use(block) } catch (e: java.io.IOException) {
        throw AgentException(if (call.isCanceled()) "cancelled" else "network", e.message ?: "falha de rede")
    }

    private fun parseWhole(text: String, onDelta: (String) -> Unit): Reply {
        val o = JSONObject(text)
        val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: throw AgentException("bad_response", text.take(300))
        val m = choice.optJSONObject("message") ?: JSONObject()
        val content = m.optString("content", "").let { if (m.isNull("content")) "" else it }
        if (content.isNotEmpty()) onDelta(content)
        val calls = m.optJSONArray("tool_calls")?.let { a ->
            (0 until a.length()).map { i ->
                val c = a.getJSONObject(i); val f = c.optJSONObject("function") ?: JSONObject()
                ToolCall(c.optString("id", "call_$i"), f.optString("name"), f.optString("arguments", "{}"))
            }
        }.orEmpty()
        val reasoning = listOf("reasoning_content", "reasoning").firstNotNullOfOrNull { k -> m.optString(k, "").takeIf { it.isNotEmpty() && !m.isNull(k) } }.orEmpty()
        return Reply(content, calls, choice.optString("finish_reason", "stop"), o.optJSONObject("usage"), reasoning)
    }
}

/** Junta os pedaços do fluxo SSE do `/chat/completions` (texto e argumentos das ferramentas por índice). */
class SseAccumulator {
    private val text = StringBuilder()
    private val thinking = StringBuilder()
    private val calls = sortedMapOf<Int, Triple<StringBuilder, StringBuilder, StringBuilder>>() // id, nome, argumentos
    private var finish = "stop"
    private var ended = false
    private var usage: JSONObject? = null

    fun readAll(reader: BufferedReader, onDelta: (String) -> Unit): LlmClient.Reply {
        while (true) {
            val line = reader.readLine() ?: break
            if (!line.startsWith("data:")) continue
            val data = line.removePrefix("data:").trim()
            if (data == "[DONE]") { ended = true; break }
            if (data.isEmpty()) continue
            feed(JSONObject(data), onDelta)
        }
        // o servidor fechou a conexão sem dizer que terminou: o texto que chegou é só um pedaço
        if (!ended) throw AgentException("network", "a resposta parou antes do fim")
        return reply()
    }

    fun feed(o: JSONObject, onDelta: (String) -> Unit) {
        o.optJSONObject("usage")?.let { usage = it }
        o.optJSONObject("error")?.let { throw AgentException("model_error", it.optString("message", it.toString()).take(500)) }
        val choice = o.optJSONArray("choices")?.optJSONObject(0) ?: return
        choice.optString("finish_reason").takeIf { it.isNotEmpty() && it != "null" }?.let { finish = it; ended = true }
        val d = choice.optJSONObject("delta") ?: return
        for (k in arrayOf("reasoning_content", "reasoning")) if (d.has(k) && !d.isNull(k)) thinking.append(d.optString(k))
        if (d.has("content") && !d.isNull("content")) {
            val piece = d.optString("content")
            if (piece.isNotEmpty()) { text.append(piece); onDelta(piece) }
        }
        val tc = d.optJSONArray("tool_calls") ?: return
        for (i in 0 until tc.length()) {
            val c = tc.getJSONObject(i)
            val idx = c.optInt("index", i)
            val slot = calls.getOrPut(idx) { Triple(StringBuilder(), StringBuilder(), StringBuilder()) }
            c.optString("id").takeIf { it.isNotEmpty() && it != "null" }?.let { if (slot.first.isEmpty()) slot.first.append(it) }
            c.optJSONObject("function")?.let { f ->
                f.optString("name").takeIf { it.isNotEmpty() && it != "null" }?.let { if (slot.second.isEmpty()) slot.second.append(it) }
                if (f.has("arguments") && !f.isNull("arguments")) slot.third.append(f.optString("arguments"))
            }
        }
    }

    fun reply(): LlmClient.Reply = LlmClient.Reply(
        text.toString(),
        calls.map { (i, s) -> LlmClient.ToolCall(s.first.toString().ifEmpty { "call_$i" }, s.second.toString(), s.third.toString().ifEmpty { "{}" }) },
        finish, usage, thinking.toString(),
    )
}

/**
 * Cliente MCP (Model Context Protocol, transporte Streamable HTTP, JSON-RPC 2.0) — V5 §36. Faz `initialize`, guarda o
 * `Mcp-Session-Id`, avisa `notifications/initialized`, lista e chama ferramentas. A resposta pode vir em JSON ou como
 * fluxo SSE com a mensagem JSON-RPC.
 */
class McpClient(private val s: AgentStore.McpServer, private val token: String?, private val timeoutSec: Int = 60) {
    private val ids = AtomicLong(1)
    @Volatile var sessionId: String? = null
        private set
    @Volatile var serverInfo: JSONObject? = null
        private set
    @Volatile var protocolVersion: String = PROTOCOL
        private set

    private fun post(payload: JSONObject, expectReply: Boolean): JSONObject? {
        val b = Request.Builder().url(s.url)
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", protocolVersion)
            .post(payload.toString().toRequestBody(JSON_TYPE))
        sessionId?.let { b.header("Mcp-Session-Id", it) }
        if (!token.isNullOrEmpty()) b.header("Authorization", "Bearer $token")
        client(s.url, timeoutSec).newCall(b.build()).execute().use { r ->
            r.header("Mcp-Session-Id")?.let { sessionId = it }
            if (!r.isSuccessful) {
                if (!expectReply && r.code == 202) return null
                val text = r.body?.string().orEmpty()
                throw httpFailure(r.code, text)
            }
            if (!expectReply) return null
            val type = r.header("Content-Type").orEmpty()
            val body = r.body ?: throw AgentException("bad_response", "resposta vazia")
            val wanted = payload.opt("id")
            if (type.contains("event-stream")) {
                val reader = body.charStream().buffered()
                val data = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("data:") -> data.append(line.removePrefix("data:").trim())
                        line.isEmpty() && data.isNotEmpty() -> {
                            val msg = JSONObject(data.toString()); data.clear()
                            if (msg.opt("id")?.toString() == wanted?.toString()) return msg
                        }
                    }
                }
                if (data.isNotEmpty()) return JSONObject(data.toString())
                throw AgentException("bad_response", "fluxo terminou sem a resposta")
            }
            return JSONObject(body.string())
        }
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val msg = JSONObject().put("jsonrpc", "2.0").put("id", ids.getAndIncrement()).put("method", method).put("params", params)
        val r = post(msg, expectReply = true) ?: throw AgentException("bad_response", "sem resposta")
        r.optJSONObject("error")?.let { throw AgentException("mcp_error", "${it.optInt("code")}: ${it.optString("message")}".take(400)) }
        return r.optJSONObject("result") ?: JSONObject()
    }

    fun initialize(): JSONObject {
        val res = rpc("initialize", JSONObject()
            .put("protocolVersion", PROTOCOL)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Quil Production").put("version", com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION)))
        res.optString("protocolVersion").takeIf { it.isNotEmpty() }?.let { protocolVersion = it }
        serverInfo = res.optJSONObject("serverInfo")
        post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), expectReply = false)
        return res
    }

    fun listTools(): JSONArray {
        val all = JSONArray()
        var cursor: String? = null
        repeat(10) {
            val p = JSONObject(); cursor?.let { p.put("cursor", it) }
            val res = rpc("tools/list", p)
            res.optJSONArray("tools")?.let { t -> for (i in 0 until t.length()) all.put(t.get(i)) }
            cursor = res.optString("nextCursor").takeIf { it.isNotEmpty() }
            if (cursor == null) return all
        }
        return all
    }

    fun callTool(name: String, arguments: JSONObject): JSONObject = rpc("tools/call", JSONObject().put("name", name).put("arguments", arguments))

    companion object {
        const val PROTOCOL = "2025-06-18"
    }
}
