@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.ui.draw.clip
import com.santiovox.quilproduction.window.WindowPolicy
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.FloatingService
import com.santiovox.quilproduction.runtime.Shortcuts
import com.santiovox.quilproduction.runtime.VirtualHost
import com.santiovox.quilproduction.runtime.WebDataCleaner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.santiovox.quilproduction.data.AppDates
import java.text.DateFormat
import java.util.Date

/** As páginas da ficha de um app. */
enum class DetailPage(val id: String, val title: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    PERMISSIONS("permissoes", "Permissões", QIcons.ShieldCheck), WINDOW("janela", "Janela e motor da página", QIcons.AppWindow), SAFETY("isolamento", "Isolamento", QIcons.Lock),
    DATA("versoes", "Versões e cópias", QIcons.History), HEALTH("saude", "Erros e atividade", QIcons.Activity), TOOLS("ferramentas", "Ferramentas e SDK", QIcons.Plug), INFO("informacoes", "Informações", QIcons.Info);
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/**
 * A ficha de um app: abrir, o que chama atenção agora e as páginas de cada assunto. Em tela larga a ficha fica à esquerda e a página à direita; no
 * telefone, uma de cada vez.
 */
@Composable
fun DetailsScreen(appId: String, page: String?, onPage: (String) -> Unit, onGo: (String) -> Unit, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val repo = LocalContext.current.container.repository
    val app by remember(appId) { repo.observe(appId) }.collectAsStateWithLifecycle(initialValue = null)
    var loadedOnce by remember { mutableStateOf(false) }
    LaunchedEffect(app) { if (app != null) loadedOnce = true else if (loadedOnce) onBack() } // app removido: sai da tela
    val at = DetailPage.of(page); val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 900
    if (wide) Row(Modifier.fillMaxSize()) {
        androidx.compose.foundation.layout.Box(Modifier.width(400.dp)) { DetailsCard(appId, app, at ?: DetailPage.PERMISSIONS, onPage, onGo, onBack, onOpen, came = at != null) }
        androidx.compose.foundation.layout.Box(Modifier.weight(1f)) { DetailsPage(appId, app, at ?: DetailPage.PERMISSIONS, onGo, null) }
    } else if (at == null) DetailsCard(appId, app, null, onPage, onGo, onBack, onOpen) else DetailsPage(appId, app, at, onGo, onBack)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DetailsCard(appId: String, app: AppEntity?, at: DetailPage?, onPage: (String) -> Unit, onGo: (String) -> Unit, onBack: () -> Unit, onOpen: (String) -> Unit, came: Boolean = false) {
    val context = LocalContext.current; val repo = context.container.repository; val scope = rememberCoroutineScope()
    var confirmRemove by remember { mutableStateOf(false) }; var confirmOverlay by remember { mutableStateOf(false) }
    Page("Detalhes", onBack) { pad ->
        val a = app ?: return@Page GoneApp(appId, pad)
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.padding(4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                AppIcon(a, size = 72.dp)
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.headlineSmall)
                    Text(listOfNotNull(if (a.version == "-") "sem versão" else "versão ${a.version}", a.developer.ifEmpty { null }, formatSize(a.sizeBytes)).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (a.description.isNotBlank()) Text(a.description, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium)
            Button(onClick = { onOpen(a.id) }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Icon(QIcons.Play, null, Modifier.size(20.dp)); Spacer(Modifier.width(8.dp)); Text("Abrir") }
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable fun quick(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, go: () -> Unit) = androidx.compose.material3.AssistChip(go, { Text(text) }, leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
                if (Shortcuts.canPin(context)) quick("Fixar na tela inicial", QIcons.Smartphone) { scope.launch { pinWithFeedback(context, repo, a) } }
                if (QuilPermission.OVERLAY.id in a.declaredPermissions && a.stateOf(QuilPermission.OVERLAY) != PermState.DENY) quick("Janela flutuante", QIcons.AppWindow) { if (a.can(QuilPermission.OVERLAY)) FloatingService.start(context, a) else confirmOverlay = true }
                // partes do app que o autor declarou (`shortcuts`)
                if (Shortcuts.canPin(context)) a.links.shortcuts.forEach { part -> quick("Fixar “${part.name}”", QIcons.Link) { scope.launch { if (!Shortcuts.requestPin(context, repo, a, part)) android.widget.Toast.makeText(context, "Este launcher não permite fixar atalhos", android.widget.Toast.LENGTH_LONG).show() } } }
            }
            // Parar também daqui: a notificação pode ter sido dispensada (o Android 14+ permite) ou desligada.
            var running by remember(a.id) { mutableStateOf(false) }
            LifecycleResumeEffect(a.id) { running = context.container.keeper.isActiveForApp(a.id); onPauseOrDispose { } }
            if (running) Notice("Este app continua rodando em segundo plano.", action = "Parar a execução em segundo plano") { context.container.keeper.releaseApp(a.id); running = false }

            val diag = context.container.diagnostics; val revision by diag.revision.collectAsState()
            val errors by produceState(0, a.id, revision) { value = withContext(Dispatchers.IO) { runCatching { diag.counts(a.id).optInt("openErrors") }.getOrDefault(0) } }
            val perf by com.santiovox.quilproduction.perf.PerfHub.changes.collectAsState()
            val mode = remember(a.id, perf) { com.santiovox.quilproduction.perf.PerfProfiles.chosen(context, a.id)?.mode?.label ?: "Igual aos outros apps" }
            Group {
                for (p in DetailPage.entries) {
                    val (note, bad) = when (p) {
                        DetailPage.PERMISSIONS -> permissionSummary(a) to false
                        DetailPage.WINDOW -> com.santiovox.quilproduction.runtime.WebEngines.of(context, a.id).label to false
                        DetailPage.SAFETY -> (if (com.santiovox.quilproduction.runtime.Isolation.strict(context, a.id)) "Sem rede nenhuma, num processo separado" else "Separado dos outros apps") to false
                        DetailPage.DATA -> "Voltar a uma versão, atualizar com um pacote" to false
                        DetailPage.HEALTH -> (when (errors) { 0 -> "Nenhum erro aberto"; 1 -> "1 erro aberto"; else -> "$errors erros abertos" }) to (errors > 0)
                        DetailPage.TOOLS -> "O que ele oferece aos outros apps e à IA" to false
                        DetailPage.INFO -> "Datas, assinatura e origem" to false
                    }
                    Line(p.title, if (p == at) (if (came) Modifier.firstFocus() else Modifier).padding(horizontal = 6.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.secondaryContainer) else Modifier, p.icon, note, if (bad) LocalStatusColors.current.bad else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { onPage(p.id) })
                    if (p == DetailPage.PERMISSIONS) Line("Desempenho", icon = QIcons.Gauge, note = mode, onClick = { onGo("desempenho/${a.id}") })
                    if (p == DetailPage.PERMISSIONS) Line("Controle", icon = QIcons.Gamepad2, note = remember(a.id, came) { com.santiovox.quilproduction.pad.PadProfiles.load(context, a.id).let { q -> if (q.touch) "${q.mode.label}, com controles na tela" else q.mode.label } }, onClick = { onGo("controle/${a.id}") })
                }
            }
            Group {
                Line("Continuar em outro aparelho", icon = QIcons.MonitorSmartphone, note = "Leva o app, os dados e o ponto em que você parou.", onClick = { onGo("continuar/${a.id}") })
                Line("Exportar o app", icon = QIcons.Share2, note = "Para distribuir: sem seus dados, senhas nem permissões.", onClick = { onGo("exportar/${a.id}") })
                if (QuilPermission.INTERFACE.id in a.declaredPermissions) Line("Usar como interface do Quil", icon = QIcons.Palette, onClick = { com.santiovox.quilproduction.runtime.Morph.begin(context, a) })
            }
            TextButton(onClick = { confirmRemove = true }, modifier = Modifier.fillMaxWidth()) { Icon(QIcons.Trash2, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error); Spacer(Modifier.width(8.dp)); Text("Remover app e seus dados", color = MaterialTheme.colorScheme.error) }
        }

        if (confirmOverlay) AlertDialog(
            onDismissRequest = { confirmOverlay = false },
            title = { Text("Permitir tela flutuante?") },
            text = { Text("${a.name} poderá aparecer numa janela sobre outros apps. Você pode mudar isso em Permissões.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmOverlay = false
                    scope.launch { repo.setPermissionState(a.id, QuilPermission.OVERLAY, PermState.ALLOW); repo.get(a.id)?.let { FloatingService.start(context, it) } }
                }) { Text("Permitir e abrir") }
            },
            dismissButton = { TextButton(onClick = { confirmOverlay = false }) { Text("Cancelar") } },
        )
        if (confirmRemove) AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remover ${a.name}?") },
            text = { Text("O app e TODOS os dados dele (localStorage, IndexedDB, cookies) serão apagados do aparelho. Isso não pode ser desfeito.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    scope.launch {
                        com.santiovox.quilproduction.runtime.EmergencyStop.stop(context, a.id) // aberto, ele regravaria o que se apaga e continuaria nos recentes
                        WebDataCleaner.clear(context, a.id)
                        Shortcuts.disable(context, a.id)
                        com.santiovox.quilproduction.runtime.AppCleanup.onRemove(context, a.id)
                        repo.remove(a.id)
                    }
                }) { Text("Remover", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancelar") } },
        )
    }
}

private fun permissionSummary(a: AppEntity): String {
    val seen = QuilPermission.entries.filter { it.id in a.declaredPermissions || a.stateOf(it) != PermState.ASK }; if (seen.isEmpty()) return "Não pediu nenhuma"
    fun n(s: PermState, one: String, many: String) = seen.count { a.stateOf(it) == s }.let { if (it == 0) null else "$it " + if (it == 1) one else many }
    return listOfNotNull(n(PermState.ALLOW, "permitida", "permitidas"), n(PermState.ASK, "pergunta ao usar", "perguntam ao usar"), n(PermState.DENY, "negada", "negadas")).joinToString(", ")
}

@Composable
private fun DetailsPage(appId: String, app: AppEntity?, page: DetailPage, onGo: (String) -> Unit, onBack: (() -> Unit)?) {
    val context = LocalContext.current
    Page(page.title, onBack, arrive = onBack != null) { pad ->
        val a = app ?: return@Page if (onBack != null) GoneApp(appId, pad) else Unit // em tela larga a ficha ao lado já diz
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (page) {
                DetailPage.PERMISSIONS -> Permissions(a)
                DetailPage.WINDOW -> { WindowSection(a); EngineSection(a) }
                DetailPage.SAFETY -> IsolationSection(a)
                DetailPage.DATA -> { VersionsSection(a); PatchSection(a) }
                DetailPage.HEALTH -> Health(a, onGo)
                DetailPage.TOOLS -> { NexusDetailsSection(a); SdkSection(a) }
                DetailPage.INFO -> {
                    GroupTitle("O app")
                    Group {
                        Line("Tipo", note = if (a.isBundle) "Pacote com vários arquivos. Começa por ${a.entry}." else "Um arquivo só (.html).", icon = QIcons.Package)
                        Line("Tamanho", note = formatSize(a.sizeBytes), icon = QIcons.HardDrive)
                        if (a.developer.isNotEmpty()) Line("Autor declarado", note = a.developer, icon = QIcons.User)
                        Line("Assinatura", note = a.signer.ifEmpty { "Sem assinatura: não dá para saber quem fez." }, icon = QIcons.Key)
                    }
                    GroupTitle("Datas")
                    // V5 item 11: três datas com significados diferentes, guardadas em UTC e mostradas no fuso de agora
                    Group { AppDates.lines(a, rememberLocalZone(), java.util.Locale.getDefault()).forEach { Line(it.label, note = it.value) } }
                    if (a.links.share != null || a.runtimes.isNotEmpty() || a.dependencies.isNotEmpty()) {
                        GroupTitle("O que ele usa")
                        Group {
                            a.links.share?.let { s -> Line("Recebe pelo menu Compartilhar", note = (s.accept + if (s.text) listOf("texto e links") else emptyList()).joinToString(", ")) }
                            if (a.runtimes.isNotEmpty()) Line("Motores", note = a.runtimes.joinToString(", "))
                            if (a.dependencies.isNotEmpty()) Line("Dependências declaradas", note = a.dependencies.sorted().joinToString("\n"))
                        }
                    }
                    GroupTitle("Identificação técnica")
                    androidx.compose.foundation.text.selection.SelectionContainer { Group { Line("Id do manifesto", note = a.manifestId); Line("Endereço isolado", note = VirtualHost.origin(a.id)); Line("SHA-256", note = a.sha256) } }
                }
            }
        }
    }
}

