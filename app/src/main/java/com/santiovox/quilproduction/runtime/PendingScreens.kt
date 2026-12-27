package com.santiovox.quilproduction.runtime

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Bundle

/**
 * Abrir a tela de outro app por um PendingIntent. A partir do Android 14, quem dispara precisa dizer que autoriza a tela a
 * abrir; sem isso o sistema bloqueia sem erro nenhum e o toque da pessoa parece não fazer nada (medido no Android 14:
 * BAL_BLOCK). Só para o que a pessoa acabou de tocar: a autorização empresta ao outro app o direito do Quil de abrir telas.
 */
object PendingScreens {
    fun options(): Bundle? {
        if (Build.VERSION.SDK_INT < 34) return null
        @Suppress("DEPRECATION") // no 36 o valor ganhou outro nome; no 34 e no 35 só existe este
        val mode = if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
        return ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(mode).toBundle()
    }

    /** Falso se o outro app já cancelou o pedido. */
    fun open(c: Context, p: PendingIntent): Boolean = try { p.send(c, 0, null, null, null, null, options()); true } catch (_: PendingIntent.CanceledException) { false }
}
