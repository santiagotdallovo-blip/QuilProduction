@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.widget.FrameLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.santiovox.quilproduction.WidgetConfigActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.WidgetLook
import com.santiovox.quilproduction.runtime.WidgetSpec
import com.santiovox.quilproduction.runtime.WidgetStore
import kotlinx.coroutines.delay

/** O widget de verdade (o mesmo desenho que vai para a tela inicial), só que sem reagir ao toque. */
@Composable
internal fun WidgetPreview(appId: String?, name: String, look: WidgetLook, revision: Int, modifier: Modifier = Modifier) {
    val label = "Prévia do widget"
    AndroidView(
        factory = { FrameLayout(it) }, modifier = modifier.fillMaxWidth().height(130.dp).semantics { contentDescription = label },
        update = { frame ->
            @Suppress("UNUSED_EXPRESSION") revision
            frame.removeAllViews()
            runCatching { frame.addView(WidgetStore.build(frame.context.applicationContext, appId, name, look, 0, 260 to 130).apply(frame.context.applicationContext, frame)) }
            // a prévia não abre o app: o toque é do cartão em volta
            fun still(v: android.view.View) { v.isClickable = false; v.isFocusable = false; if (v is android.view.ViewGroup) for (i in 0 until v.childCount) still(v.getChildAt(i)) }
            still(frame)
        },
    )
}

internal fun widgetTitle(name: String) = if (name == WidgetSpec.MAIN) "Principal" else name

/** Central de widgets (V5 M-13): o que está na tela, com o visual de cada um, e o que cada app oferece. */
@Composable
fun WidgetsScreen(onBack: () -> Unit) {
    val c = LocalContext.current
    val apps by remember { c.container.repository.observeAll() }.collectAsState(initial = emptyList())
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_500); revision++ } } // a pessoa volta da tela inicial com um widget a mais ou a menos
    val placed = remember(revision) { WidgetStore.placed(c) }
    val offers = remember(revision, apps) { apps.flatMap { a -> WidgetStore.names(c, a.id).map { a to it } } }
    var error by remember { mutableStateOf<String?>(null) }

    Page("Widgets", onBack) { pad ->
        if (placed.isEmpty() && offers.isEmpty()) { Blank(QIcons.LayoutTemplate, "Nenhum widget ainda", "Um widget mostra dados de um app na tela inicial, com o app fechado. Ele aparece aqui depois que um app com a permissão de widgets é aberto.", Modifier.padding(pad)); return@Page }
        LazyVerticalGrid(GridCells.Adaptive(300.dp), Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            fun title(text: String) = item(span = { GridItemSpan(maxLineSpan) }) { GroupTitle(text) }
            error?.let { item(span = { GridItemSpan(maxLineSpan) }) { Text(it, color = MaterialTheme.colorScheme.error) } }
            title("Na tela inicial")
            if (placed.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("Nenhum widget do Quil na tela inicial.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(placed, key = { "p$it" }) { id ->
                val app = apps.firstOrNull { it.id == WidgetStore.appOf(c, id) }
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        WidgetPreview(app?.id, WidgetStore.nameOf(c, id), WidgetStore.look(c, id), revision)
                        Text(app?.let { "${it.name} · ${widgetTitle(WidgetStore.nameOf(c, id))}" } ?: "Sem app escolhido", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(onClick = { c.startActivity(WidgetConfigActivity.intent(c, id)) }) { Text("Conteúdo e visual") }
                    }
                }
            }
            title("Oferecidos pelos apps")
            if (offers.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("Nenhum app publicou um widget ainda. Eles aparecem aqui depois que o app usa a permissão de widgets pela primeira vez.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(offers, key = { "o${it.first.id}/${it.second}" }) { (app, name) ->
                Card {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        WidgetPreview(app.id, name, WidgetLook(), revision)
                        Text("${app.name} · ${widgetTitle(name)}", style = MaterialTheme.typography.titleSmall)
                        Button(onClick = { error = runCatching { WidgetStore.pin(c, app.id, name, "medium") }.fold({ ok -> if (ok) null else "A tela inicial não aceitou o pedido." }, { it.message }) }) { Text("Pôr na tela inicial") }
                    }
                }
            }
        }
    }
}

/** Escolha do conteúdo e do visual de UM widget da tela. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WidgetConfigScreen(widget: Int, onDone: () -> Unit, onCancel: () -> Unit) {
    val c = LocalContext.current
    val apps by remember { c.container.repository.observeAll() }.collectAsState(initial = emptyList())
    val offers = remember(apps) { apps.flatMap { a -> WidgetStore.names(c, a.id).map { a to it } } }
    var chosen by remember { mutableStateOf(WidgetStore.appOf(c, widget)?.let { it to WidgetStore.nameOf(c, widget) }) }
    val start = remember { WidgetStore.look(c, widget) }
    var theme by remember { mutableStateOf(start.theme) }
    var opacity by remember { mutableStateOf(start.opacity.toFloat()) }
    var scale by remember { mutableStateOf(start.scale.toFloat()) }
    val look = WidgetLook(theme, opacity.toInt(), scale.toInt())

    Scaffold(
        topBar = { TopAppBar(title = { Text("Widget do Quil") }, navigationIcon = { IconButton(onClick = onCancel) { Icon(QIcons.ArrowLeft, contentDescription = "Voltar") } }) },
        bottomBar = {
            Button(enabled = chosen != null, modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), onClick = {
                chosen?.let { (app, name) -> WidgetStore.bind(c, widget, app, name); WidgetStore.setLook(c, widget, look); WidgetStore.render(c, widget); onDone() }
            }) { Text("Usar este widget") }
        },
    ) { pad ->
        LazyVerticalGrid(GridCells.Adaptive(300.dp), Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    WidgetPreview(chosen?.first, chosen?.second ?: WidgetSpec.MAIN, look, 0)
                    Text("Fundo", style = MaterialTheme.typography.titleSmall)
                    ExitIconChoice(WidgetLook.THEMES.map { it.first }, theme, { t -> WidgetLook.THEMES.first { it.first == t }.second }) { theme = it }
                    if (theme != "clear") { Text("Opacidade do fundo: ${opacity.toInt()}%"); Slider(opacity, { opacity = it }, valueRange = 0f..100f, modifier = Modifier.semantics { contentDescription = "Opacidade do fundo"; stateDescription = "${opacity.toInt()}%" }) }
                    Text("Tamanho do texto: ${scale.toInt()}%"); Slider(scale, { scale = it }, valueRange = 80f..150f, modifier = Modifier.semantics { contentDescription = "Tamanho do texto"; stateDescription = "${scale.toInt()}%" })
                    Text("O que mostrar", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                    if (offers.isEmpty()) Text("Nenhum app publicou um widget ainda. Abra um app que tenha widgets e volte aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            items(offers, key = { it.first.id + "/" + it.second }) { (app: AppEntity, name) ->
                val on = chosen == app.id to name
                Card(Modifier.clickable(onClickLabel = "Escolher") { chosen = app.id to name }, colors = if (on) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer) else CardDefaults.cardColors()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        WidgetPreview(app.id, name, WidgetLook(), 0)
                        Row(verticalAlignment = Alignment.CenterVertically) { Text("${app.name}: ${widgetTitle(name)}", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); if (on) Icon(QIcons.CircleCheck, "Escolhido", tint = MaterialTheme.colorScheme.primary) }
                    }
                }
            }
        }
    }
}
