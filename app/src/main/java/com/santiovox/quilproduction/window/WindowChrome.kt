package com.santiovox.quilproduction.window

import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Barras do sistema e recorte da câmera de uma janela de app (V5 item 15). A mesma função vale ANTES do primeiro desenho
 * (`RunnerActivity.onCreate`), quando o foco volta (seletor de arquivos, diálogo, outro app) e quando o usuário sai da tela cheia.
 *
 * Em tela cheia: barras escondidas (aparecem por um instante com o gesto de borda) e a JANELA vai até as bordas curtas, inclusive por
 * trás do recorte da câmera (a faixa do recorte fica preta). A PÁGINA não: `RunnerScreen` a afasta do recorte e do teclado com
 * `displayCutoutPadding()`/`imePadding()` (medido: nenhum botão fica embaixo da câmera em nenhuma rotação), então `env(safe-area-inset-*)`
 * vale 0 para a página.
 */
object WindowChrome {
    fun apply(window: Window, view: View, hideBars: Boolean, cutoutIntoShortEdges: Boolean) {
        val controller = WindowCompat.getInsetsController(window, view)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (hideBars) controller.hide(WindowInsetsCompat.Type.systemBars()) else controller.show(WindowInsetsCompat.Type.systemBars())
        if (Build.VERSION.SDK_INT >= 28) {
            val want = if (cutoutIntoShortEdges) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
            if (window.attributes.layoutInDisplayCutoutMode != want) window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = want }
        }
    }
}
