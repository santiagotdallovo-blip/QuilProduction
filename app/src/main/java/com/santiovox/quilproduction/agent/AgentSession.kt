package com.santiovox.quilproduction.agent

import android.content.Context
import android.os.Build
import com.santiovox.quilproduction.runtime.BridgeMethods
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/** Registro do que o agente fez (V5 §42/§47): ferramenta, argumentos resumidos, resultado, hora. Local, sem segredos. */
object AgentAudit {
    fun log(c: Context, tool: String, args: String, outcome: String) {
        runCatching {
            val f = File(c.filesDir, "agent/auditoria.jsonl").apply { parentFile?.mkdirs() }
            if (f.length() > 2_000_000) f.renameTo(File(f.parentFile, "auditoria.1.jsonl"))
            f.appendText(JSONObject().put("t", System.currentTimeMillis()).put("tool", tool).put("args", args.take(300)).put("outcome", outcome.take(200)).toString() + "\n")
        }
    }

    fun recent(c: Context, n: Int = 100): List<JSONObject> = runCatching {
        File(c.filesDir, "agent/auditoria.jsonl").readLines().takeLast(n).map { JSONObject(it) }
    }.getOrDefault(emptyList())
}

/**
 * Uma conversa com o agente (V5 §37–47). O laço: manda as mensagens ao modelo; se ele pedir ferramentas, executa
 * cada uma ([AgentTools], com os níveis de confirmação), devolve o resultado como mensagem `tool` e repete (até
 * [MAX_ROUNDS]). Texto chega aos poucos em [items]. [cancel] para tudo (modelo e ferramenta).
 *
 * Segurança: o resultado das ferramentas e o conteúdo de páginas, logs e servidores MCP entram como DADOS (mensagem
 * `tool`); a instrução do sistema manda tratá-los assim, e as ações sensíveis exigem confirmação do usuário na tela,
 * venha o pedido de onde vier. O agente não tem ferramenta para segredos, Linux nativo ou modo de código confiável.
 */
class AgentSession(private val c: Context) {
    sealed class Item {
        data class User(val text: String) : Item()
        data class Assistant(val text: String, val streaming: Boolean) : Item()
        data class ToolUse(val name: String, val args: String, val result: String?, val ok: Boolean?) : Item()
        data class Notice(val text: String, val error: Boolean) : Item()
    }

