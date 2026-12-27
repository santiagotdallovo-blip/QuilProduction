package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.accounts.QuilProfiles
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Pairing
import com.santiovox.quilproduction.accounts.LoginAnswer
import com.santiovox.quilproduction.accounts.NewProfile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AD-03: um app de verdade, com duas pessoas, sai de um aparelho e chega em outro pela rede, com a conexão derrubada no meio (tools/dois-aparelhos.sh
 * roda uma fase em cada emulador e o intermediário que corta). Fora do script o teste é pulado.
 */
@RunWith(AndroidJUnit4::class)
class TwoDevicesTest {
    private val args = InstrumentationRegistry.getArguments()
    private val quil = QuilHarness()
    private val c = quil.context
    private val html = "<!doctype html><title>Dois</title><script type=\"quil+json\">{\"id\":\"com.quil.teste.dois\",\"name\":\"Dois\",\"version\":\"1.0.0\",\"permissions\":[]}</script><h1>Dois</h1>" +
        "<script>window.nota = null; Quil.session.onSave(() => ({ nota: window.nota })); Quil.session.onRestore(s => { window.nota = s && s.nota; });</script>"

    private fun enter(s: QuilHarness.Session, name: String) {
        s.start("entrou", "const u = await Quil.login({ switchUser: true }); return { id: u.id }"); quil.waitFor(20_000, "tela de entrada") { s.activity.pendingLogin != null }
        val known = QuilProfiles.list(c).firstOrNull { it.name == name }
        quil.instrumentation.runOnMainSync { s.activity.pendingLogin!!.answer.complete(LoginAnswer(known?.id, if (known == null) NewProfile(name, "🙂", "none", "") else null, "", true)) }
        s.result("entrou")
    }

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").let { d -> f.inputStream().use { i -> val b = ByteArray(1 shl 20); while (true) { val n = i.read(b); if (n < 0) break; d.update(b, 0, n) } }; d.digest().joinToString("") { "%02x".format(it) } }

    @Test
    fun anAppWithTwoPeopleCrossesARealNetworkThatDrops() {
        when (args.getString("fase")) { "enviar" -> send(); "receber" -> receive(); else -> assumeTrue("só pelo script", false) }
    }

    private fun send() {
        val a = quil.installHtml(html, emptySet()); val s = quil.open(a)
        enter(s, "Ana de dois"); s.js("window.nota = 'da Ana'; const u = await Quil.login(); u.storage.set('cor', 'azul'); await Quil.session.save(); return 1")
        enter(s, "Beto de dois"); s.js("window.nota = 'do Beto'; await Quil.session.save(); return 1")
        s.js("localStorage.setItem('chave', 'valor'); const q = (n, up) => new Promise((ok, no) => { const r = indexedDB.open(n, 3); r.onupgradeneeded = () => up(r.result); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); }); const db = await q('salvos', d => d.createObjectStore('s')); " +
            "const t = db.transaction('s', 'readwrite'); for (let i = 0; i < 500; i++) t.objectStore('s').put({ i, fase: 'f' + i }, i); await new Promise(ok => t.oncomplete = ok); db.close(); const d = await Quil.sql.open('placar'); await d.exec('CREATE TABLE p(n TEXT, v INTEGER)'); await d.exec('INSERT INTO p VALUES (?, ?)', ['Ana', 77]); await d.close(); await Quil.fs.writeText('notas/um.txt', 'ação'); return 1")
        // um salvamento grande, que não comprime, para a queda cair no meio dele
        File(quil.container.repository.appDir(a.id), "data/mundo.bin").outputStream().use { o -> val r = java.util.Random(5); val b = ByteArray(1 shl 20); repeat(24) { r.nextBytes(b); o.write(b) } }
        val p = runBlocking { Continuity.quiesce(c, a.id); Continuity.pack(c, quil.app(a.id)) }; assertEquals(p.left.toString(), 0, p.left.size)
        val done = CountDownLatch(1); val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        Pairing.Sender(InetAddress.getByName("127.0.0.1"), p.file) { seen += it; if (it == "done") done.countDown() }.use { sender ->
            File(c.cacheDir, "dois.json").writeText(JSONObject().put("code", sender.code).put("port", Pairing.decode(sender.code)!!.port).put("sha", sha(p.file)).put("size", p.file.length()).put("mundo", sha(File(quil.container.repository.appDir(a.id), "data/mundo.bin"))).toString())
            val all = done.await(100, TimeUnit.SECONDS); assertTrue("o outro aparelho recebeu tudo: $seen", all); assertTrue("quem envia viu as quedas: $seen", seen.count { it.startsWith("interrupted") } >= 2)
        }
        p.file.delete(); quil.cleanUp(); QuilProfiles.list(c).filter { it.name.endsWith("de dois") }.forEach { QuilProfiles.remove(c, it.id) }
    }

