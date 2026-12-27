package com.santiovox.quilproduction

import android.content.Intent
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.ImportException
import com.santiovox.quilproduction.importer.StagedImport
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Continuity.Relation
import com.santiovox.quilproduction.runtime.Pairing
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile

/** V5 F06: um app em uso muda de aparelho. As duas "pontas" são duas instalações do mesmo Quil; a rede e os arquivos são de verdade. */
@RunWith(AndroidJUnit4::class)
class ContinuityFlowTest {
    private val quil = QuilHarness()
    private val c get() = quil.context
    private val repo get() = quil.container.repository
    private val dir by lazy { File(c.cacheDir, "continua-${System.nanoTime()}").apply { mkdirs() } }

    @After
    fun after() { dir.wipe(); quil.cleanUp() }

    private val page = "<!doctype html><title>Diario</title><script type=\"quil+json\">{\"id\":\"com.quil.teste.diario\",\"name\":\"Diario\",\"version\":\"1.0.0\",\"permissions\":[\"camera\",\"notifications\"]}</script><h1>Diario</h1>" +
        "<script>window.page = 1; Quil.session.onSave(() => ({ page: window.page, tela: innerWidth })); Quil.session.onRestore((s, i) => { window.volta = { s, i, tema: localStorage.getItem('tema') }; if (s) window.page = s.page; });</script>"

    private fun diary(): AppEntity {
        val a = quil.installHtml(page, setOf("camera", "notifications"))
        val s = quil.open(a)
        s.js(
            "localStorage.setItem('tema', 'escuro'); await Quil.fs.writeFile('notas/um.txt', 'primeira'); const d = await Quil.sql.open('diario'); await d.exec('create table t(x)'); await d.exec('insert into t values (?)', [41]); " +
                "await Quil.secrets.set('chave', 'segredo-que-fica'); window.page = 7; await Quil.session.save(); return 1",
        )
        return a
    }

    /** Monta o pacote como a tela faz (com o app ainda aberto e o banco aberto: ele é fechado antes). */
    private fun pack(a: AppEntity): File = runBlocking { Continuity.quiesce(c, a.id); val p = Continuity.pack(c, quil.app(a.id)); File(dir, "p-${System.nanoTime()}.quilcont").also { p.file.copyTo(it); p.file.delete() } }
    private fun stage(f: File): StagedImport = runBlocking { quil.container.stager.stageOwnFile(f, "recebido.quilcont") }
    private fun install(s: StagedImport, over: AppEntity? = null): AppEntity = runBlocking {
        val i = s.incoming!!
        over?.let { Continuity.quiesce(c, it.id) }
        val r = if (over == null && i.local != null) Continuity.renamed(s.request, i) else s.request
        val e = repo.install(r, if (over == null) InstallMode.New else InstallMode.Update(over.id), over?.grantedPermissions ?: emptySet()); quil.installedIds().add(e.id)
        Continuity.apply(c, e, i); e
    }
    private fun note(s: QuilHarness.Session) = s.js("return await Quil.fs.readText('notas/um.txt')")
    private fun x(s: QuilHarness.Session) = s.js("const d = await Quil.sql.open('diario'); const r = await d.query('select x from t'); await d.close(); return JSON.stringify(r)").toString()

