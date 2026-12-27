package com.santiovox.quilproduction

import android.content.Intent
import android.widget.Toast
import com.santiovox.quilproduction.runtime.HomeApp
import com.santiovox.quilproduction.runtime.VirtualHost

/**
 * Tela inicial do Android (launcher) mostrando o app do Quil que o usuário escolheu (Quil.launcher.setAsHome ou a tela
 * Telas iniciais). Fica desligada no manifesto até alguém ser escolhido. Abre a lista do Quil quando: o app foi removido,
 * a escolha é a própria lista do Quil, ou o app falhou ao carregar [HomeApp.MAX_FAILURES] vezes seguidas (recuperação).
 * O usuário nunca fica preso sem tela inicial.
 */
class HomeActivity : RunnerActivity() {
    override val isHome: Boolean = true
    private var current: String? = null

    override fun resolveAppId(intent: Intent?): String? =
        HomeApp.effective(this)?.takeIf { VirtualHost.isValidId(it) }.also { current = it }

    override fun onNoApp() {
        // a lista do Quil é a tela inicial: se um app é a interface do Quil, é ele que aparece
        if (com.santiovox.quilproduction.runtime.Morph.effective(this) != null) startActivity(com.santiovox.quilproduction.runtime.Morph.shell(this)) else openQuil()
        finish()
    }

    override fun onProgress(percent: Int) {
        super.onProgress(percent)
        if (percent >= 100) current?.let { HomeApp.loaded(this, it) }
    }

    override fun onMainFrameError(description: String) {
        super.onMainFrameError(description)
        noteFailure()
    }

    override fun onRenderProcessGone(crashed: Boolean) {
        super.onRenderProcessGone(crashed)
        noteFailure()
    }

    /** Falhas seguidas: o Início passa a abrir a lista do Quil (a escolha fica no histórico para refazer). */
    private fun noteFailure() {
        val id = current ?: return
        if (HomeApp.failed(this, id)) {
            Toast.makeText(
                this,
                "A tela inicial falhou ${HomeApp.MAX_FAILURES} vezes seguidas: o Início vai mostrar a lista do Quil. Escolha de novo em Telas iniciais.",
                Toast.LENGTH_LONG,
            ).show()
            openQuil()
            finish()
        }
    }
}
