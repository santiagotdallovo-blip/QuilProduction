package com.santiovox.quilproduction

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Os exemplos de exemplos/v4 instalados pelo caminho da importação e usados de verdade no Quil (4.5.1). */
@RunWith(AndroidJUnit4::class)
class ExamplesTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun example(name: String) = quil.instrumentation.context.assets.open(name).readBytes().toString(Charsets.UTF_8)

    /**
     * O gesto do SDK exige velocidade mínima de 0,3 px/ms. O emulador carregado leva até ~740 ms para entregar um arrasto injetado
     * (medido: 160 px em 736 ms = 0,22 px/ms, e o gesto não valia); 320 px dá folga sem mexer no limiar que o usuário real tem.
     */
    private val DRAG_PX = 320f

    /** Arrasto real (sistema de entrada do Android) entre dois pontos da página, em pixels CSS. */
    private fun drag(s: QuilHarness.Session, x0: Float, y0: Float, x1: Float, y1: Float) {
        val loc = IntArray(2)
        quil.instrumentation.runOnMainSync { s.page.view.getLocationOnScreen(loc) }
        val d = quil.context.resources.displayMetrics.density
        fun ev(down: Long, action: Int, x: Float, y: Float) = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, loc[0] + x * d, loc[1] + y * d, 0)
            .also { it.source = InputDevice.SOURCE_TOUCHSCREEN }
        val ua = quil.instrumentation.uiAutomation
        val down = SystemClock.uptimeMillis()
        val ok = ArrayList<Boolean>()
        ok += ua.injectInputEvent(ev(down, MotionEvent.ACTION_DOWN, x0, y0), true)
        for (k in 1..8) {
            SystemClock.sleep(20)
            ok += ua.injectInputEvent(ev(down, MotionEvent.ACTION_MOVE, x0 + (x1 - x0) * k / 8, y0 + (y1 - y0) * k / 8), true)
        }
        ok += ua.injectInputEvent(ev(down, MotionEvent.ACTION_UP, x1, y1), true)
        assertTrue("o Android recusou o toque injetado: $ok", ok.all { it })
    }

    @Test
    fun launcherExampleListsAppsFollowsTheThemeAndOpensTheQuickPanel() {
        // como um usuário novo: sem "Acesso ao uso" e sem acesso a notificações. Abrir a tela inicial NÃO pode levar às
        // Configurações (a 2.0 levava, porque pedia os recentes ao abrir)
        val pkg = quil.context.packageName
        fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(c)).use { String(it.readBytes()) }
        shell("appops set $pkg GET_USAGE_STATS default")
        shell("cmd notification disallow_listener $pkg/com.santiovox.quilproduction.runtime.QuilNotificationListener")
        val app = quil.installHtml(
            example("tela-inicial.html"),
            setOf("launcher", "wallpaper", "tiles", "controlcenter", "widgets.host", "apps.usage", "lockscreen.lock"),
        )
        val s = quil.open(app)
        quil.waitFor(20_000, "grade de apps") { s.raw("document.querySelectorAll('#grade .app').length").toIntOrNull() ?: 0 >= 3 }
        quil.waitFor(10_000, "tema do sistema no CSS") { s.raw("getComputedStyle(document.documentElement).getPropertyValue('--quil-accent').trim()").length > 4 }
        val estado = s.obj(
            "return { apps: document.querySelectorAll('#grade .app').length, msg: document.getElementById('msg').textContent, " +
                "accent: getComputedStyle(document.documentElement).getPropertyValue('--quil-accent').trim(), " +
                "toque: document.getElementById('topo').style.touchAction };",
        )
        Log.i("ExamplesTest", "tela inicial: $estado")
        assertFalse(estado.toString(), estado.getString("msg").startsWith("Falhou"))
        assertEquals("pan-x", estado.getString("toque")) // só gestos verticais no relógio: a grade continua rolando

        // deslizar para baixo no relógio (toque real) abre a central rápida com o volume do sistema
        val topo = s.obj("const r = document.getElementById('topo').getBoundingClientRect(); return { x: r.left + r.width / 2, y: r.top + 10, h: r.height };")
        val x = topo.getDouble("x").toFloat()
        val y = topo.getDouble("y").toFloat()
        fun sh(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(c)).use { String(it.readBytes()) }
        fun focus() = sh("dumpsys window").lines().lastOrNull { "mCurrentFocus" in it }.orEmpty().trim()
        // o toque só chega se a janela do app tiver o foco (depois de outros testes mexerem na cortina/tela inicial, demora)
        val fim = SystemClock.elapsedRealtime() + 10_000
        while ("RunnerActivity" !in focus()) {
            assertTrue("a tela do app não recebeu o foco; está com: ${focus()}", SystemClock.elapsedRealtime() < fim)
            SystemClock.sleep(200)
        }
        s.js("window.ev = []; for (const t of ['pointerdown', 'pointermove', 'pointerup', 'pointercancel']) document.getElementById('topo').addEventListener(t, e => { window.ev.push(t[7]); (window.evt = window.evt || []).push(t[7] + ':' + Math.round(e.timeStamp) + ':' + Math.round(e.clientY)); }); return 1;")
        drag(s, x, y, x, y + DRAG_PX)
        SystemClock.sleep(500)
        if (s.raw("window.ev.length") == "0") {
            Log.w("ExamplesTest", "o arrasto não chegou à página (foco: ${focus()}); repetindo uma vez")
            SystemClock.sleep(1_000)
            drag(s, x, y, x, y + DRAG_PX)
        }
        Log.i("ExamplesTest", "eventos no relógio: ${s.raw("window.ev.join('')")} · tempos: ${s.raw("(window.evt || []).join(' ')")}")
        quil.waitFor(10_000, "central rápida aberta") { s.raw("document.getElementById('central').classList.contains('aberta')") == "true" }
        SystemClock.sleep(800)
        quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
            File(quil.context.getExternalFilesDir(null), "exemplo-tela-inicial-central.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
        val vol = s.obj("const st = await Quil.controlCenter.status(); await new Promise(ok => setTimeout(ok, 500)); " +
            "return { pagina: +document.getElementById('vol').value, sistema: st.volume.music.value, max: +document.getElementById('vol').max };")
        assertEquals(vol.toString(), vol.getInt("sistema"), vol.getInt("pagina"))
        // os botões mostram o estado real (lanterna e Não Perturbe), não "ligado" por engano
        val botoes = s.obj(
            "const st = await Quil.controlCenter.status(); const l = document.getElementById('lanterna'), d = document.getElementById('dnd'); " +
                "return { lanterna: l.classList.contains('ligado'), lanternaReal: st.torch.on === true, dnd: d.classList.contains('ligado'), " +
                "dndReal: !!st.dnd.mode && st.dnd.mode !== 'all', midiaBotao: !document.getElementById('ligarMidia').hidden, midiaReal: st.media.canControl };",
        )
        assertEquals(botoes.toString(), botoes.getBoolean("lanternaReal"), botoes.getBoolean("lanterna"))
        assertEquals(botoes.toString(), botoes.getBoolean("dndReal"), botoes.getBoolean("dnd"))
        assertEquals(botoes.toString(), !botoes.getBoolean("midiaReal"), botoes.getBoolean("midiaBotao"))
        assertEquals(vol.getInt("max"), JSONObject(s.obj("return await Quil.controlCenter.status();").toString()).getJSONObject("volume").getJSONObject("music").getInt("max"))

        // abrir um app da grade (o primeiro que não seja o próprio Quil) leva o Android até ele
        val alvo = s.js(
            "const b = [...document.querySelectorAll('#grade .app')].find(b => !b.dataset.p.startsWith('com.santiovox.quilproduction')); b.click(); return b.dataset.p;",
        ) as String
        quil.waitFor(15_000, "app aberto pela grade: $alvo") {
            quil.instrumentation.uiAutomation.executeShellCommand("dumpsys activity activities").let { pfd ->
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
            }.lines().firstOrNull { "topResumedActivity" in it || "mResumedActivity" in it }?.contains(alvo) == true
        }
        android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK")).use { it.readBytes() }
        SystemClock.sleep(1_000)
    }

    @Test
    fun everyV4ExampleOpensWithoutErrors() {
        val nomes = quil.instrumentation.context.assets.list("")!!.filter { it.endsWith(".html") }.sorted()
        assertTrue(nomes.toString(), "tela-inicial.html" in nomes)
        for (n in nomes) {
            val app = quil.installHtml(example(n), emptySet()) // sem permissão nenhuma: abrir não pode quebrar
            val s = quil.open(app)
            SystemClock.sleep(1_500)
            s.activity.pendingPrompt?.let { assertTrue("$n pede ${it.perm.id} sem ter declarado", it.declared) }
            val erros = s.obj("const l = await Quil.diagnostics.list({ categories: ['error', 'crash', 'webview'], limit: 20 }); return { n: l.length, l };")
            Log.i("ExamplesTest", "$n: ${erros.toString().take(400)}")
            quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
                File(quil.context.getExternalFilesDir(null), "exemplo-${n.removeSuffix(".html")}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }
            assertEquals("$n registrou erros: $erros", 0, erros.getInt("n"))
            s.close()
        }
    }

    /**
     * V5 N5: os nove exemplos que a .skill EMBUTIDA no APK ensina (assets/skill/quil-app-builder.zip, pasta examples, arquivos .html), importados
     * pelo caminho normal e abertos no Quil sem permissão concedida: abrem sem erro registrado, têm o botão de feedback com efeito
     * (abre a tela de feedback do Quil) e trazem notas da versão válidas, que o Quil lê.
     */
    /** O formulário nativo (FeedbackDialog) está numa janela própria: percorre todas as janelas do Quil (texto e dica dos campos). */
    private fun feedbackFormVisible(): Boolean {
        val ua = quil.instrumentation.uiAutomation
        val info = ua.serviceInfo
        if (info.flags and android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ua.serviceInfo = info
        }
        fun has(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int): Boolean {
            if (n == null || depth > 60) return false
            val t = "${n.text} ${n.hintText} ${n.contentDescription}"
            if ("Título curto" in t || "O que aconteceu?" in t) return true
            return (0 until n.childCount).any { has(n.getChild(it), depth + 1) }
        }
        val roots = runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(ua.fresh().rootInActiveWindow) }
        return roots.any { has(it, 0) }
    }

    @Test
    fun everySkillExamplePackedInTheApkImportsOpensAndOffersWorkingFeedback() {
        val zip = java.util.zip.ZipInputStream(quil.context.assets.open("skill/quil-app-builder.zip"))
        val examples = sortedMapOf<String, String>()
        zip.use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name.startsWith("quil-app-builder/examples/") && e.name.endsWith(".html")) examples[e.name.substringAfterLast('/')] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertTrue(examples.keys.toString(), examples.size >= 12)
        for ((n, html) in examples) {
            val app = quil.installHtml(html, emptySet())
            val s = quil.open(app)
            SystemClock.sleep(1_500)
            s.activity.pendingPrompt?.let { assertTrue("$n pede ${it.perm.id} sem ter declarado", it.declared) }
            val erros = s.obj("const l = await Quil.diagnostics.list({ categories: ['error', 'crash', 'webview'], limit: 20 }); return { n: l.length, l };")
            Log.i("ExamplesTest", "skill $n: ${erros.toString().take(400)}")
            assertEquals("$n registrou erros: $erros", 0, erros.getInt("n"))
            val ui = s.obj("let b = document.getElementById('feedback-app'); const menu = document.getElementById('menu'); " + // o feedback pode ficar na tela ou no menu
                "if (!b && menu) { menu.click(); for (let i = 0; i < 40 && !b; i++) { await new Promise(r => setTimeout(r, 100)); b = [...document.querySelectorAll('dialog[open] button')].find(x => /feedback/i.test(x.textContent)); } } window.__fb = b; const d = document.querySelector('script[type=\"application/quil-dev+json\"]'); " +
                "let notas = null; try { notas = JSON.parse(d.textContent); } catch (e) {} " +
                "return { botao: !!b && !b.hidden, notas: !!notas && typeof notas.appVersion === 'string' && Array.isArray(notas.changes) };")
            assertTrue("$n: botão de feedback visível e notas válidas: $ui", ui.getBoolean("botao") && ui.getBoolean("notas"))
            quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
                File(quil.context.getExternalFilesDir(null), "skill-exemplo-${n.removeSuffix(".html")}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            }
            // o botão tem efeito: abre o formulário nativo de feedback do Quil (FeedbackDialog, campo "Título curto")
            s.js("window.__fb.click(); return 1;")
            val deadline = SystemClock.elapsedRealtime() + 15_000
            var aberto = false
            while (!aberto && SystemClock.elapsedRealtime() < deadline) {
                aberto = feedbackFormVisible()
                if (!aberto) SystemClock.sleep(700)
            }
            assertTrue("$n: o formulário de feedback não abriu; botão diz: ${s.js("return window.__fb.textContent;")}", aberto)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_BACK")).use { it.readBytes() }
            SystemClock.sleep(800)
            s.close()
        }
    }
}
