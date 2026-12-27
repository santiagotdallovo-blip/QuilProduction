package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.agent.AgentException
import com.santiovox.quilproduction.agent.AgentSession
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.agent.AgentTools
import com.santiovox.quilproduction.agent.LlmClient
import com.santiovox.quilproduction.agent.McpClient
import com.santiovox.quilproduction.runtime.Isolation
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Agent Studio (V5 §37–47) contra servidores REAIS no PC (o emulador alcança o PC em 10.0.2.2):
 * - modelo: llama-server do Unsloth Studio com SmolLM2-135M em :8080 (compatível com OpenAI);
 * - MCP: @modelcontextprotocol/server-everything (Streamable HTTP) em :3001/mcp.
 * Sem o servidor, o teste correspondente é pulado (e o relatório diz isso).
 */
@RunWith(AndroidJUnit4::class)
class AgentTest {
    private val quil = QuilHarness()
    private val c = quil.context

    @After
    fun tearDown() {
        AgentStore.providers(c).forEach { AgentStore.deleteProvider(c, it.id) }
        AgentStore.mcpServers(c).forEach { AgentStore.deleteMcp(c, it.id) }
        AgentStore.setEnabledByUser(c, false)
        quil.cleanUp()
    }

    private fun reachable(port: Int) = runCatching { Socket().use { it.connect(InetSocketAddress("10.0.2.2", port), 1500) }; true }.getOrDefault(false)

    private fun provider(tools: Boolean) = AgentStore.saveProvider(c,
        AgentStore.Provider("", "llama-server do PC", "http://10.0.2.2:8080/v1", "smollm2", allowHttp = true, temperature = 0.0, maxTokens = 64, tools = tools), null)

    @Test
    fun modelServerListsModelsAndAnswers() {
        assumeTrue("llama-server não está rodando no PC (porta 8080)", reachable(8080))
        val p = provider(tools = false)
        val client = LlmClient(p, null)
        val models = client.models()
        Log.i("AgentTest", "modelos: $models")
        assertTrue(models.toString(), models.isNotEmpty())
        val streamed = StringBuilder()
        val r = client.chat(JSONArray().put(JSONObject().put("role", "user").put("content", "Say hello.")), JSONArray()) { streamed.append(it) }
        Log.i("AgentTest", "resposta: «${r.content}» finish=${r.finish}")
        assertTrue("resposta vazia", r.content.isNotBlank())
        assertEquals("o texto em fluxo deve ser o mesmo da resposta", r.content, streamed.toString())
    }

    @Test
    fun agentConversationRunsAgainstTheRealModel() {
        assumeTrue("llama-server não está rodando no PC (porta 8080)", reachable(8080))
        provider(tools = false)
        AgentStore.setEnabledByUser(c, true)
        val s = AgentSession(c)
        s.send("Say hello in one word.")
        val end = System.currentTimeMillis() + 120_000
        Thread.sleep(300)
        while (s.busy.value && System.currentTimeMillis() < end) Thread.sleep(200)
        val items = s.items.value
        Log.i("AgentTest", "conversa: $items")
        assertTrue(items.toString(), items.any { it is AgentSession.Item.Assistant && it.text.isNotBlank() })
        assertFalse(items.toString(), items.any { it is AgentSession.Item.Notice && it.error })
    }

    /** E76: depois de um erro sobrava um balão vazio "digitando" para sempre. Porta fechada do próprio aparelho: não depende do PC. */
    @Test
    fun aFailedAnswerLeavesNoEmptyBubble() {
        AgentStore.saveProvider(c, AgentStore.Provider("", "servidor desligado", "http://127.0.0.1:9/v1", "x", allowHttp = true, tools = false), null)
        AgentStore.setEnabledByUser(c, true)
        val s = AgentSession(c)
        s.send("oi")
        val end = System.currentTimeMillis() + 30_000
        Thread.sleep(300)
        while (s.busy.value && System.currentTimeMillis() < end) Thread.sleep(100)
        val items = s.items.value
        assertFalse(items.toString(), items.any { it is AgentSession.Item.Assistant })
        assertEquals(items.toString(), 1, items.count { it is AgentSession.Item.Notice && it.error })
    }

