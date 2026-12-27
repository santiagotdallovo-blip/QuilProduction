package com.santiovox.quilproduction.agent

import android.content.Context
import com.santiovox.quilproduction.runtime.SecretPolicy
import com.santiovox.quilproduction.runtime.SecretVault
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.UUID

/**
 * Configuração do Quil AI Agent Studio (V5 §38–40). Tudo começa DESLIGADO: sem agente, sem pílula, sem conexão.
 *
 * - Conexões com modelos ([Provider]): qualquer servidor compatível com a API da OpenAI (`/v1/models`,
 *   `/v1/chat/completions`): Unsloth Studio, LM Studio, Ollama, llama-server, LocalAI, vLLM, SGLang, OpenRouter, OpenAI…
 *   A chave fica no cofre do Quil, presa ao host da conexão (o cofre recusa enviá-la a outro destino).
 * - http só com [Provider.allowHttp] marcado pelo usuário e só para endereço local/privado; senão, https.
 * - Servidores MCP ([McpServer]): endereço Streamable HTTP e token opcional (também no cofre).
 *
 * Só a tela Ajustes grava aqui. O agente lê, mas não muda a própria configuração.
 */
object AgentStore {
    private const val PREFS = "agent"
    private val enabledFlow = MutableStateFlow<Boolean?>(null)
    @Volatile private var vault: SecretVault? = null

    data class Provider(
        val id: String,
        val name: String,
        val baseUrl: String,
        val model: String,
        val allowHttp: Boolean = false,
        val temperature: Double? = null,
        val topP: Double? = null,
        val maxTokens: Int? = null,
        val contextWindow: Int? = null,
        val timeoutSec: Int = 120,
        val tools: Boolean = true,
    ) {
        fun host(): String = runCatching { URI(baseUrl).host.orEmpty().lowercase() }.getOrDefault("")

        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("baseUrl", baseUrl).put("model", model)
            .put("allowHttp", allowHttp).put("temperature", temperature ?: JSONObject.NULL).put("topP", topP ?: JSONObject.NULL)
            .put("maxTokens", maxTokens ?: JSONObject.NULL).put("contextWindow", contextWindow ?: JSONObject.NULL)
            .put("timeoutSec", timeoutSec).put("tools", tools)

        companion object {
            fun from(o: JSONObject) = Provider(
                o.getString("id"), o.optString("name"), o.optString("baseUrl"), o.optString("model"), o.optBoolean("allowHttp"),
                o.optDouble("temperature").takeIf { !it.isNaN() }, o.optDouble("topP").takeIf { !it.isNaN() },
                o.optInt("maxTokens", 0).takeIf { it > 0 }, o.optInt("contextWindow", 0).takeIf { it > 0 },
                o.optInt("timeoutSec", 120), o.optBoolean("tools", true),
            )
        }
    }

    data class McpServer(val id: String, val name: String, val url: String, val allowHttp: Boolean = false, val enabled: Boolean = true) {
        fun host(): String = runCatching { URI(url).host.orEmpty().lowercase() }.getOrDefault("")
        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("url", url).put("allowHttp", allowHttp).put("enabled", enabled)
        companion object {
            fun from(o: JSONObject) = McpServer(o.getString("id"), o.optString("name"), o.optString("url"), o.optBoolean("allowHttp"), o.optBoolean("enabled", true))
        }
    }

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun vault(c: Context): SecretVault = vault ?: synchronized(this) {
        vault ?: SecretVault(File(c.applicationContext.filesDir, "agent/segredos.json").apply { parentFile?.mkdirs() }, "quil.agent.secrets")
            .also { vault = it }
    }

    // ------------------------------------------------------------------ ligado / desligado

    fun enabled(c: Context): Boolean = enabledFlow.value ?: prefs(c).getBoolean("enabled", false).also { enabledFlow.value = it }

    fun enabledFlow(c: Context): StateFlow<Boolean?> { enabled(c); return enabledFlow.asStateFlow() }

    /** Só Ajustes. Desligar encerra as conversas em andamento ([AgentSession.stopAll]). */
    fun setEnabledByUser(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("enabled", on).apply()
        enabledFlow.value = on
        if (!on) AgentSession.stopAll()
    }

    // ------------------------------------------------------------------ conexões com modelos

