package com.santiovox.quilproduction.gecko

import android.content.Context
import com.santiovox.quilproduction.runtime.WsConnection
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebRequestError
import java.io.ByteArrayInputStream
import java.io.File

/** A página escondida que lê e grava o que um app guarda no Gecko (assets/porta/porta.js; quem manda é [com.santiovox.quilproduction.runtime.WebData]). */
internal class GeckoStore(
    c: Context, appId: String, config: JSONObject, script: String,
    private val file: (String) -> File?, private val heard: (String?, ByteArray?, (String) -> Unit) -> Unit, private val failed: (String) -> Unit,
) {
    private val number = GeckoGate.number(appId).let { if (it == 0) GeckoGate.next() else it }
    private val session = GeckoSession(GeckoSessionSettings.Builder().userAgentOverride(GeckoSession.getDefaultUserAgent() + " QuilJanela/$number").build())
    private val shim = c.assets.open("gecko/ponte.js").bufferedReader().use { it.readText() }
    private var conn: WsConnection? = null
    private val site = GeckoGate.Site(appId, number, serve = { r ->
        val path = r.url.path.orEmpty()
        val f = if (path.startsWith("/_quil/porta/d/")) file(path.removePrefix("/_quil/porta/d/")) else null
        val none = mapOf("Cache-Control" to "no-store")
        when {
            f != null -> android.webkit.WebResourceResponse("application/octet-stream", null, 200, "OK", none, f.inputStream())
            path == PAGE -> android.webkit.WebResourceResponse("text/html", "utf-8", 200, "OK", none, ByteArrayInputStream("<!doctype html><meta charset=utf-8><script src=\"/_quil/porta/porta.js\"></script>".toByteArray()))
            path == "/_quil/porta/porta.js" -> android.webkit.WebResourceResponse("text/javascript", "utf-8", 200, "OK", none, script.byteInputStream())
            else -> android.webkit.WebResourceResponse("text/plain", "utf-8", 404, "Not Found", none, ByteArrayInputStream(ByteArray(0)))
        }
    }, boot = { "$shim\nwindow.__porta=$config;window.__quilPorta=window.__quilNative;" }, narrow = false, talk = { k, _ -> conn = k; object : GeckoGate.Talk {
        override fun message(text: String?, bytes: ByteArray?) {
            // um erro fora do try da página nunca chegaria como resposta: sem isto a cópia esperaria o tempo todo
            if (text != null && text.startsWith("{\"__quil\":")) { if (text.contains("\"Uncaught ")) failed("Os dados do navegador não puderam ser copiados: ${text.take(300)}"); return }
            heard(text, bytes) { k.sendText(it) }
        }
        override fun closed() = Unit
    } }, internet = { false })

    init {
        GeckoGate.add(site)
        try {
            session.navigationDelegate = object : GeckoSession.NavigationDelegate { override fun onLoadError(s: GeckoSession, uri: String?, e: WebRequestError) = null.also { failed("O GeckoView não abriu a página de cópia (${e.code})") } }
            session.contentDelegate = object : GeckoSession.ContentDelegate { override fun onCrash(s: GeckoSession) = failed("O GeckoView parou durante a cópia dos dados"); override fun onKill(s: GeckoSession) = failed("O GeckoView parou durante a cópia dos dados") }
            session.open(GeckoEngine.runtime(c)); session.setActive(true)
            // sem o cache e sem o Service Worker do app, que responderia no lugar desta página
            session.load(GeckoSession.Loader().uri(GeckoGate.origin(appId) + PAGE).flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE).additionalHeaders(mapOf(GeckoGate.HEADER to GeckoGate.key)).headerFilter(GeckoSession.HEADER_FILTER_UNRESTRICTED_UNSAFE))
        } catch (e: Throwable) { close(); throw e }
    }

    fun close() { GeckoGate.remove(site); conn?.let { Thread { it.close() }.start() }; runCatching { session.close() } }

    private companion object { const val PAGE = "/_quil/porta/pagina" }
}
