package com.santiovox.quilproduction

import android.app.Instrumentation
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.runtime.CentralHandle
import com.santiovox.quilproduction.runtime.EmergencyStop
import com.santiovox.quilproduction.runtime.ProcessRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** AD-06, AD-21 e AD-24: a Central por cima do app, a alça na borda, a leitura da página e a parada de emergência, operadas como a pessoa opera. */
@RunWith(AndroidJUnit4::class)
class CentralTest {
    private val quil = QuilHarness(); private val c get() = quil.context; private val screen = TestScreen()

    @After fun after() {
        ReadAloud.close(c); CentralHandle.set(c, false); screen.shell("appops set ${c.packageName} SYSTEM_ALERT_WINDOW default"); screen.shell("input keyevent KEYCODE_HOME"); quil.cleanUp()
    }

    private fun focused(a: android.app.Activity): Boolean { var f = false; quil.instrumentation.runOnMainSync { f = a.hasWindowFocus() }; return f }

    /** Aperta o botão Xbox e devolve a Central com o foco e quanto levou. */
    private fun guide(): Pair<HubActivity, Long> {
        val m = Instrumentation.ActivityMonitor(HubActivity::class.java.name, null, false); quil.instrumentation.addMonitor(m)
        try {
            val t = SystemClock.elapsedRealtime(); screen.pad(KeyEvent.KEYCODE_BUTTON_MODE)
            val hub = m.waitForActivityWithTimeout(10_000) as HubActivity? ?: throw AssertionError("a Central não abriu")
            quil.waitFor(10_000, "foco na Central") { focused(hub) }; return hub to SystemClock.elapsedRealtime() - t
        } finally { quil.instrumentation.removeMonitor(m) }
    }

    @Test fun theGuideButtonOpensTheCentralAndBReturnsToTheSameApp() {
        val app = quil.install("Partida em andamento"); val s = quil.open(app); s.raw("window.pontos = 42"); val times = ArrayList<Long>()
        repeat(6) { i ->
            val (hub, ms) = guide(); times += ms
            if (i == 0) { screen.see("Voltar ao app"); screen.see("Partida em andamento"); assertTrue("quem veio do controle precisa de um item com foco", screen.focused().isNotBlank()) }
            if (i % 2 == 0) screen.pad(KeyEvent.KEYCODE_BUTTON_B) else screen.pad(KeyEvent.KEYCODE_BUTTON_MODE)
            quil.waitFor(10_000, "a Central fecha") { hub.isFinishing || hub.isDestroyed }; quil.waitFor(10_000, "o app volta a ter o foco") { focused(s.activity) }
        }
        assertEquals("a página recomeçou", "42", s.raw("window.pontos"))
        val sorted = times.sorted(); Log.i("QuilTeste", "Central: aberturas em ms $times, mediana ${sorted[sorted.size / 2]}")
        assertTrue("a Central demorou: $times", sorted[sorted.size / 2] < 2_500)
    }

    @Test fun theHandleWorksOverOtherScreensAndGoesAwayWithThePermission() {
        quil.open(quil.install("Aberto antes")).close() // sem nenhum app usado a Central não mostra «Continuar»
        screen.shell("appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow"); quil.waitFor(5_000, "autorização") { android.provider.Settings.canDrawOverlays(c) }
        CentralHandle.set(c, true); quil.waitFor(5_000, "a alça") { CentralHandle.shown }
        screen.shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(1_500); screen.tap("Abrir a Central do Quil"); screen.see("Central do Quil"); screen.see("Continuar", 8_000)
        screen.shell("input keyevent KEYCODE_BACK"); screen.shell("appops set ${c.packageName} SYSTEM_ALERT_WINDOW deny")
        quil.waitFor(8_000, "a alça se recolhe sem a autorização") { !CentralHandle.shown }; assertTrue("a escolha da pessoa continua guardada", CentralHandle.wanted(c))
        screen.shell("appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow"); quil.waitFor(5_000, "autorização de volta") { android.provider.Settings.canDrawOverlays(c) }; CentralHandle.sync(c); quil.waitFor(5_000, "a alça volta") { CentralHandle.shown }
    }