    @Test
    fun realToolsWorkAndSensitiveOnesNeedTheUser(): Unit = runBlocking {
        var answer = false
        val asked = mutableListOf<String>()
        val tools = AgentTools(c) { title, _ -> asked += title; answer }.builtin().associateBy { it.name }
        // skill embutida, por partes
        val index = tools.getValue("quil_skill_index").run(JSONObject()) as JSONArray
        assertTrue((0 until index.length()).any { index.getJSONObject(it).getString("path").endsWith("SKILL.md") })
        val hits = tools.getValue("quil_skill_search").run(JSONObject().put("query", "lockscreen")) as JSONArray
        assertTrue("a busca na skill não achou nada", hits.length() > 0)
        val methods = tools.getValue("quil_sdk_methods").run(JSONObject().put("prefix", "Quil.fs")) as JSONArray
        assertTrue(methods.toString(), methods.length() > 0)
        val caps = tools.getValue("quil_capabilities").run(JSONObject()) as JSONObject
        assertTrue(caps.getJSONArray("modules").length() > 20)
        val hw = tools.getValue("quil_hardware_profile").run(JSONObject()) as JSONObject
        assertTrue(hw.toString().contains("abi", ignoreCase = true))
        // workspace: criar, gravar, validar
        val name = "teste-agente-${System.currentTimeMillis() % 100000}"
        tools.getValue("project_create").run(JSONObject().put("name", name))
        val html = "<!doctype html><meta charset=utf-8><title>Do agente</title><script type=\"quil+json\">" +
            "{\"id\":\"com.teste.agente.$name\",\"name\":\"Do agente\",\"version\":\"1.0.0\",\"permissions\":[]}</script>" +
            "<body><h1>oi</h1><script>Quil.app.info().then(i => document.title = i.name);</script>"
        tools.getValue("project_write").run(JSONObject().put("project", name).put("path", "index.html").put("content", html))
        val v = tools.getValue("project_validate").run(JSONObject().put("project", name)) as JSONObject
        Log.i("AgentTest", "validação: $v")
        assertTrue(v.toString(), v.getBoolean("ok"))
        // caminho fora do projeto é recusado
        try {
            tools.getValue("project_write").run(JSONObject().put("project", name).put("path", "../../fora.txt").put("content", "x"))
            throw AssertionError("escreveu fora do projeto")
        } catch (e: AgentException) { assertEquals("bad_args", e.code) }
        // chamada inexistente ao SDK reprova
        tools.getValue("project_write").run(JSONObject().put("project", name).put("path", "index.html").put("content", html.replace("Quil.app.info()", "Quil.app.inventada()")))
        val bad = tools.getValue("project_validate").run(JSONObject().put("project", name)) as JSONObject
        assertFalse(bad.toString(), bad.getBoolean("ok"))
        tools.getValue("project_write").run(JSONObject().put("project", name).put("path", "index.html").put("content", html))
        // instalar: o usuário recusa -> nada instalado (teste J: sem autorização, nenhuma operação nova)
        try {
            tools.getValue("project_install").run(JSONObject().put("project", name))
            throw AssertionError("instalou sem autorização")
        } catch (e: AgentException) { assertEquals("cancelled", e.code) }
        // o usuário permite -> instala, app novo sem rede nasce estrito
        answer = true
        val inst = tools.getValue("project_install").run(JSONObject().put("project", name)) as JSONObject
        val appId = inst.getString("appId")
        quil.installedIds().add(appId)
        assertTrue(inst.toString(), inst.getBoolean("strictOffline") == Isolation.strict(c, appId))
        assertTrue(asked.toString(), asked.count { it.startsWith("Instalar") } == 2)
        Log.i("AgentTest", "instalado: $inst")
    }

    @Test
    fun mcpClientTalksToARealServer(): Unit = runBlocking {
        assumeTrue("server-everything não está rodando no PC (porta 3001)", reachable(3001))
        val s = AgentStore.saveMcp(c, AgentStore.McpServer("", "everything", "http://10.0.2.2:3001/mcp", allowHttp = true), null)
        val m = McpClient(s, null)
        val init = m.initialize()
        Log.i("AgentTest", "MCP initialize: $init")
        assertTrue(init.toString(), m.serverInfo != null)
        val tools = m.listTools()
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        Log.i("AgentTest", "MCP ferramentas: $names")
        assertTrue(names.toString(), "echo" in names)
        val r = m.callTool("echo", JSONObject().put("message", "olá do Quil"))
        assertTrue(r.toString(), r.toString().contains("olá do Quil"))
        // pelo agente: a primeira chamada de cada ferramenta MCP pede confirmação
        var allow = false
        val agentTools = AgentTools(c) { _, _ -> allow }.mcp { w -> Log.w("AgentTest", w) }
        val echo = agentTools.first { it.name.endsWith("__echo") }
        try { echo.run(JSONObject().put("message", "x")); throw AssertionError("MCP sem confirmação") } catch (e: AgentException) { assertEquals("cancelled", e.code) }
        allow = true
        val ok = echo.run(JSONObject().put("message", "confirmado")) as JSONObject
        assertTrue(ok.toString(), ok.toString().contains("confirmado"))
    }

    @Test
    fun turningTheAgentOffStopsEverything() {
        AgentStore.setEnabledByUser(c, true)
        assertEquals(true, AgentStore.enabledFlow(c).value)
        AgentStore.setEnabledByUser(c, false)
        assertEquals(false, AgentStore.enabledFlow(c).value)
        assertFalse(AgentStore.enabled(c))
    }
}
