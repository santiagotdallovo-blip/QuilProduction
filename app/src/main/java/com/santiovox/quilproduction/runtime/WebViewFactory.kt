package com.santiovox.quilproduction.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.window.WindowPolicy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Um WebView + a ponte dele. [destroy] fecha arquivos e canais abertos, cancela chamadas e destrói o WebView. */
class WebSession(val webView: WebView, private val bridge: QuilBridge, private val appId: String, private val handler: AppRequestHandler) : PageSession {
    override val view get() = webView
    override val engine = WebEngine.WEBVIEW
    override val canGoBack get() = webView.canGoBack()
    override fun goBack() = webView.goBack()
    override fun open(path: String) = webView.loadUrl(VirtualHost.url(appId, path))
    override fun textScale(fontScale: Float) { webView.settings.textZoom = WindowPolicy.textZoomPercent(fontScale) }
    override fun script(js: String, done: ((String) -> Unit)?) = webView.evaluateJavascript(js, done?.let { d -> android.webkit.ValueCallback { d(it ?: "null") } })
    override fun keepAlive() = webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
    override fun exitFullscreen() = Unit // o WebView entrega a vista em tela cheia ao [RunnerHost], que a tira
    override suspend fun text(): String? { val d = kotlinx.coroutines.CompletableDeferred<String>(); webView.evaluateJavascript(PageSession.TEXT) { d.complete(it.orEmpty()) }; return PageSession.plain(kotlinx.coroutines.withTimeoutOrNull(4_000) { d.await() }) }
    override fun print(activity: android.app.Activity, jobName: String): Boolean {
        val pm = activity.getSystemService(Context.PRINT_SERVICE) as? android.print.PrintManager ?: return false
        pm.print(jobName, webView.createPrintDocumentAdapter(jobName), android.print.PrintAttributes.Builder().build())
        return true
    }

    override fun destroy() {
        bridge.close()
        ServiceWorkerRouter.unregister(appId, handler)
        webView.stopLoading()
        webView.destroy()
    }
}

/**
 * Service Workers (PWAs, Workbox, Vite PWA): o WebView entrega as requisições de TODOS os Service Workers do processo a
 * um único cliente. Aqui elas vão para o app dono do host `<id>.invalid`. Pedidos para fora do host virtual (internet)
 * dentro de um Service Worker são bloqueados: não há como saber qual app o originou, então não há como aplicar as permissões dele.
 */
object ServiceWorkerRouter {
    private val handlers = java.util.concurrent.ConcurrentHashMap<String, AppRequestHandler>()

    @Volatile
    private var installed = false

    fun register(appId: String, handler: AppRequestHandler) {
        handlers[VirtualHost.host(appId)] = handler
        install()
    }

    /** Remove só o tratador desta sessão: numa recarga, a sessão nova pode registrar antes de a antiga ser destruída. */
    fun unregister(appId: String, handler: AppRequestHandler) {
        handlers.remove(VirtualHost.host(appId), handler)
    }

    @Synchronized
    private fun install() {
        if (installed) return
        installed = true
        try {
            val controller = ServiceWorkerController.getInstance()
            controller.serviceWorkerWebSettings.apply {
                allowContentAccess = false
                allowFileAccess = false
            }
            controller.setServiceWorkerClient(object : ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    val host = request.url.host?.lowercase()
                    val h = host?.let { handlers[it] }
                    if (h != null) return h.handle(request)
                    return WebResourceResponse(
                        "text/plain", "utf-8", 403, "Forbidden",
                        mapOf("Cache-Control" to "no-store"),
                        java.io.ByteArrayInputStream("Quil: rede externa dentro de Service Workers é bloqueada".toByteArray()),
                    )
                }
            })
        } catch (_: Exception) {
            // WebView sem suporte a Service Workers: os apps continuam funcionando sem eles.
        }
    }
}

object WebViewFactory {
    private const val BRIDGE_NAME = "__quilNative"
    internal const val BG = 0xFF0C0E13.toInt()

    internal val PAGE_LEVEL = setOf(
        QuilPermission.NETWORK_INTERNET, QuilPermission.CAMERA, QuilPermission.MICROPHONE,
        QuilPermission.LOCATION, QuilPermission.SENSORS, QuilPermission.CLIPBOARD,
    )

    @Volatile
    private var sdkSource: String? = null