    fun providers(c: Context): List<Provider> = runCatching {
        val a = JSONArray(prefs(c).getString("providers", "[]"))
        (0 until a.length()).map { Provider.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun provider(c: Context, id: String?): Provider? = providers(c).firstOrNull { it.id == id }

    fun activeProvider(c: Context): Provider? = provider(c, prefs(c).getString("active", null)) ?: providers(c).firstOrNull()

    fun setActive(c: Context, id: String) { prefs(c).edit().putString("active", id).apply() }

    /** Valida e grava. [apiKey] null = mantém a atual; "" = apaga. */
    fun saveProvider(c: Context, p: Provider, apiKey: String?): Provider {
        val clean = p.copy(id = p.id.ifEmpty { UUID.randomUUID().toString() }, name = p.name.trim().take(60).ifEmpty { "Conexão" },
            baseUrl = Endpoint.normalizeBase(p.baseUrl), model = p.model.trim().take(200))
        Endpoint.check(clean.baseUrl, clean.allowHttp)
        val list = providers(c).filterNot { it.id == clean.id } + clean
        prefs(c).edit().putString("providers", JSONArray(list.map { it.toJson() }).toString()).apply()
        when {
            apiKey == null -> Unit
            apiKey.isEmpty() -> runCatching { vault(c).delete("provider:${clean.id}") }
            else -> vault(c).set("provider:${clean.id}", apiKey, SecretPolicy(hosts = listOf(clean.host()), exportable = false))
        }
        if (prefs(c).getString("active", null) == null) setActive(c, clean.id)
        return clean
    }

    fun deleteProvider(c: Context, id: String) {
        prefs(c).edit().putString("providers", JSONArray(providers(c).filterNot { it.id == id }.map { it.toJson() }).toString()).apply()
        runCatching { vault(c).delete("provider:$id") }
    }

    fun hasKey(c: Context, id: String): Boolean = runCatching { vault(c).info("provider:$id") != null }.getOrDefault(false)

    /** A chave, só para o host da conexão (o cofre confere). Nunca vai para a página nem para o modelo. */
    internal fun keyFor(c: Context, p: Provider): String? =
        if (!hasKey(c, p.id)) null else vault(c).useFor("provider:${p.id}", p.host())

    // ------------------------------------------------------------------ servidores MCP

    fun mcpServers(c: Context): List<McpServer> = runCatching {
        val a = JSONArray(prefs(c).getString("mcp", "[]"))
        (0 until a.length()).map { McpServer.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun saveMcp(c: Context, s: McpServer, token: String?): McpServer {
        val clean = s.copy(id = s.id.ifEmpty { UUID.randomUUID().toString() }, name = s.name.trim().take(60).ifEmpty { "MCP" }, url = s.url.trim())
        Endpoint.check(clean.url, clean.allowHttp)
        val list = mcpServers(c).filterNot { it.id == clean.id } + clean
        prefs(c).edit().putString("mcp", JSONArray(list.map { it.toJson() }).toString()).apply()
        when {
            token == null -> Unit
            token.isEmpty() -> runCatching { vault(c).delete("mcp:${clean.id}") }
            else -> vault(c).set("mcp:${clean.id}", token, SecretPolicy(hosts = listOf(clean.host()), exportable = false))
        }
        return clean
    }

    fun deleteMcp(c: Context, id: String) {
        prefs(c).edit().putString("mcp", JSONArray(mcpServers(c).filterNot { it.id == id }.map { it.toJson() }).toString()).apply()
        runCatching { vault(c).delete("mcp:$id") }
    }

    internal fun mcpToken(c: Context, s: McpServer): String? =
        if (runCatching { vault(c).info("mcp:${s.id}") != null }.getOrDefault(false)) vault(c).useFor("mcp:${s.id}", s.host()) else null

    // ------------------------------------------------------------------ APIs descritas por OpenAPI

    data class Api(val id: String, val name: String, val base: String, val allowHttp: Boolean = false, val enabled: Boolean = true, val authKind: String = "none", val authName: String = "", val ops: Int = 0) {
        fun host(): String = runCatching { URI(base).host.orEmpty().lowercase() }.getOrDefault("")
        internal fun auth() = OpenApi.Auth(authKind, authName)
        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("base", base).put("allowHttp", allowHttp).put("enabled", enabled).put("authKind", authKind).put("authName", authName).put("ops", ops)
        companion object {
            fun from(o: JSONObject) = Api(o.getString("id"), o.optString("name"), o.optString("base"), o.optBoolean("allowHttp"), o.optBoolean("enabled", true), o.optString("authKind", "none"), o.optString("authName"), o.optInt("ops"))
        }
    }

    private fun specFile(c: Context, id: String) = File(c.applicationContext.filesDir, "agent/apis/$id.json")

    fun apis(c: Context): List<Api> = runCatching {
        val a = JSONArray(prefs(c).getString("apis", "[]"))
        (0 until a.length()).map { Api.from(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    /** [doc] null = mantém a descrição guardada; [key] null = mantém a chave; "" = apaga. */
    fun saveApi(c: Context, api: Api, doc: JSONObject?, key: String?): Api {
        val clean = api.copy(id = api.id.ifEmpty { UUID.randomUUID().toString() }, name = api.name.trim().take(60).ifEmpty { "API" }, base = api.base.trim().trimEnd('/'))
        Endpoint.check(clean.base, clean.allowHttp)
        if (doc != null) specFile(c, clean.id).apply { parentFile?.mkdirs() }.writeText(doc.toString())
        val before = apis(c).firstOrNull { it.id == clean.id }
        prefs(c).edit().putString("apis", JSONArray((apis(c).filterNot { it.id == clean.id } + clean).map { it.toJson() }).toString()).apply()
        when {
            key.isNullOrEmpty() -> if (key != null || (before != null && before.host() != clean.host())) runCatching { vault(c).delete("api:${clean.id}") } // outro servidor: a chave antiga não vai para ele
            else -> vault(c).set("api:${clean.id}", key, SecretPolicy(hosts = listOf(clean.host()), exportable = false))
        }
        return clean
    }

    fun deleteApi(c: Context, id: String) {
        prefs(c).edit().putString("apis", JSONArray(apis(c).filterNot { it.id == id }.map { it.toJson() }).toString()).apply()
        specFile(c, id).delete(); runCatching { vault(c).delete("api:$id") }
    }

    internal fun apiSpec(c: Context, api: Api): OpenApi.Spec = OpenApi.parse(runCatching { JSONObject(specFile(c, api.id).readText()) }.getOrNull() ?: throw AgentException("bad_spec", "a descrição guardada sumiu; adicione a API de novo"))

    internal fun apiKey(c: Context, api: Api): String? =
        if (runCatching { vault(c).info("api:${api.id}") != null }.getOrDefault(false)) vault(c).useFor("api:${api.id}", api.host()) else null
}
