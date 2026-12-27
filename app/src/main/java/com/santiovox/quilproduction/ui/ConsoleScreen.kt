package com.santiovox.quilproduction.ui

import android.app.Activity
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppPlace
import com.santiovox.quilproduction.games.Game
import com.santiovox.quilproduction.pad.PadButton
import com.santiovox.quilproduction.pad.PadKind
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Date

/** Um cartaz do modo console: um jogo da estante ou um app qualquer. */
internal class Poster(val app: AppEntity?, val game: Game?) {
    val id get() = game?.id ?: app!!.id; val title get() = game?.title ?: app!!.name; val at get() = maxOf(app?.lastOpenedAt ?: 0, game?.lastPlayed ?: 0)
}

/** As listas do modo console, na ordem; as vazias somem. Pura (testada na JVM). */
internal fun consoleRows(apps: List<AppEntity>, games: List<Game>, places: List<AppPlace>): List<Pair<String, List<Poster>>> {
    val byApp = games.filter { it.appId != null }.associateBy { it.appId }; val starred = places.filter { it.favorite }.map { it.appId }.toSet()
    val all = apps.map { Poster(it, byApp[it.id]) }; val shelf = games.filter { !it.hidden }
    return listOf(
        "Continuar" to all.filter { it.at > 0 }.sortedByDescending { it.at }.take(20),
        "Jogos" to (all.filter { it.game?.hidden == false } + shelf.filter { it.appId == null }.map { Poster(null, it) }).sortedWith(compareBy({ it.app == null }, { it.title.lowercase() })),
        "Favoritos" to all.filter { it.id in starred || it.app!!.id in starred || it.game?.favorite == true }.sortedBy { it.title.lowercase() },
        "Apps" to all.filter { it.game == null }.sortedBy { it.title.lowercase() },
    ).filter { it.second.isNotEmpty() }
}

