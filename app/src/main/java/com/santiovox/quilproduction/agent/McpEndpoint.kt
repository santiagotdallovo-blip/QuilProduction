package com.santiovox.quilproduction.agent

import com.santiovox.quilproduction.runtime.HttpReply
import com.santiovox.quilproduction.runtime.HttpRequest
import com.santiovox.quilproduction.runtime.ServerHandler
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** O que um programa de fora pode fazer no Quil. Cada acesso tem o próprio conjunto; nenhum alcança cofre, contas, lojas ou o Linux. */
enum class McpScope(val id: String, val label: String, val note: String) {
    READ("consultar", "Consultar", "Skill, funções do SDK, perfil do aparelho e a lista de apps."),
    PROJECTS("projetos", "Criar projetos", "Escreve e confere apps numa pasta separada. Nada é instalado."),
    INSTALL("instalar", "Instalar e corrigir apps", "Cada instalação, leitura de código, correção ou teste espera o seu sim na tela."),
    TOOLS("ferramentas", "Usar ferramentas dos apps", "O que os seus apps oferecem uns aos outros. O primeiro uso de cada uma pergunta."),
    ERRORS("erros", "Ler erros e feedback", "Os registros da central Feedback e Erros, que podem citar o que você fazia.");

    companion object { fun of(ids: Collection<String>) = entries.filter { it.id in ids }.toSet() }
}

/** Quem está do outro lado: um acesso criado pela pessoa, com nome, escopos e validade. */
class McpAccess(val id: String, val name: String, val scopes: Set<McpScope>)

class McpTool(val name: String, val title: String, val description: String, val schema: JSONObject, val scope: McpScope, val readOnly: Boolean, val run: suspend (JSONObject) -> Any)

/**
 * Servidor MCP (Model Context Protocol, transporte Streamable HTTP, JSON-RPC 2.0) do Quil: só o protocolo e as portas de entrada, sem Android
 * (testado na JVM). Responde sempre em JSON, sem sessão guardada: quem manda é o acesso de cada pedido, conferido de novo toda vez.
 *
 * As portas, nesta ordem: rede local; `Host` com endereço numérico e `Origin` ausente ou deste aparelho (uma página da internet não chega aqui por
 * troca de DNS); token do acesso, com pausa para quem errou [MAX_FAILS] vezes; escopo da ferramenta. O que uma ferramenta diz na descrição não muda nenhuma delas.
 */
