package com.santiovox.quilproduction

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.accounts.OAuthGateway
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * V5 §32: gateway OAuth/OIDC do Quil contra um servidor OIDC LOCAL (tools/oauth/servidor_oidc_teste.py no PC, porta
 * 9400, alcançado por 10.0.2.2). Prova PKCE, state, nonce, assinatura/emissor/audiência/validade do id_token, handle
 * opaco, autorização por app, hosts permitidos, renovação com rotação, revogação. O "navegador" aqui segue o
 * redirecionamento sozinho (o servidor aprova a usuária de teste); o teste com o Chrome de verdade é o último.
 * NÃO é um teste com o Google: esse depende do cliente OAuth registrado (ver Ajustes > Contas > Google).
 */
@RunWith(AndroidJUnit4::class)
class OAuthGatewayTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val base = "http://10.0.2.2:9400"
    private val originalBrowser = OAuthGateway.browser

    private fun reachable() = runCatching { Socket().use { it.connect(InetSocketAddress("10.0.2.2", 9400), 1500) }; true }.getOrDefault(false)

    private fun get(path: String): JSONObject {
        // medido fora do Quil, com nc: no emulador do Android 9, 33 de 80 respostas deste servidor (que fecha a conexão ao terminar) perdem o último byte;
        // no do Android 17 e no PC, nenhuma. Por isso os auxiliares da prova tentam de novo, e a queda que o app relata é aceita e repetida
        for (n in 1..4) try {
            return (URL(base + path).openConnection() as HttpURLConnection).run { connectTimeout = 3000; readTimeout = 10_000; JSONObject(inputStream.bufferedReader().readText()) }
        } catch (e: java.io.IOException) { if (n == 4) throw e; android.os.SystemClock.sleep(300L * n) }
        error("inalcançável")
    }

    // getHeaderField engole a falha da rede e devolve null: aqui ela aparece no registro, e o "navegador" tenta de novo como um de verdade
    private fun follow(uri: Uri): String? = (1..5).firstNotNullOfOrNull { n ->
        val conn = URL(uri.toString()).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false; conn.setRequestProperty("Connection", "close"); conn.connectTimeout = 5_000; conn.readTimeout = 10_000
        runCatching { conn.responseCode; conn.getHeaderField("Location") }.onFailure { Log.w("OAuthGatewayTest", "navegador, tentativa $n", it) }.getOrNull().also { conn.disconnect() }
    }

    /** "Navegador" que segue o 302 do servidor e entrega o retorno ao gateway, como o Chrome faria. */
    private val fakeBrowser: (android.content.Context, Uri) -> Unit = { ctx, uri ->
        Thread {
            val location = follow(uri)
            if (location != null) runBlocking { OAuthGateway.complete(ctx, Uri.parse(location)) }
        }.start()
    }

    @Before
    fun setUp() {
        OAuthGateway.browser = fakeBrowser
        OAuthGateway.clearRejections()
    }

    @After
    fun tearDown() {
        OAuthGateway.browser = originalBrowser
        runCatching { get("/_test/mode?m=normal") }
        OAuthGateway.connections(c).forEach { conn -> runCatching { runBlocking { OAuthGateway.disconnect(c, conn.id) } } }
        c.getSharedPreferences("contas", 0).edit().clear().apply()
        quil.cleanUp()
    }

    private val addProvider = "await Quil.accounts.addProvider({ id: 'teste', name: 'OIDC de teste', issuer: '$base', clientId: 'quil-teste', " +
        "scopes: ['openid', 'email', 'files.read'], apiHosts: ['10.0.2.2'], allowHttpLocal: true });"

    @Test
    fun fullFlowWithPkceOpaqueHandlesRefreshAndRevocation() {
        assumeTrue("servidor OIDC de teste não está rodando no PC (porta 9400)", reachable())
        get("/_test/mode?m=normal")
        val app = quil.open(quil.install("Orbita", listOf("network.internet", "network.local")))
        // provedor proposto pelo app: só entra com o "sim" do usuário
        app.start("prov", addProvider + "return 1;")
        assertTrue(app.answerConfirm(true).contains("OIDC de teste"))
        app.result("prov", 30_000)
        app.start("con", "return await Quil.accounts.connect({ provider: 'teste', scopes: ['openid', 'email', 'files.read'] });")
        app.answerConfirm(true)
        val acc = app.result("con", 60_000) as JSONObject
        Log.i("OAuthGatewayTest", "conta: $acc")
        assertEquals("ana@example.test", acc.getString("email"))
        assertFalse("o app não deve ver o sub interno", acc.has("subject"))
        val id = acc.getString("id")
        // o token não aparece em lugar nenhum do que o app recebe
        val files = app.obj("const r = await Quil.accounts.fetch('$id', '$base/api/files'); return { status: r.status, json: await r.json(), keys: Object.keys(r) };")
        Log.i("OAuthGatewayTest", "api: $files")
        assertEquals(200, files.getInt("status"))
        assertEquals("relatorio.pdf", files.getJSONObject("json").getJSONArray("files").getJSONObject(0).getString("name"))
        assertFalse(files.toString().contains("access", ignoreCase = true) && files.toString().contains("token"))
        // corpo binário de ida (200 KB) chega íntegro
        val echo = app.obj("const b = new Uint8Array(200000).map((_, i) => i % 251); const r = await Quil.accounts.fetch('$id', '$base/api/echo', " +
            "{ method: 'POST', body: b, headers: { 'Content-Type': 'application/octet-stream' } }); " +
            "const d = await crypto.subtle.digest('SHA-256', b); const hex = Array.from(new Uint8Array(d)).map(x => x.toString(16).padStart(2, '0')).join(''); " +
            "const j = await r.json(); return { ok: j.sha256 === hex, bytes: j.bytes };")
        assertTrue(echo.toString(), echo.getBoolean("ok"))
        // host fora da conta: recusado sem enviar o token
        val blocked = app.obj("try { await Quil.accounts.fetch('$id', 'https://example.com/'); return { code: 'passou' }; } catch (e) { return { code: e.code }; }")
        assertEquals("network_blocked", blocked.getString("code"))
        // conexão que cai no meio da resposta: o app sabe que pode tentar de novo
        val cut = app.obj("try { await Quil.accounts.fetch('$id', '$base/api/cut'); return { code: 'passou' }; } catch (e) { return { code: e.code }; }")
        assertEquals("network_error", cut.getString("code"))
        // token vencido: o gateway renova (com rotação do refresh) e a chamada passa
        val refreshesBefore = get("/_test/stats").getInt("refreshes")
        get("/_test/expire_all")
        val again = app.obj("const r = await Quil.accounts.fetch('$id', '$base/api/files'); return { status: r.status };")
        assertEquals(200, again.getInt("status"))
        assertEquals("uma renovação (com rotação do refresh_token)", refreshesBefore + 1, get("/_test/stats").getInt("refreshes"))
        // outro app com o mesmo handle: negado (o handle não vale fora do app autorizado)
        val other = quil.open(quil.install("Intruso", listOf("network.internet", "network.local")))
        val stolen = other.obj("try { await Quil.accounts.fetch('$id', '$base/api/files'); return { code: 'passou' }; } catch (e) { return { code: e.code }; }")
        assertEquals("permission_denied", stolen.getString("code"))
        assertEquals(0, other.obj("return { n: (await Quil.accounts.list()).length };").getInt("n"))
        // o provedor do Órbita é do Órbita: o intruso não conecta por ele
        assertEquals("not_found", other.obj("try { await Quil.accounts.connect({ provider: 'teste' }); return { code: 'conectou' }; } catch (e) { return { code: e.code }; }").getString("code"))
        // o intruso cadastra um "teste" dele, com outro host de API: fica no espaço dele e não muda o do Órbita
        other.start("prov2", "await Quil.accounts.addProvider({ id: 'teste', name: 'Falso', issuer: '$base', clientId: 'quil-teste', apiHosts: ['10.0.2.3'], allowHttpLocal: true }); return 1;")
        other.answerConfirm(true)
        other.result("prov2", 30_000)
        val still = app.obj("const r = await Quil.accounts.fetch('$id', '$base/api/files'); return { status: r.status };")
        assertEquals("a conta do Órbita continua igual", 200, still.getInt("status"))
        // a conta de outro app tem login e token próprios: escopo de um app nunca vira escopo do outro
        other.start("con2", "return await Quil.accounts.connect({ provider: 'teste', scopes: ['openid', 'email'] });")
        other.answerConfirm(true)
        val acc2 = other.result("con2", 60_000) as JSONObject
        assertFalse("handle próprio", acc2.getString("id") == id)
        assertEquals(listOf("openid", "email"), (0 until acc2.getJSONArray("scopes").length()).map { acc2.getJSONArray("scopes").getString(it) })
        // o servidor de teste devolve o escopo do token recebido: o do intruso não tem files.read
        val own = other.obj("const r = await Quil.accounts.fetch((await Quil.accounts.list())[0].id, '$base/api/files'); return { status: r.status, json: await r.json() };")
        Log.i("OAuthGatewayTest", "token do intruso: $own")
        assertEquals("openid email", own.getJSONObject("json").getString("scope"))
        // desconectar: revoga no provedor
        app.start("dis", "return await Quil.accounts.disconnect('$id');")
        app.answerConfirm(true)
        val dis = app.result("dis", 30_000) as JSONObject
        Log.i("OAuthGatewayTest", "desconectar: $dis")
        assertTrue(dis.getBoolean("revokedAtProvider"))
        val after = app.obj("try { await Quil.accounts.fetch('$id', '$base/api/files'); return { code: 'passou' }; } catch (e) { return { code: e.code }; }")
        assertEquals("not_found", after.getString("code"))
    }

    @Test
    fun forgedIdTokensAreRejected() {
        assumeTrue("servidor OIDC de teste não está rodando no PC (porta 9400)", reachable())
        val app = quil.open(quil.install("Ataques", listOf("network.internet", "network.local")))
        app.start("prov", addProvider + "return 1;")
        app.answerConfirm(true)
        app.result("prov", 30_000)
        val expected = mapOf("bad_sig" to "assinatura", "alg_none" to "algoritmo recusado", "wrong_nonce" to "nonce", "wrong_aud" to "cliente",
            "expired" to "expirado", "wrong_iss" to "emissor")
        var n = 0
        fun connect(mode: String): JSONObject {
            get("/_test/mode?m=$mode"); val id = "c$mode${n++}"
            app.start(id, "try { await Quil.accounts.connect({ provider: 'teste' }); return { code: 'conectou' }; } catch (e) { return { code: e.code, message: e.message }; }")
            app.answerConfirm(true)
            return (app.result(id, 60_000) as JSONObject).also { Log.i("OAuthGatewayTest", "$mode -> $it") }
        }
        // a rede cai na troca do código: ninguém recusou nada, e o app sabe que pode tentar de novo
        connect("cut_token").let { assertEquals("$it", "network_error", it.getString("code")) }
        for ((mode, word) in expected) {
            // a rede do emulador antigo às vezes corta sozinha: o app diria o mesmo a quem usa, "tente de novo"
            val r = generateSequence { connect(mode) }.take(4).first { it.getString("code") != "network_error" }
            assertEquals("$mode: $r", "rejected", r.getString("code"))
            assertTrue("$mode: ${r.getString("message")}", r.getString("message").contains(word, ignoreCase = true))
        }
        assertTrue("nenhuma conta pode ter sido criada", OAuthGateway.connections(c).isEmpty())
        // provedores mal definidos: host de API amplo demais e endpoint de token em outro servidor
        for ((def, word) in listOf(
            "{ id: 'amplo', issuer: '$base', clientId: 'quil-teste', apiHosts: ['.'], allowHttpLocal: true }" to "host de API",
            "{ id: 'troca', authorizationEndpoint: '$base/authorize', tokenEndpoint: 'http://10.0.2.3:9400/token', clientId: 'x', apiHosts: ['10.0.2.2'], allowHttpLocal: true }" to "",
        )) {
            val r = generateSequence {
                app.start("bad${n++}", "try { await Quil.accounts.addProvider($def); return { code: 'aceitou' }; } catch (e) { return { code: e.code, message: e.message }; }")
                app.answerConfirm(true)
                (app.result("bad${n - 1}", 30_000) as JSONObject).also { Log.i("OAuthGatewayTest", "provedor ruim -> $it") }
            }.take(4).first { it.getString("code") != "network_error" }
            assertEquals(r.toString(), "bad_provider", r.getString("code"))
            if (word.isNotEmpty()) assertTrue(r.getString("message").contains(word))
        }
        // retorno com state desconhecido (CSRF / resposta injetada) é recusado
        runBlocking { OAuthGateway.complete(c, Uri.parse("${OAuthGateway.redirectUri(c)}?code=abc&state=inventado")) }
        assertTrue(OAuthGateway.rejections.toString(), OAuthGateway.rejections.any { it.contains("state") })
        get("/_test/mode?m=normal")
    }

    /**
     * Retorno pelo sistema de intents do Android, como o Chrome entrega no fim: VIEW no esquema privado do pacote ->
     * OAuthRedirectActivity -> OAuthFlowActivity -> gateway. Só a tela da Custom Tab fica de fora: o Chrome do emulador
     * para na tela de primeiro uso, que pede aceitar os Termos do Google (não aceitos por automação).
     */
    @Test
    fun redirectThroughTheAndroidIntentSystem() {
        assumeTrue("servidor OIDC de teste não está rodando no PC (porta 9400)", reachable())
        get("/_test/mode?m=normal")
        OAuthGateway.browser = { ctx, uri ->
            Thread {
                val location = follow(uri)
                if (location != null) ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(location))
                    .addCategory(android.content.Intent.CATEGORY_BROWSABLE).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }.start()
        }
        val app = quil.open(quil.install("Intents", listOf("network.internet", "network.local")))
        app.start("prov", addProvider + "return 1;")
        app.answerConfirm(true)
        app.result("prov", 30_000)
        val r = generateSequence(0) { it + 1 }.take(5).map { n ->
            app.start("con$n", "try { const a = await Quil.accounts.connect({ provider: 'teste' }); return { ok: true, email: a.email }; } catch (e) { return { ok: false, code: e.code, message: e.message }; }")
            app.answerConfirm(true); app.result("con$n", 60_000) as JSONObject
        }.first { it.optString("code") != "network_error" }
        Log.i("OAuthGatewayTest", "pelo sistema de intents: $r; recusas=${OAuthGateway.rejections}")
        assertTrue(r.toString(), r.getBoolean("ok"))
        assertEquals("ana@example.test", r.getString("email"))
    }
}