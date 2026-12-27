package com.santiovox.quilproduction.debug

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.santiovox.quilproduction.runtime.AccessibilityLock
import com.santiovox.quilproduction.runtime.ScreenLock

/**
 * Só no build de depuração (K15): bloqueia pela mesma função que `Quil.lockscreen.lock` usa, fora da instrumentação
 * (a instrumentação mata o processo no fim e o Android marca o serviço de acessibilidade como "caído").
 * `am start -n ...debug/...debug.LockProbeActivity --es metodo accessibility|deviceAdmin`
 */
class LockProbeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val method = intent.getStringExtra("metodo") ?: "accessibility"
        if (method == "off") { // limpeza depois da medição: desliga os dois acessos pelo próprio app
            ScreenLock.deactivate(this)
            AccessibilityLock.turnOff()
            Log.i("LockProbe", "acessos desligados")
            finish(); return
        }
        val h = Handler(Looper.getMainLooper())
        val start = SystemClock.elapsedRealtime()
        fun attempt() {
            if (method == "accessibility" && !AccessibilityLock.active(this) && SystemClock.elapsedRealtime() - start < 15_000) {
                h.postDelayed({ attempt() }, 200); return
            }
            val ok = if (method == "accessibility") AccessibilityLock.lock() else { ScreenLock.lockNow(this); true }
            Log.i("LockProbe", "método=$method bloqueou=$ok ativo=${AccessibilityLock.active(this)}")
            finish()
        }
        attempt()
    }
}
