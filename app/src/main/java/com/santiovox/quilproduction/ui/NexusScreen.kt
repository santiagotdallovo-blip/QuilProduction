@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import com.santiovox.quilproduction.nexus.HistoryEntry
import com.santiovox.quilproduction.nexus.NexusBroker
import com.santiovox.quilproduction.nexus.NexusState
import com.santiovox.quilproduction.nexus.ToolEntry
import com.santiovox.quilproduction.nexus.ToolStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Estado de uma ferramenta, em palavras que o usuário entende. */
fun statusLabel(s: ToolStatus) = when (s) {
    ToolStatus.ACTIVE -> "Ativa"
    ToolStatus.DISABLED -> "Desligada"
    ToolStatus.BLOCKED -> "Sem permissão"
    ToolStatus.INVALID -> "Inválida"
}

/** Lê o estado e o histórico do Nexus e os mantém em dia (as escolhas podem mudar por outro processo). */
@Composable
private fun rememberNexus(): Triple<NexusBroker, NexusState, List<HistoryEntry>> {
    val broker = LocalContext.current.container.nexus
    var state by remember { mutableStateOf(NexusState.EMPTY) }
    var history by remember { mutableStateOf<List<HistoryEntry>>(emptyList()) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { broker.ensureStarted() }
        var last = ""
        while (true) {
            val stamp = broker.store.stamp()
            if (stamp != last) {
                last = stamp
                withContext(Dispatchers.IO) {
                    broker.refresh()
                    val s = broker.store.state()
                    val h = broker.store.history(limit = 40)
                    state = s
                    history = h
                }
            }
            delay(1_000)
        }
    }
    return Triple(broker, state, history)
}

private fun when_(at: Long): String = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, PT).format(Date(at))

/** Ferramentas dos apps: o que cada app oferece, quem as usa, as escolhas, o histórico e o opt-in do catálogo para IAs externas. */
@Composable
fun NexusScreen(onBack: () -> Unit, onApp: (String) -> Unit) {
    val (broker, state, history) = rememberNexus()
    val snap by broker.catalog.collectAsState()
    val scope = rememberCoroutineScope()
    fun change(block: (com.santiovox.quilproduction.nexus.MutableNexusState) -> Unit) {
        scope.launch(Dispatchers.IO) { broker.store.update(block); broker.refresh() }
    }
    val byTool = snap.tools.groupBy { it.contract.id }.toSortedMap()

    Page("Ferramentas dos apps", onBack) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { GroupTitle("Catálogo") }
            if (byTool.isEmpty()) item { Group { Line("Nenhum app declara ferramentas", icon = QIcons.Plug, note = "Um app pode oferecer o que sabe fazer (quil.exports.json) para os outros apps e para a IA do Quil usarem.") } }
            for ((id, entries) in byTool) {
                item(key = "tool:$id") {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(entries.first().contract.title.ifBlank { id }, style = MaterialTheme.typography.titleMedium)
                            Text(id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(entries.first().contract.description, style = MaterialTheme.typography.bodySmall)
                            for (e in entries) ProviderRow(e, state, onApp, onToggle = { on -> change { it.setToolEnabled(e.app.id, id, on) } })
                        }
                    }
                }
            }
            item(key = "oficina") { ForgeSection(onApp) }
            item { GroupTitle("Escolhas guardadas") }
            item {
                Group {
                    if (state.bindings.isEmpty()) Line("Nenhuma escolha ainda", icon = QIcons.Link, note = "Na primeira chamada de cada app o Quil pergunta qual usar. Ele nunca escolhe sozinho.")
                    state.bindings.forEach { b -> Line("${b.consumerName} usa «${b.tool}» de ${b.providerName}", note = "Versão ${b.version}" + if (b.networkAccepted) ". Você aceitou que os dados saiam pela rede." else ".", trailing = { TextButton(onClick = { change { it.removeBinding(b.consumer, b.tool) } }) { Text("Desfazer") } }) }
                }
            }
            item { GroupTitle("Chamadas recentes") }
            item {
                Group {
                    if (history.isEmpty()) Line("Nenhuma ainda", icon = QIcons.History)
                    history.forEach { h -> Line("${h.consumerName} → ${h.providerName}", note = "${h.tool} ${h.version} · ${when_(h.at)} · " + (if (h.ok) "certo" else "falhou (${h.code})") + " · ${h.ms} ms") }
                }
            }
            item { GroupTitle("Para IAs de fora") }
            item { Group { SwitchLine("Incluir o catálogo na skill exportada", state.externalCatalog, { on -> change { it.externalCatalog = on } }, QIcons.Send, "A skill que você exporta leva a lista de ferramentas dos seus apps (nomes, descrições e esquemas). Nunca dados, arquivos nem permissões.") } }
            item { Text("Revisão do catálogo: ${snap.revision.ifEmpty { "ainda não há" }}", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun ProviderRow(e: ToolEntry, state: NexusState, onApp: (String) -> Unit, onToggle: (Boolean) -> Unit) {
    val off = e.status == ToolStatus.DISABLED
    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("${e.app.name} · versão ${e.contract.version} · ${statusLabel(e.status)}", style = MaterialTheme.typography.bodyMedium)
            e.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val users = state.bindings.filter { it.provider == e.app.id && it.tool == e.contract.id }.map { it.consumerName }
            if (users.isNotEmpty()) Text("Usada por: ${users.joinToString()}", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { onApp(e.app.id) }) { Text("Abrir detalhes do app") }
        }
        if (e.status != ToolStatus.INVALID) Switch(checked = !off, onCheckedChange = onToggle)
    }
}

/** Em Detalhes de um app: o que ele oferece (e os problemas do contrato), o que ele usa e o interruptor do app inteiro como provedor. */
@Composable
fun NexusDetailsSection(a: AppEntity) {
    val (broker, state, history) = rememberNexus()
    val snap by broker.catalog.collectAsState()
    val scope = rememberCoroutineScope()
    val provider = snap.provider(a.id)
    val mine = state.bindings.filter { it.consumer == a.id }
    val calls = history.filter { it.consumer == a.id || it.provider == a.id }
    if (provider == null && mine.isEmpty() && calls.isEmpty()) return
    GroupTitle("Ferramentas entre apps (Nexus)")
    Group {
        if (provider != null) {
            SwitchLine("Oferecer as ferramentas deste app", provider.appEnabled, { on -> scope.launch(Dispatchers.IO) { broker.store.update { it.setAppEnabled(a.id, on) }; broker.refresh() } }, QIcons.Plug, "Os outros apps e a IA do Quil podem pedir que ele trabalhe para eles.")
            for (t in provider.tools) Line("${t.contract.id} ${t.contract.version}", note = statusLabel(t.status) + (t.reason?.let { ": $it" } ?: ""))
            for (p in provider.problems) Line(p, icon = QIcons.TriangleAlert, note = "Precisa de correção.", noteColor = MaterialTheme.colorScheme.error)
        }
        for (b in mine) Line("Usa «${b.tool}»", note = "De ${b.providerName}, versão ${b.version}.")
    }
    if (calls.isNotEmpty()) {
        GroupTitle("Últimas chamadas")
        Group { for (h in calls.take(5)) Line("${h.consumerName} → ${h.providerName}", note = "${h.tool} · ${when_(h.at)} · " + (if (h.ok) "certo" else "falhou (${h.code})")) }
    }
}
