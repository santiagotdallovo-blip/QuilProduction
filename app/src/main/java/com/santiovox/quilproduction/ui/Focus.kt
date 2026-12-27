package com.santiovox.quilproduction.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.widget.Toast
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.ViewCompat
import com.santiovox.quilproduction.window.GuideGesture
import com.santiovox.quilproduction.window.Uncovered
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Quem já desenha o próprio contorno (os cards da tela inicial) avisa aqui, para não ficarem dois. */
internal class FocusRing { var own by mutableStateOf<Any?>(null); var band: Band? = null }

/** Onde começa o que se vê de uma lista que passa por trás da barra do título. */
internal class Band { var at: LayoutCoordinates? = null; var under = 0f; fun top() = at?.takeIf { it.isAttached }?.let { it.localToRoot(Offset.Zero).y + under } }

/** A barra do título cobre a lista que rola por trás dela, e nenhum recorte conta isso ao contorno: enquanto o foco está aqui dentro, ele para na barra. */
@Composable
internal fun Modifier.underBar(pad: PaddingValues): Modifier {
    val ring = LocalFocusRing.current; val band = remember { Band() }; band.under = with(androidx.compose.ui.platform.LocalDensity.current) { pad.calculateTopPadding().toPx() }
    DisposableEffect(ring) { onDispose { if (ring.band === band) ring.band = null } }
    return onGloballyPositioned { band.at = it }.onFocusChanged { if (it.hasFocus) ring.band = band else if (ring.band === band) ring.band = null }
}
internal val LocalFocusRing = staticCompositionLocalOf { FocusRing() }

/** A janela que já tem contorno: uma tela com tema próprio (o modo console) dentro dela não desenha um segundo. */
internal val LocalOutlined = staticCompositionLocalOf<android.view.View?> { null }

/** Contorno claro em volta do que está com o foco dentro deste elemento. Só com controle, teclado ou TV: com o dedo não aparece. */
@Composable
internal fun Modifier.focusOutline(ring: FocusRing? = null, floating: Boolean = false): Modifier {
    val ink = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    // com um diálogo por cima, o contorno é só o dele; o dele nasce na composição da tela de trás, por isso o aviso [floating]
    val front = floating || LocalWindowInfo.current.isWindowFocused
    var root by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var area by remember { mutableStateOf<Rect?>(null) }
    val view = LocalView.current
    // o Compose 1.12 deixou de avisar quando o foco muda de lugar: mudar de foco sempre redesenha a tela, e é aí que se pergunta onde ele está
    if (keys) DisposableEffect(view) {
        val at = android.graphics.Rect(); val last = android.graphics.Rect(); var seen: Rect? = null
        val look = android.view.ViewTreeObserver.OnPreDrawListener {
            val r = root?.takeIf { it.isAttached }
            area = if (r == null || !view.hasFocus()) null else {
                view.getFocusedRect(at)
                // esse lugar não considera a rolagem: sem o recorte, o contorno de um botão que já saiu ficava desenhado sobre o título da tela
                if (at != last) { last.set(at); seen = (view as? androidx.compose.ui.node.RootForTest)?.semanticsOwner?.unmergedRootSemanticsNode?.focused()?.boundsInRoot }
                seen?.let { v -> if (!at.intersect(kotlin.math.floor(v.left).toInt(), kotlin.math.floor(v.top).toInt(), kotlin.math.ceil(v.right).toInt(), kotlin.math.ceil(v.bottom).toInt())) { area = null; return@OnPreDrawListener true } }
                ring?.band?.top()?.let { y -> if (at.top < y) at.top = kotlin.math.ceil(y).toInt(); if (at.top >= at.bottom) { area = null; return@OnPreDrawListener true } }
                val o = r.localPositionOf(r.findRootCoordinates(), Offset(at.left.toFloat(), at.top.toFloat()))
                // o corte: o que rolou para fora deste elemento não ganha contorno; o que tem o foco pode estar em outra parte da tela
                Rect(o, Size(at.width().toFloat(), at.height().toFloat())).takeIf { it.right > 0 && it.bottom > 0 && it.left < r.size.width && it.top < r.size.height }
            }
            true
        }
        view.viewTreeObserver.addOnPreDrawListener(look)
        onDispose { view.viewTreeObserver.removeOnPreDrawListener(look) }
    }
    return onGloballyPositioned { root = it }
        .drawWithContent {
            drawContent()
            val a = area
            if (keys && front && ring?.own == null && a != null && a.width > 0f && a.height > 0f) {
                val gap = 3.dp.toPx(); val line = 2.5.dp.toPx(); val edge = line / 2
                val l = (a.left - gap).coerceAtLeast(edge); val t = (a.top - gap).coerceAtLeast(edge); val r = (a.right + gap).coerceAtMost(size.width - edge); val b = (a.bottom + gap).coerceAtMost(size.height - edge)
                if (r > l && b > t) drawRoundRect(ink, Offset(l, t), Size(r - l, b - t), CornerRadius(minOf(14.dp.toPx(), (b - t) / 2)), Stroke(line))
            }
        }
}

