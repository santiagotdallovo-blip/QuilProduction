@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import androidx.compose.ui.layout.layout
import android.app.UiModeManager
import android.content.res.Configuration
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.santiovox.quilproduction.data.FolderEntity
import com.santiovox.quilproduction.data.LibraryStore
import com.santiovox.quilproduction.data.LibraryView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** É uma TV? Lá a tela inicial nasce no modo sofá. */
internal fun isTelevision(c: android.content.Context): Boolean =
    c.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

/**
 * Contorno de foco para controle, teclado e TV. Com o dedo não aparece (o foco por toque não quer dizer "estou aqui"); com o controle o card
 * focado cresce um pouco no modo sofá, visto de longe.
 */
internal fun Modifier.controllerFocus(big: Boolean = false, onFocus: () -> Unit = {}): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val ring = LocalFocusRing.current; val me = remember { Any() }
    androidx.compose.runtime.DisposableEffect(ring) { onDispose { if (ring.own === me) ring.own = null } }
    val show = focused && LocalInputModeManager.current.inputMode == androidx.compose.ui.input.InputMode.Keyboard
    val line = show && androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused // com um menu ou diálogo por cima, o contorno é só o dele
    this
        .onFocusChanged { focused = it.hasFocus; if (it.hasFocus) { ring.own = me; onFocus() } else if (ring.own === me) ring.own = null }
        .scale(if (show && big) 1.05f else 1f)
        .zIndex(if (show) 1f else 0f)
        .border(if (line) 3.dp else 0.dp, if (line) MaterialTheme.colorScheme.onSurface else Color.Transparent, CardDefaults.shape)
}

@Composable
internal fun SearchField(query: String, onChange: (String) -> Unit, onClose: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = query, onValueChange = { onChange(it.take(80)) }, singleLine = true,
        placeholder = { Text("Buscar app ou pasta") },
        leadingIcon = { Icon(QIcons.Search, contentDescription = null) },
        trailingIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, contentDescription = "Fechar a busca") } },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        modifier = Modifier.fillMaxWidth().padding(16.dp, 4.dp),
    )
}

/** Pastas · Todos · Favoritos · Recentes. */
@Composable
internal fun ShelfRow(shelf: LibraryView.Shelf, side: androidx.compose.ui.unit.Dp = 16.dp, onSelect: (LibraryView.Shelf) -> Unit) {
    // dentro da grade (sem margem própria) a fila vai até as bordas da tela: cortada na margem, ela parece quebrada em vez de rolável
    val inGrid = side == 0.dp
    Row((if (inGrid) Modifier.bleed(16.dp) else Modifier).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = if (inGrid) 16.dp else side), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LibraryView.Shelf.entries.forEach { s -> FilterChip(selected = s == shelf, onClick = { onSelect(s) }, label = { Text(s.label) }) }
    }
}

/** Passa [by] além de cada lado do espaço recebido. */
private fun Modifier.bleed(by: androidx.compose.ui.unit.Dp) = layout { m, c ->
    val extra = by.roundToPx(); val w = c.maxWidth + 2 * extra; val p = m.measure(c.copy(minWidth = w, maxWidth = w)); layout(c.maxWidth, p.height) { p.placeRelative(-extra, 0) }
}

