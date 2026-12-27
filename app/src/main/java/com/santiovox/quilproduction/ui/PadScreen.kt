package com.santiovox.quilproduction.ui

import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.pad.AppKind
import com.santiovox.quilproduction.pad.GyroUse
import com.santiovox.quilproduction.pad.PadButton
import com.santiovox.quilproduction.pad.PadKeys
import com.santiovox.quilproduction.pad.PadKind
import com.santiovox.quilproduction.pad.PadLink
import com.santiovox.quilproduction.pad.PadMode
import com.santiovox.quilproduction.pad.PadPreset
import com.santiovox.quilproduction.pad.PadProfile
import com.santiovox.quilproduction.pad.PadProfiles
import com.santiovox.quilproduction.pad.PadTester
import com.santiovox.quilproduction.pad.StickUse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Os controles ligados agora; olha de novo a cada segundo enquanto a tela está aberta. */
@Composable
internal fun rememberPads(): List<PadProfiles.Pad> { val l by produceState(emptyList<PadProfiles.Pad>()) { while (true) { value = withContext(Dispatchers.Default) { PadProfiles.connected() }; delay(1_000) } }; return l }

/** Detalhes > Controle: como o controle, os botões na tela e o giroscópio funcionam neste app (AD-21). */
@Composable
fun PadScreen(appId: String, onBack: () -> Unit) {
    val c = LocalContext.current; val apps by c.container.apps.collectAsState(); val app = apps?.firstOrNull { it.id == appId }
    val kind by produceState(AppKind.APP, app) { value = withContext(Dispatchers.IO) { AppKind.of(app?.runtimes.orEmpty(), app?.declaredDisplay == "fullscreen" || runCatching { c.container.games.store.byApp(appId) }.getOrNull() != null) } }
    var p by remember(appId) { mutableStateOf(PadProfiles.load(c, appId)) }; var picking by remember { mutableStateOf<PadButton?>(null) }; var testing by remember { mutableStateOf(false) }
    val pads = rememberPads(); val names = pads.firstOrNull()?.kind ?: PadKind.XBOX
    fun set(n: PadProfile) { p = n; PadProfiles.save(c, appId, n) }
    val keys = p.mode != PadMode.APP
    // no lugar da tela, e não num diálogo: o diálogo é outra janela, e as teclas do controle não passariam por aqui
    if (testing) return PadTest(names) { testing = false }
    if (apps?.none { it.id == appId } == true) return Page("Controle", onBack) { pad -> GoneApp(appId, pad) }
    Page("Controle", onBack) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            app?.let { Text("Só em ${it.name}.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Group {
                if (pads.isEmpty()) Line("Nenhum controle ligado", icon = QIcons.Gamepad2, note = "Ligue um por Bluetooth ou cabo, ou use os controles na tela.")
                else pads.forEach { d -> Line(d.name, icon = QIcons.Gamepad2, note = "Controle ${d.kind.label}" + if (d.vibrates) ", com vibração" else "") }
                if (pads.isNotEmpty()) Line("Testar os botões", icon = QIcons.Activity, onClick = { testing = true })
            }
            GroupTitle("Quem recebe o controle")
            Group {
                if (kind.keys) Text("Este é um programa do Windows ou do DOS: o motor dele só entende teclado e mouse, então o Quil traduz o controle.", Modifier.padding(16.dp, 12.dp), style = MaterialTheme.typography.bodyMedium)
                else PadMode.entries.forEach { m -> ChoiceLine(m.label, p.mode == m, { set(p.copy(mode = m)) }, m.note) }
            }
            if (keys || kind.keys) {
                GroupTitle("Teclas de cada botão")
                Group {
                    PickLine("Ponto de partida", PadPreset.entries, p.base(kind), { it.label }, { set(p.copy(preset = it, keys = emptyMap(), left = null, right = null)) }, QIcons.Gamepad2, if (p.preset == null) "Escolhido pelo tipo do app." else null)
                    PadButton.entries.forEach { b -> Line(names.name(b), trailing = { Text(PadKeys.label(p.key(b, kind)), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }, onClick = { picking = b }) }
                    if (p.keys.isNotEmpty()) Line("Desfazer as trocas", icon = QIcons.Undo2, onClick = { set(p.copy(keys = emptyMap())) })
                }
                GroupTitle("Alavancas")
                Group {
                    PickLine("Esquerda", StickUse.entries, p.left(kind), { it.label }, { set(p.copy(left = it)) }); PickLine("Direita", StickUse.entries, p.right(kind), { it.label }, { set(p.copy(right = it)) })
                    Amount("Velocidade do mouse", p.speed, PadProfile.SPEED, 25) { set(p.copy(speed = it)) }
                    Amount("Folga no centro", p.dead, PadProfile.DEAD, 5, "Aumente se a seta anda sozinha.") { set(p.copy(dead = it)) }
                }
            }
            GroupTitle("Controles na tela")
            Group {
                SwitchLine("Mostrar por cima do app", p.touch, { set(p.copy(touch = it)) }, QIcons.Hand)
                SwitchLine("Todos os botões", p.full, { set(p.copy(full = it)) }, QIcons.LayoutGrid, "Junta a alavanca direita, o direcional, L3 e R3. Dá para trocar na própria tela, no botão + ou −.")
                SwitchLine("Mostrar se o controle desligar", p.fallback, { set(p.copy(fallback = it)) }, QIcons.Unlink, "A partida continua sem perder o que estava apertado.")
                Amount("Tamanho", p.size, PadProfile.SIZE, 10) { set(p.copy(size = it)) }; Amount("Opacidade", p.alpha, PadProfile.ALPHA, 10) { set(p.copy(alpha = it)) }
                SwitchLine("Vibrar ao tocar", p.haptic, { set(p.copy(haptic = it)) }, QIcons.Smartphone)
            }
            GroupTitle("Giroscópio")
            Group {
                if (!remember { PadLink.hasGyro(c) }) Line("Este aparelho não tem giroscópio", icon = QIcons.Move)
                else PickLine("Mirar girando o aparelho", GyroUse.entries, p.gyro, { it.label }, { set(p.copy(gyro = it)) }, QIcons.Move, if (p.mode == PadMode.APP) "Com o app recebendo o controle, só move a alavanca direita dos controles na tela." else "Move o mouse do app.")
            }
            if (p != PadProfile()) TextButton({ set(PadProfile()) }, Modifier.fillMaxWidth()) { Text("Voltar tudo ao padrão") }
        }
    }
    picking?.let { b -> KeyPicker(names.name(b), p.key(b, kind), { picking = null }) { k -> set(p.copy(keys = p.keys + (b to k.orEmpty()))); picking = null } }
}

