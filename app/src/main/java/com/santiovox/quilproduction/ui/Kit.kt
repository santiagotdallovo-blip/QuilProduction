package com.santiovox.quilproduction.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.santiovox.quilproduction.container

/** As cinco áreas do Quil. A mesma ordem na barra de baixo (telefone) e no trilho lateral (tablet, telefone deitado, DeX, TV). */
enum class Area(val route: String, val label: String, val icon: ImageVector) {
    HOME("home", "Início", QIcons.House), GAMES("jogos", "Jogos", QIcons.Gamepad2), CREATE("criar", "Criar", QIcons.Feather), TOOLS("painel", "Ferramentas", QIcons.LayoutDashboard), SETTINGS("ajustes", "Ajustes", QIcons.Settings2);

    companion object { fun of(route: String?) = entries.firstOrNull { it.route == route } }
}

/** Tela larga ou baixa demais para uma barra embaixo: o trilho fica do lado. */
@Composable
internal fun sideRail(): Boolean = LocalConfiguration.current.let { it.screenWidthDp >= 600 || it.screenHeightDp < 480 && it.screenWidthDp > it.screenHeightDp }

/** A medida cresce com a letra escolhida no Android, para o texto de dentro não quebrar no meio da palavra. */
@Composable
internal fun Dp.grown(): Dp = this * LocalConfiguration.current.fontScale.coerceIn(1f, 1.6f)

/**
 * A moldura das telas principais: [content] recebe a área que sobra. [at] é a área acesa; [bar] falso esconde a barra de baixo (telas internas no
 * telefone), mas o trilho continua: em tela larga há lugar para ele.
 */
@Composable
fun Shell(at: Area, bar: Boolean, onGo: (Area) -> Unit, rail: Boolean = true, content: @Composable () -> Unit) {
    val big = LocalConfiguration.current.fontScale > 1.35f
    val ink = MaterialTheme.colorScheme
    // as telas são as mesmas com barra, sem barra ou com trilho: se mudassem de lugar na árvore, voltar de uma ficha recomeçaria a lista do topo
    val now by rememberUpdatedState(content); val body = remember { movableContentOf { now() } }
    if (rail && sideRail()) Row(Modifier.fillMaxSize().background(ink.background)) {
        NavigationRail(containerColor = ink.surfaceContainerLow, modifier = Modifier.widthIn(min = 92.dp).semantics { contentDescription = "Áreas do Quil" }) {
            Column(Modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                Area.entries.forEach { a -> NavigationRailItem(a == at, { onGo(a) }, { Icon(a.icon, if (big) a.label else null) }, label = if (big) null else ({ Text(a.label, maxLines = 1) })) }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight()) { body() }
    } else Column(Modifier.fillMaxSize().background(ink.background)) {
        // a barra de áreas já ocupa o lugar da navegação do Android: o que está dentro não recua outra vez
        Box(Modifier.weight(1f).fillMaxWidth().then(if (bar) Modifier.consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)) else Modifier)) { body() }
        if (bar) NavigationBar(containerColor = ink.surfaceContainerLow, modifier = Modifier.semantics { contentDescription = "Áreas do Quil" }) {
            Area.entries.forEach { a -> NavigationBarItem(a == at, { onGo(a) }, { Icon(a.icon, if (big) a.label else null) }, label = if (big) null else ({ Text(a.label, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false) })) }
        }
    }
}

/** Toda tela interna: voltar, título, ações e o conteúdo. [arrive]: o foco do controle começa no conteúdo (desligado no painel que só acompanha outro). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Page(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}, floating: @Composable () -> Unit = {}, arrive: Boolean = true, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { BarTitle(title) },
                navigationIcon = { if (onBack != null) IconButton(onClick = onBack) { Icon(QIcons.ArrowLeft, contentDescription = "Voltar") } },
                actions = actions, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background),
            )
        },
        floatingActionButton = floating,
    ) { pad -> Box(Modifier.underBar(pad).arrowsScroll().arrival(arrive), propagateMinConstraints = true) { content(pad) } }
}

/** O título encolhe para caber (letra grande, nomes compridos) antes de ser cortado. */
@Composable
fun BarTitle(text: String) {
    val top = LocalTextStyle.current.fontSize
    Text(text, Modifier.semantics { heading() }, maxLines = 1, overflow = TextOverflow.Ellipsis, autoSize = TextAutoSize.StepBased(minFontSize = (top.value * 0.5f).sp, maxFontSize = top, stepSize = 0.5.sp))
}

