package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.View
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission

/** O que uma página fora da Activity (janela flutuante ou elemento sobre outros apps) consegue e não consegue fazer. [onGone]: a página morreu. */
class FloatingHost(private val context: Context, private val app: AppEntity, private val onGone: () -> Unit) : RunnerHost {
    private fun unavailable(): Nothing = throw BridgeException("unavailable_floating", "Indisponível na janela flutuante: abra o app inteiro no Quil (botão de abrir, na barra da janela)")
    private fun toast(msg: String) = Toast.makeText(context.applicationContext, msg, Toast.LENGTH_LONG).show()

    override fun requestAndroidPermissions(perms: List<String>, requireAll: Boolean, cb: (Boolean) -> Unit) {
        fun has(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
        val ok = if (requireAll) perms.all(::has) else perms.any(::has)
        if (!ok) toast("Abra «${app.name}» no Quil para conceder essa permissão do Android.")
        cb(ok)
    }

    override fun launchFileChooser(params: WebChromeClient.FileChooserParams, callback: ValueCallback<Array<Uri>>): Boolean {
        callback.onReceiveValue(null)
        toast("Seletor de arquivos indisponível na janela flutuante.")
        return true
    }

    override suspend fun pickFiles(mimeTypes: List<String>, multiple: Boolean): List<Uri> = unavailable()
    override suspend fun createDocument(name: String, mime: String): Uri? = unavailable()
    override suspend fun pickFolder(): Uri? = unavailable()
    override suspend fun takePicture(output: Uri): Boolean = unavailable()
    override fun startDownload(url: String, userAgent: String?, contentDisposition: String?, mime: String?) =
        toast("Download direto não é suportado.")

    override fun notifyBlocked(message: String, offerSettings: Boolean) = toast(message)
    override fun showMessage(message: String) = toast(message)

    // Uma janela flutuante não tem como mostrar o diálogo de permissão: nega só desta vez e avisa onde decidir.
    override suspend fun ask(app: AppEntity, perm: QuilPermission, declared: Boolean): com.santiovox.quilproduction.permissions.PromptResult {
        toast("«${app.name}» quer usar ${perm.title}. Abra o app inteiro no Quil (botão de abrir, na barra da janela) para decidir.")
        return com.santiovox.quilproduction.permissions.PromptResult.DENY_ONCE
    }

    override val hostActivity: android.app.Activity? get() = null
    override suspend fun startForResult(intent: Intent): ActivityResultData = unavailable()
    override suspend fun confirm(title: String, message: String, confirmLabel: String): Boolean {
        toast("«${app.name}»: abra o app inteiro no Quil (botão de abrir, na barra da janela) para confirmar \"$title\".")
        return false
    }
    override fun printPage(jobName: String): Boolean = false
    override suspend fun captureScreen(): android.graphics.Bitmap? = null

    override fun setKeepScreenOn(on: Boolean) = Unit
    override fun setOrientation(mode: String): Boolean = false
    override fun setImmersive(on: Boolean) = Unit
    override fun shareText(text: String?, url: String?): Boolean {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, listOfNotNull(text, url).joinToString("\n"))
        return runCatching {
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }

    override fun openSpecialAccessSettings(kind: com.santiovox.quilproduction.permissions.SpecialAccess) =
        toast("Abra o app inteiro no Quil para liberar este acesso especial do Android.")

    override fun openExternal(uri: Uri) {
        if (uri.scheme !in setOf("http", "https", "mailto", "tel")) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    override fun onProgress(percent: Int) = Unit
    override fun onHistoryChanged(canGoBack: Boolean) = Unit
    override fun onMainFrameError(description: String) = toast("Não foi possível carregar o app.")
    override fun onRenderProcessGone(crashed: Boolean) { toast("A página foi encerrada."); onGone() }
    override fun showCustomView(view: View, callback: WebChromeClient.CustomViewCallback) = callback.onCustomViewHidden()
    override fun hideCustomView() = Unit
}
