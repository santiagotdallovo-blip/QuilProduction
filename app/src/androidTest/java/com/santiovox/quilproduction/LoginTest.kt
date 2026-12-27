package com.santiovox.quilproduction

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.accounts.LoginAnswer
import com.santiovox.quilproduction.accounts.LoginRequest
import com.santiovox.quilproduction.accounts.NewProfile
import com.santiovox.quilproduction.accounts.QuilProfiles
import com.santiovox.quilproduction.runtime.BridgeException
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** `Quil.login`: perfis locais, sem servidor (M-12). Os testes respondem à tela como o usuário responderia. */
@RunWith(AndroidJUnit4::class)
class LoginTest {
    private val quil = QuilHarness()
    private val before by lazy { QuilProfiles.list(quil.context).map { it.id }.toSet() }

    @Before fun remember() { before }

    @After fun clean() { QuilProfiles.list(quil.context).filter { it.id !in before }.forEach { QuilProfiles.remove(quil.context, it.id) }; quil.cleanUp() }

    private fun QuilHarness.Session.answer(give: (LoginRequest) -> LoginAnswer?) {
        quil.waitFor(10_000, "a tela de entrada") { activity.pendingLogin != null }
        val req = activity.pendingLogin!!
        val a = give(req); quil.instrumentation.runOnMainSync { req.answer.complete(a) }
        quil.waitFor(20_000, "a resposta") { activity.pendingLogin !== req }
    }

    private fun QuilHarness.Session.got(key: String) = result(key, 20_000) as JSONObject

    @Test
    fun aProfileSignsInWithoutAServerAndTheTokenIsVerifiable() {
        val app = quil.install("Login")
        val s = quil.open(app)
        assertEquals(null, s.js("return await Quil.login.current()"))
        s.start("um", "window.seen = []; Quil.login.on('change', u => seen.push(u && u.name)); const u = await Quil.login({nonce: 'abc'}); window.u = u; return {name: u.name, id: u.id, token: u.token, jwk: u.publicKey, fresh: u.fresh, pic: u.picture.startsWith('data:image/svg')};")
        s.answer { assertTrue(it.appName == "Login"); LoginAnswer(null, NewProfile("  Ana\n ", "🦊", "none", ""), "", true) }
        val r = s.got("um")
        assertEquals("Ana", r.getString("name")); assertTrue(r.getBoolean("fresh") && r.getBoolean("pic")); assertEquals(24, r.getString("id").length)
        // confere a assinatura como um servidor faria, com WebCrypto e a chave do próprio token
        val v = s.obj(
            """
            const [h, b, g] = u.token.split('.'), dec = x => Uint8Array.from(atob(x.replace(/-/g, '+').replace(/_/g, '/')), c => c.charCodeAt(0)), json = x => JSON.parse(new TextDecoder().decode(dec(x)));
            const key = await crypto.subtle.importKey('jwk', json(h).jwk, {name: 'ECDSA', namedCurve: 'P-256'}, false, ['verify']);
            const check = async body => crypto.subtle.verify({name: 'ECDSA', hash: 'SHA-256'}, key, dec(g), new TextEncoder().encode(body));
            const again = await Quil.login(), cur = await Quil.login.current(), t2 = await cur.getToken({ttl: 60});
            u.storage.set('pontos', {n: 3});
            return {ok: await check(h + '.' + b), forged: await check(h + '.' + b.slice(0, -2) + 'AA'), claims: json(b), same: again.id === u.id && cur.id === u.id, fresh: again.fresh, key: t2.keyId === u.keyId, n: cur.storage.get('pontos').n, seen,
              nolock: await cur.verify().then(() => 'ok', e => e.code)};
            """,
        )
        assertTrue(v.toString(), v.getBoolean("ok") && !v.getBoolean("forged") && v.getBoolean("same") && !v.getBoolean("fresh") && v.getBoolean("key")); assertEquals(3, v.getInt("n")); assertEquals("no_lock", v.getString("nolock"))
        v.getJSONObject("claims").let { c -> assertEquals("abc", c.getString("nonce")); assertEquals(r.getString("id"), c.getString("sub")); assertEquals(app.id, c.getString("aud")); assertEquals("quil", c.getString("iss")); assertEquals(0, c.getJSONArray("amr").length()) }
        assertEquals("[\"Ana\"]", v.getJSONArray("seen").toString())

        // outro app: outro id para o mesmo perfil, e ele não está conectado lá
        val t = quil.open(quil.install("Login B"))
        t.start("dois", "const u = await Quil.login(); return {id: u.id, kid: u.keyId, n: u.storage.get('pontos')};")
        t.answer { req -> LoginAnswer(req.profiles.first { it.name == "Ana" && it.id !in before }.id, null, "", false) }
        val o = t.got("dois")
        assertNotEquals(r.getString("id"), o.getString("id")); assertTrue(o.isNull("n"))
        val ana = QuilProfiles.list(quil.context).first { it.id !in before }
        assertEquals("sem 'manter conectado' nada fica guardado", listOf(app.id), QuilProfiles.appsOf(quil.context, ana.id))
        assertEquals("not_signed_in", t.js("const u = await Quil.login.current(); await Quil.login.logout(); return await u.getToken().then(() => 'ok', e => e.code)"))
    }

