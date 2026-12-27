package com.santiovox.quilproduction.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.games.CompatState
import com.santiovox.quilproduction.games.Game
import com.santiovox.quilproduction.games.GameQuery
import com.santiovox.quilproduction.games.InstallJob
import com.santiovox.quilproduction.games.Shop
import com.santiovox.quilproduction.games.SteamException
import kotlinx.coroutines.launch

/** Filtros que se combinam. Os três primeiros são os que mais se usam: aparecem sempre. */
private enum class Filter(val label: String) { INSTALLED("Neste aparelho"), FAVORITES("Favoritos"), PAD("Com controle"), PLAYABLE("Jogáveis"), HIDDEN("Escondidos") }

@Composable
fun GamesScreen(onGame: (String) -> Unit, onPlay: (String) -> Unit, onSteam: () -> Unit, onConsole: () -> Unit) {
    val c = LocalContext.current; val games = c.container.games; val scope = rememberCoroutineScope()
    val revision by games.store.revision.collectAsState()
    val accounts by games.steam.accountsFlow.collectAsState()
    val account = remember(accounts) { games.steam.active() }
    val jobs by games.installer.jobs.collectAsState()
    val all by produceState<List<Game>?>(null, revision, account?.id) { value = games.store.all(account?.let { "steam:${it.id}" }) }
    var text by rememberSaveable { mutableStateOf("") }; var searching by rememberSaveable { mutableStateOf(false) }
    var filters by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver<Set<Filter>, String>({ s -> s.map { it.name } }, { l -> l.map(Filter::valueOf).toSet() })) { mutableStateOf(emptySet()) }
    var shop by rememberSaveable { mutableStateOf<Shop?>(null) }; var sort by rememberSaveable { mutableStateOf(GameQuery.Sort.TITLE) }
    var syncing by remember { mutableStateOf<String?>(null) }; var problem by remember { mutableStateOf<String?>(null) }
    // aqui em cima, e não na grade: ela só existe depois de a lista ser lida, e aí a posição guardada já teria se perdido
    val place = rememberLazyGridState(); val last = rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }; var menu by remember { mutableStateOf(false) }
    val list = all
    val shown = remember(list, text, filters, shop, sort) {
        list?.let { GameQuery(text, shop, true.takeIf { Filter.INSTALLED in filters }, Filter.FAVORITES in filters, Filter.PAD in filters, null, Filter.HIDDEN in filters, sort).apply(it) }.let { l -> if (Filter.PLAYABLE in filters) l?.filter { it.compat == CompatState.PLAYABLE || it.compat == CompatState.VALIDATED } else l }
    }
    fun sync() {
        val a = account ?: return onSteam(); if (syncing != null) return
        syncing = "Falando com a Steam…"; problem = null
        scope.launch { try { val r = games.steam.sync(a) { syncing = it }; problem = r.warning } catch (e: SteamException) { problem = e.message } finally { syncing = null } }
    }
    // uma vez por dia, sem a pessoa pedir; a lista guardada já está na tela enquanto isso
    LaunchedEffect(account?.id) { if (account?.hasKey == true && System.currentTimeMillis() - account.syncedAt > 24 * 3600_000L) sync() }

    Page("Jogos", arrive = false, actions = {
        if (!list.isNullOrEmpty()) IconButton({ searching = !searching; if (!searching) text = "" }) { Icon(QIcons.Search, "Buscar jogo") }
        if (account != null) IconButton({ sync() }, enabled = syncing == null) { Icon(QIcons.RefreshCw, "Atualizar a biblioteca da Steam") }
        IconButton({ adding = true }) { Icon(QIcons.Plus, "Adicionar jogo") }
        IconButton({ menu = true }) { Icon(QIcons.EllipsisVertical, "Mais opções dos jogos") }
        DropdownMenu(menu, { menu = false }) {
            GameQuery.Sort.entries.forEach { s -> DropdownMenuItem({ Text("Ordenar por ${s.label.lowercase()}") }, { sort = s; menu = false }, trailingIcon = { if (s == sort) Icon(QIcons.Check, "em uso") }) }
            androidx.compose.material3.HorizontalDivider()
            DropdownMenuItem({ Text("Modo console") }, { menu = false; onConsole() })
            DropdownMenuItem({ Text(if (account == null) "Conectar a Steam" else "Conta da Steam") }, { menu = false; onSteam() })
        }
    }) { pad ->
        Column(Modifier.screenPadding(pad, wide = true).fillMaxSize()) {
            syncing?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            problem?.let { Notice(it, Modifier.padding(16.dp, 4.dp), QIcons.TriangleAlert, action = "Fechar") { problem = null } }
            when {
                list == null -> Unit
                list.isEmpty() -> Column(Modifier.fillMaxSize().verticalScrollable()) {
                    JobsList(jobs, Modifier.padding(16.dp, 0.dp))
                    Blank(QIcons.Gamepad2, "Sua estante de jogos", "Traga os jogos que já são seus: uma pasta copiada do PC, um .zip ou .exe, ou a lista da sua conta da Steam com capas e horas jogadas.") {
                        Button({ adding = true }) { Text("Adicionar um jogo") }
                        FilledTonalButton(onSteam) { Text("Conectar a Steam") }
                    }
                }
                else -> {
                    if (searching) OutlinedTextField(text, { text = it.take(80) }, Modifier.fillMaxWidth().padding(16.dp, 4.dp).firstFocus(), singleLine = true, placeholder = { Text("Nome do jogo") }, leadingIcon = { Icon(QIcons.Search, null) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Filter.entries.forEach { f -> FilterChip(f in filters, { filters = if (f in filters) filters - f else filters + f }, { Text(f.label) }) }
                        val shops = remember(list) { list.map { it.shop }.distinct() }
                        if (shops.size > 1) shops.sorted().forEach { s -> FilterChip(shop == s, { shop = if (shop == s) null else s }, { Text(s.label) }) }
                    }
                    GameGrid(shown.orEmpty(), if (text.isBlank() && filters.isEmpty() && shop == null) list.filter { it.installed && it.lastPlayed > 0 && !it.hidden }.maxByOrNull { it.lastPlayed } else null, jobs, list.size, place, last, onGame, onPlay)
                }
            }
        }
    }
    if (adding) AddGameDialog(onDismiss = { adding = false }, onSteam = { adding = false; onSteam() }, onAdded = { adding = false; onGame(it) })
}