    /** O WebView que o Android usa agora (pacote e versão), ou null se nenhum estiver disponível. */
    fun provider(): android.content.pm.PackageInfo? = runCatching { android.webkit.WebView.getCurrentWebViewPackage() }.getOrNull()

    /**
     * V5 §64: o Quil só roda apps com a ponte segura (WEB_MESSAGE_LISTENER + DOCUMENT_START_SCRIPT). A lista de
     * origens veio no 83, mas a biblioteca do AndroidX só aceita o script inicial na segunda versão dele, do WebView 101 em diante
     * (Features.java do Chromium: "DOCUMENT_START_SCRIPT:1" existe no 101 e não no 100). Sem
     * ela NÃO há plano B com addJavascriptInterface. A mensagem diz qual WebView está instalado e como atualizar.
     */
    fun unsupportedReason(): String? {
        val p = provider()
        val missing = listOf(WebViewFeature.WEB_MESSAGE_LISTENER, WebViewFeature.DOCUMENT_START_SCRIPT).filterNot { WebViewFeature.isFeatureSupported(it) }
        if (p != null && missing.isEmpty()) return if (!fallsAlone(p.versionName)) null else
            "O WebView ${p.versionName?.substringBefore('.')} fecha sozinho em aparelhos com páginas de memória de 16 KB; isso foi corrigido na versão 125. Atualize o “Android System WebView” pela loja de apps. Seus apps e dados continuam no Quil."
        val what = if (p == null) "Este aparelho está sem o WebView, a peça do Android que mostra páginas," else "Este aparelho usa o WebView ${p.versionName?.substringBefore('.')}, antigo demais para abrir os apps com segurança,"
        return "$what e o Quil precisa da versão 101 ou mais nova. Atualize o “Android System WebView” (ou o Chrome) pela loja de apps. Seus apps e dados continuam no Quil."
    }