    @Test
    fun aPinProtectsTheProfileAndCancellingRejects() {
        val s = quil.open(quil.install("Login PIN"))
        s.start("c", "return {c: await Quil.login().then(() => 'ok', e => e.code)}"); s.answer { null }; assertEquals("cancelled", s.got("c").getString("c"))
        s.start("p", "const u = await Quil.login(); return {locked: u.locked};")
        s.answer { LoginAnswer(null, NewProfile("Beto", "🎮", "pin", "12"), "", true) } // PIN curto: a tela volta com o motivo
        s.answer { assertTrue(it.error, it.error!!.contains("4 a 12")); LoginAnswer(null, NewProfile("Beto", "🎮", "pin", "2468"), "", true) }
        assertTrue(s.got("p").getBoolean("locked"))
        val id = QuilProfiles.list(quil.context).first { it.id !in before }.id
        s.start("v", "const u = await Quil.login.current(), t = await u.verify(); return {amr: JSON.parse(atob(t.token.split('.')[1].replace(/-/g, '+').replace(/_/g, '/'))).amr[0]};")
        s.answer { assertTrue(it.onlyUnlock && it.profiles.single().id == id); LoginAnswer(id, null, "1111", true) }
        s.answer { assertEquals("PIN incorreto", it.error); LoginAnswer(id, null, "2468", true) }
        assertEquals("pin", s.got("v").getString("amr"))
        val stored = quil.context.getSharedPreferences("quil_perfis", Context.MODE_PRIVATE).all.toString(); assertFalse("o PIN não fica guardado", "2468" in stored)

        val now = System.currentTimeMillis()
        repeat(5) { assertFalse(QuilProfiles.checkPin(quil.context, id, "0000", now)) }
        fun blocked(at: Long) = try { QuilProfiles.checkPin(quil.context, id, "2468", at); fail("deveria esperar"); "" } catch (e: BridgeException) { e.code }
        assertEquals("too_many_attempts", blocked(now + 29_000)); assertFalse(QuilProfiles.checkPin(quil.context, id, "0000", now + 31_000)); assertEquals("a espera dobra", "too_many_attempts", blocked(now + 31_000 + 59_000))
        assertTrue(QuilProfiles.checkPin(quil.context, id, "2468", now + 31_000 + 61_000)); assertFalse(QuilProfiles.checkPin(quil.context, id, "0000", now + 95_000))
    }

    @Test
    fun removingTheProfileOrTheAppEndsTheSession() {
        val app = quil.install("Login some")
        val s = quil.open(app)
        s.start("e", "const u = await Quil.login(); return {id: u.id};"); s.answer { LoginAnswer(null, NewProfile("Caio", "🚀", "none", ""), "", true) }; s.got("e")
        val p = QuilProfiles.list(quil.context).first { it.id !in before }
        assertEquals(listOf(app.id), QuilProfiles.appsOf(quil.context, p.id))
        QuilProfiles.remove(quil.context, p.id)
        assertEquals(null, s.js("return await Quil.login.current()")); assertTrue(QuilProfiles.appsOf(quil.context, p.id).isEmpty())
        val q = QuilProfiles.create(quil.context, NewProfile("Duda", "🌙", "none", ""))
        s.start("f", "const u = await Quil.login(); return {id: u.id};"); s.answer { LoginAnswer(q.id, null, "", true) }; s.got("f")
        com.santiovox.quilproduction.runtime.AppCleanup.onRemove(quil.context, app.id)
        assertTrue(QuilProfiles.appsOf(quil.context, q.id).isEmpty())
    }
}
