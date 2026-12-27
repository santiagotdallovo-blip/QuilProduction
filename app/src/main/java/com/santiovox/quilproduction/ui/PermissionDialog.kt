package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PromptResult
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred

/** Uma pergunta em andamento: o app [app] quer usar [perm] e ninguém decidiu ainda. */
class PromptRequest(
    val app: AppEntity,
    val perm: QuilPermission,
    val declared: Boolean,
    val answer: CompletableDeferred<PromptResult>,
)

/**
 * "«App» quer usar X". Aparece por cima do app em execução, na primeira vez que ele usa uma capacidade sem
 * decisão salva. Voltar/tocar fora = "Negar desta vez" (nunca permite por engano).
 */
@Composable
fun PermissionDialog(req: PromptRequest) {
    val perm = req.perm
    fun answer(r: PromptResult) { req.answer.complete(r) }
    val sure = rememberDeliberate(req)
    Dialog(onDismissRequest = { answer(PromptResult.DENY_ONCE) }) {
        Surface(modifier = Modifier.focusOutline().guideKey(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                // quem pede e o que pede, lado a lado: a pergunta se entende antes de ler
                Row(verticalAlignment = Alignment.CenterVertically) { AppIcon(req.app, size = 56.dp); Icon(QIcons.ArrowRight, null, Modifier.padding(horizontal = 12.dp).size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); PermissionBadge(perm, 56.dp) }
                Text("«${req.app.name}» quer usar", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                Text(perm.title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                RiskTag(perm.risk)
                Text(perm.description, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
                if (!req.declared) Notice("Este app NÃO avisou que usaria isto ao ser importado. Permita só se você confia nele e entende por que ele precisa.", icon = QIcons.TriangleAlert, bad = true)
                Spacer(Modifier.height(4.dp))
                Button(onClick = { sure { answer(PromptResult.ALLOW_ALWAYS) } }, modifier = Modifier.fillMaxWidth().deliberate(sure)) { Text("Permitir sempre") }
                FilledTonalButton(onClick = { sure { answer(PromptResult.ALLOW_ONCE) } }, modifier = Modifier.fillMaxWidth().deliberate(sure)) { Text("Permitir só desta vez") }
                OutlinedButton(onClick = { answer(PromptResult.DENY_ONCE) }, modifier = Modifier.fillMaxWidth().firstFocus(req)) { Text("Negar") }
                TextButton(onClick = { answer(PromptResult.DENY_ALWAYS) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Negar sempre", color = MaterialTheme.colorScheme.error)
                }
                Text(
                    "Você pode mudar depois em Detalhes do app. \"Só desta vez\" vale até fechar o app.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
