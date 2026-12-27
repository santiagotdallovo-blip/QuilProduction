package com.santiovox.quilproduction.accounts

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Padrão do AppAuth: esta tela (singleTask, transparente) abre a autorização numa Custom Tab acima dela; quando o
 * navegador devolve o código em [OAuthRedirectActivity], ela é trazida de volta com CLEAR_TOP (o que fecha a aba),
 * entrega o retorno ao [OAuthGateway] e some.
 */
class OAuthFlowActivity : Activity() {
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        launched = savedInstanceState?.getBoolean("launched") ?: false
        if (!handleReturn(intent) && !launched) {
            val url = intent.getStringExtra(EXTRA_URL)?.let(Uri::parse) ?: return finish()
            launched = true
            try {
                CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, url)
            } catch (_: android.content.ActivityNotFoundException) {
                try { startActivity(Intent(Intent.ACTION_VIEW, url)) } catch (_: Exception) { finish() }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("launched", launched)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleReturn(intent)
    }

    private var resumes = 0

    override fun onResume() {
        super.onResume()
        // o primeiro onResume vem logo depois de abrir a aba; um segundo sem retorno = o usuário fechou a aba
        if (launched && ++resumes > 1 && !isFinishing) finish()
    }

    private fun handleReturn(i: Intent?): Boolean {
        val uri = i?.getParcelableExtraCompat(EXTRA_RETURN) ?: return false
        if (OAuthGateway.isPending(uri.getQueryParameter("state"))) CoroutineScope(SupervisorJob() + Dispatchers.Main).launch { OAuthGateway.complete(applicationContext, uri) }
        finish()
        return true
    }

    @Suppress("DEPRECATION")
    private fun Intent.getParcelableExtraCompat(name: String): Uri? = getParcelableExtra(name)

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_RETURN = "retorno"
    }
}

/** Recebe `<pacote>:/oauth2redirect?...` do navegador e devolve para a [OAuthFlowActivity] (que fecha a aba). */
class OAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        // só um login EM ANDAMENTO é entregue; um intent forjado por outro app não fecha a aba do usuário
        if (uri != null && OAuthGateway.isPending(uri.getQueryParameter("state"))) {
            startActivity(Intent(this, OAuthFlowActivity::class.java).putExtra(OAuthFlowActivity.EXTRA_RETURN, uri)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}

/** Executa um PendingIntent do Play services (tela de consentimento do Google) e devolve o resultado. */
class IntentSenderActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        @Suppress("DEPRECATION")
        val pi = intent.getParcelableExtra<android.app.PendingIntent>("pending") ?: return finish()
        try {
            startIntentSenderForResult(pi.intentSender, 1, null, 0, 0, 0, com.santiovox.quilproduction.runtime.PendingScreens.options())
        } catch (_: Exception) {
            setResult(RESULT_CANCELED)
            finish()
        }
    }

    @Deprecated("API antiga, mas é a que recebe o resultado de um IntentSender sem a biblioteca de Activity Result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        setResult(resultCode, data)
        finish()
    }
}
