package com.santiovox.quilproduction.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.exporter.ExportIo
import com.santiovox.quilproduction.perf.DeviceCheck
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** V5 AD-05: confere o que funciona neste aparelho, prova por prova, e exporta a ficha. */
@Composable
fun DeviceCheckScreen(onBack: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val colors = LocalStatusColors.current
    var fresh by remember { mutableStateOf<JSONObject?>(null) }; val saved by produceState<JSONObject?>(null) { value = withContext(Dispatchers.IO) { DeviceCheck.last(c) } }
    var job by remember { mutableStateOf<Job?>(null) }; var at by remember { mutableStateOf(0 to "") }; var bad by remember { mutableStateOf<String?>(null) }
    val sheet = fresh ?: saved; val old = sheet != null && sheet.getJSONObject("quil").getInt("code") != BuildConfig.VERSION_CODE
    fun start() { bad = null; at = 0 to ""; job = scope.launch { try { fresh = DeviceCheck.run(c) { n, t -> at = n to t } } catch (e: CancellationException) { throw e } catch (e: Exception) { bad = "A conferência parou: ${e.message}" } finally { job = null } } }
    Page("Conferir este aparelho", onBack) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Group {
                Line(android.os.Build.MANUFACTURER.replaceFirstChar { it.uppercase() } + " " + android.os.Build.MODEL, icon = if (DeviceCheck.emulator()) QIcons.Monitor else QIcons.Smartphone,
                    note = "Android ${android.os.Build.VERSION.RELEASE}" + (if (DeviceCheck.emulator()) ", num emulador: vale para o programa, não para um aparelho de verdade." else "."))
                Column(Modifier.padding(16.dp, 4.dp, 16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (job != null) {
                        LinearProgressIndicator({ at.first / DeviceCheck.count.toFloat() }, Modifier.fillMaxWidth())
                        Text(if (at.second.isEmpty()) "Preparando" else at.second, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                        Button({ job?.cancel() }) { Text("Parar") }
                    } else {
                        if (sheet == null) Text("O Quil testa cada motor aqui, com contas de verdade: rede neural, placa gráfica, Linux, voz, cofre. Leva até um minuto e nada sai do aparelho.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        else Text((if (old) "Ficha de outra versão do Quil, feita " else "Conferido ") + ago(sheet.getLong("at")) + ".", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(::start) { Text(if (sheet == null) "Conferir agora" else "Conferir de novo") }
                    }
                }
            }
            bad?.let { Notice(it, bad = true, icon = QIcons.TriangleAlert) }
            if (sheet != null && job == null) {
                DeviceCheck.items(sheet).groupBy { it.getString("group") }.forEach { (g, l) ->
                    GroupTitle(g)
                    Group { l.forEach { o -> val s = DeviceCheck.state(o)
                        Line(o.getString("title"), note = o.getString("text"), trailing = { StatusTag(s.label, when (s) { DeviceCheck.State.OK -> colors.good; DeviceCheck.State.FAILED -> colors.bad; else -> MaterialTheme.colorScheme.outline }) }) } }
                }
                GroupTitle("Só uma pessoa confere")
                Group { Line("O que ficou fora desta ficha", note = DeviceCheck.BY_HAND.joinToString("\n")) }
                GroupTitle("Ficha")
                Group {
                    Line("Exportar", icon = QIcons.Share2, note = "Arquivo com as medidas, a versão do Quil e a dos motores. Sem número de série, contas nem nomes dos seus apps.", onClick = {
                        scope.launch { runCatching { val f = withContext(Dispatchers.IO) { File(c.cacheDir, "export/ficha-do-aparelho.json").apply { parentFile!!.mkdirs(); writeText(sheet.toString(2)) } }; ExportIo.share(c, f, "application/json") }.onFailure { bad = "Não foi possível exportar: ${it.message}" } }
                    })
                    Line("Copiar como texto", icon = QIcons.Copy, onClick = { c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Ficha do aparelho", DeviceCheck.text(sheet))); Toast.makeText(c, "Copiado", Toast.LENGTH_SHORT).show() })
                }
            }
        }
    }
}
