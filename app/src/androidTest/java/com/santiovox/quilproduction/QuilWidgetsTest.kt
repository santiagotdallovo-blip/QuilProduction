package com.santiovox.quilproduction

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.QuilWidgetLarge
import com.santiovox.quilproduction.runtime.QuilWidgetProvider
import com.santiovox.quilproduction.runtime.QuilWidgetSmall
import com.santiovox.quilproduction.runtime.WidgetLook
import com.santiovox.quilproduction.runtime.WidgetStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * V5 M-13: os widgets dos apps, num hospedeiro de widgets de verdade (o mesmo que uma tela inicial usa). O conteúdo passa pelo serviço do Android, é
 * inflado como RemoteViews e os toques saem pelos PendingIntent.
 */
@RunWith(AndroidJUnit4::class)
class QuilWidgetsTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val awm = AppWidgetManager.getInstance(c)
    private lateinit var host: AppWidgetHost
    private val views = HashMap<Int, AppWidgetHostView>()

    private fun sh(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @Before
    fun setUp() {
        sh("appwidget grantbind --package ${c.packageName} --user 0")
        quil.instrumentation.runOnMainSync { host = AppWidgetHost(c, 4120); host.deleteHost(); host.startListening() }
    }

    @After
    fun tearDown() {
        quil.instrumentation.runOnMainSync { host.stopListening(); host.deleteHost() }
        sh("appwidget revokebind --package ${c.packageName} --user 0")
        quil.cleanUp()
    }

    /** Põe um widget do Quil na "tela inicial" e devolve o id dele. */
    private fun place(provider: Class<*>, app: AppEntity?, name: String = "main", w: Int = 320, h: Int = 200): Int {
        val id = host.allocateAppWidgetId()
        val options = android.os.Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, w); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, w)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, h); putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, h)
        }
        assertTrue("o Android não deixou ligar o widget", awm.bindAppWidgetIdIfAllowed(id, ComponentName(c, provider), options))
        if (app != null) WidgetStore.bind(c, id, app.id, name)
        WidgetStore.render(c, id)
        quil.instrumentation.runOnMainSync { views[id] = host.createView(c, id, awm.getAppWidgetInfo(id)) }
        return id
    }

    private fun all(v: View, out: MutableList<View> = ArrayList()): List<View> { out += v; if (v is ViewGroup) for (i in 0 until v.childCount) all(v.getChildAt(i), out); return out }
    /** Só até o widget: a tela em volta pode já estar parada. */
    private fun visible(v: View): Boolean { var x: View? = v; while (x != null && x !is android.appwidget.AppWidgetHostView) { if (x.visibility != View.VISIBLE) return false; x = x.parent as? View }; return true }
    private fun texts(id: Int): List<String> { var r = emptyList<String>(); quil.instrumentation.runOnMainSync { r = all(views[id]!!).filterIsInstance<TextView>().filter { visible(it) }.map { it.text.toString() }.filter { it.isNotEmpty() } }; return r }
    private fun click(id: Int, text: String) = quil.instrumentation.runOnMainSync {
        var v: View? = all(views[id]!!).filterIsInstance<TextView>().first { it.text.toString() == text }
        while (v != null && !v.isClickable) v = v.parent as? View
        v!!.performClick()
    }

    private fun shot(name: String) = quil.instrumentation.uiAutomation.takeScreenshot()?.let { b -> File(c.getExternalFilesDir(null), "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    private fun node(text: String): AccessibilityNodeInfo? {
        val queue = ArrayDeque(quil.instrumentation.uiAutomation.fresh().windows.mapNotNull { it.root }.ifEmpty { listOfNotNull(quil.instrumentation.uiAutomation.fresh().rootInActiveWindow) })
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.text?.contains(text) == true || n.contentDescription?.contains(text) == true) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue += it }
        }
        return null
    }

    private val counter = """
        await Quil.scheduler.set('somar', { inMs: 24 * 3600e3, repeat: 24 * 3600e3, script: { code: `
          const antes = (input.previous && input.previous.copos) || 0;
          const copos = input.action === 'mais' ? antes + 1 : 0;
          return { copos, widget: { id: 'agua', title: 'Água', value: String(copos), unit: 'copos', buttons: [{ id: 'mais', label: '+1 copo', run: 'somar' }] } };` } });
        await Quil.widgets.update({ id: 'agua', title: 'Água', value: '0', unit: 'copos', buttons: [{ id: 'mais', label: '+1 copo', run: 'somar' }] });
    """

    @Test
    fun oneAppPublishesSeveralWidgetsAndEachCopyShowsItsOwn() {
        val app = quil.install("Placar", listOf("widgets", "schedule"))
        val s = quil.open(app)
        val sales = place(QuilWidgetLarge::class.java, app, "vendas", h = 320)
        val clock = place(QuilWidgetSmall::class.java, app, "relogio", w = 150, h = 110)
        val art = place(QuilWidgetProvider::class.java, app, "arte")
        assertTrue("sem conteúdo o widget explica", texts(sales).any { it.contains("Abra o app") })

        val n = s.obj(
            "const a = await Quil.widgets.update({id: 'vendas', icon: '💰', title: 'Hoje', value: '1.250', unit: 'R$', trailing: '+8%', chart: [3,5,4,8,9], accent: '#3ddc97', " +
                "items: [{id: 'ver:1', title: 'Ana', subtitle: '2 itens', trailing: 'R$ 80', on: true}, 'Bruno'], buttons: [{id: 'nova', label: 'Nova venda'}]}); " +
                "await Quil.widgets.update({id: 'relogio', clock: 'HH:mm', text: 'Bom dia', background: '#101820'}); " +
                "const cv = document.createElement('canvas'); cv.width = 200; cv.height = 100; const x = cv.getContext('2d'); x.fillStyle = '#ff0000'; x.fillRect(0,0,200,100); " +
                "await Quil.widgets.update({id: 'arte', image: cv, grid: {columns: 2, rows: 1, actions: ['anterior', 'proxima']}}); " +
                "const i = await Quil.widgets.info(); return {na: a.widgets, publicados: i.published, na_tela: i.placed.map(p => p.id).sort().join()}",
        )
        assertEquals(1, n.getInt("na"))
        assertEquals("arte,relogio,vendas", n.getString("na_tela"))
        assertEquals(3, n.getJSONArray("publicados").length())
        quil.waitFor(10_000, "conteúdo no widget: ${texts(sales)}") { "1.250" in texts(sales) }
        val t = texts(sales)
        for (x in listOf("Hoje", "R$", "+8%", "Ana", "2 itens", "R$ 80", "Bruno", "Nova venda")) assertTrue("falta «$x» em $t", x in t)
        // o visual escolhido pela pessoa vence o do app, só naquela cópia
        WidgetStore.setLook(c, sales, WidgetLook(scale = 150)); WidgetStore.render(c, sales)
        SystemClock.sleep(500)

        // tudo na tela, para a captura
        val a = quil.instrumentation.startActivitySync(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val d = c.resources.displayMetrics.density
        quil.instrumentation.runOnMainSync {
            val box = FrameLayout(a).apply { setBackgroundColor(0xFF2B4C7E.toInt()) }
            listOf(Triple(sales, 24, 60 to (340 to 330)), Triple(clock, 24, 410 to (170 to 126)), Triple(art, 24, 550 to (340 to 180))).forEach { (id, x, p) ->
                box.addView(views[id], FrameLayout.LayoutParams((p.second.first * d).toInt(), (p.second.second * d).toInt()).apply { leftMargin = (x * d).toInt(); topMargin = (p.first * d).toInt() })
            }
            a.addContentView(box, ViewGroup.LayoutParams(-1, -1))
        }
        SystemClock.sleep(800); shot("widgets-na-tela")
        // só aqui: no Android 9 o relógio do sistema não escreve a hora enquanto o widget não está à vista
        quil.waitFor(5_000, "relógio andando sozinho: ${texts(clock)}") { texts(clock).any { Regex("\\d\\d:\\d\\d").matches(it) } && "Bom dia" in texts(clock) }
        var px = 0
        quil.instrumentation.runOnMainSync { val v = views[art]!!; val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); px = b.getPixel(v.width / 4, v.height / 2) }
        assertEquals("o desenho do app aparece no widget", 0xFFFF0000.toInt(), px)

        // tocar num item abre o app com a ação dele
        click(sales, "Ana")
        quil.waitFor(15_000, "a ação do item chegou ao app: ${s.raw("0")}") { sh("dumpsys activity activities").lineSequence().any { it.contains("ResumedActivity") && it.contains("RunnerActivity") } }

        // apagar um não mexe nos outros; revogar limpa todos
        s.js("await Quil.widgets.clear('relogio'); return 1")
        quil.waitFor(5_000, "relógio apagado") { texts(clock).any { it.contains("Abra o app") } }
        assertTrue("1.250" in texts(sales))
        quil.set(app, QuilPermission.WIDGETS, PermState.DENY)
        quil.waitFor(5_000, "tudo apagado com a permissão: ${texts(sales)}") { "1.250" !in texts(sales) }
    }

    @Test
    fun aButtonRunsTheScriptWithoutOpeningTheApp() {
        val app = quil.install("Agua", listOf("widgets", "schedule"))
        val s = quil.open(app)
        s.js("$counter return 1")
        val id = place(QuilWidgetProvider::class.java, app, "agua")
        s.close()
        quil.waitFor(5_000, "publicado: ${texts(id)}") { "+1 copo" in texts(id) }
        click(id, "+1 copo")
        quil.waitFor(40_000, "o botão somou com o app fechado: ${texts(id)}") { "1" in texts(id) }
        click(id, "+1 copo")
        quil.waitFor(40_000, "somou de novo: ${texts(id)}") { "2" in texts(id) }
        assertTrue("nenhuma tela do app abriu", sh("dumpsys activity activities").lineSequence().none { it.contains("ResumedActivity") && it.contains("RunnerActivity") })
        // sem a permissão de agendar o botão não faz nada
        quil.set(app, QuilPermission.SCHEDULE, PermState.DENY)
        click(id, "+1 copo"); SystemClock.sleep(4_000)
        assertTrue("2" in texts(id))
    }

    @Test
    fun theConfigurationScreenChoosesWhatTheWidgetShows() {
        val app = quil.install("Tarefas", listOf("widgets"))
        quil.open(app).js("await Quil.widgets.update({id: 'hoje', title: 'Tarefas de hoje', lines: ['Comprar pão']}); return 1")
        val id = place(QuilWidgetProvider::class.java, null)
        quil.waitFor(5_000, "convite para escolher: ${texts(id)}") { texts(id).any { it.contains("escolher") } }
        c.startActivity(WidgetConfigActivity.intent(c, id))
        quil.waitFor(15_000, "o conteúdo do app aparece para escolher") { node("Tarefas") != null }
        SystemClock.sleep(800); shot("widget-configurar")
        // um id que não é do Quil é recusado: a tela fecha sozinha
        assertNotNull(node("Tarefas")); assertNotNull("o título desta tela", node("Widget do Quil"))
        sh("input keyevent KEYCODE_BACK")
        fun front() = sh("dumpsys activity activities").lineSequence().any { it.contains("ResumedActivity") && it.contains("WidgetConfigActivity") }
        quil.waitFor(15_000, "a tela anterior fecha") { !front() }
        c.startActivity(WidgetConfigActivity.intent(c, 999_999))
        SystemClock.sleep(1_500) // tempo para ela aparecer, se fosse aparecer
        quil.waitFor(15_000, "widget alheio recusado") { !front() }; assertTrue("a escolha não aparece para um widget alheio", node("Widget do Quil") == null) // o nome do app pode estar na tela: ele continua aberto atrás
    }
}
