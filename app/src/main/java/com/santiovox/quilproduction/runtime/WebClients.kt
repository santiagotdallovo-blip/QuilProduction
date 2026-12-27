package com.santiovox.quilproduction.runtime

import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Navegação: só a origem do próprio app fica dentro do WebView. */
class QuilWebViewClient(
    private val appId: String,
    private val handler: AppRequestHandler,
    private val host: RunnerHost,
    /** Página nova no quadro principal (recarregou/navegou): a ponte fecha o que a anterior deixou aberto. */
    private val onNewPage: () -> Unit = {},
    private val debug: DebugRecorder? = null,
    /** Central Feedback e Erros: falhas de carregamento e quedas da página. */
    private val report: ((severity: String, code: String, message: String) -> Unit)? = null,
) : WebViewClient() {

    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
        handler.handle(request)

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        val h = uri.host?.lowercase()
        if (h == VirtualHost.host(appId)) {
            if (uri.scheme == "https") return false
            // http://<meu-id>.invalid (esquema errado do PRÓPRIO host): leva para o https em vez de abrir o navegador num host que não resolve.
            if (uri.scheme == "http") view.loadUrl(uri.buildUpon().scheme("https").build().toString())
            return true
        }
        // Qualquer outro host .invalid (outro app, ou lixo) não existe fora do Quil: nunca vai para o navegador.
        if (h != null && h.endsWith(VirtualHost.SUFFIX)) return true
        // Links externos abrem fora do Quil, e só com toque do usuário (uma página não pode
        // ficar disparando o navegador sozinha). Nunca navegamos o WebView para outra origem.
        if (request.hasGesture()) host.openExternal(uri)
        return true
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        host.onProgress(0)
        onNewPage()
    }

    override fun onPageCommitVisible(view: WebView, url: String?) = PageCanvas.loaded(view)

    override fun onPageFinished(view: WebView, url: String?) = PageCanvas.loaded(view)

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        host.onHistoryChanged(view.canGoBack())
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        debug?.add(appId, "load", "error", "${request.url.host}${request.url.path.orEmpty()}: ${error.description}")
        if (request.isForMainFrame) {
            report?.invoke("ERROR", "load_error", "A página não carregou: ${error.description}")
            host.onMainFrameError(error.description?.toString() ?: "erro ao carregar")
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        report?.invoke(
            "CRITICAL", if (detail.didCrash()) "renderer_crash" else "renderer_killed",
            if (detail.didCrash()) "O processo da página caiu" else "O Android encerrou o processo da página (memória)",
        )
        host.onRenderProcessGone(detail.didCrash())
        return true // tratamos: o app Quil não é derrubado junto com a página
    }
}

/**
 * Permissões web (câmera, microfone, GPS, arquivos) passam pela [PermissionGate]: permitida segue, negada barra,
 * "perguntar" abre o diálogo do Quil (e só depois o do Android). Tudo roda em coroutines na thread principal.
 */
