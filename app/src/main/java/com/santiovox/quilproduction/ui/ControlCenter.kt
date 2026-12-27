@file:OptIn(ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import android.app.Activity
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppPlace
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.hubRows
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfHub
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.permissions.SpecialAccesses
import com.santiovox.quilproduction.runtime.CentralHandle
import com.santiovox.quilproduction.runtime.ControlCenterModule
import com.santiovox.quilproduction.runtime.QuilNotificationListener
import com.santiovox.quilproduction.runtime.SystemControls
import com.santiovox.quilproduction.runtime.WebEngines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Os blocos da Central. A pessoa escolhe quais aparecem e em que ordem. */
enum class CentralBlock(val id: String, val title: String, val note: String, val icon: ImageVector) {
    APPS("apps", "Apps e jogos", "Recentes, favoritos e todos", QIcons.LayoutGrid), QUICK("atalhos", "Botões rápidos", "Internet, lanterna, silêncio, medidor", QIcons.Zap),
    LEVELS("niveis", "Som e brilho", "", QIcons.Volume2), MEDIA("midia", "O que está tocando", "Aparece quando há música, vídeo ou leitura", QIcons.AudioLines),
    PERF("desempenho", "Desempenho", "Perfil do app e leituras do aparelho", QIcons.Gauge), OPEN("abertos", "Apps abertos", "Voltar ou fechar", QIcons.Copy),
    TASKS("tarefas", "Em segundo plano", "O que continua trabalhando", QIcons.Activity), NOTES("avisos", "Notificações", "De outros apps; o texto aparece na Central", QIcons.Bell);

    companion object {
        private fun prefs(c: Context) = c.getSharedPreferences("quil-central", Context.MODE_PRIVATE)
        /** Todos, na ordem da pessoa, com a escolha de aparecer. As notificações começam desligadas: são texto de outros apps na tela. */
        fun load(c: Context): List<Pair<CentralBlock, Boolean>> = parse(prefs(c).getString("blocos", null))
        internal fun parse(s: String?): List<Pair<CentralBlock, Boolean>> {
            val saved = s?.split(',')?.mapNotNull { w -> entries.firstOrNull { it.id == w.removePrefix("-") }?.let { it to !w.startsWith("-") } }?.distinctBy { it.first }.orEmpty()
            return saved + entries.filter { e -> saved.none { it.first == e } }.map { it to (it != NOTES) }
        }
        fun save(c: Context, l: List<Pair<CentralBlock, Boolean>>?) = prefs(c).edit().apply { if (l == null) remove("blocos") else putString("blocos", l.joinToString(",") { (b, on) -> (if (on) "" else "-") + b.id }) }.apply()
    }
}

class CentralActions(val close: () -> Unit, val open: (String) -> Unit, val quil: (String?) -> Unit)

/** A Central do Quil: por cima do app aberto, com o que se usa no meio de um jogo. No telefone sobe de baixo; em tela larga, ocupa dois painéis. */
@Composable
fun ControlCenter(from: String?, act: CentralActions) {
    val c = LocalContext.current; val k = c.container
    val apps by k.apps.collectAsState(); val places by remember { k.library.places() }.collectAsState(initial = emptyList())
    val games by produceState(emptySet<String>()) { value = withContext(Dispatchers.IO) { runCatching { k.games.store.all(null).mapNotNull { it.appId }.toSet() }.getOrDefault(emptySet()) } }
    var blocks by remember { mutableStateOf(CentralBlock.load(c)) }; var editing by rememberSaveable { mutableStateOf(false) }
    val first = remember { FocusRequester() }; val input = LocalInputModeManager.current; val list = apps ?: return; val here = list.firstOrNull { it.id == from }
    // Quem vem do toque está em modo de toque, em que nada recebe foco: sem isto o A do controle não faria nada até a primeira seta.
    LaunchedEffect(editing) {
        repeat(20) { // o primeiro botão só existe depois de medido
            withFrameNanos {}
            if (input.requestInputMode(InputMode.Keyboard) && runCatching { first.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xB30C0B12)).clickable(remember { MutableInteractionSource() }, null, onClickLabel = "Fechar a Central", onClick = act.close)) {
        val wide = maxWidth >= 720.dp; val still = Modifier.clickable(remember { MutableInteractionSource() }, null, enabled = false) {}
        val tall = maxHeight >= 600.dp
        val shown = blocks.filter { it.second }.map { it.first }; val appsFirst = CentralBlock.APPS in shown && list.isNotEmpty()
        val block: @Composable (CentralBlock) -> Unit = { b ->
            when (b) {
                CentralBlock.APPS -> Apps(list, places, games, from, first, wide && tall, act.open)
                CentralBlock.QUICK -> Quick(here, act)
                CentralBlock.LEVELS -> Levels()
                CentralBlock.MEDIA -> Media()
                CentralBlock.PERF -> Perf(here)
                CentralBlock.OPEN -> Open(list, from, act)
                CentralBlock.TASKS -> Tasks(act)
                CentralBlock.NOTES -> Notes()
            }
        }
        val top: @Composable () -> Unit = { Header(editing, { editing = !editing }, act.close); if (!editing) here?.let { Here(it, if (appsFirst) Modifier else Modifier.focusRequester(first), act) } }
        if (wide) Row(Modifier.align(if (tall) Alignment.Center else Alignment.TopCenter).windowInsetsPadding(WindowInsets.safeDrawing).padding(24.dp).widthIn(max = 1180.dp), Arrangement.spacedBy(20.dp)) {
            val left = setOf(CentralBlock.APPS, CentralBlock.OPEN, CentralBlock.MEDIA, CentralBlock.NOTES)
            Panel(still.weight(1.35f)) { top(); if (editing) Edit(blocks, first) { blocks = it ?: CentralBlock.parse(null); CentralBlock.save(c, it) } else shown.filter { it in left }.forEach { block(it) } }
            Panel(still.weight(1f)) { shown.filter { it !in left }.forEach { block(it) } }
        } else Panel(still.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max = maxHeight * 0.94f), RoundedCornerShape(topStart = 32.dp, topEnd = 32.dp), bottom = true) {
            top(); if (editing) Edit(blocks, first) { blocks = it ?: CentralBlock.parse(null); CentralBlock.save(c, it) } else shown.forEach { block(it) }
        }
    }
}

@Composable
private fun Panel(modifier: Modifier, shape: RoundedCornerShape = RoundedCornerShape(32.dp), bottom: Boolean = false, content: @Composable ColumnScope.() -> Unit) = Surface(modifier, shape = shape, color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.arrowsScroll().verticalScroll(rememberScrollState()).then(if (bottom) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.onlyBelow()) else Modifier).padding(vertical = 20.dp), Arrangement.spacedBy(14.dp), content = content)
}
@Composable
private fun WindowInsets.onlyBelow(): WindowInsets = WindowInsets(0, 0, 0, getBottom(androidx.compose.ui.platform.LocalDensity.current))

