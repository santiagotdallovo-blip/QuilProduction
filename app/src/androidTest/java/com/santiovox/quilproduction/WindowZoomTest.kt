package com.santiovox.quilproduction

import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.window.WindowPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 itens 15 (tela cheia nativa) e 22 (zoom seletivo), no WebView e na janela de verdade: gestos de dois dedos injetados como
 * toque real, árvore de acessibilidade lida pelo UiAutomation, sobreposição de recorte da câmera do Android, rotação, seletor do
 * sistema e escala de fonte do sistema. Nada aqui é simulado dentro do app.
 */
@RunWith(AndroidJUnit4::class)
class WindowZoomTest {
    private val quil = QuilHarness()
    private val prefs get() = quil.container.windowPrefs
    private val density get() = quil.context.resources.displayMetrics.density
    private val cutoutOverlays = listOf("hole", "tall", "narrow", "wide", "double", "corner")

    private var immersiveCling = "null"

    @Before
    fun setUp() {
        // A PRIMEIRA tela cheia de cada pacote faz o SystemUI cobrir o app com "Viewing full screen / Got it" (medido: tira o foco do app e
        // a acessibilidade passa a ver só esse aviso). É do Android, o app não tem como evitar; o teste só o dá como já confirmado.
        immersiveCling = shell("settings get secure immersive_mode_confirmations").trim()
        shell("settings put secure immersive_mode_confirmations confirmed")
        com.santiovox.quilproduction.window.ScreenReaderState.askToReopen = false // a automação do teste conta como serviço de acessibilidade
    }

    @After
    fun tearDown() {
        if (immersiveCling == "null" || immersiveCling.isEmpty()) shell("settings delete secure immersive_mode_confirmations")
        else shell("settings put secure immersive_mode_confirmations $immersiveCling")
        restoreAccessibility()
        com.santiovox.quilproduction.window.ScreenReaderState.askToReopen = true
        for (c in cutoutOverlays) runCatching { shell("cmd overlay disable com.android.internal.display.cutout.emulation.$c") }
        runCatching { shell("settings put system font_scale 1.0") }
        runCatching { shell("wm size reset"); shell("wm density reset") }
        runCatching { unmagnify() }
        quil.cleanUp()
    }

    // ------------------------------------------------------------------------------------------------ utilidades

    /**
     * Conexão de automação SEM suprimir os serviços de acessibilidade: por padrão o UiAutomation desliga o TalkBack enquanto o teste roda
     * (medido: o serviço aparece como ligado no adb, mas não fica vinculado durante a instrumentação).
     */
    private val ui: android.app.UiAutomation get() = quil.instrumentation.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = ui.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    private fun pageHtml(
        name: String,
        extra: Map<String, Any> = emptyMap(),
        perms: List<String> = emptyList(),
        viewport: String = "width=device-width, initial-scale=1, viewport-fit=cover",
        body: String = "<main><h1>$name</h1></main>",
    ): String {
        val m = JSONObject().put("id", "com.quil.teste.${name.lowercase().filter { it.isLetterOrDigit() }}").put("name", name)
            .put("version", "1.0.0").put("permissions", JSONArray(perms))
        extra.forEach { (k, v) -> m.put(k, v) }
        return "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"$viewport\"><title>$name</title>" +
            "<script type=\"quil+json\">$m</script><style>html,body{margin:0}</style></head><body>$body</body></html>"
    }

    private fun install(html: String, granted: Set<String> = emptySet()): AppEntity = quil.installHtml(html, granted)

    private fun windowInfo(s: QuilHarness.Session): JSONObject = s.obj("return (await Quil.display.info()).window;")

