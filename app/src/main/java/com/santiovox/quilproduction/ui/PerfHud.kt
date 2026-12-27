package com.santiovox.quilproduction.ui

import android.app.Activity
import android.content.Context
import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.perf.DeviceMeter
import com.santiovox.quilproduction.perf.PageStats
import com.santiovox.quilproduction.perf.PerfGovernor
import com.santiovox.quilproduction.perf.PerfHistory
import com.santiovox.quilproduction.perf.PerfHub
import com.santiovox.quilproduction.perf.PerfPlan
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.perf.PerfRecorder
import com.santiovox.quilproduction.perf.PerfRun
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** O desempenho de um app enquanto ele está na tela: aplica o perfil, ajusta sozinho quando pode e alimenta o medidor. */
@Stable
class PerfState(private val app: AppEntity, private val context: Context) {
    var plan by mutableStateOf<PerfPlan?>(null); private set
    var showing by mutableStateOf(PerfProfiles.meter(context, app.id))
    var sample by mutableStateOf<DeviceMeter.Sample?>(null); private set
    var stats by mutableStateOf<PageStats?>(null); private set
    /** Segundos que faltam da medição em andamento; null = nenhuma. */
    var left by mutableStateOf<Int?>(null); private set
    var result by mutableStateOf<PerfRun?>(null)
    var failed by mutableStateOf(false)
    /** CPU que o medidor gastou no último segundo, em % de um núcleo. */
    var cost by mutableStateOf(0f); private set
    var engine: () -> String = { "" }
    var refresh: () -> Float = { 60f }

    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var recorder: PerfRecorder? = null
    private val governor = PerfGovernor()

    fun record(seconds: Int) { recorder = PerfRecorder(seconds); left = seconds; result = null; failed = false; wake.trySend(Unit) }
    fun changed() { showing = PerfProfiles.meter(context, app.id); wake.trySend(Unit) }

    private suspend fun apply() { val p = withContext(Dispatchers.Default) { PerfProfiles.plan(context, app.id, governor.level) }; if (p != plan) { plan = p; PerfHub.apply(app.id, p) } }

    suspend fun run() {
        val meter = DeviceMeter(context); val slow = ArrayList<Float>(); var judged = 0L; var seen = 0L
        apply()
        try {
            while (true) {
                val full = showing || recorder != null; val adapts = PerfProfiles.adapts(PerfProfiles.choices(context, app.id))
                PerfHub.measure(app.id, if (full) 1000 else if (adapts) JUDGE.toInt() else 0, full)
                if (full || adapts) {
                    val d = withContext(Dispatchers.IO) { meter.sample() }; val p = PerfHub.statsOf(app.id).value; val fresh = p != null && p.at != seen; if (p != null) seen = p.at
                    sample = d; stats = p; cost = (d.costUs / 1000f + (p?.costMs ?: 0f)) / 10f
                    if (fresh && p!!.animates && p.frames >= 5) slow += p.p95
                    recorder?.let { r -> r.add(p.takeIf { fresh }, d, plan); left = r.seconds - r.elapsed; if (r.done) finish() }
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (adapts && now - judged >= JUDGE - 100) {
                        judged = now
                        val target = 1000f / (plan?.fps?.takeIf { it > 0 }?.toFloat() ?: refresh())
                        val decision = governor.read(PerfGovernor.Reading(now, d.thermal, d.heat, PerfHistory.percentile(slow, 50), target, d.hotAt ?: 0.95f, d.warmAt ?: 0.85f, d.batteryC)); slow.clear()
                        if (decision != null) withContext(Dispatchers.IO) { runCatching { PerfHistory.decided(context, app.id, decision, d.at) } }
                    }
                }
                apply()
                withTimeoutOrNull(if (full) 1000 else JUDGE) { wake.receive() }
            }
        } finally { if ((recorder?.elapsed ?: 0) >= 10) finish() else if (recorder != null) { recorder = null; left = null; failed = true }; PerfHub.measure(app.id, 0, false) }
    }

    private fun finish() {
        val r = recorder ?: return; recorder = null; left = null
        val run = plan?.let { r.finish(it, engine(), app.version) }; result = run; failed = run == null
        if (run != null) runCatching { PerfHistory.add(context, app.id, run) }
    }

    companion object { private const val JUDGE = 5_000L }
}

