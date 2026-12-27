package com.santiovox.quilproduction.gecko

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.view.View
import android.webkit.WebChromeClient
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppRequestHandler
import com.santiovox.quilproduction.runtime.BridgeServices
import com.santiovox.quilproduction.runtime.PageConsole
import com.santiovox.quilproduction.runtime.PageSession
import com.santiovox.quilproduction.runtime.PermissionGate
import com.santiovox.quilproduction.runtime.QuilBridge
import com.santiovox.quilproduction.runtime.RunnerHost
import com.santiovox.quilproduction.runtime.VirtualHost
import com.santiovox.quilproduction.runtime.WebEngine
import com.santiovox.quilproduction.runtime.WebEngines
import com.santiovox.quilproduction.runtime.WebViewFactory
import com.santiovox.quilproduction.runtime.WsConnection
import com.santiovox.quilproduction.runtime.requestPermissions
import com.santiovox.quilproduction.window.WindowPolicy
import com.santiovox.quilproduction.window.WindowPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebResponse
import com.santiovox.quilproduction.runtime.wipe

/**
 * Um app aberto no GeckoView: a mesma ponte, a mesma porta de permissões e o mesmo servidor de arquivos do WebView. O que muda é o caminho: a rede e a
 * ponte passam por [GeckoGate], e as telas que o WebView desenha sozinho (alertas, listas, datas, cores) são de [GeckoPrompts].
 */
