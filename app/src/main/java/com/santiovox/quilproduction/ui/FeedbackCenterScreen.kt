@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.DevNotes
import com.santiovox.quilproduction.runtime.DiagRecord
import com.santiovox.quilproduction.runtime.Diagnostics
import com.santiovox.quilproduction.runtime.FeedbackDialog
import com.santiovox.quilproduction.runtime.FeedbackInput
import com.santiovox.quilproduction.runtime.RepairPackage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Nomes que o usuário vê (item 45). */
object DiagLabels {
    val STATE = mapOf(
        "new" to "Novo", "analyzing" to "Em análise", "confirmed" to "Confirmado", "planned" to "Planejado",
        "fix_proposed" to "Correção proposta", "fixed_by_developer" to "Corrigido segundo o desenvolvedor",
        "awaiting_validation" to "Aguardando validação", "validated" to "Validado pelo usuário", "reopened" to "Reaberto", "archived" to "Arquivado",
    )
    val CATEGORY = mapOf(
        "error" to "Erro", "crash" to "Falha", "runtime" to "Motor (Python/Node)", "webview" to "Página", "sdk" to "Chamada do SDK",
        "log" to "Log", "feedback" to "Feedback",
    )
    val FEEDBACK = mapOf(
        "bug" to "Problema", "suggestion" to "Sugestão", "complaint" to "Reclamação", "improvement" to "Melhoria", "feature" to "Nova função",
        "rating" to "Avaliação", "other" to "Outro",
    )
    val OPEN = setOf("new", "analyzing", "confirmed", "planned", "fix_proposed", "fixed_by_developer", "awaiting_validation", "reopened")

    @Composable
    fun color(severity: String): Color = LocalStatusColors.current.let { when (severity) { "CRITICAL", "ERROR" -> it.bad; "WARNING" -> it.warn; "INFO" -> it.info; else -> it.quiet } }
    fun severity(s: String) = when (s) { "CRITICAL" -> "Crítico"; "ERROR" -> "Erro"; "WARNING" -> "Aviso"; "INFO" -> "Informação"; "DEBUG" -> "Depuração"; "TRACE" -> "Detalhe"; else -> s }
}

private fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

private fun copy(context: Context, label: String, text: String) {
    context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
    if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show()
}

private fun recordText(r: DiagRecord): String = buildString {
    appendLine("[${r.id}] ${r.severity} · ${DiagLabels.CATEGORY[r.category] ?: r.category} · ${r.source}${r.code?.let { " · $it" } ?: ""}")
    appendLine("App: ${r.appName.ifEmpty { "Quil" }} ${r.appVersion} · Quil ${r.quilVersion}")
    appendLine("Primeira vez: ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, PT).format(Date(r.created))} · última: ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, PT).format(Date(r.lastSeen))} (${r.tz}) · ${r.count}×")
    appendLine("Estado: ${DiagLabels.STATE[r.state] ?: r.state}${r.fixedIn?.let { " (versão $it)" } ?: ""}")
    r.title?.let { appendLine("Título: $it") }
    appendLine(r.message)
    if (r.file != null) appendLine("Arquivo: ${r.file}${r.line?.let { ":$it" } ?: ""}")
    r.operationId?.let { appendLine("Operação: $it") }
    r.context?.let { appendLine("Contexto: " + runCatching { JSONObject(it).toString(2) }.getOrDefault(it)) }
    r.stack?.let { appendLine(); appendLine(it) }
}

/**
 * Análise local (item 47): o que o Quil SABE (ele mesmo registrou a causa), o que é provável e o que é só hipótese.
 * Nunca inventa: sem regra conhecida, diz que a informação é insuficiente.
 */
