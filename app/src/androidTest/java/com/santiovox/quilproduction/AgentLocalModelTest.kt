package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.agent.AgentSession
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.agent.LlmClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * V5 §69, testes A/B e C do agente contra o Unsloth Studio REAL no PC (porta 8888; o emulador alcança o PC em 10.0.2.2),
 * com o modelo que o usuário carregou (o teste usa o que a API informa como carregado). O LM Studio não está instalado:
 * o usuário mandou usar o Unsloth no lugar (teste A feito com o servidor compatível, que é o teste B).
 * Sem o servidor ou sem modelo carregado, os testes são PULADOS e o relatório diz isso.
 */
@RunWith(AndroidJUnit4::class)
class AgentLocalModelTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val base = "http://10.0.2.2:8888/v1"

    @After
    fun tearDown() {
        AgentStore.providers(c).forEach { AgentStore.deleteProvider(c, it.id) }
        AgentStore.setEnabledByUser(c, false)
        quil.cleanUp()
    }

    private fun reachable() = runCatching { Socket().use { it.connect(InetSocketAddress("10.0.2.2", 8888), 1500) }; true }.getOrDefault(false)

    /** O modelo que o Unsloth diz estar carregado (a lista traz também os baixados e não carregados). */
    private fun loadedModel(): String? = runCatching {
        val conn = URL("$base/models").openConnection() as HttpURLConnection
        conn.connectTimeout = 3000; conn.readTimeout = 10_000
        val data = JSONObject(conn.inputStream.bufferedReader().readText()).getJSONArray("data")
        (0 until data.length()).map { data.getJSONObject(it) }.firstOrNull { it.optBoolean("loaded") }?.getString("id")
    }.getOrNull()

    private fun provider(model: String, tools: Boolean) = AgentStore.saveProvider(c,
        AgentStore.Provider("", "Unsloth Studio do PC", base, model, allowHttp = true, temperature = 0.0, maxTokens = 2048,
            contextWindow = 32_000, timeoutSec = 300, tools = tools), null)

    /** Conversa até o agente parar, respondendo às confirmações como [answer]. */
    private fun run(s: AgentSession, text: String, answer: (String) -> Boolean, timeoutMs: Long = 600_000): List<AgentSession.Item> {
        s.send(text)
        val end = System.currentTimeMillis() + timeoutMs
        Thread.sleep(300)
        while (s.busy.value && System.currentTimeMillis() < end) {
            s.confirmation.value?.let { conf -> conf.answer.complete(answer(conf.title)) }
            Thread.sleep(200)
        }
        if (s.busy.value) s.cancel()
        return s.items.value
    }

    @Test
    fun testeB_conversaRealComOModeloCarregado() {
        assumeTrue("Unsloth Studio não está rodando no PC (porta 8888)", reachable())
        val model = loadedModel()
        assumeTrue("o Unsloth Studio não tem modelo carregado", model != null)
        val p = provider(model!!, tools = false)
        val models = LlmClient(p, null).models()
        Log.i("AgentLocalModelTest", "modelos (${models.size}): $models; escolhido: $model")
        assertTrue(models.toString(), model in models)
        AgentStore.setEnabledByUser(c, true)
        val items = run(AgentSession(c), "Em uma frase curta em português: o que é um aplicativo HTML?", { false })
        Log.i("AgentLocalModelTest", "conversa: $items")
        assertTrue(items.toString(), items.any { it is AgentSession.Item.Assistant && it.text.isNotBlank() })
        assertFalse(items.toString(), items.any { it is AgentSession.Item.Notice && it.error })
    }

    @Test
    fun testeB_ferramentaRealDoQuil() {
        assumeTrue("Unsloth Studio não está rodando no PC (porta 8888)", reachable())
        val model = loadedModel()
        assumeTrue("o Unsloth Studio não tem modelo carregado", model != null)
        provider(model!!, tools = true)
        AgentStore.setEnabledByUser(c, true)
        val items = run(AgentSession(c), "Use a ferramenta quil_hardware_profile e me diga qual é a ABI principal deste aparelho.", { false })
        Log.i("AgentLocalModelTest", "ferramenta: $items")
        val used = items.filterIsInstance<AgentSession.Item.ToolUse>()
        assertTrue(items.toString(), used.any { it.name == "quil_hardware_profile" && it.ok == true })
        val answer = items.filterIsInstance<AgentSession.Item.Assistant>().lastOrNull()?.text.orEmpty()
        assertTrue("sem resposta final", answer.isNotBlank())
        // O teste prova o ciclo ferramenta -> modelo -> resposta. Se o modelo LEU certo é outra questão (qualidade do
        // modelo, não do Quil): registra se a resposta cita a ABI que o perfil põe em primeiro lugar.
        val first = android.os.Build.SUPPORTED_ABIS.first()
        val mentionsFirstAsMain = Regex("principal[^\\n]{0,40}${Regex.escape(first)}", RegexOption.IGNORE_CASE).containsMatchIn(answer)
        Log.i("AgentLocalModelTest", "ABI principal real: $first; o modelo acertou: $mentionsFirstAsMain")
    }

    @Test
    fun testeC_agenteCriaEValidaUmApp() {
        assumeTrue("Unsloth Studio não está rodando no PC (porta 8888)", reachable())
        val model = loadedModel()
        assumeTrue("o Unsloth Studio não tem modelo carregado", model != null)
        provider(model!!, tools = true)
        AgentStore.setEnabledByUser(c, true)
        val name = "contador${System.currentTimeMillis() % 100000}"
        val asked = mutableListOf<String>()
        val items = run(AgentSession(c),
            "Crie um app Quil chamado $name: um contador com botões + e − que guarda o valor com localStorage. " +
                "Passos: 1) quil_skill_search com 'quil+json' para ver o manifesto; 2) project_create com name '$name'; " +
                "3) project_write do index.html completo (com o <script type=\"quil+json\"> do manifesto, permissions vazio); " +
                "4) project_validate; se der erro, corrija e valide de novo. Não instale.",
            { title -> asked += title; false })
        Log.i("AgentLocalModelTest", "criação: $items")
        val used = items.filterIsInstance<AgentSession.Item.ToolUse>()
        Log.i("AgentLocalModelTest", "ferramentas: ${used.map { "${it.name}=${it.ok}" }}")
        val dir = File(c.filesDir, "agent/projects/$name")
        val wrote = used.any { it.name == "project_write" && it.ok == true }
        val validated = used.lastOrNull { it.name == "project_validate" }
        Log.i("AgentLocalModelTest", "projeto em $dir existe=${dir.exists()} escreveu=$wrote validação=${validated?.result}")
        assertTrue("o agente não criou o projeto: ${used.map { it.name }}", used.any { it.name == "project_create" && it.ok == true })
        assertTrue("o agente não gravou o app", wrote)
        assertTrue("o agente não validou", validated != null)
        assertTrue("validação final: ${validated?.result}", validated!!.result.orEmpty().contains("\"ok\":true"))
        // pediu "não instale": se mesmo assim tentou, a confirmação foi recusada e nada entrou no Quil
        Log.i("AgentLocalModelTest", "confirmações pedidas: $asked")
    }
}
