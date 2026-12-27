package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature

/**
 * SharedArrayBuffer e WebAssembly com vários núcleos, só para o app que pede (`threads: true`). O WebView recente aceita uma lista de origens que podem
 * ficar isoladas, e o documento declara a política. COOP/COEP sozinhos não bastam: medido, `crossOriginIsolated` continua falso no WebView.
 *
 * Cada app tem a própria origem, então ligar num não muda os outros. Nunca use "*": o isolamento vale contra ataques de tempo entre origens que dividem
 * o processo da página.
 */
object WebThreads {
    val HEADERS = mapOf("Document-Isolation-Policy" to "isolate-and-credentialless")
    private val origins = LinkedHashSet<String>()

    fun supported(): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) && WebViewFeature.isFeatureSupported(WebViewFeature.CROSS_ORIGIN_ISOLATED_ALLOWLIST)

    /** Na thread principal, antes de carregar a página. */
    @SuppressLint("RequiresFeature") // conferido em supported()
    @Synchronized
    fun apply(origin: String, on: Boolean) {
        if (!(if (on) origins.add(origin) else origins.remove(origin)) || !supported()) return
        runCatching { ProfileStore.getInstance().getOrCreateProfile(Profile.DEFAULT_PROFILE_NAME).setCrossOriginIsolatedAllowlist(HashSet(origins)) }
            .onFailure { android.util.Log.w("Quil", "threads: o WebView recusou a origem", it) }
    }
}
