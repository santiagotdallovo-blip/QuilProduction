package com.santiovox.quilproduction.ui

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.santiovox.quilproduction.pad.PadButton
import com.santiovox.quilproduction.pad.PadLink
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Por cima da página: os controles na tela, a seta do mouse movida pela alavanca e o aviso de controle desligado. Fora dos botões, o toque é da página. */
@Composable
fun BoxScope.PadOverlay(pad: PadLink, onCentral: () -> Unit) {
    val p = pad.profile
    if (pad.touch) BoxWithConstraints(Modifier.fillMaxSize()) {
        // cabe em qualquer tela: em pé, os dois lados dividem a largura; deitada, a altura manda
        val tall = maxWidth < maxHeight; val full = p.full
        val unit = minOf(maxWidth / if (full && !tall) 12.8f else 6.9f, maxHeight / 5.2f, 64.dp) * (p.size / 100f).coerceAtMost(if (tall || full) 1.05f else 1.5f)
        val look = Modifier.alpha(p.alpha / 100f)
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp), Arrangement.spacedBy(unit * 0.25f)) {
            Row(horizontalArrangement = Arrangement.spacedBy(unit * 0.2f)) { Key(pad, PadButton.L2, "LT", unit, look, wide = true); Key(pad, PadButton.L1, "LB", unit, look, wide = true) }
            // deitada, o segundo conjunto fica para dentro, como num controle de verdade; em pé, embaixo do primeiro
            Side(tall) { Stick(pad, unit * 2.9f, look); if (full) Extra(unit) { Key(pad, PadButton.L3, "L3", unit * 0.8f, look); Cross(pad, unit * 2.1f, look) } }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(12.dp), Arrangement.spacedBy(unit * 0.25f), Alignment.End) {
            Row(horizontalArrangement = Arrangement.spacedBy(unit * 0.2f)) { Key(pad, PadButton.R1, "RB", unit, look, wide = true); Key(pad, PadButton.R2, "RT", unit, look, wide = true) }
            Side(tall, end = true) {
            if (full && !tall) Extra(unit) { Stick(pad, unit * 2.1f, look, left = false); Key(pad, PadButton.R3, "R3", unit * 0.8f, look) }
            Box(Modifier.size(unit * 2.9f)) {
                Key(pad, PadButton.Y, "Y", unit, look.align(Alignment.TopCenter)); Key(pad, PadButton.X, "X", unit, look.align(Alignment.CenterStart)); Key(pad, PadButton.B, "B", unit, look.align(Alignment.CenterEnd)); Key(pad, PadButton.A, "A", unit, look.align(Alignment.BottomCenter))
            }
            if (full && tall) Extra(unit) { Stick(pad, unit * 2.1f, look, left = false); Key(pad, PadButton.R3, "R3", unit * 0.8f, look) }
            }
        }
        // no meio, longe dos polegares; em tela estreita, acima dos dois lados; com todos os botões, na linha dos gatilhos
        Row(Modifier.align(Alignment.BottomCenter).padding(bottom = if (tall) unit * (if (full) 6.9f else 4.5f) else if (full) unit * 3.15f + 12.dp else if (maxWidth < unit * 9.6f) unit * 4.5f else 12.dp), Arrangement.spacedBy(unit * 0.2f), Alignment.CenterVertically) {
            Key(pad, PadButton.SELECT, "Exibir", unit * 0.8f, look, wide = true)
            Surface(onCentral, look.size(unit * 0.8f).semantics { contentDescription = "Central do Quil" }, shape = CircleShape, color = Color(0xCC15131C), contentColor = Color.White) { Box(contentAlignment = Alignment.Center) { Icon(QIcons.LayoutGrid, null, Modifier.size(unit * 0.4f)) } }
            Key(pad, PadButton.START, "Menu", unit * 0.8f, look, wide = true)
            Surface({ pad.showAll(!full) }, look.size(unit * 0.8f).semantics { contentDescription = if (full) "Só os botões principais" else "Mais botões" }, shape = CircleShape, color = Color(0xCC15131C), contentColor = Color.White) { Box(contentAlignment = Alignment.Center) { Text(if (full) "−" else "+", fontWeight = FontWeight.SemiBold, fontSize = (unit.value * 0.4f).sp) } }
        }
    }
    pad.cursor?.let { (x, y) -> BoxWithConstraints(Modifier.fillMaxSize()) { val w = constraints.maxWidth; val h = constraints.maxHeight; Arrow(Modifier.offset { IntOffset((x * w).roundToInt(), (y * h).roundToInt()) }) } }
    pad.lost?.let { name ->
        Surface(Modifier.align(Alignment.TopCenter).padding(16.dp).widthIn(max = 460.dp).semantics { liveRegion = LiveRegionMode.Assertive }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 6.dp) {
            Column(Modifier.padding(20.dp, 16.dp, 12.dp, 8.dp), Arrangement.spacedBy(4.dp)) {
                Text("O controle desligou", style = MaterialTheme.typography.titleMedium)
                Text(if (pad.touch) "$name parou de responder. Use os controles na tela ou ligue-o de novo." else "$name parou de responder. Ligue-o de novo para continuar.", style = MaterialTheme.typography.bodyMedium)
                Row(Modifier.align(Alignment.End)) {
                    TextButton({ pad.showTouch(!pad.touch) }) { Text(if (pad.touch) "Esconder os da tela" else "Controles na tela", color = MaterialTheme.colorScheme.inversePrimary) }
                    TextButton({ pad.lost = null }) { Text("Continuar", color = MaterialTheme.colorScheme.inversePrimary) }
                }
            }
        }
    }
}