class QuilChromeClient(
    private val appId: String,
    private val appName: String,
    private val registry: AppRegistry,
    private val host: RunnerHost,
    private val gate: PermissionGate,
    private val scope: CoroutineScope,
    private val debug: DebugRecorder? = null,
    private val diagnostics: Diagnostics? = null,
) : WebChromeClient() {
    private val dialogs = PageDialogs(host, appName)

    /** O site de um quadro de fora, para ninguém tomar a pergunta dele por uma do app. */
    private fun outsider(url: String?): String? = url?.let { android.net.Uri.parse(it).host }?.takeIf { !it.equals(VirtualHost.host(appId), true) }
    private fun ask(kind: PageDialogs.Kind, url: String?, message: String?, result: android.webkit.JsResult, default: String? = null): Boolean {
        dialogs.show(kind, message, default, outsider(url)) { v -> if (v == null) result.cancel() else if (result is android.webkit.JsPromptResult) result.confirm(v) else result.confirm() }; return true
    }
    override fun onJsAlert(view: WebView, url: String?, message: String?, result: android.webkit.JsResult) = ask(PageDialogs.Kind.ALERT, url, message, result)
    override fun onJsConfirm(view: WebView, url: String?, message: String?, result: android.webkit.JsResult) = ask(PageDialogs.Kind.CONFIRM, url, message, result)
    override fun onJsPrompt(view: WebView, url: String?, message: String?, default: String?, result: android.webkit.JsPromptResult) = ask(PageDialogs.Kind.PROMPT, url, message, result, default)
    override fun onJsBeforeUnload(view: WebView, url: String?, message: String?, result: android.webkit.JsResult) = ask(PageDialogs.Kind.LEAVE, url, message, result)

    override fun onPermissionRequest(request: PermissionRequest) {
        val app = registry.get(appId)
        if (app == null || !VirtualHost.isAppOrigin(appId, request.origin)) {
            request.deny()
            return
        }
        scope.launch {
            val resources = mutableListOf<String>()
            val androidPerms = LinkedHashSet<String>()
            val missing = mutableListOf<QuilPermission>()
            var unsupported = false
            for (r in request.resources) {
                when (r) {
                    PermissionRequest.RESOURCE_VIDEO_CAPTURE ->
                        if (gate.check(QuilPermission.CAMERA)) { resources += r; androidPerms += QuilPermission.CAMERA.androidPermissions } else missing += QuilPermission.CAMERA
                    PermissionRequest.RESOURCE_AUDIO_CAPTURE ->
                        if (gate.check(QuilPermission.MICROPHONE)) { resources += r; androidPerms += QuilPermission.MICROPHONE.androidPermissions } else missing += QuilPermission.MICROPHONE
                    else -> unsupported = true // MIDI, DRM etc.: ainda não oferecidos pelo Quil
                }
            }
            if (missing.isNotEmpty() || unsupported || resources.isEmpty()) {
                request.deny()
                if (missing.isNotEmpty()) host.notifyBlocked(blockedMessage(missing))
                return@launch
            }
            val ok = host.requestPermissions(androidPerms.toList(), requireAll = true)
            if (ok) request.grant(resources.toTypedArray()) else {
                request.deny()
                host.notifyBlocked("O Android negou a permissão. Libere em Configurações para usar câmera ou microfone no Quil.", offerSettings = true)
            }
        }
    }

    override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) {
        val app = registry.get(appId)
        if (app == null || !VirtualHost.isAppOrigin(appId, origin)) {
            callback.invoke(origin, false, false)
            return
        }
        scope.launch {
            val loc = QuilPermission.LOCATION
            if (!gate.check(loc)) {
                callback.invoke(origin, false, false)
                host.notifyBlocked(blockedMessage(listOf(loc)))
                return@launch
            }
            val ok = host.requestPermissions(loc.androidPermissions, loc.requireAll)
            callback.invoke(origin, ok, false) // retain=false: sempre revalida contra as permissões do Quil
            if (!ok) host.notifyBlocked("O Android negou a permissão de localização. Libere em Configurações.", offerSettings = true)
        }
    }

    override fun onShowFileChooser(
        webView: WebView,
        filePathCallback: ValueCallback<Array<Uri>>,
        fileChooserParams: FileChooserParams,
    ): Boolean {
        val app = registry.get(appId)
        android.util.Log.d("Quil", "seletor de arquivos: modo ${fileChooserParams.mode}")
        if (app == null) {
            filePathCallback.onReceiveValue(null)
            return true
        }
        scope.launch {
            if (!gate.check(QuilPermission.STORAGE_FILES)) {
                filePathCallback.onReceiveValue(null)
                host.notifyBlocked(blockedMessage(listOf(QuilPermission.STORAGE_FILES)))
            } else if (!host.launchFileChooser(fileChooserParams, filePathCallback)) {
                filePathCallback.onReceiveValue(null)
            }
        }
        return true // reivindicamos o evento; o callback é respondido sempre, uma única vez
    }

    override fun onProgressChanged(view: WebView, newProgress: Int) {
        host.onProgress(newProgress)
    }

    override fun onShowCustomView(view: View, callback: CustomViewCallback) {
        host.showCustomView(view, callback)
    }

    override fun onHideCustomView() {
        host.hideCustomView()
    }

    private val console = PageConsole(appId, appName, registry, debug, diagnostics)

    override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
        console.add(when (msg.messageLevel()) {
            ConsoleMessage.MessageLevel.ERROR -> "error"
            ConsoleMessage.MessageLevel.WARNING -> "warn"
            ConsoleMessage.MessageLevel.DEBUG -> "debug"
            ConsoleMessage.MessageLevel.LOG, ConsoleMessage.MessageLevel.TIP -> "log"
            else -> "info"
        }, msg.message().orEmpty(), msg.sourceId().orEmpty(), msg.lineNumber())
        return true
    }

    private fun blockedMessage(perms: List<QuilPermission>): String =
        "«$appName» tentou usar ${perms.joinToString(", ") { it.title }}, mas você não permitiu. " +
            "Abra os detalhes do app no Quil para mudar isso."
}