/**
 * Modo console (AD-21): tela inteira, cartazes grandes, tudo com o controle, sem encostar na tela. Quem volta de um jogo encontra o foco nele.
 * Toque, teclado e mouse também servem.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConsoleScreen(onPlay: (String) -> Unit, onGame: (String) -> Unit, onApp: (String) -> Unit, onBack: () -> Unit) = QuilTheme(over = true) {
    val c = LocalContext.current; val k = c.container; val scope = rememberCoroutineScope(); val input = LocalInputModeManager.current
    val apps by k.apps.collectAsState(); val places by remember { k.library.places() }.collectAsState(initial = emptyList()); val revision by k.games.store.revision.collectAsState()
    val games by produceState<List<Game>?>(null, revision) { value = k.games.store.all(k.games.steam.active()?.let { "steam:${it.id}" }) }
    var at by rememberSaveable { mutableStateOf("Continuar") }; var last by rememberSaveable { mutableStateOf<String?>(null) }; var resumed by remember { mutableIntStateOf(0) }
    val pads = rememberPads(); val names = pads.firstOrNull()?.kind ?: PadKind.XBOX; val touch = remember { c.packageManager.hasSystemFeature("android.hardware.touchscreen") }
    LifecycleResumeEffect(Unit) { resumed++; onPauseOrDispose { } }
    DisposableEffect(Unit) {
        val w = (c as? Activity)?.window; val bars = w?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; bars?.hide(WindowInsetsCompat.Type.systemBars()); onDispose { bars?.show(WindowInsetsCompat.Type.systemBars()) }
    }
    val rows = remember(apps, games, places) { val a = apps; val g = games; if (a == null || g == null) null else consoleRows(a, g, places) }
    val row = rows?.let { r -> r.firstOrNull { it.first == at } ?: r.firstOrNull() }; val list = row?.second.orEmpty(); val here = list.firstOrNull { it.id == last } ?: list.firstOrNull()
    val state = rememberLazyListState(); val me = remember { FocusRequester() }
    // Volta de um jogo, troca de lista ou chegada: o cartaz certo aparece e recebe o foco, sem depender da primeira seta.
    LaunchedEffect(resumed, row?.first, list.isEmpty(), pads.isEmpty()) {
        val i = list.indexOfFirst { it.id == here?.id }; if (i < 0) return@LaunchedEffect; state.scrollToItem(i)
        if (pads.isEmpty() && touch && input.inputMode != InputMode.Keyboard) return@LaunchedEffect
        repeat(60) { withFrameNanos {}; if (input.requestInputMode(InputMode.Keyboard) && runCatching { me.requestFocus() }.getOrDefault(false)) return@LaunchedEffect }
    }
    fun step(n: Int) { val r = rows ?: return; if (r.isEmpty()) return; at = r[(r.indexOfFirst { it.first == row?.first } + n + r.size) % r.size].first; last = null }
    fun open(p: Poster) { last = p.id; p.app?.let { onPlay(it.id) } ?: onGame(p.id) }
    fun more(p: Poster) { last = p.id; if (p.game != null) onGame(p.game.id) else onApp(p.app!!.id) }
    fun star(p: Poster) { scope.launch { if (p.game != null) k.games.store.setFavorite(p.game.id, !p.game.favorite) else p.app?.let { a -> k.library.setFavorite(listOf(a.id), places.none { it.appId == a.id && it.favorite }) } } }
    val art = here?.game?.hero?.takeIf { it.isNotEmpty() }?.let { rememberCover(it, 1400) }
    // sem arte própria, a cor do jogo escolhido acende o alto da tela
    val tint by androidx.compose.animation.animateColorAsState(here?.let { Color.hsv(((it.title.hashCode().toLong() and 0x7fffffff) % 360).toFloat(), 0.55f, 0.36f) } ?: Color(0xFF17141F), androidx.compose.animation.core.tween(350), label = "fundo")
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint, Color(0xFF0B0A10)))).onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (e.key) { Key.Tab -> { step(if (e.isShiftPressed) -1 else 1); true }; Key.ButtonY -> { here?.let(::more); true }; Key.ButtonX -> { here?.let(::star); true }; else -> false }
    }) {
        Crossfade(art) { a -> if (a != null) Box { Image(a, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop); Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0x800B0A10), Color(0x400B0A10), Color(0xF20B0A10))))) } }
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.displayCutout)) {
            val maxWidth = maxWidth; val short = maxHeight < 420.dp; val tall = (maxHeight * 0.44f).coerceAtMost(380.dp).coerceAtMost(maxWidth * 0.9f); val side = if (maxWidth > 700.dp) 40.dp else 20.dp
            Column(Modifier.fillMaxSize().padding(vertical = if (short) 10.dp else 22.dp)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                        rows?.forEach { (name, _) -> val on = name == row?.first
                            TextButton({ at = name; last = null }, Modifier.semantics { if (on) contentDescription = "$name, lista aberta" }) { Text(name, style = MaterialTheme.typography.titleMedium, fontWeight = if (on) FontWeight.Bold else FontWeight.Normal, color = Color.White.copy(alpha = if (on) 1f else 0.7f)) } }
                    }
                    if (maxWidth > 480.dp) Clock(); IconButton(onBack) { Icon(QIcons.X, "Sair do modo console", tint = Color.White) }
                }
                Spacer(Modifier.weight(1f))
                if (rows != null && here == null) Blank(QIcons.Gamepad2, "Nada para abrir ainda", "Saia do modo console e toque em Importar para trazer um app ou um jogo.") { Button(onBack, Modifier.firstFocus()) { Text("Sair") } }
                here?.let { p ->
                    Column(Modifier.padding(horizontal = side)) {
                        Text(p.title, color = Color.White, style = if (short) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall, maxLines = if (short) 1 else 2, overflow = TextOverflow.Ellipsis)
                        Text(if (p.game != null) (if (p.app == null) "Ainda não está neste aparelho" else played(p.game)) else p.app?.lastOpenedAt?.let { "Aberto ${ago(it)}" } ?: "Nunca aberto", color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodyLarge)
                    }
                    LazyRow(Modifier.padding(vertical = if (short) 8.dp else 18.dp), state, PaddingValues(horizontal = side), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        itemsIndexed(list, { _, x -> x.id }) { _, x -> PosterCard(x, tall, Modifier.then(if (x.id == here.id) Modifier.focusRequester(me) else Modifier).controllerFocus(true) { last = x.id }, { open(x) }, { more(x) }) }
                    }
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = side), Arrangement.spacedBy(18.dp), Arrangement.spacedBy(6.dp)) {
                        Hint(names.name(PadButton.A), if (p.app == null) "Ver a ficha" else if (p.game != null) "Jogar" else "Abrir"); Hint(names.name(PadButton.Y), "Detalhes")
                        Hint(names.name(PadButton.X), if (p.game?.favorite == true || places.any { it.favorite && it.appId == p.app?.id }) "Tirar dos favoritos" else "Favorito"); Hint(names.name(PadButton.L1) + " " + names.name(PadButton.R1), "Trocar de lista"); Hint(names.name(PadButton.B), "Sair")
                        if (!short) Hint(names.name(PadButton.SELECT) + " + " + names.name(PadButton.START), "Central, dentro de um app")
                    }
                }
            }
        }
    }
}

@Composable
private fun Clock() { var t by remember { mutableStateOf(Date()) }; LaunchedEffect(Unit) { while (true) { t = Date(); delay(10_000) } }; val c = LocalContext.current; Text(android.text.format.DateFormat.getTimeFormat(c).format(t), Modifier.padding(horizontal = 8.dp), color = Color.White, style = MaterialTheme.typography.titleMedium) }

@Composable
private fun Hint(button: String, does: String) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Box(Modifier.background(Color(0x33FFFFFF), CircleShape).padding(10.dp, 4.dp), Alignment.Center) { Text(button, color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
    Text(does, color = Color.White, style = MaterialTheme.typography.labelLarge)
}

@Composable
private fun PosterCard(p: Poster, height: Dp, modifier: Modifier, onOpen: () -> Unit, onMore: () -> Unit) {
    val art = p.game?.cover?.takeIf { it.isNotEmpty() }?.let { rememberCover(it, 400) }
    Box(modifier.size(height * 2 / 3, height).clip(MaterialTheme.shapes.medium).combinedClickable(onClickLabel = "Abrir", onLongClickLabel = "Detalhes", onLongClick = onMore, onClick = onOpen).semantics(mergeDescendants = true) { contentDescription = p.title }) {
        when {
            art != null -> Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            p.game != null || p.app == null -> TitleArt(p.title, Modifier.fillMaxSize())
            else -> Column(Modifier.fillMaxSize().background(Color(0x40000000)).padding(12.dp), Arrangement.SpaceBetween, Alignment.CenterHorizontally) {
                Spacer(Modifier.height(4.dp)); AppIcon(p.app, size = (height * 0.34f)); Text(p.title, Modifier.width(height * 0.6f), color = Color.White, style = MaterialTheme.typography.titleSmall, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}
