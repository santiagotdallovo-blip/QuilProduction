package com.santiovox.quilproduction.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.data.LibraryView
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.runtime.OfflineVoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.santiovox.quilproduction.runtime.wipe

private val SPEEDS = listOf(0.7f, 0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.75f, 2f, 2.5f)
private fun speed(v: Float) = "%.2f".format(java.util.Locale("pt", "BR"), v).trimEnd('0').trimEnd(',') + "×"

/** Leitura em voz alta: o texto acompanha a voz, e tocar num trecho lê a partir dele. */
@Composable
fun ReadingScreen(onBack: () -> Unit, onFiles: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val s by ReadAloud.state.collectAsState(); val loading by ReadAloud.loading.collectAsState(); val problem by ReadAloud.problem.collectAsState()
    var paste by rememberSaveable { mutableStateOf(false) }; var voices by rememberSaveable { mutableStateOf(false) }; var menu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            // o seletor empresta o arquivo; uma cópia temporária permite ler várias vezes (PDF, EPUB)
            val f = withContext(Dispatchers.IO) { runCatching { FileDesk.bring(c, uri, File(c.cacheDir, "leitura").apply { wipe(); mkdirs() }, {}, { true }) }.getOrNull() }
            if (f != null) ReadAloud.load(c, f, delete = true) else android.widget.Toast.makeText(c, "Não foi possível abrir este arquivo", android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val open = { picker.launch(arrayOf("*/*")) }
    Page(s?.title ?: "Leitura em voz alta", onBack, arrive = s != null, actions = {
        if (s != null) {
            IconButton({ menu = true }) { Icon(QIcons.EllipsisVertical, "Mais opções da leitura") }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("Abrir outro documento") }, { menu = false; open() }, leadingIcon = { Icon(QIcons.FileText, null) })
                DropdownMenuItem({ Text("Gravar em áudio") }, { menu = false; if (!ReadAloud.save(c)) android.widget.Toast.makeText(c, "Espere a operação em Arquivos terminar", android.widget.Toast.LENGTH_LONG).show() }, leadingIcon = { Icon(QIcons.AudioLines, null) })
                DropdownMenuItem({ Text("Fechar o texto") }, { menu = false; ReadAloud.close(c) }, leadingIcon = { Icon(QIcons.X, null) })
            }
        }
    }) { pad ->
        val doc = s; val l = loading
        if (l != null) Column(Modifier.fillMaxSize().padding(pad).padding(32.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            if (l.pages > 1) Ring(l.page.toFloat() / l.pages, size = 96.dp, label = "Páginas lidas") { Text("${l.page}/${l.pages}", style = MaterialTheme.typography.titleSmall) } else CircularProgressIndicator()
            Text("Lendo ${l.name}", style = MaterialTheme.typography.titleMedium); OutlinedButton({ ReadAloud.cancelLoading() }) { Text("Cancelar") }
        } else if (doc == null) Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            problem?.let { Notice(it, icon = QIcons.TriangleAlert, bad = true, action = "Entendi") { ReadAloud.forgetProblem() } }
            Blank(QIcons.AudioLines, "O que vamos ouvir?", "PDF, Word, EPUB, páginas, textos e até fotos de texto. A voz vem no Quil e funciona sem internet.") {
                Button(open, Modifier.heightIn(min = 48.dp).firstFocus(frames = 90)) { Text("Abrir um documento") }
                OutlinedButton({ paste = true }, Modifier.heightIn(min = 48.dp)) { Text("Escrever ou colar um texto") }
                TextButton(onFiles) { Text("Escolher em Arquivos") }
            }
            Group { VoiceLine { voices = true }; SpeedLine() }
            WorkCard()
        } else Column(Modifier.fillMaxSize().padding(pad)) {
            val list = rememberLazyListState()
            LaunchedEffect(doc.at, doc.title) { if (list.layoutInfo.visibleItemsInfo.none { it.index == doc.at + 1 && it.offset >= 0 && it.offset + it.size <= list.layoutInfo.viewportEndOffset }) list.animateScrollToItem(doc.at + 1, -120) }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, contentPadding = PaddingValues(12.dp, 4.dp, 12.dp, 24.dp)) {
                item { Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { doc.note?.let { Notice(it) }; doc.error?.let { Notice(it, icon = QIcons.TriangleAlert, bad = true) }; WorkCard() } }
                itemsIndexed(doc.parts) { i, r ->
                    val here = i == doc.at; val mark = SpanStyle(background = MaterialTheme.colorScheme.primary, color = MaterialTheme.colorScheme.onPrimary); val w = doc.word?.takeIf { here && it.first >= r.first && it.last <= r.last }
                    Text(
                        buildAnnotatedString { val t = doc.text; if (w == null) append(t, r.first, r.last + 1) else { append(t, r.first, w.first); withStyle(mark) { append(t, w.first, w.last + 1) }; append(t, w.last + 1, r.last + 1) } },
                        Modifier.widthIn(max = 720.dp).fillMaxWidth().clip(MaterialTheme.shapes.small).background(if (here) MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.ui.graphics.Color.Transparent)
                            .clickable(onClickLabel = "Ler a partir daqui") { ReadAloud.jump(c, i, talk = true) }.padding(12.dp, 10.dp),
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = MaterialTheme.typography.bodyLarge.fontSize * 1.6f),
                    )
                }
            }
            Player(doc) { voices = true }
        }
    }
    if (paste) PasteDialog({ paste = false }) { paste = false; ReadAloud.open(c, it.trim().lineSequence().first().take(60), it) }
    if (voices) VoiceDialog { voices = false }
}

