@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.draw.clip
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import com.santiovox.quilproduction.data.FolderEntity
import com.santiovox.quilproduction.data.LibraryView
import kotlinx.coroutines.launch
import androidx.compose.foundation.combinedClickable
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.TileSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun HomeScreen(
    apps: List<AppEntity>,
    loading: Boolean,
    editing: Boolean,
    onToggleEditing: () -> Unit,
    onImport: () -> Unit,
    onOpen: (AppEntity) -> Unit,
    onDetails: (AppEntity) -> Unit,
    onResize: (AppEntity) -> Unit,
    onGo: (String) -> Unit,
) {
    val homeContext = LocalContext.current
    val diagnostics = homeContext.container.diagnostics
    val library = homeContext.container.library
    val scope = rememberCoroutineScope()
    val revision by diagnostics.revision.collectAsState()
    val openErrors by produceState(0, revision) {
        value = withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { diagnostics.counts().optInt("openErrors") }.getOrDefault(0) }
    }
    var menu by remember { mutableStateOf(false) }
    // V5 item 11: ordem e filtro por data (criação declarada, primeira instalação, última atualização); mover cards só na ordem manual
    val viewStore = remember { HomeViewStore(homeContext) }
    var view by remember { mutableStateOf(viewStore.load()) }
    var datesDialog by remember { mutableStateOf(false) }
    // V5 M-24: pastas, favoritos, busca e forma de ver
    val tv = remember { isTelevision(homeContext) }
    var layout by remember { mutableStateOf(viewStore.layout(tv)) }
    var density by remember { mutableStateOf(viewStore.density()) }
    var layoutDialog by remember { mutableStateOf(false) }
    val folders by remember { library.folders() }.collectAsState(emptyList())
    val places by remember { library.places() }.collectAsState(emptyList())
    var folderId by rememberSaveable { mutableStateOf<String?>(null) }
    var shelf by rememberSaveable { mutableStateOf(LibraryView.Shelf.HERE) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = SelectionSaver) { mutableStateOf(emptySet<String>()) }
    var folderDialog by remember { mutableStateOf<FolderEdit?>(null) }
    var folderError by remember { mutableStateOf<String?>(null) }
    var moveApps by remember { mutableStateOf<Set<String>?>(null) }
    var moveFolder by remember { mutableStateOf<FolderEntity?>(null) }
    var deleteFolder by remember { mutableStateOf<FolderEntity?>(null) }
    val byApp = remember(places) { places.associateBy { it.appId } }
    // a pasta aberta foi excluída (ou veio de outro backup): volta para o Início em vez de mostrar uma tela vazia
    val here = folderId?.takeIf { id -> folders.isEmpty() || folders.any { it.id == id } }
    val activeQuery = if (searching) query else ""
    // no modo Editar a ordem é a manual, sem filtro: é ela que se está arrumando
    val contents = remember(apps, folders, places, here, activeQuery, shelf, view, editing) {
        if (editing) LibraryView.contents(apps, folders, places, here, "", LibraryView.Shelf.HERE, AppDates.View())
        else LibraryView.contents(apps, folders, places, here, activeQuery, shelf, view)
    }
    val shown = contents.apps
    fun library(action: suspend () -> Unit) {
        scope.launch {
            runCatching { action() }.onFailure { e ->
                if (folderDialog != null) folderError = e.message else android.widget.Toast.makeText(homeContext, e.message ?: "Não foi possível", android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }
    fun move(app: AppEntity, delta: Int) {
        val ids = shown.map { it.id }
        val target = ids.getOrNull(ids.indexOf(app.id) + delta) ?: return
        library { library.reorder(LibraryView.moved(ids, app.id, target)) }
    }
    fun stopSelecting() { selecting = false; selected = emptySet() }
    BackHandler(enabled = selecting || editing || searching || here != null) {
        when {
            selecting -> stopSelecting()
            editing -> onToggleEditing()
            searching -> { searching = false; query = "" }
            else -> folderId = folders.firstOrNull { it.id == here }?.parentId
        }
    }
    // V5 §09: indicação permanente enquanto o modo de código confiável estiver ligado
    val trusted by com.santiovox.quilproduction.runtime.TrustedMode.flow(LocalContext.current).collectAsState()
    // V5 §38: a pílula do agente só existe com o agente ligado em Ajustes
    val agentOn by com.santiovox.quilproduction.agent.AgentStore.enabledFlow(LocalContext.current).collectAsState()
    // com letra grande em tela estreita o nome inteiro virava "Quil Pro…"
    val narrow = LocalConfiguration.current.let { it.screenWidthDp / it.fontScale } < 330
    val gridFocus = remember { FocusRequester() }; val wide = sideRail()
    var gridShown by remember { mutableStateOf(false) }
    val blank = !loading && apps.isEmpty() && folders.isEmpty()
    // a tela vazia traz o próprio botão de importar, e um só basta; mas avisos e tela baixa podem empurrá-lo para fora da vista: aí o de sempre fica
    var inviteSeen by remember { mutableStateOf(true) }; val oneButton = blank && inviteSeen
    Scaffold(
        topBar = {
            TopAppBar(
                title = { BarTitle(if (selecting) "${selected.size} marcados" else if (editing) "Arrumar" else folders.firstOrNull { it.id == here }?.name ?: if (narrow) "Quil" else "Quil Production") },
                actions = {
                    // erros abertos ficam à vista; o resto do menu fica no ⋮
                    if (openErrors > 0 && !selecting && !editing) IconButton(onClick = { onGo("feedback") }) {
                        androidx.compose.material3.BadgedBox({ androidx.compose.material3.Badge { Text(if (openErrors > 99) "99+" else "$openErrors") } }) { Icon(QIcons.TriangleAlert, contentDescription = if (openErrors == 1) "1 erro aberto" else "$openErrors erros abertos") }
                    }
                    // em tela larga (tablet, TV, DeX) o botão fica na barra: flutuando, ele cobria um app
                    if (wide && !oneButton && !editing && !selecting) androidx.compose.material3.FilledTonalButton(onImport, Modifier.padding(end = 4.dp)) { Icon(QIcons.Plus, null, Modifier.size(18.dp)); Text("Importar", Modifier.padding(start = 8.dp)) }
                    if (apps.isNotEmpty() && !editing && !selecting) {
                        IconButton(onClick = { searching = !searching; if (!searching) query = "" }) { Icon(QIcons.Search, contentDescription = "Buscar") }
                    }
                    IconButton(onClick = { menu = true }) { Icon(QIcons.EllipsisVertical, contentDescription = "Mais opções") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Receber de outro aparelho") }, { menu = false; onGo("receber") })
                        DropdownMenuItem({ Text("Nova pasta") }, { menu = false; folderError = null; folderDialog = FolderEdit(null) })
                        if (apps.isNotEmpty()) DropdownMenuItem({ Text("Arrumar a tela") }, { menu = false; if (selecting) stopSelecting(); if (!editing) onToggleEditing() })
                        if (apps.isNotEmpty()) DropdownMenuItem({ Text("Marcar vários") }, { menu = false; if (editing) onToggleEditing(); selecting = true })
                        DropdownMenuItem({ Text("Visualização") }, { menu = false; layoutDialog = true })
                        DropdownMenuItem({ Text("Ordenar e filtrar") }, { menu = false; datesDialog = true })
                        HorizontalDivider()
                        DropdownMenuItem({ Text("Ajuda e novidades") }, { menu = false; onGo("ajuda") })
                    }
                    if (editing) TextButton(onClick = onToggleEditing) { Text("Concluir") }
                },
            )
        },
        floatingActionButton = {
            if (!wide && !oneButton && !editing && !selecting) {
                ExtendedFloatingActionButton(
                    onClick = onImport,
                    // pelo controle: do botão, a seta para cima ou para a esquerda volta aos apps (sozinho, o Android pulava para a barra de cima)
                    modifier = Modifier.focusProperties { if (gridShown) { up = gridFocus; left = gridFocus } },
                    // este botão do Material tira o texto da acessibilidade: sem a descrição no ícone, o TalkBack não diz nada
                    icon = { Icon(QIcons.Plus, contentDescription = "Importar") },
                    text = { Text("Importar") },
                )
            }
        },
    ) { padding0 ->
        val padding = padding0
        Column(Modifier.screenPadding(padding, wide = true).fillMaxSize()) {
        val atHome = here == null && !searching && !editing && !selecting && view.isDefault
        val recent = remember(apps) { apps.filter { it.lastOpenedAt != null }.sortedByDescending { it.lastOpenedAt } }
        // Avisos e novidades rolam junto com os apps: fixos acima da grade, numa tela pequena com letra grande eles tomavam a tela
        // inteira e os apps ficavam fora do alcance. [side] é a margem: dentro da grade ela já existe.
        val notices: @Composable (side: androidx.compose.ui.unit.Dp) -> Unit = { side ->
            if (trusted == true) {
                Notice(if (com.santiovox.quilproduction.runtime.NativeSpawn.walled) "Modo de código confiável ligado: os programas do Linux só alcançam os arquivos do próprio app." else "Modo de código confiável ligado: os programas do Linux rodam com a identidade do Quil, sem isolamento.", Modifier.padding(side, 4.dp), QIcons.TriangleAlert, bad = !com.santiovox.quilproduction.runtime.NativeSpawn.walled, action = "Revisar") { onGo("ajustes/seguranca") }
            }
            // V5 §64: WebView antigo demais (Android 8/9 sem atualização): avisa antes de o usuário abrir um app
            val ctx = LocalContext.current
            val webViewProblem = remember { com.santiovox.quilproduction.runtime.WebViewFactory.homeNotice(ctx) }
            if (webViewProblem != null) {
                Notice(webViewProblem.first, Modifier.padding(side, 4.dp), if (webViewProblem.second) QIcons.TriangleAlert else QIcons.Info, bad = webViewProblem.second, action = "Atualizar") { runCatching { ctx.startActivity(com.santiovox.quilproduction.runtime.WebViewFactory.updateIntent()) } }
            }
            if (atHome && layout == LibraryView.Layout.GRID && recent.isNotEmpty()) Resume(recent, showMore = apps.size > 8, side = side, onOpen = onOpen, onDetails = onDetails)
            if (here == null && !editing && !selecting && !searching) WelcomeBanner(onImport = onImport, onSettings = { onGo("ajustes") }, onMore = { onGo("ajuda") }, side = side)
            if (agentOn == true && !selecting) AgentPill(side) { onGo("agente") }
            // os filtros ficam junto do que filtram, e rolam com a grade
            if (apps.isNotEmpty() && !editing && !selecting && activeQuery.isBlank()) ShelfRow(shelf, side) { shelf = it }
        }
        if (datesDialog) {
            DatesViewDialog(view, onApply = { view = it; viewStore.save(it); datesDialog = false }, onDismiss = { datesDialog = false })
        }
        if (layoutDialog) {
            LayoutDialog(layout, density, onApply = { l, d -> layout = l; density = d; viewStore.saveLayout(l, d); layoutDialog = false }, onDismiss = { layoutDialog = false })
        }
        if (searching && !editing) SearchField(query, { query = it }, { searching = false; query = "" })
        if (selecting) {
            SelectionBar(
                count = selected.size, allFavorite = selected.all { byApp[it]?.favorite == true },
                onMove = { moveApps = selected },
                onFavorite = { val ids = selected; val on = !ids.all { byApp[it]?.favorite == true }; library { library.setFavorite(ids, on) } },
                onAll = { selected = shown.mapTo(HashSet()) { it.id } }, onDone = ::stopSelecting,
            )
        }
        if (activeQuery.isBlank() && (shelf == LibraryView.Shelf.HERE || editing)) Breadcrumbs(LibraryView.path(folders, here)) { folderId = it }
        if (editing) {
            Text(
                "Toque longo e arraste um card: solte sobre outro para trocar de lugar, ou sobre uma pasta para guardar nela.",
                Modifier.padding(16.dp, 2.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (apps.isNotEmpty() && !view.isDefault && !editing && shelf != LibraryView.Shelf.RECENT) {
            Row(Modifier.fillMaxWidth().padding(16.dp, 0.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(describeView(view, shown.size, apps.size), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { view = AppDates.View(); viewStore.save(view) }) { Text("Limpar") }
            }
        }
        if (loading) Unit else if (blank) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) { notices(16.dp); 
                Blank(QIcons.Plus, "Nenhum app ainda", "Importe um app (.html ou .quil) ou qualquer outro arquivo: o Quil mostra o que dá para fazer com ele. Também dá para compartilhar um arquivo de outro app com o Quil.") {
                    Button(onImport, Modifier.onGloballyPositioned { inviteSeen = it.boundsInWindow().height > it.size.height * 0.9f }) { Text("Importar um app") }
                    FilledTonalButton({ onGo("receber") }) { Text("Receber de outro aparelho") }
                }
            }
        } else if (shown.isEmpty() && contents.folders.isEmpty()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            notices(16.dp)
            Text(
                when {
                    activeQuery.isNotBlank() -> "Nada encontrado para \"${activeQuery.trim()}\"."
                    !view.isDefault && !editing -> "Nenhum app corresponde a este filtro. Apps sem a data pedida (por exemplo, sem criação declarada) não aparecem nele."
                    shelf == LibraryView.Shelf.FAVORITES && !editing -> "Nenhum favorito ainda. Toque longo num app → Favoritar."
                    shelf == LibraryView.Shelf.RECENT && !editing -> "Nenhum app foi aberto ainda."
                    else -> "Pasta vazia. Para guardar um app aqui, toque e segure nele e escolha «Mover para…»."
                },
                Modifier.padding(24.dp), style = MaterialTheme.typography.bodyMedium,
            )
            }
        } else {
            val sofa = layout == LibraryView.Layout.TV
            val list = layout == LibraryView.Layout.LIST
            // cada pasta lembra a própria rolagem; voltar de um app devolve a posição e, com controle, o foco no card que foi aberto
            androidx.compose.runtime.key(here, shelf) {
                val grid = rememberLazyGridState()
                val startPadding = 16.dp
                val startPx = with(androidx.compose.ui.platform.LocalDensity.current) { startPadding.toPx() }
                val ids by rememberUpdatedState(shown.map { it.id }); val cell = (if (sofa) 230.dp else density.minDp.dp).grown()
                val drag = remember(grid) {
                    GridDrag(grid, scope, startPx) { from, to ->
                        library {
                            if (to.startsWith(GridDrag.FOLDER_PREFIX)) library.moveApps(listOf(from), to.removePrefix(GridDrag.FOLDER_PREFIX))
                            else library.reorder(LibraryView.moved(ids, from, to))
                        }
                    }
                }
                var lastFocused by rememberSaveable { mutableStateOf<String?>(null) }
                DisposableEffect(Unit) { gridShown = true; onDispose { gridShown = false } }
                LazyVerticalGrid(
                    state = grid,
                    columns = if (list) GridCells.Fixed(1) else GridCells.Adaptive(cell),
                    modifier = Modifier.fillMaxSize().focusRequester(gridFocus).focusRestorer().focusGroup().then(if (editing) drag.modifier() else Modifier),
                    contentPadding = PaddingValues(startPadding, 0.dp, 16.dp, 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (sofa) 20.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(if (list) 6.dp else if (sofa) 20.dp else 12.dp),
                ) {
                    item(key = GridDrag.NOTICES, span = { GridItemSpan(maxLineSpan) }, contentType = "avisos") { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { notices(0.dp)} }
                    items(contents.folders, key = { GridDrag.FOLDER_PREFIX + it.id }, contentType = { "pasta" }) { f ->
                        FolderTile(
                            f, LibraryView.countInside(f.id, folders, byApp, apps), compact = list, highlighted = drag.over == GridDrag.FOLDER_PREFIX + f.id, big = sofa,
                            onOpen = { searching = false; query = ""; shelf = LibraryView.Shelf.HERE; folderId = f.id },
                            onEdit = { folderError = null; folderDialog = FolderEdit(f) }, onMove = { moveFolder = f }, onDelete = { deleteFolder = f },
                        )
                    }
                    itemsIndexed(
                        shown,
                        key = { _, app -> app.id },
                        contentType = { _, _ -> "app" },
                        span = { _, app -> GridItemSpan(if (list || sofa) 1 else minOf(app.tile.span, maxLineSpan)) },
                    ) { index, app ->
                        val requester = remember { FocusRequester() }
                        val inputMode = LocalInputModeManager.current
                        // controle/teclado: ao voltar de um app (ou ao abrir o Quil na TV) o foco nasce no card certo
                        LaunchedEffect(app.id) {
                            val wanted = lastFocused ?: shown.firstOrNull()?.id
                            if (inputMode.inputMode == InputMode.Keyboard && wanted == app.id) runCatching { requester.requestFocus() }
                        }
                        AppTile(
                            app = app,
                            modifier = Modifier.then(drag.item(app.id)).focusRequester(requester).controllerFocus(sofa) { lastFocused = app.id },
                            editing = editing,
                            selecting = selecting,
                            selected = app.id in selected,
                            favorite = byApp[app.id]?.favorite == true,
                            style = if (list) TileStyle.ROW else if (sofa) TileStyle.SOFA else TileStyle.CARD,
                            isFirst = index == 0,
                            isLast = index == shown.lastIndex,
                            onOpen = { if (selecting) selected = if (app.id in selected) selected - app.id else selected + app.id else onOpen(app) },
                            onDetails = { onDetails(app) },
                            onMove = { delta -> move(app, delta) },
                            onResize = { onResize(app) },
                            onFavorite = { library { library.setFavorite(listOf(app.id), byApp[app.id]?.favorite != true) } },
                            onMoveTo = { moveApps = setOf(app.id) },
                            onSelect = { selecting = true; selected = setOf(app.id) },
                        )
                    }
                }
            }
        }
        }
    }

    folderDialog?.let { edit ->
        FolderDialog(edit.folder, folderError, onDismiss = { folderDialog = null }, onSave = { name, emoji ->
            library {
                if (edit.folder == null) library.create(name, here, emoji) else library.rename(edit.folder.id, name, emoji)
                folderDialog = null
            }
        })
    }
    moveApps?.let { ids ->
        MoveDialog(if (ids.size == 1) "Mover o app para…" else "Mover ${ids.size} apps para…", folders, emptySet(), onDismiss = { moveApps = null }) { to ->
            moveApps = null; library { library.moveApps(ids, to) }; stopSelecting()
        }
    }
    moveFolder?.let { f ->
        MoveDialog("Mover a pasta ${f.name} para…", folders, setOf(f.id), onDismiss = { moveFolder = null }) { to -> moveFolder = null; library { library.moveFolder(f.id, to) } }
    }
    deleteFolder?.let { f ->
        val n = LibraryView.countInside(f.id, folders, byApp, apps)
        AlertDialog(
            onDismissRequest = { deleteFolder = null },
            title = { Text("Excluir a pasta ${f.name}?") },
            text = { Text("Só a pasta sai. " + (if (n == 0) "Ela não tem apps." else "Os apps dela ($n) e as pastas de dentro sobem um nível, com todos os dados.")) },
            confirmButton = { TextButton(onClick = { deleteFolder = null; library { library.delete(f.id) } }) { Text("Excluir a pasta") } },
            dismissButton = { TextButton(onClick = { deleteFolder = null }) { Text("Cancelar") } },
        )
    }
}

/** Pasta em edição; `folder == null` = nova. */
private class FolderEdit(val folder: FolderEntity?)

private val SelectionSaver = androidx.compose.runtime.saveable.listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() })

private enum class TileStyle { CARD, ROW, SOFA }

@Composable
private fun AppTile(
    app: AppEntity,
    modifier: Modifier,
    editing: Boolean,
    selecting: Boolean,
    selected: Boolean,
    favorite: Boolean,
    style: TileStyle,
    isFirst: Boolean,
    isLast: Boolean,
    onOpen: () -> Unit,
    onDetails: () -> Unit,
    onMove: (Int) -> Unit,
    onResize: () -> Unit,
    onFavorite: () -> Unit,
    onMoveTo: () -> Unit,
    onSelect: () -> Unit,
) {
    // toque longo (V5 H13): Abrir, Detalhes, organizar e "Atualizar app…" (texto/pacote para a IA e a correção .quilpatch)
    var longMenu by remember { mutableStateOf(false) }
    var repair by remember { mutableStateOf(false) }
    // o tamanho pequeno é um ícone solto, como na tela do aparelho; o cartão só aparece quando há o que emoldurar (texto, prévia, arrumar)
    val loose = style == TileStyle.CARD && app.tile == TileSize.SMALL && !editing && !selecting
    Card(
        colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else if (loose) Color.Transparent else MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier
            .clip(CardDefaults.shape)
            .then(if (editing || selecting) Modifier else Modifier.rightClick { longMenu = true })
            // no modo Editar o toque longo é da grade (arrastar): o card não pode consumi-lo
            .then(
                if (editing) Modifier
                else Modifier.menuKey { if (!selecting) longMenu = true }.combinedClickable(onClick = onOpen, onLongClick = { if (!selecting) longMenu = true }, onLongClickLabel = "Mais ações de ${app.name}"),
            )
            .semantics {
                contentDescription = when {
                    editing -> "Card de ${app.name}"
                    selecting -> "${app.name}, ${if (selected) "marcado" else "não marcado"}"
                    else -> "Abrir ${app.name}" + if (favorite) ", favorito" else ""
                }
            },
    ) {
        DropdownMenu(expanded = longMenu, onDismissRequest = { longMenu = false }) {
            DropdownMenuItem(text = { Text("Abrir") }, onClick = { longMenu = false; onOpen() })
            DropdownMenuItem(text = { Text("Detalhes") }, onClick = { longMenu = false; onDetails() })
            DropdownMenuItem(text = { Text(if (favorite) "Tirar dos favoritos" else "Favoritar") }, onClick = { longMenu = false; onFavorite() })
            DropdownMenuItem(text = { Text("Mover para…") }, onClick = { longMenu = false; onMoveTo() })
            DropdownMenuItem(text = { Text("Marcar vários") }, onClick = { longMenu = false; onSelect() })
            DropdownMenuItem(text = { Text("Atualizar app…") }, onClick = { longMenu = false; repair = true })
        }
        if (repair) RepairDialog(app, onDismiss = { repair = false }, onApplyPatch = { repair = false; onDetails() })
        val more = !editing && !selecting
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selecting) SelectMark(selected, app.name)
            Box(Modifier.weight(1f)) {
                when {
                    style == TileStyle.ROW -> ListRow(app, favorite, more, onDetails)
                    style == TileStyle.SOFA -> SofaTile(app, favorite)
                    app.tile == TileSize.SMALL -> SmallTile(app, favorite)
                    app.tile == TileSize.WIDE -> WideTile(app, favorite, !more, onDetails)
                    else -> LargeTile(app, favorite, !more, onDetails)
                }
            }
        }
        if (editing) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { onMove(-1) }, enabled = !isFirst, modifier = Modifier.semantics { contentDescription = "Mover ${app.name} para trás" }) {
                    Icon(QIcons.ArrowLeft, contentDescription = null)
                }
                TextButton(
                    onClick = if (style == TileStyle.CARD) onResize else onMoveTo,
                    modifier = Modifier.weight(1f).semantics { contentDescription = if (style == TileStyle.CARD) "Mudar o tamanho do card de ${app.name}" else "Mover ${app.name} para uma pasta" },
                ) { Text(if (style == TileStyle.CARD) app.tile.label else "Pasta…", maxLines = 1) }
                IconButton(onClick = { onMove(1) }, enabled = !isLast, modifier = Modifier.semantics { contentDescription = "Mover ${app.name} para frente" }) {
                    Icon(QIcons.ArrowRight, contentDescription = null)
                }
            }
        }
    }
}