@Composable
private fun Header(editing: Boolean, onEdit: () -> Unit, onClose: () -> Unit) {
    val c = LocalContext.current; val now by produceState(Date()) { while (true) { value = Date(); delay(1000 - System.currentTimeMillis() % 1000) } }
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.Top) {
        Column(Modifier.weight(1f)) {
            Text("Central do Quil", Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(android.text.format.DateFormat.getTimeFormat(c).format(now), style = MaterialTheme.typography.displaySmall.tabular())
            Text(remember(now.time / 60_000) { longDay(now).replaceFirstChar { it.uppercase() } } + " · " + remember(now.time / 5_000) { SystemControls.network(c) }, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onEdit) { Icon(if (editing) QIcons.Check else QIcons.Pencil, if (editing) "Terminar de personalizar" else "Personalizar a Central") }
        IconButton(onClose) { Icon(QIcons.X, "Voltar") }
    }
}

/** O app que está atrás da Central. */
@Composable
private fun Here(a: AppEntity, first: Modifier, act: CentralActions) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val rev by PerfHub.changes.collectAsState()
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primaryContainer) {
        Column(Modifier.padding(16.dp, 14.dp), Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                AppIcon(a, size = 48.dp)
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(remember(rev) { (if ("windows" in a.runtimes) "Programa do Windows" else if ("dos" in a.runtimes) "Programa do DOS" else WebEngines.of(c, a.id).label) + " · " + PerfProfiles.choices(c, a.id).mode.label }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(act.close, first) { Text("Voltar ao app") }
                val reading by ReadAloud.state.collectAsState(); val mine = reading?.let { it.playing && it.title == a.name } == true
                if (mine) OutlinedButton({ ReadAloud.close(c) }) { Text("Parar a leitura", color = MaterialTheme.colorScheme.onPrimaryContainer) }
                else OutlinedButton({ scope.launch { val t = com.santiovox.quilproduction.runtime.PageText.of(c, a.id)?.trim(); if (t.isNullOrEmpty()) android.widget.Toast.makeText(c, "Não há texto para ler nesta página", android.widget.Toast.LENGTH_LONG).show() else { ReadAloud.open(c, a.name, com.santiovox.quilproduction.desk.DocText.tidy(t)); ReadAloud.play(c) } } }) { Text("Ler a página", color = MaterialTheme.colorScheme.onPrimaryContainer) }
                OutlinedButton({ SystemControls.close(c, a.id); act.quil(null) }) { Text("Fechar o app", color = MaterialTheme.colorScheme.onPrimaryContainer) }
            }
        }
    }
}