@Composable
private fun Permissions(a: AppEntity) {
    val repo = LocalContext.current.container.repository; val scope = rememberCoroutineScope()
    fun set(p: QuilPermission): (PermState) -> Unit = { st -> scope.launch { repo.setPermissionState(a.id, p, st) } }
    Text("Permitir vale sempre; Perguntar mostra um aviso quando o app usar; Negar vale na hora, mesmo com ele aberto.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val declared = a.declaredPermissions.mapNotNull { QuilPermission.fromId(it) }
    // O que o usuário já decidiu (permitiu/negou no diálogo) aparece em cima mesmo se o app não declarou: ele precisa ver e poder desfazer.
    val decidedUndeclared = QuilPermission.entries.filter { it !in declared && a.stateOf(it) != PermState.ASK }
    val others = QuilPermission.entries.filter { it !in declared && it !in decidedUndeclared }
    if (declared.isEmpty()) Notice(if (a.hasManifest) "Este app não pediu nenhuma permissão. Se tentar usar alguma, o Quil pergunta e avisa que ela não foi declarada." else "Este app não tem manifesto. Se tentar usar algum recurso, o Quil pergunta e avisa que ele não foi declarado.")
    declared.forEach { PermissionStateRow(it, a.stateOf(it), declared = true, set(it)) }
    decidedUndeclared.forEach { PermissionStateRow(it, a.stateOf(it), declared = false, set(it)) }
    var showOthers by remember { mutableStateOf(false) }
    TextButton(onClick = { showOthers = !showOthers }) { Text(if (showOthers) "Ocultar as outras permissões" else "Ver as outras permissões (${others.size})") }
    if (showOthers) others.groupBy { it.group }.forEach { (group, perms) -> GroupTitle(group.title); perms.forEach { PermissionStateRow(it, a.stateOf(it), declared = false, set(it)) } }
    Text(
        "Ao negar, os canais abertos por aquela permissão são fechados. Se ela valia para a própria página (internet, câmera, microfone, localização, sensores), a página é recarregada.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Health(a: AppEntity, onGo: (String) -> Unit) {
    val context = LocalContext.current; val scope = rememberCoroutineScope(); val diag = context.container.diagnostics; val revision by diag.revision.collectAsState()
    val counts by produceState(org.json.JSONObject(), a.id, revision) { value = withContext(Dispatchers.IO) { runCatching { diag.counts(a.id) }.getOrDefault(org.json.JSONObject()) } }
    val limitCount by produceState(0, a.id) { value = withContext(Dispatchers.IO) { runCatching { context.container.limitations.countsByApp()[a.id] ?: 0 }.getOrDefault(0) } }
    Group {
        val n = counts.optInt("openErrors"); val f = counts.optInt("pendingFeedback")
        Line("Feedback e Erros", icon = QIcons.TriangleAlert, note = if (n + f == 0) "Nada pendente" else "$n erros, $f feedbacks", onClick = { onGo("feedback/${a.id}") })
        Line("Limitações percebidas pelas IAs", icon = QIcons.CircleHelp, note = if (limitCount > 0) "$limitCount anotadas" else "Nenhuma anotada", onClick = { onGo("limitacoes/${a.id}") })
        // feedback nativo mesmo que o app não tenha botão, esteja quebrado ou nem abra (item 42)
        Line("Contar um problema ou sugerir algo", icon = QIcons.Pencil, onClick = {
            val activity = context as? android.app.Activity ?: return@Line
            scope.launch {
                val written = com.santiovox.quilproduction.runtime.FeedbackDialog.show(activity, a.name) ?: return@launch
                com.santiovox.quilproduction.runtime.DiagnosticsModule.submitNative(diag, a, written, "quil-detalhes")
                android.widget.Toast.makeText(context, "Feedback guardado em Feedback e Erros", android.widget.Toast.LENGTH_SHORT).show()
            }
        })
    }
    val hasTasks by produceState(false, a.id) { value = withContext(Dispatchers.IO) { com.santiovox.quilproduction.runtime.Scheduler.list(context, a.id).isNotEmpty() } }
    if (hasTasks) { GroupTitle("Tarefas com o app fechado"); BackgroundTasks(a.id) }
    ActivityLogSection(a.id)
    DebugSection(a)
}

/** O que este app andou fazendo (decisões, comandos, servidores, negações). Fica só no aparelho. */
@Composable
private fun ActivityLogSection(appId: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember(appId) { mutableStateOf<List<org.json.JSONObject>?>(null) }
    var open by remember(appId) { mutableStateOf(false) }

    fun load() {
        scope.launch {
            entries = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { context.container.audit.read(appId, 150) }
        }
    }

    GroupTitle("Atividade")
    Group { Line(if (open) "Ocultar a atividade" else "Ver a atividade recente", icon = QIcons.History, note = "O que o app fez com as permissões: o quê e quando.", onClick = { open = !open; if (open) load() }) }
    if (!open) return
    val list = entries ?: return
    if (list.isEmpty()) {
        Text("Nada registrado ainda.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val fmt = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, PT) }
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            list.forEach { e ->
                Text(
                    "${fmt.format(Date(e.optLong("t")))} · ${e.optString("type")} · ${e.optString("detail")}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
            val text = list.joinToString("\n") { "${fmt.format(Date(it.optLong("t")))}\t${it.optString("type")}\t${it.optString("detail")}" }
            val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, text)
            context.startActivity(android.content.Intent.createChooser(send, "Exportar atividade"))
        }) { Text("Exportar") }
        TextButton(onClick = { context.container.audit.clear(appId); entries = emptyList() }) { Text("Limpar") }
    }
}

/** Pede o atalho ao launcher; quem confirma é o usuário, no diálogo do próprio Android. */
internal suspend fun pinWithFeedback(context: android.content.Context, repo: com.santiovox.quilproduction.data.AppRepository, app: AppEntity) {
    val ok = Shortcuts.requestPin(context, repo, app)
    android.widget.Toast.makeText(
        context,
        if (ok) "Confirme no Android para adicionar o atalho" else "Este launcher não permite fixar atalhos",
        android.widget.Toast.LENGTH_LONG,
    ).show()
}

/** Uma permissão com três estados: Permitir / Perguntar / Negar. */
@Composable
private fun PermissionStateRow(perm: QuilPermission, state: PermState, declared: Boolean, onChange: (PermState) -> Unit) {
    Uncover()
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row {
                PermissionBadge(perm)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) {
                    Text(perm.title, style = MaterialTheme.typography.titleMedium)
                    Text(perm.description, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    RiskTag(perm.risk)
                    if (!declared) Text("O app não avisou que usaria.", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            val options = listOf(PermState.ALLOW to "Permitir", PermState.ASK to "Perguntar", PermState.DENY to "Negar")
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                options.forEachIndexed { i, (st, label) ->
                    SegmentedButton(
                        selected = state == st,
                        onClick = { onChange(st) },
                        shape = SegmentedButtonDefaults.itemShape(i, options.size),
                    ) { Text(label) }
                }
            }
        }
    }
}

/**
 * V5 §54: modo offline estrito. Ligado, o app abre num processo que o kernel isola da rede (nem WebRTC sai).
 * Desligado, "sem permissão de rede" no WebView bloqueia o que passa pelo Quil, mas o WebRTC e o `preconnect` ainda conseguem sair.
 */
@Composable
private fun IsolationSection(a: com.santiovox.quilproduction.data.AppEntity) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val iso = com.santiovox.quilproduction.runtime.Isolation
    val supported = com.santiovox.quilproduction.runtime.NetSeal.supported(context)
    val oldWebView = remember { com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() != null }
    var strict by remember(a.id) { mutableStateOf(iso.requested(context, a.id)) }
    var ask by remember { mutableStateOf<Boolean?>(null) }
    var moving by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val blocked = iso.blockedBy(a)
    val container = context.container
    var consent by remember(a.id) { mutableStateOf(com.santiovox.quilproduction.runtime.TermuxInternal.hasConsent(context, a.id)) }
    var stopped by remember(a.id) { mutableStateOf(false) }
    GroupTitle("O que separa este app dos outros")
    Group {
        Line("Página e dados próprios", icon = QIcons.Box, note = "Endereço, armazenamento, cookies e arquivos só dele. Outro app não lê.")
        Line("Um pedido por permissão", icon = QIcons.ShieldCheck, note = permissionSummary(a))
        Line("Processo da página", icon = QIcons.Cpu, note = "O Android roda o código da página num processo sem acesso ao aparelho (${com.santiovox.quilproduction.runtime.WebEngines.of(context, a.id).label}).")
    }
    GroupTitle("Rede")
    Group {
        SwitchLine("Modo offline estrito", strict && supported, { ask = it }, QIcons.CloudOff, enabled = supported && (strict || !oldWebView), note = when {
            !supported -> "Indisponível neste aparelho."
            oldWebView && strict -> "O WebView deste aparelho é antigo demais para este modo. Desligue para o app abrir no GeckoView, ou atualize o WebView."
            oldWebView -> "Precisa de um WebView mais novo que o deste aparelho."
            strict -> "O Android recusa qualquer conexão deste app, inclusive WebRTC."
            else -> "Desligado. Sem a permissão de rede o Quil já bloqueia o que passa por ele, mas não o WebRTC nem a conexão antecipada do WebView."
        })
        if (blocked.isNotEmpty()) Line("Param de funcionar no modo estrito", icon = QIcons.TriangleAlert, note = blocked.joinToString(", "))
    }
    GroupTitle("Programas do Linux")
    Group {
        if (consent) Line("Autorizado a rodar programas", icon = QIcons.Terminal, note = com.santiovox.quilproduction.runtime.NativeWall.inWords + " A autorização vale só para este app.", trailing = { TextButton({ com.santiovox.quilproduction.runtime.TermuxInternal.revoke(context, a.id); consent = false }) { Text("Revogar") } })
        else Line("Sem autorização", icon = QIcons.Terminal, note = "Este app não roda programas do Linux do Quil.")
    }
    GroupTitle("Emergência")
    Group {
        Line(if (stopped) "Parado" else "Parar tudo deste app", icon = QIcons.Power, note = "Fecha a janela e encerra na hora programas, servidores, tarefas e o que estiver em segundo plano. Os dados ficam.", onClick = {
            scope.launch { com.santiovox.quilproduction.runtime.EmergencyStop.stop(context, a.id); stopped = true }
        })
    }
    ask?.let { want ->
        AlertDialog(
            onDismissRequest = { if (moving?.endsWith("…") != true) { ask = null; moving = null } },
            title = { Text(if (want) "Ligar o modo offline estrito?" else "Desligar o modo offline estrito?") },
            text = {
                Text(
                    moving ?: "O app fecha, passa a abrir em outro processo do Quil e leva todos os dados: os arquivos, os bancos e o que o navegador guarda para ele.",
                )
            },
            confirmButton = {
                TextButton(enabled = moving == null || moving!!.startsWith("Não"), onClick = {
                    moving = "Movendo os dados…"
                    scope.launch {
                        runCatching {
                            com.santiovox.quilproduction.runtime.Continuity.quiesce(context, a.id)
                            com.santiovox.quilproduction.runtime.Continuity.settle(context, a.id)
                            com.santiovox.quilproduction.runtime.WebData.move(context, a.id, want)
                        }.onSuccess { iso.setStrict(context, a.id, want); strict = want; ask = null; moving = null }
                            .onFailure { moving = "Não mudou nada: ${it.message}" }
                    }
                }) { Text(if (want) "Ligar" else "Desligar") }
            },
            dismissButton = { TextButton(enabled = moving?.endsWith("…") != true, onClick = { ask = null; moving = null }) { Text("Cancelar") } },
        )
    }
}

/**
 * Motor da página (AD-22): o WebView do Android ou o GeckoView que vem no Quil. Trocar leva os dados que o navegador guarda; se algo falhar no caminho, o
 * app continua no motor em que estava.
 */
@Composable
private fun EngineSection(a: com.santiovox.quilproduction.data.AppEntity) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val engines = com.santiovox.quilproduction.runtime.WebEngines
    var chosen by remember(a.id) { mutableStateOf(engines.chosen(context, a.id)) }
    var ask by remember { mutableStateOf<Pair<com.santiovox.quilproduction.runtime.WebEngine?, Unit>?>(null) }
    var moving by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val why = engines.why(context, a.id)
    val now = engines.of(context, a.id)
    val help = (
        when {
            why != null -> "WebView do Android ${com.santiovox.quilproduction.runtime.WebViewFactory.provider()?.versionName.orEmpty()}. GeckoView: $why"
            now == com.santiovox.quilproduction.runtime.WebEngine.GECKO -> "GeckoView ${com.santiovox.quilproduction.gecko.GeckoEngine.VERSION}, o motor do Firefox, que vem no Quil e não depende do WebView do aparelho. Realidade aumentada atrás da página não funciona nele."
            else -> "WebView do Android ${com.santiovox.quilproduction.runtime.WebViewFactory.provider()?.versionName.orEmpty()}. Se este app aparece errado ou trava, experimente o GeckoView (${com.santiovox.quilproduction.gecko.GeckoEngine.VERSION}), o motor do Firefox que vem no Quil."
        })
    GroupTitle("Motor da página")
    Group {
        if (why == null) (listOf(null) + com.santiovox.quilproduction.runtime.WebEngine.entries).forEach { o ->
            ChoiceLine(when (o) { null -> "Automático"; com.santiovox.quilproduction.runtime.WebEngine.WEBVIEW -> "WebView"; else -> "GeckoView" }, chosen == o, { if (o != chosen) ask = o to Unit }, when (o) {
                null -> "O Quil escolhe. Agora: ${now.label}."; com.santiovox.quilproduction.runtime.WebEngine.WEBVIEW -> "O do Android, atualizado pela loja."; else -> "O do Firefox, dentro do Quil." })
        } else Line(now.label, icon = QIcons.AppWindow)
    }
    Text(help, Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    ask?.let { (want, _) ->
        val busy = moving?.endsWith("…") == true
        AlertDialog(
            onDismissRequest = { if (!busy) { ask = null; moving = null } },
            title = { Text("Usar ${when (want) { null -> "a escolha automática"; else -> want.label }}?") },
            text = { Text(moving ?: "O app fecha e leva os dados que guarda na página (localStorage, IndexedDB, arquivos privados e caches). Se você entrou em alguma conta dentro dele, pode ser preciso entrar de novo.") },
            confirmButton = {
                TextButton(enabled = !busy, onClick = {
                    moving = "Movendo os dados…"
                    scope.launch {
                        runCatching {
                            com.santiovox.quilproduction.runtime.Continuity.quiesce(context, a.id)
                            com.santiovox.quilproduction.runtime.Continuity.settle(context, a.id)
                            engines.choose(context, a.id, want)
                        }.onSuccess { chosen = want; ask = null; moving = null }.onFailure { moving = "Não mudou nada: ${it.message}" }
                    }
                }) { Text("Trocar") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { ask = null; moving = null }) { Text("Cancelar") } },
        )
    }
}

/**
 * Janela do app (V5 itens 15 e 22): tela cheia e zoom. O app declara no manifesto (`display`, `zoom`) e pode pedir em tempo de
 * execução, mas a ESCOLHA DO USUÁRIO vale mais: quem precisa de zoom para ler ou de barras do sistema para navegar decide aqui.
 */
@Composable
private fun WindowSection(a: com.santiovox.quilproduction.data.AppEntity) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { com.santiovox.quilproduction.window.WindowPrefs(context) }
    var display by remember(a.id) { mutableStateOf(prefs.display(a.id)) }
    var zoom by remember(a.id) { mutableStateOf(prefs.zoom(a.id)) }
    var icon by remember(a.id) { mutableStateOf(prefs.exitIcon(a.id)) }
    val general = WindowPolicy.exitIcon(null, prefs.generalExitIcon())
    GroupTitle("Janela")
    Group {
        PickLine("Tela cheia", WindowPolicy.UserDisplay.entries, display, { when (it) { WindowPolicy.UserDisplay.FOLLOW -> "Seguir o app"; WindowPolicy.UserDisplay.ALWAYS -> "Sempre"; WindowPolicy.UserDisplay.NEVER -> "Nunca" } }, { display = it; prefs.setDisplay(a.id, it) }, QIcons.Maximize, when (a.declaredDisplay) {
            WindowPolicy.DISPLAY_IMMERSIVE -> "O app pede tela cheia."
            WindowPolicy.DISPLAY_STANDARD -> "O app pede a janela com as barras do Android."
            else -> if (prefs.fullscreenByDefault()) "O app não pede nada: vale o geral, tela cheia." else "O app não pede nada: vale o geral, com as barras do Android."
        })
        PickLine("Ícone de sair da tela cheia", listOf(null) + WindowPolicy.ExitIcon.entries, icon, { it?.label ?: "Geral" }, { icon = it; prefs.setExitIcon(a.id, it) }, QIcons.Minimize, exitIconHelp(WindowPolicy.exitIcon(icon, general)))
        PickLine("Zoom da página", WindowPolicy.UserZoom.entries, zoom, { when (it) { WindowPolicy.UserZoom.FOLLOW -> "Seguir o app"; WindowPolicy.UserZoom.PAGE -> "Zoom livre"; WindowPolicy.UserZoom.FIXED -> "Fixa" } }, { zoom = it; prefs.setZoom(a.id, it) }, QIcons.Search, when (zoom) {
            WindowPolicy.UserZoom.PAGE -> "Pinçar amplia a página inteira, mesmo que o app bloqueie. Vale na próxima abertura."
            else -> "Pinçar não muda botões nem menus; só mapas e fotos que o app marcou. O tamanho de texto do Android sempre vale."
        })
    }
}

