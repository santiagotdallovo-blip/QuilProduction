@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.backup.BackupException
import com.santiovox.quilproduction.backup.EcosystemBackup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ajustes > Backup e restauração (V5 §48–50): `.quilbackup` com tudo o que o Quil guarda. */
@Composable
fun BackupSection() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var withPackages by remember { mutableStateOf(false) }
    var withSecrets by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var bytes by remember { mutableLongStateOf(0L) }
    var status by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<String?>(null) }
    var askRestorePassword by remember { mutableStateOf<Uri?>(null) }
    var confirmRestart by remember { mutableStateOf<String?>(null) }
    var cancel by remember { mutableStateOf(false) }

    val create = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; cancel = false; bytes = 0; status = "Exportando…"
        scope.launch {
            val pw = password.takeIf { it.isNotEmpty() }?.toCharArray()
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    c.contentResolver.openOutputStream(uri, "wt")!!.use { out ->
                        EcosystemBackup.export(c, out, pw, EcosystemBackup.Options(includeLinuxPackages = withPackages, includeSecrets = withSecrets && pw != null),
                            cancelled = { cancel }) { bytes = it }
                    }
                }
            }
            pw?.fill(' ')
            busy = false
            result.onSuccess { r ->
                status = "Backup pronto: ${r.files} arquivos, ${formatSize(r.bytes)}, ${if (pw != null) "fechado com a sua senha" else "sem senha"}."
                report = "Ficou de fora:\n" + r.omitted.joinToString("\n") { "• ${it.first}: ${it.second}" } +
                    (if (r.notes.isNotEmpty()) "\n\nAvisos:\n" + r.notes.joinToString("\n") { "• $it" } else "")
            }.onFailure { e ->
                runCatching { android.provider.DocumentsContract.deleteDocument(c.contentResolver, uri) }
                status = if (e is EcosystemBackup.Cancelled) "Exportação cancelada (arquivo apagado)." else "Falhou: ${e.message}"
            }
        }
    }
    val open = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenOne()) { uri -> if (uri != null) askRestorePassword = uri }

    GroupTitle("Levar tudo num arquivo")
    Group {
        Column(Modifier.padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Apps, dados, bancos, configurações, telas iniciais, projetos do agente e o Linux de cada app. No fim, um relatório diz o que ficou de fora e por quê.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(password, { password = it }, label = { Text("Senha do backup") }, supportingText = { Text("Recomendado. Sem ela, quem pegar o arquivo lê tudo. Se você esquecer, não há como abrir.") }, singleLine = true, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        }
        CheckLine("Incluir segredos dos apps", withSecrets && password.isNotEmpty(), { withSecrets = it }, "Chaves guardadas e bancos cifrados. Só com senha.", password.isNotEmpty())
        CheckLine("Incluir os pacotes do Linux", withPackages, { withPackages = it }, "Deixa o arquivo grande. Eles podem ser baixados de novo.")
        if (busy) Column(Modifier.padding(16.dp, 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(verticalAlignment = Alignment.CenterVertically) { Text("${status.orEmpty()} ${formatSize(bytes)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium); TextButton(onClick = { cancel = true }) { Text("Cancelar") } }
        } else androidx.compose.foundation.layout.FlowRow(Modifier.padding(16.dp, 8.dp, 16.dp, 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            androidx.compose.material3.Button({ create.launch("quil-" + SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.ROOT).format(Date()) + ".quilbackup") }) { Text("Criar o backup") }
            androidx.compose.material3.OutlinedButton({ open.launch(arrayOf("*/*")) }) { Text("Restaurar um backup") }
        }
    }
    if (!busy) status?.let { Notice(it, bad = it.startsWith("Falhou") || it.startsWith("Não restaurei")) }
    val paused = remember(status) { EcosystemBackup.pausedSchedules(c) }
    if (paused > 0 || EcosystemBackup.hasRollback(c)) Group {
        if (paused > 0) Line(com.santiovox.quilproduction.desk.FileDesk.count(paused, "agendamento pausado", "agendamentos pausados"), icon = QIcons.Clock, note = "Vieram do backup e não disparam até você reativar.", trailing = {
            RowMenu("agendamentos pausados", RowAction("Reativar", QIcons.Play) { EcosystemBackup.resumeSchedules(c); status = "Agendamentos reativados." },
                RowAction("Descartar", QIcons.Trash2, "Descartar os agendamentos?" to "Os agendamentos que vieram do backup são apagados e não disparam mais.") { EcosystemBackup.discardSchedules(c); status = "Agendamentos restaurados descartados." })
        })
        if (EcosystemBackup.hasRollback(c)) Line("Última restauração", icon = QIcons.History, note = "O Quil guardou como tudo estava antes dela.", trailing = {
            RowMenu("última restauração",
                RowAction("Desfazer", QIcons.Undo2, "Desfazer a restauração?" to "O Quil reinicia e volta a ser como era antes. O que você fez depois dela se perde.") { EcosystemBackup.scheduleUndo(c); EcosystemBackup.restartQuil(c) },
                RowAction("Apagar a cópia anterior", QIcons.Trash2, "Apagar a cópia anterior?" to "Sem ela, não dá mais para desfazer a última restauração. Os apps e dados de agora continuam como estão.") { EcosystemBackup.discardRollback(c); status = "Cópia anterior apagada." })
        })
    }

    askRestorePassword?.let { uri ->
        var pw by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { askRestorePassword = null },
            title = { Text("Restaurar backup") },
            text = {
                Column {
                    Text("O arquivo é conferido inteiro antes de qualquer mudança. Depois, o Quil reinicia e troca todos os dados de agora " +
                        "pelos do backup. Os de agora ficam guardados, para você poder desfazer.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(pw, { pw = it }, label = { Text("Senha (se tiver)") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    askRestorePassword = null; busy = true; status = "Conferindo o backup…"
                    scope.launch {
                        val chars = pw.takeIf { it.isNotEmpty() }?.toCharArray()
                        val r = withContext(Dispatchers.IO) {
                            runCatching { c.contentResolver.openInputStream(uri)!!.use { EcosystemBackup.stageRestore(c, it, chars) { cancel } } }
                        }
                        chars?.fill(' ')
                        busy = false
                        r.onSuccess { s ->
                            val avisos = buildList {
                                if (s.optBoolean("schedulesPaused")) add("Os agendamentos voltam pausados: reative em Ajustes.")
                                s.optInt("nexusNetworkReset").takeIf { it > 0 }?.let { add("$it escolha(s) de ferramenta entre apps que mandavam dados para a internet vão perguntar de novo.") }
                                if (s.optBoolean("nexusCatalogReset")) add("O catálogo de ferramentas na .skill externa volta desligado.")
                                if (s.optBoolean("nexusStateDropped")) add("As escolhas de ferramentas entre apps estavam ilegíveis e recomeçam do zero.")
                            }
                            confirmRestart = "Backup conferido: ${s.optInt("files")} arquivos, ${formatSize(s.optLong("bytes"))}, Quil ${s.optString("sdk")}.\n\n" +
                                avisos.joinToString("") { "• $it\n" } + (if (avisos.isEmpty()) "" else "\n") +
                                "Reiniciar agora e substituir os dados atuais?"
                        }.onFailure { e -> status = if (e is BackupException) "Não restaurei: ${e.message}" else "Não restaurei: ${e.message}" }
                    }
                }) { Text("Conferir") }
            },
            dismissButton = { TextButton(onClick = { askRestorePassword = null }) { Text("Cancelar") } },
        )
    }
    confirmRestart?.let { msg ->
        AlertDialog(
            onDismissRequest = { confirmRestart = null },
            title = { Text("Substituir tudo?") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { EcosystemBackup.restartQuil(c) }) { Text("Reiniciar e restaurar") } },
            dismissButton = { TextButton(onClick = { confirmRestart = null; EcosystemBackup.cancelPending(c); status = "Restauração cancelada." }) { Text("Cancelar") } },
        )
    }
    report?.let { r ->
        AlertDialog(
            onDismissRequest = { report = null },
            title = { Text("Relatório do backup") },
            text = { Text(r, Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { report = null }) { Text("OK") } },
        )
    }
}
