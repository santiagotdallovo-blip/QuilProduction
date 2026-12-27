package com.santiovox.quilproduction.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.runtime.FeedbackInput

private val TYPES = linkedMapOf(
    "bug" to "Problema", "suggestion" to "Sugestão", "improvement" to "Melhoria", "feature" to "Nova função",
    "complaint" to "Reclamação", "rating" to "Avaliação", "other" to "Outro",
)
private val PRIORITIES = linkedMapOf("low" to "Baixa", "normal" to "Normal", "high" to "Alta", "critical" to "Crítica")

/** A estrela do Lucide, cheia: escolhida não se distingue só pela cor. */
private val StarFull = ImageVector.Builder("star-full", 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes("M11.525 2.295a.53.53 0 0 1 .95 0l2.31 4.679a2.12 2.12 0 0 0 1.595 1.16l5.166.756a.53.53 0 0 1 .294.904l-3.736 3.638a2.12 2.12 0 0 0-.611 1.878l.882 5.14a.53.53 0 0 1-.771.56l-4.618-2.428a2.12 2.12 0 0 0-1.973 0L6.396 21.01a.53.53 0 0 1-.77-.56l.881-5.139a2.12 2.12 0 0 0-.611-1.879L2.16 9.795a.53.53 0 0 1 .294-.906l5.165-.755a2.12 2.12 0 0 0 1.597-1.16z"), fill = SolidColor(Color.Black)).build()

/** O formulário de feedback: o essencial à vista, o resto em "Mais detalhes". Ocupa a janela toda e se centraliza; tocar fora cancela, menos quando já há algo escrito. */
@Composable
fun FeedbackForm(appName: String, prefill: FeedbackInput, canCapture: Boolean, onCancel: () -> Unit, onSend: (FeedbackInput) -> Unit) {
    var type by remember { mutableStateOf(prefill.type.takeIf { it in TYPES } ?: "bug") }
    var title by remember { mutableStateOf(prefill.title) }; var text by remember { mutableStateOf(prefill.description) }
    var stars by remember { mutableStateOf(prefill.rating ?: 0) }; var priority by remember { mutableStateOf(prefill.priority.takeIf { it in PRIORITIES } ?: "normal") }
    var steps by remember { mutableStateOf(prefill.steps.orEmpty()) }; var expected by remember { mutableStateOf(prefill.expected.orEmpty()) }; var observed by remember { mutableStateOf(prefill.observed.orEmpty()) }
    var logs by remember { mutableStateOf(prefill.includeLogs) }; var shot by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(steps.isNotBlank() || expected.isNotBlank() || observed.isNotBlank()) }; var empty by remember { mutableStateOf(false) }
    val written by rememberUpdatedState(title != prefill.title || text != prefill.description || stars != (prefill.rating ?: 0) || steps != prefill.steps.orEmpty() || expected != prefill.expected.orEmpty() || observed != prefill.observed.orEmpty())
    // qualquer campo vale (o "observado" pode vir preenchido pelo Quil com o erro)
    fun send() {
        if (listOf(title, text, steps, expected, observed).all { it.isBlank() } && stars == 0) { empty = true; return }
        onSend(prefill.copy(
            type = type, title = title.trim().take(200), description = text.trim().take(4_000), priority = priority, steps = steps.trim().ifBlank { null },
            expected = expected.trim().ifBlank { null }, observed = observed.trim().ifBlank { null }, rating = stars.takeIf { it in 1..5 }, includeLogs = logs, screenshot = canCapture && shot,
        ))
    }
    Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { if (!written) onCancel() } }.safeDrawingPadding().imePadding().padding(12.dp), Alignment.Center) {
        Surface(Modifier.widthIn(max = 560.dp).fillMaxWidth().pointerInput(Unit) {} /* tocar dentro não fecha */, shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer, contentColor = MaterialTheme.colorScheme.onSurface) {
            Column(Modifier.padding(vertical = 20.dp)) {
                Text("Feedback para «$appName»", Modifier.padding(24.dp, 0.dp, 24.dp, 8.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(24.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Chips(TYPES, type) { type = it }
                    Stars(stars) { stars = it; empty = false }
                    Field("Título curto", title, { title = it.take(200); empty = false }, single = true)
                    Field("Descrição", text, { text = it.take(4_000); empty = false }, lines = 4, error = empty, hint = "O que aconteceu? O que você gostaria?")
                    TextButton({ more = !more }) {
                        Text(if (more) "Menos detalhes" else "Mais detalhes"); Spacer(Modifier.size(6.dp)); Icon(QIcons.ChevronDown, null, Modifier.size(18.dp).rotate(if (more) 180f else 0f))
                    }
                    AnimatedVisibility(more) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Prioridade", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant); Chips(PRIORITIES, priority) { priority = it }
                            Field("Passos para reproduzir", steps, { steps = it; empty = false }, lines = 2); Field("O que era esperado", expected, { expected = it; empty = false }); Field("O que aconteceu de fato", observed, { observed = it; empty = false })
                        }
                    }
                    Column {
                        CheckLine("Anexar os erros recentes deste app", logs, { logs = it })
                        if (canCapture) CheckLine("Anexar uma captura da tela do app", shot, { shot = it }, note = "Pode mostrar dados seus.")
                    }
                    Text("Fica só neste aparelho, em Feedback e Erros. Nada é enviado para a internet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (empty) Text("Escreva algo ou dê uma nota.", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth().padding(24.dp, 8.dp, 24.dp, 0.dp), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) { TextButton(onCancel) { Text("Cancelar") }; Button(::send) { Text("Enviar") } }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(options: Map<String, String>, value: String, onPick: (String) -> Unit) = FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    options.forEach { (k, label) -> FilterChip(value == k, { onPick(k) }, { Text(label) }) }
}

@Composable
private fun Stars(value: Int, onPick: (Int) -> Unit) = Row(Modifier.selectableGroup(), verticalAlignment = Alignment.CenterVertically) {
    for (n in 1..5) Box(
        Modifier.minimumInteractiveComponentSize().size(44.dp).selectable(value == n, role = Role.RadioButton) { onPick(if (value == n) 0 else n) }.semantics { contentDescription = if (n == 1) "Nota 1 de 5" else "Nota $n de 5" }, Alignment.Center,
    ) { Icon(if (n <= value) StarFull else QIcons.Star, null, Modifier.size(28.dp).graphicsLayer { scaleX = if (n <= value) 1.08f else 1f; scaleY = scaleX }, tint = if (n <= value) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit, lines: Int = 1, single: Boolean = false, error: Boolean = false, hint: String? = null) =
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), label = { Text(label) }, placeholder = hint?.let { { Text(it) } }, minLines = lines, singleLine = single, isError = error, keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences), shape = MaterialTheme.shapes.medium)
