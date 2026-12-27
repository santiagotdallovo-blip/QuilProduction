package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.permissions.SpecialAccesses
import com.santiovox.quilproduction.runtime.ScheduleLog
import com.santiovox.quilproduction.runtime.Scheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Textos do painel, sem Android: testáveis. */
object TaskTexts {
    private val EVENTS = mapOf("charging" to "ao começar a carregar", "internet" to "quando houver internet", "unmetered" to "ao entrar em uma rede sem limite de dados (Wi-Fi)", "boot" to "ao ligar o aparelho")

    fun whenText(job: JSONObject, date: (Long) -> String): String {
        val w = job.optJSONObject("when")
        if (w != null) {
            val event = w.optString("event")
            val device = w.optString("device")
            return "Dispara " + (EVENTS[event] ?: if (event == "bluetooth") "ao conectar " + device.ifEmpty { "um aparelho Bluetooth" } else event) + if (w.optBoolean("once")) ", uma vez" else ""
        }
        val repeat = job.optLong("repeat")
        return "Próxima: ${date(job.optLong("at"))}" + if (repeat > 0) " · repete a cada ${span(repeat)}" else " · uma vez"
    }

    fun does(job: JSONObject): String {
        val script = job.optJSONObject("script")
        val parts = buildList {
            if (script != null) add(when (script.optString("engine", "js")) { "python" -> "programa Python"; "node" -> "programa Node.js"; else -> "script" })
            if (job.has("notification")) add("notificação")
        }
        return parts.joinToString(" e ").replaceFirstChar { it.uppercase() }.ifEmpty { "Sem ação" }
    }

    fun span(ms: Long): String {
        val min = ms / 60_000
        return when {
            min < 1 -> "${ms / 1000} s"
            min < 120 -> "$min min"
            min < 48 * 60 -> "${min / 60} h" + if (min % 60 > 0) " ${min % 60} min" else ""
            else -> "${min / 1440} dias"
        }
    }

    fun last(run: JSONObject?, date: (Long) -> String): String = when {
        run == null -> "Ainda não rodou."
        run.optString("status") == "waiting" -> "Em espera desde ${date(run.optLong("at"))}: ${run.optString("why")}" + (run.optLong("retryAt").takeIf { it > 0 }?.let { ". Tenta de novo ${date(it)}" } ?: "")
        else -> buildString {
            append("Última: ${date(run.optLong("at"))} (${run.optString("cause")})")
            val late = run.optLong("delayMs")
            if (late >= 60_000) append(", com ${span(late)} de atraso")
            append(if (run.optString("status") == "failed") ". Falhou" + (run.optString("error").takeIf { it.isNotEmpty() }?.let { ": $it" } ?: "") else ". Deu certo")
            append('.')
        }
    }
}

private class TaskRow(val appId: String, val app: String, val id: String, val job: JSONObject, val runs: List<JSONObject>)

/**
 * M-14: o que cada app faz com o Quil fechado. Quando roda de novo, quando rodou, quanto o Android atrasou e por quê, com rodar agora e
 * remover. [appId] mostra só as tarefas de um app (Detalhes); null mostra todas (Processos e Execução).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BackgroundTasks(appId: String? = null) {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf<List<TaskRow>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var free by remember { mutableStateOf(true) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT) }
    val date = { ms: Long -> format.format(Date(ms)) }
    LaunchedEffect(appId, tick) {
        while (true) {
            free = SpecialAccesses.granted(c, SpecialAccess.BATTERY)
            rows = withContext(Dispatchers.IO) {
                val all = Scheduler.load(c)
                all.keys().asSequence().mapNotNull { k ->
                    val job = all.optJSONObject(k) ?: return@mapNotNull null
                    val owner = job.optString("appId")
                    if (appId != null && owner != appId) return@mapNotNull null
                    val log = ScheduleLog.list(c, k)
                    TaskRow(owner, k, job.optString("id"), job, (0 until log.length()).mapNotNull { log.optJSONObject(it) })
                }.toList().map { TaskRow(it.appId, c.container.repository.get(it.appId)?.name ?: it.appId, it.id, it.job, it.runs) }.sortedWith(compareBy({ it.app.lowercase() }, { it.job.optLong("at") }))
            }
            delay(5_000)
        }
    }
    val list = rows ?: return
    if (list.isEmpty()) {
        if (appId == null) Group { Line("Nenhum app agendou tarefas", icon = QIcons.AlarmClock) }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!free) Notice("O Android pode atrasar estas tarefas: a otimização de bateria está ligada para o Quil. Desligá-la deixa as tarefas mais perto da hora e gasta um pouco mais de bateria.", action = "Abrir no Android") { SpecialAccesses.open(c, SpecialAccess.BATTERY) }
        list.forEach { r ->
            var open by remember(r.appId, r.id) { mutableStateOf(false) }
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (appId == null) "${r.app} · ${r.id}" else r.id, style = MaterialTheme.typography.titleMedium)
                    Text(TaskTexts.does(r.job), style = MaterialTheme.typography.bodySmall)
                    Text(TaskTexts.whenText(r.job, date), style = MaterialTheme.typography.bodyMedium)
                    val run = r.runs.firstOrNull()
                    Text(TaskTexts.last(run, date), style = MaterialTheme.typography.bodySmall, color = if (run?.optString("status") == "failed") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    run?.optString("delayReason")?.takeIf { it.isNotEmpty() }?.let { Text("Motivo do atraso: $it.", style = MaterialTheme.typography.bodySmall) }
                    if (open) r.runs.drop(1).forEach { Text(TaskTexts.last(it, date), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (r.job.has("script")) OutlinedButton(onClick = { scope.launch { Scheduler.runNow(c, r.appId, r.id, ""); tick++ } }) { Text("Rodar agora") }
                        if (r.runs.size > 1) TextButton(onClick = { open = !open }) { Text(if (open) "Menos" else "Histórico (${r.runs.size})") }
                        TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { Scheduler.remove(c, r.appId, r.id) }; tick++ } }) { Text("Remover") }
                    }
                }
            }
        }
    }
}
