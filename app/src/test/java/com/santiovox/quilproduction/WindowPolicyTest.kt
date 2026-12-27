package com.santiovox.quilproduction

import com.santiovox.quilproduction.window.WindowPolicy
import com.santiovox.quilproduction.window.WindowPolicy.UserDisplay
import com.santiovox.quilproduction.window.WindowPolicy.UserZoom
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** V5 itens 15 e 22: quem manda na tela cheia e no zoom (o usuário vence o app) e de onde vem cada decisão. */
class WindowPolicyTest {
    private fun d(declared: String = "", user: UserDisplay = UserDisplay.FOLLOW, app: Boolean? = null, exited: Boolean = false) =
        WindowPolicy.display(declared, user, app, exited)

    @Test
    fun appsOpenFullscreenUnlessTheyDeclareTheStandardWindowOrTheUserPrefersTheBars() {
        assertEquals(true to "default", d().let { it.on to it.source })
        assertEquals(false to "manifest", d("standard").let { it.on to it.source })
        val bars = WindowPolicy.display("", UserDisplay.FOLLOW, null, false, byDefault = false)
        assertEquals(false to "default", bars.on to bars.source)
        assertTrue("a escolha geral não passa por cima do que o app declara", WindowPolicy.display("immersive", UserDisplay.FOLLOW, null, false, byDefault = false).on)
        assertEquals("page", WindowPolicy.declaredZoom("", legacy = true)); assertEquals("fixed", WindowPolicy.declaredZoom("fixed", legacy = true)); assertEquals("", WindowPolicy.declaredZoom("", legacy = false))
    }

    @Test
    fun theManifestOpensFullscreenAndTheAppMayChangeItLater() {
        assertEquals(true to "manifest", d("immersive").let { it.on to it.source })
        assertEquals("o app pode sair da tela cheia que ele mesmo declarou", false to "app", d("immersive", app = false).let { it.on to it.source })
        assertEquals(true to "app", d("standard", app = true).let { it.on to it.source })
    }

    @Test
    fun theUserAlwaysWinsOverTheAppAndTheManifest() {
        assertEquals(false to "user", d("immersive", UserDisplay.NEVER, app = true).let { it.on to it.source })
        assertEquals(true to "user", d("standard", UserDisplay.ALWAYS, app = false).let { it.on to it.source })
        assertEquals("Seguir o app = o app decide", true to "app", d("", UserDisplay.FOLLOW, app = true).let { it.on to it.source })
    }

    @Test
    fun theExitButtonBeatsEverythingIncludingTheUsersAlways() {
        for (user in UserDisplay.entries) for (app in listOf(null, true, false)) for (decl in listOf("", "standard", "immersive")) {
            val r = d(decl, user, app, exited = true)
            assertFalse("saída vale mais que tudo ($decl/$user/$app)", r.on)
            assertEquals("user", r.source)
        }
    }

    @Test
    fun pageZoomIsOffByDefaultAndTheUserDecidesIt() {
        assertEquals(false to "default", WindowPolicy.zoom("", UserZoom.FOLLOW).let { it.on to it.source })
        assertEquals(false to "default", WindowPolicy.zoom("fixed", UserZoom.FOLLOW).let { it.on to it.source })
        assertEquals(true to "manifest", WindowPolicy.zoom("page", UserZoom.FOLLOW).let { it.on to it.source })
        assertEquals("acessibilidade: o usuário libera mesmo que o app não peça", true to "user", WindowPolicy.zoom("fixed", UserZoom.PAGE).let { it.on to it.source })
        assertEquals("o usuário também pode fixar a escala", false to "user", WindowPolicy.zoom("page", UserZoom.FIXED).let { it.on to it.source })
    }

    @Test
    fun manifestValuesAreRecognisedIgnoringCaseAndSpaces() {
        assertEquals("immersive", WindowPolicy.parseDisplay(" Immersive "))
        assertEquals("standard", WindowPolicy.parseDisplay("STANDARD"))
        assertNull(WindowPolicy.parseDisplay("fullscreen"))
        assertNull(WindowPolicy.parseDisplay(""))
        assertEquals("fixed", WindowPolicy.parseZoom("Fixed"))
        assertEquals("page", WindowPolicy.parseZoom("page "))
        assertNull(WindowPolicy.parseZoom("free"))
    }

    @Test
    fun userChoicesSurviveTheirOwnIdsAndUnknownValuesFollowTheApp() {
        for (o in UserDisplay.entries) assertEquals(o, UserDisplay.of(o.id))
        for (o in UserZoom.entries) assertEquals(o, UserZoom.of(o.id))
        assertEquals(UserDisplay.FOLLOW, UserDisplay.of("qualquer coisa"))
        assertEquals(UserDisplay.FOLLOW, UserDisplay.of(null))
        assertEquals(UserZoom.FOLLOW, UserZoom.of("x"))
    }

    @Test
    fun theSystemTextScaleBecomesAPercentageWithinSaneLimits() {
        assertEquals(100, WindowPolicy.textZoomPercent(1f))
        assertEquals(130, WindowPolicy.textZoomPercent(1.3f))
        assertEquals(200, WindowPolicy.textZoomPercent(2f))
        assertEquals("limites: nunca abaixo de 50% nem acima de 300%", 50, WindowPolicy.textZoomPercent(0.1f))
        assertEquals(300, WindowPolicy.textZoomPercent(9f))
        assertTrue(WindowPolicy.textZoomPercent(1.15f) in 114..116)
    }

    @Test
    fun exitIconFollowsTheAppThenTheGeneralChoiceThenFades() {
        val e = WindowPolicy.ExitIcon.entries
        assertEquals(WindowPolicy.ExitIcon.FADE, WindowPolicy.exitIcon(null, null))
        for (g in e) {
            assertEquals(g, WindowPolicy.exitIcon(null, g))
            for (a in e) assertEquals("o app vence o geral", a, WindowPolicy.exitIcon(a, g))
        }
        assertEquals(null, WindowPolicy.ExitIcon.of("")); assertEquals(null, WindowPolicy.ExitIcon.of("lixo"))
    }

    @Test
    fun hiddenIconNeverShowsAndTheFadingOneStaysForTouchExploration() {
        for (recent in listOf(true, false)) for (talkback in listOf(true, false)) {
            assertEquals(true, WindowPolicy.exitIconVisible(WindowPolicy.ExitIcon.SHOW, recent, talkback))
            assertEquals(false, WindowPolicy.exitIconVisible(WindowPolicy.ExitIcon.HIDE, recent, talkback))
            assertEquals(recent || talkback, WindowPolicy.exitIconVisible(WindowPolicy.ExitIcon.FADE, recent, talkback))
        }
    }
}