/** O console da página, igual nos dois motores: depurador, Feedback e Erros e, no build de testes, o log do Android. */
class PageConsole(private val appId: String, private val appName: String, private val registry: AppRegistry, private val debug: DebugRecorder?, private val diagnostics: Diagnostics?) {
    /** [reported]: error, warn, info, log ou debug. */
    fun add(reported: String, text: String, source: String, line: Int) {
        val level = levelOf(reported, text)
        val broad = if (level == "error" || level == "warn") level else "info"
        // Erros não tratados e promessas rejeitadas também chegam aqui, com arquivo e linha.
        debug?.add(appId, if (level == "error") "error" else "console", broad, "$text (${source.substringAfterLast('/')}:$line)")
        val file = source.substringAfter(".invalid").take(300)
        if (level == "error" && text.startsWith("Uncaught")) {
            // erro não tratado: o SDK manda o mesmo com o rastro quando o navegador deixa; a central conta uma vez
            diagnostics?.recordUncaught(registry.get(appId), "console", text, null, null, file, line, null)
        } else if (QUIL_NOISE.none { text.startsWith(it) }) {
            // console.log/info/debug também ficam (como logs, com cota própria); warn e error com a gravidade deles
            val severity = when (level) { "error" -> "ERROR"; "warn" -> "WARNING"; "debug" -> "DEBUG"; else -> "INFO" }
            diagnostics?.record(registry.get(appId), severity, if (level == "error") "error" else "log", "console", text, code = "console.$level", file = file, line = line)
        }
        if (BuildConfig.DEBUG) Log.println(when (level) { "error" -> Log.ERROR; "warn" -> Log.WARN; else -> Log.INFO }, "QuilJS", "[$appName] ${Redactor.clean(text)} (${source.substringAfterLast('/')}:$line)")
    }

    companion object {
        /** O navegador escreve como erro o que é só conselho dele à página (ignorou um preventDefault, adiou uma medida): o app não falhou e a pessoa não deve ser incomodada. */
        fun levelOf(level: String, text: String) = if (level == "error" && BROWSER_ADVICE.any { it.containsMatchIn(text) }) "warn" else level
        private val BROWSER_ADVICE = listOf(Regex("^(\\[Intervention] )?Ignored attempt to cancel a \\w+ event"), Regex("^\\[(Intervention|Violation)]"), Regex("^(Uncaught )?ResizeObserver loop (limit exceeded|completed with undelivered notifications)"))

        /** Mensagens que o próprio Quil provoca em toda página (não são erro do app). */
        private val QUIL_NOISE = listOf("Error with Permissions-Policy header")
    }
}