/** Título de um grupo de linhas. */
@Composable
fun GroupTitle(text: String, modifier: Modifier = Modifier) = Text(text, modifier.padding(start = 4.dp, top = 12.dp, bottom = 4.dp).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

/** Linhas que são uma coisa só: um cartão, sem linha entre elas. */
@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.padding(vertical = 4.dp), content = content) }

/** Uma linha de lista: ícone, título, explicação e o que ela mostra ou faz à direita. */
@Composable
fun Line(
    title: String, modifier: Modifier = Modifier, icon: ImageVector? = null, note: String? = null, noteColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    onClick: (() -> Unit)? = null, enabled: Boolean = true, below: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick) else Modifier).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val fade = if (enabled) 1f else 0.45f
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = fade))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = fade))
            if (!note.isNullOrEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = noteColor.copy(alpha = fade))
            below?.invoke()
        }
        if (trailing != null) trailing() else if (onClick != null && below == null) Icon(QIcons.ChevronRight, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.outline)
    }
}

/** Uma linha que liga e desliga: a linha inteira é o botão. */
@Composable
fun SwitchLine(title: String, checked: Boolean, onChange: (Boolean) -> Unit, icon: ImageVector? = null, note: String? = null, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!note.isNullOrEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked, null, enabled = enabled)
    }
}

/** Uma opção entre várias: a linha inteira é o botão, e o leitor de tela diz qual está marcada. */
@Composable
fun ChoiceLine(title: String, selected: Boolean, onChoose: () -> Unit, note: String? = null, icon: ImageVector? = null) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onChoose).heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(22.dp), tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!note.isNullOrEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        androidx.compose.material3.RadioButton(selected, null)
    }
}

/** Uma linha com o valor de agora à direita e a lista de valores ao tocar. */
@Composable
fun <T> PickLine(title: String, options: List<T>, value: T, label: (T) -> String, onPick: (T) -> Unit, icon: ImageVector? = null, note: String? = null, enabled: Boolean = true) {
    var open by remember { mutableStateOf(false) }
    val choice = @Composable {
        Box {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(label(value), Modifier.widthIn(max = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 240.dp else 160.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Icon(QIcons.ChevronDown, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            }
            DropdownMenu(open, { open = false }) {
                options.forEach { o -> androidx.compose.material3.DropdownMenuItem({ Text(label(o)) }, { open = false; if (o != value) onPick(o) }, trailingIcon = if (o == value) ({ Icon(QIcons.Check, "Em uso", Modifier.size(18.dp)) }) else null) }
            }
        }
    }
    // com letra grande, o valor à direita espremeria o título: ele passa para baixo
    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f
    Line(title, icon = icon, note = note, enabled = enabled, onClick = { open = true }, below = choice.takeIf { large }, trailing = choice.takeIf { !large })
}

/**
 * O anel do Quil: o mesmo do ícone, aberto embaixo à direita onde o Q tem a cauda. Serve para tudo o que tem começo e fim: instalação, espaço, uso da
 * CPU, temperatura. [value] vai de 0 a 1; null = o aparelho não informa (o anel fica vazio, nunca com um número inventado).
 */
@Composable
fun Ring(value: Float?, modifier: Modifier = Modifier, size: Dp = 72.dp, color: Color = MaterialTheme.colorScheme.primary, thickness: Dp = size / 9, label: String? = null, content: @Composable () -> Unit = {}) {
    val shown by animateFloatAsState((value ?: 0f).coerceIn(0f, 1f), label = "anel")
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Box(
        modifier.size(size).semantics(mergeDescendants = true) { if (label != null) { contentDescription = label; stateDescription = if (value == null) "indisponível" else "${(value * 100).toInt()}%" } }.drawBehind {
            val w = thickness.toPx(); val at = Offset(w / 2, w / 2); val s = Size(this.size.width - w, this.size.height - w); val stroke = Stroke(w, cap = StrokeCap.Round)
            drawArc(track, START, SWEEP, false, at, s, style = stroke)
            if (value != null && shown > 0.004f) drawArc(color, START, SWEEP * shown, false, at, s, style = stroke)
        }, contentAlignment = Alignment.Center,
    ) { content() }
}
private const val START = 75f
private const val SWEEP = 330f

/** Uma ação do menu de uma linha. [ask]: título e texto da confirmação, para o que não tem volta. */
class RowAction(val label: String, val icon: ImageVector, val ask: Pair<String, String>? = null, val run: () -> Unit)

/** O ⋮ de uma linha: as ações daquele item, com a confirmação do que não tem volta. [of]: de quem são, para o leitor de tela. */
@Composable
fun RowMenu(of: String, vararg actions: RowAction) {
    var open by remember { mutableStateOf(false) }; var ask by remember { mutableStateOf<RowAction?>(null) }
    Box {
        androidx.compose.material3.IconButton({ open = true }) { Icon(QIcons.EllipsisVertical, "Ações de $of", Modifier.size(20.dp)) }
        DropdownMenu(open, { open = false }) {
            actions.forEach { a ->
                val ink = if (a.ask != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                androidx.compose.material3.DropdownMenuItem({ Text(a.label, color = ink) }, { open = false; if (a.ask != null) ask = a else a.run() }, leadingIcon = { Icon(a.icon, null, Modifier.size(20.dp), tint = ink) })
            }
        }
    }
    ask?.let { a ->
        AlertDialog({ ask = null }, { androidx.compose.material3.TextButton({ ask = null; a.run() }) { Text(a.label, color = MaterialTheme.colorScheme.error) } }, title = { Text(a.ask!!.first) }, text = { Text(a.ask!!.second) },
            dismissButton = { androidx.compose.material3.TextButton({ ask = null }, Modifier.firstFocus(Unit)) { Text("Cancelar") } })
    }
}

/** Uma caixa de marcar: a linha inteira é o botão. */
@Composable
fun CheckLine(title: String, checked: Boolean, onChange: (Boolean) -> Unit, note: String? = null, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val fade = if (enabled) 1f else 0.45f
        androidx.compose.material3.Checkbox(checked, null, enabled = enabled)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface.copy(alpha = fade))
            if (!note.isNullOrEmpty()) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = fade))
        }
    }
}