object DiagHints {
    fun hint(r: DiagRecord): Pair<String, String> {
        val code = r.code.orEmpty()
        val msg = r.message
        return when {
            code == "permission_denied" || "permission_denied" in msg -> "Causa confirmada" to "O usuário negou (ou não liberou) uma permissão; o Quil recusou a chamada."
            code in setOf("network_blocked", "cleartext_blocked") -> "Causa confirmada" to "O Quil bloqueou o destino de rede pela política de segurança."
            code == "not_found" -> "Causa confirmada" to "Arquivo, item ou aparelho pedido não existe."
            code == "unsupported" -> "Causa confirmada" to "O recurso não existe neste aparelho ou nesta versão do Android."
            code == "quota_exceeded" || code == "no_space" -> "Causa confirmada" to "Falta espaço (cota do app ou do aparelho)."
            code == "rate_limited" || code == "busy" -> "Causa confirmada" to "Chamadas demais ao mesmo tempo; o Quil limitou."
            code == "SyntaxError" || msg.startsWith("SyntaxError") -> "Causa confirmada" to "Erro de sintaxe no código do app."
            code.startsWith("exit_") || code.startsWith("schedule_exit_") -> "Causa confirmada" to "O programa Python/Node terminou com erro: a última linha do rastro diz qual."
            code == "low_memory" || code == "renderer_killed" -> "Causa provável" to "O Android encerrou o processo por falta de memória."
            code == "timeout" || code == "timed_out" -> "Causa provável" to "A operação passou do tempo-limite (aparelho lento, rede ou laço sem fim)."
            code == "anr" -> "Causa provável" to "O app travou a tela por tempo demais."
            code == "renderer_crash" -> "Hipótese" to "A página caiu: código pesado demais, falha do WebView ou do aparelho."
            (code == "TypeError" || msg.startsWith("TypeError")) && ("undefined" in msg || "null" in msg) -> "Hipótese" to "Uso de um valor ainda não carregado (undefined/null)."
            code == "ReferenceError" || msg.startsWith("ReferenceError") -> "Hipótese" to "Nome de variável ou função que não existe (erro de digitação ou script que não carregou)."
            r.count >= 10 -> "Hipótese" to "Erro recorrente (${r.count}×): provavelmente acontece sempre no mesmo caminho do app."
            else -> "Informação insuficiente" to "O Quil não tem como apontar a causa; veja o rastro e o contexto."
        }
    }
}

private enum class Tab(val label: String) {
    OVERVIEW("Visão geral"), ERRORS("Erros"), LOGS("Logs"), FEEDBACK("Feedbacks"), FIXES("Correções"), NOTES("Notas da IA"),
}

private val SUGGESTIONS = setOf("suggestion", "improvement", "feature")
private val FIX_STATES = setOf("fix_proposed", "fixed_by_developer", "awaiting_validation", "validated")

/**
 * Central Feedback e Erros (itens 42 a 45): erros, falhas, logs e feedbacks de todos os apps (ou de um), as notas de
 * desenvolvimento por versão e o pacote "Preparar atualização com IA" (.quilrepair).
 */
