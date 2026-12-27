package com.santiovox.quilproduction.runtime

import android.net.Uri
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Resultado de [RunnerHost.startForResult]. */
class ActivityResultData(val resultCode: Int, val data: android.content.Intent?)

/** O que o WebView e a ponte precisam da tela que os hospeda (a RunnerActivity). Chamado na thread principal. */
interface RunnerHost : PermissionPrompter {
    /** Pede permissões de execução do Android. [cb] recebe true se o necessário foi concedido. */
    fun requestAndroidPermissions(perms: List<String>, requireAll: Boolean, cb: (Boolean) -> Unit)

    /** Abre o seletor de arquivos do Android. Devolve false se não conseguiu abrir. */
    fun launchFileChooser(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean

    /** Seletor de documentos (SAF) para a ponte. Lista vazia = o usuário cancelou. */
    suspend fun pickFiles(mimeTypes: List<String>, multiple: Boolean): List<Uri>

    /** Diálogo "salvar como" (SAF). null = o usuário cancelou. */
    suspend fun createDocument(name: String, mime: String): Uri?

    /** Seletor de pasta (SAF): o endereço da árvore, ou null se o usuário cancelou. */
    suspend fun pickFolder(): Uri?

    /** Abre a câmera do sistema e grava a foto em [output]. true se o usuário tirou a foto. */
    suspend fun takePicture(output: Uri): Boolean

    /** Download http(s) iniciado pela página (DownloadListener). */
    fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mime: String?)

    /** Avisa o usuário que algo foi bloqueado (e, opcionalmente, oferece abrir as Configurações do Android). */
    fun notifyBlocked(message: String, offerSettings: Boolean = false)

    /** A página pôs um elemento em tela cheia no próprio lugar (GeckoView; o WebView entrega a vista em [showCustomView]). */
    fun pageFullscreen(on: Boolean) = Unit

    /** Mensagem informativa (ex.: "Salvo em Download/App/arquivo"). */
    fun showMessage(message: String)

    // ---- V2: controle da janela do app (jogos, kiosks, apps imersivos)
    fun setKeepScreenOn(on: Boolean)

    /** "auto" | "portrait" | "landscape" | "portrait-reverse" | "landscape-reverse" | "sensor" */
    fun setOrientation(mode: String): Boolean
    fun setImmersive(on: Boolean)

    /** Política de janela em vigor (tela cheia e zoom: o que vale e de onde vem); null onde não há janela de app. */
    fun windowInfo(): org.json.JSONObject? = null

    /** Janela compacta: aplica [params] e, com [enter], entra nela agora. false = o Android recusou, ou não há tela (janela flutuante). */
    fun pictureInPicture(params: android.app.PictureInPictureParams, enter: Boolean, auto: Boolean): Boolean = false

    /** Abre o seletor de compartilhamento do Android com texto e/ou link. */
    fun shareText(text: String?, url: String?): Boolean

    /** Abre a tela de Configurações do Android onde o usuário libera o acesso especial. */
    fun openSpecialAccessSettings(kind: com.santiovox.quilproduction.permissions.SpecialAccess)

    // ---- V3: ações que precisam de uma tela de verdade
    /** Activity que hospeda o app; null na janela flutuante (NFC, impressão e seletores não funcionam lá). */
    val hostActivity: android.app.Activity?

    /** Abre uma tela do Android e espera o resultado (seletor de contato, ativar Bluetooth, editar evento...). */
    suspend fun startForResult(intent: android.content.Intent): ActivityResultData

    /** Confirmação extra, em linguagem clara, de uma ação concreta (além da permissão). */
    suspend fun confirm(title: String, message: String, confirmLabel: String = "Permitir"): Boolean

    /** Nexus: pergunta ao usuário qual app deve atender uma ferramenta. null = cancelou, ou não há tela para perguntar (janela flutuante, app fechado). */
    suspend fun chooseTool(req: com.santiovox.quilproduction.nexus.ChoiceRequest): com.santiovox.quilproduction.nexus.Choice? = null

    /** `Quil.login`: escolher ou criar um perfil. null = cancelou, ou não há tela para perguntar. */
    suspend fun login(req: com.santiovox.quilproduction.accounts.LoginRequest): com.santiovox.quilproduction.accounts.LoginAnswer? = null

    /** Abre o diálogo de impressão do Android com a página atual. */
    fun printPage(jobName: String): Boolean

    /** Imagem do que o app mostra agora (só a área do próprio app). null se não for possível. */
    suspend fun captureScreen(): android.graphics.Bitmap?

    /** Formulário nativo de feedback (Quil.feedback.open). null = cancelado. */
    suspend fun openFeedback(appName: String, prefill: FeedbackInput): FeedbackInput? {
        val a = hostActivity ?: throw BridgeException("unsupported", "O formulário de feedback precisa da tela do app (não na janela flutuante): use Quil.feedback.send")
        return FeedbackDialog.show(a, appName, prefill, canCapture = true)
    }

    fun openExternal(uri: Uri)
    fun onProgress(percent: Int)
    fun onHistoryChanged(canGoBack: Boolean)
    fun onMainFrameError(description: String)
    fun onRenderProcessGone(crashed: Boolean)
    fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback)
    fun hideCustomView()
}

suspend fun RunnerHost.requestPermissions(perms: List<String>, requireAll: Boolean = true): Boolean =
    suspendCancellableCoroutine { c ->
        requestAndroidPermissions(perms, requireAll) { if (c.isActive) c.resume(it) }
    }
