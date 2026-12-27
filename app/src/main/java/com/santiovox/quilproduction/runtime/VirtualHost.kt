package com.santiovox.quilproduction.runtime

import android.net.Uri
import androidx.core.net.toUri

/**
 * Cada app roda em `https://<id>.invalid/`.
 *
 * - `.invalid` é reservado pela RFC 6761 e nunca resolve em DNS: se uma requisição escapar da nossa
 *   interceptação, ela FALHA em vez de ir parar num servidor real.
 * - Cada app é um domínio registrável diferente (`<id>.invalid`), então `document.cookie` com
 *   `Domain=` não consegue atingir outro app (com um subdomínio de um domínio comum, conseguiria).
 * - https => contexto seguro (crypto.subtle, getUserMedia, Service Worker, etc.).
 */
object VirtualHost {
    const val SUFFIX = ".invalid"
    private val ID_REGEX = Regex("^[a-z][a-z2-7]{15}$")

    fun isValidId(id: String): Boolean = ID_REGEX.matches(id)

    fun host(id: String): String = id + SUFFIX
    fun origin(id: String): String = "https://" + host(id)
    fun url(id: String, path: String = "/"): String = origin(id) + path

    /** A página inicial é "/", menos quando a entrada está numa subpasta: aí os caminhos relativos dela contam a partir da subpasta. */
    fun startPath(entry: String): String =
        if ('/' !in entry) "/" else entry.split('/').filter { it.isNotEmpty() }.joinToString("/", "/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }

    /** Devolve o id do app se [host] for de um app do Quil. */
    fun appIdFromHost(host: String?): String? {
        val h = host?.lowercase() ?: return null
        if (!h.endsWith(SUFFIX)) return null
        return h.removeSuffix(SUFFIX).takeIf { isValidId(it) }
    }

    /** A origem [origin] (ex.: vinda de PermissionRequest) é exatamente a do app [appId]? */
    fun isAppOrigin(appId: String, origin: Uri?): Boolean =
        origin != null && origin.scheme == "https" && origin.host == host(appId) &&
            (origin.port == -1 || origin.port == 443)

    fun isAppOrigin(appId: String, origin: String?): Boolean =
        origin != null && isAppOrigin(appId, origin.toUri())
}