    @Test
    fun theWorkArrivesWithoutPermissionsOrSecretsAndGoesBack() {
        val a = diary(); val f = pack(a)
        assertFalse("o app fechou para copiar", RunnerActivity.isLive(a.id))
        assertFalse("o segredo não vai", "segredo-que-fica" in java.util.zip.ZipFile(f).use { z -> z.entries().asSequence().joinToString { e -> String(z.getInputStream(e).readBytes(), Charsets.ISO_8859_1) } })
        // o outro aparelho nunca viu este projeto
        val rec = Continuity.record(c, a.id).toString(); Continuity.forget(c, a.id)
        val s = stage(f); assertEquals(Relation.NEW, s.incoming!!.relation); assertTrue(s.incoming!!.hasSession)
        val b = install(s); assertNotEquals(a.id, b.id)
        assertTrue("nenhuma permissão veio", quil.app(b.id).grantedPermissions.isEmpty())
        val p = quil.open(b)
        quil.waitFor(10_000, "sessão devolvida") { p.raw("!!window.volta") == "true" }
        val v = p.obj("return window.volta"); val i = v.getJSONObject("i")
        assertEquals(7, v.getJSONObject("s").getInt("page")); assertEquals("escuro", v.getString("tema")); assertTrue(v.toString(), i.getBoolean("moved")); assertTrue(i.getJSONObject("here").getJSONObject("choices").has("fps")); assertTrue(i.getJSONObject("from").getString("name").isNotEmpty())
        assertEquals("primeira", note(p)); assertTrue(x(p), "41" in x(p)); assertTrue(p.js("return String(await Quil.secrets.get('chave'))").toString() in setOf("null", "undefined"))
        // continua lá e volta: este lado reconhece que é a continuação
        p.js("await Quil.fs.writeFile('notas/um.txt', 'segunda'); window.page = 9; await Quil.session.save(); return 1")
        val back = pack(b); runBlocking { com.santiovox.quilproduction.runtime.AppCleanup.onRemove(c, b.id); repo.remove(b.id) }; quil.installedIds().remove(b.id)
        File(c.filesDir, "continuidade/${a.id}.json").writeText(rec)
        val r = stage(back); assertEquals(Relation.FORWARD, r.incoming!!.relation); assertEquals(a.id, r.existing!!.id)
        install(r, a)
        assertEquals("as permissões daqui ficam", setOf("camera", "notifications"), quil.app(a.id).grantedPermissions)
        val o = quil.open(quil.app(a.id)); quil.waitFor(10_000, "sessão de volta") { o.raw("!!window.volta") == "true" }
        assertEquals("segunda", note(o)); assertEquals(9, o.obj("return window.volta").getJSONObject("s").getInt("page"))
        // a versão de antes está em Versões, com dados e sessão
        val old = runBlocking { repo.versions.list(a.id) }.first(); assertTrue(old.hasData)
        runBlocking { repo.versions.restore(a.id, old.id, true) } // com o app aberto: a própria troca o fecha
        assertFalse("a troca fechou o app aberto", RunnerActivity.isLive(a.id))
        val z = quil.open(quil.app(a.id)); quil.waitFor(10_000, "sessão antiga") { z.raw("!!window.volta") == "true" }
        assertEquals("primeira", note(z)); assertEquals(7, z.obj("return window.volta").getJSONObject("s").getInt("page"))
    }

    @Test
    fun whenBothSidesChangeBothWorksStay() {
        val a = diary(); val f = pack(a)
        assertEquals("nada mudou desde então", Relation.SAME, stage(f).also { assertTrue(it.identical) }.incoming!!.relation)
        // o outro aparelho mudou uma coisa; este mudou outra
        val rec = Continuity.record(c, a.id).toString(); Continuity.forget(c, a.id); val b = install(stage(f))
        val there = quil.open(b); there.js("await Quil.fs.writeFile('notas/um.txt', 'de la'); return 1"); val g = pack(b)
        runBlocking { com.santiovox.quilproduction.runtime.AppCleanup.onRemove(c, b.id); repo.remove(b.id) }; quil.installedIds().remove(b.id); File(c.filesDir, "continuidade/${a.id}.json").writeText(rec)
        val here = quil.open(quil.app(a.id)); here.js("await Quil.fs.writeFile('notas/um.txt', 'daqui'); return 1"); runBlocking { Continuity.quiesce(c, a.id) }
        assertEquals("o pacote velho não é novidade", Relation.BEHIND, stage(f).also { assertFalse(it.identical) }.incoming!!.relation)
        val s = stage(g); assertEquals(Relation.CONFLICT, s.incoming!!.relation)
        val copy = install(s); assertTrue(copy.name, copy.name.startsWith("Diario (de "))
        assertEquals("daqui", note(quil.open(quil.app(a.id)))); assertEquals("de la", note(quil.open(copy)))
    }

