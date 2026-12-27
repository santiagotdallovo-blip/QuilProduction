package com.santiovox.quilproduction.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.webkit.WebView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeMethods
import com.santiovox.quilproduction.runtime.DebugRecorder
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Modo depuração por app (liga o botão 🐞 na tela do app). */
class DebugSettings(context: Context) {
    private val prefs = context.getSharedPreferences("quil-debug", Context.MODE_PRIVATE)
    fun isEnabled(appId: String) = prefs.getBoolean(appId, false)
    fun setEnabled(appId: String, on: Boolean) = prefs.edit().putBoolean(appId, on).apply()
}

/** Texto do relatório para a IA que fez o app. */
suspend fun debugReport(context: Context, app: AppEntity): String {
    val container = context.container
    val webViewVersion = WebView.getCurrentWebViewPackage()?.versionName ?: "?"
    val states = app.declaredPermissions.sorted().joinToString(", ") { id ->
        "$id=${QuilPermission.fromId(id)?.let { app.stateOf(it).name.lowercase() } ?: "?"}"
    }
    val header = listOf(
        "App" to "${app.name} ${app.version} (${app.manifestId}), ${if (app.isBundle) "pacote .quil" else "arquivo .html"}",
        "Quil SDK" to BridgeMethods.SDK_VERSION,
        "Aparelho" to "${Build.MANUFACTURER} ${Build.MODEL}, Android API ${Build.VERSION.SDK_INT}, WebView $webViewVersion",
        "Permissões declaradas" to states.ifEmpty { "nenhuma" },
        "Runtimes" to app.runtimes.joinToString(", ").ifEmpty { "nenhum" },
    )
    val clock = SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT)
    val activity = container.audit.read(app.id).map { "${clock.format(Date(it.optLong("t")))} ${it.optString("type")} ${it.optString("detail")}" }
    return DebugRecorder.report(header, container.debug.events(app.id), activity)
}

fun copyText(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text.take(400_000)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugPanel(app: AppEntity, onDismiss: () -> Unit, onReload: () -> Unit) {
    val context = LocalContext.current
    val container = context.container
    val revision by container.debug.revision.collectAsStateWithLifecycle()
    var filter by remember { mutableStateOf("todos") }
    var remote by remember { mutableStateOf(DebugRemote.enabled) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val all = remember(revision, app.id) { container.debug.events(app.id) }
    val shown = remember(all, filter) {
        when (filter) {
            "erros" -> all.filter { it.level == "error" }
            "ponte" -> all.filter { it.kind == "call" }
            "rede" -> all.filter { it.kind == "net" || it.kind == "load" }
            "console" -> all.filter { it.kind == "console" || it.kind == "error" }
            else -> all
        }.asReversed()
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.focusOutline().guideKey().padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Depuração", style = MaterialTheme.typography.titleLarge)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("todos", "erros", "ponte", "rede", "console").forEach { f ->
                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.replaceFirstChar { it.uppercase() }) })
                }
            }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { scope.launch { copyText(context, "Relatório Quil", debugReport(context, app)); message = "Relatório copiado" } }) { Text("Copiar para a IA") }
                OutlinedButton(onClick = { container.debug.clear(app.id) }) { Text("Limpar") }
                OutlinedButton(onClick = onReload) { Text("Recarregar") }
            }
            Group { SwitchLine("Inspeção pelo computador", remote, { remote = it; DebugRemote.set(it) }, QIcons.MonitorSmartphone, "Em chrome://inspect. Vale para todos os apps, até fechar o Quil.") }
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                items(shown) { e ->
                    val color = when (e.level) { "error" -> MaterialTheme.colorScheme.error; "warn" -> LocalStatusColors.current.warn; else -> MaterialTheme.colorScheme.onSurface }
                    Text(
                        "${SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(Date(e.t))} ${e.kind} ${e.text}",
                        color = color, fontFamily = FontFamily.Monospace, fontSize = 12.sp, modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}

/** A inspeção remota do WebView é global no processo: liga/desliga para todos os apps abertos. */
object DebugRemote {
    @Volatile
    var enabled = com.santiovox.quilproduction.BuildConfig.DEBUG
        private set

    fun set(on: Boolean) {
        enabled = on
        if (!com.santiovox.quilproduction.runtime.WebViewFactory.fallsHere()) WebView.setWebContentsDebuggingEnabled(on)
    }
}