    class Confirmation(val title: String, val message: String, val answer: CompletableDeferred<Boolean>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _confirm = MutableStateFlow<Confirmation?>(null)
    val confirmation: StateFlow<Confirmation?> = _confirm.asStateFlow()

    private val history = JSONArray()
    private var job: Job? = null
    @Volatile private var client: LlmClient? = null
    private var tools: List<AgentTools.Tool>? = null
    private val toolbox = AgentTools(c) { title, msg -> askUser(title, msg) }

    init { all += this }

    private fun post(i: Item) { _items.value = _items.value + i }
    private fun replaceLast(i: Item) { _items.value = _items.value.dropLast(1) + i }

    private suspend fun askUser(title: String, message: String): Boolean {
        val d = CompletableDeferred<Boolean>()
        _confirm.value = Confirmation(title, message, d)
        return try { d.await() } finally { _confirm.value = null }
    }

    fun systemPrompt(): String {
        val base = runCatching { c.assets.open("agent/instrucao.md").bufferedReader().readText() }.getOrDefault("Você é o agente do Quil Production.")
        return base + "\n\n## Contexto deste aparelho\n" +
            "- Quil SDK ${BridgeMethods.SDK_VERSION}; Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}); ABI ${Build.SUPPORTED_ABIS.joinToString()}.\n" +
            "- Use quil_hardware_profile e quil_capabilities antes de escolher motores ou aceleradores.\n"
    }

    fun send(text: String) {
        if (_busy.value || text.isBlank()) return
        val p = AgentStore.activeProvider(c) ?: run { post(Item.Notice("Configure uma conexão com um modelo em Ajustes.", true)); return }
        post(Item.User(text))
        history.put(JSONObject().put("role", "user").put("content", text))
        _busy.value = true
        job = scope.launch {
            try {
                val llm = LlmClient(p, AgentStore.keyFor(c, p)).also { client = it }
                val catalog = tools ?: (toolbox.builtin() + toolbox.mcp { w -> post(Item.Notice(w, true)) } + toolbox.apis { w -> post(Item.Notice(w, true)) }).also { tools = it }
                val spec = JSONArray(catalog.map { t ->
                    JSONObject().put("type", "function").put("function",
                        JSONObject().put("name", t.name).put("description", t.description).put("parameters", t.schema))
                })
                for (round in 0 until MAX_ROUNDS) {
                    trimHistory()
                    val messages = JSONArray().put(JSONObject().put("role", "system").put("content", systemPrompt()))
                    for (i in 0 until history.length()) messages.put(history.get(i))
                    post(Item.Assistant("", true))
                    val sb = StringBuilder()
                    val reply = llm.chat(messages, spec) { piece -> sb.append(piece); replaceLast(Item.Assistant(sb.toString(), true)) }
                    replaceLast(Item.Assistant(reply.content, false))
                    if (reply.content.isEmpty() && reply.toolCalls.isNotEmpty()) _items.value = _items.value.dropLast(1)
                    // modelo que raciocina e gastou o limite só pensando: diz o que aconteceu em vez de uma bolha vazia
                    if (reply.content.isBlank() && reply.toolCalls.isEmpty()) {
                        _items.value = _items.value.dropLast(1)
                        post(Item.Notice(
                            if (reply.reasoning.isNotBlank() && reply.finish == "length") "O modelo usou todo o limite de tokens raciocinando e não respondeu. Aumente \"máximo de tokens\" na conexão (Ajustes)."
                            else "O modelo terminou sem resposta (motivo: ${reply.finish}).", true))
                    }
                    else if (reply.finish == "length") post(Item.Notice("A resposta parou no limite de tokens e está incompleta. Peça para continuar, ou aumente \"máximo de tokens\" na conexão (Ajustes).", true))
                    val msg = JSONObject().put("role", "assistant").put("content", reply.content)
                    if (reply.toolCalls.isNotEmpty()) msg.put("tool_calls", JSONArray(reply.toolCalls.map { tc ->
                        JSONObject().put("id", tc.id).put("type", "function").put("function", JSONObject().put("name", tc.name).put("arguments", tc.arguments))
                    }))
                    history.put(msg)
                    if (reply.toolCalls.isEmpty()) break
                    for (tc in reply.toolCalls) {
                        post(Item.ToolUse(tc.name, tc.arguments.take(400), null, null))
                        val (ok, out) = runTool(catalog, tc)
                        replaceLast(Item.ToolUse(tc.name, tc.arguments.take(400), out.take(1_500), ok))
                        history.put(JSONObject().put("role", "tool").put("tool_call_id", tc.id).put("content", out.take(MAX_TOOL_CHARS)))
                    }
                    if (round == MAX_ROUNDS - 1) post(Item.Notice("Limite de $MAX_ROUNDS voltas de ferramentas nesta mensagem.", true))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                endStreaming(); post(Item.Notice("Interrompido.", false))
            } catch (e: AgentException) {
                endStreaming(); post(Item.Notice(e.explain(), true))
            } catch (e: Exception) {
                endStreaming(); post(Item.Notice("Erro: ${e.message ?: e.javaClass.simpleName}", true))
            } finally {
                _busy.value = false
                client = null
            }
        }
    }

    /**
     * Mantém a conversa dentro do contexto do modelo: tira as voltas MAIS ANTIGAS inteiras (da mensagem do usuário até a
     * próxima), para nunca separar uma chamada de ferramenta do resultado dela. A volta atual nunca sai.
     */
    private fun trimHistory() {
        val limit = (AgentStore.activeProvider(c)?.contextWindow?.let { it * 3 } ?: MAX_HISTORY_CHARS).coerceIn(8_000, MAX_HISTORY_CHARS)
        fun size() = (0 until history.length()).sumOf { history.optJSONObject(it)?.toString()?.length ?: 0 }
        while (size() > limit) {
            val users = (0 until history.length()).filter { history.optJSONObject(it)?.optString("role") == "user" }
            if (users.size < 2) return
            repeat(users[1]) { history.remove(0) }
        }
    }

    private suspend fun runTool(catalog: List<AgentTools.Tool>, tc: LlmClient.ToolCall): Pair<Boolean, String> {
        val tool = catalog.firstOrNull { it.name == tc.name }
            ?: return false to JSONObject().put("error", "ferramenta inexistente: ${tc.name}").toString()
        val args = runCatching { JSONObject(tc.arguments.ifBlank { "{}" }) }.getOrElse {
            return false to JSONObject().put("error", "argumentos não são JSON: ${it.message}").toString()
        }
        return try {
            val result = withTimeout(TOOL_TIMEOUT_MS) { withContext(Dispatchers.IO) { tool.run(args) } }
            AgentAudit.log(c, tool.name, args.toString(), "ok")
            true to (if (result is String) result else result.toString())
        } catch (e: AgentException) {
            AgentAudit.log(c, tool.name, args.toString(), "${e.code}: ${e.message}")
            false to JSONObject().put("error", e.code).put("message", e.message).toString()
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            AgentAudit.log(c, tool.name, args.toString(), "timeout")
            false to JSONObject().put("error", "timeout").toString()
        } catch (e: Exception) {
            AgentAudit.log(c, tool.name, args.toString(), "erro: ${e.message}")
            false to JSONObject().put("error", "exception").put("message", e.message ?: e.javaClass.simpleName).toString()
        }
    }

    /** Fecha a resposta que estava chegando: a que não recebeu nada some, a que parou no meio fica com o que chegou. */
    private fun endStreaming() {
        _items.value = _items.value.mapNotNull {
            if (it !is Item.Assistant || !it.streaming) it else if (it.text.isBlank()) null else it.copy(streaming = false)
        }
    }

    fun cancel() {
        client?.cancel()
        job?.cancel()
        _confirm.value?.answer?.complete(false)
    }

    fun clear() { if (!_busy.value) { history.let { while (it.length() > 0) it.remove(0) }; _items.value = emptyList(); tools = null } }

    companion object {
        const val MAX_ROUNDS = 12
        const val MAX_TOOL_CHARS = 24_000
        const val TOOL_TIMEOUT_MS = 120_000L
        const val MAX_HISTORY_CHARS = 200_000
        private val all = CopyOnWriteArraySet<AgentSession>()
        @Volatile private var shared: AgentSession? = null

        /** A conversa da pílula (uma por processo). */
        fun shared(c: Context): AgentSession = shared ?: synchronized(this) { shared ?: AgentSession(c.applicationContext).also { shared = it } }

        fun stopAll() { all.forEach { it.cancel() } }
    }
}
