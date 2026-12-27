package com.santiovox.quilproduction

import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Quil.display (4.5.0): informações, brilho da janela, recorte, taxa, aviso de rotação e controle (gamepad). */
@RunWith(AndroidJUnit4::class)
class DisplayTest {
    private val quil = QuilHarness()

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @After
    fun tearDown() = quil.cleanUp()

    /** Página sem cor de fundo conta com o branco do navegador; app escuro (com ou sem fundo na raiz) continua escuro. */
    @Test
    fun pageWithoutBackgroundIsReadableAndDarkAppsStayDark() {
        fun corner(body: String): Int {
            val s = quil.open(quil.installHtml("<!doctype html><html lang=pt-BR><head><meta charset=utf-8><meta name=viewport content='width=device-width'>$body</html>", emptySet()))
            Thread.sleep(2_300)
            val shot = quil.instrumentation.uiAutomation.takeScreenshot()!!.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
            val c = shot.getPixel(shot.width / 2, shot.height * 3 / 4); s.close(); return c and 0xffffff
        }
        assertEquals("texto preto sem fundo: branco", 0xffffff, corner("<title>Antigo</title></head><body><h1>Bem-vindo</h1><p>Texto comum.</p></body>"))
        assertEquals("texto claro sem fundo: escuro", 0x0c0e13, corner("<title>Claro</title><style>body{color:#eee}</style></head><body><h1>Oi</h1></body>"))
        assertEquals("a página pintou o que tem texto: a borda não muda", 0x0c0e13, corner("<title>Caixa</title><style>#a{background:#123;color:#fff}</style></head><body><div id=a>Dentro</div></body>"))
        assertEquals("montada por script", 0xffffff, corner("<title>Script</title></head><body><div id=r></div><script>setTimeout(()=>{r.textContent='Depois'},700)</script></body>"))
        assertEquals("cor da própria página", 0x204060, corner("<title>Propria</title><style>body{background:#204060}</style></head><body>x</body>"))
    }

    @Test
    fun displayInfoWindowSettingsChangesAndGamepad() {
        val app = quil.install("Tela", emptyList())
        val s = quil.open(app)
        val r = s.obj(
            "const a = await Quil.display.info(); await Quil.display.brightness(0.8); const b = await Quil.display.info(); " +
                "await Quil.display.brightness(null); const c = await Quil.display.info(); await Quil.display.cutout('shortEdges'); " +
                "const d = await Quil.display.info(); const hz = await Quil.display.refreshRate(60); " +
                "return { w: a.width, h: a.height, dens: a.density, tv: a.tv, toque: a.input.touch, b: b.brightness, c: c.brightness, " +
                "corte: d.cutoutMode, hz: hz.refreshRate, taxas: a.refreshRates.length, gamepadApi: typeof navigator.getGamepads, " +
                "padsNavegador: typeof navigator.getGamepads === 'function' ? Array.from(navigator.getGamepads()).filter(Boolean).length : -1 };",
        )
        Log.i("DisplayTest", "info: $r")
        assertTrue(r.getDouble("w") > 200 && r.getDouble("h") > 300 && r.getDouble("dens") >= 1.0)
        val tvMode = quil.context.getSystemService(android.app.UiModeManager::class.java).currentModeType == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        assertEquals(tvMode, r.getBoolean("tv"))
        assertEquals(0.8, r.getDouble("b"), 0.001)
        assertTrue(r.isNull("c"))
        assertEquals("shortEdges", r.getString("corte"))
        assertTrue(r.getDouble("hz") > 0 && r.getInt("taxas") >= 1)

        // aviso de mudança: girar a tela pelo próprio app (a TV já está em paisagem e não gira)
        if (!tvMode) s.start("giro", "const o = await Quil.display.onChange(i => { window.orientacao = i.orientation; }); await Quil.screen.orientation('landscape'); " +
            "for (let i = 0; i < 60 && window.orientacao !== 'landscape'; i++) await new Promise(ok => setTimeout(ok, 100)); " +
            "await Quil.screen.orientation('auto'); await o.close(); return window.orientacao || 'nenhum';")
        if (!tvMode) assertEquals("landscape", s.result("giro", 20_000))

        // medição: sem o Quil interceptar, a Gamepad API do WebView vê o controle injetado?
        s.js("window.addEventListener('gamepadconnected', () => { window.conectou = true; }); return 1;")
        shell("input gamepad keyevent KEYCODE_BUTTON_A")
        Thread.sleep(1_500)
        val webPads = s.raw("JSON.stringify({ conectou: !!window.conectou, n: Array.from(navigator.getGamepads()).filter(Boolean).length })")
        Log.i("DisplayTest", "Gamepad API do WebView depois do botão injetado: $webPads")

        // controle: botão A injetado como gamepad chega à página
        s.start("pad", "window.botoes = []; window.ctrl = await Quil.display.gamepad((t, d) => { if (t === 'button') window.botoes.push(d.button + ':' + d.pressed); }); return 1;")
        s.result("pad", 10_000)
        shell("input gamepad keyevent KEYCODE_BUTTON_A")
        quil.waitFor(10_000, "botão do controle") { s.raw("window.botoes.length") != "0" }
        val botoes = s.raw("window.botoes.join()")
        Log.i("DisplayTest", "botões: $botoes")
        assertTrue(botoes, "\"a:true,a:false\"" == botoes)
        s.js("await window.ctrl.close(); return 1;")
    }
}
