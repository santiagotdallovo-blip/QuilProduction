package com.santiovox.quilproduction

import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Um app escolhe a hora do pedido de permissão: o aperto que já estava a caminho (botão A no meio do jogo, toque repetido) não pode virar um "sim". */
@RunWith(AndroidJUnit4::class)
class PromptSafetyTest {
    private val quil = QuilHarness()
    @After fun cleanUp() = quil.cleanUp()
    private val ua get() = quil.instrumentation.uiAutomation

    /** O Compose não responde a findAccessibilityNodeInfosByText: percorre a árvore. */
    private fun find(n: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        if (n.text?.toString() == "Permitir sempre") n else (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { find(it) } }

    private fun allowButton(): Rect {
        val r = Rect(); var last = Rect()
        quil.waitFor(15_000, "botão Permitir sempre, parado") { // a janela entra com animação: a posição só vale quando se repete
            val node = ua.rootInActiveWindow?.let { find(it) }
            last = Rect(r); r.setEmpty(); node?.getBoundsInScreen(r); SystemClock.sleep(120)
            node != null && r.height() > 0 && r == last
        }
        return r
    }

    private fun tap(r: Rect) {
        val t = SystemClock.uptimeMillis()
        for (a in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) MotionEvent.obtain(t, SystemClock.uptimeMillis(), a, r.exactCenterX(), r.exactCenterY(), 0).run {
            source = InputDevice.SOURCE_TOUCHSCREEN; ua.injectInputEvent(this, false); recycle()
        }
    }

    @Test
    fun mashingTheControllerNeverGrantsAPermission() {
        val s = quil.open(quil.install("Pressa", permissions = listOf("location"), granted = emptyList()))
        quil.waitFor(10_000, "página com o foco") { s.activity.hasWindowFocus() && s.page.view.hasFocus() }
        quil.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN) // sai do modo de toque, como quem joga com o controle
        s.start("p", "return await Quil.permissions.request('location')")
        val end = SystemClock.uptimeMillis() + 20_000; var asked = false
        while (SystemClock.uptimeMillis() < end) {
            val open = s.activity.pendingPrompt != null
            if (asked && !open) break
            asked = asked || open
            runCatching { quil.instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER) } // a janela muda no meio: a tecla pode não ter destino
            SystemClock.sleep(60)
        }
        assertTrue("o pedido apareceu", asked)
        assertEquals(false, s.result("p"))
    }

    /** O magenta de uma janela por cima, misturado com o que estiver embaixo. */
    private fun painted(r: Rect): Boolean {
        val shot = ua.takeScreenshot()!!.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        return listOf(0.08f, 0.3f, 0.7f, 0.92f).count { val p = shot.getPixel(r.left + (r.width() * it).toInt(), r.centerY()); Color.red(p) > 185 && Color.blue(p) > 185 && Color.green(p) < 70 } >= 3
    }

    @Test
    fun aWindowThatLetsTouchesThroughCannotCoverTheQuestion() {
        val c = quil.instrumentation.targetContext; val other = quil.instrumentation.context.packageName
        fun shell(cmd: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }
        for (p in listOf(c.packageName, other)) shell("appops set $p SYSTEM_ALERT_WINDOW allow")
        quil.waitFor(5_000, "autorização do Android") { Settings.canDrawOverlays(c) }
        val s = quil.open(quil.install("Disfarce", permissions = listOf("camera", "location", "overlay.elements"), granted = listOf("overlay.elements")))
        // 1. um elemento de um app do Quil, por cima de tudo, que deixa o toque passar
        s.js("await Quil.overlay.filter({color: '#ff00ff', opacity: 1, persist: true}); return 1")
        val middle = Rect(100, c.resources.displayMetrics.heightPixels / 2 - 20, c.resources.displayMetrics.widthPixels - 100, c.resources.displayMetrics.heightPixels / 2 + 20)
        quil.waitFor(8_000, "o filtro cobre o app") { painted(middle) }
        s.start("p", "return await Quil.permissions.request('camera')")
        val yes = allowButton(); SystemClock.sleep(1_200)
        assertFalse("nada por cima da pergunta", painted(yes)); tap(yes); assertEquals(true, s.result("p"))
        quil.waitFor(8_000, "o elemento volta depois da resposta") { painted(middle) }
        s.js("await Quil.overlay.close(); return 1"); quil.waitFor(8_000, "sem o filtro") { !painted(middle) }
        // 2. a janela de outro app do aparelho (o APK de teste, no processo dele)
        fun outside(on: Boolean) = shell("am start -n $other/com.santiovox.quilproduction.fixtures.VeuActivity --ez ligar $on")
        outside(true)
        try {
            quil.waitFor(8_000, "a janela de fora cobre o app") { painted(middle) }
            s.start("q", "return await Quil.permissions.request('location')")
            val b = allowButton(); SystemClock.sleep(1_200)
            if (Build.VERSION.SDK_INT >= 31) assertFalse("o Android tira a janela de fora", painted(b))
            else {
                assertTrue("antes do 12 ela continua por cima", painted(b)); tap(b); SystemClock.sleep(800); assertNotNull("um toque às cegas não autoriza", s.activity.pendingPrompt)
                outside(false); quil.waitFor(8_000, "sem a janela de fora") { !painted(b) }; SystemClock.sleep(400)
            }
            tap(b); assertEquals(true, s.result("q"))
        } finally { outside(false) }
    }

    /** O app sem rede roda em outro processo do Quil: a pergunta dele também tira da frente o que este processo desenha. */
    @Test
    fun theQuestionOfASealedAppIsUncoveredToo() {
        org.junit.Assume.assumeTrue("o processo sem rede precisa de um WebView atual", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val c = quil.instrumentation.targetContext; ua.executeShellCommand("appops set ${c.packageName} SYSTEM_ALERT_WINDOW allow").close()
        quil.waitFor(5_000, "autorização do Android") { Settings.canDrawOverlays(c) }
        val s = quil.open(quil.install("Disfarce", permissions = listOf("overlay.elements")))
        s.js("await Quil.overlay.filter({color: '#ff00ff', opacity: 1, persist: true}); return 1")
        val dm = c.resources.displayMetrics; val middle = Rect(100, dm.heightPixels / 2 - 20, dm.widthPixels - 100, dm.heightPixels / 2 + 20)
        quil.waitFor(8_000, "o filtro cobre o app") { painted(middle) }
        val app = quil.installHtml("<!doctype html><meta charset=utf-8><title>Estrito</title><body><script>Quil.permissions.request('camera').then(r => Quil.fs.writeText('r.txt', String(r)))</script>", emptySet())
        com.santiovox.quilproduction.runtime.Isolation.setStrict(c, app.id, true)
        try {
            c.startActivity(RunnerActivity.intent(c, app.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            val yes = allowButton(); SystemClock.sleep(1_200)
            assertFalse("nada por cima da pergunta do outro processo", painted(yes)); tap(yes)
            val dir = quil.container.repository.dataDir(app.id)
            quil.waitFor(10_000, "resposta") { dir.walkTopDown().any { it.name == "r.txt" && it.length() > 0 } }; assertEquals("true", dir.walkTopDown().first { it.name == "r.txt" }.readText())
            quil.waitFor(8_000, "o elemento volta depois da resposta") { painted(middle) }
        } finally {
            c.getSystemService(android.app.ActivityManager::class.java).runningAppProcesses?.filter { it.processName.endsWith(":selado") }?.forEach { android.os.Process.killProcess(it.pid) }
        }
    }

    @Test
    fun aRepeatedTapDoesNotAnswerTheNextRequest() {
        val s = quil.open(quil.install("Dois pedidos", permissions = listOf("camera", "microphone"), granted = emptyList()))
        s.start("p", "return (await Promise.all(['camera', 'microphone'].map(n => Quil.permissions.request(n)))).join()")
        val first = allowButton(); SystemClock.sleep(900)
        val one = s.activity.pendingPrompt!!; tap(first)
        var before = SystemClock.uptimeMillis(); val limit = before + 10_000
        while (s.activity.pendingPrompt.let { it == null || it === one }) { before = SystemClock.uptimeMillis(); assertTrue("segundo pedido", before < limit); SystemClock.sleep(5) }
        val two = s.activity.pendingPrompt!!
        // a proteção começa quando o pedido é desenhado, sempre depois de "before": todo toque começado até aqui cai dentro dela
        while (SystemClock.uptimeMillis() - before < 600) { tap(first); SystemClock.sleep(40) }
        SystemClock.sleep(300)
        assertNotNull("o toque repetido respondeu ao segundo pedido", s.activity.pendingPrompt?.takeIf { it === two })
        val second = allowButton(); assertTrue("o toque caiu mesmo no botão", second.contains(first.centerX(), first.centerY()))
        SystemClock.sleep(800); tap(second)
        assertEquals("true,true", s.result("p")); quil.waitFor(5_000, "diálogo fechado") { s.activity.pendingPrompt == null }; assertNull(s.activity.pendingPrompt)
    }
}