class McpEndpoint(
    private val version: String,
    private val auth: (String) -> McpAccess?,
    private val tools: suspend (McpAccess) -> List<McpTool>,
    private val docs: Docs? = null,
    private val done: (McpAccess, String, String, Long) -> Unit = { _, _, _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
) : ServerHandler {
    interface Docs { fun list(): List<Pair<String, Long>>; fun read(path: String): String? }

    private class Fails { var from = 0L; var count = 0 }
    private class Refused(val status: Int, message: String, val code: Int = -32600, val headers: Map<String, String> = emptyMap()) : Exception(message)
    private class Rpc(val code: Int, message: String) : Exception(message)

    private val fails = ConcurrentHashMap<String, Fails>()
    private val running = ConcurrentHashMap<String, Pair<McpAccess, Deferred<Any>>>()

    override fun acceptConnection(remote: InetAddress) = remote.isLoopbackAddress || remote.isSiteLocalAddress || remote.isLinkLocalAddress

    override fun handle(req: HttpRequest): HttpReply = try {
        serve(req)
    } catch (e: Refused) {
        reply(e.status, error(null, e.code, e.message.orEmpty()), e.headers)
    }

    private val gone = ConcurrentHashMap.newKeySet<String>()

    /** O acesso foi apagado: o que ele tinha em andamento termina agora, e um pedido que já passou pela chave mas ainda não começou não começa ([gone]). */
    fun revoke(accessId: String): Int = gone.add(accessId).let { running.values.filter { it.first.id == accessId }.onEach { it.second.cancel(CancellationException(REVOKED)) }.size }
    fun active() = running.size

    private fun serve(req: HttpRequest): HttpReply {
        if (req.path.trimEnd('/') != PATH) throw Refused(404, "O endereço do servidor MCP termina em $PATH.")
        if (!numericHost(req.headers["host"].orEmpty())) throw Refused(403, "Use o endereço numérico do aparelho.")
        req.headers["origin"]?.let { o -> if (runCatching { URI(o).host }.getOrNull()?.trim('[', ']') !in LOCAL) throw Refused(403, "Uma página da internet não pode usar este servidor.") }
        if (req.method != "POST") throw Refused(405, "Este servidor responde só a POST.", headers = mapOf("Allow" to "POST"))
        val access = identify(req)
        req.headers["mcp-protocol-version"]?.let { if (it !in VERSIONS) throw Refused(400, "Versão $it do protocolo não é atendida. Atendidas: ${VERSIONS.joinToString()}.") }
        val text = req.body.toString(Charsets.UTF_8).trim()
        if (text.startsWith("[")) throw Refused(400, "Mande uma mensagem por pedido.")
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: throw Refused(400, "O corpo não é JSON.", -32700)
        val method = msg.optString("method"); val id = msg.opt("id")
        if (id == null || id == JSONObject.NULL) {
            if (method == "notifications/cancelled") msg.optJSONObject("params")?.opt("requestId")?.let { running["${access.id}|$it"]?.second?.cancel(CancellationException("cancelada por quem pediu")) }
            return HttpReply(202)
        }
        if (method.isEmpty()) return HttpReply(202) // resposta a algo que este servidor nunca pergunta
        return try {
            reply(200, JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", answer(access, method, msg.optJSONObject("params") ?: JSONObject(), id)))
        } catch (e: Rpc) {
            reply(200, error(id, e.code, e.message.orEmpty()))
        }
    }

    private fun identify(req: HttpRequest): McpAccess {
        val ip = req.remote.hostAddress.orEmpty(); val f = fails.getOrPut(ip) { Fails() }
        val given = req.headers["authorization"].orEmpty().let { if (it.startsWith("Bearer ", true)) it.substring(7).trim() else "" }
        val access = if (given.length in 20..200) auth(given) else null
        if (access == null) {
            // quem tem a chave certa nunca espera: outro app do aparelho, errando de propósito, não tira ninguém do ar
            synchronized(f) { if (clock() - f.from > WINDOW_MS) { f.from = clock(); f.count = 0 }; if (given.isNotEmpty() && ++f.count > MAX_FAILS) throw Refused(429, "Chaves erradas demais. Espere um minuto.", headers = mapOf("Retry-After" to "60")) }
            throw Refused(401, "Falta uma chave válida. Crie um acesso em Quil > Ajustes > Inteligência artificial.", headers = mapOf("WWW-Authenticate" to "Bearer realm=\"Quil Production\""))
        }
        return access
    }

    private fun answer(a: McpAccess, method: String, p: JSONObject, id: Any): JSONObject = when (method) {
        "initialize" -> JSONObject().put("protocolVersion", p.optString("protocolVersion").takeIf { it in VERSIONS } ?: VERSIONS[0])
            .put("capabilities", JSONObject().put("tools", JSONObject()).apply { if (docs != null && McpScope.READ in a.scopes) put("resources", JSONObject()) })
            .put("serverInfo", JSONObject().put("name", "quil-production").put("title", "Quil Production").put("version", version))
            .put("instructions", "Quil Production: loja, executor e oficina de apps HTML num aparelho Android. Antes de escrever um app, leia SKILL.md (quil_skill_read). Crie em um projeto, valide e só então instale. " +
                "Ações que mudam o aparelho esperam a confirmação da pessoa na tela dele e podem ser recusadas. Este acesso tem: ${a.scopes.joinToString { it.id }}.")
        "ping" -> JSONObject()
        "tools/list" -> JSONObject().put("tools", JSONArray(runBlocking { allowed(a) }.map { t ->
            JSONObject().put("name", t.name).put("title", t.title).put("description", t.description).put("inputSchema", t.schema).put("annotations", JSONObject().put("readOnlyHint", t.readOnly))
        }))
        "tools/call" -> call(a, p, id)
        "resources/list" -> JSONObject().put("resources", JSONArray(book(a).list().map { (path, size) -> JSONObject().put("uri", URI_START + path).put("name", path.substringAfterLast('/')).put("mimeType", mime(path)).put("size", size) }))
        "resources/templates/list" -> JSONObject().put("resourceTemplates", JSONArray())
        "resources/read" -> {
            val uri = p.optString("uri"); val path = uri.removePrefix(URI_START)
            val text = (if (uri.startsWith(URI_START)) book(a).read(path) else null) ?: throw Rpc(-32002, "Não existe: $uri")
            JSONObject().put("contents", JSONArray().put(JSONObject().put("uri", uri).put("mimeType", mime(path)).put("text", text)))
        }
        "prompts/list" -> JSONObject().put("prompts", JSONArray())
        else -> throw Rpc(-32601, "Método desconhecido: ${method.take(60)}")
    }

    private fun book(a: McpAccess) = docs?.takeIf { McpScope.READ in a.scopes } ?: throw Rpc(-32601, "Este acesso não lê a documentação.")
    private suspend fun allowed(a: McpAccess) = tools(a).filter { it.scope in a.scopes }

    private fun call(a: McpAccess, p: JSONObject, id: Any): JSONObject {
        val name = p.optString("name"); val key = "${a.id}|$id"; val from = clock()
        return runBlocking(Dispatchers.Default) {
            val tool = tools(a).firstOrNull { it.name == name } ?: throw Rpc(-32602, "Ferramenta desconhecida: ${name.take(80)}")
            if (tool.scope !in a.scopes) throw Rpc(-32602, "Este acesso não tem o escopo «${tool.scope.id}», que ${tool.name} pede.")
            // a falha volta como valor: só o cancelamento de verdade encerra a chamada
            val work = async(start = CoroutineStart.LAZY) { try { tool.run(p.optJSONObject("arguments") ?: JSONObject()) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Failed(e) } }
            if (running.putIfAbsent(key, a to work) != null) { work.cancel(); throw Rpc(-32600, "Já existe um pedido em andamento com o id $id.") }
            if (a.id in gone) work.cancel(CancellationException(REVOKED))
            var end = "ok"
            try {
                val r = work.await()
                if (r is Failed) { end = r.code; said(r.text, true) } else said((r as? String) ?: r.toString(), false).apply { if (r is JSONObject) put("structuredContent", r) }
            } catch (e: CancellationException) {
                end = "cancelled"
                said(if (e.message == REVOKED) "O acesso foi revogado no aparelho durante a chamada." else "A chamada foi cancelada.", true)
            } finally {
                running.remove(key); done(a, name, end, clock() - from)
            }
        }
    }

    private class Failed(e: Throwable) {
        val code = when (e) { is AgentException -> e.code; is com.santiovox.quilproduction.nexus.NexusException -> e.code; else -> "error" }
        val text = "$code: ${(e.message ?: e.javaClass.simpleName).take(4_000)}"
    }

    private fun said(text: String, bad: Boolean) = JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text))).put("isError", bad)
    private fun error(id: Any?, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("error", JSONObject().put("code", code).put("message", message))
    private fun reply(status: Int, body: JSONObject, headers: Map<String, String> = emptyMap()) =
        HttpReply(status, headers + mapOf("Cache-Control" to "no-store"), body.toString().toByteArray(Charsets.UTF_8), contentType = "application/json; charset=utf-8")

    companion object {
        const val PATH = "/mcp"
        const val URI_START = "quil://skill/"
        const val MAX_FAILS = 10
        private const val WINDOW_MS = 60_000L
        private const val REVOKED = "revogado"
        /** A primeira é a que o servidor oferece quando não conhece a pedida. */
        val VERSIONS = listOf("2025-06-18", "2025-11-25", "2025-03-26")
        private val LOCAL = setOf("localhost", "127.0.0.1", "::1", "0:0:0:0:0:0:0:1")

        private fun mime(path: String) = when (path.substringAfterLast('.').lowercase()) { "md" -> "text/markdown"; "json" -> "application/json"; "html" -> "text/html"; else -> "text/plain" }

        /** `192.168.0.5:8765`, `[fe80::1]:8765` ou `localhost`: um nome qualquer pode ter sido trocado para apontar para cá. */
        fun numericHost(host: String): Boolean {
            val h = if (host.startsWith("[")) host.substringAfter('[').substringBefore(']') else host.substringBeforeLast(':', host)
            return h.equals("localhost", true) || Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(h) || (host.startsWith("[") && Regex("[0-9A-Fa-f:.%a-z]+").matches(h) && ':' in h)
        }
    }
}