@Composable
private fun Title(text: String) = Text(text, Modifier.padding(horizontal = 24.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Na grade, o suficiente para achar sem procurar; o resto está a um toque, em Quil. */
private const val GRID = 24

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Apps(list: List<AppEntity>, places: List<AppPlace>, games: Set<String>, from: String?, first: FocusRequester, grid: Boolean, onOpen: (String) -> Unit) {
    if (list.isEmpty()) { Text("Nenhum app instalado ainda. Abra o Quil e toque em Importar.", Modifier.padding(horizontal = 24.dp)); return }
    val rows = remember(list, places, games, from) { hubRows(list, places, from).toMutableList().also { r -> val g = list.filter { it.id in games }; if (g.isNotEmpty()) r.add(r.size - 1, "Jogos" to g.sortedBy { it.name.lowercase() }) } }
    var at by rememberSaveable { mutableIntStateOf(0) }; val row = rows.getOrNull(at) ?: rows[0]
    if (rows.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { items(rows.size) { i -> FilterChip(i == at, { at = i }, { Text(rows[i].first) }) } }
    // tela grande: grade, sem rolar de lado
    if (grid) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) { row.second.take(GRID).forEach { a -> Tile(a, if (a.id == row.second[0].id && at == 0) Modifier.focusRequester(first) else Modifier) { onOpen(a.id) } } }
    else LazyRow(contentPadding = PaddingValues(horizontal = 14.dp)) { items(row.second, key = { it.id }) { a -> Tile(a, if (a.id == row.second[0].id && at == 0) Modifier.focusRequester(first) else Modifier) { onOpen(a.id) } } }
}

@Composable
private fun Tile(a: AppEntity, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }; val focused by source.collectIsFocusedAsState()
    Column(
        modifier.width(100.dp).clip(MaterialTheme.shapes.medium).background(if (focused) MaterialTheme.colorScheme.primaryContainer else Color.Transparent).clickable(source, androidx.compose.material3.ripple(), role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = "Abrir ${a.name}" }.padding(10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally,
    ) { AppIcon(a, size = 64.dp); Text(a.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center) }
}

@Composable
private fun Quick(here: AppEntity?, act: CentralActions) {
    val c = LocalContext.current; val a = c as? Activity; var tick by remember { mutableIntStateOf(0) }; LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val net = remember(tick) { SystemControls.network(c) }; val quiet = remember(tick) { SystemControls.quiet(c) }; val torch = remember { ControlCenterModule.torchCamera(c) != null }
    val meter = here?.let { h -> remember(tick, h.id) { PerfProfiles.meter(c, h.id) } }
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp), maxItemsInEachRow = 4) {
        val w = Modifier.weight(1f)
        Toggle(net, QIcons.Wifi, w, !net.startsWith("Sem")) { a?.let { SystemControls.panel(it, "internet") } }
        Toggle("Bluetooth", QIcons.Bluetooth, w) { a?.let { SystemControls.panel(it, "bluetooth") } }
        Toggle("Silêncio", if (quiet) QIcons.BellOff else QIcons.Bell, w, quiet) { if (!SystemControls.quiet(c, !quiet)) SpecialAccesses.open(c, SpecialAccess.DND); tick++ }
        if (torch) Toggle("Lanterna", QIcons.Flashlight, w, ControlCenterModule.torchOn == true) { if (!ControlCenterModule.torch(c, ControlCenterModule.torchOn != true)) android.widget.Toast.makeText(c, "A câmera está em uso", android.widget.Toast.LENGTH_SHORT).show(); tick++ }
        if (here != null && meter != null) Toggle("Medidor", QIcons.Activity, w, meter) { PerfProfiles.meter(c, here.id, !meter); tick++ }
        if (here != null) { val pad = remember(tick, here.id) { com.santiovox.quilproduction.pad.PadProfiles.load(c, here.id) }
            Toggle("Botões na tela", QIcons.Gamepad2, w, pad.touch) { com.santiovox.quilproduction.pad.PadProfiles.save(c, here.id, pad.copy(touch = !pad.touch)); tick++ } }
        if (here != null && RunnerActivity.windowed(here.id)) Toggle("Tela cheia", QIcons.Maximize, w) { RunnerActivity.fill(here.id) { m -> if (m != null) android.widget.Toast.makeText(c, m, android.widget.Toast.LENGTH_LONG).show() }; act.close() }
        Toggle("Acessibilidade", QIcons.Accessibility, w) { a?.let { SystemControls.panel(it, "acessibilidade") } }
        Toggle("Quil", QIcons.House, w, label = "Abrir o Quil") { act.quil(null) }
        if (here != null) Toggle("Detalhes", QIcons.SlidersHorizontal, w, label = "Detalhes de ${here.name}") { act.quil("details/${here.id}") }
    }
}