/** Caminho da pasta aberta; cada passo é um botão (toque, teclado e controle). */
@Composable
internal fun Breadcrumbs(path: List<FolderEntity>, onGo: (String?) -> Unit) {
    if (path.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onGo(null) }) { Text("Início") }
        path.forEachIndexed { i, f ->
            Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = { onGo(f.id) }, enabled = i < path.lastIndex) { Text(if (f.emoji == LibraryStore.DEFAULT_EMOJI) f.name else "${f.emoji} ${f.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
internal fun FolderTile(
    folder: FolderEntity, count: Int, compact: Boolean, highlighted: Boolean, big: Boolean, modifier: Modifier = Modifier,
    onOpen: () -> Unit, onEdit: () -> Unit, onMove: () -> Unit, onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    val apps = when (count) { 0 -> "vazia"; 1 -> "1 app"; else -> "$count apps" }
    Card(
        colors = CardDefaults.cardColors(containerColor = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
        modifier = modifier.controllerFocus(big).clip(CardDefaults.shape).menuKey { menu = true }
            .combinedClickable(onClick = onOpen, onLongClick = { menu = true }, onLongClickLabel = "Mais ações da pasta ${folder.name}")
            .semantics { contentDescription = "Pasta ${folder.name}, $apps" },
    ) {
        val name: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                Text(folder.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(apps, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val actions: @Composable () -> Unit = {
            Box {
                IconButton(onClick = { menu = true }) { Icon(QIcons.EllipsisVertical, contentDescription = "Ações da pasta ${folder.name}") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Abrir") }, { menu = false; onOpen() })
                    DropdownMenuItem({ Text("Renomear ou trocar o símbolo") }, { menu = false; onEdit() })
                    DropdownMenuItem({ Text("Mover para…") }, { menu = false; onMove() })
                    DropdownMenuItem({ Text("Excluir só a pasta") }, { menu = false; onDelete() })
                }
            }
        }
        if (compact) Row(Modifier.padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            FolderMark(folder.emoji, 22); name(Modifier.weight(1f).padding(start = 12.dp)); actions()
        } else Column(Modifier.padding(start = 14.dp, top = 6.dp, bottom = 14.dp, end = 2.dp)) {
            // na grade o nome usa a largura toda: ao lado do símbolo ele quebrava no meio da palavra
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { FolderMark(folder.emoji, 34) }; actions() }
            name(Modifier.padding(top = 8.dp, end = 12.dp))
        }
    }
}

/** O emoji que a pessoa escolheu; sem escolha, a pasta do conjunto de ícones do Quil. */
@Composable
private fun FolderMark(emoji: String, size: Int) {
    if (emoji == LibraryStore.DEFAULT_EMOJI) Icon(QIcons.Folder, null, Modifier.size(size.dp), tint = MaterialTheme.colorScheme.primary) else Text(emoji, fontSize = size.sp)
}

private val EMOJIS = listOf("📁", "🎮", "🎵", "🎬", "🖼️", "🛠️", "🧪", "📚", "💼", "💰", "🏠", "🌐", "🤖", "🗺️", "❤️", "⭐", "🔒", "📝", "🏋️", "🍳")

/** Criar ou renomear uma pasta. [error] vem do armazenamento (nome repetido, limite) e fica no próprio diálogo. */
@Composable
internal fun FolderDialog(initial: FolderEntity?, error: String?, onSave: (String, String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var emoji by remember { mutableStateOf(initial?.emoji ?: LibraryStore.DEFAULT_EMOJI) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Nova pasta" else "Editar pasta") },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    name, { name = it.take(LibraryStore.MAX_NAME) }, label = { Text("Nome da pasta") }, singleLine = true, isError = error != null,
                    supportingText = error?.let { { Text(it) } }, keyboardActions = KeyboardActions(onDone = { onSave(name, emoji) }),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EMOJIS.forEach { e -> FilterChip(selected = e == emoji, onClick = { emoji = e }, label = { Text(e) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, emoji) }) { Text(if (initial == null) "Criar" else "Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Para onde mover: a tela inicial e a árvore de pastas (as que não servem de destino ficam de fora). */
@Composable
internal fun MoveDialog(title: String, folders: List<FolderEntity>, exclude: Set<String>, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val rows = remember(folders, exclude) {
        val known = folders.mapTo(HashSet()) { it.id }
        val out = ArrayList<Pair<FolderEntity, Int>>()
        fun add(parent: String?, depth: Int) {
            if (depth > LibraryStore.MAX_DEPTH) return
            folders.filter { if (parent == null) it.parentId == null || it.parentId !in known else it.parentId == parent }
                .filter { it.id !in exclude }.forEach { out += it to depth; add(it.id, depth + 1) }
        }
        add(null, 0)
        out
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { TextButton(onClick = { onPick(null) }, modifier = Modifier.fillMaxWidth()) { Text("Início, fora de pastas", Modifier.fillMaxWidth()) } }
                items(rows, key = { it.first.id }) { (f, depth) ->
                    TextButton(onClick = { onPick(f.id) }, modifier = Modifier.fillMaxWidth()) {
                        Text("${f.emoji} ${f.name}", Modifier.fillMaxWidth().padding(start = (depth * 16).dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (rows.isEmpty()) item { Text("Ainda não há outra pasta. Crie uma em ⋮ → Nova pasta.", style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Como a tela inicial se apresenta: grade ou lista, tamanho dos cards. */
@Composable
internal fun LayoutDialog(layout: LibraryView.Layout, density: LibraryView.Density, onApply: (LibraryView.Layout, LibraryView.Density) -> Unit, onDismiss: () -> Unit) {
    var l by remember { mutableStateOf(layout) }
    var d by remember { mutableStateOf(density) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Visualização") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { LibraryView.Layout.entries.forEach { FilterChip(it == l, { l = it }, { Text(it.label) }) } }
                if (l == LibraryView.Layout.GRID) {
                    Text("Tamanho dos cartões", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { LibraryView.Density.entries.forEach { FilterChip(it == d, { d = it }, { Text(it.label) }) } }
                }
                Text(
                    "O número de colunas acompanha a largura da tela: gira, dobra e divide sem cortar. O modo sofá usa cards grandes e contorno forte, para o controle e a TV.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onApply(l, d) }) { Text("Aplicar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

/** Ações sobre os apps marcados. */
@Composable
internal fun SelectionBar(count: Int, allFavorite: Boolean, onMove: () -> Unit, onFavorite: () -> Unit, onAll: () -> Unit, onDone: () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AssistChip(onClick = onMove, enabled = count > 0, label = { Text("Mover para…") })
        AssistChip(onClick = onFavorite, enabled = count > 0, label = { Text(if (allFavorite && count > 0) "Tirar dos favoritos" else "Favoritar") })
        AssistChip(onClick = onAll, label = { Text("Marcar todos") })
        AssistChip(onClick = onDone, label = { Text("Concluir") })
    }
}

@Composable
internal fun SelectMark(checked: Boolean, name: String) {
    Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(8.dp).semantics { contentDescription = if (checked) "$name marcado" else "$name não marcado" })
}

/**
 * Arrastar na grade (modo Editar): toque longo levanta o card, soltar em cima de outro card o põe naquele lugar e soltar numa pasta o guarda
 * nela. As setas e o menu "Mover para…" fazem o mesmo sem arrastar (controle, teclado, TalkBack).
 */
internal class GridDrag(private val grid: LazyGridState, private val scope: CoroutineScope, private val startPaddingPx: Float, private val onDrop: (String, String) -> Unit) {
    var dragging by mutableStateOf<String?>(null)
        private set
    var over by mutableStateOf<String?>(null)
        private set
    private var offset by mutableStateOf(Offset.Zero)
    private var pointer = Offset.Zero

    private fun itemAt(p: Offset): LazyGridItemInfo? = grid.layoutInfo.visibleItemsInfo.firstOrNull {
        it.key != NOTICES && p.x >= it.offset.x && p.x < it.offset.x + it.size.width && p.y >= it.offset.y && p.y < it.offset.y + it.size.height
    }

    /** A área de toque inclui o recuo da grade; as posições dos itens, não. */
    private fun local(p: Offset) = Offset(p.x - startPaddingPx, p.y + grid.layoutInfo.viewportStartOffset)

    fun start(p: Offset) {
        val item = itemAt(local(p)) ?: return
        val key = item.key as? String ?: return
        if (key.startsWith(FOLDER_PREFIX)) return
        dragging = key; offset = Offset.Zero; pointer = p; over = null
    }

    fun move(delta: Offset) {
        if (dragging == null) return
        offset += delta; pointer += delta
        over = (itemAt(local(pointer))?.key as? String)?.takeIf { it != dragging }
        val h = grid.layoutInfo.viewportSize.height
        val step = when { pointer.y < h * 0.12f -> -18f; pointer.y > h * 0.88f -> 18f; else -> 0f }
        if (step != 0f) scope.launch { val moved = grid.scrollBy(step); offset += Offset(0f, moved) }
    }

    fun end(cancelled: Boolean) {
        val from = dragging; val to = over
        dragging = null; over = null; offset = Offset.Zero
        if (!cancelled && from != null && to != null) onDrop(from, to)
    }

    fun modifier(): Modifier = Modifier.pointerInput(this) {
        detectDragGesturesAfterLongPress(onDragStart = ::start, onDrag = { c, d -> c.consume(); move(d) }, onDragEnd = { end(false) }, onDragCancel = { end(true) })
    }

    fun item(key: String): Modifier = if (dragging == key) Modifier.zIndex(2f).graphicsLayer { translationX = offset.x; translationY = offset.y; alpha = 0.85f }
    else if (over == key) Modifier.border(3.dp, QuilAccent, RoundedCornerShape(12.dp)) else Modifier

    companion object {
        const val FOLDER_PREFIX = "pasta:"
        /** O item dos avisos, no topo da grade: não se arrasta nem recebe apps. */
        const val NOTICES = "avisos"
    }
}
