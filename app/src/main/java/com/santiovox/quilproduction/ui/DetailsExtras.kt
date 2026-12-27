package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppVersion
import com.santiovox.quilproduction.importer.PatchInstaller
import com.santiovox.quilproduction.importer.QuilPatchFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Modo depuração e relatório para a IA. */
@Composable
fun DebugSection(app: AppEntity) {
    val context = LocalContext.current
    val settings = context.container.debugSettings
    var on by remember(app.id) { mutableStateOf(settings.isEnabled(app.id)) }
    var copied by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    GroupTitle("Depuração")
    Group {
        SwitchLine("Botão de depuração no app", on, { on = it; settings.setEnabled(app.id, it) }, QIcons.Bug, "Abre o console, os erros, as chamadas ao Quil e a rede, com o app aberto.")
        Line("Copiar relatório de depuração", icon = QIcons.Copy, note = if (copied) "Relatório copiado: cole na IA que fez o app" else "Tudo que uma IA precisa para achar o defeito.", onClick = { scope.launch { copyText(context, "Relatório Quil", debugReport(context, app)); copied = true } })
    }
}

/** Versões guardadas a cada atualização, com restauração (só o código ou código e dados). */
@Composable
fun VersionsSection(app: AppEntity) {
    val context = LocalContext.current
    val versions = context.container.repository.versions
    val scope = rememberCoroutineScope()
    var list by remember(app.id) { mutableStateOf<List<AppVersion>>(emptyList()) }
    var ask by remember { mutableStateOf<Pair<AppVersion, Boolean>?>(null) }
    var error by remember { mutableStateOf("") }
    LaunchedEffect(app.id, app.updatedAt) { list = versions.list(app.id) }
    if (list.isEmpty()) return
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT) }
    GroupTitle("Versões guardadas")
    list.forEach { v ->
        Group {
            Column(Modifier.fillMaxWidth().padding(16.dp, 8.dp, 8.dp, 0.dp)) {
                Text("${v.name} · versão ${v.version}", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Guardada em ${fmt.format(Date(v.savedAt))} · ${formatSize(v.bytes)} · ${if (v.hasData) "com dados" else "só o código"}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row {
                    TextButton(onClick = { ask = v to false }) { Text("Restaurar código") }
                    if (v.hasData) TextButton(onClick = { ask = v to true }) { Text("Código e dados") }
                    ConfirmTextButton("Apagar", "Apagar a versão ${v.version}?", "Não dará mais para voltar a esta versão guardada. O app instalado continua como está.", danger = true) {
                        scope.launch { versions.delete(app.id, v.id); list = versions.list(app.id) }
                    }
                }
            }
        }
    }
    if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    ask?.let { (v, withData) ->
        AlertDialog(
            onDismissRequest = { ask = null },
            title = { Text("Voltar para a versão ${v.version}?") },
            text = {
                Text(
                    if (withData) "O código e os arquivos e bancos do app voltam ao que eram naquele momento. Se o app estiver aberto, ele fecha. A versão atual é guardada antes."
                    else "Só o código volta; os dados atuais continuam. A versão atual é guardada antes.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ask = null
                    scope.launch {
                        error = runCatching { versions.restore(app.id, v.id, withData) }.exceptionOrNull()?.message?.let { "Falhou: $it" } ?: ""
                        list = versions.list(app.id)
                    }
                }) { Text("Restaurar") }
            },
            dismissButton = { TextButton(onClick = { ask = null }) { Text("Cancelar") } },
        )
    }
}

/**
 * Correção pequena (.quilpatch, V5 H13): escolher o arquivo → prévia do que muda (ou o motivo da recusa) → aplicar pelo
 * caminho transacional da atualização → Desfazer (volta a cópia feita antes, código e dados).
 */