    /**
     * O Chromium anterior ao 125 derruba o processo inteiro, segundos depois de abrir uma página, em x86_64 com páginas de 16 KB (hoje, só emuladores):
     * https://chromium.googlesource.com/chromium/src/+/e1dff7657128efa8149578957c81a00b80e5dffc
     */
    internal fun fallsAlone(version: String?, abi: String? = android.os.Build.SUPPORTED_ABIS.firstOrNull(), page: Long = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE)): Boolean =
        abi == "x86_64" && page > 4096 && (version?.substringBefore('.')?.toIntOrNull() ?: 0) < 125

    /** Neste aparelho o WebView derruba o Quil só por ter sido ligado, mesmo sem página aberta: ninguém o liga, nem para limpar. */
    internal fun fallsHere(): Boolean = provider()?.let { fallsAlone(it.versionName) } ?: false

    /** O aviso do Início: null se não há nada a dizer; bad = os apps não abrem. Com o GeckoView no aparelho, eles abrem nele e só o modo sem rede estrito fica de fora. */
    fun homeNotice(c: Context): Pair<String, Boolean>? {
        val reason = unsupportedReason() ?: return null
        if (com.santiovox.quilproduction.gecko.GeckoEngine.unavailable(c) != null) return reason to true
        return "O WebView deste aparelho é antigo, então seus apps abrem no GeckoView, que vem no Quil. Só o modo sem rede estrito precisa do WebView atualizado." to false
    }

    /** A página do WebView em uso na loja (Play Store; senão o navegador). */
    fun updateIntent(): android.content.Intent {
        val pkg = provider()?.packageName ?: "com.google.android.webview"
        return android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    // RequiresFeature: as duas funcionalidades são exigidas por check(unsupportedReason() == null) abaixo.
    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun create(
        context: Context,
        app: AppEntity,
        registry: AppRegistry,
        repo: AppRepository,
        host: RunnerHost,
        services: BridgeServices,
        /** Página do app que abre no lugar da entrada (elemento sobre outros apps). */
        path: String? = null,
        transparent: Boolean = false,
    ): WebSession {
        val origin = VirtualHost.origin(app.id)
        kotlinx.coroutines.runBlocking { registry.refresh(app) } // app atualizado com a janela aberta: a página nova não pode sair com os cabeçalhos do registro antigo
        // Uma restauração de backup interrompida (processo morto no meio da troca) devolve os dados antigos ao lugar.
        SafeRestore.recover(repo.dataDir(app.id))
        SafeRestore.recover(repo.dbDir(app.id))
        // ATENÇÃO: não ponha este WebView direto num AndroidView do Compose. Assim as unidades vh/dvh/svh
        // e as media queries de altura resolvem para 0 (medido: 100vh = 0 com innerHeight = 866). O
        // RunnerScreen o envolve num FrameLayout, o que corrige. O diagnóstico confere isso (viewportUnitsOk).
        val webView = WebView(context)
        WebThreads.apply(origin, app.threads) // antes do primeiro endereço: vale para a navegação que vem
        // um site antigo foi desenhado para ~980 px de largura: abre inteiro na tela e deixa a pessoa aproximar
        val pageZoom = com.santiovox.quilproduction.window.WindowPolicy.zoom(WindowPolicy.declaredZoom(app.declaredZoom, app.legacy), com.santiovox.quilproduction.window.WindowPrefs(context).zoom(app.id))
        PageCanvas.attach(webView, transparent, app.legacy)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            // O app vive em https://<id>.invalid; arquivos locais e content:// ficam fora de alcance.
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            // V5 item 22: por padrão a escala da página é estável (moldura, menus, botões e campos não "pulam" com pinça nem toque duplo).
            // O zoom da página inteira só existe quando o manifesto pede (`zoom: "page"`) ou o usuário escolhe (acessibilidade).
            setSupportZoom(pageZoom.on)
            builtInZoomControls = pageZoom.on
            displayZoomControls = false
            useWideViewPort = app.legacy
            loadWithOverviewMode = app.legacy
            // O WebView NÃO segue a escala de fonte do sistema (medido: 1,5 → o texto em rem fica igual); acompanha-se aqui e na mudança
            textZoom = WindowPolicy.textZoomPercent(context.resources.configuration.fontScale)
            setGeolocationEnabled(true)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, false)
        if (BuildConfig.DEBUG) WebView.setWebContentsDebuggingEnabled(true)

        // Sem a ponte segura NÃO existe plano B (nada de addJavascriptInterface): recusa e a tela avisa.
        check(unsupportedReason() == null) { "WebView sem WEB_MESSAGE_LISTENER/DOCUMENT_START_SCRIPT" }
        // 1) Ponte: só para ESTA origem. 2) SDK window.Quil: injetado antes de qualquer script da página.
        // Um escopo de coroutines por app em execução: ponte, porta de permissões e WebChromeClient. Cancelado em destroy().
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val gate = PermissionGate(app.id, registry, repo, host, scope) { p, r ->
            services.audit.log(app.id, "prompt", "${p.id}: ${r.name.lowercase()}")
        }
        val bridge = QuilBridge(app.id, app.name, registry, services, gate, scope = scope) { p ->
            // Estas valem também para a PRÓPRIA página (fetch, WebSocket, getUserMedia): só recarregando elas caem de verdade.
            if (p in PAGE_LEVEL && gate.peek(p) != PermState.ALLOW) webView.post { webView.reload() }
        }
        WebViewCompat.addWebMessageListener(webView, BRIDGE_NAME, setOf(origin), bridge)
        // __quilBin: a ponte aceita quadros ArrayBuffer (V5: dados grandes sem base64). Só uma dica de capacidade:
        // o Kotlin decide de novo (QuilBridge.binarySupported) e um quadro inválido é descartado.
        WebViewCompat.addDocumentStartJavaScript(webView, "window.__quilBin=${QuilBridge.binarySupported};\n" + appPrelude(context, app, WebEngine.WEBVIEW) + loadSdk(context), setOf(origin))
        // zoom livre pedido pelo usuário ou pelo manifesto: vale mais que um `user-scalable=no` da página (acessibilidade)
        // `setSupportZoom(false)` sozinho NÃO impede a pinça nem o toque duplo quando o viewport da página permite escala (medido no
        // emulador: pinça na barra levou a página a 2,6x). A escala fixa vem do `touch-action: pan-x pan-y` na raiz: o navegador deixa
        // de interpretar a pinça e o toque duplo, mas a rolagem continua e o componente de zoom (touch-action: none dele) segue livre.
        if (pageZoom.on) WebViewCompat.addDocumentStartJavaScript(webView, FORCE_SCALABLE, setOf(origin))
        else WebViewCompat.addDocumentStartJavaScript(webView, FIXED_SCALE, setOf(origin))

        val handler = AppRequestHandler(app.id, registry, repo, gate, context.assets, services.debug)
        ServiceWorkerRouter.register(app.id, handler)
        val diagnostics = services.diagnostics
        webView.webViewClient = QuilWebViewClient(
            app.id, handler, host, onNewPage = bridge::onNewPage, debug = services.debug,
            report = diagnostics?.let { d -> { sev, code, msg -> d.record(registry.get(app.id), sev, "webview", "webview", msg, code = code) } },
        )
        webView.webChromeClient = QuilChromeClient(app.id, app.name, registry, host, gate, scope, services.debug, diagnostics)
        // notas de desenvolvimento desta versão (quil.development.json) entram na central sem abrir arquivo nenhum
        diagnostics?.let { d -> scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { d.syncNotes(app, repo.wwwDir(app.id)) } } }
        // Downloads por navegação não são suportados (e navegar para fora já é barrado); o app usa
        // Quil.http.fetch + Quil.files.save, e <a download> com blob:/data: é interceptado pelo SDK.
        webView.setDownloadListener { url, userAgent, contentDisposition, mime, _ ->
            host.startDownload(url, userAgent, contentDisposition, mime)
        }
        FileSession.purgeCache(context)
        webView.loadUrl(VirtualHost.url(app.id, path ?: VirtualHost.startPath(app.entry)))
        return WebSession(webView, bridge, app.id, handler)
    }

    /**
     * Tira de `<meta name=viewport>` o que impede o zoom (`user-scalable=no`, `maximum-scale` baixo), no momento em que a página o escreve.
     * Só mexe quando há restrição: não reescreve o que já está liberado (evita laço com o observador).
     */
    internal const val FORCE_SCALABLE = "(function(){var BAD=/user-scalable\\s*=\\s*(no|0)|maximum-scale\\s*=\\s*(0?\\.\\d+|1(\\.0*)?|2(\\.0*)?)(?![\\d.])/i;" +
        "function fix(m){var c=m.getAttribute('content')||'';if(!BAD.test(c))return;" +
        "c=c.split(',').map(function(s){return s.trim()}).filter(function(s){return s&&!/^(user-scalable|maximum-scale)\\s*=/i.test(s)});" +
        "c.push('user-scalable=yes');c.push('maximum-scale=10');m.setAttribute('content',c.join(', '));}" +
        "function scan(){var l=document.querySelectorAll('meta[name=viewport]');for(var i=0;i<l.length;i++)fix(l[i]);}" +
        "new MutationObserver(scan).observe(document,{childList:true,subtree:true,attributes:true,attributeFilter:['content']});scan();})();"

    internal const val FIXED_SCALE = "(function(){var V='pan-x pan-y';" +
        "function apply(){var r=document.documentElement;if(r&&r.style.getPropertyValue('touch-action')!==V)r.style.setProperty('touch-action',V,'important');}" +
        "var watched=false;function watch(){var r=document.documentElement;if(r&&!watched){watched=true;" +
        "new MutationObserver(apply).observe(r,{attributes:true,attributeFilter:['style']});}}" +
        "apply();watch();if(!watched){var o=new MutationObserver(function(){apply();watch();if(watched)o.disconnect();});o.observe(document,{childList:true});}})();"

    /** O que o SDK precisa saber antes do primeiro script da página: o motor, modo antigo, runtimes e se as notificações já foram decididas. */
    internal fun appPrelude(c: Context, app: AppEntity, engine: WebEngine): String =
        "window.__quilApp=" + org.json.JSONObject().put("engine", engine.id).put("perf", (com.santiovox.quilproduction.perf.PerfHub.plan(app.id) ?: com.santiovox.quilproduction.perf.PerfProfiles.plan(c, app.id)).json()).put("legacy", app.legacy).put("runtimes", org.json.JSONArray(app.runtimes))
            .put("notifications", when (app.stateOf(QuilPermission.NOTIFICATIONS)) { com.santiovox.quilproduction.permissions.PermState.ALLOW -> "granted"; com.santiovox.quilproduction.permissions.PermState.DENY -> "denied"; else -> "default" }) + ";\n"

    internal fun loadSdk(context: Context): String =
        sdkSource ?: SdkAssembler.load(context).also { sdkSource = it }
}

