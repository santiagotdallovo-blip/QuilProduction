package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.view.View
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.gecko.GeckoEngine
import org.json.JSONObject
import java.io.File

/** A página aberta de um app, com a ponte dela, seja qual for o motor de navegação. Use só na thread principal. */
interface PageSession {
    val view: View
    val engine: WebEngine
    val canGoBack: Boolean
    fun goBack()
    /** Abre uma página do próprio app ([path] começa com "/"). */
    fun open(path: String)
    /** A escala de fonte do Android mudou. */
    fun textScale(fontScale: Float)
    /** O app continua sem tela: o Android não pode tratar o processo da página como descartável. */
    fun keepAlive()
    fun print(activity: Activity, jobName: String): Boolean
    /** A página pediu tela cheia para um elemento (vídeo) e a pessoa quer sair. */
    fun exitFullscreen()
    /** O texto visível da página, para a leitura em voz alta. */
    suspend fun text(): String?
    /** Roda uma linha do próprio Quil na página; as respostas chegam na thread principal, na ordem dos pedidos. */
    fun script(js: String, done: ((String) -> Unit)? = null)
    suspend fun snapshot(activity: Activity): Bitmap? = ThumbnailCapture.bitmap(activity, view)
    fun destroy()

    companion object {
        /** O que a pessoa marcou ou, sem marca, o texto que se vê na página. */
        const val TEXT = "(getSelection().toString().trim()||(document.body?document.body.innerText:'')).slice(0,2000000)"
        /** O resultado do JavaScript chega como texto JSON ("null" quando não há). */
        internal fun plain(json: String?): String? = json?.let { runCatching { org.json.JSONTokener(it).nextValue() as? String }.getOrNull() }?.takeIf { it.isNotBlank() }
    }
}

/** Motor de navegação. */
enum class WebEngine(val id: String, val label: String) {
    WEBVIEW("webview", "WebView do Android"), GECKO("gecko", "GeckoView (Firefox)");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/**
 * Qual motor cada app usa. A escolha da pessoa vale; sem escolha, o WebView do aparelho, a menos que ele seja antigo demais para a ponte segura: aí
 * o app abre no motor que vem no Quil. Os dados do navegador ficam no motor onde foram gravados ([move] os leva); por isso o automático fica no motor em
 * que o app abriu pela primeira vez ([remember]): sem isso, uma atualização do WebView pela loja trocaria o motor sozinha e o app abriria vazio.
 */
object WebEngines {
    private const val FILE = "motores-web.json"
    private const val AUTO = "auto:"
    private fun file(c: Context) = File(c.filesDir, FILE)
    @Synchronized private fun load(c: Context) = runCatching { JSONObject(file(c).readText()) }.getOrDefault(JSONObject())
    @Synchronized private fun set(c: Context, appId: String, e: WebEngine?, auto: Boolean = false) {
        val o = load(c); if (e == null) o.remove(appId) else o.put(appId, (if (auto) AUTO else "") + e.id)
        val tmp = File(c.filesDir, "$FILE.tmp"); tmp.writeText(o.toString()); check(tmp.renameTo(file(c))) { "não foi possível guardar a escolha do motor" }
    }

    /** O que a pessoa escolheu; null = automático. */
    fun chosen(c: Context, appId: String): WebEngine? = WebEngine.of(load(c).optString(appId))

    /** O motor do app fora do modo offline estrito (que só existe com o WebView). */
    fun usual(c: Context, appId: String): WebEngine {
        val e = WebEngine.of(load(c).optString(appId).removePrefix(AUTO)) ?: if (WebViewFactory.unsupportedReason() == null) WebEngine.WEBVIEW else WebEngine.GECKO
        return if (e == WebEngine.GECKO && GeckoEngine.unavailable(c) != null) WebEngine.WEBVIEW else e
    }

    /** Chamado quando o app vai gravar dados num motor: no automático, é nele que o app continua. */
    fun remember(c: Context, appId: String) { if (!Isolation.strict(c, appId) && load(c).optString(appId).isEmpty()) runCatching { set(c, appId, usual(c, appId), auto = true) } } // disco cheio não impede o app de abrir

    /** O motor em que o app abre agora. */
    fun of(c: Context, appId: String): WebEngine = if (Isolation.strict(c, appId)) WebEngine.WEBVIEW else usual(c, appId)

    /** Por que este app não pode usar o GeckoView neste aparelho; null = pode. */
    fun why(c: Context, appId: String): String? = GeckoEngine.unavailable(c)
        ?: if (Isolation.strict(c, appId)) "Este app roda sem rede num processo separado, que só existe com o WebView. Desligue o isolamento estrito para usar o GeckoView." else null

    /** Troca o motor levando o que o app guardou no navegador. O app precisa estar fechado. Se a mudança dos dados falhar, nada muda. */
    suspend fun move(c: Context, appId: String, to: WebEngine) {
        if (to == WebEngine.GECKO) why(c, appId)?.let { throw BridgeException("unsupported", it) }
        val from = of(c, appId)
        if (from == to) { set(c, appId, to); return }
        WebData.move(c, appId, from, to) { set(c, appId, to) }
    }

    /** [e] null = automático. */
    suspend fun choose(c: Context, appId: String, e: WebEngine?) {
        move(c, appId, e ?: if (WebViewFactory.unsupportedReason() == null) WebEngine.WEBVIEW else WebEngine.GECKO)
        if (e == null) set(c, appId, null)
    }

    /** O motor falhou: volta ao WebView (os dados gravados no outro ficam lá, para quando ele voltar a funcionar). */
    fun fallBack(c: Context, appId: String) = set(c, appId, WebEngine.WEBVIEW)
    fun forget(c: Context, appId: String) = set(c, appId, null)

    /** Cria a página no motor do app. Se o GeckoView não abrir, volta para o WebView e avisa. */
    fun create(context: Context, app: AppEntity, registry: AppRegistry, repo: AppRepository, host: RunnerHost, services: BridgeServices, path: String? = null, transparent: Boolean = false): PageSession {
        remember(context, app.id)
        if (of(context, app.id) == WebEngine.GECKO) try {
            return GeckoEngine.open(context, app, registry, repo, host, services, path)
        } catch (e: Exception) {
            android.util.Log.e("Quil", "GeckoView não abriu", e)
            services.diagnostics?.record(app, "ERROR", "webview", "webview", "O GeckoView não abriu: ${e.message}", code = "gecko_failed", stack = e.stackTraceToString())
            if (WebViewFactory.unsupportedReason() != null) throw e
            fallBack(context, app.id)
            host.notifyBlocked("O GeckoView não abriu neste aparelho. «${app.name}» voltou para o WebView.")
        }
        return WebViewFactory.create(context, app, registry, repo, host, services, path, transparent)
    }
}
