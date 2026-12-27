package com.santiovox.quilproduction

import com.santiovox.quilproduction.agent.AgentException
import com.santiovox.quilproduction.agent.ApiConnector
import com.santiovox.quilproduction.agent.OpenApi
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V5 AD-04 e M-H16: descrições OpenAPI viram operações, e a chamada se recupera do que dá para recuperar. */
class OpenApiTest {
    private val web = MockWebServer()
    private val waits = ArrayList<Long>()
    @After fun close() { runCatching { web.shutdown() } }

    private val yaml = """
        openapi: 3.1.0
        info: { title: Loja de teste, version: "2" }
        servers:
          - url: https://{regiao}.exemplo.com/v2/
            variables: { regiao: { default: sul } }
        paths:
          /pedidos/{id}:
            parameters:
              - ${'$'}ref: '#/components/parameters/Id'
            get:
              operationId: verPedido
              summary: Ver um pedido
            delete:
              summary: Apagar
          /pedidos:
            get:
              operationId: listar pedidos
              parameters:
                - { name: estado, in: query, schema: { type: array, items: { type: string } } }
                - { name: Authorization, in: header, schema: { type: string } }
                - { name: X-Loja, in: header, required: true, schema: { type: string } }
            post:
              operationId: criarPedido
              requestBody:
                required: true
                content:
                  application/json:
                    schema: { ${'$'}ref: '#/components/schemas/Pedido' }
          /fotos:
            post:
              requestBody:
                required: true
                content: { multipart/form-data: { schema: { type: object } } }
        components:
          parameters:
            Id: { name: id, in: path, required: true, schema: { type: string } }
          schemas:
            Pedido:
              type: object
              required: [itens]
              properties:
                codigo: { type: string, readOnly: true }
                itens: { type: array, items: { type: string } }
                pai: { ${'$'}ref: '#/components/schemas/Pedido' }
          securitySchemes:
            chave: { type: apiKey, in: header, name: X-Chave }
            login: { type: oauth2, flows: {} }
    """.trimIndent()

    private fun spec(text: String = yaml) = OpenApi.parse(OpenApi.json(text))
    private fun op(id: String) = spec().ops.first { it.id == id }
    private fun link(kind: String = "header", key: String? = "segredo-123") = ApiConnector(web.url("/v2").toString().trimEnd('/'), OpenApi.Auth(kind, "X-Chave"), { key }, { waits += it })
    private fun code(f: () -> Unit) = (runCatching(f).exceptionOrNull() as? AgentException) ?: throw AssertionError("deveria falhar")

    @Test
    fun yamlDescriptionBecomesOperations() {
        val s = spec()
        assertEquals("Loja de teste", s.title); assertEquals("https://sul.exemplo.com/v2", s.base)
        assertEquals(setOf("verPedido", "delete_pedidos_id", "listar_pedidos", "criarPedido"), s.ops.map { it.id }.toSet())
        assertEquals("chave fixa vem antes do login que o Quil não renova", "header", s.auth.kind); assertEquals("X-Chave", s.auth.name)
        assertTrue(s.skipped.toString(), s.skipped.single().contains("multipart"))
        val input = OpenApi.input(op("criarPedido")); val body = input.getJSONObject("properties").getJSONObject("body").getJSONObject("properties")
        assertEquals("[\"body\"]", input.getJSONArray("required").toString()); assertFalse("campo só de leitura não é pedido", body.has("codigo"))
        assertEquals("o que contém a si mesmo para", "object", body.getJSONObject("pai").getString("type"))
        assertFalse("o cabeçalho da chave não é do modelo", "Authorization" in OpenApi.input(op("listar_pedidos")).toString())
    }

    @Test
    fun swaggerTwoAndRelativeServersWork() {
        val two = spec("""{"swagger":"2.0","info":{"title":"Antiga"},"host":"api.exemplo.com","basePath":"/v1","schemes":["https"],"securityDefinitions":{"b":{"type":"basic"}},
            "paths":{"/login":{"post":{"parameters":[{"name":"nome","in":"formData","type":"string","required":true}]}}}}""")
        assertEquals("https://api.exemplo.com/v1", two.base); assertEquals("basic", two.auth.kind)
        val p = OpenApi.prepare(two.ops.single(), two.base, JSONObject().put("body", JSONObject().put("nome", "José & Cia")))
        assertEquals("nome=Jos%C3%A9%20%26%20Cia", p.body); assertEquals("application/x-www-form-urlencoded", p.type)
        assertEquals("https://casa.exemplo.com/api", OpenApi.parse(JSONObject("""{"openapi":"3.0.0","servers":[{"url":"/api"}],"paths":{"/a":{"get":{}}}}"""), "https://casa.exemplo.com/docs/openapi.json").base)
        for (bad in listOf("isto: [não fecha", "{}", """{"openapi":"3.0.0","paths":{}}""", "a: &a [*a]")) assertEquals(bad, "bad_spec", code { spec(bad) }.code)
    }

