package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.runtime.DeviceTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** M-01: a faixa que o Quil escolheu para este aparelho, por quê, e a troca manual. Vazio = geral; com [appId], só aquele app. */
@Composable
fun DeviceTierSection(appId: String = "") {
    val c = LocalContext.current
    var chosen by remember(appId) { mutableStateOf(DeviceTier.chosen(c, appId)) }
    val now by produceState<JSONObject?>(null, chosen) { value = withContext(Dispatchers.Default) { runCatching { DeviceTier.current(c, appId) }.getOrNull() } }
    val d = now ?: return
    fun label(id: String) = DeviceTier.LABELS[id] ?: id
    val body: @Composable () -> Unit = {
        Text("Faixa: ${label(d.getString("tier"))}" + if (d.getString("source") == "auto") " (automática)" else " (escolhida por você; a automática é ${label(d.getString("auto"))})", style = MaterialTheme.typography.bodyMedium)
        ExitIconChoice(listOf<String?>(null) + DeviceTier.TIERS, chosen, { it?.let { t -> label(t) } ?: if (appId.isEmpty()) "Automática" else "Geral" }) { chosen = it; DeviceTier.choose(c, it, appId) }
        val why = d.getJSONArray("reasons")
        Text("Por quê: " + (0 until why.length()).joinToString("; ") { why.getString(it) } + ".", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val o = d.getJSONObject("choices")
        Text(
            "Os apps recebem: até ${o.getInt("fps")} quadros por segundo, ${o.getInt("threads")} threads" +
                (if (o.getLong("maxModelMb") > 0) ", modelos de IA de até ${o.getLong("maxModelMb")} MB agora" else ", sem IA local de linguagem") + ". Vale para os apps que perguntam ao Quil; é uma estimativa pelas especificações.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (appId.isEmpty()) Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Este aparelho", style = MaterialTheme.typography.titleSmall)
            body()
        }
    } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        GroupTitle("Capacidade informada ao app")
        body()
    }
}
