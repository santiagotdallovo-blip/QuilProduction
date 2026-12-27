package com.santiovox.quilproduction

import android.accessibilityservice.AccessibilityServiceInfo
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.AppWidgetHosting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O Quil com as telas e serviços do PRÓPRIO Android (4.5.1): mídia de outro app (o APK de teste) controlada pela central,
 * tela de configuração de widget (aceitar e cancelar), prévia do papel de parede, toque no bloco das configurações rápidas
 * e a escolha do launcher no diálogo do Android. Os toques na interface do sistema são reais: a árvore de acessibilidade
 * (UiAutomation) acha o elemento e `input tap` toca nele.
 */
@RunWith(AndroidJUnit4::class)
class SystemScreensTest {
    private val quil = QuilHarness()
    private val pkg = quil.context.packageName
    private val testPkg = quil.instrumentation.context.packageName

    /** O app da tela inicial. O Android 12 ainda não sabe dizer quem tem o papel ("Unknown command: get-role-holders"); quem abre o Início, todos dizem. */
    private fun homeApp(): String = shell("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME").trim().lines().last().substringBefore('/')

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @After
    fun tearDown() = quil.cleanUp()

    // ---------------------------------------------------------------- interface do sistema pelo shell

    private class Node(
        val text: String, val desc: String, val res: String, val pkg: String, val clickable: Boolean, val bounds: Rect,
        val cls: String = "", val checked: Boolean = false, val enabled: Boolean = true,
    )