    private fun statusBarsVisible(s: QuilHarness.Session): Boolean {
        var v = true
        quil.instrumentation.runOnMainSync {
            v = ViewCompat.getRootWindowInsets(s.activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: true
        }
        return v
    }

    private fun isTv() = quil.context.getSystemService(android.app.UiModeManager::class.java).currentModeType ==
        android.content.res.Configuration.UI_MODE_TYPE_TELEVISION

    /** TV não tem barra de status: lá só a política (o que vale e de onde vem) é conferida. */
    private fun waitBars(s: QuilHarness.Session, visible: Boolean) {
        if (isTv()) return
        quil.waitFor(8_000, "barras do sistema ${if (visible) "à vista" else "escondidas"}") { statusBarsVisible(s) == visible }
    }

    private fun bfs(root: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (match(n)) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue.add(it) }
        }
        return null
    }

    private fun findNode(timeoutMs: Long = 8_000, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            ui.fresh().rootInActiveWindow?.let { root -> bfs(root, match)?.let { return it } }
            SystemClock.sleep(200)
        }
        return null
    }

    /** Lista a árvore de acessibilidade da janela ativa (para o log quando um nó esperado não aparece). */
    private fun dumpTree(tag: String) {
        val root = ui.fresh().rootInActiveWindow
        if (root == null) { Log.i("QuilTeste", "$tag: sem janela ativa"); return }
        val out = StringBuilder("$tag: janela ${root.packageName}")
        var n = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        while (queue.isNotEmpty() && n < 60) {
            val x = queue.removeFirst()
            val d = x.contentDescription?.toString()?.take(40); val tx = x.text?.toString()?.take(40)
            if (d != null || tx != null || x.isClickable) { out.append("\n  ${x.className} d=$d t=$tx click=${x.isClickable} ${Rect().also { r -> x.getBoundsInScreen(r) }}"); n++ }
            for (i in 0 until x.childCount) x.getChild(i)?.let { queue.add(it) }
        }
        Log.i("QuilTeste", out.toString())
    }

    /** Toca no centro do nó como um dedo (o caminho real: o toque tem de chegar ao botão, sem nada por cima). */
    private fun tapNode(n: AccessibilityNodeInfo) { val b = bounds(n); tap(b.exactCenterX(), b.exactCenterY()); SystemClock.sleep(500) }

    private fun labelled(text: String): (AccessibilityNodeInfo) -> Boolean = { n ->
        n.contentDescription?.toString() == text || n.text?.toString() == text
    }

    private fun bounds(n: AccessibilityNodeInfo): Rect = Rect().also { n.getBoundsInScreen(it) }

    private fun screenSize(): Rect = quil.context.resources.displayMetrics.let { Rect(0, 0, it.widthPixels, it.heightPixels) }

    // ------------------------------------------------------------------------------------------------ gestos reais

    private fun touch(action: Int, downTime: Long, pts: List<Pair<Float, Float>>, index: Int = 0, eventTime: Long = SystemClock.uptimeMillis()): MotionEvent {
        val n = pts.size
        val props = Array(n) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { MotionEvent.PointerCoords().apply { x = pts[it].first; y = pts[it].second; pressure = 1f; size = 1f } }
        val act = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP) action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        return MotionEvent.obtain(downTime, eventTime, act, n, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
    }

    private fun send(e: MotionEvent) { quil.instrumentation.sendPointerSync(e); e.recycle() }

    /** Pinça horizontal em torno de (cx, cy) em pixels da tela: os dois dedos vão de [from] a [to] de distância. */
    private fun pinch(cx: Float, cy: Float, from: Float, to: Float, steps: Int = 24) {
        val t0 = SystemClock.uptimeMillis()
        send(touch(MotionEvent.ACTION_DOWN, t0, listOf(cx - from / 2 to cy)))
        SystemClock.sleep(30)
        send(touch(MotionEvent.ACTION_POINTER_DOWN, t0, listOf(cx - from / 2 to cy, cx + from / 2 to cy), 1))
        for (i in 1..steps) {
            val gap = from + (to - from) * i / steps
            SystemClock.sleep(16)
            send(touch(MotionEvent.ACTION_MOVE, t0, listOf(cx - gap / 2 to cy, cx + gap / 2 to cy)))
        }
        SystemClock.sleep(30)
        send(touch(MotionEvent.ACTION_POINTER_UP, t0, listOf(cx - to / 2 to cy, cx + to / 2 to cy), 1))
        SystemClock.sleep(16)
        send(touch(MotionEvent.ACTION_UP, t0, listOf(cx - to / 2 to cy)))
        SystemClock.sleep(400)
    }

    private fun tap(x: Float, y: Float, holdMs: Long = 40) {
        val t0 = SystemClock.uptimeMillis()
        send(touch(MotionEvent.ACTION_DOWN, t0, listOf(x to y)))
        SystemClock.sleep(holdMs)
        send(touch(MotionEvent.ACTION_UP, t0, listOf(x to y)))
    }

    /**
     * Toque duplo com os CARIMBOS de tempo certos (40 ms de toque, 90 ms entre os toques), não com pausas ao vivo: `sendPointerSync` espera o
     * aparelho processar cada evento, e no emulador isso leva 100 ms ou mais, o que esticava os 90 ms para 260 ms e passava da janela de toque
     * duplo (medido: de 90 ms pretendidos, a página viu 260 ms entre o fim de um toque e o começo do outro). O navegador carimba o evento com a hora
     * dele, então os tempos pretendidos chegam à página intactos, e todos ficam no passado para nada ser tratado como evento do futuro.
     */
    private fun doubleTap(x: Float, y: Float) {
        val base = SystemClock.uptimeMillis() - 400
        val d1 = base
        val d2 = base + 130
        fun ev(action: Int, down: Long, at: Long) = touch(action, down, listOf(x to y), 0, at)
        send(ev(MotionEvent.ACTION_DOWN, d1, d1))
        send(ev(MotionEvent.ACTION_UP, d1, d1 + 40))
        send(ev(MotionEvent.ACTION_DOWN, d2, d2))
        send(ev(MotionEvent.ACTION_UP, d2, d2 + 40))
        SystemClock.sleep(500)
    }

    private fun swipe(x: Float, y0: Float, y1: Float, steps: Int = 12) {
        val t0 = SystemClock.uptimeMillis()
        send(touch(MotionEvent.ACTION_DOWN, t0, listOf(x to y0)))
        for (i in 1..steps) { SystemClock.sleep(16); send(touch(MotionEvent.ACTION_MOVE, t0, listOf(x to (y0 + (y1 - y0) * i / steps)))) }
        send(touch(MotionEvent.ACTION_UP, t0, listOf(x to y1)))
        SystemClock.sleep(600)
    }

    /** Centro de um elemento da página, em pixels da tela (considera a posição do WebView e a densidade). */
    private fun center(s: QuilHarness.Session, id: String): Pair<Float, Float> {
        val r = s.obj("const e = document.getElementById('$id').getBoundingClientRect(); return { x: e.x + e.width / 2, y: e.y + e.height / 2 };")
        val loc = IntArray(2)
        quil.instrumentation.runOnMainSync { s.page.view.getLocationOnScreen(loc) }
        val dpr = s.page.view.resources.displayMetrics.density // a da página cai quando o modo automático economiza
        return (loc[0] + r.getDouble("x").toFloat() * dpr) to (loc[1] + r.getDouble("y").toFloat() * dpr)
    }

    private fun scrollIntoView(s: QuilHarness.Session, id: String) { s.js("document.getElementById('$id').scrollIntoView({block:'center'}); await new Promise(r => setTimeout(r, 300)); return 1;") }

    // ================================================================================================ ITEM 15

    @Test
    fun fullscreenFollowsTheManifestThenTheAppAndAboveAllTheUser() {
        // 1. o manifesto declara: a janela abre em tela cheia, de onde vem a decisão é dito
        val a1 = install(pageHtml("TelaManifesto", mapOf("display" to "immersive")))
        assertEquals("immersive", a1.declaredDisplay)
        var s = quil.open(a1)
        var w = windowInfo(s)
        assertTrue(w.getBoolean("immersive")); assertEquals("manifest", w.getString("source"))
        assertEquals("immersive", w.getString("declared")); assertEquals("follow", w.getString("user"))
        waitBars(s, visible = false)
        // o app pode pedir para sair da tela cheia que ele mesmo declarou
        var r = s.obj("return await Quil.screen.immersive(false);")
        assertFalse(r.getBoolean("immersive")); assertEquals("app", r.getString("source"))
        waitBars(s, visible = true)
        s.close()

        // 2. o usuário escolheu "Nunca": nem o manifesto nem o pedido do app valem
        val a2 = install(pageHtml("TelaNunca", mapOf("display" to "immersive")))
        prefs.setDisplay(a2.id, WindowPolicy.UserDisplay.NEVER)
        s = quil.open(a2)
        w = windowInfo(s)
        assertFalse(w.getBoolean("immersive")); assertEquals("user", w.getString("source")); assertEquals("never", w.getString("user"))
        waitBars(s, visible = true)
        r = s.obj("return await Quil.screen.immersive(true);")
        assertFalse("o pedido do app não vence o usuário", r.getBoolean("immersive")); assertEquals("user", r.getString("source"))
        waitBars(s, visible = true)
        s.close()

        // 3. o usuário escolheu "Sempre": vale mesmo sem o app pedir, e o app não consegue desligar
        val a3 = install(pageHtml("TelaSempre"))
        prefs.setDisplay(a3.id, WindowPolicy.UserDisplay.ALWAYS)
        s = quil.open(a3)
        w = windowInfo(s)
        assertTrue(w.getBoolean("immersive")); assertEquals("user", w.getString("source"))
        waitBars(s, visible = false)
        r = s.obj("return await Quil.screen.immersive(false);")
        assertTrue(r.getBoolean("immersive")); assertEquals("user", r.getString("source"))
        waitBars(s, visible = false)
        s.close()

        // 4. sem declaração nem escolha: abre em tela cheia (padrão de fábrica); com "barras do Android" em Ajustes, nasce com elas e o app pede
        val a4 = install(pageHtml("TelaPedido"))
        s = quil.open(a4)
        w = windowInfo(s)
        assertTrue(w.getBoolean("immersive")); assertEquals("default", w.getString("source")); assertTrue(w.isNull("declared"))
        waitBars(s, visible = false)
        s.close()
        prefs.setFullscreenByDefault(false)
        s = quil.open(a4)
        w = windowInfo(s)
        assertFalse(w.getBoolean("immersive")); assertEquals("default", w.getString("source"))
        waitBars(s, visible = true)
        r = s.obj("return await Quil.screen.immersive(true);")
        assertTrue(r.getBoolean("immersive")); assertEquals("app", r.getString("source"))
        waitBars(s, visible = false)
        r = s.obj("return await Quil.screen.immersive(false);")
        assertFalse(r.getBoolean("immersive"))
        waitBars(s, visible = true)
        s.close()
        prefs.setFullscreenByDefault(true)

        // 5. remover o app leva junto a escolha do usuário
        prefs.setDisplay(a4.id, WindowPolicy.UserDisplay.ALWAYS)
        prefs.setZoom(a4.id, WindowPolicy.UserZoom.PAGE)
        assertEquals(WindowPolicy.UserDisplay.ALWAYS, prefs.display(a4.id))
        AppCleanup.onRemove(quil.context, a4.id)
        assertEquals(WindowPolicy.UserDisplay.FOLLOW, prefs.display(a4.id))
        assertEquals(WindowPolicy.UserZoom.FOLLOW, prefs.zoom(a4.id))
    }

    @Test
    fun updatingTheAppChangesTheDeclaredWindowAndAnOlderVersionRestoresItsOwn() {
        val html1 = pageHtml("TelaVersoes", mapOf("display" to "immersive", "zoom" to "page"))
        val a1 = install(html1)
        assertEquals("immersive", a1.declaredDisplay); assertEquals("page", a1.declaredZoom)
        // a versão 2 não declara nada: volta ao padrão (cada versão vale pelo manifesto dela)
        val v2 = pageHtml("TelaVersoes").replace("\"version\":\"1.0.0\"", "\"version\":\"2.0.0\"")
        val staged = kotlinx.coroutines.runBlocking { quil.container.stager.stageText(v2) }
        val a2 = kotlinx.coroutines.runBlocking { quil.container.repository.install(staged.request, com.santiovox.quilproduction.data.InstallMode.Update(a1.id), emptySet()) }
        assertEquals("", a2.declaredDisplay); assertEquals("", a2.declaredZoom)
        // voltar à versão 1 devolve a janela que ela declarava
        val versions = quil.container.repository.versions
        val saved = kotlinx.coroutines.runBlocking { versions.list(a1.id) }
        assertTrue("a versão 1 ficou guardada", saved.isNotEmpty())
        kotlinx.coroutines.runBlocking { versions.restore(a1.id, saved.first().id, withData = false) }
        val back = quil.app(a1.id)
        assertEquals("1.0.0", back.version)
        assertEquals("immersive", back.declaredDisplay); assertEquals("page", back.declaredZoom)
    }

    @Test
    fun theExitButtonIsReachableNamedBigEnoughAndLeavingKeepsThePage() {
        val a = install(pageHtml("SairTela", mapOf("display" to "immersive")))
        val s = quil.open(a)
        s.js("window.__marca = 'viva'; return 1;")
        waitBars(s, visible = false)

        val node = findNode(match = labelled("Sair da tela cheia"))
        assertNotNull("o botão de saída precisa estar na tela, com nome para o TalkBack", node)
        assertTrue("clicável", node!!.isClickable)
        val b = bounds(node)
        Log.i("QuilTeste", "botão Sair da tela cheia: $b (tela ${screenSize()}, densidade $density)")
        assertTrue("dentro da tela", screenSize().contains(b))
        assertTrue("alvo de toque de pelo menos 48 dp", b.width() >= 48 * density - 1 && b.height() >= 48 * density - 1)

        tapNode(node)
        quil.waitFor(8_000, "saiu da tela cheia") { !windowInfo(s).getBoolean("immersive") }
        val w = windowInfo(s)
        assertEquals("user", w.getString("source"))
        waitBars(s, visible = true)
        assertEquals("a página não foi recarregada nem perdeu o estado", "viva", s.js("return window.__marca;"))
        // o botão some quando a tela cheia acaba
        quil.waitFor(5_000, "botão de saída sumiu") { findNode(timeoutMs = 300, match = labelled("Sair da tela cheia")) == null }
        // o app pedir tela cheia de novo NÃO tira o usuário da escolha dele nesta abertura
        val again = s.obj("return await Quil.screen.immersive(true);")
        assertFalse(again.getBoolean("immersive")); assertEquals("user", again.getString("source"))

        // o aviso oferece "Não pedir mais", que grava a escolha "Nunca"
        val more = findNode(match = labelled("Não pedir mais"))
        if (more == null) dumpTree("sem o aviso Não pedir mais")
        assertNotNull(more)
        tapNode(more!!)
        quil.waitFor(5_000, "escolha Nunca gravada") { prefs.display(a.id) == WindowPolicy.UserDisplay.NEVER }
    }

    /** Pedido do dono (21/12/2026): o ícone do canto pode ser desligado, por app e em geral, sem prender ninguém na tela cheia. */
    @Test
    fun theExitIconCanBeHiddenOrFadeAndFullscreenStillHasAWayOut() {
        val label = labelled("Sair da tela cheia")
        try {
            // 1. escondido neste app: tela cheia sem ícone; o Esc é da página
            val a = install(pageHtml("IconeEscondido", mapOf("display" to "immersive")))
            prefs.setExitIcon(a.id, WindowPolicy.ExitIcon.HIDE)
            var s = quil.open(a)
            waitBars(s, visible = false)
            assertEquals("hide", windowInfo(s).getString("exitIcon"))
            assertTrue("o ícone não aparece", findNode(timeoutMs = 2_500, match = label) == null)
            s.js("window.__esc = 0; addEventListener('keydown', e => { if (e.key === 'Escape') window.__esc++; }); return 1;")
            quil.instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE)
            quil.waitFor(5_000, "a página recebeu o Esc") { s.js("return window.__esc;").toString() == "1" }
            assertTrue("continua em tela cheia", windowInfo(s).getBoolean("immersive"))
            s.close()

            // 2. escolha geral "esconder" vale para outro app; a escolha do próprio app vence a geral
            prefs.setGeneralExitIcon(WindowPolicy.ExitIcon.HIDE)
            val b = install(pageHtml("IconeGeral", mapOf("display" to "immersive")))
            s = quil.open(b)
            waitBars(s, visible = false)
            assertTrue("a escolha geral esconde", findNode(timeoutMs = 2_000, match = label) == null)
            s.close()
            prefs.setExitIcon(b.id, WindowPolicy.ExitIcon.SHOW)
            s = quil.open(b)
            assertNotNull("a escolha do app vence a geral", findNode(match = label))

            // 3. toque longo no próprio ícone oferece esconder, e grava só para este app
            val n = findNode(match = label)!!
            assertTrue(n.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
            val hide = findNode(match = labelled("Esconder o ícone neste app"))
            if (hide == null) dumpTree("sem o menu do ícone")
            assertNotNull("menu do ícone", hide)
            tapNode(hide!!)
            quil.waitFor(5_000, "escolha gravada") { prefs.exitIcon(b.id) == WindowPolicy.ExitIcon.HIDE }
            quil.waitFor(5_000, "o ícone saiu") { findNode(timeoutMs = 300, match = label) == null }
            assertTrue("esconder o ícone não tira a tela cheia", windowInfo(s).getBoolean("immersive"))
            s.close()

            // 4. some sozinho: aparece ao abrir e depois sai
            prefs.setExitIcon(a.id, WindowPolicy.ExitIcon.FADE)
            s = quil.open(a)
            assertNotNull("aparece ao abrir", findNode(timeoutMs = 3_500, match = label))
            quil.waitFor(9_000, "sumiu sozinho") { findNode(timeoutMs = 300, match = label) == null }
            quil.instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE)
            quil.waitFor(5_000, "Esc ainda sai da tela cheia") { !windowInfo(s).getBoolean("immersive") }
            s.close()

            // 5. remover o app leva a escolha dele e deixa a geral
            AppCleanup.onRemove(quil.context, a.id)
            assertEquals(null, prefs.exitIcon(a.id))
            assertEquals(WindowPolicy.ExitIcon.HIDE, prefs.generalExitIcon())
        } finally {
            prefs.setGeneralExitIcon(WindowPolicy.ExitIcon.SHOW)
        }
    }

    @Test
    fun comingBackFromTheSystemPickerAndRotatingKeepStateAndFullscreen() {
        val a = install(pageHtml("SeletorGiro", mapOf("display" to "immersive"), perms = listOf("storage.files")), granted = setOf("storage.files"))
        val s = quil.open(a)
        s.js("window.__marca = 'viva'; return 1;")
        waitBars(s, visible = false)

        // seletor de arquivos do Android por cima: o app perde o foco, o usuário cancela e volta
        s.start("sel", "try { const r = await Quil.files.pick({}); return { n: r ? r.length : 0 }; } catch (e) { return { erro: e.code || String(e.message) }; }")
        quil.waitFor(15_000, "seletor do sistema à frente") { !s.activity.hasWindowFocus() }
        SystemClock.sleep(900)
        Log.i("QuilTeste", "à frente do app: " + shell("dumpsys activity activities").lineSequence().firstOrNull { it.contains("ResumedActivity") }?.trim())
        // Um Voltar fecha o seletor; o foco só volta ao app quando a transição acaba (≈1 s, mais com a máquina ocupada). Apertar Voltar de novo
        // antes disso cairia no PRÓPRIO app e o fecharia (foi o que derrubou uma rodada): só se aperta de novo se o seletor continuar na frente.
        var voltas = 0
        while (!s.activity.hasWindowFocus() && voltas < 4) {
            ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
            voltas++
            val fim = SystemClock.elapsedRealtime() + 6_000
            while (SystemClock.elapsedRealtime() < fim && !s.activity.hasWindowFocus()) SystemClock.sleep(200)
        }
        Log.i("QuilTeste", "Voltar apertado $voltas vez(es) para cancelar o seletor")
        val sel = s.result("sel", 20_000) as JSONObject
        Log.i("QuilTeste", "seletor cancelado: $sel")
        quil.waitFor(10_000, "foco de volta no app") { s.activity.hasWindowFocus() }
        waitBars(s, visible = false)
        assertEquals("viva", s.js("return window.__marca;"))
        val w = windowInfo(s)
        assertTrue("continua em tela cheia ao voltar do seletor", w.getBoolean("immersive"))

        // rotação (a própria janela do app): estado, política e botão de saída continuam
        if (!isTv()) {
            for (mode in listOf("landscape", "landscape-reverse", "portrait")) {
                s.obj("return await Quil.screen.orientation('$mode');")
                val want = if (mode.startsWith("landscape")) "landscape" else "portrait"
                quil.waitFor(15_000, "girou para $mode") { s.obj("return await Quil.display.info();").getString("orientation") == want }
                SystemClock.sleep(600)
                assertTrue("tela cheia em $mode", windowInfo(s).getBoolean("immersive"))
                waitBars(s, visible = false)
                assertEquals("viva", s.js("return window.__marca;"))
                val n = findNode(match = labelled("Sair da tela cheia"))
                assertNotNull("botão de saída em $mode", n)
                assertTrue("botão dentro da tela em $mode: ${bounds(n!!)}", Rect(0, 0, 4000, 4000).contains(bounds(n)) && bounds(n).left >= 0 && bounds(n).top >= 0)
            }
            s.obj("return await Quil.screen.orientation('auto');")
        }
    }

    /**
     * Telefone estreito, tablet (retrato e paisagem), dobrável aberto e meia tela (janela dividida): o que muda é o tamanho e a densidade da
     * tela (`wm size` e `wm density`), e o app, já em tela cheia, tem de continuar inteiro. NÃO prova a postura nem a dobradiça de um dobrável
     * de verdade, nem uma janela flutuante: a imagem do emulador não traz `freeform_window_management`.
     */
    @Test
    fun theLayoutHoldsOnNarrowTabletFoldableAndHalfScreenSizesAndTheExitStillWorks() {
        assumeFalse("TV tem a própria política (sem toque)", isTv())
        val a = install(pageHtml("TamanhosTela", mapOf("display" to "immersive"), body = zoomBody))
        val s = quil.open(a)
        s.js("window.__marca = 'viva'; return 1;")
        waitBars(s, visible = false)
        val casos = listOf(
            Triple("telefone estreito 320 dp", "640x1360", 320),
            Triple("tablet 10 pol. em retrato", "1600x2560", 320),
            Triple("tablet 10 pol. em paisagem", "2560x1600", 320),
            Triple("dobrável aberto (quase quadrado)", "2208x1840", 420),
            Triple("meia tela de um telefone (janela dividida)", "1080x1200", 420),
        )
        try {
            for ((nome, tam, dpi) in casos) {
                val (w, h) = tam.split("x").map { it.toInt() }
                val dens = dpi / 160.0
                shell("wm size $tam"); shell("wm density $dpi")
                quil.waitFor(20_000, "$nome: a página ficou com ${(w / dens).toInt()} dp de largura") {
                    kotlin.math.abs(s.js("return innerWidth;").toString().toDouble() - w / dens) <= 2.0
                }
                SystemClock.sleep(900)
                assertEquals("$nome: o app não recomeçou", "viva", s.js("return window.__marca;"))
                assertTrue("$nome: continua em tela cheia", windowInfo(s).getBoolean("immersive"))
                waitBars(s, visible = false)
                val tela = Rect(0, 0, w, h)
                val web = findNode(match = { it.className?.toString() == "android.webkit.WebView" })
                assertNotNull("$nome: a página está na árvore de acessibilidade", web)
                val wb = bounds(web!!)
                assertTrue("$nome: a página ocupa a tela inteira ($wb em $tela)", wb.width() >= w - 2 && wb.height() >= h - 2)
                val sair = findNode(match = labelled("Sair da tela cheia"))
                assertNotNull("$nome: botão de saída à vista", sair)
                val sb = bounds(sair!!)
                assertTrue("$nome: botão de saída inteiro dentro da tela ($sb em $tela)", tela.contains(sb))
                assertTrue("$nome: botão de saída com pelo menos 48 dp (${sb.width()}x${sb.height()} px a $dens px/dp)", sb.width() >= 48 * dens - 2 && sb.height() >= 48 * dens - 2)
                scrollIntoView(s, "mapa")
                SystemClock.sleep(300)
                val amp = findNode(match = labelled("Ampliar"))
                assertNotNull("$nome: botão Ampliar do mapa à vista", amp)
                val ab = bounds(amp!!)
                assertTrue("$nome: Ampliar dentro da tela ($ab em $tela)", tela.contains(ab))
                assertTrue("$nome: Ampliar com pelo menos 44 dp (${ab.width()}x${ab.height()} px)", ab.width() >= 44 * dens - 2 && ab.height() >= 44 * dens - 2)
                Log.i("QuilTeste", "$nome ($tam, $dpi dpi): página $wb, saída $sb, Ampliar $ab, innerWidth ${s.js("return innerWidth;")}")
            }
            // e a saída da tela cheia funciona num tamanho que não é o do telefone
            val sair = findNode(match = labelled("Sair da tela cheia"))!!
            tapNode(sair)
            waitBars(s, visible = true)
            assertEquals("viva", s.js("return window.__marca;"))
        } finally {
            shell("wm size reset"); shell("wm density reset")
        }
    }

    /** Gira para [mode] e espera o layout assentar; devolve o que a página e o botão de saída ocupam e onde está o recorte (px). */
    private class CutoutShot(val info: JSONObject, val page: Rect, val exit: Rect?, val cuts: List<Rect>)

    private fun shotAfterRotating(s: QuilHarness.Session, mode: String, wantExit: Boolean): CutoutShot {
        s.obj("return await Quil.screen.orientation('$mode');")
        val want = if (mode.startsWith("landscape")) "landscape" else "portrait"
        val rotation = when (mode) { "landscape" -> 90; "landscape-reverse" -> 270; else -> 0 }
        quil.waitFor(15_000, "girou para $mode") {
            val i = s.obj("return await Quil.display.info();")
            i.getString("orientation") == want && i.getInt("rotation") == rotation
        }
        var shot: CutoutShot? = null
        val fim = SystemClock.elapsedRealtime() + 7_000
        while (SystemClock.elapsedRealtime() < fim) {
            SystemClock.sleep(400)
            val info = s.obj("return await Quil.display.info();")
            val rects = info.optJSONObject("cutout")?.optJSONArray("rects") ?: JSONArray()
            val cuts = (0 until rects.length()).map { k ->
                val r = rects.getJSONObject(k)
                Rect((r.getDouble("x") * density).toInt(), (r.getDouble("y") * density).toInt(),
                    ((r.getDouble("x") + r.getDouble("width")) * density).toInt(), ((r.getDouble("y") + r.getDouble("height")) * density).toInt())
            }
            val web = findNode(timeoutMs = 2_000, match = { it.className?.toString() == "android.webkit.WebView" }) ?: continue
            val exit = if (wantExit) findNode(timeoutMs = 2_000, match = labelled("Sair da tela cheia")) ?: continue else null
            shot = CutoutShot(info, bounds(web), exit?.let { bounds(it) }, cuts)
            if (cuts.none { Rect.intersects(shot.page, it) } && (shot.exit == null || cuts.none { Rect.intersects(shot.exit, it) })) break
        }
        return shot ?: throw AssertionError("não achei a página (WebView) na árvore de acessibilidade em $mode")
    }

    @Test
    fun theCameraCutoutNeverHidesTheExitButtonNorThePageInAnyRotation() {
        val overlays = shell("cmd overlay list")
        val overlay = cutoutOverlays.firstOrNull { overlays.contains("cutout.emulation.$it") }
        assumeTrue("este aparelho não tem sobreposição de recorte para emular", overlay != null)
        val a = install(pageHtml("Recorte", mapOf("display" to "immersive"), body = "<main><h1 id='t'>Recorte</h1><div id='seguro'></div></main>"))
        val s = quil.open(a)
        waitBars(s, visible = false)
        shell("cmd overlay enable com.android.internal.display.cutout.emulation.$overlay")
        quil.waitFor(15_000, "recorte emulado visível ao app") { !s.obj("return await Quil.display.info();").isNull("cutout") }
        val telaCheia = screenSize()

        // 1) EM TELA CHEIA: a janela usa as bordas curtas (a área do furo é pintada de preto), mas a página e o botão de saída ficam fora dele
        for (mode in listOf("portrait", "landscape", "landscape-reverse", "portrait")) {
            val shot = shotAfterRotating(s, mode, wantExit = true)
            Log.i("QuilTeste", "recorte $overlay, tela cheia, $mode: página ${shot.page}, botão ${shot.exit}, recortes ${shot.cuts}, modo ${shot.info.getString("cutoutMode")}")
            assertEquals("em tela cheia a janela ocupa as bordas curtas ($mode)", "shortEdges", shot.info.getString("cutoutMode"))
            assertTrue("sem recorte medido em $mode: a prova não vale", shot.cuts.isNotEmpty())
            assertFalse("a PÁGINA ${shot.page} não pode ficar sob o recorte ${shot.cuts} em $mode", shot.cuts.any { Rect.intersects(shot.page, it) })
            assertFalse("o botão ${shot.exit} não pode ficar sob o recorte ${shot.cuts} em $mode", shot.cuts.any { Rect.intersects(shot.exit!!, it) })
            assertTrue("o botão está dentro da tela em $mode: ${shot.exit}", shot.exit!!.left >= 0 && shot.exit.top >= 0 && shot.exit.width() > 0)
            // a página não perde o resto da tela: só cede o que o furo ocupa
            assertTrue("a página ocupa quase toda a tela em $mode: ${shot.page} de $telaCheia", shot.page.width() * shot.page.height() >= 0.85 * (telaCheia.width() * telaCheia.height()))
        }
        // a página já está dentro da área segura: env(safe-area-inset-*) vale 0 e o `max(16px, env())` do padrão do Quil continua certo
        val env = s.obj("const d = document.getElementById('seguro'); d.style.cssText = 'padding:env(safe-area-inset-top) env(safe-area-inset-right) env(safe-area-inset-bottom) env(safe-area-inset-left)'; const c = getComputedStyle(d); return { t: c.paddingTop, r: c.paddingRight, b: c.paddingBottom, l: c.paddingLeft };")
        Log.i("QuilTeste", "env(safe-area-inset-*) com recorte (retrato, tela cheia): $env")
        assertEquals("0px", env.getString("t")); assertEquals("0px", env.getString("l"))

        // 2) FORA DA TELA CHEIA: o recorte volta ao padrão do sistema e a página continua fora do furo e das barras, nas quatro rotações
        s.obj("return await Quil.screen.orientation('portrait');")
        val exit = findNode(match = labelled("Sair da tela cheia"))
        assertNotNull(exit)
        tapNode(exit!!)
        quil.waitFor(8_000, "recorte volta ao padrão") { s.obj("return await Quil.display.info();").getString("cutoutMode") == "default" }
        waitBars(s, visible = true)
        for (mode in listOf("portrait", "landscape", "landscape-reverse", "portrait")) {
            val shot = shotAfterRotating(s, mode, wantExit = false)
            Log.i("QuilTeste", "recorte $overlay, fora da tela cheia, $mode: página ${shot.page}, recortes ${shot.cuts}")
            assertFalse("a PÁGINA ${shot.page} não pode ficar sob o recorte ${shot.cuts} em $mode (fora da tela cheia)", shot.cuts.any { Rect.intersects(shot.page, it) })
        }
        s.obj("return await Quil.screen.orientation('auto');")
    }

    // ------------------------------------------------------------------------------------------------ TalkBack real

    private val talkBack = "com.google.android.marvin.talkback/com.google.android.marvin.talkback.TalkBackService"
    private var a11ySaved: Pair<String, String>? = null

    private fun hasTalkBack() = shell("pm list packages com.google.android.marvin.talkback").contains("talkback")

    // O TalkBack pede estas permissões em telas do sistema (PermissionRequestActivity) logo que liga, e elas cobrem o app e travam a
    // exploração por toque. No aparelho de teste elas são concedidas antes e devolvidas no fim; nada disso toca nos apps do usuário.
    private val talkBackPermissions = listOf("POST_NOTIFICATIONS", "BLUETOOTH_CONNECT", "BLUETOOTH_SCAN", "READ_PHONE_STATE", "RECORD_AUDIO")

    /** Liga o TalkBack do próprio aparelho de teste (a escolha anterior volta no tearDown) e espera ele assumir a exploração por toque. */
    private fun enableTalkBack() {
        if (a11ySaved == null) a11ySaved = shell("settings get secure enabled_accessibility_services").trim() to shell("settings get secure accessibility_enabled").trim()
        for (perm in talkBackPermissions) shell("pm grant com.google.android.marvin.talkback android.permission.$perm")
        shell("settings put secure enabled_accessibility_services $talkBack")
        shell("settings put secure accessibility_enabled 1")
        quil.waitFor(40_000, "TalkBack ligado e explorando por toque") {
            val d = shell("dumpsys accessibility")
            d.contains("Bound services:{Service[label=TalkBack") && d.contains("TouchExplorer")
        }
        SystemClock.sleep(2_500)
    }

    private fun restoreAccessibility() {
        val (services, enabled) = a11ySaved ?: return
        a11ySaved = null
        runCatching {
            if (services == "null" || services.isEmpty()) shell("settings delete secure enabled_accessibility_services") else shell("settings put secure enabled_accessibility_services $services")
            if (enabled == "null" || enabled.isEmpty()) shell("settings delete secure accessibility_enabled") else shell("settings put secure accessibility_enabled $enabled")
        }
        runCatching { quil.waitFor(20_000, "TalkBack desligado") { !shell("dumpsys accessibility").contains("Bound services:{Service[label=TalkBack") } }
        for (perm in talkBackPermissions) runCatching { shell("pm revoke com.google.android.marvin.talkback android.permission.$perm") }
    }

    /** O elemento que está com o foco de acessibilidade (o que o TalkBack está lendo agora), pelo nome que ele anunciaria. */
    /** Para o log quando o foco não cai onde se esperava: quem está com o foco do TalkBack e onde. */
    private fun a11yFocusDescription(): String {
        val root = ui.fresh().rootInActiveWindow ?: return "sem janela ativa"
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return "nenhum foco de acessibilidade (janela ${root.packageName})"
        return "${f.className} d=${f.contentDescription} t=${f.text} click=${f.isClickable} ${bounds(f)}"
    }

    private fun a11yFocusName(): String? {
        val root = ui.fresh().rootInActiveWindow ?: return null
        val f = root.findFocus(AccessibilityNodeInfo.FOCUS_ACCESSIBILITY) ?: return null
        return f.contentDescription?.toString() ?: f.text?.toString()
    }

    /** Pousa o dedo no centro de [b] por cerca de um segundo: é a exploração por toque de quem usa o TalkBack. */
    private fun explore(label: String) {
        // o TalkBack recém-ligado ainda está montando a leitura da página: a primeira exploração pode não achar nada, e a pessoa passa o dedo de novo
        repeat(6) { n ->
            val node = findNode(match = labelled(label)); assertNotNull(label, node)
            val b = bounds(node!!)
            hostGesture("explore", b.exactCenterX(), b.exactCenterY())
            val end = SystemClock.elapsedRealtime() + 4_000
            while (SystemClock.elapsedRealtime() < end) { SystemClock.sleep(300); if (a11yFocusName().orEmpty().contains(label)) { Log.i("QuilTeste", "TalkBack focou $label na tentativa ${n + 1}"); return } }
            Log.i("QuilTeste", "exploração ${n + 1} em $b: foco = ${a11yFocusDescription()}")
        }
        throw AssertionError("o TalkBack não chegou a $label explorando com o dedo: ${a11yFocusDescription()}")
    }

    // ---- gestos de verdade. Instrumentation.sendPointerSync e `input tap` entram direto no despachante e NÃO passam pelo filtro de
    // acessibilidade (medido: com o TalkBack ligado, o "duplo toque" injetado caiu na página como dois toques comuns), e /dev/input é negado
    // ao usuário shell. O console do emulador injeta no dispositivo virtual de toque, mas só é alcançável do computador: o teste PEDE o gesto
    // no logcat (etiqueta QuilGesto) e tools/gesto_emulador.py o injeta. Sem esse programa rodando (instrumentação sem `-e gestosDoHost true`)
    // os testes que dependem dele são IGNORADOS, não falham.

    private var gestureSeq = 0

    private fun requireHostGestures() =
        assumeTrue("sem o acionador de gestos do computador (tools/gesto_emulador.py e -e gestosDoHost true)",
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("gestosDoHost") == "true")

    private fun hostGesture(kind: String, px: Float, py: Float) {
        // o identificador é único entre testes e execuções: o acionador ignora pedidos repetidos
        Log.i("QuilGesto", "$kind ${px.toInt()} ${py.toInt()} id=${System.currentTimeMillis()}${++gestureSeq}")
    }

    private fun rawTap(px: Float, py: Float) = hostGesture("tap", px, py)

    private fun rawDoubleTap(px: Float, py: Float) = hostGesture("double", px, py)

    private fun clickRecorder(s: QuilHarness.Session) =
        s.js("window.__cl = []; document.addEventListener('click', e => window.__cl.push((e.target.getAttribute('aria-label') || e.target.id || e.target.tagName) + ':' + e.isTrusted), true);")

    private fun clicksSeen(s: QuilHarness.Session) = s.obj("return { c: window.__cl || [] };").getJSONArray("c").let { a -> (0 until a.length()).map { a.getString(it) } }

    @Test
    fun theHostGestureDriverReachesAButtonWithoutTalkBack() {
        requireHostGestures()
        val a = install(pageHtml("ToqueCru", body = zoomBody))
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        val b = bounds(findNode(match = labelled("Ampliar"))!!)
        val antes = pageState(s).getDouble("mapa")
        rawTap(b.exactCenterX(), b.exactCenterY())
        quil.waitFor(8_000, "o toque no nível do dispositivo ativou o botão") { pageState(s).getDouble("mapa") > antes + 0.2 }
    }

    @Test
    fun talkBackActivatesTheZoomButtonsWithADoubleTapAndThePageScaleStaysStable() {
        requireHostGestures()
        assumeTrue("esta imagem não traz o TalkBack", hasTalkBack())
        val a = install(pageHtml("ZoomTalkBack", body = zoomBody))
        // ANTES de abrir: o WebView lê os serviços uma vez por processo, e a automação do teste já conta como um (veja ScreenReaderState).
        assumeFalse(
            "rode este método sozinho: o WebView deste processo já leu os serviços sem o TalkBack, e não lê de novo (E60)",
            com.santiovox.quilproduction.window.ScreenReaderState.process.pageIsMute(accessibilityOn = true, readerOn = true),
        )
        enableTalkBack()
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        clickRecorder(s)
        val antes = pageState(s).getDouble("mapa")
        // o dedo pousado sobre o botão, como uma pessoa faz: leva o foco do TalkBack até ele e não ativa nada
        explore("Ampliar")
        assertEquals("explorar não ativa nada", antes, pageState(s).getDouble("mapa"), 0.001)
        // DUPLO TOQUE REAL em outro ponto da tela: ativa o que está com o foco, não o que está embaixo do dedo
        s.js("window.__cl = [];")
        rawDoubleTap(540f, 700f)
        quil.waitFor(8_000, "o duplo toque do TalkBack ativou Ampliar") { pageState(s).getDouble("mapa") > antes + 0.2 }
        val cliques = clicksSeen(s)
        Log.i("QuilTeste", "TalkBack ativou: cliques vistos pela página $cliques, foco agora em '${a11yFocusName()}', escala $antes → ${pageState(s).getDouble("mapa")}")
        assertTrue("a página recebeu um clique de verdade em Ampliar: $cliques", cliques.contains("Ampliar:true"))
        assertFalse("o duplo toque NÃO pode ter caído na página como toque comum: $cliques", cliques.any { it.startsWith("conteudo") || it.startsWith("mapa") || it.startsWith("fim") })
        assertEquals("a página não mudou de escala", 1.0, pageState(s).getDouble("vv"), 0.001)
        val live = s.obj("const st = document.querySelector('#mapa [role=status]'); return { t: st && st.textContent };")
        assertTrue("o aviso de leitor de tela traz a escala nova (${live.optString("t")})", live.optString("t").startsWith("Zoom "))
        // o botão Reduzir desfaz, pelo mesmo caminho
        val cheio = pageState(s).getDouble("mapa")
        explore("Reduzir")
        rawDoubleTap(540f, 700f)
        quil.waitFor(8_000, "Reduzir pelo TalkBack") { pageState(s).getDouble("mapa") < cheio - 0.2 }
    }

    /** Com outro serviço já ligado (aqui, a automação), o WebView não percebe o TalkBack: o Quil avisa numa tela que o TalkBack consegue ler. */
    @Test
    fun aReaderTurnedOnAfterAnotherServiceIsOfferedToReopenTheApp() {
        assumeTrue("esta imagem não traz o TalkBack", hasTalkBack())
        com.santiovox.quilproduction.window.ScreenReaderState.askToReopen = true
        val a = install(pageHtml("LeitorDepois", body = zoomBody))
        quil.open(a)
        SystemClock.sleep(3_000)
        assertNull("sem leitor de tela, nada aparece", findNode(timeoutMs = 1_000, match = labelled("Reabrir agora")))
        enableTalkBack()
        val reopen = findNode(match = labelled("Reabrir agora"))
        assertNotNull("o aviso apareceu", reopen)
        val later = generateSequence(findNode(match = labelled("Agora não"))) { it.parent }.first { it.isClickable }
        assertTrue("o botão aceita o clique", later.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        quil.waitFor(5_000, "o aviso fechou") { findNode(timeoutMs = 500, match = labelled("Reabrir agora")) == null }
    }

    @Test
    fun measureTouchExplorationOnAPlainWebViewForComparison() {
        requireHostGestures()
        assumeTrue("esta imagem não traz o TalkBack", hasTalkBack())
        enableTalkBack()
        val intent = android.content.Intent().setClassName(quil.instrumentation.context.packageName, "com.santiovox.quilproduction.fixtures.PlainWebViewActivity")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        quil.instrumentation.context.startActivity(intent)
        val um = findNode(timeoutMs = 20_000, match = labelled("Um"))
        assertNotNull("o botão da página pura existe na árvore", um)
        SystemClock.sleep(1_500)
        val b = bounds(um!!)
        rawTap(b.exactCenterX(), b.exactCenterY())
        SystemClock.sleep(2_500)
        Log.i("QuilTeste", "COMPARAÇÃO, WebView puro: exploração por toque em ${b.exactCenterX().toInt()},${b.exactCenterY().toInt()} (botão $b): foco = ${a11yFocusDescription()}")
        ui.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
    }

    // ------------------------------------------------------------------------------------------------ lupa do Android

    private val testPackage get() = quil.instrumentation.context.packageName
    private val magnifierService get() = "$testPackage/com.santiovox.quilproduction.fixtures.MagnifierService"

    /**
     * Liga o serviço de teste que controla a lupa (o triplo toque injetado pelo console do emulador não a acionou). O serviço roda no processo
     * do APK de teste, que não é o do app (a instrumentação roda DENTRO do app): por isso é comandado por transmissão e conferido pelo dumpsys.
     */
    private fun enableMagnifierService() {
        ui // garante a conexão de automação que NÃO suprime serviços de acessibilidade antes de ligar o serviço
        if (a11ySaved == null) a11ySaved = shell("settings get secure enabled_accessibility_services").trim() to shell("settings get secure accessibility_enabled").trim()
        shell("settings put secure enabled_accessibility_services $magnifierService")
        shell("settings put secure accessibility_enabled 1")
        quil.waitFor(30_000, "serviço de teste da lupa ligado") { shell("dumpsys accessibility").contains("Bound services:{Service[label=Teste: lupa") }
        SystemClock.sleep(1_000)
    }

    private fun magnifierActive() = shell("dumpsys accessibility").lineSequence().any { it.contains("MagnificationConfig") && it.contains("activated: true") }

    private fun magnify(scale: Float, cx: Float, cy: Float) {
        quil.context.sendBroadcast(android.content.Intent("com.santiovox.quilproduction.test.MAGNIFY").setPackage(testPackage)
            .putExtra("scale", scale).putExtra("cx", cx).putExtra("cy", cy))
        quil.waitFor(10_000, "lupa ativada") { magnifierActive() }
    }

    private fun unmagnify() {
        quil.context.sendBroadcast(android.content.Intent("com.santiovox.quilproduction.test.RESET_MAGNIFIER").setPackage(testPackage))
    }

    /** Quanto a imagem da tela mudou entre duas capturas (fração de pixels com diferença visível, em amostra). */
    private fun changedFraction(a: android.graphics.Bitmap, b: android.graphics.Bitmap): Double {
        var diff = 0; var total = 0
        val w = minOf(a.width, b.width); val h = minOf(a.height, b.height)
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val p = a.getPixel(x, y); val q = b.getPixel(x, y)
                val d = kotlin.math.abs(android.graphics.Color.red(p) - android.graphics.Color.red(q)) + kotlin.math.abs(android.graphics.Color.green(p) - android.graphics.Color.green(q)) + kotlin.math.abs(android.graphics.Color.blue(p) - android.graphics.Color.blue(q))
                if (d > 48) diff++
                total++
                x += 7
            }
            y += 7
        }
        return diff.toDouble() / total
    }

    /**
     * A lupa do Android (ampliação de tela) amplia a TELA, por cima do app: o app não pode perceber nem brigar com ela. Liga a lupa por um
     * serviço de acessibilidade de teste (o triplo toque injetado pelo console do emulador não a acionou: medido, `activated: false` depois
     * de três toques), confere que a tela mudou de fato e que a página ficou como estava (escala, largura, pixels por dp, escala do mapa),
     * usa o botão Ampliar do mapa COM a lupa ligada e desliga. O gesto de triplo toque em si NÃO foi exercitado.
     */
    @Test
    fun theAndroidMagnifierEnlargesTheScreenAndTheAppDoesNotNoticeIt() {
        assumeFalse("o Android desta TV recusa a lupa, mesmo com o Quil fechado (setMagnificationConfig = false, medido em 22/12)", isTv())
        val a = install(pageHtml("LupaAndroid", body = zoomBody))
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        enableMagnifierService()
        val antes = pageState(s)
        val metricas = "return { vv: visualViewport.scale, iw: innerWidth, ih: innerHeight, dpr: devicePixelRatio, sy: scrollY };"
        val m0 = s.obj(metricas)
        val shot0 = ui.takeScreenshot()
        assertNotNull(shot0)
        val botao = findNode(match = labelled("Ampliar"))
        assertNotNull("botão Ampliar à vista antes da lupa", botao)
        val b0 = bounds(botao!!)
        // lupa em 2x, centrada no botão Ampliar para ele continuar na parte visível da tela
        magnify(2f, b0.exactCenterX(), b0.exactCenterY())
        SystemClock.sleep(2_000)
        val shot1 = ui.takeScreenshot()
        val mudou = changedFraction(shot0, shot1)
        val dump = shell("dumpsys accessibility").lineSequence().filter { it.contains("MagnificationConfig") }.take(2).joinToString(" | ") { it.trim() }
        Log.i("QuilTeste", "lupa ligada: ${"%.0f".format(mudou * 100)}% da imagem mudou; $dump")
        val m1 = s.obj(metricas)
        val depois = pageState(s)
        Log.i("QuilTeste", "lupa ligada: página antes $m0 depois $m1; mapa ${antes.getDouble("mapa")} → ${depois.getDouble("mapa")}")
        assertTrue("a lupa ampliou a tela de verdade (${"%.0f".format(mudou * 100)}% da imagem mudou)", mudou > 0.30)
        assertEquals("o app não percebeu a lupa: escala da página", m0.getDouble("vv"), m1.getDouble("vv"), 0.001)
        assertEquals("largura da página", m0.getDouble("iw"), m1.getDouble("iw"), 0.5)
        assertEquals("altura da página", m0.getDouble("ih"), m1.getDouble("ih"), 0.5)
        assertEquals("pixels por dp", m0.getDouble("dpr"), m1.getDouble("dpr"), 0.001)
        assertEquals("a escala do mapa", antes.getDouble("mapa"), depois.getDouble("mapa"), 0.001)
        // com a lupa ligada o botão continua funcionando (o toque chega ao ponto certo da página)
        val ampliar = findNode(match = labelled("Ampliar"))
        assertNotNull("botão Ampliar ainda na árvore com a lupa ligada", ampliar)
        val bm = bounds(ampliar!!)
        Log.i("QuilTeste", "lupa ligada: Ampliar sem lupa $b0, com lupa $bm")
        tapNode(ampliar)
        quil.waitFor(5_000, "Ampliar funcionou com a lupa ligada") { pageState(s).getDouble("mapa") > 1.2 }
        assertEquals("e a página continua na escala 1", 1.0, s.obj(metricas).getDouble("vv"), 0.001)
        unmagnify()
        SystemClock.sleep(2_000)
        val shot2 = ui.takeScreenshot()
        val voltou = changedFraction(shot0, shot2)
        Log.i("QuilTeste", "lupa desligada: ${"%.0f".format(voltou * 100)}% da imagem difere da original (o mapa foi ampliado no meio)")
        val m2 = s.obj(metricas)
        assertEquals("sem a lupa, a largura é a de antes", m0.getDouble("iw"), m2.getDouble("iw"), 0.5)
    }

    @Test
    fun talkBackReachesAndActivatesTheExitFromFullscreenAndTheHostComesBack() {
        requireHostGestures()
        assumeTrue("esta imagem não traz o TalkBack", hasTalkBack())
        val a = install(pageHtml("SaidaTalkBack", mapOf("display" to "immersive"), body = "<main><h1>Tela cheia</h1><button id='b' style='min-height:56px'>Botão do app</button></main>"))
        val s = quil.open(a)
        waitBars(s, visible = false)
        enableTalkBack()
        val exit = findNode(match = labelled("Sair da tela cheia"))
        assertNotNull("o botão de saída existe com o TalkBack ligado", exit)
        val b = bounds(exit!!)
        rawTap(b.exactCenterX(), b.exactCenterY())
        quil.waitFor(10_000, "o TalkBack leu o botão de saída ao explorar por toque") { a11yFocusName() == "Sair da tela cheia" }
        Log.i("QuilTeste", "TalkBack leu o botão de saída: '${a11yFocusName()}', clicável ${exit.isClickable}, classe ${exit.className}, alvo ${b.width()}x${b.height()} px")
        assertTrue("alvo de toque do botão de saída ≥ 48 dp: ${b.width()}x${b.height()} px", b.width() >= 48 * density - 2 && b.height() >= 48 * density - 2)
        rawDoubleTap(540f, 1500f)
        quil.waitFor(10_000, "saiu da tela cheia pelo duplo toque do TalkBack") { !windowInfo(s).getBoolean("immersive") }
        waitBars(s, visible = true)
    }

    /**
     * Quem não usa toque (teclado, chave de acesso) tem de poder sair da tela cheia. MEDIDO nesta imagem (Android 17, WebView do Chrome): o Tab
     * percorre só os elementos da página e volta ao primeiro, sem nunca entregar o foco ao botão nativo "Sair da tela cheia" (o WebView passa o
     * foco por busca direcional e o botão fica dentro da área dele). Por isso a saída por teclado é a tecla Esc, como no navegador: enquanto o
     * botão existe, o Esc faz o mesmo que ele e NÃO chega à página; fora da tela cheia, o Esc é da página.
     */
    @Test
    fun escapeLeavesFullscreenFromTheKeyboardAndOnlyWhileTheExitButtonExists() {
        val a = install(pageHtml("SairTeclado", mapOf("display" to "immersive"), body = zoomBody))
        val s = quil.open(a)
        s.js("window.__marca = 'viva'; window.__esc = 0; addEventListener('keydown', e => { if (e.key === 'Escape') window.__esc++; }, true); return 1;")
        waitBars(s, visible = false)
        assertTrue("começa em tela cheia", windowInfo(s).getBoolean("immersive"))
        if (!isTv()) { val (tx, ty) = center(s, "texto"); tap(tx, ty); SystemClock.sleep(300) }   // o WebView precisa ter o foco do Android
        // o que o Tab faz (registrado, não presumido): fica dentro da página
        val trilha = mutableListOf<String>()
        var tabChegou = false
        for (i in 1..12) {
            shell("input keyevent KEYCODE_TAB"); SystemClock.sleep(250)
            val dentro = s.obj("const e = document.activeElement; return { l: (e && (e.getAttribute('aria-label') || e.id || e.tagName)) || '' };").getString("l")
            val n = findNode(timeoutMs = 1_500, match = labelled("Sair da tela cheia"))
            if (n?.isFocused == true) { tabChegou = true; trilha.add("[Sair da tela cheia]"); break }
            trilha.add(dentro)
        }
        Log.i("QuilTeste", "teclado: o Tab ${if (tabChegou) "ALCANÇOU" else "não alcançou"} o botão de saída; trilha = $trilha")
        assertTrue("a página continua em tela cheia depois do Tab", tabChegou || windowInfo(s).getBoolean("immersive"))
        if (!tabChegou) {
            // o Esc é a saída por teclado e é consumido pelo Quil enquanto o botão existe: a página não o vê
            s.js("document.activeElement && document.activeElement.blur(); return 1;")
            shell("input keyevent KEYCODE_ESCAPE")
            quil.waitFor(8_000, "o Esc saiu da tela cheia") { !windowInfo(s).getBoolean("immersive") }
            waitBars(s, visible = true)
            assertEquals("o Esc que saiu da tela cheia não chegou à página", 0, (s.js("return window.__esc;") as Number).toInt())
            assertEquals("a página continua viva", "viva", s.js("return window.__marca;"))
            // fora da tela cheia o Esc é da página (fechar um diálogo do app, por exemplo)
            shell("input keyevent KEYCODE_ESCAPE")
            quil.waitFor(5_000, "o Esc chegou à página fora da tela cheia") { (s.js("return window.__esc;") as Number).toInt() == 1 }
        } else {
            shell("input keyevent KEYCODE_ENTER")
            quil.waitFor(8_000, "Enter saiu da tela cheia") { !windowInfo(s).getBoolean("immersive") }
            waitBars(s, visible = true)
        }
    }

    @Test
    fun theZoomComponentWorksFromTheKeyboardToo() {
        val a = install(pageHtml("ZoomTeclado", body = zoomBody))
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        // o WebView precisa ter o foco do Android para receber teclas: um toque no texto o dá (como o usuário faria)
        val (tx, ty) = center(s, "texto"); tap(tx, ty); SystemClock.sleep(300)
        s.js("document.getElementById('mapa').focus();")
        SystemClock.sleep(300)
        val ativo = s.obj("return { id: document.activeElement && (document.activeElement.id || document.activeElement.tagName), tab: document.getElementById('mapa').tabIndex };")
        Log.i("QuilTeste", "teclado: elemento ativo $ativo")
        assertEquals("a área de zoom recebe o foco do teclado", "mapa", ativo.getString("id"))
        fun escala() = pageState(s).getDouble("mapa")
        shell("input keyevent KEYCODE_PLUS"); shell("input keyevent KEYCODE_PLUS")
        quil.waitFor(5_000, "a tecla + ampliou") { escala() > 1.5 }
        val x0 = s.obj("const z = Quil.zoom.of(document.getElementById('mapa')); return { x: z.x };").getDouble("x")
        shell("input keyevent KEYCODE_DPAD_LEFT")
        quil.waitFor(5_000, "a seta deslocou o conteúdo") { s.obj("const z = Quil.zoom.of(document.getElementById('mapa')); return { x: z.x };").getDouble("x") != x0 }
        shell("input keyevent KEYCODE_0")
        quil.waitFor(5_000, "a tecla 0 restaurou") { escala() == 1.0 }
        assertEquals("a página nunca mudou de escala", 1.0, pageState(s).getDouble("vv"), 0.001)
        // Tab percorre os três botões nativos e Enter/Espaço ativam (o caminho de teclado, de chave de acesso e de mouse)
        s.js("document.activeElement && document.activeElement.blur();")
        val vistos = mutableListOf<String>()
        repeat(8) {
            shell("input keyevent KEYCODE_TAB"); SystemClock.sleep(250)
            val lab = s.obj("const e = document.activeElement; return { l: (e && (e.getAttribute('aria-label') || e.id || e.tagName)) || '' };").getString("l")
            vistos.add(lab)
        }
        Log.i("QuilTeste", "teclado: ordem do Tab = $vistos")
        assertTrue("o Tab alcança os três botões de zoom: $vistos", listOf("Ampliar", "Reduzir", "Restaurar o tamanho").all { vistos.contains(it) })
    }

    // ================================================================================================ ITEM 22

    private val zoomBody = """
        <header id="barra" style="height:64px;line-height:64px;background:#223;color:#fff;padding:0 16px;font:16px sans-serif">Barra de ferramentas</header>
        <main style="padding:16px">
          <p id="texto" style="font:1rem/1.5 sans-serif;margin:0 0 12px">Texto do app para selecionar e ler com calma.</p>
          <button id="botao" style="min-height:48px;font-size:16px">Botão</button>
          <input id="campo" style="font-size:16px;min-height:48px;width:60%" placeholder="campo">
        </main>
        <section id="mapa" data-quil-zoom data-quil-zoom-max="6" data-quil-zoom-label="Mapa" style="height:280px;margin:0 16px">
          <div id="conteudo" style="width:100%;height:280px;background:repeating-linear-gradient(45deg,#8bc 0 20px,#6a9 20px 40px)"></div>
        </section>
        <div id="fim" style="height:1400px;font:16px sans-serif;padding:16px">preenchimento para haver rolagem</div>
    """.trimIndent()

    private fun pageState(s: QuilHarness.Session): JSONObject = s.obj(
        "const v = window.visualViewport; const c = Quil.zoom.of(document.getElementById('mapa')); " +
            "return { vv: v.scale, w: document.documentElement.clientWidth, barra: document.getElementById('barra').getBoundingClientRect().width, " +
            "mapa: c ? c.scale : null, sy: window.scrollY };",
    )

    @Test
    fun pinchAndDoubleTapOnABarOrAButtonNeverChangeThePageScale() {
        val a = install(pageHtml("ZoomFixo", body = zoomBody))
        val s = quil.open(a)
        val antes = pageState(s)
        assertEquals(1.0, antes.getDouble("vv"), 0.001)
        val (bx, by) = center(s, "barra")
        pinch(bx, by, from = 120f, to = 520f)
        val depoisPinca = pageState(s)
        assertEquals("pinçar a barra não amplia a página", 1.0, depoisPinca.getDouble("vv"), 0.001)
        assertEquals("a barra mantém a largura", antes.getDouble("barra"), depoisPinca.getDouble("barra"), 0.5)
        doubleTap(bx, by)
        assertEquals("toque duplo na barra não amplia", 1.0, pageState(s).getDouble("vv"), 0.001)
        val (px, py) = center(s, "botao")
        pinch(px, py, 100f, 480f); doubleTap(px, py)
        assertEquals("nem no botão", 1.0, pageState(s).getDouble("vv"), 0.001)
        val (cx, cy) = center(s, "campo")
        pinch(cx, cy, 100f, 480f); doubleTap(cx, cy)
        assertEquals("nem no campo", 1.0, pageState(s).getDouble("vv"), 0.001)
        assertEquals("o componente de zoom também não mexeu", 1.0, pageState(s).getDouble("mapa"), 0.001)
    }

    @Test
    fun theUserCanFreeThePageZoomEvenWhenThePageForbidsItAndThatProvesTheInjectedPinchWorks() {
        val a = install(pageHtml("ZoomLivre", viewport = "width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no", body = zoomBody))
        prefs.setZoom(a.id, WindowPolicy.UserZoom.PAGE)
        val s = quil.open(a)
        val viewport = s.js("return document.querySelector('meta[name=viewport]').getAttribute('content');") as String
        Log.i("QuilTeste", "viewport depois do Quil: $viewport")
        assertTrue("a trava da página foi retirada", !viewport.contains("user-scalable=no") && !viewport.contains("maximum-scale=1,") && viewport.contains("user-scalable=yes"))
        val w = windowInfo(s).getJSONObject("zoom")
        assertTrue(w.getBoolean("page")); assertEquals("user", w.getString("source"))
        val (bx, by) = center(s, "barra")
        pinch(bx, by, from = 120f, to = 520f)
        val scale = pageState(s).getDouble("vv")
        Log.i("QuilTeste", "zoom da página liberado: visualViewport.scale = $scale")
        assertTrue("controle positivo: a pinça injetada amplia a página quando o zoom está liberado (escala $scale)", scale > 1.3)
    }

    @Test
    fun aManifestThatAsksForPageZoomGetsItAndTheUserCanTakeItBack() {
        val a = install(pageHtml("ZoomManifesto", mapOf("zoom" to "page"), body = zoomBody))
        var s = quil.open(a)
        assertTrue(windowInfo(s).getJSONObject("zoom").getBoolean("page"))
        assertEquals("manifest", windowInfo(s).getJSONObject("zoom").getString("source"))
        val (bx, by) = center(s, "barra")
        pinch(bx, by, 120f, 520f)
        assertTrue(pageState(s).getDouble("vv") > 1.3)
        s.close()
        prefs.setZoom(a.id, WindowPolicy.UserZoom.FIXED)
        s = quil.open(a)
        assertFalse(windowInfo(s).getJSONObject("zoom").getBoolean("page"))
        val (cx, cy) = center(s, "barra")
        pinch(cx, cy, 120f, 520f)
        assertEquals(1.0, pageState(s).getDouble("vv"), 0.001)
    }

    @Test
    fun pinchOnTheMapChangesOnlyTheMapAndEveryOtherGestureStillWorks() {
        val a = install(pageHtml("ZoomMapa", body = zoomBody))
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        val antes = pageState(s)
        val barraAntes = antes.getDouble("barra")
        val (mx, my) = center(s, "mapa")
        pinch(mx, my, from = 120f, to = 520f)
        val depois = pageState(s)
        Log.i("QuilTeste", "pinça no mapa: $depois")
        assertTrue("o mapa amplia (escala ${depois.getDouble("mapa")})", depois.getDouble("mapa") > 1.5)
        assertEquals("a página NÃO amplia", 1.0, depois.getDouble("vv"), 0.001)
        assertEquals("a moldura da página não muda", barraAntes, depois.getDouble("barra"), 0.5)
        val limite = s.obj("const c = Quil.zoom.of(document.getElementById('mapa')); c.zoomTo(100); return { escala: c.scale };").getDouble("escala")
        assertEquals("respeita o máximo do componente", 6.0, limite, 0.001)

        // arrastar ampliado move só o conteúdo e o limite impede sair do quadro
        s.js("Quil.zoom.of(document.getElementById('mapa')).reset(); return 1;")
        val c = s.obj("const k = Quil.zoom.of(document.getElementById('mapa')); k.zoomTo(3); return { x: k.x, y: k.y, s: k.scale };")
        val (mx2, my2) = center(s, "mapa")
        swipe(mx2, my2 + 60f, my2 - 40f)
        val movido = s.obj("const k = Quil.zoom.of(document.getElementById('mapa')); return { x: k.x, y: k.y, s: k.scale, sy: window.scrollY };")
        Log.i("QuilTeste", "arrasto ampliado: de $c para $movido")
        assertEquals("arrastar o mapa ampliado não rola a página", antes.getDouble("sy"), movido.getDouble("sy"), 1.0)
        assertTrue("arrastou o conteúdo", movido.getDouble("y") != c.getDouble("y"))
        assertTrue("o conteúdo nunca sai do quadro", movido.getDouble("x") <= 0.001 && movido.getDouble("y") <= 0.001)

        // toque duplo NO componente: amplia ali; de novo, volta
        s.js("Quil.zoom.of(document.getElementById('mapa')).reset(); return 1;")
        s.js("window.__pl = []; for (const t of ['pointerdown','pointerup','pointercancel']) window.addEventListener(t, e => window.__pl.push([e.type, Math.round(e.timeStamp), Math.round(performance.now()), e.target.id || e.target.tagName, e.pointerId, e.isPrimary, Math.round(e.clientX), Math.round(e.clientY)]), true); return 1;")
        doubleTap(mx2, my2)
        Log.i("QuilTeste", "toque duplo no mapa, eventos vistos pela página: " + s.js("return JSON.stringify(window.__pl);") + " mapa=" + s.obj("const k = Quil.zoom.of(document.getElementById('mapa')); return { s: k.scale, x: k.x, y: k.y, w: innerWidth, h: innerHeight, sy: scrollY };"))
        val dobrou = pageState(s)
        assertTrue("toque duplo no mapa amplia o mapa", dobrou.getDouble("mapa") > 1.5)
        assertEquals("e não a página", 1.0, dobrou.getDouble("vv"), 0.001)
        doubleTap(mx2, my2)
        assertEquals("o segundo toque duplo restaura", 1.0, pageState(s).getDouble("mapa"), 0.01)

        // teclado e botões na tela (alternativa de um toque para quem não faz o gesto)
        val teclas = s.obj(
            "const el = document.getElementById('mapa'); const k = Quil.zoom.of(el); k.reset(); el.focus(); " +
                "el.dispatchEvent(new KeyboardEvent('keydown', {key: '+', bubbles: true, cancelable: true})); const mais = k.scale; " +
                "el.dispatchEvent(new KeyboardEvent('keydown', {key: '0', bubbles: true, cancelable: true})); const zero = k.scale; " +
                "const bt = Array.from(el.querySelectorAll('button')).map(b => b.getAttribute('aria-label')); " +
                "el.querySelector('button[aria-label=Ampliar]').click(); const botao = k.scale; el.querySelector('button[aria-label=\"Restaurar o tamanho\"]').click(); " +
                "return { mais: mais, zero: zero, botoes: bt, botao: botao, depois: k.scale, role: el.getAttribute('role'), desc: el.getAttribute('aria-roledescription'), label: el.getAttribute('aria-label') };",
        )
        assertTrue("tecla + amplia", teclas.getDouble("mais") > 1.2)
        assertEquals("tecla 0 restaura", 1.0, teclas.getDouble("zero"), 0.001)
        assertEquals(listOf("Ampliar", "Reduzir", "Restaurar o tamanho"), (0 until teclas.getJSONArray("botoes").length()).map { teclas.getJSONArray("botoes").getString(it) })
        assertTrue("botão Ampliar amplia", teclas.getDouble("botao") > 1.2)
        assertEquals("botão Restaurar volta", 1.0, teclas.getDouble("depois"), 0.001)
        assertEquals("group", teclas.getString("role")); assertEquals("área com zoom", teclas.getString("desc")); assertEquals("Mapa", teclas.getString("label"))
    }

    @Test
    fun scrollingSelectingAndTypingOutsideTheZoomComponentAreUntouched() {
        val a = install(pageHtml("ZoomOutros", body = zoomBody))
        val s = quil.open(a)
        // rolagem: arrastar fora do componente rola a página
        val (tx, _) = center(s, "texto")
        val altura = quil.context.resources.displayMetrics.heightPixels
        val y0 = s.obj("return { y: window.scrollY };").getDouble("y")
        swipe(tx, altura * 0.70f, altura * 0.30f)
        val y1 = s.obj("return { y: window.scrollY };").getDouble("y")
        assertTrue("a rolagem da página continua ($y0 → $y1)", y1 > y0 + 50)
        s.js("window.scrollTo(0, 0); await new Promise(r => setTimeout(r, 300)); return 1;")

        // seleção: pressionar e segurar no texto seleciona
        val (px, py) = center(s, "texto")
        tap(px - 60f, py, holdMs = 1100)
        SystemClock.sleep(600)
        val sel = s.obj("return { t: String(window.getSelection()).length };").getInt("t")
        Log.i("QuilTeste", "seleção por toque longo: $sel caracteres")
        assertTrue("o toque longo seleciona texto ($sel)", sel > 0)
        s.js("window.getSelection().removeAllRanges(); return 1;")

        // teclado e foco de campo: tocar no campo abre o teclado e o campo continua visível
        shell("settings put secure show_ime_with_hard_keyboard 1")
        val (fx, fy) = center(s, "campo")
        tap(fx, fy)
        SystemClock.sleep(1_500)
        val campo = s.obj(
            "const e = document.getElementById('campo').getBoundingClientRect(); const v = window.visualViewport; " +
                "return { foco: document.activeElement && document.activeElement.id, bottom: e.bottom, alturaVisivel: v.height + v.offsetTop, vv: v.scale, h: window.innerHeight };",
        )
        Log.i("QuilTeste", "foco de campo: $campo")
        assertEquals("o toque focou o campo", "campo", campo.getString("foco"))
        assertEquals("abrir o teclado não altera a escala", 1.0, campo.getDouble("vv"), 0.001)
        assertTrue("o campo focado fica visível acima do teclado (${campo.getDouble("bottom")} ≤ ${campo.getDouble("alturaVisivel")})", campo.getDouble("bottom") <= campo.getDouble("alturaVisivel") + 1)
    }

    @Test
    fun theZoomComponentIsNamedForScreenReadersThroughTheAccessibilityTree() {
        val a = install(pageHtml("ZoomAcessivel", body = zoomBody))
        val s = quil.open(a)
        scrollIntoView(s, "mapa")
        // o que um leitor de tela (TalkBack) enxerga do WebView: nomes dos três botões e da área
        val ampliar = findNode(match = labelled("Ampliar"))
        val reduzir = findNode(match = labelled("Reduzir"))
        val restaurar = findNode(match = labelled("Restaurar o tamanho"))
        assertNotNull("botão Ampliar na árvore de acessibilidade", ampliar)
        assertNotNull("botão Reduzir", reduzir)
        assertNotNull("botão Restaurar", restaurar)
        val b = bounds(ampliar!!)
        Log.i("QuilTeste", "botão Ampliar: $b")
        assertTrue("alvo de toque ≥ 44 dp (${b.width()}x${b.height()} px, densidade $density)", b.width() >= 44 * density - 2 && b.height() >= 44 * density - 2)
        // Ativação por um único toque (o caminho de quem não faz o gesto de dois dedos). A ativação pelo TalkBack tem teste próprio, com o
        // serviço real: `AccessibilityNodeInfo.ACTION_CLICK` disparado pelo UiAutomation devolve true e NÃO chega à página (medido, até numa
        // página trivial), então ele não serve de prova.
        tapNode(ampliar)
        quil.waitFor(5_000, "ampliou pelo botão") { pageState(s).getDouble("mapa") > 1.2 }
        assertEquals("a página não mudou de escala", 1.0, pageState(s).getDouble("vv"), 0.001)
        val live = s.obj("const st = document.querySelector('#mapa [role=status]'); return { t: st && st.textContent, live: st && st.getAttribute('aria-live') };")
        assertEquals("polite", live.getString("live"))
        assertTrue("o leitor de tela é avisado da escala nova (${live.optString("t")})", live.optString("t").startsWith("Zoom "))
    }

    @Test
    fun theSystemTextScaleReachesThePageTextAndTheLayoutHolds() {
        val a = install(pageHtml("TextoGrande", body = "<main style='padding:16px'><p id='rem' style='font:1rem/1.5 sans-serif;margin:0'>Texto em rem</p><p id='px' style='font:16px/1.5 sans-serif;margin:0'>Texto em px</p></main>"))
        val s = quil.open(a)
        fun medir() = s.obj(
            "const r = document.getElementById('rem'), p = document.getElementById('px'); " +
                "return { rem: parseFloat(getComputedStyle(r).fontSize), px: parseFloat(getComputedStyle(p).fontSize), raiz: parseFloat(getComputedStyle(document.documentElement).fontSize), " +
                "remAltura: r.getBoundingClientRect().height, pxAltura: p.getBoundingClientRect().height, lateral: document.documentElement.scrollWidth > document.documentElement.clientWidth };",
        )
        val antes = medir()
        shell("settings put system font_scale 1.5")
        quil.waitFor(10_000, "o app recebeu a escala de fonte") { s.activity.resources.configuration.fontScale > 1.4f }
        SystemClock.sleep(800)
        val depois = medir()
        var textZoom = 0
        quil.instrumentation.runOnMainSync { textZoom = (s.page.view as? android.webkit.WebView)?.settings?.textZoom ?: 0 }
        Log.i("QuilTeste", "escala de fonte 1,5 → antes=$antes depois=$depois textZoom=$textZoom")
        assertTrue("texto em rem cresce com a fonte do sistema (${antes.getDouble("remAltura")} → ${depois.getDouble("remAltura")})", depois.getDouble("remAltura") > antes.getDouble("remAltura") * 1.35)
        assertFalse("sem rolagem lateral com a fonte grande", depois.getBoolean("lateral"))
    }

    private fun nativeWindowInfo(s: QuilHarness.Session): JSONObject {
        var j = JSONObject()
        quil.instrumentation.runOnMainSync { j = s.activity.windowInfo() }
        return j
    }

    @Test
    fun anUpdateWhileTheAppIsOpenAppliesTheNewDeclarationWithoutClosingTheWindow() {
        val a = install(pageHtml("AtualizaAberto", mapOf("display" to "immersive", "zoom" to "page")))
        val s = quil.open(a)
        waitBars(s, visible = false)
        assertTrue(nativeWindowInfo(s).getBoolean("immersive"))
        val v2 = pageHtml("AtualizaAberto", mapOf("display" to "standard")).replace("\"version\":\"1.0.0\"", "\"version\":\"2.0.0\"")
        val staged = kotlinx.coroutines.runBlocking { quil.container.stager.stageText(v2) }
        kotlinx.coroutines.runBlocking { quil.container.repository.install(staged.request, com.santiovox.quilproduction.data.InstallMode.Update(a.id), emptySet()) }
        quil.waitFor(30_000, "janela com a declaração nova") { !nativeWindowInfo(s).getBoolean("immersive") }
        waitBars(s, visible = true)
        val w = nativeWindowInfo(s)
        assertEquals("manifest", w.getString("source"))
        assertFalse("a versão 2 não pede zoom da página", w.getJSONObject("zoom").getBoolean("page"))
    }

    @Test
    fun theHostIsNeverLeftInFullscreenAfterTheAppCloses() {
        assumeTrue("TV não tem barra de status", !isTv())
        val a = install(pageHtml("HostLimpo", mapOf("display" to "immersive")))
        val s = quil.open(a)
        waitBars(s, visible = false)
        s.close()
        val host = quil.instrumentation.startActivitySync(
            android.content.Intent(quil.context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        try {
            quil.waitFor(10_000, "o Quil (lista de apps) com as barras do sistema") {
                var visible = false
                quil.instrumentation.runOnMainSync {
                    visible = ViewCompat.getRootWindowInsets(host.window.decorView)?.isVisible(WindowInsetsCompat.Type.statusBars()) ?: false
                }
                visible
            }
        } finally {
            quil.instrumentation.runOnMainSync { host.finish() }
        }
    }
}
