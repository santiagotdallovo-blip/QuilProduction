package com.santiovox.quilproduction

import android.graphics.Bitmap
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.LiveShader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Papel de parede (4.5.0): recorte, shader recusado com o erro do compilador e o animado na prévia do Android. */
@RunWith(AndroidJUnit4::class)
class WallpaperLiveTest {
    private val quil = QuilHarness()

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = quil.instrumentation.uiAutomation.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    @After
    fun tearDown() {
        LiveShader.clear(quil.context)
        quil.cleanUp()
    }

    @Test
    fun cropBadShaderAndLiveWallpaperPreview() {
        val app = quil.install("Fundo", listOf("wallpaper"))
        val s = quil.open(app)
        // imagem 400×200 gerada na página
        val r = s.obj(
            "const cv = document.createElement('canvas'); cv.width = 400; cv.height = 200; const g = cv.getContext('2d'); " +
                "g.fillStyle = '#c03'; g.fillRect(0, 0, 200, 200); g.fillStyle = '#03c'; g.fillRect(200, 0, 200, 200); " +
                "const img = await new Promise(ok => cv.toBlob(ok, 'image/png')); " +
                "await Quil.wallpaper.set(img, { target: 'home', crop: { x: 200, y: 0, width: 200, height: 200 } }); " +
                "let fora = null; try { await Quil.wallpaper.set(img, { crop: { x: 300, y: 0, width: 200, height: 200 } }); } catch (e) { fora = e.code; } " +
                "let ruim = null; try { await Quil.wallpaper.live.set({ shader: 'void mainImage(out vec4 c, in vec2 p) { c = vec4(naoExiste, 1.0); }' }); } " +
                "catch (e) { ruim = e.code + '|' + e.message; } return { fora, ruim, st: await Quil.wallpaper.live.status() };",
            60_000,
        )
        // medição: trocar o papel de parede (cores novas) recria a tela do app? (cores dinâmicas do Android 12+)
        s.js(
            "window.marcaFundo = 'viva'; const cv = document.createElement('canvas'); cv.width = 64; cv.height = 64; const g = cv.getContext('2d'); " +
                "g.fillStyle = 'hsl(' + Math.floor(Math.random() * 360) + ',90%,45%)'; g.fillRect(0, 0, 64, 64); " +
                "await Quil.wallpaper.set(await new Promise(ok => cv.toBlob(ok, 'image/png'))); return 1;",
            60_000,
        )
        Thread.sleep(6_000)
        val survived = runCatching { s.raw("window.marcaFundo") }.getOrElse { "erro: $it" }
        android.util.Log.i("WallpaperLiveTest", "página depois de trocar o papel de parede: $survived")
        assertEquals("a página do app foi recriada ao trocar o papel de parede", "\"viva\"", survived)
        assertEquals("bad_args", r.getString("fora"))
        assertTrue(r.getString("ruim"), r.getString("ruim").startsWith("bad_shader|") && "naoExiste" in r.getString("ruim"))
        if (!r.getJSONObject("st").getBoolean("supported")) return // aparelho sem papel de parede animado

        // shader válido: confirmação no Quil e a prévia do Android desenhando com o motor do Quil
        s.start("vivo", "return await Quil.wallpaper.live.set({ fps: 20, shader: " +
            "'void mainImage(out vec4 c, in vec2 p) { vec2 uv = p / iResolution.xy; c = vec4(uv.x, 0.2, uv.y, 1.0); }' });")
        val text = try {
            s.answerConfirm(true, 30_000)
        } catch (e: AssertionError) {
            throw AssertionError("sem confirmação; resultado: " + runCatching { s.result("vivo", 2_000) }.fold({ it.toString() }, { it.toString() }))
        }
        assertTrue(text, "papel de parede animado" in text)
        val res = s.result("vivo", 30_000) as org.json.JSONObject
        assertEquals(false, res.getBoolean("active"))
        val saved = LiveShader.current(quil.context)!!
        assertEquals(app.id, saved.getString("appId"))
        assertEquals(20, saved.getInt("fps"))
        Thread.sleep(4_000) // a prévia do Android liga o motor do Quil
        val shot = quil.instrumentation.uiAutomation.takeScreenshot()
        assertTrue("sem captura", shot != null)
        File(quil.context.getExternalFilesDir(null), "papel-animado-previa.png").outputStream().use { shot!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // o gradiente do shader: canto inferior esquerdo escuro em vermelho, superior direito vermelho+azul
        val bottomLeft = shot!!.getPixel(shot.width / 10, shot.height * 9 / 10)
        val topRight = shot.getPixel(shot.width * 9 / 10, shot.height / 5)
        android.util.Log.i("WallpaperLiveTest", "pixels: %08x %08x".format(bottomLeft, topRight))
        assertTrue("a prévia não mostra o shader: %08x %08x".format(bottomLeft, topRight),
            android.graphics.Color.red(topRight) > android.graphics.Color.red(bottomLeft) + 80)
        shell("input keyevent KEYCODE_BACK")
    }
}