    @Test
    fun aDamagedOrHostilePackageInstallsNothing() {
        val a = diary(); val f = pack(a); val before = quil.container.registry.let { File(c.filesDir, "apps").list()?.size }
        fun remake(change: (String, ByteArray) -> Pair<String, ByteArray>?) = File(dir, "m-${System.nanoTime()}.quilcont").also { out ->
            java.util.zip.ZipOutputStream(out.outputStream()).use { z -> java.util.zip.ZipFile(f).use { i -> i.entries().asSequence().forEach { e -> change(e.name, i.getInputStream(e).readBytes())?.let { (n, b) -> z.putNextEntry(java.util.zip.ZipEntry(n)); z.write(b); z.closeEntry() } } } }
        }
        fun head(edit: (JSONObject) -> Unit) = remake { n, b -> n to if (n == Continuity.MANIFEST) JSONObject(String(b)).also(edit).toString().toByteArray() else b }
        fun files(o: JSONObject): JSONArray = o.getJSONArray("files")
        val bad = listOf(
            "arquivo trocado" to remake { n, b -> n to if (n == "f/0") b + 1 else b },
            "arquivo faltando" to remake { n, b -> if (n == "f/0") null else n to b },
            "sobe de pasta" to head { files(it).getJSONObject(0).put("path", "../../fora.txt") },
            "caminho absoluto" to head { files(it).getJSONObject(0).put("path", "/data/fora.txt") },
            "pasta inventada" to head { files(it).getJSONObject(0).put("root", "shared_prefs") },
            "sessão trocada" to head { it.put("session", JSONObject().put("state", "outra")) },
            "formato do futuro" to head { it.put("format", "quilcont/9") },
            "cortado" to File(dir, "corte.quilcont").also { o -> f.copyTo(o); RandomAccessFile(o, "rw").use { it.setLength(f.length() / 2) } },
        )
        for ((what, file) in bad) assertThrows(what, ImportException::class.java) { stage(file) }
        assertEquals(before, quil.container.registry.let { File(c.filesDir, "apps").list()?.size })
        assertTrue("sobras na quarentena", File(c.cacheDir, "import").walkTopDown().none { it.name.endsWith(".dados") })
    }

    @Test
    fun theScreensSendByCodeAndReceiveIntoTheReview() {
        val a = diary(); runBlocking { Continuity.quiesce(c, a.id) }; val ua = quil.instrumentation.uiAutomation
        fun nodes(): List<AccessibilityNodeInfo> { val out = ArrayList<AccessibilityNodeInfo>(); fun walk(n: AccessibilityNodeInfo?) { n ?: return; out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }; walk(ua.fresh().rootInActiveWindow); return out }
        fun see(t: String) = quil.waitFor(20_000, "«$t» na tela") { nodes().any { it.text?.contains(t) == true } }
        fun tap(t: String) { see(t); val r = android.graphics.Rect(); nodes().first { it.text?.toString() == t }.getBoundsInScreen(r); android.os.ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand("input tap ${r.centerX()} ${r.centerY()}")).use { it.readBytes() } }
        // do próprio app: Quil.session.send() abre a tela de enviar
        quil.open(quil.app(a.id)).start("envio", "await Quil.session.send(); return 1")
        see("Continuar em outro aparelho"); tap("Mostrar código"); see("No outro aparelho")
        val code = nodes().mapNotNull { it.text?.toString() }.first { Pairing.decode(it) != null }
        val out = File(dir, "pela-rede.quilcont"); assertTrue(Pairing.receive(code, out) > 0); see("Pronto."); assertEquals(Relation.SAME, stage(out).incoming!!.relation)
        // receber: o código digitado leva à revisão, com a origem na tela
        Continuity.forget(c, a.id)
        val address = Pairing.localAddress(c)!!
        Pairing.Sender(address, out) {}.use { sender ->
            c.startActivity(Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "receber").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); see("Receber de outro aparelho")
            quil.waitFor(10_000, "campo do código") { nodes().any { it.isEditable } }
            nodes().first { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, android.os.Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, sender.code) })
            SystemClock.sleep(400); tap("Receber"); see("Vem de"); see("Nenhuma permissão veio junto")
        }
        val shot = File("/data/local/tmp/continuar.png"); android.os.ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand("screencap -p ${shot.path}")).use { it.readBytes() }
    }
}
