package com.santiovox.quilproduction

import android.app.KeyguardManager
import android.content.res.Configuration
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.ScreenLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Quil.customization e Quil.lockscreen.lock (4.5.1): tema do sistema (paleta dinâmica e cores do papel de parede), CSS,
 * aviso ao trocar o tema escuro do sistema, gestos com toques de verdade (injetados no sistema de entrada do Android, não
 * eventos de JavaScript) e o bloqueio real da tela pelo administrador do aparelho.
 */
@RunWith(AndroidJUnit4::class)
class CustomizationTest {
    private val quil = QuilHarness()

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    /** A janela que recebe as teclas agora. (executeShellCommand não entende "|": o filtro é feito aqui.) */
    private fun focused() = shell("dumpsys window").lineSequence().filter { "mCurrentFocus" in it }.joinToString()

    @After
    fun tearDown() = quil.cleanUp()

    // ---------------------------------------------------------------- toques injetados (coordenadas da página em CSS px)

    private class Origin(val x: Int, val y: Int, val density: Float)

    private fun origin(s: QuilHarness.Session): Origin {
        val loc = IntArray(2)
        quil.instrumentation.runOnMainSync { s.page.view.getLocationOnScreen(loc) }
        return Origin(loc[0], loc[1], quil.context.resources.displayMetrics.density)
    }

    private fun inject(e: MotionEvent) {
        e.source = InputDevice.SOURCE_TOUCHSCREEN
        assertTrue("toque recusado", quil.instrumentation.uiAutomation.injectInputEvent(e, true))
        e.recycle()
    }