/**
 * SDK deste app (V5 M-21): o que o manifesto declara e o que o código chama de fato. Só LÊ; a única mudança possível é o campo
 * `minQuil` do manifesto, depois de confirmar, e volta pelas "Versões guardadas" (o Quil guarda código e dados antes).
 */
@Composable
private fun SdkSection(a: com.santiovox.quilproduction.data.AppEntity) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val container = context.container
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tick by remember(a.id) { mutableStateOf(0) }
    val report by androidx.compose.runtime.produceState<com.santiovox.quilproduction.manifest.SdkReport?>(null, a.id, a.updatedAt, tick) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.santiovox.quilproduction.manifest.SdkInventory.inspect(context, container.repository.wwwDir(a.id), a.entry, a.isBundle) }.getOrNull()
        }
    }
    var confirm by remember { mutableStateOf<com.santiovox.quilproduction.manifest.ManifestChange?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    GroupTitle("SDK e migração")
    val r = report
    if (r == null) { Group { Line("Lendo o código do app…") }; return }
    Group {
        Line("Versão que o app pede", icon = QIcons.Code, note = r.declaredMinQuil.ifEmpty { "não diz" }.let { if (r.declaredMinQuil.isEmpty()) "O app não diz (minQuil)." else "Quil $it ou mais novo." } + (r.inferredMinQuil?.let { " Pelo código, o mínimo é o Quil $it${if (r.floorIsLowerBound) " ou mais novo" else ""}." } ?: "") + " Este é o Quil ${r.hostSdk}.")
        Line("Funções do Quil em uso", icon = QIcons.Blocks, trailing = { Text("${r.used.size}", style = MaterialTheme.typography.titleMedium) }, note = r.used.take(6).joinToString(", ") { it.name }.ifEmpty { "Nenhuma: é uma página comum." } + if (r.used.size > 6) "…" else "")
        r.findings.forEach { f ->
            val bad = f.level == com.santiovox.quilproduction.manifest.SdkFinding.Level.ERROR
            Line(f.message, icon = if (bad) QIcons.CircleX else if (f.level == com.santiovox.quilproduction.manifest.SdkFinding.Level.WARN) QIcons.TriangleAlert else QIcons.Info, note = if (bad) "Precisa de correção." else null, noteColor = LocalStatusColors.current.bad)
        }
    }
    r.changes.firstOrNull { it.field == "minQuil" }?.let { c ->
        androidx.compose.material3.OutlinedButton(onClick = { confirm = c }, enabled = a.signer.isEmpty()) { Text("Ajustar minQuil para ${c.to}") }
        if (a.signer.isNotEmpty()) Text("Pacote assinado: não dá para editar o manifesto sem invalidar a assinatura.", style = MaterialTheme.typography.bodySmall)
    }
    message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    var limits by remember { mutableStateOf(false) }
    TextButton(onClick = { limits = !limits }) { Text(if (limits) "Esconder o que não foi analisado" else "Não analisado: ver") }
    if (limits) r.notAnalyzed.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    confirm?.let { c ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Ajustar minQuil para ${c.to}?") },
            text = { Text("${c.reason}. O Quil guarda antes o código e os dados atuais; o id, os dados e as permissões concedidas ficam. Para desfazer, use Versões guardadas, aqui em Detalhes.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    scope.launch {
                        message = runCatching { com.santiovox.quilproduction.manifest.SdkMigration.applyMinQuil(context, container.repository, container.stager, a.id, c.to) }
                            .fold({ tick++; "Manifesto ajustado. A versão anterior ficou em Versões guardadas." }, { "Não foi aplicado: ${it.message}" })
                    }
                }) { Text("Ajustar") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancelar") } },
        )
    }
}