    /** Android 14+: sem a autorização explícita de quem dispara o PendingIntent, o toque não abria nada e ninguém avisava. */
    @Test fun tappingANotificationInTheCentralOpensTheOtherApp() {
        val other = quil.instrumentation.context.packageName; val listener = com.santiovox.quilproduction.runtime.QuilNotificationListener.component(c).flattenToString(); val saved = com.santiovox.quilproduction.ui.CentralBlock.load(c)
        fun note(extra: String = "") = screen.shell("am broadcast --receiver-foreground -n $other/com.santiovox.quilproduction.fixtures.NoteFixture$extra")
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) screen.shell("pm grant $other android.permission.POST_NOTIFICATIONS")
            screen.shell("cmd notification allow_listener $listener"); quil.waitFor(15_000, "acesso às notificações") { com.santiovox.quilproduction.runtime.QuilNotificationListener.instance != null }
            com.santiovox.quilproduction.ui.CentralBlock.save(c, listOf(com.santiovox.quilproduction.ui.CentralBlock.NOTES to true)); quil.open(quil.install("Jogo no meio")); note()
            SystemClock.sleep(12_000) // o outro app precisa estar parado: logo depois de rodar ele ainda pode abrir telas sozinho
            guide(); screen.reach("Encomenda a caminho"); quil.waitFor(10_000, "a tela do outro app") { "PlainWebViewActivity" in screen.shell("dumpsys activity activities").lines().filter { "ResumedActivity" in it }.joinToString() }
        } finally { note(" --ez tirar true"); com.santiovox.quilproduction.ui.CentralBlock.save(c, saved); screen.shell("cmd notification disallow_listener $listener") }
    }

    @Test fun theOpenPageIsReadAloudFromTheCentral() {
        val app = quil.install("Receita do bolo"); val s = quil.open(app); s.raw("document.body.insertAdjacentHTML('beforeend', '<p>Misture a farinha com os ovos e leve ao forno por quarenta minutos.</p>')")
        guide(); screen.tap("Ler a página"); quil.waitFor(20_000, "a leitura começa") { ReadAloud.state.value?.let { it.playing && it.word != null } == true }
        val now = ReadAloud.state.value!!; assertTrue(now.text, "Misture a farinha" in now.text && "Receita do bolo" in now.text); ReadAloud.pause(c); assertFalse(ReadAloud.state.value!!.playing); screen.tap("Ler a página"); screen.see("Parar a leitura"); screen.tap("Parar a leitura"); quil.waitFor(5_000, "a leitura para") { ReadAloud.state.value == null }
    }

    @Test fun emergencyStopEndsEverythingAndKeepsTheData() {
        val app = quil.install("Programa preso"); val s = quil.open(app)
        s.obj("await Quil.fs.writeText('nota.txt', 'guardada'); window.p = await Quil.python.spawn('import time\\nwhile True: time.sleep(0.01)'); return { ok: true };")
        quil.waitFor(20_000, "o programa roda") { ProcessRegistry.list(app.id).isNotEmpty() }; val t = SystemClock.elapsedRealtime()
        val n = runBlocking { EmergencyStop.stop(c, app.id) }; Log.i("QuilTeste", "parada de emergência: $n programas em ${SystemClock.elapsedRealtime() - t} ms")
        assertTrue("encerrou $n", n >= 1); assertEquals(emptyList<Any>(), ProcessRegistry.list(app.id)); quil.waitFor(5_000, "a janela fecha") { !RunnerActivity.isLive(app.id) }
        assertFalse("nada segura o Quil acordado por este app", quil.container.keeper.isActiveForApp(app.id))
        assertEquals("guardada", File(quil.container.repository.appDir(app.id), "data/nota.txt").readText()); assertEquals("Programa preso", quil.app(app.id).name)
        SystemClock.sleep(1_000); assertEquals("voltou sozinho", emptyList<Any>(), ProcessRegistry.list(app.id))
        val again = quil.open(app); assertEquals("guardada", again.obj("return { t: await Quil.fs.readText('nota.txt') };").getString("t"))
    }
}