/** Etiqueta de estado: ponto da cor do estado + texto. */
@Composable
fun StatusTag(text: String, color: Color, modifier: Modifier = Modifier) = Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color)); Spacer(Modifier.width(8.dp)); Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
}

/** Tela sem nada ainda: o que é, e o primeiro passo. */
@Composable
fun Blank(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, actions: @Composable ColumnScope.() -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(24.dp, 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Ring(1f, size = 88.dp, thickness = 6.dp, color = MaterialTheme.colorScheme.primary) { Icon(icon, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.onSurface) }
        Text(title, Modifier.padding(top = 8.dp).semantics { heading() }, style = MaterialTheme.typography.headlineSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Text(text, Modifier.widthIn(max = 460.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        actions()
    }
}

/** O endereço leva a um app que saiu do aparelho (atalho antigo, link guardado): diz isso, em vez de uma tela em branco. */
@Composable
internal fun GoneApp(appId: String, pad: PaddingValues) {
    val apps by LocalContext.current.container.apps.collectAsState()
    if (apps?.none { it.id == appId } == true) Blank(QIcons.Unlink, "Este app não está mais aqui", "Ele foi removido do Quil. Se você tem o arquivo ou uma cópia dele, traga de volta em Importar.", Modifier.padding(pad))
}

/** Aviso com cor de estado, dentro da tela. [action]: o que resolve. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, icon: ImageVector = QIcons.Info, bad: Boolean = false, action: String? = null, onAction: () -> Unit = {}) {
    val c = MaterialTheme.colorScheme; val ink = if (bad) c.onErrorContainer else c.onSecondaryContainer
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = if (bad) c.errorContainer else c.secondaryContainer) {
        Column(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = if (action != null) 4.dp else 12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(icon, null, Modifier.size(20.dp), tint = ink)
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = ink)
            }
            // embaixo do texto, não ao lado: ao lado, num telefone, o texto virava uma coluna de três palavras
            if (action != null) androidx.compose.material3.TextButton(onAction, Modifier.align(Alignment.End)) { Text(action, color = ink) }
        }
    }
}

internal fun bytes(b: Long): String = when { b >= 1L shl 30 -> "%.1f GB".format(java.util.Locale("pt", "BR"), b / 1073741824.0); b >= 1L shl 20 -> "${b / 1048576} MB"; b >= 1024 -> "${b / 1024} KB"; else -> "$b bytes" }

/** O cartão do Quil: a mesma cor dos grupos de linhas. */
@Composable
fun Card(modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.medium, colors: androidx.compose.material3.CardColors = androidx.compose.material3.CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), content: @Composable ColumnScope.() -> Unit) =
    androidx.compose.material3.Card(modifier, shape, colors, content = content)
@Composable
fun Card(onClick: () -> Unit, modifier: Modifier = Modifier, shape: androidx.compose.ui.graphics.Shape = MaterialTheme.shapes.medium, colors: androidx.compose.material3.CardColors = androidx.compose.material3.CardDefaults.cardColors(MaterialTheme.colorScheme.surfaceContainer), content: @Composable ColumnScope.() -> Unit) =
    androidx.compose.material3.Card(onClick, modifier, shape = shape, colors = colors, content = content)
