package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Context
import com.santiovox.quilproduction.ui.Licenses
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Aviso exigido pelo Google, mostrado uma vez antes da primeira sessão de RA; recusar cancela. */
object ArNotice {
    private fun prefs(c: Context) = c.getSharedPreferences("quil_avisos", Context.MODE_PRIVATE)
    fun accepted(c: Context) = prefs(c).getBoolean("arcore_aceito", false)

    fun show(activity: Activity, done: (Boolean) -> Unit): android.app.AlertDialog = android.app.AlertDialog.Builder(activity)
        .setTitle("Realidade aumentada")
        .setMessage(listOf(Licenses.ARCORE_NOTICE, "", Licenses.ARCORE_NOTICE_PT, "", Licenses.ARCORE_PLAY_URL, Licenses.GOOGLE_PRIVACY_URL).joinToString(System.lineSeparator()))
        .setCancelable(false)
        .apply { val guide = com.santiovox.quilproduction.window.GuideGesture.over(activity); setOnKeyListener { _, _, e -> guide?.onKey(e) == true } }
        .setPositiveButton("Continuar") { _, _ -> prefs(activity).edit().putBoolean("arcore_aceito", true).apply(); done(true) }
        .setNegativeButton("Cancelar") { _, _ -> done(false) }
        .show().also { d ->
            // é um app que faz este aviso aparecer: o toque que já estava a caminho não aceita nada, e o controle começa no "Cancelar"
            val yes = d.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
            yes.isEnabled = false
            yes.postOnAnimation { yes.postDelayed({ yes.isEnabled = true }, 700) }
        }

    suspend fun ask(activity: Activity): Boolean = accepted(activity) || suspendCancellableCoroutine { k ->
        val d = show(activity) { if (k.isActive) k.resume(it) }
        k.invokeOnCancellation { activity.runOnUiThread { runCatching { d.dismiss() } } }
    }
}