@Composable
fun FeedbackCenterScreen(initialAppId: String?, onBack: () -> Unit, onLimitations: () -> Unit = {}) {
    val context = LocalContext.current
    val container = context.container
    val diagnostics = container.diagnostics
    val scope = rememberCoroutineScope()
    val apps by remember { container.repository.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val revision by diagnostics.revision.collectAsState()
    var appId by rememberSaveable { mutableStateOf(initialAppId) }
    var tab by rememberSaveable { mutableStateOf(Tab.OVERVIEW) }
    var search by rememberSaveable { mutableStateOf("") }
    var onlyOpen by rememberSaveable { mutableStateOf(true) }
    var minSeverity by rememberSaveable { mutableStateOf("WARNING") }
    var onlySuggestions by rememberSaveable { mutableStateOf(false) }
    var version by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf<DiagRecord?>(null) }
    var repairFor by remember { mutableStateOf<AppEntity?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val app = apps.firstOrNull { it.id == appId }

    val records by produceState(emptyList<DiagRecord>(), revision, appId, tab, search, onlyOpen, minSeverity, onlySuggestions, version) {
        value = withContext(Dispatchers.IO) {
            val cats = when (tab) {
                Tab.ERRORS -> setOf("error", "crash", "runtime", "webview", "sdk")
                Tab.LOGS -> setOf("log")
                Tab.FEEDBACK -> setOf(Diagnostics.FEEDBACK)
                else -> null
            }
            if (tab == Tab.NOTES) emptyList() else runCatching {
                diagnostics.query(
                    appId = appId, categories = cats,
                    minSeverity = if (tab == Tab.LOGS) "TRACE" else if (tab == Tab.ERRORS) minSeverity else null,
                    states = when {
                        tab == Tab.FIXES -> FIX_STATES
                        onlyOpen && tab != Tab.LOGS -> DiagLabels.OPEN
                        else -> null
                    },
                    text = search, limit = if (tab == Tab.OVERVIEW) 20 else 500,
                ).filter { r ->
                    (!onlySuggestions || tab != Tab.FEEDBACK || r.code in SUGGESTIONS) && (version == null || r.appVersion == version)
                }
            }.getOrDefault(emptyList())
        }
    }
    val versions = remember(records, appId) { records.map { it.appVersion }.filter { it.isNotEmpty() }.distinct().sorted() }
    val export = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/json")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val snapshot = records
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)!!.use { out ->
                    out.write(JSONArray(snapshot.map { r -> r.toJson().put("message", com.santiovox.quilproduction.runtime.Redactor.clean(r.message)) }).toString(2).toByteArray())
                }
            }.isSuccess
            withContext(Dispatchers.Main) { Toast.makeText(context, if (ok) "Exportado: ${snapshot.size} registros" else "Não foi possível exportar", Toast.LENGTH_SHORT).show() }
        }
    }
    val counts by produceState(JSONObject(), revision, appId) { value = withContext(Dispatchers.IO) { runCatching { diagnostics.counts(appId) }.getOrDefault(JSONObject()) } }
    val top by produceState(emptyList<Triple<String, String, Int>>(), revision) { value = withContext(Dispatchers.IO) { runCatching { diagnostics.topApps() }.getOrDefault(emptyList()) } }

    Page("Feedback e Erros", onBack, actions = {
            IconButton(onClick = onLimitations) { Icon(QIcons.Bot, contentDescription = "Limitações das IAs") }
            TextButton(onClick = {
                val activity = context.findActivity() ?: return@TextButton
                scope.launch {
                    val f = FeedbackDialog.show(activity, app?.name ?: "Quil Production", FeedbackInput(type = "suggestion")) ?: return@launch
                    com.santiovox.quilproduction.runtime.DiagnosticsModule.submitNative(diagnostics, app, f, "quil")
                }
            }) { Text("Novo feedback") }
        }) { padding ->
        Column(Modifier.screenPadding(padding).fillMaxSize()) {
            AppPicker(apps, appId) { appId = it }
            PrimaryScrollableTabRow(selectedTabIndex = tab.ordinal, edgePadding = 8.dp) {
                Tab.entries.forEach { t -> Tab(selected = tab == t, onClick = { tab = t }, text = { Text(t.label) }) }
            }
            when (tab) {
                Tab.OVERVIEW -> Overview(
                    counts, top, records, app, apps, onPickApp = { appId = it }, onOpen = { selected = it }, onRepair = { repairFor = it },
                    onClear = if (appId != null) ({ confirmClear = true }) else null,
                )
                Tab.NOTES -> NotesTab(app, revision)
                else -> {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(search, { search = it.take(100) }, Modifier.weight(1f), placeholder = { Text("Procurar") }, singleLine = true)
                        if (tab != Tab.LOGS && tab != Tab.FIXES) FilterChip(onlyOpen, { onlyOpen = !onlyOpen }, label = { Text("Abertos") })
                    }
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (tab == Tab.ERRORS) {
                            listOf("WARNING" to "Avisos+", "ERROR" to "Erros+", "CRITICAL" to "Críticos").forEach { (s, l) ->
                                FilterChip(minSeverity == s, { minSeverity = s }, label = { Text(l) })
                            }
                        }
                        if (tab == Tab.FEEDBACK) FilterChip(onlySuggestions, { onlySuggestions = !onlySuggestions }, label = { Text("Sugestões") })
                        if (appId != null && (versions.size > 1 || version != null)) {
                            var open by remember { mutableStateOf(false) }
                            AssistChip(onClick = { open = true }, label = { Text(version?.let { "Versão $it" } ?: "Versão") })
                            DropdownMenu(open, { open = false }) {
                                DropdownMenuItem({ Text("Todas") }, { version = null; open = false })
                                versions.forEach { v -> DropdownMenuItem({ Text(v) }, { version = v; open = false }) }
                            }
                        }
                        TextButton(onClick = { export.launch("quil-registros.json") }, enabled = records.isNotEmpty()) { Text("Exportar") }
                    }
                    if (tab == Tab.FIXES) {
                        Text(
                            "Correções declaradas por IA ou desenvolvedor e as validadas por você. Só você marca \"Validado\".",
                            Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    RecordList(records, appId == null) { selected = it }
                }
            }
        }
    }

    selected?.let { r ->
        RecordDialog(
            r, onDismiss = { selected = null },
            onState = { s -> scope.launch(Dispatchers.IO) { diagnostics.setState(r.id, s) }; selected = null },
            onDelete = { scope.launch(Dispatchers.IO) { diagnostics.delete(listOf(r.id)) }; selected = null },
        )
    }
    repairFor?.let { a -> RepairDialog(a, onDismiss = { repairFor = null }) }
    if (confirmClear) {
        val target = appId ?: ""
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Limpar registros") },
            text = { Text("Apagar os erros e logs de «${app?.name ?: "Quil"}»? Os feedbacks e as notas de versão ficam. Não dá para desfazer.") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; scope.launch(Dispatchers.IO) { diagnostics.clearRecords(target, keepFeedback = true) } }) { Text("Apagar") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun AppPicker(apps: List<AppEntity>, appId: String?, onPick: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val name = when (appId) {
        null -> "Todos os apps"
        "" -> "O próprio Quil"
        else -> apps.firstOrNull { it.id == appId }?.name ?: "App removido"
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        AssistChip({ open = true }, { Text(name) }, leadingIcon = { Icon(QIcons.Funnel, null, Modifier.size(18.dp)) }, trailingIcon = { Icon(QIcons.ChevronDown, null, Modifier.size(18.dp)) })
        DropdownMenu(open, { open = false }) {
            DropdownMenuItem({ Text("Todos os apps") }, { onPick(null); open = false })
            DropdownMenuItem({ Text("O próprio Quil") }, { onPick(""); open = false })
            apps.forEach { a -> DropdownMenuItem({ Text(a.name) }, { onPick(a.id); open = false }) }
        }
    }
}

@Composable
private fun Overview(
    counts: JSONObject, top: List<Triple<String, String, Int>>, recent: List<DiagRecord>, app: AppEntity?, apps: List<AppEntity>,
    onPickApp: (String) -> Unit, onOpen: (DiagRecord) -> Unit, onRepair: (AppEntity) -> Unit, onClear: (() -> Unit)?,
) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Health(counts) }
        item {
            Text(
                "Tudo aqui fica neste aparelho. Senhas, tokens e chaves são mascarados antes de gravar. Um problema só vira " +
                    "\"Validado\" quando você marca; a correção declarada por uma IA aparece como \"Corrigido segundo o desenvolvedor\".",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (app != null) {
            item {
                Button(onClick = { onRepair(app) }, modifier = Modifier.fillMaxWidth()) { Text("Preparar atualização com IA (.quilrepair)") }
            }
        }
        if (onClear != null) {
            item { OutlinedButton(onClick = onClear, modifier = Modifier.fillMaxWidth()) { Text("Limpar erros e logs deste app") } }
        }
        if (app == null && top.isNotEmpty()) {
            item { GroupTitle("Apps com mais erros abertos") }
            item { Group { top.forEach { (id, name, n) -> Line(name.ifEmpty { "Quil" }, trailing = { Text("$n", style = MaterialTheme.typography.titleMedium, color = DiagLabels.color("ERROR")) }, onClick = { if (apps.any { it.id == id } || id.isEmpty()) onPickApp(id) }) } } }
        }
        item { GroupTitle("Recentes") }
        if (recent.isEmpty()) item { Text("Nada registrado.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(recent, key = { it.id }) { RecordRow(it, showApp = app == null) { onOpen(it) } }
    }
}

/** A situação em um olhar: o anel diz quanto do que apareceu já foi resolvido; as linhas dizem o que falta. */
@Composable
private fun Health(n: JSONObject) {
    val left = n.optInt("openErrors"); /* os críticos já estão nela */ val fixed = n.optInt("fixed"); val c = LocalStatusColors.current
    Group {
        Row(Modifier.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Ring(if (left + fixed == 0) 1f else fixed.toFloat() / (left + fixed), size = 84.dp, thickness = 8.dp, color = if (n.optInt("critical") > 0) c.bad else if (left > 0) c.warn else c.good, label = "$left erros abertos") { Text("$left", style = MaterialTheme.typography.headlineSmall) }
            Column(Modifier.padding(start = 20.dp)) {
                Text(if (left == 0) "Nenhum erro aberto" else if (left == 1) "1 erro aberto" else "$left erros abertos", style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(n.optInt("critical").takeIf { it > 0 }?.let { if (it == 1) "1 crítico" else "$it críticos" }, n.optInt("recurrent").takeIf { it > 0 }?.let { if (it == 1) "1 se repete" else "$it se repetem" }, fixed.takeIf { it > 0 }?.let { if (it == 1) "1 corrigido" else "$it corrigidos" }).joinToString(" · ").ifEmpty { "Tudo em ordem." }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Line("Feedbacks à espera", icon = QIcons.Pencil, trailing = { Text("${n.optInt("pendingFeedback")}", style = MaterialTheme.typography.titleMedium) })
        Line("Sugestões à espera", icon = QIcons.Sparkles, trailing = { Text("${n.optInt("pendingSuggestions")}", style = MaterialTheme.typography.titleMedium) })
    }
}

@Composable
private fun RecordList(records: List<DiagRecord>, showApp: Boolean, onOpen: (DiagRecord) -> Unit) {
    if (records.isEmpty()) {
        Blank(QIcons.CircleCheck, "Nada por aqui", "Nenhum registro com estes filtros.")
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        items(records, key = { it.id }) { RecordRow(it, showApp) { onOpen(it) } }
    }
}

@Composable
private fun RecordRow(r: DiagRecord, showApp: Boolean, onClick: () -> Unit) {
    Card(onClick, Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusTag(if (r.isFeedback) DiagLabels.FEEDBACK[r.code] ?: "Feedback" else DiagLabels.severity(r.severity), DiagLabels.color(r.severity))
                Text((DiagLabels.STATE[r.state] ?: r.state) + if (r.count > 1) " · ${r.count} vezes" else "", Modifier.weight(1f).padding(start = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Text(r.title ?: r.message, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text((if (showApp) "${r.appName.ifEmpty { "Quil" }} · " else "") + ago(r.lastSeen).replaceFirstChar { if (showApp) it else it.uppercaseChar() }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RecordDialog(r: DiagRecord, onDismiss: () -> Unit, onState: (String) -> Unit, onDelete: () -> Unit) {
    val context = LocalContext.current
    val text = remember(r) { recordText(r) }
    var stateMenu by remember { mutableStateOf(false) }
    val hint = remember(r) { if (r.isFeedback) null else DiagHints.hint(r) }
    val shot by produceState<android.graphics.Bitmap?>(null, r.id) {
        value = withContext(Dispatchers.IO) {
            val f = context.container.diagnostics.attachmentFile(r.appId, r.id)
            if (f.isFile) runCatching { android.graphics.BitmapFactory.decodeFile(f.path) }.getOrNull() else null
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(r.title ?: if (r.isFeedback) "Feedback" else "Registro ${r.id}") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AssistChip(onClick = { stateMenu = true }, label = { Text(DiagLabels.STATE[r.state] ?: r.state) })
                    DropdownMenu(stateMenu, { stateMenu = false }) {
                        Diagnostics.STATES.forEach { s -> DropdownMenuItem({ Text(DiagLabels.STATE[s] ?: s) }, { stateMenu = false; onState(s) }) }
                    }
                }
                hint?.let { (level, why) ->
                    Text("$level: $why", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))
                }
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    shot?.let { bmp ->
                        androidx.compose.foundation.Image(
                            bmp.asImageBitmap(), contentDescription = "Captura anexada",
                            modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).padding(bottom = 6.dp),
                        )
                    }
                    SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { copy(context, "Registro do Quil", text) }) { Text("Copiar") } },
        dismissButton = {
            Row {
                TextButton(onClick = onDelete) { Text("Apagar") }
                TextButton(onClick = onDismiss) { Text("Fechar") }
            }
        },
    )
}

/** Diferença de alto nível entre duas versões das notas (o que entrou, saiu ou mudou). */
internal fun notesDiff(newer: JSONObject, older: JSONObject): List<String> {
    val out = mutableListOf<String>()
    val keys = (newer.keys().asSequence() + older.keys().asSequence()).toSortedSet()
    for (k in keys) {
        val a = newer.opt(k)
        val b = older.opt(k)
        when {
            b == null -> out += "+ $k"
            a == null -> out += "− $k"
            a is JSONArray && b is JSONArray -> {
                val sa = (0 until a.length()).map { a.opt(it).toString() }.toSet()
                val sb = (0 until b.length()).map { b.opt(it).toString() }.toSet()
                (sa - sb).forEach { out += "+ $k: ${it.take(160)}" }
                (sb - sa).forEach { out += "− $k: ${it.take(160)}" }
            }
            a.toString() != b.toString() -> out += "~ $k"
        }
    }
    return out
}

@Composable
private fun NotesTab(app: AppEntity?, revision: Long) {
    val context = LocalContext.current
    if (app == null) {
        Text("Escolha um app acima para ver as notas de desenvolvimento (quil.development.json) de cada versão.", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        return
    }
    val notes by produceState(emptyList<DevNotes>(), app.id, revision) {
        value = withContext(Dispatchers.IO) { runCatching { context.container.diagnostics.notes(app.id) }.getOrDefault(emptyList()) }
    }
    if (notes.isEmpty()) {
        Text(
            "Este app não trouxe notas. Uma IA que gera apps para o Quil deve incluir quil.development.json (ou " +
                "<script type=\"application/quil-dev+json\">) com o que mudou, o que falta, limitações e testes.",
            Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall,
        )
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text("Declarado pela IA ou pelo desenvolvedor do app. O Quil não verifica estas afirmações.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(notes.size) { i ->
            val n = notes[i]
            val diff = notes.getOrNull(i + 1)?.let { notesDiff(n.json, it.json) }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Versão ${n.appVersion}", style = MaterialTheme.typography.titleSmall)
                    Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, PT).format(Date(n.imported)), style = MaterialTheme.typography.labelSmall)
                    if (diff != null) {
                        Text("Em relação à versão ${notes[i + 1].appVersion}:", style = MaterialTheme.typography.labelMedium)
                        Text(diff.ifEmpty { listOf("sem diferenças") }.joinToString("\n"), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        HorizontalDivider()
                    }
                    SelectionContainer { Text(n.json.toString(2), fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) }
                    TextButton(onClick = { copy(context, "Notas", n.json.toString(2)) }) { Text("Copiar") }
                }
            }
        }
    }
}

/** "Atualizar app" (V5 H13): texto com código numerado para colar numa IA, .txt, ou o pacote .quilrepair. */
@Composable
internal fun RepairDialog(app: AppEntity, onDismiss: () -> Unit, onApplyPatch: (() -> Unit)? = null) {
    val context = LocalContext.current
    val container = context.container
    val scope = rememberCoroutineScope()
    var parts by remember { mutableStateOf(RepairPackage.PARTS.keys - RepairPackage.OFF_BY_DEFAULT) }
    var status by remember { mutableStateOf<String?>(null) }
    // medido: com "application/zip" o seletor do Android acrescenta ".zip" ao nome (x.quilrepair.zip)
    val save = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("application/octet-stream")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = "Gravando…"
        scope.launch {
            status = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)!!.use { out ->
                        RepairPackage.write(context, container.diagnostics, app, container.repository.wwwDir(app.id), parts, out)
                    }
                }.fold(
                    { s -> "Pronto: ${s.optInt("errors")} erros, ${s.optInt("feedback")} feedbacks, ${s.optInt("codeFiles")} arquivos. Envie o arquivo e o prompt para a IA." },
                    { e -> "Não foi possível gravar: ${e.message}" },
                )
            }
        }
    }
    val saveTxt = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = "Gravando…"
        scope.launch {
            status = withContext(Dispatchers.IO) {
                runCatching {
                    val t = RepairPackage.text(context, container.diagnostics, container.limitations, app, container.repository.wwwDir(app.id), RepairPackage.TEXT_FILE_BYTES)
                    context.contentResolver.openOutputStream(uri)!!.use { it.write(t.toByteArray(Charsets.UTF_8)) }
                    t.length
                }.fold({ n -> "Texto salvo (${n / 1024} KB): envie o arquivo para a IA." }, { e -> "Não foi possível gravar: ${e.message}" })
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Atualizar «${app.name}» com IA") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Gera um pacote .quilrepair para outra IA corrigir ou melhorar «${app.name}». Nunca entram: dados do app, bancos, " +
                        "segredos, chaves e o registro de atividade.",
                    style = MaterialTheme.typography.bodySmall,
                )
                RepairPackage.PARTS.forEach { (k, label) ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { parts = if (k in parts) parts - k else parts + k }) {
                        Checkbox(k in parts, { parts = if (it) parts + k else parts - k })
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                OutlinedButton(onClick = {
                    scope.launch {
                        val t = withContext(Dispatchers.IO) {
                            RepairPackage.text(context, container.diagnostics, container.limitations, app, container.repository.wwwDir(app.id), RepairPackage.CLIPBOARD_BYTES)
                        }
                        copy(context, "${app.name} para a IA", t)
                        status = "Copiado (${t.length / 1024} KB): código com linhas numeradas, hashes, erros e limitações." +
                            if (t.contains("[TEXTO CORTADO")) " Ficou grande: parte do código não coube — use Salvar .txt." else ""
                    }
                }, modifier = Modifier.fillMaxWidth()) { Text("Copiar como texto (código numerado)") }
                OutlinedButton(onClick = { saveTxt.launch("${app.name.replace(Regex("[^\\p{L}\\p{N}._-]+"), "-").take(40)}-${app.version}.txt") }, modifier = Modifier.fillMaxWidth()) { Text("Salvar .txt") }
                OutlinedButton(onClick = { copy(context, "Prompt para a IA", RepairPackage.prompt(app)) }, modifier = Modifier.fillMaxWidth()) { Text("Copiar só o prompt") }
                onApplyPatch?.let { OutlinedButton(onClick = it, modifier = Modifier.fillMaxWidth()) { Text("Aplicar a correção recebida (.quilpatch)…") } }
                Text("O pacote abaixo leva as partes marcadas; o texto leva código, erros, limitações e feedbacks.", style = MaterialTheme.typography.bodySmall)
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { save.launch("${app.name.replace(Regex("[^\\p{L}\\p{N}._-]+"), "-").take(40)}-${app.version}.quilrepair") }, enabled = parts.isNotEmpty()) { Text("Salvar pacote") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}
