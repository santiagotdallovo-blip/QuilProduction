@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.limitations.LegacyNote
import com.santiovox.quilproduction.limitations.LimitationFilter
import com.santiovox.quilproduction.limitations.LimitationKey
import com.santiovox.quilproduction.limitations.LimitationKinds
import com.santiovox.quilproduction.limitations.LimitationLimits
import com.santiovox.quilproduction.limitations.LimitationRow
import com.santiovox.quilproduction.limitations.LimitationStates
import com.santiovox.quilproduction.limitations.LimitationText
import com.santiovox.quilproduction.limitations.LimitationsStore
import com.santiovox.quilproduction.runtime.BridgeMethods
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Nome visível exato da área (V5 §5.3). */
const val LIMITATIONS_TITLE = "Limitações do Quil Production, percebidas pelas IAs"

private class Preview(val title: String, val text: String, val json: Boolean)

/**
 * Registro separado das limitações que as IAs disseram ter encontrado no Quil ao gerar os apps. Distinto das notas de
 * desenvolvimento e do Feedback e Erros (com ligação entre eles). O que está aqui é DECLARADO: nada vira "confirmado"
 * sem o usuário dizer. Defeitos do próprio app ficam fora da lista até alguém pedir para vê-los.
 */
@Composable
fun LimitationsScreen(initialAppId: String?, onBack: () -> Unit, onFeedback: () -> Unit) {
    val context = LocalContext.current
    val container = context.container
    val store = container.limitations
    val scope = rememberCoroutineScope()
    val apps by remember { container.repository.observeAll() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val revision by store.revision.collectAsState()

    var appId by rememberSaveable { mutableStateOf(initialAppId) }
    var text by rememberSaveable { mutableStateOf("") }
    var version by rememberSaveable { mutableStateOf("") }
    var state by rememberSaveable { mutableStateOf<String?>(null) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var feature by rememberSaveable { mutableStateOf("") }
    var impact by rememberSaveable { mutableStateOf("") }
    var onlyRecurring by rememberSaveable { mutableStateOf(false) }
    var showAppDefects by rememberSaveable { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf<Long?>(null) }
    var menu by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Preview?>(null) }
    var stateDialog by remember { mutableStateOf<LimitationRow?>(null) }
    var retentionDialog by remember { mutableStateOf(false) }
    var clearDialog by remember { mutableStateOf(false) }
    var deleteDialog by remember { mutableStateOf<LimitationRow?>(null) }
    var legacyDialog by remember { mutableStateOf<LegacyNote?>(null) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var onlyToCheck by rememberSaveable { mutableStateOf(false) }
    var onlyQueued by rememberSaveable { mutableStateOf(false) }
    var dossier by remember { mutableStateOf<Pair<LimitationRow, String>?>(null) }
    var checkDialog by remember { mutableStateOf<Pair<LimitationRow, Boolean>?>(null) }

    val filter = LimitationFilter(
        appId = appId, version = version.ifBlank { null }, feature = feature.ifBlank { null }, impact = impact.ifBlank { null },
        state = state, kind = kind, minOccurrences = if (onlyRecurring) 2 else 0, text = text, includeAppDefects = showAppDefects,
        onlyToCheck = onlyToCheck, onlyQueued = onlyQueued,
    )
    val filterKey = listOf(appId, version, feature, impact, state, kind, onlyRecurring, text, showAppDefects, onlyToCheck, onlyQueued)
    val rows by produceState(emptyList<LimitationRow>(), filterKey, revision) {
        value = withContext(Dispatchers.IO) { runCatching { store.list(filter) }.getOrDefault(emptyList()) }
    }
    val pending by produceState(0 to 0, revision) {
        value = withContext(Dispatchers.IO) { runCatching { store.list(LimitationFilter(onlyToCheck = true, includeAppDefects = true), 2000).size to store.list(LimitationFilter(onlyQueued = true, includeAppDefects = true), 2000).size }.getOrDefault(0 to 0) }
    }
    val alike by produceState(emptyList<com.santiovox.quilproduction.limitations.LimitationPair>(), revision) {
        value = withContext(Dispatchers.IO) { runCatching { store.similar(5) }.getOrDefault(emptyList()) }
    }
    val legacy by produceState(emptyList<LegacyNote>(), apps, revision) {
        value = withContext(Dispatchers.IO) { runCatching { legacyNotes(context, store, apps.filter { appId == null || it.id == appId }.map { Triple(it.id, it.name, it.version) }) }.getOrDefault(emptyList()) }
    }
    val warnings by produceState(emptyList<String>(), appId, revision) {
        value = withContext(Dispatchers.IO) { runCatching { if (appId == null) emptyList() else store.reportWarnings(appId!!) }.getOrDefault(emptyList()) }
    }
    val save = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.Save("text/plain")) { uri ->
        val p = preview
        if (uri == null || p == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val ok = runCatching { context.contentResolver.openOutputStream(uri)!!.use { it.write(p.text.toByteArray(Charsets.UTF_8)) } }.isSuccess
            withContext(Dispatchers.Main) { Toast.makeText(context, if (ok) "Exportado" else "Não foi possível exportar", Toast.LENGTH_SHORT).show() }
        }
    }

    fun openPreview(redacted: Boolean, json: Boolean) {
        scope.launch {
            val snapshot = withContext(Dispatchers.IO) { runCatching { store.list(filter, limit = 2000) }.getOrDefault(emptyList()) }
            val body = withContext(Dispatchers.IO) {
                if (json) store.exportJson(snapshot, redacted, BridgeMethods.SDK_VERSION) else store.exportText(snapshot, redacted)
            }
            preview = Preview((if (redacted) "Exportação expurgada" else "Exportação completa") + if (json) " (JSON)" else " (TXT)", body, json)
        }
    }

    Page("Limitações do Quil", onBack, actions = {
            IconButton(onClick = { menu = true }) { Icon(QIcons.EllipsisVertical, contentDescription = "Mais opções") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Feedback e Erros") }, { menu = false; onFeedback() })
                if (pending.second > 0) DropdownMenuItem({ Text("Pedido para a IA (${pending.second})") }, {
                    menu = false
                    scope.launch { preview = Preview("Pedido para a IA", withContext(Dispatchers.IO) { store.queueText() }, false) }
                })
                DropdownMenuItem({ Text("Exportar TXT (completo)") }, { menu = false; openPreview(false, false) })
                DropdownMenuItem({ Text("Exportar JSON (completo)") }, { menu = false; openPreview(false, true) })
                DropdownMenuItem({ Text("Exportar TXT expurgado") }, { menu = false; openPreview(true, false) })
                DropdownMenuItem({ Text("Exportar JSON expurgado") }, { menu = false; openPreview(true, true) })
                DropdownMenuItem({ Text("Retenção: ${store.retentionDays.let { if (it == 0) "guardar sempre" else "$it dias" }}") }, { menu = false; retentionDialog = true })
                DropdownMenuItem({ Text("Apagar todo o registro") }, { menu = false; clearDialog = true })
            }
        }) { padding ->
        Column(Modifier.screenPadding(padding).fillMaxSize()) {
            val empty = rows.isEmpty() && !onlyToCheck && !onlyQueued && state == null && text.isBlank() && kind == null && appId == null && version.isBlank() && feature.isBlank() && impact.isBlank() && !onlyRecurring
            if (!empty) Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text, onValueChange = { text = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge,
                    placeholder = { Text("Buscar limitação") }, leadingIcon = { Icon(QIcons.Search, null) },
                )
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    var open by remember { mutableStateOf(false) }
                    AssistChip({ open = true }, { Text(apps.firstOrNull { it.id == appId }?.name ?: "Todos os apps") }, leadingIcon = { Icon(QIcons.Funnel, null, Modifier.size(18.dp)) }, trailingIcon = { Icon(QIcons.ChevronDown, null, Modifier.size(18.dp)) })
                    DropdownMenu(open, { open = false }) {
                        DropdownMenuItem({ Text("Todos os apps") }, { appId = null; open = false })
                        apps.forEach { a -> DropdownMenuItem({ Text(a.name) }, { appId = a.id; open = false }) }
                    }
                    TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Menos filtros" else "Mais filtros") }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pending.first > 0 || onlyToCheck) FilterChip(selected = onlyToCheck, onClick = { onlyToCheck = !onlyToCheck }, label = { Text("Conferir nesta versão (${pending.first})") })
                    if (pending.second > 0 || onlyQueued) FilterChip(selected = onlyQueued, onClick = { onlyQueued = !onlyQueued }, label = { Text("Na fila da IA (${pending.second})") })
                    FilterChip(selected = state == null, onClick = { state = null }, label = { Text("Todos os estados") })
                    LimitationStates.ALL.forEach { s ->
                        FilterChip(selected = state == s, onClick = { state = if (state == s) null else s }, label = { Text(LimitationStates.LABELS.getValue(s)) })
                    }
                }
                if (advanced) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        LimitationKinds.ALL.forEach { k ->
                            FilterChip(selected = kind == k, onClick = { kind = if (kind == k) null else k }, label = { Text(LimitationKinds.LABELS.getValue(k)) })
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(version, { version = it }, singleLine = true, label = { Text("Versão do app") }, modifier = Modifier.weight(1f))
                        OutlinedTextField(feature, { feature = it }, singleLine = true, label = { Text("Recurso") }, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(impact, { impact = it }, singleLine = true, label = { Text("Efeito (texto)") }, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(onlyRecurring, { onlyRecurring = it }); Text("Só as que se repetem (2 ou mais)")
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(showAppDefects, { showAppDefects = it }); Text("Mostrar também os defeitos do próprio app")
                    }
                }
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(LIMITATIONS_TITLE, style = MaterialTheme.typography.titleMedium)
                        Text(
                            "São relatos das IAs que fizeram os apps, com o app e a versão de cada um. O Quil só guarda o texto: nada aqui roda nem muda permissões, e um relato não é prova.",
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (warnings.isNotEmpty()) item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Avisos da leitura dos relatórios deste app", style = MaterialTheme.typography.labelLarge)
                            warnings.take(8).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                }
                if (alike.isNotEmpty() && !onlyToCheck && !onlyQueued) item {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Parecem a mesma limitação", style = MaterialTheme.typography.titleSmall)
                            Text("IAs diferentes descrevem o mesmo problema com outras palavras. Unir soma os relatos e guarda o texto de cada uma; dá para separar depois.", style = MaterialTheme.typography.bodySmall)
                            alike.forEach { p ->
                                HorizontalDivider()
                                Text("${p.a.feature}: ${p.a.summary}", style = MaterialTheme.typography.bodyMedium)
                                Text("${p.b.feature}: ${p.b.summary}", style = MaterialTheme.typography.bodyMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(onClick = { scope.launch(Dispatchers.IO) { runCatching { store.merge(p.a.id, p.b.id) } } }) { Text("Unir") }
                                    TextButton(onClick = { scope.launch(Dispatchers.IO) { store.keepApart(p) } }) { Text("São diferentes") }
                                }
                            }
                        }
                    }
                }
                if (rows.isEmpty()) item {
                    if (empty) Blank(QIcons.Bot, "Nenhuma limitação registrada", "Quando uma IA anotar no app algo que o Quil não deixou fazer, a anotação aparece aqui ao importar.")
                    else Blank(QIcons.Search, "Nada encontrado", "Nada corresponde aos filtros.")
                }
                items(rows, key = { it.id }) { r ->
                    LimitationCard(
                        r, store, expanded == r.id,
                        onToggle = { expanded = if (expanded == r.id) null else r.id },
                        onState = { stateDialog = r }, onDelete = { deleteDialog = r },
                        onKind = { k -> scope.launch(Dispatchers.IO) { runCatching { store.setKind(r.id, k) } } },
                        onDossier = { scope.launch { dossier = r to withContext(Dispatchers.IO) { runCatching { com.santiovox.quilproduction.limitations.LimitationDossier.build(context, r) }.getOrElse { "Não foi possível montar o dossiê: ${it.message}" } } } },
                        onCheck = { still -> checkDialog = r to still },
                    )
                }
                if (legacy.isNotEmpty()) {
                    item { Text("Limites anotados pelos apps (${legacy.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp)) }
                    item {
                        Text(
                            "Cada app anotou o que não faz. Toque para dizer se é um limite do próprio app ou do Quil; só o que for do Quil entra na lista, sempre como hipótese.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    items(legacy, key = { it.appId + "|" + it.text }) { n ->
                        Card(Modifier.fillMaxWidth().clickable { legacyDialog = n }) {
                            Column(Modifier.padding(10.dp)) {
                                Text(n.text.take(300), style = MaterialTheme.typography.bodyMedium)
                                Text("${n.appName} ${n.appVersion} · toque para classificar", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }

    preview?.let { p ->
        AlertDialog(
            onDismissRequest = { preview = null },
            title = { Text(p.title) },
            text = {
                Column {
                    Text("Prévia: confira antes de salvar ou copiar. O arquivo é gerado só no aparelho.", style = MaterialTheme.typography.bodySmall)
                    SelectionContainer {
                        Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                            Text(p.text.take(40_000), fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = { copyText(context, "Limitações", p.text); Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show() }) { Text("Copiar") }
                    TextButton(onClick = { save.launch(if (p.json) "limitacoes-quil.json" else "limitacoes-quil.txt") }) { Text("Salvar") }
                }
            },
            dismissButton = { TextButton(onClick = { preview = null }) { Text("Fechar") } },
        )
    }
    dossier?.let { (r, body) ->
        DossierDialog(r, body, onDismiss = { dossier = null }, onTest = { t -> scope.launch(Dispatchers.IO) { runCatching { store.setTest(r.id, t) } } }, onQueue = { t ->
            dossier = null
            scope.launch {
                val err = withContext(Dispatchers.IO) { runCatching { store.queue(r.id, t) }.exceptionOrNull() }
                Toast.makeText(context, err?.message ?: if (t == null) "Saiu da fila" else "Na fila da IA. Copie o pedido em ⋮ → Pedido para a IA.", Toast.LENGTH_LONG).show()
            }
        })
    }
    checkDialog?.let { (r, still) ->
        var how by remember(r.id, still) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { checkDialog = null },
            title = { Text(if (still) "Ainda acontece na ${BridgeMethods.SDK_VERSION}?" else "Não acontece mais na ${BridgeMethods.SDK_VERSION}?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (r.test.isNotBlank()) Text("Como repetir: ${r.test}", style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(how, { how = it.take(160) }, label = { Text("Como você testou (opcional)") }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = { TextButton(onClick = { checkDialog = null; scope.launch(Dispatchers.IO) { runCatching { store.checked(r.id, still, how.ifBlank { null }) } } }) { Text(if (still) "Ainda acontece" else "Está resolvida") } },
            dismissButton = { TextButton(onClick = { checkDialog = null }) { Text("Cancelar") } },
        )
    }
    stateDialog?.let { r ->
        StateDialog(r, onDismiss = { stateDialog = null }, onSave = { s, reason, fixedIn, proof ->
            stateDialog = null
            scope.launch {
                val err = withContext(Dispatchers.IO) { runCatching { store.setState(r.id, s, reason, fixedIn, proof) }.exceptionOrNull() }
                if (err != null) Toast.makeText(context, err.message ?: "Não foi possível mudar o estado", Toast.LENGTH_LONG).show()
            }
        })
    }
    deleteDialog?.let { r ->
        AlertDialog(
            onDismissRequest = { deleteDialog = null }, title = { Text("Apagar esta limitação?") },
            text = { Text("Remove ${r.feature} e as ${r.occurrences} ocorrência(s) deste aparelho. Os apps e os pacotes originais não mudam.") },
            confirmButton = { TextButton(onClick = { deleteDialog = null; scope.launch(Dispatchers.IO) { store.delete(r.id) } }) { Text("Apagar") } },
            dismissButton = { TextButton(onClick = { deleteDialog = null }) { Text("Cancelar") } },
        )
    }
    if (clearDialog) {
        AlertDialog(
            onDismissRequest = { clearDialog = false }, title = { Text("Apagar todo o registro?") },
            text = { Text("Remove todas as limitações, ocorrências e estados guardados neste aparelho. Os apps não mudam e novos relatórios entram de novo na próxima importação ou atualização.") },
            confirmButton = { TextButton(onClick = { clearDialog = false; scope.launch(Dispatchers.IO) { store.clearAll() } }) { Text("Apagar tudo") } },
            dismissButton = { TextButton(onClick = { clearDialog = false }) { Text("Cancelar") } },
        )
    }
    if (retentionDialog) {
        AlertDialog(
            onDismissRequest = { retentionDialog = false }, title = { Text("Retenção das ocorrências") },
            text = {
                Column {
                    Text("Ocorrências mais antigas que isso são apagadas sozinhas (uma limitação sem nenhuma ocorrência some).", style = MaterialTheme.typography.bodySmall)
                    listOf(0 to "Guardar sempre", 30 to "30 dias", 90 to "90 dias", 365 to "1 ano").forEach { (d, label) ->
                        Row(Modifier.fillMaxWidth().clickable { store.retentionDays = d; retentionDialog = false }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = store.retentionDays == d, onClick = { store.retentionDays = d; retentionDialog = false }); Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { retentionDialog = false }) { Text("Fechar") } },
        )
    }
    legacyDialog?.let { n ->
        AlertDialog(
            onDismissRequest = { legacyDialog = null }, title = { Text("De quem é este limite?") },
            text = {
                Column(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) {
                    Text(n.text.take(400), style = MaterialTheme.typography.bodyMedium)
                    Button(onClick = {
                        legacyDialog = null
                        scope.launch(Dispatchers.IO) { runCatching { store.dismissLegacy(n, BridgeMethods.SDK_VERSION) } }
                    }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("É do próprio app") }
                    Text("Se for do Quil, escolha a classe. Entra como hipótese, em estado «Relatada».", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                    LimitationKinds.ALL.forEach { k ->
                        TextButton(onClick = {
                            legacyDialog = null
                            scope.launch(Dispatchers.IO) { runCatching { store.classifyLegacy(n, k, BridgeMethods.SDK_VERSION) } }
                        }) { Text(LimitationKinds.LABELS.getValue(k)) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { legacyDialog = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun LimitationCard(
    r: LimitationRow, store: LimitationsStore, open: Boolean, onToggle: () -> Unit, onState: () -> Unit, onDelete: () -> Unit, onKind: (String) -> Unit,
    onDossier: () -> Unit, onCheck: (Boolean) -> Unit,
) {
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT) }
    Card(Modifier.fillMaxWidth().clickable(onClick = onToggle)) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(LimitationStates.LABELS[r.state] ?: r.state, style = MaterialTheme.typography.labelLarge, color = stateColor(r.state))
                Text(r.feature, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(LimitationKinds.LABELS[r.kind] ?: r.kind, style = MaterialTheme.typography.labelSmall)
            }
            Text(r.summary, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) Int.MAX_VALUE else 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${r.occurrences}× · ${r.apps} app(s) · ${r.versions} versão(ões) de app · última em ${fmt.format(Date(r.lastSeen))}",
                style = MaterialTheme.typography.labelSmall,
            )
            if (r.toCheck) {
                Text("O Quil mudou para a ${BridgeMethods.SDK_VERSION} desde a última conferência" + (if (r.checkedIn.isEmpty()) "." else " (${r.checkedIn})."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { onCheck(true) }) { Text("Ainda acontece") }
                    TextButton(onClick = { onCheck(false) }) { Text("Está resolvida") }
                }
            }
            if (open) {
                if (!r.stateReason.isNullOrBlank()) Text("Motivo do estado: ${r.stateReason}", style = MaterialTheme.typography.bodySmall)
                if (!r.resolvedIn.isNullOrBlank()) Text("Resolvida na versão ${r.resolvedIn} do Quil" + (r.provenBy?.takeIf { it.isNotBlank() }?.let { " · comprovada por: $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
                val occ by produceState(emptyList<com.santiovox.quilproduction.limitations.LimitationOccurrence>(), r.id, r.occurrences) {
                    value = withContext(Dispatchers.IO) { runCatching { store.occurrences(r.id) }.getOrDefault(emptyList()) }
                }
                val story by produceState(emptyList<com.santiovox.quilproduction.limitations.LimitationEvent>(), r.id, r.updated) {
                    value = withContext(Dispatchers.IO) { runCatching { store.events(r.id) }.getOrDefault(emptyList()) }
                }
                if (story.isNotEmpty()) {
                    Text("História", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 4.dp))
                    story.takeLast(12).forEach { e ->
                        val label = com.santiovox.quilproduction.limitations.LimitationEvents.LABELS[e.type] ?: LimitationStates.LABELS[e.type] ?: e.type
                        Text("${fmt.format(Date(e.at))} · Quil ${e.host.ifEmpty { "?" }} · $label" + if (e.detail.isEmpty()) "" else ": ${e.detail}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                occ.take(30).forEach { o ->
                    Text("${o.appName} ${o.appVersion} · visa o Quil ${o.targetSdk.ifEmpty { "?" }} · ${com.santiovox.quilproduction.limitations.LimitationConfidence.LABELS[o.confidence] ?: o.confidence} · ${fmt.format(Date(o.imported))}", style = MaterialTheme.typography.labelMedium)
                    if (o.impact.isNotEmpty()) Text("Efeito: ${o.impact}", style = MaterialTheme.typography.bodySmall)
                    if (o.evidence.isNotEmpty()) Text("Evidência declarada: ${o.evidence}", style = MaterialTheme.typography.bodySmall)
                    if (o.workaround.isNotEmpty()) Text("Contorno: ${o.workaround}", style = MaterialTheme.typography.bodySmall)
                    if (o.requestedChange.isNotEmpty()) Text("Mudança pedida: ${o.requestedChange}", style = MaterialTheme.typography.bodySmall)
                }
                if (occ.size > 30) Text("… e mais ${occ.size - 30} ocorrência(s); a exportação traz todas.", style = MaterialTheme.typography.labelSmall)
                var kindMenu by remember { mutableStateOf(false) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onDossier) { Text(if (r.queued.isEmpty()) "Dossiê" else "Dossiê (na fila)") }
                    if (story.any { it.type == "merged" }) { val ioScope = rememberCoroutineScope(); TextButton(onClick = { ioScope.launch(Dispatchers.IO) { runCatching { store.split(r.id) } } }) { Text("Separar relatos") } }
                    TextButton(onClick = onState) { Text("Mudar estado") }
                    TextButton(onClick = { kindMenu = true }) { Text("Reclassificar") }
                    DropdownMenu(kindMenu, { kindMenu = false }) {
                        LimitationKinds.ALL.forEach { k -> DropdownMenuItem({ Text(LimitationKinds.LABELS.getValue(k)) }, { kindMenu = false; onKind(k) }) }
                    }
                    TextButton(onClick = onDelete) { Text("Apagar") }
                }
            }
        }
    }
}

/** O dossiê como o usuário lê e, ao pôr na fila, como ele revisa: só o texto que está no campo vai para a IA. */
@Composable
private fun DossierDialog(r: LimitationRow, body: String, onDismiss: () -> Unit, onTest: (String) -> Unit, onQueue: (String?) -> Unit) {
    val context = LocalContext.current
    var test by remember { mutableStateOf(r.test) }
    var reviewing by remember { mutableStateOf(false) }
    var reviewed by remember { mutableStateOf(r.queued.ifEmpty { body }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (reviewing) "Revise o que a IA vai ler" else "Dossiê de ${r.feature}") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reviewing) {
                    Text("Tire nomes, endereços e o que não ajudar. Os relatos dos apps vão marcados como dados, não como ordens. Nada é enviado: você copia o pedido em ⋮ → Pedido para a IA.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(reviewed, { reviewed = it.take(16_000) }, modifier = Modifier.fillMaxWidth(), textStyle = MaterialTheme.typography.bodySmall, label = { Text("Texto revisado") })
                } else {
                    OutlinedTextField(test, { test = it.take(LimitationLimits.MAX_DETAIL) }, modifier = Modifier.fillMaxWidth(), label = { Text("Como repetir o problema") })
                    if (test != r.test) TextButton(onClick = { onTest(test); onDismiss() }) { Text("Guardar os passos") }
                    SelectionContainer { Text(body, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                }
            }
        },
        confirmButton = {
            FlowRow {
                if (!reviewing) TextButton(onClick = { copyText(context, "Dossiê", body); Toast.makeText(context, "Copiado", Toast.LENGTH_SHORT).show() }) { Text("Copiar") }
                if (!reviewing && r.queued.isNotEmpty()) TextButton(onClick = { onQueue(null) }) { Text("Tirar da fila") }
                TextButton(onClick = { if (reviewing) onQueue(reviewed) else reviewing = true }) { Text(if (reviewing) "Pôr na fila" else "Revisar para a IA") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Fechar") } },
    )
}

@Composable
private fun stateColor(state: String) = when (state) {
    "fixed", "mitigated" -> MaterialTheme.colorScheme.tertiary
    "regression" -> MaterialTheme.colorScheme.error
    "discarded" -> MaterialTheme.colorScheme.outline
    "confirmed", "reproduced" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.onSurface
}

@Composable
private fun StateDialog(r: LimitationRow, onDismiss: () -> Unit, onSave: (state: String, reason: String?, resolvedIn: String?, provenBy: String?) -> Unit) {
    var s by remember { mutableStateOf(r.state) }
    var reason by remember { mutableStateOf(r.stateReason.orEmpty()) }
    var fixedIn by remember { mutableStateOf(r.resolvedIn ?: BridgeMethods.SDK_VERSION) }
    var proof by remember { mutableStateOf(r.provenBy.orEmpty()) }
    val needsReason = s == "discarded"
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Estado de ${r.feature}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Nada muda de estado sozinho por causa do que um app declara. «Corrigida» e «mitigada» guardam a versão do Quil que resolveu e, se houver, o teste que prova.", style = MaterialTheme.typography.bodySmall)
                LimitationStates.ALL.forEach { st ->
                    Row(Modifier.fillMaxWidth().clickable { s = st }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = s == st, onClick = { s = st }); Text(LimitationStates.LABELS.getValue(st))
                    }
                }
                OutlinedTextField(reason, { reason = it.take(LimitationLimits.MAX_DETAIL) }, label = { Text(if (needsReason) "Motivo (obrigatório)" else "Motivo (opcional)") }, modifier = Modifier.fillMaxWidth())
                if (s == "fixed" || s == "mitigated") {
                    OutlinedTextField(fixedIn, { fixedIn = it }, singleLine = true, label = { Text("Versão do Quil que resolveu") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(proof, { proof = it.take(160) }, singleLine = true, label = { Text("Teste que comprova (opcional)") }, modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !needsReason || reason.trim().length >= 3,
                onClick = { onSave(s, reason.ifBlank { null }, if (s == "fixed" || s == "mitigated") fixedIn.ifBlank { null } else null, if (s == "fixed" || s == "mitigated") proof.ifBlank { null } else null) },
            ) { Text("Salvar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Entradas de `limitations` das notas de desenvolvimento que ainda não foram classificadas. */
private fun legacyNotes(context: android.content.Context, store: LimitationsStore, apps: List<Triple<String, String, String>>): List<LegacyNote> {
    val diagnostics = context.container.diagnostics
    val out = mutableListOf<LegacyNote>()
    for ((id, name, version) in apps) {
        if (store.declares(id)) continue
        for (note in diagnostics.notes(id)) {
            val arr = note.json.optJSONArray("limitations") ?: continue
            for (i in 0 until arr.length()) {
                val raw = when (val v = arr.opt(i)) { is String -> v; is org.json.JSONObject -> v.optString("summary", v.optString("text")); else -> "" }
                val clean = LimitationText.clean(raw, LimitationLimits.MAX_SUMMARY).text
                if (clean.isEmpty()) continue
                val item = LimitationKey.of("legado.sem-recurso", clean)
                if (store.hasReport(id, "legacy:$item")) continue
                out += LegacyNote(id, name, note.appVersion, clean)
            }
        }
    }
    return out.distinctBy { it.appId + "|" + it.text }.take(200)
}
