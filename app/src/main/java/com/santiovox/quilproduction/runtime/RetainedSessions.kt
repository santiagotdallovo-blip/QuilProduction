package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PromptResult
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * O que a sessão de um app usa como "tela". Troca em tempo de execução: a Activity quando o app está aberto, o
 * [DetachedHost] quando ele continua rodando depois de fechado. (Escrito por extenso: a delegação `by` do Kotlin
 * prende o primeiro objeto.)
 */
class SwappableHost(@Volatile var current: RunnerHost) : RunnerHost {
    override suspend fun ask(app: AppEntity, perm: QuilPermission, declared: Boolean): PromptResult = current.ask(app, perm, declared)
    override fun requestAndroidPermissions(perms: List<String>, requireAll: Boolean, cb: (Boolean) -> Unit) =
        current.requestAndroidPermissions(perms, requireAll, cb)
    override fun launchFileChooser(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean =
        current.launchFileChooser(params, callback)
    override suspend fun pickFiles(mimeTypes: List<String>, multiple: Boolean): List<Uri> = current.pickFiles(mimeTypes, multiple)
    override suspend fun createDocument(name: String, mime: String): Uri? = current.createDocument(name, mime)
    override suspend fun pickFolder(): Uri? = current.pickFolder()
    override suspend fun takePicture(output: Uri): Boolean = current.takePicture(output)
    override fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mime: String?) =
        current.startDownload(url, userAgent, contentDisposition, mime)
    override fun notifyBlocked(message: String, offerSettings: Boolean) = current.notifyBlocked(message, offerSettings)
    override fun showMessage(message: String) = current.showMessage(message)
    override fun setKeepScreenOn(on: Boolean) = current.setKeepScreenOn(on)
    override fun setOrientation(mode: String): Boolean = current.setOrientation(mode)
    override fun setImmersive(on: Boolean) = current.setImmersive(on)
    override fun windowInfo(): org.json.JSONObject? = current.windowInfo()
    override fun pictureInPicture(params: android.app.PictureInPictureParams, enter: Boolean, auto: Boolean): Boolean = current.pictureInPicture(params, enter, auto)
    override fun shareText(text: String?, url: String?): Boolean = current.shareText(text, url)
    override fun openSpecialAccessSettings(kind: SpecialAccess) = current.openSpecialAccessSettings(kind)
    override val hostActivity: Activity? get() = current.hostActivity
    override suspend fun startForResult(intent: Intent): ActivityResultData = current.startForResult(intent)
    override suspend fun confirm(title: String, message: String, confirmLabel: String): Boolean = current.confirm(title, message, confirmLabel)
    override suspend fun chooseTool(req: com.santiovox.quilproduction.nexus.ChoiceRequest): com.santiovox.quilproduction.nexus.Choice? = current.chooseTool(req)
    override suspend fun login(req: com.santiovox.quilproduction.accounts.LoginRequest): com.santiovox.quilproduction.accounts.LoginAnswer? = current.login(req)
    override fun printPage(jobName: String): Boolean = current.printPage(jobName)
    override suspend fun captureScreen(): android.graphics.Bitmap? = current.captureScreen()
    override fun openExternal(uri: Uri) = current.openExternal(uri)
    override fun onProgress(percent: Int) = current.onProgress(percent)
    override fun onHistoryChanged(canGoBack: Boolean) = current.onHistoryChanged(canGoBack)
    override fun onMainFrameError(description: String) = current.onMainFrameError(description)
    override fun onRenderProcessGone(crashed: Boolean) = current.onRenderProcessGone(crashed)
    override fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback) = current.showCustomView(view, callback)
    override fun hideCustomView() = current.hideCustomView()
    override fun pageFullscreen(on: Boolean) = current.pageFullscreen(on)
}

/**
 * Sem tela: nada de diálogos, seletores ou ações visíveis. Pedir uma permissão ainda não decidida falha sem gravar
 * resposta nenhuma (o usuário decide quando reabrir o app).
 */
class DetachedHost(private val onGone: () -> Unit) : RunnerHost {
    private fun unavailable(): Nothing =
        throw BridgeException("unavailable_background", "Indisponível com o app fechado: reabra o app para fazer isso")