/** O que o app diz de si; sem isso, quando foi usado. Nada de versão ou permissões aqui: isso mora nos Detalhes. */
private fun caption(app: AppEntity) = app.description.ifBlank { app.lastOpenedAt?.let { "Aberto ${ago(it)}" } ?: "Ainda não aberto" }

@Composable
private fun Name(app: AppEntity, favorite: Boolean, style: androidx.compose.ui.text.TextStyle, lines: Int = 1, modifier: Modifier = Modifier) =
    Row(modifier, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        Text(app.name, Modifier.weight(1f, fill = false), style = style, maxLines = lines, overflow = TextOverflow.Ellipsis)
        if (favorite) Icon(QIcons.Star, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.tertiary)
    }

/** A tela do app na última vez que foi visto; null se nunca houve ou se o app não deixa copiar. */
@Composable
private fun preview(app: AppEntity): ImageBitmap? {
    val context = LocalContext.current
    val img by produceState<ImageBitmap?>(null, app.id, app.thumbAt) {
        value = if (app.thumbAt == 0L) null else withContext(Dispatchers.IO) { BitmapFactory.decodeFile(context.container.repository.thumbFile(app.id).path)?.asImageBitmap() }
    }
    return img
}

/** Voltar de onde parou: o último app aberto, grande, com a tela dele ao fundo; ao lado ou embaixo, os anteriores. */
@Composable
private fun Resume(recent: List<AppEntity>, showMore: Boolean, side: androidx.compose.ui.unit.Dp, onOpen: (AppEntity) -> Unit, onDetails: (AppEntity) -> Unit) {
    val app = recent[0]
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(side, 4.dp)) {
        val wide = maxWidth >= 640.dp; val others = recent.drop(1).take(if (wide) 6 else 8)
        val hero: @Composable (Modifier) -> Unit = { m ->
            val img = preview(app); val night = Color(0xFF15122A)
            Box(
                m.clip(MaterialTheme.shapes.extraLarge).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF5A45DB), Color(0xFF2B1F7A)))).rightClick { onDetails(app) }
                    .combinedClickable(onClickLabel = "Continuar em ${app.name}", onClick = { onOpen(app) }, onLongClickLabel = "Detalhes de ${app.name}", onLongClick = { onDetails(app) })
                    .semantics(mergeDescendants = true) { contentDescription = "Continuar em ${app.name}, aberto ${ago(app.lastOpenedAt ?: 0)}" },
            ) {
                if (img != null) Image(img, null, Modifier.matchParentSize(), alignment = thumbFocus(app), contentScale = ContentScale.Crop)
                // o texto fica legível sobre qualquer tela: véu escuro que fecha na parte de baixo
                Box(Modifier.matchParentSize().background(androidx.compose.ui.graphics.Brush.verticalGradient(0f to night.copy(alpha = if (img != null) 0.25f else 0f), 0.45f to night.copy(alpha = if (img != null) 0.6f else 0f), 1f to night.copy(alpha = if (img != null) 0.96f else 0.35f))))
                Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(18.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                    AppIcon(app, size = 52.dp)
                    Column(Modifier.weight(1f)) {
                        Text(app.name, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text("Aberto ${ago(app.lastOpenedAt ?: 0)}", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.86f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Box(Modifier.size(52.dp).clip(androidx.compose.foundation.shape.CircleShape).background(Color.White), Alignment.Center) { Icon(QIcons.Play, null, tint = Color(0xFF2B1F7A)) }
                }
            }
        }
        val more: @Composable (Modifier) -> Unit = { m ->
            androidx.compose.foundation.lazy.LazyRow(m, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(others.size, key = { others[it].id }) { i -> val a = others[i]
                    Column(Modifier.width(84.dp).clip(MaterialTheme.shapes.medium).rightClick { onDetails(a) }.combinedClickable(onClick = { onOpen(a) }, onLongClick = { onDetails(a) }, onLongClickLabel = "Detalhes de ${a.name}").semantics(mergeDescendants = true) { contentDescription = "Continuar em ${a.name}" }.padding(6.dp, 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
                        AppIcon(a, size = 48.dp); Text(a.name, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (wide && others.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
            hero(Modifier.weight(1f).height(180.dp))
            Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) { others.take(3).forEach { a -> RecentLine(a, { onOpen(a) }, { onDetails(a) }) } }
        } else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { hero(Modifier.fillMaxWidth().heightIn(min = 156.dp).aspectRatio(2.3f, matchHeightConstraintsFirst = false)); if (showMore && others.isNotEmpty()) more(Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun RecentLine(a: AppEntity, onOpen: () -> Unit, onDetails: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).rightClick(onDetails).combinedClickable(onClick = onOpen, onLongClick = onDetails).semantics(mergeDescendants = true) { contentDescription = "Continuar em ${a.name}" }.padding(8.dp, 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
) { AppIcon(a, size = 40.dp); Column(Modifier.weight(1f)) { Text(a.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(ago(a.lastOpenedAt ?: 0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) } }

@Composable
private fun ListRow(app: AppEntity, favorite: Boolean, more: Boolean, onDetails: () -> Unit) {
    Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        AppIcon(app, size = 44.dp)
        Column(Modifier.weight(1f)) {
            Name(app, favorite, MaterialTheme.typography.titleSmall)
            Text(caption(app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        MoreButton(app, more, onDetails)
    }
}

/** Card do modo sofá: grande, sem botões pequenos (o toque longo ou o botão Menu do controle abre as ações). */
@Composable
private fun SofaTile(app: AppEntity, favorite: Boolean) {
    Column(Modifier.fillMaxWidth().padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Badged(favorite) { AppIcon(app, size = 96.dp) }
        Text(app.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun MoreButton(app: AppEntity, enabled: Boolean, onDetails: () -> Unit) {
    IconButton(onClick = onDetails, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Detalhes de ${app.name}" }) {
        Icon(QIcons.EllipsisVertical, contentDescription = null)
    }
}

/** A estrela dos favoritos no canto do ícone. */
@Composable
private fun Badged(favorite: Boolean, icon: @Composable () -> Unit) = Box {
    icon()
    if (favorite) Box(Modifier.align(Alignment.TopEnd).offset(6.dp, (-6).dp).size(22.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.background), Alignment.Center) { Icon(QIcons.Star, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.tertiary) }
}

@Composable
private fun SmallTile(app: AppEntity, favorite: Boolean) {
    Column(Modifier.fillMaxWidth().padding(4.dp, 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
        Badged(favorite) { AppIcon(app, size = 64.dp) }
        Text(app.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}

@Composable
private fun WideTile(app: AppEntity, favorite: Boolean, editing: Boolean, onDetails: () -> Unit) {
    Row(Modifier.padding(16.dp, 14.dp, 4.dp, 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        AppIcon(app, size = 64.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Name(app, favorite, MaterialTheme.typography.titleMedium, 2)
            Text(caption(app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        MoreButton(app, !editing, onDetails)
    }
}

@Composable
private fun LargeTile(app: AppEntity, favorite: Boolean, editing: Boolean, onDetails: () -> Unit) {
    Column {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            val img = preview(app)
            // alinhado ao topo: a parte de cima do app é a que identifica a tela
            if (img != null) Image(img, contentDescription = "Prévia de ${app.name}", contentScale = ContentScale.Crop, alignment = thumbFocus(app), modifier = Modifier.fillMaxSize())
            else AppIcon(app, size = 72.dp)
        }
        Row(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (app.thumbAt != 0L) AppIcon(app, size = 36.dp)
            Column(Modifier.weight(1f)) {
                Name(app, favorite, MaterialTheme.typography.titleSmall)
                Text(caption(app), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MoreButton(app, !editing, onDetails)
        }
    }
}

/** Pílula discreta do agente (V5 §38): conexão e modelo; toque abre a conversa. Some quando o agente é desligado. */
@Composable
private fun AgentPill(side: androidx.compose.ui.unit.Dp, onOpen: () -> Unit) {
    val c = LocalContext.current
    val session = remember { com.santiovox.quilproduction.agent.AgentSession.shared(c) }
    val busy by session.busy.collectAsState()
    val p = remember { com.santiovox.quilproduction.agent.AgentStore.activeProvider(c) }
    androidx.compose.material3.AssistChip(
        onClick = onOpen,
        label = { Text(if (busy) "Agente trabalhando… · toque para ver" else "Agente · ${p?.model?.ifEmpty { p.name } ?: "sem conexão"}") },
        modifier = Modifier.padding(side, 2.dp),
    )
}

/** Uma página se reconhece pelo topo; num programa do Windows ou do DOS o topo é a barra do Quil, e a janela dele fica no meio. */
private fun thumbFocus(app: AppEntity): Alignment = if ("windows" in app.runtimes || "dos" in app.runtimes) Alignment.Center else Alignment.TopCenter
