package com.santiovox.quilproduction.agent

import android.content.Context
import android.util.Base64
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.nexus.AppRef
import com.santiovox.quilproduction.runtime.BridgeMethods
import com.santiovox.quilproduction.runtime.MiniServer
import com.santiovox.quilproduction.runtime.NetSeal
import com.santiovox.quilproduction.runtime.Pairing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.net.ServerSocketFactory

/**
 * O Quil como servidor MCP: outro programa (uma IA no computador, por exemplo) usa a oficina e as ferramentas dos apps deste aparelho. Desligado por
 * padrão, e ligar não basta: cada programa precisa de um acesso criado aqui, com escopos e validade. Da chave fica só o resumo SHA-256; ela aparece
 * uma vez, na criação. Nada disto entra no backup: um aparelho restaurado não abre servidor nem aceita chave antiga.
 */
object McpHost {
    class Grant(val id: String, val name: String, val scopes: Set<McpScope>, val created: Long, /** 0 = sem prazo */ val expires: Long, val last: Long, internal val hash: String) {
        fun expired(now: Long = System.currentTimeMillis()) = expires in 1..now
        internal fun used(at: Long) = Grant(id, name, scopes, created, expires, at, hash)
        internal fun toJson() = JSONObject().put("id", id).put("name", name).put("scopes", JSONArray(scopes.map { it.id })).put("created", created).put("expires", expires).put("last", last).put("hash", hash)
        internal companion object {
            fun from(o: JSONObject) = Grant(o.getString("id"), o.optString("name"), McpScope.of(o.getJSONArray("scopes").let { a -> (0 until a.length()).map(a::getString) }), o.optLong("created"), o.optLong("expires"), o.optLong("last"), o.getString("hash"))
        }
    }

    /** [address] só existe com o servidor atendendo. */
    data class State(val on: Boolean = false, val lan: Boolean = false, val port: Int = PORT, val address: String? = null, val error: String? = null, val grants: List<Grant> = emptyList())

    private const val PORT = 8765
    private const val HOLD = "quil:mcp"
    private const val MAX_BODY = 12 * 1024 * 1024
    private val flow = MutableStateFlow(State())
    private var loaded = false
    private var server: MiniServer? = null
    private var endpoint: McpEndpoint? = null
    private val sessions = ConcurrentHashMap<String, Any>()

    fun state(c: Context): StateFlow<State> { load(c); return flow.asStateFlow() }

    // ------------------------------------------------------------------ o que fica guardado

    private fun file(c: Context) = File(c.applicationContext.noBackupFilesDir, "mcp.json")

    @Synchronized private fun load(c: Context) {
        if (loaded) return
        loaded = true
        val o = runCatching { JSONObject(file(c).readText()) }.getOrNull() ?: return
        flow.value = State(o.optBoolean("on"), o.optBoolean("lan"), o.optInt("port", PORT), grants = runCatching { o.getJSONArray("grants").let { a -> (0 until a.length()).map { Grant.from(a.getJSONObject(it)) } } }.getOrDefault(emptyList()))
    }

    private fun save(c: Context) {
        val s = flow.value; val f = file(c); val tmp = File(f.path + ".novo")
        tmp.writeText(JSONObject().put("on", s.on).put("lan", s.lan).put("port", s.port).put("grants", JSONArray(s.grants.map { it.toJson() })).toString())
        if (!tmp.renameTo(f)) { f.writeText(tmp.readText()); tmp.delete() }
    }

    // ------------------------------------------------------------------ acessos