@Composable
private fun Player(s: ReadAloud.State, onVoice: () -> Unit) {
    val c = LocalContext.current; var tick by remember { mutableStateOf(0) }; var speeds by remember { mutableStateOf(false) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp, 4.dp, 16.dp, 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (s.parts.size > 1) Row(Modifier.widthIn(max = 720.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                var drag by remember(s.at) { mutableStateOf(s.at.toFloat()) }
                Slider(drag, { drag = it }, Modifier.weight(1f).semantics { contentDescription = "Ponto da leitura"; stateDescription = "Trecho ${s.at + 1} de ${s.parts.size}" }, valueRange = 0f..s.parts.lastIndex.toFloat(), onValueChangeFinished = { ReadAloud.jump(c, drag.toInt()) })
                Text("${s.at + 1} de ${s.parts.size}", style = MaterialTheme.typography.labelMedium.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(Modifier.widthIn(max = 480.dp).fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Box {
                    TextButton({ speeds = true }, Modifier.widthIn(min = 72.dp).semantics { contentDescription = "Velocidade: " + speed(ReadAloud.rate(c)) }) { tick.let { Text(speed(ReadAloud.rate(c)), style = MaterialTheme.typography.titleSmall) } }
                    DropdownMenu(speeds, { speeds = false }) { SPEEDS.forEach { v -> DropdownMenuItem({ Text(speed(v)) }, { speeds = false; ReadAloud.setRate(c, v); tick++ }) } }
                }
                IconButton({ ReadAloud.jump(c, s.at - 1) }, enabled = s.at > 0) { Icon(QIcons.SkipBack, "Trecho anterior") }
                FilledIconButton({ ReadAloud.toggle(c) }, Modifier.size(64.dp)) { Icon(if (s.playing) QIcons.Pause else QIcons.Play, if (s.playing) "Pausar" else "Ouvir", Modifier.size(28.dp)) }
                IconButton({ ReadAloud.jump(c, s.at + 1) }, enabled = s.at < s.parts.lastIndex) { Icon(QIcons.SkipForward, "Próximo trecho") }
                Box(Modifier.widthIn(min = 72.dp), Alignment.Center) { IconButton(onVoice) { Icon(QIcons.Languages, "Escolher a voz") } }
            }
        }
    }
}

@Composable
private fun VoiceLine(onPick: () -> Unit) { val c = LocalContext.current; Line("Voz", icon = QIcons.Languages, note = if (ReadAloud.chosen(c)) voiceName(ReadAloud.voice(c)) else if (ReadAloud.state.collectAsState().value == null) "Automática: segue o idioma do texto" else "Automática: " + voiceName(ReadAloud.voice(c)), onClick = onPick) }

@Composable
private fun SpeedLine() { val c = LocalContext.current; var v by remember { mutableStateOf(ReadAloud.rate(c)) }; PickLine("Velocidade", SPEEDS, SPEEDS.minBy { kotlin.math.abs(it - v) }, ::speed, { v = it; ReadAloud.setRate(c, it) }, QIcons.Gauge) }

private fun voiceName(v: OfflineVoice.Voice): String = java.util.Locale.forLanguageTag(v.lang).let { l -> l.getDisplayName(PT).takeIf { it.isNotBlank() && it != v.lang }?.replaceFirstChar { it.uppercase() } } ?: v.name

@Composable
private fun PasteDialog(onClose: () -> Unit, onRead: (String) -> Unit) {
    var t by rememberSaveable { mutableStateOf("") }
    AlertDialog(onClose, title = { Text("Texto para ouvir") }, text = { OutlinedTextField(t, { t = it }, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 320.dp), placeholder = { Text("Escreva ou cole aqui") }) },
        confirmButton = { TextButton({ onRead(t) }, enabled = t.isNotBlank()) { Text("Ler") } }, dismissButton = { TextButton(onClose) { Text("Cancelar") } })
}

@Composable
private fun VoiceDialog(onClose: () -> Unit) {
    val c = LocalContext.current; var find by remember { mutableStateOf("") }; val mine = ReadAloud.voice(c).file
    val all = remember { val here = java.util.Locale.getDefault().language; OfflineVoice.voices(c).map { it to voiceName(it) }.sortedWith(compareByDescending<Pair<OfflineVoice.Voice, String>> { it.first.file == mine }.thenByDescending { it.first.lang.substringBefore('-') == here }.thenBy { it.second }) }
    val shown = all.filter { find.isBlank() || LibraryView.fold(it.second + " " + it.first.name).contains(LibraryView.fold(find.trim())) }
    AlertDialog(onClose, title = { Text("Voz da leitura") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(find, { find = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Buscar entre ${all.size} idiomas") }, leadingIcon = { Icon(QIcons.Search, null) }, shape = MaterialTheme.shapes.extraLarge)
            LazyColumn(Modifier.heightIn(max = 360.dp)) { if (find.isBlank()) item { ChoiceLine("Automática", !ReadAloud.chosen(c), { ReadAloud.setVoice(c, null); onClose() }, "Segue o idioma de cada texto") }; items(shown, key = { it.first.file }) { (v, n) -> ChoiceLine(n, ReadAloud.chosen(c) && v.file == mine, { ReadAloud.setVoice(c, v.id); onClose() }) } }
        }
    }, confirmButton = { TextButton(onClose) { Text("Fechar") } })
}

/** O que a central de arquivos está fazendo agora, ou como terminou o último trabalho. Aparece em toda tela que pode começar um. */
@Composable
internal fun WorkCard(modifier: Modifier = Modifier, onOpen: ((File) -> Unit)? = null) {
    val w by FileDesk.work.collectAsState(); val e by FileDesk.end.collectAsState()
    w?.let { k ->
        Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
            Row(Modifier.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
                val part = if (k.total > 0) (k.done.toFloat() / k.total).coerceIn(0f, 1f) else null
                if (part != null) Ring(part, size = 44.dp, label = k.title) { Text("${(part * 100).toInt()}", style = MaterialTheme.typography.labelSmall) } else CircularProgressIndicator(Modifier.size(32.dp), strokeWidth = 3.dp)
                Spacer(Modifier.width(16.dp))
                Column(Modifier.weight(1f)) { Text(k.title, style = MaterialTheme.typography.titleSmall); Text(k.note ?: if (k.cancelling) "Cancelando…" else if (k.done > 0) bytes(k.done) + if (k.total > 0) " de ${bytes(k.total)}" else "" else "Trabalhando…", style = MaterialTheme.typography.bodySmall) }
                TextButton({ FileDesk.cancel() }, enabled = !k.cancelling) { Text("Cancelar") }
            }
        }
    }
    e?.let { r ->
        if (r.password) PasswordDialog(r.text, r.archive?.name.orEmpty(), { FileDesk.seen() }) { p -> FileDesk.seen(); r.retry?.invoke(p) }
        else Notice(r.text, modifier, if (r.ok) QIcons.CircleCheck else QIcons.TriangleAlert, bad = !r.ok, action = if (r.ok && r.at != null && onOpen != null) "Mostrar" else "Entendi") { FileDesk.seen(); if (r.ok) r.at?.let { onOpen?.invoke(it) } }
    }
}

@Composable
private fun PasswordDialog(why: String, name: String, onClose: () -> Unit, onTry: (String) -> Unit) {
    var p by remember { mutableStateOf("") }; var seen by remember { mutableStateOf(false) }
    AlertDialog(onClose, title = { Text("Senha de $name") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(why)
            OutlinedTextField(p, { p = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Senha") }, visualTransformation = if (seen) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password), trailingIcon = { IconButton({ seen = !seen }) { Icon(if (seen) QIcons.EyeOff else QIcons.Eye, if (seen) "Esconder a senha" else "Mostrar a senha") } })
        }
    }, confirmButton = { TextButton({ onTry(p) }, enabled = p.isNotEmpty()) { Text("Continuar") } }, dismissButton = { TextButton(onClose) { Text("Cancelar") } })
}