/** [on] null = é um atalho, não um estado. */
@Composable
private fun Toggle(text: String, icon: ImageVector, modifier: Modifier, on: Boolean? = null, label: String = text, onClick: () -> Unit) {
    val m = MaterialTheme.colorScheme
    Surface(onClick, modifier.heightIn(min = 76.dp).semantics { contentDescription = label; if (on != null) stateDescription = if (on) "Ligado" else "Desligado" }, shape = MaterialTheme.shapes.medium, color = if (on == true) m.primary else m.surfaceContainerHigh, contentColor = if (on == true) m.onPrimary else m.onSurface) {
        Column(Modifier.padding(4.dp, 12.dp), Arrangement.spacedBy(6.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(icon, null, Modifier.size(24.dp)); Text(text, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = if (' ' in text) 2 else 1, overflow = TextOverflow.Ellipsis, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(9.sp, MaterialTheme.typography.labelMedium.fontSize, 0.5.sp)) }
    }
}

@Composable
private fun Levels() {
    val c = LocalContext.current; var tick by remember { mutableIntStateOf(0) }; LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val v = remember(tick) { SystemControls.volume(c) }; var volume by remember(tick) { mutableFloatStateOf(v.value) }; var before by rememberSaveable { mutableFloatStateOf(0.4f) }; val may = remember(tick) { SystemControls.canBrighten(c) }; var light by remember(tick) { mutableFloatStateOf(SystemControls.brightness(c)) }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton({ if (volume > 0f) { before = volume; volume = 0f } else volume = before; SystemControls.volume(c, volume) }) { Icon(if (volume <= 0f) QIcons.VolumeX else if (volume < 0.5f) QIcons.Volume1 else QIcons.Volume2, if (volume <= 0f) "Ligar o som" else "Silenciar") }
                Slider(volume, { volume = it; SystemControls.volume(c, it) }, Modifier.weight(1f).padding(end = 12.dp).semantics { contentDescription = "Volume" })
            }
            if (may) Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp), Alignment.Center) { Icon(QIcons.Sun, null) }
                Slider(light, { light = it; SystemControls.brightness(c, it) }, Modifier.weight(1f).padding(end = 12.dp).semantics { contentDescription = "Brilho da tela" })
            } else TextButton({ SpecialAccesses.open(c, SpecialAccess.WRITE_SETTINGS) }) { Icon(QIcons.Sun, null, Modifier.size(20.dp)); Spacer(Modifier.width(12.dp)); Text("Liberar o controle de brilho") }
        }
    }
}

@Composable
private fun Media() {
    val c = LocalContext.current; val list by produceState(emptyList<SystemControls.Playing>()) { while (true) { value = withContext(Dispatchers.IO) { SystemControls.playing(c) }; delay(1000) } }
    val reading by ReadAloud.state.collectAsState()
    if (list.isEmpty() && reading == null) return
    Title("Tocando")
    reading?.let { r -> MediaRow(r.title, "Leitura em voz alta", r.playing, true, { ReadAloud.jump(c, r.at - 1) }, { ReadAloud.toggle(c) }, { ReadAloud.jump(c, r.at + 1) }) }
    list.take(3).forEach { m -> val t = m.controller.transportControls; MediaRow(m.title, m.by, m.playing, m.canSkip, { t.skipToPrevious() }, { if (m.playing) t.pause() else t.play() }, { t.skipToNext() }) }
}