@Composable
private fun GameGrid(shown: List<Game>, hero: Game?, jobs: List<InstallJob>, total: Int, state: LazyGridState, last: MutableState<String?>, onGame: (String) -> Unit, onPlay: (String) -> Unit) {
    val visible = jobs.filter { it.state != InstallJob.State.DONE }
    LazyVerticalGrid(
        GridCells.Adaptive((if (sideRail()) 140.dp else 108.dp).grown()), Modifier.fillMaxSize().arrival(), state, PaddingValues(16.dp, 12.dp, 16.dp, 32.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (visible.isNotEmpty()) item("pedidos", { GridItemSpan(maxLineSpan) }) { JobsList(visible) }
        if (hero != null) item("continuar", { GridItemSpan(maxLineSpan) }) { Hero(hero, { onGame(hero.id) }, { onPlay(hero.appId!!) }) }
        item("contagem", { GridItemSpan(maxLineSpan) }) {
            Text(if (shown.size == total) (if (total == 1) "1 título" else "$total títulos") else "${shown.size} de $total títulos", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(shown, { it.id }, contentType = { "jogo" }) { g ->
            CoverTile(g, jobs.firstOrNull { it.gameId == g.id && it.state.live }, Modifier.returnFocus(last.value == g.id).controllerFocus(true) { last.value = g.id }, { onGame(g.id) }, { g.appId?.let(onPlay) ?: onGame(g.id) })
        }
    }
}

@Composable
internal fun rememberCover(url: String, width: Int): androidx.compose.ui.graphics.ImageBitmap? {
    val covers = LocalContext.current.container.games.covers
    val b by produceState(covers.peek(url, width), url, width) { if (value == null) value = covers.get(url, width) }
    return b?.asImageBitmap()
}

/** Sem capa: o nome do jogo, grande, sobre uma cor só dele. */
@Composable
internal fun TitleArt(title: String, modifier: Modifier) {
    val hue = ((title.hashCode().toLong() and 0x7fffffff) % 360).toFloat()
    Box(modifier.background(Color.hsv(hue, 0.42f, 0.38f)).padding(12.dp), contentAlignment = Alignment.BottomStart) {
        Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge, maxLines = 5, overflow = TextOverflow.Ellipsis)
    }
}

/** Um jogo na estante. Toque abre a ficha; toque longo (ou Menu no controle) joga direto se ele está no aparelho. */
@Composable
private fun CoverTile(g: Game, job: InstallJob?, modifier: Modifier, onOpen: () -> Unit, onLong: () -> Unit) {
    val art = rememberCover(g.cover, 300)
    val where = when { job != null -> job.state.label; g.installed -> "neste aparelho"; else -> null }
    Column(
        modifier.clip(MaterialTheme.shapes.medium).menuKey(onLong).combinedClickable(onClick = onOpen, onLongClick = onLong, onLongClickLabel = if (g.installed) "Jogar" else "Ver a ficha")
            .semantics(mergeDescendants = true) { contentDescription = listOfNotNull(g.title, where, "favorito".takeIf { g.favorite }).joinToString(", ") },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(MaterialTheme.shapes.medium)) {
            if (art != null) Image(art, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else TitleArt(g.title, Modifier.fillMaxSize())
            if (job != null) Box(Modifier.fillMaxSize().background(Color(0x99000000)), Alignment.Center) { Ring(if (job.total > 0) job.done.toFloat() / job.total else null, size = 64.dp, color = Color.White) { Text(if (job.total > 0) "${job.done * 100 / job.total}%" else "…", color = Color.White, style = MaterialTheme.typography.labelMedium) } }
            if (g.favorite) Icon(QIcons.Heart, null, Modifier.align(Alignment.TopEnd).padding(8.dp).size(28.dp).background(Color(0xB3000000), CircleShape).padding(6.dp), tint = Color.White)
        }
        Column(Modifier.padding(4.dp, 8.dp, 4.dp, 6.dp).heightIn(min = 40.dp)) {
            Text(g.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (where != null) StatusTag(if (g.compat.rank >= CompatState.STARTED.rank) g.compat.label else where.replaceFirstChar { it.uppercase() }, compatColor(g.compat), Modifier.padding(top = 2.dp))
        }
    }
}

@Composable
internal fun compatColor(s: CompatState): Color = LocalStatusColors.current.let { c -> when (s) { CompatState.PLAYABLE, CompatState.VALIDATED -> c.good; CompatState.BROKEN -> c.bad; CompatState.STARTED, CompatState.MENU -> c.info; CompatState.REMOTE -> c.warn; else -> c.quiet } }

/** O último jogo aberto neste aparelho, com a arte larga dele e o botão de voltar a jogar. */
@Composable
private fun Hero(g: Game, onOpen: () -> Unit, onPlay: () -> Unit) {
    val art = rememberCover(g.hero, 1000)
    Surface(onOpen, Modifier.fillMaxWidth().heightIn(min = 180.dp).semantics { contentDescription = "Continuar ${g.title}" }, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Box {
            if (art != null) { Image(art, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop); Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color(0x33000000), Color(0xE6000000))))) }
            val ink = if (art != null) Color.White else MaterialTheme.colorScheme.onSurface
            Column(Modifier.align(Alignment.BottomStart).padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(g.title, Modifier.widthIn(max = 560.dp), color = ink, style = MaterialTheme.typography.headlineMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(played(g), color = ink, style = MaterialTheme.typography.bodyMedium)
                Button(onPlay, Modifier.padding(top = 6.dp)) { Icon(QIcons.Play, null, Modifier.size(18.dp)); Text("Continuar", Modifier.padding(start = 8.dp)) }
            }
        }
    }
}

