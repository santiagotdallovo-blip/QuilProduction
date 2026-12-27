package com.santiovox.quilproduction

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.santiovox.quilproduction.runtime.FileInbox
import com.santiovox.quilproduction.runtime.Pairing
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.ui.firstFocus
import com.santiovox.quilproduction.ui.isTelevision
import com.santiovox.quilproduction.ui.qr
import kotlinx.coroutines.delay
import java.io.File
import com.santiovox.quilproduction.runtime.wipe

/**
 * Devolve arquivos como o seletor do Android devolveria, mas recebidos pela rede local: o celular ou o computador abre o endereço da tela no
 * navegador e envia. É o que a Android TV usa no lugar do seletor que ela não tem, e serve em qualquer aparelho (menu > Receber de outro aparelho).
 */
class ReceiveFilesActivity : ComponentActivity() {
    internal var inbox: FileInbox? = null; private set
    private var changes by mutableIntStateOf(0)
    private val guide = com.santiovox.quilproduction.window.GuideGesture { HubActivity.open(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        if (intent.action == ACTION_SAVE) { saveInDownloads(); return finish() }
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val multiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
        val dir = File(cacheDir, "recebidos").apply { mkdirs() }
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 60 * 60_000L }?.forEach { it.wipe() }
        inbox = runCatching { FileInbox(dir, multiple) { runOnUiThread { changes++ } }.start() }.getOrNull()
        setContent { QuilTheme { Screen(multiple) } }
    }

    override fun onDestroy() { inbox?.close(); super.onDestroy() }

    @SuppressLint("RestrictedApi") // Activity.dispatchKeyEvent é público; a restrição é da sobrescrita do androidx
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = guide.onKey(event) || com.santiovox.quilproduction.window.GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }

    private fun deliver() {
        val uris = inbox?.items.orEmpty().filter { it.done }.map { FileProvider.getUriForFile(this, "$packageName.fileprovider", it.file) }
        if (uris.isEmpty()) return
        val clip = ClipData.newRawUri("", uris[0]).also { c -> uris.drop(1).forEach { c.addItem(ClipData.Item(it)) } }
        setResult(RESULT_OK, Intent().setData(uris[0]).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).also { it.clipData = clip })
        finish()
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Screen(multiple: Boolean) {
        val box = inbox
        var address by remember { mutableStateOf(Pairing.localAddress(this)?.hostAddress) }
        LaunchedEffect(Unit) { while (true) { delay(3_000); address = Pairing.localAddress(this@ReceiveFilesActivity)?.hostAddress } } // a rede pode chegar com a tela aberta
        val items = remember(changes) { box?.items.orEmpty().map { Triple(it.name, if (it.total == 0L) 1f else it.received.toFloat() / it.total, it.done) } }
        val ready = items.count { it.third }
        LaunchedEffect(changes) {
            if (!multiple && ready > 0) deliver()
            delay(15 * 60_000L); if (ready == 0) finish() // esquecida aberta: não fica com o servidor no ar nem com a tela acesa
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            val wide = maxWidth > 640.dp; val side = if (wide) minOf(240.dp, maxHeight * 0.45f) else minOf(240.dp, maxWidth * 0.7f)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(if (wide) 40.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(if (multiple) "Receber arquivos do celular ou do computador" else "Receber um arquivo do celular ou do computador", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onBackground)
                val url = if (address != null && box != null) "http://$address:${box.port}/${box.code}" else null
                if (url == null) Text("Ligue este aparelho ao Wi-Fi ou ao cabo de rede. O endereço aparece aqui.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                else if (wide) Row(horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) { Steps(url, Modifier.weight(1f)); Code(url, side) }
                else { Steps(url, Modifier.fillMaxWidth()); Code(url, side) }
                items.forEach { (name, part, done) ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (done) androidx.compose.material3.Icon(com.santiovox.quilproduction.ui.QIcons.Check, "Recebido", tint = MaterialTheme.colorScheme.primary)
                            Text(name, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground)
                        }
                        if (!done) LinearProgressIndicator(progress = { part }, modifier = Modifier.fillMaxWidth())
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (multiple && ready > 0) Button(enabled = items.all { it.third }, onClick = { deliver() }, modifier = Modifier.firstFocus(items.all { it.third })) { Text(if (ready == 1) "Continuar com 1 arquivo" else "Continuar com $ready arquivos") }
                    OutlinedButton(onClick = { finish() }, modifier = Modifier.firstFocus()) { Text("Cancelar") }
                }
            }
        }
    }

    @Composable
    private fun Steps(url: String, modifier: Modifier) = Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val on = MaterialTheme.colorScheme.onBackground
        Text("1. Conecte o outro aparelho à mesma rede.", style = MaterialTheme.typography.bodyLarge, color = on)
        Text("2. No navegador dele, abra este endereço, ou leia o QR com a câmera:", style = MaterialTheme.typography.bodyLarge, color = on)
        @Composable fun Address() = Text(url, style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
        if (isTelevision(this@ReceiveFilesActivity)) Address() else SelectionContainer { Address() }
        Text("3. Escolha o arquivo ou cole o código do app. Ele chega aqui.", style = MaterialTheme.typography.bodyLarge, color = on)
        Text("O envio passa pela sua rede sem cifra. Use uma rede em que você confia.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    private fun Code(url: String, side: Dp) = Image(remember(url) { qr(url).asImageBitmap() }, contentDescription = "QR do endereço", filterQuality = FilterQuality.None, modifier = Modifier.size(side))

    /** Sem a tela "salvar como" do Android: o arquivo nasce em Downloads/Quil (até o Android 9, na pasta do Quil) e quem pediu escreve nele. */
    private fun saveInDownloads() {
        val name = FileInbox.cleanName(intent.getStringExtra(Intent.EXTRA_TITLE).orEmpty()); val mime = intent.type?.takeIf { '*' !in it } ?: "application/octet-stream"
        val made: Pair<Uri, String>? = runCatching { create(this, name, mime) }.getOrNull()
        if (made == null) { Toast.makeText(this, "Não foi possível salvar: este aparelho não tem onde guardar o arquivo.", Toast.LENGTH_LONG).show(); return }
        Toast.makeText(this, "Este aparelho não tem seletor de arquivos. Salvo em ${made.second}.", Toast.LENGTH_LONG).show()
        setResult(RESULT_OK, Intent().setData(made.first).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
    }

    companion object {
        const val ACTION_SAVE = "com.santiovox.quilproduction.SALVAR_EM_DOWNLOADS"

        private fun create(c: Context, name: String, mime: String): Pair<Uri, String>? {
            if (Build.VERSION.SDK_INT >= 29) {
                val v = ContentValues().apply { put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, mime); put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Quil") }
                return c.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)?.let { it to "Downloads/Quil/$name" }
            }
            val dir = c.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return null
            var f = File(dir, name); var n = 1
            while (f.exists()) f = File(dir, "${name.substringBeforeLast('.')} (${n++})" + name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" })
            f.createNewFile()
            return FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", f) to f.path
        }
    }
}