private fun androidx.compose.ui.semantics.SemanticsNode.focused(): androidx.compose.ui.semantics.SemanticsNode? =
    if (config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Focused) { null } == true) this else children.firstNotNullOfOrNull { it.focused() }

/**
 * Onde o foco começa numa tela com controle ou teclado: no conteúdo, não na seta de voltar nem numa busca (o teclado subiria sozinho). Quem sai do
 * conteúdo e volta encontra o item em que estava. A espera é maior que a de [firstFocus] porque a lista pode chegar depois da tela.
 */
@Composable
internal fun Modifier.arrival(on: Boolean = true): Modifier = if (on) firstFocus(frames = 90).focusRestorer().focusGroup() else this

/**
 * Recebe o foco quando a tela aparece ou [key] muda, para o OK do controle remoto ter o que apertar. No modo de toque não faz nada; se a pessoa
 * passar a usar as setas com a tela aberta, começa por aqui.
 */
@Composable
internal fun Modifier.firstFocus(key: Any? = Unit, frames: Int = 20): Modifier {
    val me = remember { FocusRequester() }
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    LaunchedEffect(key, keys) {
        if (keys) repeat(frames) { // o elemento só aceita foco depois de medido
            withFrameNanos {}
            if (runCatching { me.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    return focusRequester(me)
}

/** Numa lista ou grade: o item em que a pessoa estava ([mine]) recebe o foco de volta quando a tela reaparece, com controle ou teclado. */
@Composable
internal fun Modifier.returnFocus(mine: Boolean): Modifier {
    val me = remember { FocusRequester() }; val mode = LocalInputModeManager.current
    LaunchedEffect(Unit) {
        // a troca de telas dura alguns quadros e a que sai ainda pode puxar o foco: insiste até ele ficar
        if (mine && mode.inputMode == InputMode.Keyboard) repeat(24) { withFrameNanos {}; runCatching { me.requestFocus() } }
    }
    return focusRequester(me)
}

/**
 * As setas também leem: onde não há o que focar (um texto, um gráfico), elas rolam a página em vez de pular para fora dela. Sem isto, com controle ou na
 * TV, o que ficava acima do primeiro botão ou abaixo do último nunca aparecia. Só depois de a página chegar ao fim o foco sai para a barra de cima.
 */
@Composable
internal fun Modifier.arrowsScroll(): Modifier {
    val focus = LocalFocusManager.current; val view = LocalView.current; val scope = rememberCoroutineScope(); val s = remember { ArrowScroll() }
    return nestedScroll(s).onKeyEvent { e ->
        val up = e.key == Key.DirectionUp
        if (e.type != KeyEventType.KeyDown || !up && e.key != Key.DirectionDown || e.isCtrlPressed || e.isShiftPressed || e.isAltPressed || e.isMetaPressed) return@onKeyEvent false
        val way = if (up) FocusDirection.Up else FocusDirection.Down
        s.holding = true; s.leaving = false
        val moved = focus.moveFocus(way); s.holding = false
        if (!moved || s.leaving) scope.launch {
            s.scrolled = 0f; val code = if (up) android.view.KeyEvent.KEYCODE_PAGE_UP else android.view.KeyEvent.KEYCODE_PAGE_DOWN
            for (a in intArrayOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP)) view.dispatchKeyEvent(android.view.KeyEvent(a, code))
            repeat(4) { withFrameNanos {} }
            if (s.scrolled == 0f && s.leaving) focus.moveFocus(way)
        }
        true
    }.focusProperties { onExit = { if (s.holding && (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down)) { s.leaving = true; cancelFocusChange() } } }.focusGroup()
}

/** Um texto comprido que se pode selecionar recebe o foco inteiro, como um item só: com ele em foco, as setas rolam [list]. */
@Composable
internal fun Modifier.arrowsRead(list: androidx.compose.foundation.lazy.LazyListState): Modifier {
    val scope = rememberCoroutineScope()
    return onKeyEvent { e ->
        val way = if (e.key == Key.DirectionDown && list.canScrollForward) 0.8f else if (e.key == Key.DirectionUp && list.canScrollBackward) -0.8f else 0f
        if (way == 0f || e.type != KeyEventType.KeyDown) false else { scope.launch { list.animateScrollBy(way * list.layoutInfo.viewportSize.height) }; true }
    }
}

private class ArrowScroll : NestedScrollConnection {
    var holding = false; var leaving = false; var scrolled = 0f
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset { scrolled += abs(consumed.y); return Offset.Zero }
}

/**
 * Com controle, teclado ou controle remoto, o teclado da tela só sobe quando a pessoa confirma no campo: passar por ele com as setas (ou chegar a uma tela que
 * começa por um campo) não cobre a tela. Com o dedo nada muda. Vale para a janela principal; num diálogo o campo é o assunto, e o teclado sobe logo.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TypeOnConfirm(content: @Composable () -> Unit) {
    val view = LocalView.current; val modes = LocalInputModeManager.current; val keyboard = LocalSoftwareKeyboardController.current; val scope = rememberCoroutineScope()
    val gate = remember { arrayOfNulls<CompletableDeferred<Unit>>(1) }
    val wait = remember(view) {
        PlatformTextInputInterceptor { request, next ->
            if (next.view === view && modes.inputMode == InputMode.Keyboard) { val g = CompletableDeferred<Unit>(); gate[0] = g; try { g.await() } finally { if (gate[0] === g) gate[0] = null } }
            next.startInputMethod(request)
        }
    }
    InterceptPlatformTextInput(wait) {
        Box(Modifier.onPreviewKeyEvent { e ->
            val g = gate[0]
            if (g == null || e.key != Key.DirectionCenter && e.key != Key.Enter && e.key != Key.NumPadEnter && e.key != Key.ButtonA) return@onPreviewKeyEvent false
            if (e.type == KeyEventType.KeyDown) { g.complete(Unit); scope.launch { repeat(2) { withFrameNanos {} }; keyboard?.show() } }
            true
        }, propagateMinConstraints = true) { content() }
    }
}

/** O que recebe o foco aparece inteiro, com um respiro para se ver o que vem depois. O padrão das TVs põe o item a 30% da altura, e escondia o começo de cada tela. */
internal val Peek = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val air = minOf(containerSize * 0.08f, ((containerSize - size) / 2).coerceAtLeast(0f)); val end = offset + size
        return when {
            offset >= air && end <= containerSize - air -> 0f
            size + 2 * air > containerSize -> if (offset < 0 && end > containerSize) 0f else if (abs(offset) < abs(end - containerSize)) offset else end - containerSize
            offset < air -> offset - air
            else -> end - containerSize + air
        }
    }
}

/**
 * Para o botão que AUTORIZA num diálogo que um app pode abrir quando quiser: nos primeiros instantes de cada pedido o aperto não vale. Sem isto um
 * app pediria no meio de um jogo e o próximo toque ou botão A, já a caminho, seria um "sim". O foco inicial desses diálogos fica no "não" ([firstFocus]).
 *
 * Conta de quando o pedido ficou NA TELA até quando a pessoa APERTOU ([Modifier.deliberate], no próprio botão). Num aparelho lento os dois ficam
 * longe da montagem do diálogo e da hora em que o app processa o toque: na TV o 1º quadro levou 1,3 s, e um toque dado antes dele era aceito.
 * Também não vale o toque que atravessou a janela de outro app ([Uncovered]).
 */
internal class Deliberate {
    internal var shownAt = Long.MAX_VALUE
    internal var pressedAt = 0L // 0 = sem toque nem tecla (leitor de tela): vale a hora do clique
    internal var through = false
    internal var covered: () -> Unit = {}
    operator fun invoke(now: Long = SystemClock.uptimeMillis(), action: () -> Unit) {
        val at = if (pressedAt > 0) pressedAt else now; val blind = through
        pressedAt = 0; through = false
        if (blind) covered() else if (deliberate(shownAt, at)) action()
    }
}

@Composable
internal fun rememberDeliberate(request: Any): Deliberate = remember(request) { Deliberate() }

/** Obrigatório no botão que usa o [guard]: sem ele o pedido nunca consta como mostrado, e o botão não autoriza nada. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun Modifier.deliberate(guard: Deliberate): Modifier = composed {
    val context = LocalView.current.context
    Uncover()
    guard.covered = { Toast.makeText(context, "Outro app está desenhando por cima desta pergunta. Tire-o da tela e toque de novo.", Toast.LENGTH_LONG).show() }
    LaunchedEffect(guard) {
        repeat(2) { withFrameNanos { } } // o 2º só começa depois de o 1º, com o pedido, ter sido desenhado
        if (guard.shownAt == Long.MAX_VALUE) guard.shownAt = SystemClock.uptimeMillis()
    }
    pointerInteropFilter { e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) guard.through = Uncovered.through(e); false }.pointerInput(guard) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.changedToDownIgnoreConsumed() }?.let { guard.pressedAt = it.uptimeMillis }
        }
    }.onPreviewKeyEvent {
        if (it.type == KeyEventType.KeyDown) guard.pressedAt = it.nativeKeyEvent.downTime // botão segurado desde antes: conta de quando começou
        false
    }
}

internal fun deliberate(shownAt: Long, now: Long) = now - shownAt >= 700

/** Enquanto isto estiver na composição, nada é desenhado por cima da janela onde ela está. */
@Composable
internal fun Uncover() {
    val view = LocalView.current
    DisposableEffect(view) { val hold = Uncovered.hold(view); onDispose { hold.close() } }
}

/**
 * O AlertDialog do Material com o contorno de foco e que encolhe com o teclado: sem isso, num formulário comprido os botões ficavam atrás dele.
 * Mesmo nome de propósito: neste pacote, um diálogo novo já nasce certo. Com mais de um campo, o conteúdo precisa rolar (`verticalScroll`).
 */
@Composable
internal fun AlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) = androidx.compose.material3.AlertDialog(
    onDismissRequest, { Uncover(); confirmButton() }, modifier.imePadding().focusOutline(floating = true).guideKey(), dismissButton, null, title, text,
    properties = DialogProperties(decorFitsSystemWindows = false),
)