@Composable
fun rememberPerf(app: AppEntity, active: Boolean): PerfState {
    val context = LocalContext.current; val view = LocalView.current; val owner = LocalLifecycleOwner.current
    val s = remember(app.id) { PerfState(app, context.applicationContext) }
    val revision by PerfHub.changes.collectAsState()
    s.refresh = { view.display?.refreshRate ?: 60f }
    LaunchedEffect(s, revision) { s.changed() }
    LaunchedEffect(s, active) { if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { s.run() } }
    DisposableEffect(s) { onDispose { PerfHub.apply(app.id, null) } }
    // O que é da janela: a tela pode trabalhar mais devagar quando o app não passa de 60, o ritmo constante do fabricante, e a tela ligada
    val plan = s.plan; val recording = s.left != null
    LaunchedEffect(plan, recording) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        val rate = if (plan != null && plan.fps in 1..60) 60f else 0f
        if (window.attributes.preferredRefreshRate != rate) window.attributes = window.attributes.apply { preferredRefreshRate = rate }
        if (sustainable(context)) runCatching { window.setSustainedPerformanceMode(plan?.sustained == true) }
        view.keepScreenOn = plan?.keepOn == true || recording
    }
    return s
}

/** O fabricante oferece o ritmo constante? */
internal fun sustainable(c: Context) = c.getSystemService(PowerManager::class.java)?.isSustainedPerformanceModeSupported == true

private val HUD_BG = Color(0xE60B0E16); private val HUD_OPEN = Color(0xFF0B0E16) /* com texto para ler, o app não aparece atrás */; private val HUD_INK = Color(0xFFF2F3F8); private val HUD_DIM = Color(0xFFB4B9C9); private val HUD_BAD = Color(0xFFFF9C8F); private val HUD_GOOD = Color(0xFF8FE3B4); private val HUD_LINK = Color(0xFFC9B8FF)

/** A partir de quantos milissegundos um quadro está atrasado. Quem pediu 30 quadros não está lento a 33 ms. */
internal fun lateMs(fps: Int): Float = if (fps in 1..59) maxOf(34f, 1250f / fps) else 34f
internal fun ms(v: Float?): String = if (v == null) "indisponível" else if (v < 100) "%.1f ms".format(PT, v) else "${v.roundToInt()} ms"
internal val PT = java.util.Locale("pt", "BR")
internal fun percent(v: Float?): String = if (v == null) "indisponível" else "${(v * 100).roundToInt()}%"