/** Apaga os dados web de um app removido (localStorage, IndexedDB, caches, cookies) — melhor esforço. */
object WebDataCleaner {
    private fun pending(c: Context) = c.getSharedPreferences("limpeza-web", Context.MODE_PRIVATE)

    /**
     * Nos dois motores, na thread principal. Os motores apagam depois de responder: se o processo morrer antes, os dados de um app já removido
     * ficariam no aparelho. Por isso o pedido é anotado antes, sai da lista só quando os dois confirmam e [finish] retoma o que faltou.
     */
    fun clear(c: Context, appId: String) {
        val p = pending(c.applicationContext); p.edit().putBoolean(appId, true).commit()
        val left = java.util.concurrent.atomic.AtomicInteger(2); val done = { if (left.decrementAndGet() == 0) p.edit().remove(appId).apply() }
        web(c, appId, done)
        runCatching { com.santiovox.quilproduction.gecko.GeckoEngine.clear(c, appId, done) }.onFailure { android.util.Log.w("Quil", "limpeza do GeckoView", it) }
    }

    /** O que uma remoção anterior deixou pela metade. */
    fun finish(c: Context) = pending(c.applicationContext).all.keys.forEach { id ->
        if (java.io.File(c.filesDir, "apps/$id").exists() || !VirtualHost.isValidId(id)) pending(c.applicationContext).edit().remove(id).apply() // o app existe: não é resto
        else clear(c, id)
    }

