package com.santiovox.quilproduction

import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.AppWidgetHosting
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Widgets reais de outros apps dentro de um app do Quil (4.5.0). A autorização de vincular é dada pelo shell
 * (`appwidget grantbind`, o mesmo de "Sempre permitir" no diálogo do Android) e retirada no fim.
 */
@RunWith(AndroidJUnit4::class)
class AppWidgetsTest {
    private val quil = QuilHarness()
    private val pkg = quil.context.packageName

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @After
    fun tearDown() {
        shell("appwidget revokebind --package $pkg --user 0")
        quil.cleanUp()
    }

    @Test
    fun hostsAWidgetOfAnotherAppOverThePage() {
        shell("appwidget grantbind --package $pkg --user 0")
        val app = quil.install("Widgets", listOf("widgets.host"))
        val s = quil.open(app)
        val r = s.obj(
            "const lista = await Quil.appWidgets.providers(); " +
                "const alvo = lista.find(p => !p.configurable && /searchwidget\\.SearchWidgetProvider/.test(p.provider)) || lista.find(p => !p.configurable); " +
                "if (!alvo) return { semWidget: true }; " +
                "const doQuil = lista.some(p => p.provider.indexOf('$pkg/') === 0); " +
                "const r = await Quil.appWidgets.add(alvo.provider); " +
                "const vaga = document.createElement('div'); vaga.style.cssText = 'position:fixed;left:20px;top:120px;width:300px;height:80px;background:#334'; " +
                "document.body.appendChild(vaga); window.ligacao = Quil.appWidgets.attach(r.widgetId, vaga); " +
                "await new Promise(ok => setTimeout(ok, 1500)); const l = await Quil.appWidgets.list(); " +
                "return { id: r.widgetId, provider: alvo.provider, doQuil, n: l.length, disponivel: l[0].available };",
            60_000,
        )
        assumeTrue("o emulador não tem widget sem configuração", !r.optBoolean("semWidget"))
        assertEquals("o widget do próprio Quil não pode ser oferecido", false, r.getBoolean("doQuil"))
        assertEquals(1, r.getInt("n"))
        assertTrue(r.getBoolean("disponivel"))
        val id = r.getInt("id")
        val awm = AppWidgetManager.getInstance(quil.context)
        assertEquals(r.getString("provider"), awm.getAppWidgetInfo(id)!!.provider.flattenToString())

        // a view nativa está na tela, por cima da página, no tamanho pedido (300×80 px CSS)
        var view: View? = null
        quil.waitFor(10_000, "view do widget") { quil.instrumentation.runOnMainSync { view = AppWidgetHosting.viewFor(id) }; view?.isShown == true }
        val d = quil.context.resources.displayMetrics.density
        var w = 0; var h = 0; var x = 0f
        quil.instrumentation.runOnMainSync { w = view!!.width; h = view!!.height; x = view!!.translationX }
        assertEquals((300 * d).toInt(), w)
        assertEquals((80 * d).toInt(), h)
        assertEquals(20 * d, x, 1f)
        // evidência: captura da tela com o widget
        quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp ->
            val out = File(quil.context.getExternalFilesDir(null), "widget-hospedado.png")
            out.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }

        // mover e esconder pela página; remover desvincula
        s.js("document.querySelector('div[style*=\"300px\"]').style.top = '400px'; window.ligacao.sync(); await new Promise(ok => setTimeout(ok, 800)); return 1;")
        var y = 0f
        quil.instrumentation.runOnMainSync { y = view!!.translationY }
        assertEquals(400 * d, y, 2f)
        assertEquals(true, s.js("return await Quil.appWidgets.remove($id);"))
        assertNull(awm.getAppWidgetInfo(id))
        var after: View? = view
        quil.instrumentation.runOnMainSync { after = AppWidgetHosting.viewFor(id) }
        assertNull(after)
        assertNotNull(view)
    }
}