/** O medidor sobre o app: uma linha que se arrasta; um toque abre todas as leituras. Leitura que o aparelho não entrega aparece como "indisponível". */
@Composable
fun PerfHud(s: PerfState, onHide: () -> Unit, onProfile: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    var at by remember { mutableStateOf(Offset.Zero) }; var size by remember { mutableStateOf(IntSize.Zero) }
    val p = s.stats; val d = s.sample
    BoxWithConstraints {
        val w = constraints.maxWidth; val h = constraints.maxHeight; val tall = maxHeight
        Column(
            Modifier.offset { IntOffset(at.x.roundToInt().coerceIn(0, (w - size.width).coerceAtLeast(0)), at.y.roundToInt().coerceIn(0, (h - size.height).coerceAtLeast(0))) }.onSizeChanged { size = it }
                .padding(6.dp).widthIn(max = 340.dp).clip(RoundedCornerShape(16.dp)).background(if (open) HUD_OPEN else HUD_BG)
                .pointerInput(w, h) { detectDragGestures { c, drag -> c.consume(); at = Offset((at.x + drag.x).coerceIn(0f, (w - size.width).coerceAtLeast(0).toFloat()), (at.y + drag.y).coerceIn(0f, (h - size.height).coerceAtLeast(0).toFloat())) } },
        ) {
            val fps = p?.takeIf { it.frames > 0 }?.fps?.roundToInt()?.toString() ?: "–"; val slow = p != null && p.frames > 0 && p.p95 > lateMs(s.plan?.fps ?: 0)
            val left = s.left
            Row(
                Modifier.clickable(role = Role.Button, onClickLabel = if (open) "Recolher" else "Ver todas as leituras") { open = !open }.heightIn(min = 40.dp).padding(horizontal = 14.dp, vertical = 8.dp)
                    .clearAndSetSemantics { role = Role.Button; contentDescription = "Medidor de desempenho: $fps quadros por segundo" + (left?.let { ", medindo, faltam $it segundos" } ?: ""); onClick { open = !open; true } },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(fps, color = if (slow) HUD_BAD else HUD_GOOD, style = MaterialTheme.typography.titleMedium.tabular())
                Text(if (left != null) "medindo · ${left}s" else listOfNotNull(p?.takeIf { it.frames > 0 }?.let { "p95 ${it.p95.roundToInt()} ms" }, d?.batteryC?.let { "${it.roundToInt()} °C" }, d?.watts?.let { "%.1f W".format(PT, it) }).joinToString("  ").ifEmpty { "lendo…" }, color = HUD_INK, style = MaterialTheme.typography.labelMedium.tabular())
            }
            if (open) Column(Modifier.heightIn(max = tall * 0.6f).padding(14.dp, 0.dp, 14.dp, 6.dp)) {
              // só as leituras rolam: o resultado e os botões ficam sempre à vista
              Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                HudRow("Quadros (mediana, p95)", if (p == null || p.frames == 0) "nada se mexendo" else "${ms(p.p50)}, ${ms(p.p95)}")
                HudRow("Quadros perdidos no último segundo", p?.janks?.toString() ?: "indisponível")
                HudRow("Resposta ao toque (p95)", if (p == null || p.inputs == 0) "toque no app para medir" else ms(p.inputP95))
                HudRow("CPU do Quil, sem a página", percent(d?.ownCpu)); HudRow("CPU livre do aparelho", percent(d?.cpuFree))
                HudRow("GPU", d?.gpuBusy?.let { "${percent(it)} em uso" } ?: d?.gpuFree?.let { "${percent(it)} livre" } ?: "indisponível")
                HudRow("Memória livre", d?.let { bytes(it.ramFree) } ?: "indisponível"); HudRow("Memória da página (JavaScript)", p?.heapMb?.let { "${it.roundToInt()} MB" } ?: "indisponível")
                HudRow("Bateria", d?.let { (it.batteryC?.let { t -> "%.1f °C".format(PT, t) } ?: "temperatura indisponível") + ", " + (it.watts?.let { w1 -> "%.1f W".format(PT, w1) } ?: if (it.charging) "carregando" else "consumo indisponível") } ?: "indisponível")
                HudRow("Calor", d?.let { DeviceMeter.thermalLabel(it.thermal) + (it.heat?.let { x -> ", ${(x * 100).roundToInt()}% do limite" } ?: "") } ?: "indisponível")
                HudRow("Motor da página", s.engine()); HudRow("Desenho", p?.gl?.ifEmpty { null } ?: "HTML e CSS")
                s.plan?.let { a -> HudRow("Perfil em vigor", a.mode.label + ": " + (if (a.fps == 0) "quadros livres" else "até ${a.fps} quadros") + ", ${a.scale}% da resolução, ${a.threads} threads" + if (a.ease > 0) " (reduzido, nível ${a.ease})" else "") }
                HudRow("Este medidor", "%.1f%% de um núcleo".format(PT, s.cost))
              }
                s.result?.let { r -> Text("Medição guardada: %.0f quadros por segundo, p95 de %s, em %d s.".format(PT, r.fps, ms(r.p95), r.seconds), Modifier.padding(top = 8.dp), color = HUD_GOOD, style = MaterialTheme.typography.bodySmall) }
                if (s.failed) Text("Não deu para medir: o app não desenhou nada nesse tempo. Deixe algo se mexendo e tente de novo.", Modifier.padding(top = 8.dp), color = HUD_BAD, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    HudButton("Medir 60 s", s.left == null) { s.record(60) }; HudButton("Perfil", true, onProfile); HudButton("Esconder", true, onHide)
                }
            }
        }
    }
}

@Composable private fun HudRow(name: String, value: String) = Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(name, Modifier.weight(1f), color = HUD_DIM, style = MaterialTheme.typography.bodySmall); Text(value, Modifier.weight(1f), color = HUD_INK, style = MaterialTheme.typography.bodySmall.tabular())
}
@Composable private fun HudButton(text: String, on: Boolean, go: () -> Unit) = TextButton(go, enabled = on) { Text(text, color = if (on) HUD_LINK else HUD_DIM) }

/** Algarismos da mesma largura: o número muda sem o texto dançar. */
internal fun androidx.compose.ui.text.TextStyle.tabular() = copy(fontFeatureSettings = "tnum")
