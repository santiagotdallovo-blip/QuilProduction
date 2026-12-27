package com.santiovox.quilproduction.runtime

import android.app.Presentation
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * Uma janela do próprio Quil numa tela virtual PARTICULAR: ninguém a vê (nem outros apps), mas para o Chromium a
 * página continua visível. Sem isto, uma página sem janela é congelada uns 5 minutos depois (medido: temporizadores,
 * mensagens e o Linux interno param até o app ser reaberto). Não exige permissão do Android.
 *
 * Use só na thread principal.
 */
class OffscreenWindow private constructor(
    /** Contexto desta janela: a página usa enquanto estiver aqui. */
    val context: Context,
    private val reader: ImageReader,
    private val display: VirtualDisplay,
    private val presentation: Presentation,
    private val holder: FrameLayout,
) {
    /** Tira a página da janela e libera a tela virtual. */
    fun release() {
        holder.removeAllViews()
        runCatching { presentation.dismiss() }
        runCatching { display.release() }
        runCatching { reader.close() }
    }

    companion object {
        /**
         * Põe [view] numa janela fora da tela, com o tamanho (em dp) que ela tinha; metade dos pixels, para gastar
         * menos memória. Devolve null se o aparelho não permitir (a página então fica sem janela).
         */
        fun show(appContext: Context, view: View): OffscreenWindow? {
            val metrics = appContext.resources.displayMetrics
            val width = (view.width.takeIf { it > 0 } ?: metrics.widthPixels) / 2
            val height = (view.height.takeIf { it > 0 } ?: metrics.heightPixels) / 2
            val reader = ImageReader.newInstance(width.coerceAtLeast(64), height.coerceAtLeast(64), PixelFormat.RGBA_8888, 2)
            // os quadros são descartados: sem ninguém consumindo, o desenho da página travaria na fila cheia
            reader.setOnImageAvailableListener({ it.acquireLatestImage()?.close() }, Handler(Looper.getMainLooper()))
            var display: VirtualDisplay? = null
            return try {
                val manager = appContext.getSystemService(DisplayManager::class.java)
                val created = manager.createVirtualDisplay(
                    "Quil sem tela", reader.width, reader.height, (metrics.densityDpi / 2).coerceAtLeast(80), reader.surface, 0,
                ) ?: error("sem tela virtual")
                display = created
                val presentation = Presentation(appContext, created.display)
                val holder = FrameLayout(presentation.context)
                presentation.setContentView(holder)
                presentation.show()
                holder.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                OffscreenWindow(presentation.context, reader, created, presentation, holder)
            } catch (e: Exception) {
                (view.parent as? ViewGroup)?.removeView(view)
                display?.release()
                reader.close()
                null
            }
        }
    }
}