    fun unfinished(c: Context): Set<String> = pending(c.applicationContext).all.keys.toSet()

    /** Só o WebView deste processo. */
    fun web(c: Context, appId: String, done: () -> Unit = {}) {
        val origin = VirtualHost.origin(appId)
        if (WebViewFactory.fallsHere()) { // nunca foi usado: não há o que apagar; se já foi, a limpeza fica anotada até o WebView ser atualizado
            if (!java.io.File(c.applicationInfo.dataDir, "app_webview/Default").exists()) done()
            return
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) try {
            androidx.webkit.WebStorageCompat.deleteBrowsingDataForSite(WebStorage.getInstance(), origin) { done() }; return // tudo do site, com localStorage, caches e cookies
        } catch (e: IllegalArgumentException) { android.util.Log.w("Quil", "limpeza do WebView", e) }
        older(c, appId, done)
    }

    /** O que só a própria origem alcança: localStorage, Cache Storage e service workers (os bancos vão junto, por garantia). */
    private const val WIPE = "(async()=>{const t=async f=>{try{await f()}catch(e){}};await t(()=>localStorage.clear());" +
        "await t(async()=>{for(const r of await navigator.serviceWorker.getRegistrations())await r.unregister()});await t(async()=>{for(const k of await caches.keys())await caches.delete(k)});" +
        "await t(async()=>{for(const d of await indexedDB.databases())indexedDB.deleteDatabase(d.name)});window.quilFim=1})();1"
    private val cleaning = HashSet<WebView>() // sem uma referência, a página auxiliar é recolhida antes de responder

    /** WebView sem a limpeza por site: deleteOrigin não alcança o localStorage, que só a própria origem apaga. */
    @SuppressLint("SetJavaScriptEnabled")
    @androidx.annotation.VisibleForTesting
    fun older(c: Context, appId: String, done: () -> Unit) {
        val origin = VirtualHost.origin(appId)
        WebStorage.getInstance().deleteOrigin(origin)
        val cookies = CookieManager.getInstance()
        cookies.getCookie(origin)?.split(';')?.forEach { c ->
            val name = c.substringBefore('=').trim()
            if (name.isNotEmpty()) cookies.setCookie(origin, "$name=; Max-Age=0; Path=/")
        }
        cookies.flush()
        val w = WebView(c.applicationContext); cleaning.add(w); w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
        w.webViewClient = object : android.webkit.WebViewClient() {
            private val hand = android.os.Handler(android.os.Looper.getMainLooper()) // View.post espera a janela que esta página nunca terá
            override fun onPageFinished(view: WebView, url: String?) {
                fun look(n: Int) = view.evaluateJavascript("window.quilFim===1") { r ->
                    hand.postDelayed({ if (view in cleaning) if (r == "true" || n >= 60) { cleaning.remove(view); view.destroy(); if (r == "true") done() } else again(n + 1) }, 150)
                }
                again = ::look; view.evaluateJavascript(WIPE) { look(0) }
            }
            private var again: (Int) -> Unit = {}
            // o processo do navegador é um só para todas as páginas: sem tratar aqui, a queda dele derrubaria o Quil inteiro. A limpeza fica anotada para a próxima vez
            override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean { cleaning.remove(view); view.destroy(); return true }
        }
        w.loadDataWithBaseURL("$origin/", "<!doctype html>", "text/html", "utf-8", null)
    }
}
