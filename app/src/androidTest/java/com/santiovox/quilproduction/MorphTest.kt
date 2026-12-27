package com.santiovox.quilproduction

import android.content.Intent
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.Morph
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** V5 F03: um app vira a interface do Quil sem poder prender ninguém nela. */
@RunWith(AndroidJUnit4::class)
class MorphTest {
    private val quil = QuilHarness()
    private val c get() = quil.context
    private val ua get() = quil.instrumentation.uiAutomation

    @Before
    fun before() { Morph.restore(c) }

    @After
    fun after() { Morph.restore(c); onMain { stages().forEach { it.finish() } }; quil.cleanUp() }

    private fun shell(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }
    private fun <T> onMain(block: () -> T): T { var r: T? = null; quil.instrumentation.runOnMainSync { r = block() }; @Suppress("UNCHECKED_CAST") return r as T }
    private fun stages() = listOf(Stage.RESUMED, Stage.PAUSED, Stage.STARTED, Stage.STOPPED).flatMap { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(it) }.filter { it is ShellActivity || it is MainActivity }
    private fun resumed() = onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull() }
    private fun web(v: View): WebView? = if (v is WebView) v else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { web(g.getChildAt(it)) } }
    private fun nodes(): List<AccessibilityNodeInfo> { val out = ArrayList<AccessibilityNodeInfo>(); fun walk(n: AccessibilityNodeInfo?) { n ?: return; out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }; walk(ua.fresh().rootInActiveWindow); return out }
    private fun onScreen(text: String) = nodes().firstOrNull { it.text?.contains(text) == true || it.contentDescription?.contains(text) == true }
    private fun see(text: String, ms: Long = 15_000) = quil.waitFor(ms, "«$text» na tela") { onScreen(text) != null }
    /** Só toca com o botão parado: durante a animação de entrada da janela a posição ainda muda e o toque cai fora. */
    private fun tap(text: String) {
        fun where() = nodes().firstOrNull { it.text?.toString() == text }?.let { n -> android.graphics.Rect().also { n.getBoundsInScreen(it) } }
        var r = android.graphics.Rect()
        quil.waitFor(15_000, "botão «$text» parado na tela") { val before = where(); android.os.SystemClock.sleep(400); val now = where(); if (now != null) r = now; now != null && now == before }
        shell("input tap ${r.centerX()} ${r.centerY()}")
    }

    /** O que o ícone do Quil faz. */
    private fun icon() = c.startActivity(c.packageManager.getLaunchIntentForPackage(c.packageName)!!)
    private fun shown(ms: Long = 20_000): QuilHarness.Session {
        var s: QuilHarness.Session? = null
        quil.waitFor(ms, "interface do app na tela") { (resumed() as? ShellActivity)?.let { a -> onMain { a.page }?.let { s = quil.Session(a, it) } }; s != null }
        quil.waitFor(ms, "página pronta") { s!!.raw("document.readyState + typeof window.Quil") == "\"completeobject\"" }
        return s!!
    }
    private fun original(ms: Long = 20_000) = quil.waitFor(ms, "interface original na tela") { resumed() is MainActivity }

    private fun drawer(): AppEntity = quil.installHtml(quil.instrumentation.context.assets.open("interface-propria.html").bufferedReader().use { it.readText() }, setOf("interface"))

    private fun ui(name: String, script: String): AppEntity = quil.installHtml(
        "<!doctype html><title>$name</title><script type=\"quil+json\">" + JSONObject().put("id", "com.quil.teste." + name.lowercase()).put("name", name).put("version", "1.0.0").put("permissions", JSONArray().put("interface")) +
            "</script><h1>$name</h1><script>$script</script>", setOf("interface"),
    )
    private val all = "Quil.interface.ready({ actions: ['open', 'search', 'import', 'organize', 'update', 'export', 'original'] })"

    @Test
    fun theUserTriesAnInterfaceKeepsItAndDoesEverythingFromIt() {
        val a = quil.install("Agenda"); quil.install("Bussola"); val work = "Trabalho ${System.nanoTime() % 100_000}"
        val g = drawer()
        val run = quil.open(g)
        run.start("pede", "return await Quil.interface.apply()")
        assertTrue(run.answerConfirm(true).contains("tudo volta sozinho")); run.result("pede")
        var s = shown()
        assertNull("experimentar não troca nada ainda", Morph.active(c))
        see("Usar esta interface no Quil?"); runCatching { quil.waitFor(9_000, "contagem") { onScreen("a de antes volta em") != null } }.onFailure { throw AssertionError("sem contagem; tela: ${nodes().mapNotNull { it.text }}; página: ${s.raw("document.body.innerText")}") }
        tap("Usar esta")
        quil.waitFor(5_000, "escolha guardada") { Morph.active(c) == g.id }
        quil.waitFor(5_000, "a faixa some") { onScreen("Usar esta interface no Quil?") == null }

        // procurar (sem acento), organizar e favoritar valem no Quil inteiro
        s.js("acoes.search('bussola'); return 1")
        assertEquals("Bussola", s.js("return [...document.querySelectorAll('.abre b')].map(x => x.textContent).join()"))
        s.js("acoes.search(''); const id = await Quil.interface.createFolder({ name: '$work' }); await Quil.interface.move('${a.id}', id); await Quil.interface.favorite('${a.id}'); return 1")
        val lib = quil.container.library
        val place = runBlocking { lib.places().first().first { it.appId == a.id } }
        val folder = runBlocking { lib.folders().first().first { it.id == place.folderId } }
        assertEquals(work, folder.name); assertTrue(place.favorite)
        quil.waitFor(5_000, "a interface soube da mudança") { s.raw("document.getElementById('pastas').textContent.includes('$work')") == "true" }

        // exportar, detalhes e importar abrem nas telas do Quil, e voltar delas volta para a interface
        for ((action, text) in listOf("acoes.export('${a.id}')" to "Agenda", "Quil.interface.native('details', '${a.id}')" to "Agenda", "Quil.interface.native('settings')" to "Ajustes")) {
            s.js("await $action; return 1"); original(); see(text)
            onMain { (stages().first { it is MainActivity } as MainActivity).onBackPressedDispatcher.onBackPressed() }
            s = shown()
        }
        s.js("await acoes.open('${a.id}'); return 1")
        quil.waitFor(15_000, "o app abre") { resumed()?.let { it is RunnerActivity && it !is ShellActivity } == true }
        onMain { resumedActivity()!!.finish() }

        // pelo ícone do Quil abre a escolhida; segurar o ícone oferece a original
        shell("input keyevent KEYCODE_HOME"); quil.waitFor(10_000, "tela inicial do Android") { resumed() == null }; icon(); shown()
        assertTrue(androidx.core.content.pm.ShortcutManagerCompat.getDynamicShortcuts(c).any { it.shortLabel == "Interface original" })
        c.startActivity(Intent(c, MainActivity::class.java).setAction(MainActivity.ACTION_ORIGINAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        original(); assertNull(Morph.active(c)); assertNull("pedir a original não é falha", Morph.notice(c))
        runBlocking { lib.delete(folder.id) }
        assertEquals("nada mudou nos apps", a.copy(lastOpenedAt = null, thumbAt = 0), quil.app(a.id).copy(lastOpenedAt = null, thumbAt = 0))
    }

    private fun resumedActivity() = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()

    @Test
    fun anInterfaceThatFailsGivesTheOriginalBackWithTheReason() {
        val a = quil.install("Guardado", listOf("notifications"))
        fun fails(app: AppEntity, reason: String, ms: Long, act: (() -> Unit)? = null) {
            Morph.keep(c, app); icon(); if (act != null) { shown(); act() }
            quil.waitFor(ms, "a original volta") { Morph.active(c) == null && resumed() is MainActivity }
            val n = Morph.notice(c); assertNotNull(n); assertTrue(n!!.reason, n.reason.contains(reason))
            see("A interface original voltou"); see(reason); tap("Entendi"); quil.waitFor(5_000, "aviso lido") { Morph.notice(c) == null }
        }
        fails(ui("Muda", "1"), "não respondeu", 30_000)
        fails(ui("Incompleta", "Quil.interface.ready({ actions: ['open', 'search'] }).catch(() => 0)"), "importar", 15_000)
        val r = ui("Retirada", all)
        fails(r, "permissão", 20_000) { quil.set(r, QuilPermission.INTERFACE, PermState.DENY) }
        val d = ui("Apagada", all)
        fails(d, "removido", 20_000) { runBlocking { AppCleanup.onRemove(c, d.id); quil.container.repository.remove(d.id) }; quil.installedIds().remove(d.id); icon() }
        val now = quil.app(a.id); assertEquals(a.grantedPermissions, now.grantedPermissions); assertEquals(a.sha256, now.sha256)
    }

    @Test
    fun aFailedTrialKeepsTheInterfaceThatWasInUseAndSilenceUndoesTheTrial() {
        val good = ui("Boa", all); val bad = ui("Ruim", "Quil.interface.ready({ actions: [] }).catch(() => 0)"); val other = ui("Outra", all)
        Morph.keep(c, good); icon(); shown()
        onMain { Morph.begin(resumedActivity()!!, bad) }
        quil.waitFor(20_000, "a que estava em uso volta") { Morph.trial() == null && Morph.effective(c) == good.id && resumed() is ShellActivity }
        assertEquals("Boa", shown().js("return document.querySelector('h1').textContent"))
        onMain { Morph.begin(resumedActivity()!!, other) }
        see("Usar esta interface no Quil?"); assertEquals("Outra", shown().js("return document.querySelector('h1').textContent"))
        quil.waitFor(45_000, "sem resposta, volta sozinha") { Morph.trial() == null && resumed() is ShellActivity }
        assertEquals("Boa", shown().js("return document.querySelector('h1').textContent")); assertEquals(good.id, Morph.active(c))
    }
}