/** O DropdownMenu do Material com o contorno de foco. */
@Composable
internal fun DropdownMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    androidx.compose.material3.DropdownMenu(expanded, onDismissRequest, Modifier.focusOutline(floating = true).guideKey(), content = content)

/**
 * O botão Xbox com um diálogo ou menu na frente. A janela deles é outra: a tecla não passava pela atividade e o Android a convertia em "ir para a tela
 * inicial", tirando a pessoa do Quil. Todo diálogo ou menu que não use os dois acima precisa disto.
 */
internal fun Modifier.guideKey(): Modifier = composed {
    val view = LocalView.current
    DisposableEffect(view) {
        val guide = GuideGesture.over(view.context)
        val keys = ViewCompat.OnUnhandledKeyEventListenerCompat { _, e -> guide?.onKey(e) == true }
        ViewCompat.addOnUnhandledKeyEventListener(view, keys)
        onDispose { ViewCompat.removeOnUnhandledKeyEventListener(view, keys) }
    }
    this
}

/** O botão Menu (≡) do controle, do controle remoto ou do teclado abre as ações do item em foco, como segurar o OK. */
internal fun Modifier.menuKey(open: () -> Unit): Modifier =
    onKeyEvent { e -> (e.key == Key.Menu || e.key == Key.ButtonStart).also { if (it && e.type == KeyEventType.KeyUp) open() } }

/** O botão direito do mouse (DeX, tablet com mouse, Chromebook) abre as ações do item, como o toque longo. */
internal fun Modifier.rightClick(open: () -> Unit): Modifier = this.pointerInput(open) {
    awaitPointerEventScope { while (true) { val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial); if (e.type == androidx.compose.ui.input.pointer.PointerEventType.Press && e.buttons.isSecondaryPressed) { e.changes.forEach { it.consume() }; open() } } }
}

/** Uma coluna no meio da tela, da largura de uma leitura. */
internal fun Modifier.reading(): Modifier = fillMaxWidth().wrapContentWidth(androidx.compose.ui.Alignment.CenterHorizontally).widthIn(max = 880.dp).fillMaxWidth()

/**
 * O conteúdo de um Scaffold que também recua para o teclado, sem somar duas vezes a barra de navegação. Em tela larga (tablet, DeX, TV) as listas e os
 * formulários ficam numa coluna no meio, do tamanho de uma leitura; [wide] é para grades, que usam a largura toda.
 */
@Composable
internal fun Modifier.screenPadding(inside: PaddingValues, wide: Boolean = false): Modifier =
    padding(inside).consumeWindowInsets(inside).imePadding().then(if (wide) Modifier else Modifier.reading())
