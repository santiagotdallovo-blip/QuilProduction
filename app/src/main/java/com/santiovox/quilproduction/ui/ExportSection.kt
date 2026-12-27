package com.santiovox.quilproduction.ui

import androidx.compose.material3.Button
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.exporter.CleanExport
import com.santiovox.quilproduction.exporter.ExportIo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Detalhes > "Exportar app sem dados" (V5 item 02): o app para distribuir, sem nada do uso (arquivos, bancos, segredos, registros,
 * permissões). Não é backup: backup leva dados. A prévia mostra o tamanho, os endereços externos citados no código e os possíveis
 * segredos embutidos (tipo e linha, nunca o valor) antes de qualquer arquivo ser gravado.
 */
@Composable
fun ExportSection(app: AppEntity) {
    val context = LocalContext.current
    val repo = context.container.repository
    val scope = rememberCoroutineScope()
    var preview by remember { mutableStateOf<CleanExport.Preview?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var understood by remember { mutableStateOf(false) }
    var asZip by remember { mutableStateOf(false) }
    val cancel = remember { AtomicBoolean(false) }

    fun fail(t: Throwable) {
        message = when (t) {
            is CleanExport.Cancelled -> "Exportação cancelada. Nada foi gravado."
            is CleanExport.NotEnoughSpace -> t.message
            else -> "Não foi possível exportar: ${t.message ?: t.javaClass.simpleName}. Nenhum arquivo parcial foi deixado."
        }
    }

    fun refresh(zip: Boolean) {
        scope.launch {
            working = "Lendo o pacote…"
            val r = withContext(Dispatchers.IO) { runCatching { CleanExport.preview(repo, app, zip) } }
            working = null
            r.onSuccess { preview = it }.onFailure { fail(it) }
        }
    }

    // um seletor por tipo: o Android escolhe o tipo do arquivo pelo MIME informado ao criar o documento
    fun onPicked(uri: Uri?) {
        if (uri == null) return
        cancel.set(false)
        scope.launch {
            working = "Montando e conferindo o arquivo…"
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val built = ExportIo.build(context, repo, app, asZip) { cancel.get() }
                    try {
                        ExportIo.saveTo(context, built.file, uri) { cancel.get() }
                        built
                    } finally {
                        ExportIo.clearWork(context)
                    }
                }
            }
            working = null
            r.onSuccess { message = "Salvo (${formatSize(it.bytes)}, ${it.entries} arquivo${if (it.entries == 1) "" else "s"}). Conferido: os mesmos nomes e bytes do pacote instalado."; preview = null }
                .onFailure { fail(it) }
        }
    }
    val saveHtml = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("text/html")) { onPicked(it) }
    val saveQuil = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/octet-stream")) { onPicked(it) }
    val saveZip = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/zip")) { onPicked(it) }

    Button(
        onClick = { message = null; understood = false; refresh(asZip) },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("Exportar app sem dados") }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }

    val p = preview
    if (p != null || working != null) {
        AlertDialog(
            onDismissRequest = { if (working == null) preview = null },
            title = { Text("Exportar app sem dados") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    working?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (p != null) {
                        val plan = p.plan
                        Text(
                            "${plan.fileName} · ${plan.items.size} arquivo${if (plan.items.size == 1) "" else "s"} · ${formatSize(plan.rawBytes)} sem compactar" +
                                if (plan.single) " · HTML único" else " · pacote",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text("Leva só o que veio no pacote deste app: manifesto, código, ícones, imagens e as bibliotecas incluídas.", style = MaterialTheme.typography.bodySmall)
                        Text("Não leva:\n" + p.notIncluded.joinToString("\n") { "• $it" }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        plan.signatureNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                        if (!plan.single) {
                            Row(
                                Modifier.fillMaxWidth().toggleable(value = asZip, role = Role.Checkbox, onValueChange = { asZip = it; refresh(it) }).padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = asZip, onCheckedChange = null)
                                Text("Extensão .zip em vez de .quil (os mesmos bytes)", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (p.external.isNotEmpty()) {
                            Text(
                                "Endereços externos citados no código (podem precisar de internet onde for aberto):\n" +
                                    p.external.take(10).joinToString("\n") { "• ${it.host} (${it.files.size} arquivo${if (it.files.size == 1) "" else "s"})" } +
                                    if (p.external.size > 10) "\n• … e mais ${p.external.size - 10}" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (p.licenseNotes.isNotEmpty()) Text("Licenças:\n" + p.licenseNotes.joinToString("\n") { n -> "• $n" }, style = MaterialTheme.typography.bodySmall)
                        if (p.scanLimited) Text("Alguns arquivos grandes não foram lidos na busca por segredos.", style = MaterialTheme.typography.bodySmall)
                        if (p.secrets.isNotEmpty()) {
                            Text(
                                "Possíveis segredos embutidos no código (tipo e linha; o valor não é mostrado). Quem receber o arquivo os verá:\n" +
                                    p.secrets.take(10).joinToString("\n") { "• ${it.file}:${it.line} — ${it.kind}" } +
                                    if (p.secrets.size > 10) "\n• … e mais ${p.secrets.size - 10}" else "",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                            )
                            Row(
                                Modifier.fillMaxWidth().toggleable(value = understood, role = Role.Checkbox, onValueChange = { understood = it }).padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(checked = understood, onCheckedChange = null)
                                Text("Entendi: exportar mesmo assim", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                val ready = p != null && working == null && (p.secrets.isEmpty() || understood)
                Row {
                    TextButton(enabled = ready, onClick = {
                        val plan = p!!.plan
                        when {
                            plan.single -> saveHtml.launch(plan.fileName)
                            asZip -> saveZip.launch(plan.fileName)
                            else -> saveQuil.launch(plan.fileName)
                        }
                    }) { Text("Salvar…") }
                    TextButton(enabled = ready, onClick = {
                        cancel.set(false)
                        scope.launch {
                            working = "Montando e conferindo o arquivo…"
                            val r = withContext(Dispatchers.IO) { runCatching { ExportIo.build(context, repo, app, asZip) { cancel.get() } } }
                            working = null
                            // a folha de compartilhamento lê o arquivo depois; ele fica no cache/export e é apagado na próxima exportação
                            r.onSuccess { ExportIo.share(context, it.file, p!!.plan.mime); preview = null }.onFailure { fail(it) }
                        }
                    }) { Text("Compartilhar") }
                }
            },
            dismissButton = {
                TextButton(onClick = { if (working != null) cancel.set(true) else preview = null }) { Text(if (working != null) "Cancelar exportação" else "Fechar") }
            },
        )
    }
}