    private fun one(o: Origin, path: List<Pair<Float, Float>>, totalMs: Long, holdMs: Long = 0) {
        fun sx(x: Float) = o.x + x * o.density
        fun sy(y: Float) = o.y + y * o.density
        val down = SystemClock.uptimeMillis()
        inject(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, sx(path[0].first), sy(path[0].second), 0))
        if (holdMs > 0) SystemClock.sleep(holdMs)
        val step = if (path.size > 1) totalMs / (path.size - 1) else 0
        for (i in 1 until path.size) {
            SystemClock.sleep(step)
            inject(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, sx(path[i].first), sy(path[i].second), 0))
        }
        if (path.size == 1 && holdMs == 0L) SystemClock.sleep(40)
        val last = path.last()
        inject(MotionEvent.obtain(down, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, sx(last.first), sy(last.second), 0))
    }

    private fun pinch(o: Origin, cx: Float, cy: Float, from: Float, to: Float) {
        val props = Array(2) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun coords(r: Float) = Array(2) { i ->
            MotionEvent.PointerCoords().apply {
                x = o.x + (cx + if (i == 0) -r else r) * o.density; y = o.y + cy * o.density; pressure = 1f; size = 1f
            }
        }
        fun ev(down: Long, action: Int, count: Int, r: Float) = MotionEvent.obtain(
            down, SystemClock.uptimeMillis(), action, count, props.copyOf(count).requireNoNulls(), coords(r).copyOf(count).requireNoNulls(),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        val down = SystemClock.uptimeMillis()
        inject(ev(down, MotionEvent.ACTION_DOWN, 1, from))
        inject(ev(down, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, from))
        for (k in 1..10) {
            SystemClock.sleep(25)
            inject(ev(down, MotionEvent.ACTION_MOVE, 2, from + (to - from) * k / 10))
        }
        inject(ev(down, MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), 2, to))
        inject(ev(down, MotionEvent.ACTION_UP, 1, to))
    }

    private fun gestures(s: QuilHarness.Session): List<String> {
        SystemClock.sleep(500) // o tap simples espera doubleTapMs
        val raw = s.raw("JSON.stringify(window.g.splice(0))")
        val arr = org.json.JSONArray(org.json.JSONTokener(raw).nextValue() as String)
        return (0 until arr.length()).map { arr.getString(it) }
    }

    @Test
    fun themeCssAndGesturesWithRealTouches() {
        val app = quil.install("Tema", emptyList())
        val s = quil.open(app)
        val t = s.obj("return await Quil.customization.theme();")
        Log.i("CustomizationTest", "tema: ${t.toString().take(900)}")
        val dark = quil.context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        assertEquals(dark, t.getBoolean("dark"))
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(t.getBoolean("dynamicColors"))
            assertEquals("system", t.getString("source"))
            val expected = String.format("#%06X", 0xFFFFFF and quil.context.getColor(if (dark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600))
            assertEquals(expected, t.getJSONObject("roles").getString("primary"))
            assertEquals(13, t.getJSONObject("palette").getJSONObject("neutral1").length())
        }
        if (Build.VERSION.SDK_INT >= 27) assertTrue(t.toString(), t.getJSONObject("wallpaper").getString("primary").matches(Regex("#[0-9A-F]{6}")))

        // variáveis CSS com o tema
        val css = s.obj(
            "window.css = await Quil.customization.applyCss(); const st = getComputedStyle(document.documentElement); " +
                "return { accent: st.getPropertyValue('--quil-accent').trim(), surface: st.getPropertyValue('--quil-surface').trim(), " +
                "scheme: document.documentElement.style.colorScheme, dark: document.documentElement.hasAttribute('data-quil-dark') };",
        )
        assertEquals(t.getJSONObject("roles").getString("primary"), css.getString("accent"))
        assertEquals(t.getJSONObject("roles").getString("surface"), css.getString("surface"))
        assertEquals(if (dark) "dark" else "light", css.getString("scheme"))

        // trocar o tema escuro do SISTEMA: o aviso chega e as variáveis CSS mudam sem recarregar a página
        if (!t.getBoolean("tv")) {
            val before = shell("cmd uimode night").trim()
            Log.i("CustomizationTest", "modo noturno antes: $before")
            s.js("window.mudou = null; window.w = await Quil.customization.onChange(x => { window.mudou = x.dark; }); window.carregada = 'sim'; return 1;")
            try {
                shell("cmd uimode night ${if (dark) "no" else "yes"}")
                quil.waitFor(15_000, "aviso de tema") { s.raw("window.mudou") == (!dark).toString() }
                quil.waitFor(5_000, "CSS atualizado") {
                    s.raw("document.documentElement.style.colorScheme") == "\"${if (dark) "light" else "dark"}\""
                }
                assertEquals("a página recarregou", "\"sim\"", s.raw("window.carregada"))
            } finally {
                shell("cmd uimode night ${if (dark) "yes" else "no"}")
                SystemClock.sleep(1_500)
            }
            s.js("await window.w.close(); return 1;")
        }

        // gestos: toques de verdade pelo sistema de entrada
        val ta = s.js(
            "document.body.style.margin = '0'; document.body.style.height = '100vh'; window.g = []; " +
                "const p = n => d => window.g.push(n + (d.direction ? ':' + d.direction : '') + (d.scale ? ':' + (d.scale > 1 ? 'abre' : 'fecha') : '')); " +
                "window.gs = Quil.customization.gestures(document.body, { tap: p('tap'), doubleTap: p('doubleTap'), longPress: p('longPress'), " +
                "swipe: p('swipe'), pinchEnd: p('pinchEnd') }, { doubleTapMs: 350 }); return document.body.style.touchAction;",
        )
        assertEquals("none", ta)
        val vp = s.obj("return { w: innerWidth, h: innerHeight };")
        val w = vp.getDouble("w").toFloat()
        val h = vp.getDouble("h").toFloat()
        val o = origin(s)
        val cx = w / 2
        val cy = h / 2

        one(o, listOf(cx to cy), 0)
        assertEquals(listOf("tap"), gestures(s))

        one(o, listOf(cx to cy), 0); SystemClock.sleep(120); one(o, listOf(cx to cy), 0)
        assertEquals(listOf("doubleTap"), gestures(s))

        s.raw("window.ev = []; ['pointerdown', 'pointerup', 'pointercancel', 'pointermove', 'contextmenu', 'selectstart', 'dragstart'].forEach(n => addEventListener(n, e => ev.push(n + '@' + Math.round(e.timeStamp) + ':' + Math.round(e.clientX)), true)); 0")
        one(o, listOf(cx to cy), 0, holdMs = 800)
        assertEquals("eventos: ${SystemClock.sleep(300).let { s.raw("JSON.stringify(window.ev)") }}", listOf("longPress"), gestures(s))

        one(o, (0..8).map { cx to (h * 0.75f - it * h * 0.05f) }, 160)
        assertEquals(listOf("swipe:up"), gestures(s))

        one(o, (0..8).map { (w * 0.8f - it * w * 0.07f) to cy }, 160)
        assertEquals(listOf("swipe:left"), gestures(s))

        pinch(o, cx, cy, w * 0.1f, w * 0.35f)
        assertEquals(listOf("pinchEnd:abre"), gestures(s))

        s.js("window.gs.destroy(); return 1;")
        one(o, listOf(cx to cy), 0)
        assertEquals("destroy não soltou os eventos", emptyList<String>(), gestures(s))
    }

    @Test
    fun lockNowNeedsTheDeviceAdminAndLocksForReal() {
        val c = quil.context
        assumeTrue("aparelho sem administradores", ScreenLock.supported(c))
        assumeFalse("com PIN o teste não consegue desbloquear depois", c.getSystemService(KeyguardManager::class.java).isKeyguardSecure)
        ScreenLock.deactivate(c)
        val app = quil.install("Bloqueio", listOf("lockscreen.lock"))
        val s = quil.open(app)

        // sem o acesso especial: falha com o código e abre a tela de ativação do Android
        val e = s.obj("try { await Quil.lockscreen.lock({ method: 'deviceAdmin' }); return { ok: true }; } catch (e) { return { code: e.code }; }")
        assertEquals("android_special_permission_needed", e.optString("code"))
        // com o foco nela: num aparelho lento o Voltar enviado antes disso ainda cai no app e o fecha
        quil.waitFor(10_000, "tela de ativação do administrador") { "DeviceAdminAdd" in focused() }
        shell("input keyevent KEYCODE_BACK")
        quil.waitFor(10_000, "volta ao app") { "RunnerActivity" in focused() }
        assertFalse(ScreenLock.active(c))
        // V5 (K15): 'auto' sem nenhum acesso prefere a acessibilidade (bloqueia como o botão; a digital continua valendo)
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val a = s.obj("try { await Quil.lockscreen.lock(); return { ok: true }; } catch (e) { return { code: e.code }; }")
            assertEquals("android_special_permission_needed", a.optString("code"))
            quil.waitFor(10_000, "configurações de acessibilidade") { "com.android.settings" in focused() }
            shell("input keyevent KEYCODE_BACK")
            quil.waitFor(10_000, "volta ao app") { "RunnerActivity" in focused() }
            val st = s.obj("return await Quil.lockscreen.status();")
            assertTrue(st.toString(), st.getJSONObject("methods").getJSONObject("accessibility").getBoolean("biometricAfter"))
            assertFalse(st.toString(), st.getJSONObject("methods").getJSONObject("deviceAdmin").getBoolean("biometricAfter"))
        }

        // ativado (pelo shell, como o usuário faria na tela do Android): bloqueia de verdade
        shell("dpm set-active-admin --user current ${c.packageName}/com.santiovox.quilproduction.runtime.QuilDeviceAdmin")
        try {
            quil.waitFor(5_000, "administrador ativo") { ScreenLock.active(c) }
            val st = s.obj("return await Quil.lockscreen.status();")
            assertTrue(st.toString(), st.getBoolean("canLock") && st.getBoolean("lockAccess"))
            val pm = c.getSystemService(PowerManager::class.java)
            assertTrue(pm.isInteractive)
            val r = s.obj(
                "const a = await Quil.lockscreen.lock(); let segundo = null; " +
                    "try { await Quil.lockscreen.lock(); } catch (e) { segundo = e.code; } return { a, segundo };",
            )
            assertEquals(true, r.getBoolean("a"))
            assertEquals("rate_limited", r.getString("segundo"))
            quil.waitFor(5_000, "tela apagada") { !pm.isInteractive }
            Log.i("CustomizationTest", "bloqueado: tela apagada, keyguard ${c.getSystemService(KeyguardManager::class.java).isKeyguardLocked}")
        } finally {
            // acorda e tira a tela de bloqueio DE VERDADE (senão as telas dos próximos testes ficam atrás dela, sem foco)
            val km = c.getSystemService(KeyguardManager::class.java)
            shell("input keyevent KEYCODE_WAKEUP")
            quil.waitFor(10_000, "tela acesa depois do bloqueio") { c.getSystemService(PowerManager::class.java).isInteractive }
            SystemClock.sleep(1_500) // a tela de bloqueio aparece um pouco depois de acender
            val fim = SystemClock.elapsedRealtime() + 15_000
            while (km.isKeyguardLocked && SystemClock.elapsedRealtime() < fim) {
                shell("wm dismiss-keyguard")
                SystemClock.sleep(700)
            }
            assertFalse("a tela de bloqueio não saiu", km.isKeyguardLocked)
            ScreenLock.deactivate(c)
            quil.waitFor(5_000, "administrador desativado") { !ScreenLock.active(c) }
            quil.waitFor(10_000, "tela acesa") { c.getSystemService(PowerManager::class.java).isInteractive }
            SystemClock.sleep(1_000)
        }
    }
}