internal fun played(g: Game): String {
    val h = if (g.minutes >= 60) "${g.minutes / 60} h jogadas" else if (g.minutes > 0) "${g.minutes} min jogados" else null
    val l = g.lastPlayed.takeIf { it > 0 }?.let { "última vez " + ago(it).toString().replaceFirstChar { x -> x.lowercase() } }
    return listOfNotNull(h, l).joinToString(" · ").ifEmpty { "Ainda não jogado" }.replaceFirstChar { it.uppercase() }
}

/** Instalações em andamento, paradas ou com erro. */
@Composable
internal fun JobsList(jobs: List<InstallJob>, modifier: Modifier = Modifier) {
    val installer = LocalContext.current.container.games.installer; var password by remember { mutableStateOf<InstallJob?>(null) }
    val list = jobs.filter { it.state != InstallJob.State.DONE }; if (list.isEmpty()) return
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        list.forEach { j ->
            Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val part = if (j.total > 0) j.done.toFloat() / j.total else null
                    Ring(part, size = 52.dp, label = "Instalação de ${j.title}") { Text(part?.let { "${(it * 100).toInt()}" } ?: "…", style = MaterialTheme.typography.labelMedium) }
                    Column(Modifier.weight(1f)) {
                        Text(j.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(j.note.ifEmpty { j.state.label + if (j.total > 0) " · ${bytes(j.done)} de ${bytes(j.total)}" else if (j.done > 0) " · ${bytes(j.done)}" else "" }, style = MaterialTheme.typography.bodySmall, color = if (j.state == InstallJob.State.FAILED) LocalStatusColors.current.bad else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (j.state.live) IconButton({ installer.pause(j.id) }) { Icon(QIcons.Pause, "Pausar a instalação de ${j.title}") }
                    else {
                        IconButton({ if (j.note == com.santiovox.quilproduction.games.GameInstaller.PASSWORD) password = j else installer.resume(j.id) }) { Icon(QIcons.Play, "Continuar a instalação de ${j.title}") }
                        IconButton({ installer.discard(j.id) }) { Icon(QIcons.X, "Desistir da instalação de ${j.title}") }
                    }
                }
            }
        }
    }
    password?.let { j -> var typed by remember { mutableStateOf("") }
        AlertDialog({ password = null }, { TextButton({ installer.resume(j.id, typed); password = null }, enabled = typed.isNotEmpty()) { Text("Continuar") } }, dismissButton = { TextButton({ password = null }) { Text("Cancelar") } },
            title = { Text("Senha do pacote") }, text = { OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("Senha") }, visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation()) })
    }
}

@Composable internal fun Modifier.verticalScrollable() = verticalScroll(rememberScrollState())
