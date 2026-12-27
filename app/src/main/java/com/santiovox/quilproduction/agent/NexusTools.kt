package com.santiovox.quilproduction.agent

import android.content.Context
import android.util.Base64
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.nexus.AppRef
import com.santiovox.quilproduction.nexus.ChoiceRequest
import com.santiovox.quilproduction.nexus.GrantReader
import com.santiovox.quilproduction.nexus.InvokeRequest
import com.santiovox.quilproduction.nexus.NexusAdvice
import com.santiovox.quilproduction.nexus.NexusLimits
import com.santiovox.quilproduction.nexus.SelectRequest
import com.santiovox.quilproduction.nexus.ToolChooser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * As ferramentas dos apps (Nexus) nas mãos de quem não é um app: o agente do Quil ou um programa ligado por MCP. As regras são as mesmas de uma chamada
 * entre apps: a pessoa escolhe quem atende, o provedor roda isolado e sem tela, e só o resultado sai.
 */
class NexusTools(private val c: Context, private val caller: AppRef, private val session: Any) {
    private val broker get() = c.container.nexus

    class Tool(val id: String, val name: String, val title: String, val description: String, val schema: JSONObject, val readOnly: Boolean)

    /** Uma por ferramenta pronta, para o modelo ver o esquema de cada uma. */
    suspend fun each(): List<Tool> {
        broker.refresh()
        return broker.snapshot().tools.filter { it.active }.distinctBy { it.contract.id }.take(60).map { e ->
            val t = e.contract
            Tool(t.id, "app_" + t.id.replace(Regex("[^A-Za-z0-9_-]"), "_").take(60), t.title.take(80), "[Ferramenta de um app instalado: ${t.id}] ${t.description.take(800)}", t.inputSchema, !t.hasExternalEffect)
        }.distinctBy { it.name }
    }

    /** O catálogo com a recomendação do Quil e a escolha da pessoa, que vale mais. */
    suspend fun catalog(only: String, schemas: Boolean): JSONObject {
        broker.refresh()
        val snap = broker.snapshot(); val all = snap.toJson(schemas); val st = broker.store.state()
        val tools = all.getJSONArray("tools").let { a -> (0 until a.length()).map(a::getJSONObject) }.filter { only.isEmpty() || it.optString("id") == only }
        val advice = snap.tools.filter { it.active && (only.isEmpty() || it.contract.id == only) }.groupBy { it.contract.id }.mapValues { (id, list) -> advise(c, list, list.associate { it.app.id to broker.store.measured(it.app.id, id) }) }
        for (t in tools) {
            val id = t.optString("id"); val app = t.optJSONObject("app")?.optString("id")
            advice[id]?.firstOrNull { it.entry.app.id == app }?.let { t.put("recommended", it === advice.getValue(id).first()).put("why", JSONArray(it.reasons)) }
            t.put("chosenByUser", st.binding(caller.id, id)?.provider == app)
        }
        return all.put("tools", JSONArray(tools))
    }

    suspend fun call(p: JSONObject): JSONObject = call(p.optString("tool"), p.optString("provider").ifEmpty { null }, p.optJSONObject("input") ?: JSONObject(), p.optJSONObject("files"))

    suspend fun call(tool: String, provider: String?, input: JSONObject, files: JSONObject?): JSONObject {
        if (tool.isEmpty() || tool.length > 80) throw AgentException("bad_args", "Informe tool, o id da ferramenta.")
        val id = broker.newCallId(); val lent = LinkedHashMap<String, GrantReader>()
        files?.keys()?.forEach { k ->
            val f = files.optJSONObject(k) ?: throw AgentException("bad_args", "files.$k precisa ser {name, mime, base64}.")
            lent[k] = Lent(f.optString("name").ifEmpty { "arquivo" }, f.optString("mime").ifEmpty { "application/octet-stream" }, runCatching { Base64.decode(f.optString("base64"), Base64.DEFAULT) }.getOrNull() ?: throw AgentException("bad_args", "files.$k.base64 não é base64."))
        }
        // para onde vão os dados é dito na pergunta do primeiro uso; a pessoa já ligou este programa sabendo que ele fala com a rede
        val who = SelectRequest(caller, emptyList(), callerOffline = false, callerSealed = false, tool, provider, session)
        val r = broker.invoke(InvokeRequest(who, input, lent, null, id) { _, _ -> }, object : ToolChooser { override suspend fun choose(req: ChoiceRequest) = RemoteAsk.choose(c, caller.name, req) })
        return broker.resultJson(r, id)
    }

    /** O acesso acabou: nada dele continua, nem a escolha "só desta vez" nem a guardada. */
    fun forget() {
        broker.core.forgetSession(session)
        broker.core.cancelWhere("revoked", { "O acesso de «${it.consumer.name}» foi revogado" }) { it.consumer.id == caller.id }
        broker.store.forgetApp(caller.id)
    }

    private class Lent(override val name: String, override val mime: String, private val b: ByteArray) : GrantReader {
        override val size get() = b.size.toLong()
        override fun read(offset: Long, length: Int): ByteArray { val from = offset.coerceIn(0, size).toInt(); return b.copyOfRange(from, (from + length.coerceAtLeast(0)).coerceAtMost(b.size)) }
        override fun materialize(dir: File): File { check(size <= NexusLimits.MAX_GRANT_BYTES); dir.mkdirs(); return File.createTempFile("nexus", ".bin", dir).apply { writeBytes(b) } }
        override fun close() = Unit
    }

    companion object {
        const val CALL = "nexus_call"
        const val CALL_HELP = "Executa uma ferramenta de um app instalado pelo id (veja nexus_catalog), sem abrir a tela dele. Para mandar arquivos, `files` leva, para cada campo do inputSchema que recebe arquivo, {name, mime, base64}. Na primeira vez a pessoa escolhe o app que atende."
        fun callSchema() = JSONObject("""{"type":"object","properties":{"tool":{"type":"string","description":"id da ferramenta, ex.: imagem.ocr"},"input":{"type":"object","description":"entrada conforme o inputSchema da ferramenta"},"files":{"type":"object","description":"campo -> {name, mime, base64}"},"provider":{"type":"string","description":"id do app, se houver mais de um"}},"required":["tool"]}""")

        fun advise(c: Context, list: List<com.santiovox.quilproduction.nexus.ToolEntry>, measured: Map<String, com.santiovox.quilproduction.nexus.Measured>): List<NexusAdvice.Advice> {
            val mem = android.app.ActivityManager.MemoryInfo().also { c.getSystemService(android.app.ActivityManager::class.java).getMemoryInfo(it) }
            return NexusAdvice.rank(list, measured, java.util.Locale.getDefault().toLanguageTag(), (mem.availMem shr 20).toInt())
        }
    }
}
