package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import java.io.ByteArrayOutputStream

/**
 * Tira uma "foto" da tela do app para o card grande da grade. Usa PixelCopy (a única forma confiável de
 * copiar um WebView acelerado por hardware). A imagem fica só no armazenamento privado do Quil e é apagada
 * junto com o app. Só é pedida para quem escolheu o card grande.
 */
object ThumbnailCapture {
    private const val OUT_WIDTH = 480

    /** Captura em resolução cheia só a área do app (para Quil.screen.capture). null se a janela não permitir. */
    suspend fun bitmap(activity: Activity, target: View): Bitmap? = kotlinx.coroutines.suspendCancellableCoroutine { c ->
        val w = target.width
        val h = target.height
        if (w <= 0 || h <= 0 || !target.isShown) { c.resumeWith(Result.success(null)); return@suspendCancellableCoroutine }
        val loc = IntArray(2)
        target.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(activity.window, rect, bmp, { result ->
                if (c.isActive) c.resumeWith(Result.success(if (result == PixelCopy.SUCCESS) bmp else null))
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            c.resumeWith(Result.success(null))
        }
    }

    fun jpeg(full: Bitmap): ByteArray {
        val small = Bitmap.createScaledBitmap(full, OUT_WIDTH, (OUT_WIDTH.toLong() * full.height / full.width).toInt().coerceIn(1, 2048), true)
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    fun capture(activity: Activity, target: View, onJpeg: (ByteArray) -> Unit) {
        val w = target.width
        val h = target.height
        if (w <= 0 || h <= 0 || !target.isShown) return
        val loc = IntArray(2)
        target.getLocationInWindow(loc)
        val rect = Rect(loc[0], loc[1], loc[0] + w, loc[1] + h)
        val outH = (OUT_WIDTH.toLong() * h / w).toInt().coerceIn(1, 2048)
        val bmp = Bitmap.createBitmap(OUT_WIDTH, outH, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(activity.window, rect, bmp, { result ->
                if (result == PixelCopy.SUCCESS) {
                    val out = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
                    onJpeg(out.toByteArray())
                }
            }, Handler(Looper.getMainLooper()))
        } catch (_: IllegalArgumentException) {
            // janela já sem superfície: sem prévia desta vez
        }
    }
}
