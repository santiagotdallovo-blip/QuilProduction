package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.nexus.Choice
import com.santiovox.quilproduction.nexus.ChoiceRequest
import com.santiovox.quilproduction.nexus.Measured
import com.santiovox.quilproduction.nexus.ToolEntry
import kotlinx.coroutines.CompletableDeferred

/** Pergunta "qual app deve atender esta ferramenta?"; [answer] é completada uma única vez (null = cancelou). */
class ToolChoiceRequest(val request: ChoiceRequest, val answer: CompletableDeferred<Choice?>)

/** Texto de uma opção: o que o usuário precisa saber para escolher (quem é, para onde vão os dados, quanto custa, o que já foi medido). */
fun describeToolOption(e: ToolEntry, measured: Measured?): List<String> {
    val c = e.contract
    val where = when (c.locality) {
        "internet" -> "os dados saem do aparelho, pela internet"
        "lan" -> "os dados saem do aparelho, pela rede local"
        else -> "os dados ficam no aparelho"
    }
    val cost = when (c.cost.kind) {
        "network" -> "usa a rede"
        "paid" -> "pode gerar cobrança"
        else -> "roda no aparelho"
    }
    val size = listOfNotNull(c.cost.estimatedMs?.let { "~$it ms" }, c.cost.memoryMb?.let { "~$it MB de memória" }).joinToString(", ")
    val lines = ArrayList<String>()
    lines += "${e.app.name} · versão ${e.app.version}"
    lines += "${c.title} ${c.version} — $cost" + (if (size.isNotEmpty()) " ($size)" else "") + "; $where"
    if (c.permissions.isNotEmpty()) lines += "Usa as permissões do app: ${c.permissions.joinToString()}"
    if (c.effects.isNotEmpty() && c.effects != listOf("none")) lines += "Efeitos: ${c.effects.joinToString()}"
    if (c.cost.notes.isNotBlank()) lines += c.cost.notes
    if (measured != null && measured.calls > 0) {
        lines += "Medido neste aparelho: ${measured.calls} chamada(s), ${measured.ok} com sucesso" + (measured.p50Ms?.let { ", mediana $it ms" } ?: "")
    }
    return lines
}

@Composable
fun ToolChoiceDialog(req: ToolChoiceRequest) {
    val r = req.request
    val c = androidx.compose.ui.platform.LocalContext.current
    var selected by remember(req) { mutableStateOf(r.candidates.singleOrNull()?.app?.id) } // com mais de um provedor, nada vem marcado
    var always by remember(req) { mutableStateOf(false) } // a escolha só fica guardada se o usuário marcar
    var acceptNetwork by remember(req) { mutableStateOf(false) }
    val picked = r.candidates.firstOrNull { it.app.id == selected }
    val needsNetwork = r.consumerOffline && picked?.contract?.network == true
    val title = when (r.reason) {
        "multiple" -> "Qual app deve atender «${r.toolId}»?"
        "contract_changed" -> "«${r.toolId}» mudou: confirme de novo"
        "provider_gone" -> "O app que você tinha escolhido para «${r.toolId}» saiu"
        else -> "«${r.consumer.name}» quer usar «${r.toolId}»"
    }
    val intro = when (r.reason) {
        "multiple" -> "Mais de um app oferece esta ferramenta. O Quil não escolhe por você."
        "contract_changed" -> "O app trouxe uma versão que promete outra coisa (entrada, saída, permissões ou rede). Veja de novo antes de continuar."
        "provider_gone" -> "Escolha outro app para continuar."
        else -> "O app abaixo executará a ferramenta com os dados que «${r.consumer.name}» enviar, sem abrir a tela dele."
    }
    val sure = rememberDeliberate(req)
    AlertDialog(
        onDismissRequest = { req.answer.complete(null) },
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) {
                Text(intro, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                val advice = remember(req) { com.santiovox.quilproduction.agent.NexusTools.advise(c, r.candidates, r.measured) }
                for (a in advice) {
                    val e = a.entry
                    val lines = describeToolOption(e, r.measured[e.app.id])
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = e.app.id == selected, role = Role.RadioButton, onClick = { selected = e.app.id }).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected = e.app.id == selected, onClick = null)
                        Column {
                            Text(lines.first(), style = MaterialTheme.typography.titleSmall)
                            // só recomenda, e só quando há o que comparar: nada vem marcado
                            if (advice.size > 1 && a === advice.first() && a.score > advice[1].score) StatusTag("Recomendado: ${a.reasons.take(3).joinToString(", ")}", MaterialTheme.colorScheme.primary)
                            for (l in lines.drop(1)) Text(l, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth().toggleable(value = always, role = Role.Checkbox, onValueChange = { always = it }).padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = always, onCheckedChange = null)
                    Text("Sempre usar este app para «${r.toolId}» (você muda em Ferramentas dos apps)", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
                }
                if (needsNetwork) {
                    Row(
                        Modifier.fillMaxWidth().toggleable(value = acceptNetwork, role = Role.Checkbox, onValueChange = { acceptNetwork = it }).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = acceptNetwork, onCheckedChange = null)
                        Text(
                            "«${r.consumer.name}» não tem rede, mas esta ferramenta usa: aceito que os dados saiam do aparelho por «${picked?.app?.name}»",
                            Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = picked != null && (!needsNetwork || acceptNetwork),
                modifier = Modifier.deliberate(sure),
                onClick = { sure { picked?.let { req.answer.complete(Choice(it.app.id, always, needsNetwork && acceptNetwork)) } } },
            ) { Text("Usar este app") }
        },
        dismissButton = { TextButton(onClick = { req.answer.complete(null) }) { Text("Cancelar") } },
    )
}