@Composable
private fun Side(tall: Boolean, end: Boolean = false, content: @Composable () -> Unit) {
    if (tall) Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = if (end) Alignment.End else Alignment.Start) { content() } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Bottom) { content() }
}
@Composable
private fun Extra(unit: Dp, content: @Composable () -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(unit * 0.1f), verticalAlignment = Alignment.Bottom) { content() }

@Composable
private fun Arrow(modifier: Modifier) = Canvas(modifier.size(22.dp)) {
    val s = size.width / 22f; val p = Path().apply { moveTo(1f * s, 1f * s); lineTo(1f * s, 17f * s); lineTo(5.2f * s, 13f * s); lineTo(8f * s, 19.5f * s); lineTo(10.8f * s, 18.3f * s); lineTo(8f * s, 12f * s); lineTo(13.5f * s, 12f * s); close() }
    translate(1.2f * s, 1.2f * s) { drawPath(p, Color(0x66000000), style = Fill) }; drawPath(p, Color.White, style = Fill); drawPath(p, Color.Black, style = Stroke(1.4f * s))
}

/** Aperta enquanto o dedo está em cima; escorregar para fora solta, como num botão de verdade. */
@Composable
private fun Key(pad: PadLink, b: PadButton, label: String, unit: Dp, modifier: Modifier, wide: Boolean = false) {
    var down by remember { mutableStateOf(false) }; val view = LocalView.current; val haptic by rememberUpdatedState(pad.profile.haptic); val shape: Shape = if (wide) RoundedCornerShape(50) else CircleShape
    fun set(v: Boolean) { if (v == down) return; down = v; if (v && haptic) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); pad.touchButton(b, v) }
    Box(
        modifier.size(if (wide) unit * 1.35f else unit, if (wide) unit * 0.8f else unit).systemGestureExclusion().clip(shape).background(if (down) Color(0xF2FFFFFF) else Color(0xCC15131C)).border(1.5.dp, Color(0xB3FFFFFF), shape)
            .semantics { contentDescription = "Botão $label"; role = Role.Button; onClick { set(true); view.postDelayed({ set(false) }, 80); true } }
            .pointerInput(b) {
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false); first.consume(); set(true)
                    try { while (true) { val c = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break; if (c.changedToUp() || !c.pressed) break; set(c.position.x in -24f..size.width + 24f && c.position.y in -24f..size.height + 24f); c.consume() } } finally { set(false) }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = if (down) Color.Black else Color.White, fontWeight = FontWeight.SemiBold, fontSize = (unit.value * if (wide) 0.26f else 0.38f).sp, maxLines = 1) }
}