@Composable
private fun MediaRow(title: String, by: String, playing: Boolean, skip: Boolean, back: () -> Unit, toggle: () -> Unit, next: () -> Unit) = Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.padding(16.dp, 8.dp, 4.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(by, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        if (skip) IconButton(back) { Icon(QIcons.SkipBack, "Anterior") }
        IconButton(toggle) { Icon(if (playing) QIcons.Pause else QIcons.Play, if (playing) "Pausar" else "Tocar") }
        if (skip) IconButton(next) { Icon(QIcons.SkipForward, "Próximo") }
    }
}

@Composable
private fun Perf(here: AppEntity?) {
    val c = LocalContext.current; val d = rememberDevice(); val rev by PerfHub.changes.collectAsState(); val id = here?.id.orEmpty(); val mode = remember(rev, id) { PerfProfiles.choices(c, id).mode }
    Title(if (here == null) "Desempenho" else "Desempenho de ${here.name}")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp, 16.dp), Arrangement.spacedBy(14.dp)) {
            FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly, Arrangement.spacedBy(12.dp)) {
                val used = d?.let { 1f - it.ramFree.toFloat() / it.ramTotal }
                Meter("CPU do Quil", d?.ownCpu, d?.ownCpu?.let { percent(it) } ?: "…", size = 68.dp); Meter("Memória", used, used?.let { percent(it) } ?: "…", size = 68.dp)
                Meter("Bateria", d?.batteryPercent?.let { it / 100f }, d?.batteryPercent?.let { "$it%" } ?: if (d == null) "…" else "sem", size = 68.dp); Meter("Calor", d?.batteryC?.let { ((it - 20) / 30).coerceIn(0f, 1f) }, d?.batteryC?.let { "${it.toInt()} °C" } ?: "…", color = heatColor(d?.thermal, d?.batteryC), size = 68.dp)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { PerfMode.entries.forEach { m -> FilterChip(m == mode, { PerfProfiles.choose(c, id, if (m == PerfMode.CUSTOM) (PerfProfiles.chosen(c, id) ?: PerfChoices()).copy(mode = m) else PerfChoices(m)) }, { Text(m.label) }, leadingIcon = if (m == mode) ({ Icon(QIcons.Check, null, Modifier.size(18.dp)) }) else null) } }
        }
    }
}

@Composable
private fun Open(list: List<AppEntity>, from: String?, act: CentralActions) {
    val c = LocalContext.current; var tick by remember { mutableIntStateOf(0) }; val open = remember(tick, list) { SystemControls.open(c).filter { it != from }.mapNotNull { id -> list.firstOrNull { it.id == id } } }
    if (open.isEmpty()) return
    Title("Abertos")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) { open.take(6).forEach { a -> Line(a.name, trailing = { IconButton({ SystemControls.close(c, a.id); tick++ }) { Icon(QIcons.X, "Fechar ${a.name}") } }, onClick = { act.open(a.id) }) } }
    }
}

@Composable
private fun Tasks(act: CentralActions) {
    val c = LocalContext.current; val holds by produceState(emptyList<Pair<String, String>>()) { while (true) { value = c.container.keeper.holds().filter { it.appId != "quil:central" }.map { it.appId to it.name }; delay(1000) } }; val jobs by c.container.games.installer.jobs.collectAsState()
    val busy = jobs.filter { it.state.live }
    if (holds.isEmpty() && busy.isEmpty()) return
    Title("Em segundo plano")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) {
            holds.forEach { (id, name) -> val stop: (() -> Unit)? = when { id == "quil:leitura" -> ({ ReadAloud.pause(c) }); id == "quil:arquivos" -> ({ FileDesk.cancel() }); id.startsWith("quil:") -> null; else -> ({ c.container.keeper.releaseApp(id.substringBefore(':')) }) }
                Line(name, trailing = { if (stop != null) TextButton(stop) { Text("Parar") } }) }
            Line("Ver processos e downloads", onClick = { act.quil(if (busy.isNotEmpty() && holds.size <= 1) "jogos" else "processos") })
        }
    }
}

