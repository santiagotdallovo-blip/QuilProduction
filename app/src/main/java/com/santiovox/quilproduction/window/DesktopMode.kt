package com.santiovox.quilproduction.window

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.OutcomeReceiver

/**
 * Samsung DeX e janelas do Android (V5 AD-06). Nesses modos cada app abre numa janela com barra de título; aqui o Quil pede a tela inteira. São três
 * caminhos, do mais novo ao mais velho, porque cada versão do DeX obedece a um: o pedido oficial do Android 14+, a abertura sem limites de janela e as
 * marcas da Samsung no manifesto (`com.samsung.android.dex.launchwidth/launchheight` = 0). Nada disso faz efeito fora de um modo de janelas.
 */
object DesktopMode {
    enum class Full(val id: String, val label: String) { CENTRAL("central", "Jogos e o que abrir pela Central"), ALWAYS("sempre", "Todos os apps"), NEVER("nunca", "Nunca") }

    const val EXTRA_FULL = "quil.telaInteira"
    private const val PREFS = "quil-central"

    fun choice(c: Context): Full = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("janelas", null).let { id -> Full.entries.firstOrNull { it.id == id } ?: Full.CENTRAL }
    fun choose(c: Context, v: Full) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("janelas", v.id).apply()

    /** Este app deve ocupar a tela inteira? [central]: foi aberto pela Central (botão Xbox). */
    fun wants(c: Context, game: Boolean, central: Boolean): Boolean = wants(choice(c), game, central)
    internal fun wants(v: Full, game: Boolean, central: Boolean) = when (v) { Full.ALWAYS -> true; Full.NEVER -> false; Full.CENTRAL -> game || central }

    /** O telefone está no DeX? A Samsung publica isto como campo da configuração. */
    fun dex(c: Context): Boolean = runCatching {
        val k = c.resources.configuration; val t = Configuration::class.java
        t.getField("semDesktopModeEnabled").getInt(k) == t.getField("SEM_DESKTOP_MODE_ENABLED").getInt(t)
    }.getOrDefault(false)

    /** A janela deste app divide a tela com outras (DeX, janelas do Android 16, tela dividida). */
    fun windowed(a: Activity) = a.isInMultiWindowMode && !a.isInPictureInPictureMode

    fun options(): Bundle = ActivityOptions.makeBasic().setLaunchBounds(null).toBundle()

    /** Pede a tela inteira (ou devolve a janela). [tell]: null = conseguiu; senão, o que dizer à pessoa. */
    fun fill(a: Activity, on: Boolean = true, tell: (String?) -> Unit = {}) {
        if (on && !windowed(a)) return tell(null)
        if (Build.VERSION.SDK_INT < 34) return tell("Neste Android, use o botão de maximizar da barra da janela.")
        try {
            a.requestFullscreenMode(if (on) Activity.FULLSCREEN_MODE_REQUEST_ENTER else Activity.FULLSCREEN_MODE_REQUEST_EXIT, object : OutcomeReceiver<Void, Throwable> {
                override fun onResult(r: Void?) = tell(null)
                override fun onError(e: Throwable) = tell("O Android não deixou agora. Use o botão de maximizar da barra da janela.")
            })
        } catch (_: RuntimeException) { tell("O Android não deixou agora. Use o botão de maximizar da barra da janela.") }
    }
}