/** Direcional: o dedo escorrega de um lado para o outro sem levantar, e a diagonal aperta dois. */
@Composable
private fun Cross(pad: PadLink, size: Dp, modifier: Modifier) {
    var held by remember { mutableStateOf(emptySet<PadButton>()) }; val view = LocalView.current; val haptic by rememberUpdatedState(pad.profile.haptic)
    fun set(now: Set<PadButton>) {
        if (now == held) return; val was = held; held = now
        if (haptic && (now - was).isNotEmpty()) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        (was - now).forEach { pad.touchButton(it, false) }; (now - was).forEach { pad.touchButton(it, true) }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { set(emptySet()) } }
    Box(
        modifier.size(size).systemGestureExclusion().pointerInput(Unit) {
            val c = this.size.width / 2f
            fun at(p: Offset) {
                val x = p.x - c; val y = p.y - c; if (hypot(x, y) < c * 0.22f) return set(emptySet())
                val far = maxOf(kotlin.math.abs(x), kotlin.math.abs(y)) * 0.42f // cada diagonal ocupa um oitavo da volta
                set(buildSet { if (x < -far) add(PadButton.LEFT); if (x > far) add(PadButton.RIGHT); if (y < -far) add(PadButton.UP); if (y > far) add(PadButton.DOWN) })
            }
            awaitEachGesture {
                val first = awaitFirstDown(requireUnconsumed = false); first.consume(); at(first.position)
                try { while (true) { val e = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break; if (!e.pressed) break; at(e.position); e.consume() } } finally { set(emptySet()) }
            }
        },
    ) {
        for ((b, where, what) in listOf(Triple(PadButton.UP, Alignment.TopCenter, "para cima"), Triple(PadButton.DOWN, Alignment.BottomCenter, "para baixo"), Triple(PadButton.LEFT, Alignment.CenterStart, "para a esquerda"), Triple(PadButton.RIGHT, Alignment.CenterEnd, "para a direita"))) {
            val on = b in held; val turn = when (b) { PadButton.UP -> 0f; PadButton.RIGHT -> 90f; PadButton.DOWN -> 180f; else -> 270f }
            Box(
                Modifier.align(where).size(size * 0.36f).clip(RoundedCornerShape(28)).background(if (on) Color(0xF2FFFFFF) else Color(0xCC15131C)).border(1.5.dp, Color(0xB3FFFFFF), RoundedCornerShape(28))
                    .semantics { contentDescription = "Direcional $what"; role = Role.Button; onClick { set(setOf(b)); view.postDelayed({ set(emptySet()) }, 80); true } },
                contentAlignment = Alignment.Center,
            ) { Icon(QIcons.ChevronUp, null, Modifier.size(size * 0.2f).graphicsLayer { rotationZ = turn }, tint = if (on) Color.Black else Color.White) }
        }
    }
}

@Composable
private fun Stick(pad: PadLink, size: Dp, modifier: Modifier, left: Boolean = true) {
    var at by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier.size(size).systemGestureExclusion().clip(CircleShape).background(Color(0x9915131C)).border(1.5.dp, Color(0x99FFFFFF), CircleShape).semantics { contentDescription = if (left) "Alavanca. Arraste para mover." else "Alavanca direita. Arraste para olhar ou mirar." }
            .pointerInput(Unit) {
                val r = this.size.width / 2f * 0.72f
                fun go(p: Offset) { val d = p - Offset(this.size.width / 2f, this.size.height / 2f); val m = hypot(d.x, d.y); at = if (m > r) d * (1 / m) else d * (1 / r); pad.touchStick(left, at.x, at.y) }
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false); first.consume(); go(first.position)
                    try { while (true) { val c = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break; if (!c.pressed) break; go(c.position); c.consume() } } finally { at = Offset.Zero; pad.touchStick(left, 0f, 0f) }
                }
            },
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.offset { val r = size.toPx() / 2 * 0.55f; IntOffset((at.x * r).roundToInt(), (at.y * r).roundToInt()) }.size(size * 0.42f).background(Color(0xE6FFFFFF), CircleShape)) }
}