    override suspend fun ask(app: AppEntity, perm: QuilPermission, declared: Boolean): PromptResult = unavailable()
    override fun requestAndroidPermissions(perms: List<String>, requireAll: Boolean, cb: (Boolean) -> Unit) = cb(false)
    override fun launchFileChooser(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean {
        callback.onReceiveValue(null)
        return true
    }
    override suspend fun pickFiles(mimeTypes: List<String>, multiple: Boolean): List<Uri> = unavailable()
    override suspend fun createDocument(name: String, mime: String): Uri? = unavailable()
    override suspend fun pickFolder(): Uri? = unavailable()
    override suspend fun takePicture(output: Uri): Boolean = unavailable()
    override fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mime: String?) = Unit
    override fun notifyBlocked(message: String, offerSettings: Boolean) = Unit
    override fun showMessage(message: String) = Unit
    override fun setKeepScreenOn(on: Boolean) = Unit
    override fun setOrientation(mode: String): Boolean = false
    override fun setImmersive(on: Boolean) = Unit
    override fun shareText(text: String?, url: String?): Boolean = false
    override fun openSpecialAccessSettings(kind: SpecialAccess) = Unit
    override val hostActivity: Activity? get() = null
    override suspend fun startForResult(intent: Intent): ActivityResultData = unavailable()
    override suspend fun confirm(title: String, message: String, confirmLabel: String): Boolean = false
    override fun printPage(jobName: String): Boolean = false
    override suspend fun captureScreen(): android.graphics.Bitmap? = null
    override fun openExternal(uri: Uri) = Unit
    override fun onProgress(percent: Int) = Unit
    override fun onHistoryChanged(canGoBack: Boolean) = Unit
    override fun onMainFrameError(description: String) = Unit
    override fun onRenderProcessGone(crashed: Boolean) = onGone()
    override fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback) = callback.onCustomViewHidden()
    override fun hideCustomView() = Unit
}

/**
 * Apps que o usuário autorizou a continuar rodando depois de fechados: a sessão inteira (WebView, página, Linux
 * interno, servidores) fica guardada aqui e volta para a tela quando o app é reaberto. Há no máximo uma por app, e
 * ela é destruída quando o usuário toca em Parar, revoga `background`, atualiza ou remove o app.
 *
 * Use só na thread principal.
 */
class RetainedSessions(
    private val appContext: Context,
    private val repo: AppRepository,
    private val keeper: BackgroundKeeper,
    private val scope: CoroutineScope,
) {
    /** Uma sessão que pode sair de uma tela e voltar. [updatedAt] é a versão do app que ela carregou. */
    class Entry(val session: PageSession, val host: SwappableHost, val context: MutableContextWrapper, val updatedAt: Long) {
        internal var watcher: Job? = null
        internal var window: OffscreenWindow? = null

        internal fun leaveWindow() {
            window?.release()
            window = null
        }
    }

    private val detached = HashMap<String, Entry>()
    private val main = Handler(Looper.getMainLooper())

    init {
        // Parar na notificação, revogar a permissão ou remover o app: o keeper avisa de qualquer thread.
        keeper.onStopRetaining = { ids -> main.post { ids.forEach(::destroy) } }
    }

    fun isDetached(appId: String) = appId in detached

    /** A sessão guardada deste app, se ainda for da mesma versão. Quem recebe passa a ser o dono dela. */
    fun take(appId: String, updatedAt: Long): Entry? {
        val entry = detached.remove(appId) ?: return null
        entry.watcher?.cancel()
        entry.leaveWindow()
        if (entry.updatedAt != updatedAt) {
            entry.session.destroy()
            return null
        }
        return entry
    }

    /** A tela fechou, mas o app continua. */
    fun keep(appId: String, entry: Entry) {
        destroy(appId)
        val view = entry.session.view
        (view.parent as? ViewGroup)?.removeView(view)
        entry.context.baseContext = appContext // não segura a Activity que está morrendo
        entry.host.current = DetachedHost { destroy(appId) }
        // sem tela visível, o Android não pode tratar o processo da página como descartável
        entry.session.keepAlive()
        entry.window = OffscreenWindow.show(appContext, view)?.also { entry.context.baseContext = it.context }
        detached[appId] = entry
        // app atualizado ou removido enquanto está fechado: o código antigo não continua rodando
        entry.watcher = scope.launch(Dispatchers.Main) {
            repo.observe(appId).collect { app -> if (app == null || app.updatedAt != entry.updatedAt) destroy(appId) }
        }
    }

    fun destroy(appId: String) {
        val entry = detached.remove(appId) ?: return
        entry.watcher?.cancel()
        entry.leaveWindow()
        entry.session.destroy()
    }
}