@Composable
fun PatchSection(app: AppEntity) {
    val context = LocalContext.current
    val c = context.container
    val installer = remember { PatchInstaller(context, c.repository, c.stager) }
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<File?>(null) }
    var plan by remember { mutableStateOf<QuilPatchFormat.Plan?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var undo by remember(app.id) { mutableStateOf<PatchInstaller.PendingUndo?>(null) }
    var askUndo by remember { mutableStateOf<PatchInstaller.PendingUndo?>(null) }
    // vale também depois de sair e voltar: enquanto o app estiver na versão do patch e a cópia de antes existir
    LaunchedEffect(app.id, app.version, app.updatedAt) { undo = installer.pendingUndo(app.id) }
    val pick = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenOne()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            message = ""
            val r = runCatching {
                withContext(Dispatchers.IO) {
                    val f = File(context.cacheDir, "patch-escolhido.quilpatch")
                    context.contentResolver.openInputStream(uri).use { input ->
                        requireNotNull(input) { "não deu para abrir o arquivo" }
                        f.outputStream().use { out ->
                            var total = 0L
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val n = input.read(buf); if (n < 0) break
                                total += n
                                if (total > QuilPatchFormat.MAX_PATCH_BYTES) throw QuilPatchFormat.PatchException("too_large", "O .quilpatch passa de ${QuilPatchFormat.MAX_PATCH_BYTES / 1048576} MB.")
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    f to installer.preview(app.id, f)
                }
            }
            r.onSuccess { (f, p) -> file = f; plan = p }.onFailure { message = "Não deu para ler o patch: ${it.message}" }
        }
    }
    GroupTitle("Correção (.quilpatch)")
    Text(
        "Aplica uma correção pequena feita para a versão ${app.version}, sem reinstalar. Os dados continuam; uma cópia é guardada antes e o Desfazer volta o código (e os dados, só se o patch os migrar).",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row {
        TextButton(enabled = !busy, onClick = { pick.launch(arrayOf("application/zip", "application/octet-stream", "*/*")) }) { Text("Aplicar correção…") }
        undo?.let { u -> TextButton(enabled = !busy, onClick = { askUndo = u }) { Text("Desfazer correção (volta à anterior)") } }
    }
    if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
    askUndo?.let { u ->
        AlertDialog(
            onDismissRequest = { askUndo = null },
            title = { Text("Desfazer a correção?") },
            text = {
                Text(
                    if (u.hasData) "O app volta à versão de antes do patch, com os dados daquele momento: esse patch migrou os dados, e a versão anterior não lê o formato novo. O que foi gravado no app depois do patch se perde. A versão atual é guardada antes (Versões anteriores)."
                    else "O app volta à versão de antes do patch. Os dados atuais continuam como estão.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askUndo = null; busy = true
                    scope.launch {
                        message = runCatching { installer.undo(app.id, u.undoVersion, u.hasData) }.fold(
                            { "Correção desfeita: voltou à versão anterior" + if (u.hasData) ", com os dados de antes do patch." else "; os dados atuais continuam." },
                            { "O Desfazer falhou: ${it.message}" },
                        )
                        undo = installer.pendingUndo(app.id); busy = false
                    }
                }) { Text("Desfazer") }
            },
            dismissButton = { TextButton(onClick = { askUndo = null }) { Text("Cancelar") } },
        )
    }
    plan?.let { p ->
        AlertDialog(
            onDismissRequest = { plan = null; file?.delete() },
            title = { Text(if (p.ok) "Aplicar «${p.patch.description.ifBlank { "correção" }}»?" else "Este patch não serve para este app") },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Versão ${p.patch.fromVersion} → ${p.patch.toVersion}" + if (p.patch.dataMigration) " · migra os dados" else "", style = MaterialTheme.typography.bodyMedium)
                    if (p.ok) p.changes.take(12).forEach { ch ->
                        Text("${ch.path}: ${ch.kind} (+${ch.added} −${ch.removed})", style = MaterialTheme.typography.bodySmall)
                        ch.preview.take(8).forEach { Text(it.take(120), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else p.problems.take(8).forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                    if (p.ok && p.changes.size > 12) Text("… e mais ${p.changes.size - 12} arquivos", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                if (p.ok) TextButton(onClick = {
                    val f = file ?: return@TextButton
                    plan = null; busy = true
                    scope.launch {
                        runCatching { installer.apply(app.id, f) }
                            .onSuccess { r ->
                                undo = installer.pendingUndo(app.id)
                                message = "Correção aplicada: versão ${r.app.version}." + if (r.newPermissions.isNotEmpty()) " Permissões novas ficam para perguntar ao usar: ${r.newPermissions.joinToString()}." else ""
                            }
                            .onFailure { message = "Não aplicado (nada mudou): ${it.message}" }
                        f.delete(); busy = false
                    }
                }) { Text("Aplicar") }
            },
            dismissButton = { TextButton(onClick = { plan = null; file?.delete() }) { Text(if (p.ok) "Cancelar" else "Fechar") } },
        )
    }
}