@Composable
private fun Notes() {
    val c = LocalContext.current; val may = SystemControls.canSeeMedia(c); Title("Notificações")
    if (!may) { TextButton({ SpecialAccesses.open(c, SpecialAccess.NOTIFICATION_LISTENER) }, Modifier.padding(horizontal = 12.dp)) { Text("Liberar o acesso às notificações") }; return }
    val list by produceState(emptyList<android.service.notification.StatusBarNotification>()) { while (true) { value = withContext(Dispatchers.IO) { runCatching { QuilNotificationListener.instance?.activeNotifications?.toList() }.getOrNull().orEmpty().filter { QuilNotificationListener.visible(c, it) && !it.isOngoing && it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY == 0 }.sortedByDescending { it.postTime }.take(8) }; delay(1500) } }
    if (list.isEmpty()) { Text("Nenhuma.", Modifier.padding(horizontal = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant); return }
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) { list.forEach { n -> val o = remember(n.key, n.postTime) { QuilNotificationListener.json(c, n) }; fun s(k: String) = if (o.isNull(k)) "" else o.optString(k)
            Line(s("title").ifEmpty { s("app") }, note = listOf(s("app"), s("text"), DateFormat.getTimeInstance(DateFormat.SHORT, PT).format(Date(n.postTime))).filter { it.isNotEmpty() }.joinToString(" · "), onClick = { n.notification.contentIntent?.let { com.santiovox.quilproduction.runtime.PendingScreens.open(c, it) } }, trailing = { if (n.isClearable) IconButton({ runCatching { QuilNotificationListener.instance?.cancelNotification(n.key) } }) { Icon(QIcons.X, "Dispensar") } }) } }
    }
}

/** Escolher os blocos e a ordem. Setas em vez de arrastar: funcionam com o controle, o teclado e o leitor de tela. */
@Composable
private fun Edit(blocks: List<Pair<CentralBlock, Boolean>>, first: FocusRequester, onSave: (List<Pair<CentralBlock, Boolean>>?) -> Unit) {
    val c = LocalContext.current; var handle by remember { mutableStateOf(CentralHandle.wanted(c)) }; var may by remember { mutableStateOf(SpecialAccesses.granted(c, SpecialAccess.OVERLAY)) }; LifecycleResumeEffect(Unit) { may = SpecialAccesses.granted(c, SpecialAccess.OVERLAY); CentralHandle.sync(c); onPauseOrDispose { } }
    Title("Escolha o que aparece e em que ordem")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) {
            blocks.forEachIndexed { i, (b, on) ->
                Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(16.dp, 4.dp, 8.dp, 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(b.icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) { Text(b.title, style = MaterialTheme.typography.bodyLarge); if (b.note.isNotEmpty()) Text(b.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    fun move(by: Int) = onSave(blocks.toMutableList().also { val x = it.removeAt(i); it.add(i + by, x) })
                    IconButton({ move(-1) }, enabled = i > 0) { Icon(QIcons.ArrowUp, "Subir ${b.title}") }
                    IconButton({ move(1) }, enabled = i < blocks.lastIndex) { Icon(QIcons.ArrowDown, "Descer ${b.title}") }
                    Switch(on, { v -> onSave(blocks.map { if (it.first == b) b to v else it }) }, (if (i == 0) Modifier.focusRequester(first) else Modifier).semantics { contentDescription = "Mostrar ${b.title}" })
                }
            }
        }
    }
    Title("Abrir de qualquer lugar")
    Surface(Modifier.fillMaxWidth().padding(horizontal = 16.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) {
            SwitchLine("Alça na borda da tela", handle && may, { v -> handle = v; CentralHandle.set(c, v); if (v && !may) SpecialAccesses.open(c, SpecialAccess.OVERLAY) }, QIcons.Grip, if (handle && !may) "Falta liberar “Exibir sobre outros apps”." else "Toque ou puxe para abrir a Central por cima de qualquer app.")
            if (android.os.Build.VERSION.SDK_INT >= 33) Line("Pôr nas configurações rápidas", icon = QIcons.Plus, note = "Um bloco no painel que desce do topo da tela.", onClick = { com.santiovox.quilproduction.runtime.CentralTile.offer(c) })
        }
    }
    TextButton({ onSave(null) }, Modifier.padding(horizontal = 12.dp)) { Text("Voltar ao arranjo original") }
}
