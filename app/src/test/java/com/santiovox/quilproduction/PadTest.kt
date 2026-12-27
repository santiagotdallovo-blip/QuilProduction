package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.pad.AppKind
import com.santiovox.quilproduction.pad.GyroUse
import com.santiovox.quilproduction.pad.PadButton
import com.santiovox.quilproduction.pad.PadKeys
import com.santiovox.quilproduction.pad.PadKind
import com.santiovox.quilproduction.pad.PadLink
import com.santiovox.quilproduction.pad.PadMode
import com.santiovox.quilproduction.pad.PadPreset
import com.santiovox.quilproduction.pad.PadProfile
import com.santiovox.quilproduction.pad.PadTranslator
import com.santiovox.quilproduction.pad.StickUse
import com.santiovox.quilproduction.ui.consoleRows
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** V5 AD-21: o controle vira teclado e mouse sem tecla presa, tecla repetida nem seta que anda sozinha. */
class PadTest {
    private val log = ArrayList<String>()
    private val t = PadTranslator(object : PadTranslator.Sink {
        override fun key(id: String, down: Boolean, repeat: Int) { log += (if (repeat > 0) "=" else if (down) "+" else "-") + id }
        override fun mouse(button: Int, down: Boolean) { log += (if (down) "+" else "-") + "m$button" }
        override fun wheel(steps: Float) { log += "w$steps" }
    })
    private fun took(): List<String> = log.toList().also { log.clear() }
    private fun axes(lx: Float = 0f, ly: Float = 0f, rx: Float = 0f, ry: Float = 0f, hx: Float = 0f, hy: Float = 0f, lt: Float = 0f, rt: Float = 0f) = t.axes(lx, ly, rx, ry, hx, hy, lt, rt)

    @Test
    fun twoSourcesOfTheSameKeyReleaseItOnce() {
        t.use(PadProfile(), AppKind.GAME)
        t.button(PadButton.RIGHT, true); axes(lx = 1f); assertEquals(listOf("+ArrowRight"), took())
        t.button(PadButton.RIGHT, false); assertEquals("a alavanca ainda segura", emptyList<String>(), took()); axes(); assertEquals(listOf("-ArrowRight"), took())
        // o gatilho chega como eixo e como botão em muitos controles
        axes(rt = 1f); t.button(PadButton.R2, true); assertEquals(listOf("+m0"), took()); axes(); t.button(PadButton.R2, false); assertEquals(listOf("-m0"), took())
        t.button(PadButton.A, true); t.button(PadButton.A, true, 1); t.button(PadButton.A, false); assertEquals(listOf("+Space", "=Space", "-Space"), took())
        t.button(PadButton.R3, true); t.button(PadButton.R3, false); assertEquals("botão sem função", emptyList<String>(), took())
    }

    @Test
    fun theStickHasASlackCenterAndDoesNotFlicker() {
        t.use(PadProfile(), AppKind.GAME)
        axes(lx = 0.1f); assertEquals(emptyList<String>(), took()); assertEquals(0f to 0f, t.shaped(0.1f, 0.1f)); assertEquals(1f, t.shaped(1f, 0f).first, 0.001f)
        axes(lx = 0.7f); axes(lx = 0.5f); axes(lx = 0.7f); assertEquals("balançar perto do limite não solta", listOf("+ArrowRight"), took()); axes(lx = -1f); assertEquals(setOf("-ArrowRight", "+ArrowLeft"), took().toSet())
        axes(rx = 1f); assertTrue(t.moving); val s = t.step(16); assertTrue(s.dx > 0 && s.dy == 0f); axes(rx = 0.4f); assertTrue("perto do centro é bem mais lento", t.step(16).dx < s.dx / 3); axes(rx = 0.1f); assertEquals(0f, t.step(16).dx, 0f); assertFalse(t.moving)
        axes(rx = 1f); assertEquals("um quadro perdido não faz a seta pular", t.step(64).dx, t.step(5_000).dx, 0f)
    }

    @Test
    fun unpluggingOrChangingTheProfileReleasesEverything() {
        t.use(PadProfile(), AppKind.GAME); t.button(PadButton.A, true); axes(lx = 1f, rt = 1f); took(); t.release(); assertEquals(setOf("-Space", "-ArrowRight", "-m0"), took().toSet()); assertTrue(t.pressed.isEmpty())
        t.button(PadButton.A, false); assertEquals("soltar depois não repete", emptyList<String>(), took())
        t.button(PadButton.A, true); took(); t.use(PadProfile(keys = mapOf(PadButton.A to "KeyJ")), AppKind.GAME); assertEquals(listOf("-Space"), took()); t.button(PadButton.A, true); assertEquals(listOf("+KeyJ"), took())
    }