    @Test
    fun valuesCannotLeaveTheDeclaredPath() {
        val b = "https://sul.exemplo.com/v2"
        assertEquals("$b/pedidos/..%2F..%2Fadmin%3Fx%3D1", OpenApi.prepare(op("verPedido"), b, JSONObject().put("id", "../../admin?x=1")).url)
        assertEquals("bad_args", code { OpenApi.prepare(op("verPedido"), b, JSONObject().put("id", "..")) }.code)
        assertEquals("bad_args", code { OpenApi.prepare(op("verPedido"), b, JSONObject()) }.code)
        val list = op("listar_pedidos")
        assertEquals("$b/pedidos?estado=novo&estado=a%26b", OpenApi.prepare(list, b, JSONObject().put("X-Loja", "7").put("estado", JSONArray(listOf("novo", "a&b")))).url)
        assertEquals("bad_args", code { OpenApi.prepare(list, b, JSONObject().put("X-Loja", "7\r\nX-Outro: 1")) }.code)
        assertEquals("$b/pedidos?pagina=2", OpenApi.prepare(list, b, JSONObject().put("_next", "/v2/pedidos?pagina=2")).url)
        for (n in listOf("https://ladrao.com/v2/pedidos", "http://sul.exemplo.com/v2/pedidos", "https://x@sul.exemplo.com/", "//ladrao.com/")) assertEquals(n, "bad_args", code { OpenApi.prepare(list, b, JSONObject().put("_next", n)) }.code)
    }

    @Test
    fun readsRecoverAndWritesAreNeverRepeated() {
        web.start(); val list = op("listar_pedidos"); val args = JSONObject().put("X-Loja", "7"); val make = op("criarPedido"); val order = JSONObject().put("body", JSONObject().put("itens", JSONArray(listOf("pão"))))
        web.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)); web.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "2"))
        web.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Link", "</v2/pedidos?pagina=2>; rel=\"next\", </v2/x>; rel=\"last\"").setBody("""[{"id":1}]"""))
        val r = link().call(list, args)
        assertEquals(1, r.getJSONArray("data").length()); assertEquals("/v2/pedidos?pagina=2", r.getString("next")); assertEquals(listOf(500L, 2000L), waits)
        // o que escreve: uma tentativa só, com o aviso de que pode ter chegado
        waits.clear(); val before = web.requestCount
        web.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)); val lost = code { link().call(make, order) }
        assertEquals("network", lost.code); assertTrue(lost.message!!, "pode ter chegado" in lost.message!!)
        web.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "9")); assertEquals("rate_limited", code { link().call(make, order) }.code)
        assertEquals(before + 2, web.requestCount); assertTrue(waits.isEmpty())
        web.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "3600")); assertEquals("espera longa não segura a conversa", "rate_limited", code { link().call(list, args) }.code)
    }

    @Test
    fun theKeyGoesOnlyWhereItShouldAndErrorsAreClear() {
        web.start(); val list = op("listar_pedidos"); val args = JSONObject().put("X-Loja", "7")
        web.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://ladrao.com/pega?token=1"))
        val moved = code { link().call(list, args) }; assertEquals("redirect", moved.code); assertFalse("token" in moved.message!!)
        assertEquals("segredo-123", web.takeRequest().getHeader("X-Chave"))
        for ((status, want) in listOf(401 to "unauthorized", 403 to "forbidden", 404 to "http_404", 500 to "http_500")) {
            web.enqueue(MockResponse().setResponseCode(status).setBody("""{"error":{"message":"motivo $status"}}"""))
            val e = code { link("bearer").call(list, args) }; assertEquals(want, e.code); assertTrue(e.message!!, "motivo $status" in e.message!!); assertFalse("segredo" in e.message!!)
            assertEquals("Bearer segredo-123", web.takeRequest().getHeader("Authorization"))
        }
        web.enqueue(MockResponse().setHeader("Content-Type", "text/plain").setBody("x".repeat(ApiConnector.MAX_BYTES + 50)))
        val big = link("query").call(list, args); assertTrue(big.getBoolean("truncated")); assertEquals(ApiConnector.MAX_BYTES, big.getString("text").length)
        assertTrue(web.takeRequest().path!!.endsWith("X-Chave=segredo-123"))
        // a API devolve o endereço do pedido, com a chave: quem pediu não a vê, e a próxima página ainda funciona
        val home = web.url("/v2/pedidos").toString()
        web.enqueue(MockResponse().setHeader("Content-Type", "application/json").setHeader("Link", "<$home?X-Chave=segredo-123&page=2>; rel=\"next\"").setBody("""{"self":"$home?page=1&X-Chave=segredo-123","eco":"segredo-123"}"""))
        val echo = link("query").call(list, args); assertFalse(echo.toString(), "segredo" in echo.toString()); assertEquals("$home?page=2", echo.getString("next")); assertEquals("[chave]", echo.getJSONObject("data").getString("eco"))
        web.takeRequest(); web.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("{}")); link("query").call(list, JSONObject().put("_next", echo.getString("next")))
        assertEquals("/v2/pedidos?page=2&X-Chave=segredo-123", web.takeRequest().path)
        web.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"message":"chave segredo-123 vencida"}}"""))
        assertFalse("segredo" in code { link("bearer").call(list, args) }.message!!); web.takeRequest()
        web.enqueue(MockResponse().setHeader("Content-Type", "image/png").setBody("bytes")); val img = link("none").call(list, args)
        assertEquals("image/png", img.getString("contentType")); assertFalse(img.has("text")); assertNull(web.takeRequest().getHeader("X-Chave"))
    }
}
