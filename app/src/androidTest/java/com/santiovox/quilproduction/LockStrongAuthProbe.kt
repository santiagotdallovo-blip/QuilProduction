package com.santiovox.quilproduction

import android.app.KeyguardManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Sonda de medição (K15), não faz parte da bateria: só roda com `-e sonda bloqueio`. Bloqueia de verdade pelo
 * administrador do aparelho (Quil.lockscreen.lock) num emulador com PIN e digital; depois o teste do PC confere o
 * estado (`dumpsys trust`) e toca a digital pelo console do emulador. A tela fica bloqueada no fim.
 */
@RunWith(AndroidJUnit4::class)
class LockStrongAuthProbe {
    private val quil = QuilHarness()

    private fun shell(cmd: String): String = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(cmd)
        .let { pfd -> android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText() }

    @Test
    fun lockThroughTheDeviceAdmin() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sonda") == "bloqueio")
        val c = quil.context
        val method = InstrumentationRegistry.getArguments().getString("metodo") ?: "deviceAdmin"
        if (method == "accessibility") {
            shell("settings put secure enabled_accessibility_services ${c.packageName}/com.santiovox.quilproduction.runtime.QuilAccessibilityService")
            shell("settings put secure accessibility_enabled 1")
            val end = SystemClock.elapsedRealtime() + 10_000
            while (!com.santiovox.quilproduction.runtime.AccessibilityLock.active(c) && SystemClock.elapsedRealtime() < end) SystemClock.sleep(200)
        } else {
            shell("dpm set-active-admin --user current ${c.packageName}/com.santiovox.quilproduction.runtime.QuilDeviceAdmin")
        }
        val app = quil.install("Bloqueio", listOf("lockscreen.lock"))
        val s = quil.open(app)
        val r = s.obj("const a = await Quil.lockscreen.lockDetailed({ method: '$method' }); return { a };")
        SystemClock.sleep(3_000)
        Log.i("LockStrongAuthProbe", "bloqueio pelo Quil: $r; keyguard=${c.getSystemService(KeyguardManager::class.java).isKeyguardLocked}")
        // de propósito sem cleanUp: a medição continua no PC com a tela bloqueada
    }
}
