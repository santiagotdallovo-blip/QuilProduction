@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.santiovox.quilproduction.data.LibraryView
import com.santiovox.quilproduction.desk.DocText
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.desk.FileKind
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.runtime.ArchiveItem
import com.santiovox.quilproduction.runtime.ArchiveLimits
import com.santiovox.quilproduction.runtime.ArchiveModule
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.MimeTypes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import com.santiovox.quilproduction.runtime.wipe

private fun icon(k: FileKind): ImageVector = when (k) { FileKind.FOLDER -> QIcons.Folder; FileKind.ARCHIVE -> QIcons.FolderArchive; FileKind.TEXT, FileKind.DOCUMENT -> QIcons.FileText; FileKind.IMAGE -> QIcons.Camera; FileKind.AUDIO -> QIcons.AudioLines; FileKind.VIDEO -> QIcons.Play; FileKind.PROGRAM -> QIcons.AppWindow; FileKind.PAGE -> QIcons.Code; FileKind.OTHER -> QIcons.File }
private fun things(n: Int) = FileDesk.count(n, "item", "itens")

/** A central de arquivos: a pasta do Quil e, se a pessoa liberar, a memória do aparelho. Extrai e cria compactados, lê textos em voz alta e importa programas. */
@Composable
fun FilesScreen(onBack: () -> Unit, onRead: () -> Unit, onImport: (Uri) -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf(FileDesk.allowed(c)) }; LifecycleResumeEffect(Unit) { access = FileDesk.allowed(c); onPauseOrDispose { } }
    val places = remember(access) { FileDesk.places(c) }
    var placeId by rememberSaveable { mutableStateOf("quil") }; var path by rememberSaveable { mutableStateOf("") }
    val place = places.firstOrNull { it.id == placeId } ?: places[0]; val dir = if (path.isEmpty() || place.id != placeId) place.dir else File(place.dir, path)
    var order by rememberSaveable { mutableStateOf(FileDesk.Order.NAME) }; var hidden by rememberSaveable { mutableStateOf(false) }; var find by rememberSaveable { mutableStateOf<String?>(null) }
    var chosen by remember(dir.path) { mutableStateOf(setOf<String>()) }; var picking by remember(dir.path) { mutableStateOf(false) }
    var clip by remember { mutableStateOf<Pair<List<File>, Boolean>?>(null) }
    var sheet by remember { mutableStateOf<File?>(null) }; var inside by rememberSaveable { mutableStateOf<String?>(null) }
    var ask by remember { mutableStateOf<Ask?>(null) }; var menu by remember { mutableStateOf(false) }
    val change by FileDesk.changes.collectAsState(); var again by remember { mutableStateOf(0) }
    val files by produceState<List<File>?>(null, dir.path, order, hidden, change, again) { value = withContext(Dispatchers.IO) { if (!dir.isDirectory) null else FileDesk.list(dir, order, hidden) } ?: emptyList<File>().also { if (path.isNotEmpty() && !dir.isDirectory) path = path.substringBeforeLast('/', "") } }
    val shown = files?.filter { find.isNullOrBlank() || LibraryView.fold(it.name).contains(LibraryView.fold(find!!.trim())) }

    val bring = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty() && !FileDesk.start(c, if (uris.size == 1) "Trazendo o arquivo" else "Trazendo ${uris.size} arquivos") { add, go -> val made = uris.map { FileDesk.bring(c.applicationContext, it, dir, add, go) }; (if (made.size == 1) "«${made[0].name}» está aqui." else "${made.size} arquivos estão aqui.") to made.last() }) busy(c)
    }
    var saving by remember { mutableStateOf<File?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val f = saving; saving = null
        if (uri != null && f != null && !FileDesk.start(c, "Salvando ${f.name}", f.length()) { add, go ->
            (c.contentResolver.openOutputStream(uri, "wt") ?: throw java.io.IOException("O destino não aceitou o arquivo.")).use { o -> f.inputStream().use { i -> val b = ByteArray(256 * 1024); while (true) { if (!go()) { runCatching { android.provider.DocumentsContract.deleteDocument(c.contentResolver, uri) }; throw BridgeException("cancelled", "") }; val n = i.read(b); if (n < 0) break; o.write(b, 0, n); add(n.toLong()) } } }
            "«${f.name}» salvo onde você escolheu." to null
        }) busy(c)
    }
    val permit = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { access = it }
    fun allow() { if (Build.VERSION.SDK_INT >= 30) runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))) }.onFailure { runCatching { c.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } } else permit.launch(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) }

    fun stopPicking() { chosen = emptySet(); picking = false }
    fun go(p: File) { find = null; path = p.relativeTo(place.dir).invariantSeparatorsPath.let { if (it == ".") "" else it } }
    val up = { if (inside != null) inside = null else if (picking) stopPicking() else if (find != null) find = null else if (path.isNotEmpty()) path = path.substringBeforeLast('/', "") else onBack() }
    BackHandler(inside != null || picking || find != null || path.isNotEmpty()) { up() }
    fun openWith(f: File) = scope.launch { val u = withContext(Dispatchers.IO) { runCatching { FileDesk.uri(c, f) }.getOrNull() } ?: return@launch; runCatching { c.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(u, MimeTypes.forName(f.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Abrir ${f.name}")) } }
    fun share(list: List<File>) = scope.launch {
        val u = withContext(Dispatchers.IO) { runCatching { list.filter { it.isFile }.map { FileDesk.uri(c, it) } }.getOrNull() }.orEmpty(); if (u.isEmpty()) return@launch
        val i = if (u.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, u[0]).setType(MimeTypes.forName(list.first { it.isFile }.name)) else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(u)).setType("*/*")
        i.clipData = android.content.ClipData.newRawUri("", u[0]).also { d -> u.drop(1).forEach { d.addItem(android.content.ClipData.Item(it)) } }
        runCatching { c.startActivity(Intent.createChooser(i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Compartilhar")) }
    }
    fun paste() { val (list, move) = clip ?: return; clip = null; val target = dir
        if (!FileDesk.start(c, (if (move) "Movendo " else "Copiando ") + things(list.size), list.sumOf { FileDesk.size(it) }) { add, live -> var last: File? = null; list.forEach { last = if (move) FileDesk.move(it, target, add, live) else FileDesk.copy(it, target, add, live) }; (if (move) "Movido para " else "Copiado para ") + "«${target.name}»: ${things(list.size)}." to last }) busy(c) }

    val archive = inside?.let(::File)?.takeIf { it.isFile }
    if (archive != null) { ArchiveInside(archive, up, dir); return }
    Page(if (picking) things(chosen.size) else if (path.isEmpty()) "Arquivos" else dir.name, { up() }, actions = {
        if (picking) { TextButton({ chosen = if (chosen.size == shown?.size) emptySet() else shown.orEmpty().map { it.name }.toSet() }) { Text(if (chosen.size == shown?.size) "Nenhum" else "Todos") } }
        else {
            IconButton({ find = if (find == null) "" else null }) { Icon(if (find == null) QIcons.Search else QIcons.X, if (find == null) "Buscar nesta pasta" else "Fechar a busca") }
            Box {
                IconButton({ menu = true }) { Icon(QIcons.EllipsisVertical, "Mais opções da pasta") }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Nova pasta") }, { menu = false; ask = Ask.Folder(dir) }, leadingIcon = { Icon(QIcons.FolderPlus, null) })
                    DropdownMenuItem({ Text("Trazer do aparelho…") }, { menu = false; bring.launch(arrayOf("*/*")) }, leadingIcon = { Icon(QIcons.Download, null) })
                    DropdownMenuItem({ Text("Selecionar") }, { menu = false; picking = true }, leadingIcon = { Icon(QIcons.CircleCheck, null) })
                    FileDesk.Order.entries.forEach { o -> DropdownMenuItem({ Text("Ordenar: " + o.label.lowercase()) }, { menu = false; order = o }, leadingIcon = { Icon(QIcons.ArrowUpDown, null) }, trailingIcon = if (o == order) ({ Icon(QIcons.Check, "Em uso") }) else null) }
                    DropdownMenuItem({ Text(if (hidden) "Esconder os arquivos ocultos" else "Mostrar os arquivos ocultos") }, { menu = false; hidden = !hidden }, leadingIcon = { Icon(if (hidden) QIcons.EyeOff else QIcons.Eye, null) })
                }
            }
        }
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            find?.let { q -> OutlinedTextField(q, { find = it.take(80) }, Modifier.fillMaxWidth().padding(16.dp, 0.dp, 16.dp, 8.dp), singleLine = true, placeholder = { Text("Buscar em ${dir.name.ifEmpty { place.title }}") }, leadingIcon = { Icon(QIcons.Search, null) }, shape = MaterialTheme.shapes.extraLarge) }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                if (path.isEmpty()) places.forEach { p -> FilterChip(p.id == place.id, { placeId = p.id; path = "" }, { Text(p.title) }, leadingIcon = { Icon(if (p.id == "quil") QIcons.Package else if (p.id == "downloads") QIcons.Download else if (p.id == "aparelho") QIcons.Smartphone else QIcons.HardDrive, null, Modifier.size(18.dp)) }) }
                else { // o caminho: cada parte volta para aquela pasta
                    val parts = path.split('/'); TextButton({ path = "" }) { Text(place.title) }
                    parts.forEachIndexed { i, p -> Icon(QIcons.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.outline); TextButton({ path = parts.take(i + 1).joinToString("/") }, enabled = i < parts.lastIndex) { Text(p) } }
                }
            }
            val compact = LocalConfiguration.current.screenWidthDp < 480
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(8.dp, 4.dp, 8.dp, 24.dp)) {
                item { Column(Modifier.padding(horizontal = 8.dp), Arrangement.spacedBy(8.dp)) {
                    WorkCard { f -> val base = places.firstOrNull { f.canonicalPath.startsWith(it.dir.canonicalPath + File.separator) }; if (base != null) { placeId = base.id; path = (if (f.isDirectory) f else f.parentFile!!).relativeTo(base.dir).invariantSeparatorsPath.let { if (it == ".") "" else it } } }
                    if (!access && path.isEmpty()) {
                        if (FileDesk.canAsk()) Notice("Para ver os downloads, as fotos e os cartões aqui, libere o acesso aos arquivos nas configurações do Android. Sem isso, use “Trazer do aparelho”.", action = "Liberar no Android") { allow() }
                        else Notice("No Android 10, um app novo não pode ver a memória inteira. Use “Trazer do aparelho”, no menu desta tela.", action = "Trazer do aparelho") { bring.launch(arrayOf("*/*")) }
                    }
                } }
                if (shown == null) item { Box(Modifier.fillMaxWidth().padding(48.dp), Alignment.Center) { CircularProgressIndicator() } }
                else if (shown.isEmpty()) item {
                    if (!find.isNullOrBlank()) Blank(QIcons.Search, "Nada com “${find!!.trim()}”", "A busca olha só esta pasta.")
                    else Blank(QIcons.FolderOpen, "Pasta vazia", "Traga arquivos do aparelho, crie uma pasta ou cole o que você copiou.") { androidx.compose.material3.Button({ bring.launch(arrayOf("*/*")) }, Modifier.heightIn(min = 48.dp)) { Text("Trazer do aparelho") } }
                }
                else items(shown, key = { it.name }) { f ->
                    val k = FileDesk.kind(f); val on = f.name in chosen
                    fun flip() { chosen = if (on) chosen - f.name else chosen + f.name; picking = true }
                    Row(
                        Modifier.fillMaxWidth().background(if (on) MaterialTheme.colorScheme.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent, MaterialTheme.shapes.small)
                            .combinedClickable(role = Role.Button, onLongClickLabel = "Selecionar", onLongClick = { flip() }) { if (picking) flip() else if (f.isDirectory) go(f) else sheet = f }.semantics { if (picking) selected = on }
                            .heightIn(min = 60.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
                    ) {
                        if (picking) Checkbox(on, null) else Icon(icon(k), null, Modifier.size(26.dp), tint = if (k == FileKind.FOLDER || k == FileKind.ARCHIVE) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
                            Text((if (f.isDirectory) "Pasta" else bytes(f.length())) + if (compact) " · " + DateFormat.getDateInstance(DateFormat.SHORT, PT).format(Date(f.lastModified())) else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (!compact) Text(DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT).format(Date(f.lastModified())), style = MaterialTheme.typography.bodySmall.tabular(), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (!picking) IconButton({ sheet = f }) { Icon(QIcons.EllipsisVertical, "Opções de ${f.name}", Modifier.size(20.dp)) }
                    }
                }
            }
            if (picking && chosen.isNotEmpty()) { val list = shown.orEmpty().filter { it.name in chosen }
                Bar {
                    Act("Copiar", QIcons.Copy) { clip = list to false; stopPicking() }; Act("Mover", QIcons.Move) { clip = list to true; stopPicking() }; Act("Compactar", QIcons.FolderArchive) { ask = Ask.Pack(list, dir); stopPicking() }
                    if (list.any { it.isFile }) Act("Compartilhar", QIcons.Share2) { share(list); stopPicking() }; Act("Apagar", QIcons.Trash2) { ask = Ask.Delete(list); stopPicking() }
                }
            } else clip?.let { (list, move) -> Bar { Act("Colar ${things(list.size)} aqui", QIcons.ClipboardPaste) { paste() }; Act("Cancelar ${if (move) "a mudança" else "a cópia"}", QIcons.X) { clip = null } } }
        }
    }

    sheet?.let { f -> val k = FileDesk.kind(f); val close = { sheet = null }
        ModalBottomSheet(close) {
            Column(Modifier.verticalScrollable().navigationBarsPadding().padding(bottom = 16.dp)) {
                Line(f.name, icon = icon(k), note = if (f.isDirectory) "Pasta" else bytes(f.length()) + " · " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, PT).format(Date(f.lastModified())))
                @Composable fun act(t: String, i: ImageVector, note: String? = null, run: () -> Unit) = Line(t, icon = i, note = note, trailing = {}, onClick = { close(); run() })
                if (k == FileKind.ARCHIVE) { act("Ver o que tem dentro", QIcons.FolderOpen) { inside = f.path }; act("Extrair aqui", QIcons.FolderArchive, "Numa pasta nova, ao lado.") { if (!FileDesk.extract(c, f, dir)) busy(c) }; act("Conferir se está inteiro", QIcons.ShieldCheck) { if (!FileDesk.test(c, f)) busy(c) } }
                if (f.isFile && DocText.reads(f.name)) act("Ler em voz alta", QIcons.AudioLines) { ReadAloud.load(c, f); onRead() }
                if (k == FileKind.PROGRAM || k == FileKind.PAGE || k == FileKind.ARCHIVE || k == FileKind.OTHER) act("Importar no Quil", QIcons.Plus, "Vira um app separado dos outros. Nada é executado antes de você confirmar.") { scope.launch { withContext(Dispatchers.IO) { runCatching { FileDesk.uri(c, f) }.getOrNull() }?.let(onImport) } }
                if (f.isFile) { act("Abrir com outro app", QIcons.ExternalLink) { openWith(f) }; act("Compartilhar", QIcons.Share2) { share(listOf(f)) }; act("Salvar em outro lugar…", QIcons.Save) { saving = f; runCatching { save.launch(f.name) }.onFailure { saving = null } } }
                act("Copiar", QIcons.Copy) { clip = listOf(f) to false }; act("Mover", QIcons.Move) { clip = listOf(f) to true }; act("Renomear", QIcons.Pencil) { ask = Ask.Rename(f) }
                act("Compactar", QIcons.Archive) { ask = Ask.Pack(listOf(f), dir) }; act("Apagar", QIcons.Trash2) { ask = Ask.Delete(listOf(f)) }
            }
        }
    }
    ask?.let { AskDialog(it, { ask = null }) { again++ } }
}

private fun busy(c: android.content.Context) { android.widget.Toast.makeText(c, "Espere a operação de agora terminar", android.widget.Toast.LENGTH_LONG).show() }

@Composable
private fun Bar(content: @Composable () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) { FlowRow(Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp, 6.dp), Arrangement.SpaceEvenly) { content() } }

@Composable
private fun Act(text: String, icon: ImageVector, run: () -> Unit) = TextButton(run, contentPadding = PaddingValues(10.dp, 6.dp)) { Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(icon, null, Modifier.size(22.dp)); Text(text, style = MaterialTheme.typography.labelMedium) } }

private sealed class Ask {
    class Folder(val dir: File) : Ask(); class Rename(val f: File) : Ask(); class Delete(val list: List<File>) : Ask(); class Pack(val list: List<File>, val dir: File) : Ask()
}

@Composable
private fun AskDialog(a: Ask, onClose: () -> Unit, onDone: () -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(when (a) { is Ask.Rename -> a.f.name; is Ask.Pack -> if (a.list.size == 1) a.list[0].nameWithoutExtension else a.dir.name.ifEmpty { "arquivos" }; else -> "" }) }
    var problem by remember { mutableStateOf<String?>(null) }; var format by remember { mutableStateOf("zip") }; var password by remember { mutableStateOf("") }
    fun fail(t: String) { problem = t }
    AlertDialog(
        onClose,
        title = { Text(when (a) { is Ask.Folder -> "Nova pasta"; is Ask.Rename -> "Renomear"; is Ask.Delete -> if (a.list.size == 1) "Apagar «${a.list[0].name}»?" else "Apagar ${things(a.list.size)}?"; is Ask.Pack -> "Compactar ${things(a.list.size)}" }) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (a is Ask.Delete) Text("Some do aparelho na hora: não vai para a lixeira." + if (a.list.any { it.isDirectory }) " As pastas saem com tudo o que têm dentro." else "")
                else OutlinedTextField(name, { name = it; problem = null }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nome") }, isError = problem != null, supportingText = problem?.let { { Text(it) } })
                if (a is Ask.Pack) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { listOf("zip" to "ZIP", "7z" to "7z", "tar.gz" to "TAR.GZ").forEach { (f, t) -> FilterChip(format == f, { format = f }, { Text(t) }) } }
                    if (format == "7z") OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Senha (opcional)") }, supportingText = { Text("AES-256. Sem a senha, ninguém abre: nem o Quil.") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    else Text(if (format == "zip") "Abre em qualquer aparelho." else "Guarda bem os arquivos do Linux.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        confirmButton = {
            TextButton({
                val n = name.trim(); if (a !is Ask.Delete) FileDesk.checkName(n)?.let { return@TextButton fail(it) }
                when (a) {
                    is Ask.Folder -> if (File(a.dir, n).exists()) fail("Já existe algo com este nome.") else if (!File(a.dir, n).mkdir()) fail("O Android não deixou criar a pasta aqui.") else { onDone(); onClose() }
                    is Ask.Rename -> { val to = File(a.f.parentFile, n); if (n == a.f.name) onClose() else if (to.exists() && !to.name.equals(a.f.name, true)) fail("Já existe algo com este nome.") else if (!a.f.renameTo(to)) fail("O Android não deixou renomear.") else { onDone(); onClose() } }
                    is Ask.Delete -> { onClose(); if (!FileDesk.start(c, "Apagando ${things(a.list.size)}") { _, go -> var n2 = 0; a.list.forEach { if (!go()) throw BridgeException("cancelled", ""); if (!it.wipe()) throw java.io.IOException("O Android não deixou apagar «${it.name}»."); n2++ }; "${things(n2)} ${if (n2 == 1) "apagado" else "apagados"}." to null }) busy(c) }
                    is Ask.Pack -> { val out = FileDesk.free(a.dir, "$n.$format"); onClose(); if (!FileDesk.compress(c, a.list, out, format, password.takeIf { format == "7z" })) busy(c) }
                }
            }) { Text(when (a) { is Ask.Folder -> "Criar"; is Ask.Rename -> "Renomear"; is Ask.Delete -> "Apagar"; is Ask.Pack -> "Compactar" }, color = if (a is Ask.Delete) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        },
        dismissButton = { TextButton(onClose) { Text("Cancelar") } },
    )
}

/** Dentro de um compactado, sem extrair: navega pelas pastas e extrai tudo ou só o que for marcado. */
@Composable
private fun ArchiveInside(f: File, onBack: () -> Unit, to: File) {
    val c = LocalContext.current; var password by remember { mutableStateOf<String?>(null) }; var at by rememberSaveable { mutableStateOf("") }; var chosen by remember(at) { mutableStateOf(setOf<String>()) }
    val read by produceState<Result<List<ArchiveItem>>?>(null, f.path, password) { value = withContext(Dispatchers.IO) { runCatching { Archives.list(f, ArchiveLimits(Long.MAX_VALUE, 200_000), password, ArchiveModule.foreign(c)) { isActive } } } }
    val here = remember(read, at) { read?.getOrNull()?.let { all -> level(all, at) } }
    val back = { if (at.isEmpty()) onBack() else at = at.trimEnd('/').substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" } }
    BackHandler { back() }
    fun extract(only: Set<String>?) { if (FileDesk.extract(c, f, to, only, password)) onBack() else busy(c) }
    Page(if (at.isEmpty()) f.name else at.trimEnd('/').substringAfterLast('/'), { back() }) { pad ->
        val r = read
        if (r == null) Box(Modifier.fillMaxSize().padding(pad), Alignment.Center) { CircularProgressIndicator() }
        else if (r.isFailure) { val e = r.exceptionOrNull()
            Column(Modifier.padding(pad).padding(16.dp), Arrangement.spacedBy(12.dp)) {
                Notice(e?.message ?: "Não foi possível abrir.", icon = QIcons.TriangleAlert, bad = true)
                if (e is BridgeException && e.code == "password") { var p by remember { mutableStateOf("") }; OutlinedTextField(p, { p = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Senha") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)); androidx.compose.material3.Button({ password = p }, enabled = p.isNotEmpty()) { Text("Abrir com esta senha") } }
            }
        } else Column(Modifier.fillMaxSize().padding(pad)) { val all = r.getOrThrow()
            Text("${FileDesk.count(all.count { !it.isDir }, "arquivo", "arquivos")}, ${bytes(all.sumOf { it.size.coerceAtLeast(0) })} depois de extrair", Modifier.padding(20.dp, 0.dp, 20.dp, 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(8.dp, 0.dp, 8.dp, 24.dp)) {
                items(here.orEmpty(), key = { it.path }) { n -> val on = n.path in chosen
                    Row(Modifier.fillMaxWidth().combinedClickable(role = Role.Button) { if (n.folder) at = n.path + "/" else chosen = if (on) chosen - n.path else chosen + n.path }.heightIn(min = 56.dp).padding(12.dp, 4.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        Icon(if (n.folder) QIcons.Folder else icon(FileDesk.kind(n.name)), null, Modifier.size(24.dp), tint = if (n.folder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) { Text(n.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.MiddleEllipsis); Text((if (n.folder) FileDesk.count(n.files, "arquivo", "arquivos") + ", " else "") + bytes(n.size) + if (n.locked) " · com senha" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Checkbox(on, { chosen = if (on) chosen - n.path else chosen + n.path }, Modifier.semantics { this[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] = listOf("Marcar ${n.name}") })
                    }
                }
            }
            Bar { if (chosen.isEmpty()) Act("Extrair tudo", QIcons.FolderArchive) { extract(null) } else Act("Extrair ${things(chosen.size)}", QIcons.FolderArchive) { extract(chosen) } }
        }
    }
}

internal class ArchiveNode(val name: String, val path: String, val folder: Boolean, val size: Long, val files: Int, val locked: Boolean)

/** O que aparece numa pasta do compactado. Muitos zips não guardam as pastas, só os caminhos dos arquivos: elas saem daí. */
internal fun level(all: List<ArchiveItem>, at: String): List<ArchiveNode> {
    val folders = LinkedHashMap<String, LongArray>(); val out = ArrayList<ArchiveNode>()
    for (i in all) {
        val name = i.name.replace('\\', '/').trimStart('/').removePrefix("./"); if (!name.startsWith(at) || name.trimEnd('/') == at.trimEnd('/')) continue
        val rest = name.drop(at.length); val slash = rest.indexOf('/')
        if (slash >= 0 || i.isDir) { val n = if (slash >= 0) rest.take(slash) else rest; if (n.isEmpty()) continue; val s = folders.getOrPut(n) { LongArray(3) }; if (!i.isDir) { s[0] += i.size.coerceAtLeast(0); s[1]++; if (i.encrypted) s[2] = 1 } }
        else out += ArchiveNode(rest, name, false, i.size.coerceAtLeast(0), 1, i.encrypted)
    }
    val order = Comparator<ArchiveNode> { a, b -> FileDesk.natural(a.name, b.name) }
    return folders.map { (n, s) -> ArchiveNode(n, at + n, true, s[0], s[1].toInt(), s[2] > 0) }.sortedWith(order) + out.sortedWith(order)
}
