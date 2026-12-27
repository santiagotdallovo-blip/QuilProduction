package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.agent.AgentSession
import com.santiovox.quilproduction.agent.AgentStore

private val IDEAS = listOf(
    "Cronômetro de treino com séries e descanso", "Controle de gastos com gráfico por mês", "Afinador de violão pelo microfone", "Lista de compras que lê código de barras",
)

/** Criar: descrever para o agente, colar código pronto ou trazer um arquivo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateScreen(onGo: (String) -> Unit, onImport: () -> Unit, onPaste: (String) -> Unit) {
    val c = LocalContext.current; val on by AgentStore.enabledFlow(c).collectAsState(); val provider = remember(on) { AgentStore.activeProvider(c) }; val ready = on == true && provider != null
    val session = remember { AgentSession.shared(c) }; val busy by session.busy.collectAsState(); val items by session.items.collectAsState()
    var idea by rememberSaveable { mutableStateOf("") }; var pasting by rememberSaveable { mutableStateOf(false) }
    Page("Criar") { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Que app você quer?", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                    OutlinedTextField(idea, { idea = it }, Modifier.fillMaxWidth().heightIn(min = 112.dp), placeholder = { Text("Descreva o que ele faz, para quem é e como você imagina a tela.") }, maxLines = 10)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { IDEAS.forEach { i -> SuggestionChip({ idea = i }, { Text(i, Modifier.padding(vertical = 6.dp)) }) } }
                    if (ready) {
                        Button({ session.send(idea.trim()); idea = ""; onGo("agente") }, enabled = idea.isNotBlank() && !busy) { Text("Criar com ${provider!!.name}") }
                        if (busy || items.isNotEmpty()) TextButton({ onGo("agente") }) { Text(if (busy) "O agente está trabalhando. Acompanhar" else "Voltar à conversa anterior") }
                    } else Notice("Para criar aqui, ligue uma IA sua. Sem isso, leve a skill do Quil para a IA que você já usa e traga o arquivo de volta.", action = "Ligar uma IA") { onGo("ajustes/agente") }
                }
            }
            GroupTitle("Outros caminhos")
            Group {
                Line("Importar", icon = QIcons.FolderOpen, note = "Apps, programas de Windows e DOS, pacotes, projetos e documentos.", onClick = onImport)
                Line("Colar código", icon = QIcons.ClipboardPaste, note = "HTML, Python, JavaScript ou um script pronto.", onClick = { pasting = true })
                Line("Receber de outro aparelho", icon = QIcons.MonitorSmartphone, note = "Pela rede, com código de confirmação.", onClick = { onGo("receber") })
                Line("Skill para agentes", icon = QIcons.BookOpen, note = "Ensina o Claude Code, o Codex, o Cursor e outros a fazer apps do Quil.", onClick = { onGo("skill") })
            }
        }
    }
    if (pasting) { var code by rememberSaveable { mutableStateOf("") }
        AlertDialog({ pasting = false }, { TextButton({ pasting = false; onPaste(code) }, enabled = code.isNotBlank()) { Text("Continuar") } }, dismissButton = { TextButton({ pasting = false }) { Text("Cancelar") } }, title = { Text("Colar código") }, text = {
            OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth().heightIn(min = 180.dp), textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace), placeholder = { Text("Cole aqui. Nada roda antes de você aprovar.") }, maxLines = 14)
        })
    }
}
