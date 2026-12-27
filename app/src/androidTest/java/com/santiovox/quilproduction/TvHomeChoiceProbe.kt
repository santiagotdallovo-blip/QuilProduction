package com.santiovox.quilproduction

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.HomeApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * K17 (só com `-e sonda tv`): o usuário escolhe o Quil no diálogo de tela inicial da TV com o CONTROLE REMOTO. As
 * teclas vêm do PC pelo console do emulador (`adb emu event send EV_KEY:...`), que entram como teclado de hardware — as
 * injetadas pelo `input` eram descartadas por esse diálogo (medido na 4.5.1). O teste espera o papel HOME mudar.
 */
@RunWith(AndroidJUnit4::class)
class TvHomeChoiceProbe {
    private val quil = QuilHarness()
    private val ctx = quil.context
    private var before = ""

    private fun sh(c: String) = ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(c)).use { String(it.readBytes()) }

    @After
    fun tearDown() {
        if (before.isNotBlank()) sh("cmd role add-role-holder --user 0 android.app.role.HOME ${before.lines().first().trim()}")
        quil.cleanUp()
    }

    @Test
    fun userPicksQuilWithTheRemote() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sonda") == "tv")
        before = sh("cmd role get-role-holders --user 0 android.app.role.HOME").trim()
        val app = quil.install("TelaInicialTV", listOf("launcher"))
        val s = quil.open(app)
        s.start("aceita", "return await Quil.launcher.setAsHome();")
        assertTrue(s.answerConfirm(true).contains("tela inicial"))
        val end = SystemClock.elapsedRealtime() + 20_000
        var focus = ""
        while (SystemClock.elapsedRealtime() < end) {
            focus = sh("dumpsys window").lines().firstOrNull { "mCurrentFocus" in it }.orEmpty()
            if ("RequestRoleActivity" in focus || "permissioncontroller" in focus) break
            SystemClock.sleep(300)
        }
        Log.i("TvHomeChoiceProbe", "DIALOGO_PRONTO $focus (antes: $before)")
        // o PC manda as teclas agora; aqui só se espera o papel mudar (até 3 min)
        val until = SystemClock.elapsedRealtime() + 180_000
        var holders = ""
        while (SystemClock.elapsedRealtime() < until) {
            holders = sh("cmd role get-role-holders --user 0 android.app.role.HOME").trim()
            if (ctx.packageName in holders) break
            SystemClock.sleep(500)
        }
        Log.i("TvHomeChoiceProbe", "papel HOME agora: $holders")
        assertTrue("o Quil não virou a tela inicial pela escolha no diálogo: $holders", ctx.packageName in holders)
        val r = s.result("aceita", 60_000) as org.json.JSONObject
        Log.i("TvHomeChoiceProbe", "setAsHome: $r; HomeApp=${HomeApp.get(ctx)}")
        assertEquals(app.id, HomeApp.get(ctx))
        val home = ComponentName(ctx, HomeActivity::class.java)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, ctx.packageManager.getComponentEnabledSetting(home))
        assertTrue(s.js("return await Quil.launcher.clearHome();") as Boolean)
    }
}