    private fun receive() {
        val told = JSONObject(File(c.cacheDir, "dois.json").readText()); val t = Pairing.decode(told.getString("code"))!!
        // cada emulador fica atrás de uma rede própria: 10.0.2.2 é o computador, onde o intermediário repassa (e corta) a conexão
        val code = Pairing.encode(Pairing.Target(InetAddress.getByAddress(byteArrayOf(10, 0, 2, 2)), args.getString("porta")!!.toInt(), t.key)); val out = File(c.cacheDir, "dois.quilcont"); val states = ArrayList<String>()
        assertEquals(told.getLong("size"), Pairing.receive(code, out, state = { states += it })); assertEquals(told.getString("sha"), sha(out)); assertTrue("a conexão caiu e foi retomada: $states", states.isNotEmpty())
        val before = QuilProfiles.list(c).map { it.id }
        val e = runBlocking { val s = quil.container.stager.stageOwnFile(out, "dois.quilcont"); val i = s.incoming!!; val e = quil.container.repository.install(s.request, InstallMode.New, emptySet()); quil.installedIds().add(e.id); Continuity.apply(c, e, i); quil.app(e.id) }
        assertEquals(told.getString("mundo"), sha(File(quil.container.repository.appDir(e.id), "data/mundo.bin"))); assertEquals(setOf("Ana de dois", "Beto de dois"), Continuity.people(c, e.id).values.toSet())
        val s = quil.open(e); val o = s.obj("const db = await new Promise((ok, no) => { const r = indexedDB.open('salvos'); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); }); const n = await new Promise(ok => { const r = db.transaction('s').objectStore('s').count(); r.onsuccess = () => ok(r.result); }), v = db.version; db.close(); const d = await Quil.sql.open('placar'); const p = await d.query('SELECT v FROM p WHERE n = ?', ['Ana']); return { n, v, l: localStorage.getItem('chave'), p: JSON.stringify(p), t: await Quil.fs.readText('notas/um.txt') }")
        assertEquals(500, o.getInt("n")); assertEquals(3, o.getInt("v")); assertEquals("valor", o.getString("l")); assertTrue(o.getString("p"), "77" in o.getString("p")); assertEquals("ação", o.getString("t"))
        // a Ana entra aqui pela primeira vez, diz que é ela, e o trabalho dela aparece
        s.start("entrou", "const u = await Quil.login({ switchUser: true }); return { cor: await u.storage.get('cor') }"); quil.waitFor(20_000, "tela de entrada") { s.activity.pendingLogin != null }
        quil.instrumentation.runOnMainSync { s.activity.pendingLogin!!.answer.complete(LoginAnswer(null, NewProfile("Ana de dois", "🙂", "none", ""), "", true)) }
        quil.waitFor(20_000, "pergunta de quem é") { s.activity.pendingConfirm != null }; quil.instrumentation.runOnMainSync { s.activity.pendingConfirm!!.answer.complete(true) }
        assertEquals("azul", (s.result("entrou") as JSONObject).optString("cor")); quil.waitFor(10_000, "a nota da Ana") { s.raw("window.nota") == "\"da Ana\"" }
        out.delete(); s.close(); quil.cleanUp(); QuilProfiles.list(c).filter { it.id !in before }.forEach { QuilProfiles.remove(c, it.id) }
    }
}