internal class GeckoPage(
    runtime: GeckoRuntime, context: Context, private val app: AppEntity, private val registry: AppRegistry, repo: AppRepository,
    private val host: RunnerHost, private val services: BridgeServices, path: String?,
) : PageSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val gate = PermissionGate(app.id, registry, repo, host, scope) { p, r -> services.audit.log(app.id, "prompt", "${p.id}: ${r.name.lowercase()}") }
    private val number = GeckoGate.number(app.id)
    internal val session = GeckoSession(GeckoSessionSettings.Builder()
        .viewportMode(if (app.legacy) GeckoSessionSettings.VIEWPORT_MODE_DESKTOP else GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
        .suspendMediaWhenInactive(false).fullAccessibilityTree(true)
        .apply { if (number > 0) userAgentOverride(GeckoSession.getDefaultUserAgent() + " QuilJanela/$number") }.build())
    private val bridge = QuilBridge(app.id, app.name, registry, services, gate, scope = scope) { p -> if (p in WebViewFactory.PAGE_LEVEL && gate.peek(p) != PermState.ALLOW) main.post { if (!gone) { if (p == QuilPermission.NETWORK_INTERNET) GeckoGate.cut(app.id); session.reload() } } }
    private val console = PageConsole(app.id, app.name, registry, services.debug, services.diagnostics)
    private val site: GeckoGate.Site
    private var back = false
    private var full = false
    private var gone = false
    private val asked = HashMap<Long, CompletableDeferred<String>>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper()) // View.post espera a página estar numa janela; a ponte não pode esperar
    private var askId = 0L
    @Volatile private var page: WsConnection? = null

    override val engine = WebEngine.GECKO
    override val view: GeckoView = GeckoView(context).apply { coverUntilFirstPaint(if (app.legacy) Color.WHITE else WebViewFactory.BG); setAutofillEnabled(false) }
    override val canGoBack get() = back

    init {
        runBlocking { registry.refresh(app) }
        com.santiovox.quilproduction.runtime.SafeRestore.recover(repo.dataDir(app.id)); com.santiovox.quilproduction.runtime.SafeRestore.recover(repo.dbDir(app.id))
        val handler = AppRequestHandler(app.id, registry, repo, gate, context.assets, services.debug)
        val zoom = WindowPolicy.zoom(WindowPolicy.declaredZoom(app.declaredZoom, app.legacy), WindowPrefs(context).zoom(app.id)).on
        val shim = context.assets.open("gecko/ponte.js").bufferedReader().use { it.readText() }
        val assets = context.applicationContext
        site = GeckoGate.Site(app.id, number, handler::handle, boot = {
            // a mesma ordem do WebView: o que o SDK lê, o SDK e a regra de zoom; tudo antes do primeiro script da página
            "document.currentScript.remove();\n$shim\nwindow.__quilBin=true;\n" + WebViewFactory.appPrelude(assets, registry.get(app.id) ?: app, engine) + WebViewFactory.loadSdk(assets) + "\n" + (if (zoom) WebViewFactory.FORCE_SCALABLE else WebViewFactory.FIXED_SCALE)
        }, narrow = !app.legacy, talk = ::Wire, internet = {
            when (gate.peek(QuilPermission.NETWORK_INTERNET)) { PermState.ALLOW -> true; PermState.DENY -> false; PermState.ASK -> gate.checkBlocking(QuilPermission.NETWORK_INTERNET) }
        }, allowed = { gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW })
        GeckoGate.add(site)
        try {
            session.contentDelegate = Content(); session.navigationDelegate = Navigation(); session.progressDelegate = Progress(); session.permissionDelegate = Permissions(); session.promptDelegate = GeckoPrompts(host, app.name, ::chooseFile)
            session.open(runtime)
            view.setSession(session)
            services.diagnostics?.let { d -> scope.launch(Dispatchers.IO) { runCatching { d.syncNotes(app, repo.wwwDir(app.id)) } } }
            open(path ?: VirtualHost.startPath(app.entry))
        } catch (e: Throwable) { destroy(); throw e }
    }

    // a primeira carga leva a chave; dela em diante, o cookie que o Quil devolveu
    override fun open(path: String) = session.load(GeckoSession.Loader().uri(GeckoGate.origin(app.id) + path).additionalHeaders(mapOf(GeckoGate.HEADER to GeckoGate.key)).headerFilter(GeckoSession.HEADER_FILTER_UNRESTRICTED_UNSAFE))
    override fun goBack() = session.goBack()
    override fun textScale(fontScale: Float) = GeckoEngine.textScale(fontScale)
    override fun keepAlive() { session.setActive(true); session.setPriorityHint(GeckoSession.PRIORITY_HIGH) }
    override fun exitFullscreen() = session.exitFullScreen()
    override fun print(activity: Activity, jobName: String): Boolean { view.setActivityContextDelegate { activity }; session.printPageContent(); return true }
    override suspend fun snapshot(activity: Activity): Bitmap? = if (view.width <= 0) null else runCatching { view.capturePixels().await() }.getOrNull()

    override suspend fun text(): String? = com.santiovox.quilproduction.runtime.PageSession.plain(kotlinx.coroutines.withTimeoutOrNull(4_000) { eval(com.santiovox.quilproduction.runtime.PageSession.TEXT) })
    private val scripts = kotlinx.coroutines.channels.Channel<Pair<String, ((String) -> Unit)?>>(256)
    init { scope.launch { for ((js, done) in scripts) { val r = kotlinx.coroutines.withTimeoutOrNull(2_000) { eval(js) } ?: "null"; done?.invoke(r) } } }
    override fun script(js: String, done: ((String) -> Unit)?) { scripts.trySend(js to done) }
    private val picks = java.io.File(services.context.cacheDir, "$PICKS/${app.id}-${System.nanoTime()}")
    override fun destroy() {
        if (gone) return
        gone = true; Thread { picks.wipe() }.start()
        GeckoGate.remove(site); bridge.close(); scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        page?.let { p -> Thread { p.close() }.start() } // fechar um socket na thread principal é proibido
        runCatching { view.releaseSession() }; runCatching { session.close() }
    }

    /** Roda JavaScript na página (só o Quil chama) e devolve o resultado como texto JSON, igual ao evaluateJavascript do WebView. */
    suspend fun eval(js: String): String {
        val p = page ?: return "null"
        val d = CompletableDeferred<String>(); val id = ++askId; asked[id] = d
        kotlinx.coroutines.withContext(Dispatchers.IO) { p.sendText("{\"__quil\":\"eval\"," + JSONObject().put("id", id).put("js", js).toString().drop(1)) }
        return d.await()
    }

    /** Uma ponta da ponte: um quadro da página. As mensagens chegam pela thread do soquete. */
    private inner class Wire(private val conn: WsConnection, private val top: Boolean) : GeckoGate.Talk, QuilBridge.Reply {
        private val send = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "quil-gecko-envio").apply { isDaemon = true } }
        init { if (top) page = conn }
        override val binary = true
        override fun text(s: String) = post { conn.sendText(there(s)) }
        override fun bytes(b: ByteArray) = post { conn.sendBinary(b) }
        private fun post(f: () -> Unit) { try { send.execute(f) } catch (_: java.util.concurrent.RejectedExecutionException) { /* a página já saiu */ } }

        override fun message(text: String?, bytes: ByteArray?) {
            if (text != null && text.startsWith("{\"__quil\":")) { val o = runCatching { JSONObject(text) }.getOrNull() ?: return; main.post { mine(o) }; return }
            val t = text?.let(::here)
            main.post { if (!gone) bridge.receive(t, bytes, top, this) }
        }

        override fun closed() { if (page === conn) page = null; send.shutdown() }

        private fun mine(o: JSONObject) {
            if (gone) return
            when (o.optString("__quil")) {
                "r" -> asked.remove(o.optLong("id"))?.complete(o.optString("v", "null"))
                "c" -> console.add(o.optString("l"), o.optString("t"), o.optString("f"), o.optInt("n"))
            }
        }
    }

    // a origem do app tem outro nome aqui; o resto do Quil só conhece o do WebView
    private val inside = VirtualHost.origin(app.id); private val outside = GeckoGate.origin(app.id)
    private val insideJson = inside.replace("/", "\\/"); private val outsideJson = outside.replace("/", "\\/")
    private fun there(s: String) = if (s.contains(VirtualHost.host(app.id))) s.replace(insideJson, outsideJson).replace(inside, outside) else s
    private fun here(s: String) = if (s.contains(app.id + GeckoGate.SUFFIX)) s.replace(outsideJson, insideJson).replace(outside, inside) else s

    private inner class Navigation : GeckoSession.NavigationDelegate {
        override fun onLoadRequest(s: GeckoSession, r: GeckoSession.NavigationDelegate.LoadRequest): GeckoResult<AllowOrDeny> {
            val u = Uri.parse(r.uri); val h = u.host.orEmpty().lowercase()
            if (h == app.id + GeckoGate.SUFFIX && u.scheme == "http" && r.target != GeckoSession.NavigationDelegate.TARGET_WINDOW_NEW) return GeckoResult.allow()
            // outro endereço: fora do Quil, e só com o toque da pessoa. Outro app do Quil não existe para esta página.
            if (r.hasUserGesture && !h.endsWith(GeckoGate.SUFFIX) && !h.endsWith(VirtualHost.SUFFIX)) host.openExternal(u)
            return GeckoResult.deny()
        }
        override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? = null
        override fun onCanGoBack(s: GeckoSession, can: Boolean) { back = can; host.onHistoryChanged(can) }
        override fun onLoadError(s: GeckoSession, uri: String?, e: WebRequestError): GeckoResult<String>? {
            services.debug.add(app.id, "load", "error", "$uri: ${e.code}")
            services.diagnostics?.record(registry.get(app.id), "ERROR", "webview", "webview", "A página não carregou (${e.code})", code = "load_error")
            host.onMainFrameError("erro ${e.code} ao carregar a página"); return null
        }
    }

    /** Página sem cor de fundo: a mesma cor que ela teria no WebView. Site antigo conta com o branco, que já é o do Gecko. */
    private fun canvas() { if (!app.legacy) script(com.santiovox.quilproduction.runtime.PageCanvas.GECKO, null) }

    private inner class Progress : GeckoSession.ProgressDelegate {
        override fun onPageStart(s: GeckoSession, url: String) { host.onProgress(0); bridge.onNewPage() }
        override fun onProgressChange(s: GeckoSession, p: Int) = host.onProgress(p)
        override fun onPageStop(s: GeckoSession, ok: Boolean) { host.onProgress(100); canvas(); main.postDelayed({ if (!gone) canvas() }, 1_500) }
    }

    private inner class Content : GeckoSession.ContentDelegate {
        override fun onFullScreen(s: GeckoSession, on: Boolean) { full = on; host.pageFullscreen(on) }
        override fun onFirstContentfulPaint(s: GeckoSession) = canvas()
        override fun onCrash(s: GeckoSession) = died(true)
        // sem o relator de falhas da Mozilla o Gecko chama toda queda de "encerrado": quem sabe a diferença é o Android
        override fun onKill(s: GeckoSession) { scope.launch { died(crashed()) } }
        override fun onExternalResponse(s: GeckoSession, r: WebResponse) {
            runCatching { r.body?.close() }
            fun h(n: String) = r.headers.entries.firstOrNull { it.key.equals(n, true) }?.value
            host.startDownload(here(r.uri), null, h("Content-Disposition"), h("Content-Type"))
        }
    }

    private suspend fun crashed(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 30) return true
        val am = services.context.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager; val since = System.currentTimeMillis() - 10_000
        repeat(12) {
            val ends = runCatching { am.getHistoricalProcessExitReasons(null, 0, 12) }.getOrDefault(emptyList()).filter { it.timestamp >= since && (":sandboxed_tab" in it.processName || ":isolatedTab" in it.processName) }
            if (ends.any { it.reason == android.app.ApplicationExitInfo.REASON_CRASH_NATIVE || it.reason == android.app.ApplicationExitInfo.REASON_CRASH }) return true
            if (ends.any { it.reason == android.app.ApplicationExitInfo.REASON_LOW_MEMORY }) return false
            kotlinx.coroutines.delay(250) // o Android anota o fim do processo um instante depois
        }
        return false
    }

    private fun died(crashed: Boolean) {
        services.diagnostics?.record(registry.get(app.id), "CRITICAL", "webview", "webview", if (crashed) "O processo da página (GeckoView) caiu" else "O Android encerrou o processo da página (memória)", code = if (crashed) "renderer_crash" else "renderer_killed")
        // duas quedas seguidas neste motor: o app volta para o WebView, onde estava
        val c = services.context; val p = c.getSharedPreferences("gecko-quedas", Context.MODE_PRIVATE); val now = System.currentTimeMillis()
        if (crashed && now - p.getLong(app.id, 0) < 10 * 60_000 && WebViewFactory.unsupportedReason() == null) {
            p.edit().remove(app.id).apply()
            scope.launch {
                // o que o app guardou vai junto; se não der, ele volta mesmo assim, e a pessoa sabe onde os dados ficaram
                val ok = kotlinx.coroutines.withTimeoutOrNull(60_000) { runCatching { WebEngines.move(c, app.id, WebEngine.WEBVIEW) }.isSuccess } == true
                if (!ok) WebEngines.fallBack(c, app.id)
                host.showMessage("O GeckoView caiu duas vezes. «${app.name}» volta para o WebView" + if (ok) "." else ". O que ele guardou no GeckoView continua lá: escolha o GeckoView de novo nos detalhes do app para reaver.")
                host.onRenderProcessGone(true)
            }
            return
        }
        if (crashed) p.edit().putLong(app.id, now).apply()
        host.onRenderProcessGone(crashed)
    }

    private inner class Permissions : GeckoSession.PermissionDelegate {
        private fun of(name: String) = when (name) {
            Manifest.permission.CAMERA -> QuilPermission.CAMERA
            Manifest.permission.RECORD_AUDIO -> QuilPermission.MICROPHONE
            Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION -> QuilPermission.LOCATION
            else -> null
        }

        private suspend fun allowed(list: Collection<QuilPermission>): Boolean {
            val no = list.filterNot { gate.check(it) }
            if (no.isNotEmpty()) { host.notifyBlocked("«${app.name}» tentou usar ${no.joinToString(", ") { it.title }}, mas você não permitiu. Abra os detalhes do app no Quil para mudar isso."); return false }
            val ok = host.requestPermissions(list.flatMap { it.androidPermissions }.distinct(), requireAll = list.all { it.requireAll })
            if (!ok) host.notifyBlocked("O Android negou a permissão. Libere em Configurações para usar isto no Quil.", offerSettings = true)
            return ok
        }

        override fun onAndroidPermissionsRequest(s: GeckoSession, list: Array<out String>?, cb: GeckoSession.PermissionDelegate.Callback) {
            val need = list.orEmpty().map { of(it) }
            if (need.isEmpty() || null in need) { cb.reject(); return }
            scope.launch { if (allowed(need.filterNotNull().distinct())) cb.grant() else cb.reject() }
        }

        override fun onMediaPermissionRequest(s: GeckoSession, uri: String, video: Array<out GeckoSession.PermissionDelegate.MediaSource>?, audio: Array<out GeckoSession.PermissionDelegate.MediaSource>?, cb: GeckoSession.PermissionDelegate.MediaCallback) {
            val v = video?.firstOrNull { it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_CAMERA }; val a = audio?.firstOrNull { it.source == GeckoSession.PermissionDelegate.MediaSource.SOURCE_MICROPHONE }
            if (!uri.startsWith(outside) || (v == null && a == null)) { cb.reject(); return }
            scope.launch { if (allowed(listOfNotNull(QuilPermission.CAMERA.takeIf { v != null }, QuilPermission.MICROPHONE.takeIf { a != null }))) cb.grant(v, a) else cb.reject() }
        }

        override fun onContentPermissionRequest(s: GeckoSession, p: GeckoSession.PermissionDelegate.ContentPermission): GeckoResult<Int> {
            val yes = GeckoSession.PermissionDelegate.ContentPermission.VALUE_ALLOW; val no = GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY
            if (!p.uri.startsWith(outside)) return GeckoResult.fromValue(no)
            return when (p.permission) {
                GeckoSession.PermissionDelegate.PERMISSION_GEOLOCATION -> GeckoResult<Int>().also { r -> scope.launch { r.complete(if (allowed(listOf(QuilPermission.LOCATION))) yes else no) } }
                GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE, GeckoSession.PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE, GeckoSession.PermissionDelegate.PERMISSION_PERSISTENT_STORAGE -> GeckoResult.fromValue(yes)
                else -> GeckoResult.fromValue(no) // avisos são do SDK (Quil.notifications e Notification); DRM e o resto, como no WebView
            }
        }
    }

    /** `<input type=file>`: o mesmo seletor do WebView. */
    private fun chooseFile(p: GeckoSession.PromptDelegate.FilePrompt, done: (Array<Uri>?) -> Unit) {
        scope.launch {
            if (!gate.check(QuilPermission.STORAGE_FILES)) { done(null); host.notifyBlocked("«${app.name}» tentou usar ${QuilPermission.STORAGE_FILES.title}, mas você não permitiu. Abra os detalhes do app no Quil para mudar isso."); return@launch }
            // uma pasta inteira (webkitdirectory): o motor pede um caminho que o Android não dá; abrir o seletor de arquivo entregaria à página algo que não é pasta
            if (p.type == GeckoSession.PromptDelegate.FilePrompt.Type.FOLDER) { done(null); host.showMessage("No GeckoView, uma página não recebe uma pasta inteira. Troque o motor deste app em Detalhes, ou escolha os arquivos."); return@launch }
            val types = p.mimeTypes.orEmpty(); val many = p.type == GeckoSession.PromptDelegate.FilePrompt.Type.MULTIPLE
            val params = object : WebChromeClient.FileChooserParams() {
                override fun getMode() = if (many) MODE_OPEN_MULTIPLE else MODE_OPEN
                override fun getAcceptTypes() = types
                override fun isCaptureEnabled() = p.capture != GeckoSession.PromptDelegate.FilePrompt.Capture.NONE
                override fun getTitle(): CharSequence? = null
                override fun getFilenameHint(): String? = null
                override fun createIntent(): Intent = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType(types.singleOrNull()?.takeIf { '/' in it } ?: "*/*")
                    .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, many).also { i -> types.filter { '/' in it }.takeIf { it.size > 1 }?.let { i.putExtra(Intent.EXTRA_MIME_TYPES, it.toTypedArray()) } }
            }
            if (!host.launchFileChooser(params) { picked -> if (picked.isNullOrEmpty()) done(null) else scope.launch { done(copied(picked)) } }) done(null)
        }
    }

    /**
     * O Gecko só abre caminho de arquivo; de um `content://` (todo seletor do Android de hoje) ele tenta adivinhar o caminho, não consegue e diz à página que a
     * pessoa cancelou. O Quil copia o que foi escolhido para uma área só desta página, com o mesmo nome, e apaga ao fechar o app.
     */
    private suspend fun copied(from: Array<Uri>): Array<Uri>? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        try {
            Array(from.size) { i ->
                val r = services.context.contentResolver
                val name = r.query(from[i], arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                val to = java.io.File(java.io.File(picks, java.util.UUID.randomUUID().toString()).apply { mkdirs() }, com.santiovox.quilproduction.runtime.SafeNames.fileName(name))
                (r.openInputStream(from[i]) ?: throw java.io.IOException("não abriu")).use { a -> to.outputStream().use { b -> a.copyTo(b, 256 * 1024) } }
                Uri.fromFile(to)
            }
        } catch (e: Exception) {
            android.util.Log.w("Quil", "arquivo para o GeckoView: ${e.javaClass.simpleName}")
            kotlinx.coroutines.withContext(Dispatchers.Main) { host.showMessage("Não deu para ler o arquivo escolhido. Confira o espaço livre e tente de novo.") }; null
        }
    }
}
