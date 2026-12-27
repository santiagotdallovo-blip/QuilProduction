package com.santiovox.quilproduction.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.perf.Bench
import com.santiovox.quilproduction.perf.DeviceMeter
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfHistory
import com.santiovox.quilproduction.perf.PerfHub
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfPlan
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.perf.PerfRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToInt

private val ICONS: Map<PerfMode, ImageVector> = mapOf(PerfMode.AUTO to QIcons.Sparkles, PerfMode.ECO to QIcons.Leaf, PerfMode.BALANCED to QIcons.Scale, PerfMode.SUSTAINED to QIcons.Timer, PerfMode.CUSTOM to QIcons.SlidersHorizontal)
private fun moment(at: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT).format(Date(at))

/** Desempenho do aparelho: as leituras de agora, o perfil de todos os apps, os que têm perfil próprio e o teste de velocidade. */
@Composable
fun PerformanceScreen(onBack: () -> Unit, onApp: (String) -> Unit) {
    val c = LocalContext.current; val d = rememberDevice(1000); val revision by PerfHub.changes.collectAsState()
    val apps by remember { c.container.repository.observeAll() }.collectAsState(emptyList()); val own = remember(revision) { PerfProfiles.own(c) }
    Page("Desempenho", onBack) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Live(d)
            GroupTitle("Perfil de todos os apps")
            ModePicker("", null)
            GroupTitle("Apps com perfil próprio")
            val mine = apps.filter { it.id in own }
            Group {
                if (mine.isEmpty()) Text("Nenhum ainda. Um jogo pesado e um leitor de texto não precisam do mesmo: escolha um app abaixo e dê a ele o próprio perfil.", Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                mine.forEach { a -> Line(a.name, icon = ICONS[own.getValue(a.id).mode], note = own.getValue(a.id).mode.label, onClick = { onApp(a.id) }) }
                AppPicker(apps.filter { it.id !in own }, onApp)
            }
            GroupTitle("Teste de velocidade")
            BenchCard()
        }
    }
}

@Composable
private fun AppPicker(apps: List<AppEntity>, onApp: (String) -> Unit) {
    var all by remember { mutableStateOf(false) }
    if (apps.isEmpty()) return
    Line(if (all) "Escolha o app" else "Dar um perfil a outro app", icon = QIcons.Plus, onClick = { all = !all }, trailing = { androidx.compose.material3.Icon(if (all) QIcons.X else QIcons.ChevronDown, if (all) "Fechar a lista" else null) })
    if (all) apps.sortedByDescending { it.lastOpenedAt ?: 0 }.forEach { a -> Line(a.name, onClick = { onApp(a.id) }) }
}

/** O que o aparelho diz agora, com o último minuto desenhado. */
@Composable
private fun Live(d: DeviceMeter.Sample?) {
    val cpu = remember { mutableStateListOf<Float?>() }; val heat = remember { mutableStateListOf<Float?>() }
    LaunchedEffect(d) { if (d != null) { cpu += d.cpuFree?.let { 1 - it } ?: d.ownCpu; heat += d.batteryC; while (cpu.size > 60) cpu.removeAt(0); while (heat.size > 60) heat.removeAt(0) } }
    val ink = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = ink.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Trace(if (d?.cpuFree != null) "Uso da CPU do aparelho" else "Uso da CPU pelo Quil", percent(d?.cpuFree?.let { 1 - it } ?: d?.ownCpu), cpu, 0f, 1f, ink.primary)
            Trace("Temperatura da bateria", d?.batteryC?.let { "%.1f °C".format(PT, it) } ?: "indisponível", heat, 20f, 50f, heatColor(d?.thermal, d?.batteryC))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Reading("Calor", d?.takeIf { it.thermal != null }?.let { DeviceMeter.thermalLabel(it.thermal) + (it.heat?.let { x -> ", a ${(x * 100).roundToInt()}% do ponto em que o Android corta desempenho" } ?: "") })
                Reading("GPU", d?.gpuBusy?.let { "${percent(it)} em uso" } ?: d?.gpuFree?.let { "${percent(it)} livre" })
                Reading("Memória livre", d?.let { "${bytes(it.ramFree)} de ${bytes(it.ramTotal)}" }); Reading("Memória do Quil", d?.ownRam?.let(::bytes))
                Reading("Consumo", d?.watts?.let { "%.1f W".format(PT, it) } ?: if (d?.charging == true) "carregando (só dá para ler fora da tomada)" else null)
                Reading("Processador", d?.freqMhz?.let { "até $it MHz agora" }); Reading("Espaço livre", d?.let { "${bytes(it.diskFree)} de ${bytes(it.diskTotal)}" })
            }
        }
    }
}

