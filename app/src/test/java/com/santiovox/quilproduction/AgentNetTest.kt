package com.santiovox.quilproduction

import com.santiovox.quilproduction.agent.Endpoint
import com.santiovox.quilproduction.agent.SseAccumulator
import com.santiovox.quilproduction.agent.explain
import com.santiovox.quilproduction.agent.httpFailure
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.ui.splitCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Partes puras do agente (V5 §39–40): fluxo SSE com ferramentas e regras de destino. */
class AgentNetTest {
    @Test
    fun streamJoinsTextAndToolArgumentsByIndex() {
        // formato real do /chat/completions em fluxo (pedaços como os do llama-server e da OpenAI)
        val sse = """
            data: {"choices":[{"index":0,"delta":{"role":"assistant","content":"Vou "}}]}

            data: {"choices":[{"index":0,"delta":{"content":"criar."}}]}

            data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"project_create","arguments":"{\"na"}}]}}]}

            data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"me\":\"x\"}"}}]}}]}

            data: {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"call_2","function":{"name":"project_list","arguments":""}}]}}]}

            data: {"choices":[{"index":0,"delta":{},"finish_reason":"tool_calls"}],"usage":{"prompt_tokens":10}}

            data: [DONE]
        """.trimIndent()
        val seen = StringBuilder()
        val r = SseAccumulator().readAll(sse.reader().buffered()) { seen.append(it) }
        assertEquals("Vou criar.", r.content)
        assertEquals("Vou criar.", seen.toString())
        assertEquals("tool_calls", r.finish)
        assertEquals(2, r.toolCalls.size)
        assertEquals("project_create", r.toolCalls[0].name)
        assertEquals("{\"name\":\"x\"}", r.toolCalls[0].arguments)
        assertEquals("call_2", r.toolCalls[1].id)
        assertEquals("{}", r.toolCalls[1].arguments)
        assertEquals(10, r.usage!!.getInt("prompt_tokens"))
    }

    @Test
    fun streamErrorBecomesException() {
        try {
            SseAccumulator().readAll("data: {\"error\":{\"message\":\"modelo não carregado\"}}\n".reader().buffered()) {}
            fail("deveria falhar")
        } catch (e: com.santiovox.quilproduction.agent.AgentException) {
            assertEquals("model_error", e.code)
        }
    }

    @Test
    fun endpointRules() {
        assertEquals("http://192.168.0.10:1234/v1", Endpoint.normalizeBase("http://192.168.0.10:1234/"))
        assertEquals("https://api.openai.com/v1", Endpoint.normalizeBase("api.openai.com"))
        assertEquals("http://10.0.2.2:8888/v1", Endpoint.normalizeBase("http://10.0.2.2:8888/v1"))
        Endpoint.check("https://api.openai.com/v1", allowHttp = false)
        Endpoint.check("http://192.168.0.10:1234/v1", allowHttp = true)
        Endpoint.check("http://meu-pc.local:8888/v1", allowHttp = true)
        for ((url, http) in listOf("http://192.168.0.10:1234/v1" to false, "http://8.8.8.8/v1" to true, "http://exemplo.com/v1" to true, "ftp://x/v1" to true)) {
            try { Endpoint.check(url, http); fail("deveria recusar $url") } catch (e: BridgeException) { assertEquals("bad_args", e.code) }
        }
        assertTrue(Endpoint.localName("10.0.2.2"))
        assertTrue(Endpoint.localName("localhost"))
        assertFalse(Endpoint.localName("1.1.1.1"))
    }

    @Test
    fun chatSplitsCodeBlocks() {
        val parts = splitCode("Antes\n```html\n<b>x</b>\n```\nDepois")
        assertEquals(listOf(false to "Antes", true to "<b>x</b>", false to "Depois"), parts)
    }

    @Test
    fun serverErrorsBecomePlainText() {
        // resposta real do llama-server quando a conversa não cabe (medida em 22/12/2026)
        val ctx = httpFailure(400, """{"error":{"code":400,"message":"request (2885 tokens) exceeds the available context size (2048 tokens), try increasing it","type":"exceed_context_size_error","n_prompt_tokens":2885,"n_ctx":2048}}""")
        assertEquals("context", ctx.code); assertEquals("2885/2048", ctx.message)
        assertTrue(ctx.explain(), ctx.explain().contains("precisa de 2885 tokens e ele aceita 2048") && !ctx.explain().contains("{"))
        // OpenAI: o código diz, sem os números em campos próprios
        assertEquals("context", httpFailure(400, """{"error":{"message":"This model's maximum context length is 8192 tokens.","code":"context_length_exceeded"}}""").code)
        // Ollama, FastAPI, página HTML de um proxy, corpo vazio e chave recusada
        val o = httpFailure(404, """{"error":"model 'x' not found"}"""); assertEquals("http_404", o.code); assertEquals("model 'x' not found", o.message)
        assertEquals("Not Found", httpFailure(404, """{"detail":"Not Found"}""").message)
        assertEquals("502 Bad Gateway nginx", httpFailure(502, "<html><style>a{b:c}</style><h1>502 Bad Gateway</h1>\n<p>nginx</p></html>").message)
        assertEquals("O servidor respondeu com erro 500.", httpFailure(500, "").explain())
        assertEquals("", httpFailure(500, """{"error":{"a":1}}""").message)
        assertEquals("unauthorized", httpFailure(401, """{"error":{"message":"bad key"}}""").code)
    }

    /** A rede cai com a resposta da IA chegando: a pessoa lia "Erro: unexpected end of stream". */
    @Test
    fun anAnswerCutInTheMiddleIsANetworkFailure() {
        okhttp3.mockwebserver.MockWebServer().use { s ->
            val piece = "data: {\"choices\":[{\"delta\":{\"content\":\"oi \"}}]}\n\n"
            s.enqueue(okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/event-stream").setBody(piece.repeat(4_000)).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)); s.start()
            val llm = com.santiovox.quilproduction.agent.LlmClient(com.santiovox.quilproduction.agent.AgentStore.Provider("x", "x", "http://127.0.0.1:${s.port}/v1", "m", allowHttp = true), "")
            // o servidor caiu, mas fechou a conexão direito: nada diz que a resposta terminou
            s.enqueue(okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/event-stream").setBody(piece.repeat(3)))
            s.enqueue(okhttp3.mockwebserver.MockResponse().setHeader("Content-Type", "text/event-stream").setBody(piece.repeat(3) + "data: [DONE]\n\n"))
            repeat(2) {
                var got = 0; val e = runCatching { llm.chat(org.json.JSONArray(), org.json.JSONArray()) { got++ } }.exceptionOrNull()
                assertEquals("$e", "network", (e as? com.santiovox.quilproduction.agent.AgentException)?.code); assertTrue("o que já tinha chegado foi mostrado", got > 0)
            }
            assertEquals("oi oi oi ", llm.chat(org.json.JSONArray(), org.json.JSONArray()) {}.content)
        }
    }
}