    /** Árvore de acessibilidade de todas as janelas (a mesma base do UiAutomator), pelo UiAutomation da instrumentação. */
    private fun dump(): List<Node> {
        val ua = quil.instrumentation.uiAutomation
        val info = ua.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ua.serviceInfo = info
        }
        val list = ArrayList<Node>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            val r = Rect().also { n.getBoundsInScreen(it) }
            list += Node(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(), n.viewIdResourceName.orEmpty(),
                n.packageName?.toString().orEmpty(), n.isClickable, r, n.className?.toString().orEmpty(), n.isChecked, n.isEnabled)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        val roots = runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(ua.fresh().rootInActiveWindow) }
        roots.forEach { walk(it, 0) }
        return list
    }

    private fun waitNode(what: String, timeoutMs: Long = 15_000, pred: (Node) -> Boolean): Node {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var last: List<Node> = emptyList()
        while (SystemClock.elapsedRealtime() < end) {
            last = dump()
            // o painel ainda pode estar descendo: tocar onde o item estava acerta outro
            last.firstOrNull(pred)?.let { a -> SystemClock.sleep(300); last = dump(); last.firstOrNull(pred)?.let { b -> if (b.bounds == a.bounds) return b } }
            SystemClock.sleep(300)
        }
        Log.i("SystemScreensTest", "na tela: " + last.filter { it.text.isNotBlank() || it.desc.isNotBlank() }.joinToString(" | ") { "${it.text}/${it.desc}/${it.res}" })
        throw AssertionError("Não achei na tela: $what")
    }

    private fun tap(n: Node) {
        shell("input tap ${n.bounds.centerX()} ${n.bounds.centerY()}")
    }

    /** Captura da tela inteira (evidência), em Android/data/<pacote>/files. */
    private fun capture(name: String) {
        quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
            java.io.File(quil.context.getExternalFilesDir(null), "$name.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun resumed(): String = shell("dumpsys activity activities").lines().firstOrNull { "mResumedActivity" in it || "topResumedActivity" in it }.orEmpty()

    // ---------------------------------------------------------------- testes

    @Test
    fun mediaOfAnotherAppIsListedAndControlled() {
        val listener = "$pkg/com.santiovox.quilproduction.runtime.QuilNotificationListener"
        shell("cmd notification allow_listener $listener")
        val service = Intent().setComponent(ComponentName(testPkg, "com.santiovox.quilproduction.fixtures.MediaFixtureService"))
        try {
            quil.context.startForegroundService(service)
            val app = quil.install("Midia", listOf("controlcenter"))
            val s = quil.open(app)
            val find = "const l = (await Quil.controlCenter.media.list()).filter(m => m.package === '$testPkg'); return l[0] || null;"
            var m: org.json.JSONObject? = null
            quil.waitFor(15_000, "sessão de mídia do outro app") { m = s.js(find) as? org.json.JSONObject; m != null }
            Log.i("SystemScreensTest", "mídia: $m")
            assertEquals("Faixa 1", m!!.getString("title"))
            assertEquals("playing", m!!.getString("state"))
            assertTrue(m!!.getBoolean("canPause") && m!!.getBoolean("canSkip"))
            s.js("await Quil.controlCenter.media.command('pause', { package: '$testPkg' }); return 1;")
            quil.waitFor(10_000, "pausou") { (s.js(find) as org.json.JSONObject).getString("state") == "paused" }
            s.js("await Quil.controlCenter.media.command('next', { package: '$testPkg' }); return 1;")
            quil.waitFor(10_000, "próxima faixa") { (s.js(find) as org.json.JSONObject).getString("title") == "Faixa 2" }
        } finally {
            quil.context.stopService(service)
            shell("cmd notification disallow_listener $listener")
        }
    }

    @Test
    fun widgetConfigureScreenAcceptsOrCancels() {
        shell("appwidget grantbind --package $pkg --user 0")
        try {
            val app = quil.install("Widgets config", listOf("widgets.host"))
            val s = quil.open(app)
            val r = s.obj(
                "const l = await Quil.appWidgets.providers(); " +
                    "const ok = l.find(p => p.provider.endsWith('fixtures.ConfigOkWidget')); const no = l.find(p => p.provider.endsWith('fixtures.ConfigCancelWidget')); " +
                    "const a = await Quil.appWidgets.add(ok.provider); let c = null; " +
                    "try { await Quil.appWidgets.add(no.provider); } catch (e) { c = e.code; } " +
                    "const lst = await Quil.appWidgets.list(); return { conf: ok.configurable && no.configurable, id: a.widgetId, c, n: lst.length, p: lst[0].provider };",
                60_000,
            )
            Log.i("SystemScreensTest", "widgets com configuração: $r")
            assertTrue(r.getBoolean("conf"))
            assertEquals("cancelled", r.getString("c"))
            assertEquals(1, r.getInt("n"))
            assertTrue(r.getString("p").endsWith("fixtures.ConfigOkWidget"))
            val awm = AppWidgetManager.getInstance(quil.context)
            assertTrue(awm.getAppWidgetInfo(r.getInt("id"))!!.provider.className.endsWith("ConfigOkWidget"))
            // o cancelado não ficou vinculado: o hospedeiro do app só tem o widget aceito
            assertEquals(listOf(r.getInt("id")), AppWidgetHosting.host(quil.context, app.id).appWidgetIds.toList())
            assertEquals(true, s.js("return await Quil.appWidgets.remove(${r.getInt("id")});"))
        } finally {
            shell("appwidget revokebind --package $pkg --user 0")
        }
    }

    @Test
    fun wallpaperPreviewOpensTheAndroidScreen() {
        assumeTrue("o Android TV não tem papel de parede", !quil.context.packageManager.hasSystemFeature("android.software.leanback"))
        val app = quil.install("Previa", listOf("wallpaper"))
        val s = quil.open(app)
        s.start(
            "pv",
            "const c = document.createElement('canvas'); c.width = 64; c.height = 64; const g = c.getContext('2d'); " +
                "g.fillStyle = '#2a6'; g.fillRect(0, 0, 64, 64); const b = await new Promise(ok => c.toBlob(ok, 'image/png')); " +
                "return await Quil.wallpaper.preview(b);",
        )
        assertEquals(true, s.result("pv", 20_000))
        quil.waitFor(15_000, "tela de prévia do Android") { val r = resumed(); r.isNotBlank() && pkg !in r.substringAfter("{").substringBefore("/") }
        val screen = resumed()
        Log.i("SystemScreensTest", "prévia: $screen")
        // com mais de um app de papel de parede, o Android pergunta qual usar
        assertTrue(screen, "wallpaper" in screen.lowercase() || "crop" in screen.lowercase() || "ResolverActivity" in screen)
        // com a janela ainda abrindo, o Voltar iria para o app, que fecharia, ou travaria a tela do Android, que ainda não tem foco
        quil.waitFor(20_000, "a prévia com o foco") { shell("dumpsys window").lines().lastOrNull { "mCurrentFocus" in it }.orEmpty().let { "u0 " in it && pkg !in it } }
        SystemClock.sleep(1_000)
        shell("input keyevent KEYCODE_BACK")
        quil.waitFor(10_000, "volta ao app") { "RunnerActivity" in resumed() }
    }

    @Test
    fun tappingTheQuickSettingsTileOpensTheAppWithItsAction() {
        assumeTrue("o Android TV não tem configurações rápidas com blocos de apps", !quil.context.packageManager.hasSystemFeature("android.software.leanback"))
        val app = quil.install("Bloco", listOf("tiles"))
        val s = quil.open(app)
        val slot = s.obj(
            "window.acoes = []; await Quil.app.onLaunch(a => window.acoes.push(a)); " +
                "const t = await Quil.tiles.set({ label: 'Bloco Teste Quil', action: 'acender' }); return t;",
        ).getInt("slot")
        val component = "$pkg/com.santiovox.quilproduction.runtime.QuilTile$slot"
        shell("cmd statusbar add-tile $component")
        try {
            shell("cmd statusbar expand-settings")
            // o painel abre na última página usada, e o bloco novo pode estar em outra: volta à primeira e segue até achar
            val mine = { n: Node -> n.text.contains("Bloco Teste Quil") || n.desc.contains("Bloco Teste Quil") }
            fun turn(next: Boolean) { val m = quil.context.resources.displayMetrics; val y = m.heightPixels / 3; val a = m.widthPixels * 4 / 5; val b = m.widthPixels / 5; shell("input swipe ${if (next) a else b} $y ${if (next) b else a} $y 250"); SystemClock.sleep(900) }
            SystemClock.sleep(1_500)
            if (dump().none(mine)) { repeat(3) { turn(false) }; for (i in 1..4) { if (dump().any(mine)) break; turn(true) } }
            val tile = waitNode("bloco 'Bloco Teste Quil'", pred = mine)
            tap(tile)
            quil.waitFor(15_000, "ação do bloco na página") { s.raw("window.acoes.join()") == "\"acender\"" }
            quil.waitFor(10_000, "app na frente") { "RunnerActivity" in resumed() }
        } finally {
            shell("cmd statusbar collapse")
            shell("cmd statusbar remove-tile $component")
        }
    }

    /** Com controle ou teclado, rolar a tela sem mudar o foco (alavanca, roda do mouse) deixava o contorno do botão que saiu desenhado sobre o título. */
    @Test
    fun theFocusOutlineDoesNotStayOverTheTitleWhenItsButtonScrollsAway() {
        val screen = TestScreen(); val app = quil.install("Contorno")
        quil.context.startActivity(android.content.Intent(quil.context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_ROUTE, "details/${app.id}"))
        screen.see("Abrir"); quil.waitFor(15_000, "o foco no botão Abrir") { if (screen.focused() != "Abrir") screen.pad(android.view.KeyEvent.KEYCODE_DPAD_DOWN); SystemClock.sleep(400); screen.focused() == "Abrir" }
        val title = screen.see("Detalhes").bounds; val button = screen.see("Abrir").bounds
        fun strip(r: Rect): IntArray { SystemClock.sleep(700); val b = quil.instrumentation.uiAutomation.takeScreenshot(); val w = b.width - r.left - 40; val p = IntArray(w * r.height()); val soft = b.copy(android.graphics.Bitmap.Config.ARGB_8888, false); soft.getPixels(p, 0, w, r.left, r.top, w, r.height()); return p }
        val before = strip(title); val ring = Rect(title.left, button.top - 14, title.left + 1, button.bottom + 14); val withRing = strip(ring)
        fun scroller(n: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? = if (n.isScrollable) n else (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let(::scroller) }
        repeat(4) { quil.instrumentation.uiAutomation.fresh().rootInActiveWindow?.let(::scroller)?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD); SystemClock.sleep(500) }
        assertTrue("a tela rolou", screen.find("Abrir")?.bounds?.let { it.isEmpty || it.top < button.top - 60 } != false); capture("contorno-rolado")
        val after = strip(title); val changed = before.indices.count { before[it] != after[it] } * 100.0 / before.size
        Log.i("QuilTeste", "[contorno] título: %.1f%% dos pontos mudaram; o contorno existia antes: ${withRing.toSet().size > 2}".format(changed)); assertTrue("o contorno ficou sobre o título: $changed%", changed < 1)
    }

    @Test
    fun choosingTheQuilInTheAndroidLauncherDialog() {
        assumeTrue("na TV o diálogo só aceita o controle remoto: TvHomeChoiceProbe", !quil.context.packageManager.hasSystemFeature("android.software.leanback"))
        assumeTrue("antes do Android 10 não há o diálogo: o Quil abre a tela «App de início» do Android", android.os.Build.VERSION.SDK_INT >= 29)
        val holders = homeApp()
        Log.i("SystemScreensTest", "launcher antes: $holders")
        assumeTrue("o Quil já é o launcher", pkg != holders)
        val label = quil.context.applicationInfo.loadLabel(quil.context.packageManager).toString()
        val app = quil.install("Tela inicial", listOf("launcher"))
        val s = quil.open(app)
        try {
            s.start("home", "return await Quil.launcher.setAsHome();")
            s.answerConfirm(true)
            // o diálogo do Android (setAsHome só responde depois que ele fecha). Ele se rearranja depois de aparecer: espera
            // a posição do Quil ficar parada, toca no botão de opção da linha do Quil e confere que marcou antes de confirmar.
            var antes: Rect? = null
            var item: Node? = null
            quil.waitFor(15_000, "diálogo parado") {
                item = dump().firstOrNull { it.text == label }
                val parado = item != null && item!!.bounds == antes
                antes = item?.bounds
                if (!parado) SystemClock.sleep(400)
                parado
            }
            capture("launcher-1-dialogo")
            fun radioDoQuil() = dump().filter { it.cls.endsWith("RadioButton") }
                .minByOrNull { kotlin.math.abs(it.bounds.centerY() - item!!.bounds.centerY()) }
            val radio = radioDoQuil()
            Log.i("SystemScreensTest", "diálogo: " + dump().filter { it.text.isNotBlank() || it.cls.endsWith("RadioButton") || it.cls.endsWith("CheckBox") }
                .joinToString(" | ") { "${it.text}/${it.cls.substringAfterLast('.')}/${if (it.checked) "marcado" else ""}/${if (it.enabled) "" else "desabilitado"}/${it.bounds.toShortString()}" })
            assertTrue("a linha do Quil está desabilitada (\"não perguntar de novo\" ligado?)", radio != null && radio.enabled)
            tap(radio!!)
            quil.waitFor(5_000, "Quil marcado no diálogo") { radioDoQuil()?.checked == true }
            capture("launcher-2-escolhido")
            val confirm = waitNode("botão Definir como padrão", 5_000) { n -> n.clickable && n.res == "android:id/button1" }
            tap(confirm)
            SystemClock.sleep(1_000)
            capture("launcher-3-confirmado")
            quil.waitFor(10_000, "o Quil virou o launcher") { homeApp() == pkg }
            // ao aceitar, o próprio Android vai para a tela inicial nova: a HomeActivity do Quil com este app (a tela do
            // app fica atrás e setAsHome só responde quando ela volta à frente)
            quil.waitFor(15_000, "tela inicial do Quil logo depois de aceitar") { "HomeActivity" in resumed() }
            assertEquals(app.id, com.santiovox.quilproduction.runtime.HomeApp.get(quil.context))
            // e o botão Início continua levando a ela
            shell("input keyevent KEYCODE_HOME")
            SystemClock.sleep(1_500)
            quil.waitFor(15_000, "tela inicial do Quil pelo Início") { "HomeActivity" in resumed() }
            capture("launcher-4-inicio")
        } finally {
            if (holders.isNotBlank()) shell("cmd role add-role-holder --user 0 android.app.role.HOME ${holders.lines().first().trim()}")
            shell("cmd role remove-role-holder --user 0 android.app.role.HOME $pkg")
            SystemClock.sleep(1_000)
            shell("input keyevent KEYCODE_HOME")
            SystemClock.sleep(1_500)
        }
    }
}