    /** Cria um acesso. A chave só existe no valor devolvido. [days] 0 = sem prazo. */
    @Synchronized fun create(c: Context, name: String, scopes: Set<McpScope>, days: Int): Pair<Grant, String> {
        load(c)
        require(scopes.isNotEmpty()) { "Escolha pelo menos uma permissão." }
        val key = "quil_" + Base64.encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) }, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val now = System.currentTimeMillis()
        val g = Grant(UUID.randomUUID().toString(), name.trim().take(40).ifEmpty { "Programa" }, scopes, now, if (days > 0) now + days * 86_400_000L else 0, 0, hash(key))
        flow.value = flow.value.let { it.copy(grants = it.grants + g) }; save(c)
        return g to key
    }

    /** Vale na hora: o próximo pedido é recusado e o que estiver em andamento termina. Devolve quantas chamadas parou. */
    fun revoke(c: Context, id: String): Int {
        synchronized(this) { load(c); flow.value = flow.value.let { s -> s.copy(grants = s.grants.filterNot { it.id == id }) }; save(c) }
        val n = endpoint?.revoke(id) ?: 0
        nexusOf(c, id, "").forget(); sessions.remove(id)
        return n
    }

    private fun hash(key: String) = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun identify(c: Context, key: String): McpAccess? {
        val h = hash(key).toByteArray()
        val g = flow.value.grants.firstOrNull { MessageDigest.isEqual(it.hash.toByteArray(), h) }?.takeIf { !it.expired() } ?: return null
        val now = System.currentTimeMillis()
        if (now - g.last > 60_000) synchronized(this) { flow.value = flow.value.let { s -> s.copy(grants = s.grants.map { if (it.id == g.id) it.used(now) else it }) }; runCatching { save(c) } }
        return McpAccess(g.id, g.name, g.scopes)
    }

    // ------------------------------------------------------------------ ligar e desligar

    @Synchronized fun set(c: Context, on: Boolean = flow.value.on, lan: Boolean = flow.value.lan) {
        load(c); stop(c)
        flow.value = flow.value.copy(on = on, lan = lan, address = null, error = null)
        if (on) start(c)
        save(c)
    }

    /** O Quil abriu de novo com o servidor ligado. */
    fun resume(c: Context) { if (NetSeal.sealed) return; load(c); if (flow.value.on && server == null) set(c) }

    private fun start(c: Context) {
        val app = c.applicationContext; val s = flow.value
        val e = McpEndpoint(BridgeMethods.SDK_VERSION, { identify(app, it) }, { tools(app, it) }, AgentTools(app) { _, _ -> false }.docs(), { a, tool, end, ms -> AgentAudit.log(app, "mcp:$tool", a.name, "$end, $ms ms") })
        val factory = if (s.lan) ServerSocketFactory.getDefault() else Loopback
        for (port in (listOf(s.port) + (PORT..PORT + 5)).distinct()) {
            val m = MiniServer(port, e, maxBody = MAX_BODY, maxConnections = 16, maxWebSockets = 0, rateLimitPer10s = 300, socketFactory = factory)
            if (runCatching { m.start() }.isFailure) { m.close(); continue }
            server = m; endpoint = e
            container(app).keeper.onReleaseAll = { set(app, on = false) }
            container(app).keeper.acquire(HOLD, "Servidor MCP")
            flow.value = flow.value.copy(port = port, address = address(app, s.lan, port))
            return
        }
        flow.value = flow.value.copy(on = false, error = "As portas $PORT a ${PORT + 5} estão ocupadas por outro app. Feche-o e tente de novo.")
    }

    private fun stop(c: Context) {
        flow.value.grants.forEach { endpoint?.revoke(it.id) }
        server?.close(); server = null; endpoint = null; sessions.clear()
        container(c).keeper.release(HOLD)
    }

    private fun address(c: Context, lan: Boolean, port: Int) = "http://${(if (lan) Pairing.localAddress(c)?.hostAddress else null) ?: "127.0.0.1"}:$port${McpEndpoint.PATH}"

    /** O endereço muda com o Wi-Fi: a tela pede de novo ao aparecer. */
    fun refreshAddress(c: Context) { flow.value.let { if (it.address != null) flow.value = it.copy(address = address(c, it.lan, it.port)) } }

    private object Loopback : ServerSocketFactory() {
        private val here = InetAddress.getByName("127.0.0.1")
        override fun createServerSocket(port: Int) = ServerSocket(port, 50, here)
        override fun createServerSocket(port: Int, backlog: Int) = ServerSocket(port, backlog, here)
        override fun createServerSocket(port: Int, backlog: Int, ifAddress: InetAddress?) = ServerSocket(port, backlog, here)
    }

    // ------------------------------------------------------------------ o que é oferecido

    /** O escopo de cada ferramenta da oficina. Uma que não esteja aqui não é oferecida a ninguém. */
    internal val SCOPE_OF = mapOf(
        "nexus_catalog" to McpScope.TOOLS, "quil_skill_index" to McpScope.READ, "quil_skill_read" to McpScope.READ, "quil_skill_search" to McpScope.READ, "quil_sdk_methods" to McpScope.READ,
        "quil_capabilities" to McpScope.READ, "quil_hardware_profile" to McpScope.READ, "quil_apps_list" to McpScope.READ, "quil_app_errors" to McpScope.ERRORS,
        "project_create" to McpScope.PROJECTS, "project_list" to McpScope.PROJECTS, "project_files" to McpScope.PROJECTS, "project_read" to McpScope.PROJECTS, "project_write" to McpScope.PROJECTS, "project_validate" to McpScope.PROJECTS,
        "project_install" to McpScope.INSTALL, "quil_app_source" to McpScope.INSTALL, "quil_app_test" to McpScope.INSTALL, "quil_app_patch" to McpScope.INSTALL, "quil_app_undo" to McpScope.INSTALL,
    )

    private suspend fun tools(c: Context, a: McpAccess): List<McpTool> {
        val own = AgentTools(c, "«${a.name}»") { title, text -> RemoteAsk.confirm(c, a.name, title, text) }.builtin().mapNotNull { t ->
            SCOPE_OF[t.name]?.let { McpTool(t.name, t.name.replace('_', ' '), t.description, t.schema, it, t.level == AgentTools.Level.READ, t.run) }
        }
        if (McpScope.TOOLS !in a.scopes) return own
        val nexus = nexusOf(c, a.id, a.name)
        return own + nexus.each().map { t -> McpTool(t.name, t.title, t.description, t.schema, McpScope.TOOLS, t.readOnly) { p -> nexus.call(t.id, null, p, null) } } +
            McpTool(NexusTools.CALL, "Usar ferramenta de um app", NexusTools.CALL_HELP, NexusTools.callSchema(), McpScope.TOOLS, false) { nexus.call(it) }
    }

    private fun nexusOf(c: Context, accessId: String, name: String) = "mcp:$accessId".let { NexusTools(c.applicationContext, AppRef(it, it, name, "1"), sessions.getOrPut(accessId) { Any() }) }
    private fun container(c: Context) = (c.applicationContext as QuilApp).container
}