    @Test
    fun okClicksWhenTheArrowIsVisibleAndPressesEnterOtherwise() {
        var arrow = false; t.pointing = { arrow }; t.use(PadProfile(), AppKind.APP)
        t.button(PadButton.A, true); arrow = true; t.button(PadButton.A, false); assertEquals("quem apertou Enter solta Enter", listOf("+Enter", "-Enter"), took())
        t.button(PadButton.A, true); t.button(PadButton.A, false); assertEquals(listOf("+m0", "-m0"), took())
    }

    @Test
    fun theGyroscopeOnlyAimsWhenAsked() {
        t.use(PadProfile(gyro = GyroUse.HOLD), AppKind.GAME); t.gyro(1f, 0f, 0.1f); assertEquals(0f, t.step(16).dx, 0f)
        axes(lt = 1f); t.gyro(1f, 0f, 0.1f); assertTrue(t.step(16).dx > 0); assertEquals("o giro não se acumula", 0f, t.step(16).dx, 0f); axes(); assertFalse(t.gyroOn)
        t.use(PadProfile(gyro = GyroUse.ALWAYS), AppKind.GAME); t.gyro(0.01f, 0f, 1f); assertEquals("tremor da mão não conta", 0f, t.step(16).dx, 0f)
        // virar para a direita é sempre para a direita, em qualquer posição da tela
        assertEquals(1f to 0f, PadLink.turned(0f, -1f, 0).let { it.first to it.second + 0f }); assertEquals(1f to 0f, PadLink.turned(-1f, 0f, 1)); assertEquals(1f to 0f, PadLink.turned(0f, 1f, 2)); assertEquals(1f, PadLink.turned(1f, 0f, 3).first, 0f)
    }

    @Test
    fun aProfileSurvivesBeingSavedAndAStrangeFileFallsBack() {
        val p = PadProfile(PadMode.KEYS, PadPreset.WASD, mapOf(PadButton.A to "KeyJ", PadButton.B to ""), StickUse.MOUSE, null, 20, 150, GyroUse.HOLD, true, false, 120, 70, false); assertEquals(p, PadProfile.of(JSONObject(p.json().toString())))
        assertEquals("tirar a função de um botão vale", null, p.key(PadButton.B, AppKind.GAME)); assertEquals("KeyR", p.key(PadButton.X, AppKind.GAME))
        assertEquals(PadProfile(), PadProfile.of(JSONObject("""{"modo":"x","base":"y","zona":900,"velocidade":-1,"tamanho":"grande","giro":3,"teclas":{"A":"rm -rf","Q":"KeyA"}}""")))
        for (x in PadPreset.entries) for ((_, k) in x.keys) assertTrue("$x: $k", PadKeys.known(k)); assertEquals(PadKeys.all.size, PadKeys.all.map { it.scan }.toSet().size); assertEquals(PadKeys.all.size, PadKeys.all.map { it.code }.toSet().size)
        assertEquals(AppKind.PROGRAM, AppKind.of(setOf("abridor", "windows"), true)); assertEquals(AppKind.GAME, AppKind.of(emptySet(), true)); assertEquals(AppKind.APP, AppKind.of(setOf("pyodide"), false))
    }

    @Test
    fun namesFollowTheMaker() {
        assertEquals(PadKind.XBOX, PadKind.of(0x045e, "Controller")); assertEquals(PadKind.PLAYSTATION, PadKind.of(0x054c, "Wireless Controller")); assertEquals(PadKind.NINTENDO, PadKind.of(0x057e, "Pro Controller")); assertEquals(PadKind.GENERIC, PadKind.of(1, "USB Gamepad"))
        assertEquals("Xis", PadKind.PLAYSTATION.name(PadButton.A)); assertEquals("B", PadKind.NINTENDO.name(PadButton.A)); assertEquals("A", PadKind.GENERIC.name(PadButton.A))
    }

    @Test
    fun theConsoleShowsWhatWasPlayedLastFirst() {
        fun app(id: String, at: Long?) = AppEntity(id = id, manifestId = id, name = id, version = "1", description = "", hasManifest = true, hasIcon = false, declaredPermissions = emptySet(), grantedPermissions = emptySet(), sha256 = "", sizeBytes = 0, utf8 = true, installedAt = 0, updatedAt = 0, lastOpenedAt = at)
        val r = consoleRows(listOf(app("a", 5), app("b", 9), app("c", null)), emptyList(), emptyList()); assertEquals(listOf("Continuar", "Apps"), r.map { it.first }); assertEquals(listOf("b", "a"), r[0].second.map { it.id }); assertEquals(3, r[1].second.size)
        assertTrue(consoleRows(emptyList(), emptyList(), emptyList()).isEmpty())
    }
}
