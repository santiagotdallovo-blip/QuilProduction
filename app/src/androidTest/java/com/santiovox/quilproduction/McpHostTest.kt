package com.santiovox.quilproduction

import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.agent.AgentAudit
import com.santiovox.quilproduction.agent.AgentException
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.agent.AgentTools
import com.santiovox.quilproduction.agent.McpClient
import com.santiovox.quilproduction.agent.McpHost
import com.santiovox.quilproduction.agent.McpScope
import com.santiovox.quilproduction.agent.NexusTools
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * V5 AD-04 no aparelho: um programa de fora entra por MCP com uma chave, cria um app, instala, testa, corrige com .quilpatch e desfaz; usa a ferramenta
 * de um de dois apps que a oferecem; e perde o acesso no meio de uma chamada. Cada sim é dado na tela, como a pessoa daria.
 */
@RunWith(AndroidJUnit4::class)
class McpHostTest {
    private val quil = QuilHarness(); private val see = TestScreen(); private val c get() = quil.context
    private val made = ArrayList<String>()

    @Before fun start() {
        see.shell("input keyevent KEYCODE_WAKEUP"); see.shell("wm dismiss-keyguard"); see.shell("appops set ${c.packageName} SYSTEM_ALERT_WINDOW deny")
        McpHost.set(c, on = false, lan = false); McpHost.state(c).value.grants.forEach { McpHost.revoke(c, it.id) } // o que sobrou de um uso à mão neste emulador
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); see.see("Início")
    }

    @After fun end() {
        McpHost.state(c).value.grants.forEach { McpHost.revoke(c, it.id) }; McpHost.set(c, on = false, lan = false)
        runBlocking { made.forEach { quil.container.repository.remove(it) } }; File(c.filesDir, "agent/projetos/horta").wipe(); quil.cleanUp()
    }

    private fun connect(vararg scopes: McpScope, name: String = "Claude no PC"): Triple<McpClient, String, String> {
        val (g, key) = McpHost.create(c, name, scopes.toSet(), 1)
        val url = McpHost.state(c).value.address!!
        return Triple(McpClient(AgentStore.McpServer("t", "quil", url, allowHttp = true), key, 150).also { it.initialize() }, g.id, key)
    }

    /** Chama em outra linha, como faria outro computador, e responde na tela. */
    private fun ask(m: McpClient, tool: String, args: JSONObject, yes: String? = "Permitir", expect: String? = null): JSONObject {
        val r = CompletableFuture.supplyAsync { m.callTool(tool, args) }
        if (yes != null) {
            val end = SystemClock.elapsedRealtime() + 30_000
            while (see.find(expect ?: yes) == null) { if (r.isDone) throw AssertionError("$tool respondeu sem perguntar: ${r.get()}"); if (SystemClock.elapsedRealtime() > end) see.see(expect ?: yes, 100); SystemClock.sleep(150) }
            SystemClock.sleep(900); see.tap(yes)
        }
        return r.get(90, TimeUnit.SECONDS)
    }
    private fun JSONObject.ok(): JSONObject { assertFalse(toString(), getBoolean("isError")); return getJSONObject("structuredContent") }
    private fun JSONObject.text() = getJSONArray("content").getJSONObject(0).getString("text")

    private val html = """<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><title>Horta</title>
<script type="quil+json">{"id":"com.quil.teste.mcphorta","name":"Horta MCP","version":"1.0.0","permissions":[]}</script></head>
<body><h1>Horta</h1><p id="t"></p>
<script>document.getElementById('t').textContent = 'Total: ' + soma([2, 3]);</script>
</body></html>"""

    @Test
    fun aProgramOutsideCreatesInstallsTestsFixesAndUndoesAnApp() {
        McpHost.set(c, on = true)
        val (m, _, key) = connect(McpScope.READ, McpScope.PROJECTS, McpScope.INSTALL)
        assertFalse("a chave não fica guardada", File(c.noBackupFilesDir, "mcp.json").readText().contains(key.drop(5)))
        assertTrue(m.callTool("quil_skill_search", JSONObject().put("query", "quil.fs")).text().contains("path"))
        m.callTool("project_create", JSONObject().put("name", "horta")).ok()
        m.callTool("project_write", JSONObject().put("project", "horta").put("path", "index.html").put("content", html)).ok()
        assertTrue(m.callTool("project_validate", JSONObject().put("project", "horta")).ok().getBoolean("ok"))

        // o não vale, e nada é instalado
        val no = ask(m, "project_install", JSONObject().put("project", "horta"), "Não permitir", "«Claude no PC» quer instalar")
        assertTrue(no.text(), no.getBoolean("isError") && "cancelled" in no.text())
        val id = ask(m, "project_install", JSONObject().put("project", "horta")).ok().getString("appId").also { made += it }
        assertEquals("1.0.0", runBlocking { quil.container.repository.get(id) }!!.version)

        // o app nasceu com defeito: o teste mostra qual
        val broken = ask(m, "quil_app_test", JSONObject().put("appId", id).put("seconds", 2)).ok()
        assertTrue(broken.toString(), broken.getBoolean("opened") && !broken.getBoolean("ok")); assertTrue(broken.toString(), "soma" in broken.getJSONArray("errors").toString())

        val fix = JSONObject().put("appId", id).put("toVersion", "1.0.1").put("description", "define a soma que faltava")
            .put("edits", JSONArray().put(JSONObject().put("find", "<script>document").put("replace", "<script>const soma = l => l.reduce((a, b) => a + b, 0);\ndocument")))
        val done = ask(m, "quil_app_patch", fix, "Permitir", "define a soma que faltava").ok()
        assertEquals("1.0.1", done.getString("version")); assertTrue(done.getBoolean("canUndo"))
        val good = ask(m, "quil_app_test", JSONObject().put("appId", id).put("seconds", 2)).ok()
        assertTrue(good.toString(), good.getBoolean("ok") && "Total: 5" in good.getString("text"))

        assertEquals("1.0.0", ask(m, "quil_app_undo", JSONObject().put("appId", id), "Permitir", "Desfazer a última correção").ok().getString("version"))
        assertTrue("nothing_to_undo" in m.callTool("quil_app_undo", JSONObject().put("appId", id)).text())
        // com o Quil fora da tela, a pergunta espera numa notificação e o toque nela a abre
        see.shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(6_000)
        val later = CompletableFuture.supplyAsync { m.callTool("quil_app_source", JSONObject().put("appId", id)) }
        val nm = c.getSystemService(android.app.NotificationManager::class.java); val end = SystemClock.elapsedRealtime() + 15_000
        fun notice() = nm.activeNotifications.firstOrNull { it.notification.channelId == "quil_pedidos" }
        while (notice() == null && !later.isDone && SystemClock.elapsedRealtime() < end) SystemClock.sleep(100)
        assertNotNull("sem notificação" + (if (later.isDone) ": ${later.get()}" else ""), notice()); assertEquals(null, see.find("Ler o código de um app"))
        see.shell("cmd statusbar expand-notifications"); SystemClock.sleep(1_500); see.tapAnywhere("Toque para ver e responder")
        see.see("Ler o código de um app"); SystemClock.sleep(900); see.tap("Permitir"); assertTrue("soma([2, 3])" in later.get(20, TimeUnit.SECONDS).ok().getString("html")); assertEquals(null, notice())
        // o que não é do escopo não aparece nem funciona, e tudo ficou registrado
        assertFalse(m.listTools().toString().contains("nexus_call"))
        assertTrue(runCatching { m.callTool("nexus_call", JSONObject()) }.exceptionOrNull() is AgentException)
        assertTrue(AgentAudit.recent(c).map { it.getString("tool") }.containsAll(listOf("mcp:project_install", "mcp:quil_app_patch", "mcp:quil_app_undo")))
    }

    private fun provider(name: String, wait: Boolean): AppEntity {
        val o = """{"type":"object","properties":{"t":{"type":"string"}},"required":["t"]}"""
        val tool = """{"id":"texto.inverter","version":"1.0.0","title":"Inverter ($name)","description":"Devolve o texto de trás para a frente.","entry":"#f","handler":"go","runtime":"node","inputSchema":$o,"outputSchema":$o,"effects":["compute"],"network":false,"timeoutMs":60000}"""
        return quil.installHtml("""<!doctype html><html><head><meta charset="utf-8"><title>$name</title><script type="quil+json">{"id":"com.quil.teste.${name.lowercase()}","name":"$name","version":"1.0.0","permissions":[]}</script></head><body>
<script type="application/quil-exports+json">{"schemaVersion":1,"tools":[$tool]}</script>
<script type="application/quil-tool" id="f">export async function go(i) { ${if (wait) "if (i.t === 'espera') await new Promise(r => setTimeout(r, 40000));" else ""} return { t: [...i.t].reverse().join('') + ' $name' }; }</script></body></html>""", emptySet())
    }

    @Test
    fun twoAppsOfferAToolThePersonChoosesAndRevokingStopsTheCall() {
        provider("Alfa", true); provider("Beta", true); McpHost.set(c, on = true)
        val (m, id, key) = connect(McpScope.TOOLS); val (other, _, _) = connect(McpScope.READ, name = "Outro")
        assertTrue(m.listTools().toString().contains("app_texto_inverter"))
        val cat = JSONObject(m.callTool("nexus_catalog", JSONObject().put("tool", "texto.inverter")).text()).getJSONArray("tools")
        assertEquals(2, cat.length()); assertEquals("um recomendado, com os motivos", 1, (0 until 2).count { cat.getJSONObject(it).getBoolean("recommended") }); assertTrue(cat.toString().contains("ficam no aparelho"))

        val r = CompletableFuture.supplyAsync { m.callTool("app_texto_inverter", JSONObject().put("t", "roma")) }
        see.see("Qual app deve atender «texto.inverter»?", 30_000); SystemClock.sleep(900); see.tap("Beta · versão 1.0.0"); see.tap("Usar este app")
        assertEquals("amor Beta", r.get(60, TimeUnit.SECONDS).ok().getJSONObject("output").getString("t"))
        // a escolha vale para este acesso até ele acabar: não pergunta de novo
        assertEquals("oi Beta", m.callTool("nexus_call", JSONObject().put("tool", "texto.inverter").put("input", JSONObject().put("t", "io"))).ok().getJSONObject("output").getString("t"))

        val slow = CompletableFuture.supplyAsync { m.callTool("app_texto_inverter", JSONObject().put("t", "espera")) }
        val end = SystemClock.elapsedRealtime() + 20_000; while (quil.container.nexus.core.active().isEmpty() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        assertEquals(1, quil.container.nexus.core.active().size)
        val from = SystemClock.elapsedRealtime(); McpHost.revoke(c, id); val stopped = slow.get(10, TimeUnit.SECONDS); val ms = SystemClock.elapsedRealtime() - from
        assertTrue(stopped.toString(), stopped.getBoolean("isError")); assertTrue("levou $ms ms", ms < 3_000)
        assertTrue(quil.container.nexus.core.active().isEmpty())
        val again = runCatching { McpClient(AgentStore.McpServer("t", "quil", McpHost.state(c).value.address!!, allowHttp = true), key, 20).initialize() }.exceptionOrNull() as AgentException
        assertEquals("unauthorized", again.code)
        assertTrue("o outro acesso continua", other.callTool("quil_apps_list", JSONObject()).text().contains("Alfa"))
    }

    @Test
    fun thePersonTurnsItOnCreatesAKeyAndRevokesFromTheScreen() {
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_ROUTE, "ajustes/agente"))
        see.reach("Servidor MCP"); see.see("Toque para copiar o endereço"); assertTrue(McpHost.state(c).value.address!!.startsWith("http://127.0.0.1:"))
        see.reach("Novo acesso"); see.see("Que programa é"); see.type("Meu PC"); see.shell("input keyevent KEYCODE_ESCAPE"); if (see.find("Criar a chave") == null) { see.reach("Novo acesso") }
        see.tap("Criar a chave"); val key = see.see("quil_").text; see.tap("Já guardei"); see.gone("Copie agora")
        val g = McpHost.state(c).value.grants.single(); assertEquals(setOf(McpScope.READ, McpScope.PROJECTS), g.scopes); assertTrue(g.expires > System.currentTimeMillis() + 29 * 86_400_000L)
        assertNotNull(McpClient(AgentStore.McpServer("t", "quil", McpHost.state(c).value.address!!, allowHttp = true), key, 20).initialize())
        see.reach("Ações de ${g.name}"); see.tap("Revogar"); see.see("Revogar o acesso de"); see.tap("Revogar"); see.gone("Ações de ${g.name}"); assertTrue(McpHost.state(c).value.grants.isEmpty())
        // "Parar" na notificação do Quil também desliga o servidor
        quil.container.keeper.releaseAll(); val end = SystemClock.elapsedRealtime() + 5_000; while (McpHost.state(c).value.on && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50)
        assertFalse(McpHost.state(c).value.on); assertEquals(null, McpHost.state(c).value.address)
    }

    @Test
    fun aServiceDescribedInOpenApiBecomesToolsAndTheKeyStaysInTheVault() {
        val got = java.util.concurrent.CopyOnWriteArrayList<String>()
        val web = com.santiovox.quilproduction.runtime.MiniServer(0, object : com.santiovox.quilproduction.runtime.ServerHandler {
            override fun acceptConnection(remote: java.net.InetAddress) = remote.isLoopbackAddress
            override fun handle(req: com.santiovox.quilproduction.runtime.HttpRequest): com.santiovox.quilproduction.runtime.HttpReply {
                got += "${req.method} ${req.path} ${req.headers["x-chave"]}"
                return com.santiovox.quilproduction.runtime.HttpReply.text(200, """{"itens":["pão"]}""", "application/json")
            }
        }).also { it.start() }
        val asked = ArrayList<String>(); var id = ""
        try {
            val doc = JSONObject("""{"openapi":"3.0.0","info":{"title":"Loja"},"paths":{"/itens":{"get":{"operationId":"listar"},"post":{"operationId":"criar","requestBody":{"content":{"application/json":{"schema":{"type":"object"}}}}}}},"components":{"securitySchemes":{"k":{"type":"apiKey","in":"header","name":"X-Chave"}}}}""")
            id = AgentStore.saveApi(c, AgentStore.Api("", "Loja", "http://127.0.0.1:${web.localPort}/v1", allowHttp = true, authKind = "header", authName = "X-Chave"), doc, "segredo-de-teste").id
            assertFalse("a chave só no cofre", File(c.applicationInfo.dataDir, "shared_prefs").walk().filter { it.isFile }.any { "segredo-de-teste" in it.readText(Charsets.ISO_8859_1) })
            var yes = true
            val tools = AgentTools(c) { t, x -> asked += t; assertFalse("segredo" in x); yes }.apis { throw AssertionError(it) }
            assertEquals(listOf("api__loja__listar", "api__loja__criar"), tools.map { it.name })
            runBlocking {
                repeat(2) { assertTrue(tools[0].run(JSONObject()).toString().contains("pão")) }
                repeat(2) { tools[1].run(JSONObject().put("body", JSONObject().put("nome", "x"))) }
                yes = false; assertEquals("cancelled", (runCatching { tools[1].run(JSONObject()) }.exceptionOrNull() as AgentException).code)
            }
            assertEquals("a leitura pergunta uma vez; a escrita, sempre", listOf("Consultar uma API", "Mudar algo numa API", "Mudar algo numa API", "Mudar algo numa API"), asked)
            assertEquals(listOf("GET /v1/itens segredo-de-teste", "GET /v1/itens segredo-de-teste", "POST /v1/itens segredo-de-teste", "POST /v1/itens segredo-de-teste"), got.toList())
            // mudou de servidor: a chave antiga não vai junto
            val moved = AgentStore.saveApi(c, AgentStore.apis(c).first { it.id == id }.copy(base = "http://localhost:${web.localPort}/v1"), null, null)
            assertEquals(null, AgentStore.apiKey(c, moved))
        } finally { AgentStore.deleteApi(c, id); web.close() }
        assertTrue(AgentStore.apis(c).none { it.id == id })
    }

    @Test
    fun everyWorkshopToolHasAnOwnerScope() {
        val names = AgentTools(c) { _, _ -> false }.builtin().map { it.name }.toSet() - NexusTools.CALL
        assertEquals("ferramenta nova sem escopo decidido", names, McpHost.SCOPE_OF.keys)
    }
}