@Composable private fun Reading(name: String, value: String?) {
    val label = @Composable { m: Modifier -> Text(name, m, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    val reading = @Composable { m: Modifier -> Text(value ?: "indisponível", m, style = MaterialTheme.typography.bodyMedium.tabular(), color = if (value == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface) }
    // com letra grande, o nome e o valor em colunas quebrariam no meio da palavra
    if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) { label(Modifier); reading(Modifier) }
    else Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(16.dp)) { label(Modifier.weight(0.4f)); reading(Modifier.weight(0.6f)) }
}

@Composable
private fun Trace(name: String, now: String, values: List<Float?>, low: Float, high: Float, color: Color) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "$name: $now" }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) { Text(name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(now, style = MaterialTheme.typography.titleMedium.tabular()) }
        Canvas(Modifier.fillMaxWidth().height(44.dp)) {
            drawLine(grid, Offset(0f, size.height - 1), Offset(size.width, size.height - 1), 1.dp.toPx())
            val step = size.width / 59f; val path = Path(); var open = false
            values.forEachIndexed { i, v ->
                if (v == null) { open = false; return@forEachIndexed }
                val x = size.width - (values.size - 1 - i) * step; val y = (1 - ((v - low) / (high - low)).coerceIn(0f, 1f)) * (size.height - 4.dp.toPx()) + 2.dp.toPx()
                if (open) path.lineTo(x, y) else path.moveTo(x, y); open = true
            }
            drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Os modos. [follow] = a primeira opção segue o perfil geral (só para um app). */
@Composable
private fun ModePicker(appId: String, follow: PerfChoices?, program: Boolean = false) {
    val c = LocalContext.current; val revision by PerfHub.changes.collectAsState(); val chosen = remember(revision, appId) { PerfProfiles.chosen(c, appId) }
    val now = chosen ?: if (follow == null) PerfChoices() else null
    Group {
        Column(Modifier.selectableGroup()) {
            if (follow != null) ChoiceLine("Igual aos outros apps", chosen == null, { PerfProfiles.choose(c, appId, null) }, "Hoje: ${follow.mode.label}.", QIcons.Link)
            // trocar de modo não joga fora o que já estava escolhido no personalizado
            PerfMode.entries.forEach { m -> ChoiceLine(m.label, now?.mode == m, { PerfProfiles.choose(c, appId, (chosen ?: PerfChoices()).copy(mode = m)) }, m.hint, ICONS[m]) }
        }
    }
    if (now?.mode == PerfMode.CUSTOM) CustomPicker(now, PerfProfiles.device(c, appId).cores, program) { PerfProfiles.choose(c, appId, it) }
}

@Composable
private fun CustomPicker(v: PerfChoices, cores: Int, program: Boolean, set: (PerfChoices) -> Unit) {
    val c = LocalContext.current
    GroupTitle("Personalizado")
    Group {
        PickLine("Quadros por segundo", listOf<Int?>(null) + PerfChoices.FPS, v.fps, { when (it) { null -> "Automático"; 0 -> "O máximo da tela"; else -> "Até $it" } }, { set(v.copy(fps = it)) }, QIcons.Gauge, "Menos quadros gastam e esquentam menos.")
        if (!program) PickLine("Resolução do desenho", listOf<Int?>(null) + PerfChoices.SCALE, v.scale, { if (it == null) "Automática" else "$it%" }, { set(v.copy(scale = it)) }, QIcons.Maximize, "Vale para jogos e gráficos que desenham em canvas. O texto continua nítido.")
        PickLine("Threads", listOf<Int?>(null) + (1..cores), v.threads, { if (it == null) "Automático" else "$it de $cores" }, { set(v.copy(threads = it)) }, QIcons.Cpu, if (program) "Vale para programas de 64 bits, .NET e instaladores. Os de 16 e 32 bits e os do DOS usam um núcleo só." else "Quantos núcleos a página, a IA e os programas do Linux podem usar.")
        if (!program) PickLine("Modelos de linguagem", listOf(null, "cpu", "gpu"), v.ai, { when (it) { null -> "O app decide"; "cpu" -> "Só CPU"; else -> "GPU, se houver" } }, { set(v.copy(ai = it)) }, QIcons.Bot)
        if (!program) PickLine("Contexto dos modelos", listOf<Int?>(null) + PerfChoices.CONTEXT, v.context, { if (it == null) "O app decide" else "Até $it tokens" }, { set(v.copy(context = it)) }, note = "Menos contexto ocupa menos memória.")
        SwitchLine("Ritmo constante do fabricante", v.sustained == true, { set(v.copy(sustained = it)) }, note = if (sustainable(c)) "O processador trabalha num nível que não esquenta demais." else "Este aparelho não oferece.", enabled = sustainable(c))
        SwitchLine("Manter a tela ligada", v.keepOn == true, { set(v.copy(keepOn = it)) }, note = "Enquanto o app estiver à vista.")
    }
    TextButton({ set(PerfChoices(PerfMode.CUSTOM)) }) { Text("Deixar tudo no automático") }
}

/** O desempenho de um app: perfil, o que vale agora e por quê, medidor, medições e o que o ajuste automático fez. */
@Composable
fun AppPerformanceScreen(appId: String, onBack: () -> Unit, onOpen: (String) -> Unit, onGeneral: () -> Unit) {
    val c = LocalContext.current; val revision by PerfHub.changes.collectAsState(); val app by remember(appId) { c.container.repository.observe(appId) }.collectAsState(null)
    val plan by produceState<PerfPlan?>(null, revision) { value = withContext(Dispatchers.Default) { PerfProfiles.plan(c, appId) } }
    var version by remember { mutableStateOf(0) }
    val runs by produceState(emptyList<PerfRun>(), version, revision) { value = withContext(Dispatchers.IO) { PerfHistory.runs(c, appId) } }
    val notes by produceState(emptyList<PerfHistory.Note>(), version, revision) { value = withContext(Dispatchers.IO) { PerfHistory.decisions(c, appId) } }
    androidx.lifecycle.compose.LifecycleResumeEffect(appId) { version++; onPauseOrDispose { } }
    val a = app
    Page("Desempenho", onBack) { pad ->
        if (a == null) return@Page GoneApp(appId, pad)
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { AppIcon(a, size = 40.dp); Text(a.name, style = MaterialTheme.typography.titleLarge) }
            val program = "windows" in a.runtimes || "dos" in a.runtimes // a tela e a IA de um programa do Windows ou do DOS são dele, não da página
            ModePicker(appId, PerfProfiles.chosen(c) ?: PerfChoices(), program)
            plan?.let { PlanCard(it, program) }
            if (!program) DeviceTierSection(appId)
            GroupTitle("Medir")
            Group {
                SwitchLine("Medidor sobre o app", PerfProfiles.meter(c, appId).also { revision }, { PerfProfiles.meter(c, appId, it) }, QIcons.Gauge, "Quadros por segundo, resposta ao toque, temperatura e consumo enquanto você usa. Toque nele para medir por 60 segundos.")
                Line("Abrir com o medidor", icon = QIcons.Play, onClick = { PerfProfiles.meter(c, appId, true); onOpen(appId) })
            }
            if (runs.isNotEmpty()) { GroupTitle("Medições"); Runs(runs) }
            if (notes.isNotEmpty()) {
                GroupTitle("O que o ajuste automático fez")
                Group { notes.take(6).forEach { n -> Line(if (n.to > n.from) "Reduziu para o nível ${n.to}" else if (n.to == 0) "Voltou ao normal" else "Devolveu parte, nível ${n.to}", icon = if (n.to > n.from) QIcons.Thermometer else QIcons.CircleCheck, note = "${moment(n.at)}: ${n.why}.") } }
            }
            if (runs.isNotEmpty() || notes.isNotEmpty()) TextButton({ PerfHistory.forget(c, appId); version++ }) { Text("Apagar medições e histórico") }
            TextButton(onGeneral) { Text("Ver o desempenho do aparelho") }
        }
    }
}

@Composable
private fun PlanCard(p: PerfPlan, program: Boolean) {
    GroupTitle("O que vale agora")
    Group {
        Column(Modifier.padding(16.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            fun by(k: String) = if (k in p.locked) ", escolha sua" else ""
            Reading("Quadros", (if (p.fps == 0) "o máximo da tela" else "até ${p.fps} por segundo") + by("fps")); Reading("Resolução", if (program) "a do programa: abra-o e toque em Ajustes" else "${p.scale}%" + by("scale")); Reading("Threads", "${p.threads}" + by("threads"))
            p.reasons.filterNot { it.startsWith("escolhido") || it == p.mode.hint }.forEach { Text(it.replaceFirstChar(Char::uppercase) + ".", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** A última medição e, se houver outra, a diferença entre as duas. */
@Composable
private fun Runs(runs: List<PerfRun>) {
    var all by remember { mutableStateOf(false) }; val r = runs.first(); val b = runs.getOrNull(1)
    Group {
        Column(Modifier.padding(16.dp, 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${moment(r.at)}, ${r.seconds} s, ${r.samples} quadros", style = MaterialTheme.typography.titleSmall)
            Text("${PerfMode.of(r.mode)?.label ?: r.mode}: ${describe(r)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Reading("Quadros por segundo", "%.1f".format(PT, r.fps) + change(r.fps, b?.fps)); Reading("Tempo de quadro", "mediana ${ms(r.p50)}, p95 ${ms(r.p95)}" + change(r.p95, b?.p95)); Reading("Resposta ao toque (p95)", r.inputP95?.let(::ms))
            Reading("Temperatura", if (r.tempStart != null && r.tempEnd != null) "%.1f para %.1f °C".format(PT, r.tempStart, r.tempEnd) else null); Reading("Consumo", r.watts?.let { "%.1f W".format(PT, it) + change(it, b?.watts) }); Reading("Memória do Quil", r.ramMb?.let { "$it MB" + change(it.toFloat(), b?.ramMb?.toFloat()) })
            if (r.fpsStart != null && r.fpsEnd != null) Reading("Do começo ao fim", "%.0f para %.0f quadros por segundo".format(PT, r.fpsStart, r.fpsEnd))
            Reading("Custo do medidor", "%.1f%% de um núcleo".format(PT, r.meterCost))
        }
        if (runs.size > 1) Line(if (all) "Menos medições" else "Ver as outras ${runs.size - 1}", onClick = { all = !all })
        if (all) runs.drop(1).forEach { Line("%.1f quadros por segundo, p95 de %s".format(PT, it.fps, ms(it.p95)), note = "${moment(it.at)}. ${PerfMode.of(it.mode)?.label ?: it.mode}: ${describe(it)}") }
    }
    if (b != null) Text("As porcentagens comparam com a medição anterior (${moment(b.at)}). Só dizem algo se a cena foi a mesma.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
private fun describe(r: PerfRun) = (if (r.fpsCap == 0) "quadros livres" else "até ${r.fpsCap} quadros") + ", ${r.scale}% da resolução, ${r.threads} threads, ${r.engine}" + if (r.eased > 0) ", reduzido até o nível ${r.eased}" else ""
private fun change(now: Float, before: Float?): String { if (before == null || before <= 0) return ""; val p = ((now / before - 1) * 100).roundToInt(); return if (abs(p) < 3) " (igual)" else " (${if (p > 0) "+" else "−"}${abs(p)}%)" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BenchCard() {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); var step by remember { mutableStateOf<String?>(null) }; var version by remember { mutableStateOf(0) }; var bad by remember { mutableStateOf<String?>(null) }
    val all by produceState(emptyList<Bench.Result>(), version) { value = withContext(Dispatchers.IO) { PerfHistory.benches(c) } }
    Group {
        Column(Modifier.padding(16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Compara este aparelho com ele mesmo: frio e quente, na tomada e na bateria, antes e depois de uma atualização. Não serve para comparar com notas de outros programas.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val now = all.firstOrNull(); val b = all.getOrNull(1)
            if (now != null) {
                Text(moment(now.at), style = MaterialTheme.typography.titleSmall)
                fun n(v: Double, was: Double?, unit: String) = "%,.0f".format(PT, v) + " " + unit + change(v.toFloat(), was?.toFloat())
                Reading("Um núcleo", n(now.single, b?.single, "milhões/s")); Reading("Todos os núcleos", n(now.multi, b?.multi, "milhões/s")); Reading("Memória", "%.1f GB/s".format(PT, now.memory) + change(now.memory.toFloat(), b?.memory?.toFloat())); Reading("Gravação", n(now.write, b?.write, "MB/s"))
                Reading("Temperatura", if (now.tempStart != null && now.tempEnd != null) "%.1f para %.1f °C".format(PT, now.tempStart, now.tempEnd) else null)
                if (b != null) Text("As porcentagens comparam com o teste de ${moment(b.at)}.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            bad?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            step?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text("Testando: $it…", style = MaterialTheme.typography.bodySmall) }
            OutlinedButton({
                bad = null; step = "preparando"
                scope.launch { runCatching { withContext(Dispatchers.Default) { Bench.run(c) { step = it }.also { r -> PerfHistory.add(c, r) } } }.onFailure { bad = "O teste não terminou: ${it.message}" }; step = null; version++ }
            }, enabled = step == null) { Text(if (now == null) "Testar agora" else "Testar de novo") }
        }
    }
}
