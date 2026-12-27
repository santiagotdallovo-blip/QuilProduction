@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.agent.AgentSession
import com.santiovox.quilproduction.agent.AgentStore

/**
 * Conversa com o agente (V5 §44): texto em fluxo, blocos de código em fonte fixa, cartões das ferramentas usadas
 * (com o resultado), confirmações das ações sensíveis e botão de parar. O conteúdo gerado não é executado aqui: apps
 * criados rodam só depois de instalados, no executor do Quil.
 */
@Composable
fun AgentChatScreen(onBack: () -> Unit, onConnect: () -> Unit = {}) {
    val c = LocalContext.current
    val session = remember { AgentSession.shared(c) }
    val items by session.items.collectAsState()
    val busy by session.busy.collectAsState()
    val confirm by session.confirmation.collectAsState()
    val provider = remember { AgentStore.activeProvider(c) }
    var input by remember { mutableStateOf("") }
    val list = rememberLazyListState()
    LaunchedEffect(items.size, (items.lastOrNull() as? AgentSession.Item.Assistant)?.text?.length) {
        if (items.isNotEmpty()) list.animateScrollToItem(items.lastIndex)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        BarTitle("Agente do Quil")
                        Text(provider?.let { "${it.name} · ${it.model}" } ?: "Sem IA ligada", maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(QIcons.ArrowLeft, contentDescription = "Minimizar") } },
                actions = { if (!busy && items.isNotEmpty()) ConfirmTextButton("Nova conversa", "Começar uma conversa nova?", "A conversa atual é apagada. Os projetos e apps que o agente criou continuam.", "Começar") { session.clear() } },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().screenPadding(pad)) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (items.isEmpty()) item {
                    Blank(QIcons.Sparkles, if (provider == null) "Ligue uma IA para conversar" else "O que vamos criar?",
                        if (provider == null) "O agente usa a IA que você escolher, com a sua chave. Ela fica guardada neste aparelho." else "Descreva o app. O agente consulta a skill do Quil, cria o projeto, confere e pede para instalar.") {
                        if (provider == null) Button(onClick = onConnect) { Text("Ligar uma IA") }
                        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { IDEAS.forEach { t -> SuggestionChip({ input = t }, { Text(t, Modifier.padding(vertical = 6.dp)) }) } }
                    }
                }
                itemsIndexed(items) { _, it -> ChatItem(it) }
            }
            if (provider != null || items.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(16.dp, 8.dp), verticalAlignment = androidx.compose.ui.Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Mensagem") }, maxLines = 5, shape = MaterialTheme.shapes.extraLarge)
                if (busy) FilledTonalIconButton({ session.cancel() }, Modifier.size(56.dp)) { Icon(QIcons.X, "Parar") }
                else FilledIconButton({ session.send(input.trim()); input = "" }, Modifier.size(56.dp), enabled = input.isNotBlank() && provider != null) { Icon(QIcons.Send, "Enviar") }
            }
        }
    }

    confirm?.let { q ->
        val sure = rememberDeliberate(q) // o agente pede uma ferramenta atrás da outra: o toque repetido não pode aprovar a seguinte
        AlertDialog(
            onDismissRequest = { q.answer.complete(false) },
            title = { Text(q.title) },
            text = { Text(q.message) },
            confirmButton = { TextButton(onClick = { sure { q.answer.complete(true) } }, modifier = Modifier.deliberate(sure)) { Text("Permitir") } },
            dismissButton = { TextButton(onClick = { q.answer.complete(false) }, modifier = Modifier.firstFocus(q)) { Text("Recusar") } },
        )
    }
}

@Composable
private fun ChatItem(item: AgentSession.Item) {
    when (item) {
        is AgentSession.Item.User -> Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            modifier = Modifier.fillMaxWidth()) { Text(item.text, Modifier.padding(10.dp)) }
        is AgentSession.Item.Assistant -> Column(Modifier.fillMaxWidth()) {
            if (item.text.isEmpty() && item.streaming) Text("…", style = MaterialTheme.typography.bodyMedium)
            for ((code, part) in splitCode(item.text)) {
                if (code) Text(part, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
                    .horizontalScroll(rememberScrollState()).padding(8.dp), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                else Text(part, style = MaterialTheme.typography.bodyMedium)
            }
        }
        is AgentSession.Item.ToolUse -> Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatusTag(item.name + when (item.ok) { null -> ": em andamento"; true -> ": feito"; false -> ": falhou" }, LocalStatusColors.current.let { when (item.ok) { null -> it.info; true -> it.good; false -> it.bad } })
                if (item.args.length > 2) Text(item.args, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                item.result?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 6, fontFamily = FontFamily.Monospace) }
            }
        }
        is AgentSession.Item.Notice -> Text(item.text, style = MaterialTheme.typography.bodySmall,
            color = if (item.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val IDEAS = listOf("Cronômetro de treino com séries e descanso", "Controle de gastos com gráfico por mês", "Lista de compras que lê código de barras")

/** Separa blocos ``` (código) do texto comum. */
internal fun splitCode(text: String): List<Pair<Boolean, String>> {
    val out = mutableListOf<Pair<Boolean, String>>()
    val parts = text.split("```")
    parts.forEachIndexed { i, p ->
        if (p.isEmpty()) return@forEachIndexed
        if (i % 2 == 1) out += true to p.substringAfter('\n', p).trimEnd() else out += false to p.trim()
    }
    return out.filter { it.second.isNotEmpty() }
}