@Composable
private fun Amount(title: String, value: Int, range: IntRange, step: Int, note: String? = null, onSet: (Int) -> Unit) {
    var v by remember(value) { mutableStateOf(value.toFloat()) }
    Column(Modifier.padding(16.dp, 10.dp, 16.dp, 4.dp)) {
        Text("$title: ${v.toInt()}%", style = MaterialTheme.typography.bodyLarge); if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Slider(value = v, onValueChange = { v = it }, modifier = Modifier.semantics { contentDescription = title }, valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first) / step - 1, onValueChangeFinished = { onSet(v.toInt()) })
    }
}

@Composable
private fun KeyPicker(button: String, now: String?, onClose: () -> Unit, onPick: (String?) -> Unit) = AlertDialog(
    onDismissRequest = onClose, title = { Text(button) }, confirmButton = { TextButton(onClose) { Text("Cancelar") } },
    text = {
        val all: List<Pair<String?, String>> = remember { listOf<Pair<String?, String>>(null to "Nada") + PadKeys.pointer.toList() + PadKeys.all.map { it.id to it.label } }
        LazyColumn(Modifier.heightIn(max = 420.dp)) { items(all, { it.first ?: "nada" }) { (id, label) -> ChoiceLine(label, id == now, { onPick(id) }) } }
    },
)

/** Mostra o que o controle manda. Segurar B sai, para quem não tem tela de toque. */
@Composable
private fun PadTest(kind: PadKind, onClose: () -> Unit) {
    var held by remember { mutableStateOf(emptySet<PadButton>()) }; var seen by remember { mutableStateOf(emptySet<PadButton>()) }; var sticks by remember { mutableStateOf(FloatArray(4)) }
    DisposableEffect(Unit) {
        PadTester.key = { e -> PadButton.of(e.keyCode)?.let { b -> held = if (e.action == KeyEvent.ACTION_DOWN) held + b else held - b; seen = seen + b; true } == true }
        PadTester.motion = { e -> sticks = floatArrayOf(e.getAxisValue(MotionEvent.AXIS_X), e.getAxisValue(MotionEvent.AXIS_Y), e.getAxisValue(MotionEvent.AXIS_Z), e.getAxisValue(MotionEvent.AXIS_RZ)); true }
        onDispose { PadTester.motion = null; PadTester.key = null; PadTester.letGo(held) } // quem ainda está apertado (o B que saiu daqui) não vira "voltar" na tela seguinte
    }
    LaunchedEffect(PadButton.B in held) { if (PadButton.B in held) { delay(1_200); onClose() } }
    Page("Testar os botões", onClose) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (held.isEmpty()) "Aperte um botão" else held.joinToString(", ") { kind.name(it) }, style = MaterialTheme.typography.headlineSmall)
            Text("Alavanca esquerda ${(sticks[0] * 100).toInt()}, ${(sticks[1] * 100).toInt()}   Direita ${(sticks[2] * 100).toInt()}, ${(sticks[3] * 100).toInt()}", style = MaterialTheme.typography.bodyMedium)
            Text(if (seen.isEmpty()) "Segure ${kind.name(PadButton.B)} para sair." else "Já responderam: ${seen.joinToString(", ") { kind.name(it) }}. Segure ${kind.name(PadButton.B)} para sair.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
