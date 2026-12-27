package com.santiovox.quilproduction.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.games.Compat
import com.santiovox.quilproduction.games.CompatRecord
import com.santiovox.quilproduction.games.CompatState
import com.santiovox.quilproduction.games.FoundGame
import com.santiovox.quilproduction.games.Game
import com.santiovox.quilproduction.games.GameFinder
import com.santiovox.quilproduction.games.GameSaves
import com.santiovox.quilproduction.games.SavePoint
import com.santiovox.quilproduction.games.Shop
import com.santiovox.quilproduction.games.Streaming
import com.santiovox.quilproduction.games.TreeFolder
import com.santiovox.quilproduction.runtime.SystemPicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.text.DateFormat

private fun date(t: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT).format(t)
private fun fileName(c: Context, u: Uri) = runCatching { c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } }.getOrNull() ?: u.lastPathSegment?.substringAfterLast('/') ?: "jogo"
private fun treeName(u: Uri) = android.provider.DocumentsContract.getTreeDocumentId(u).substringAfterLast('/').substringAfterLast(':').ifEmpty { "Jogos" }

/** A ficha de um jogo: jogar, instalar, cuidar dos arquivos, do progresso e das provas de compatibilidade. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GameScreen(id: String, onBack: () -> Unit, onPlay: (String) -> Unit, onApp: (String) -> Unit) {
    val c = LocalContext.current; val games = c.container.games; val scope = rememberCoroutineScope()
    val revision by games.store.revision.collectAsState(); val accounts by games.steam.accountsFlow.collectAsState(); val account = remember(accounts) { games.steam.active() }
    var looked by remember(id) { mutableStateOf(false) }
    val g by produceState<Game?>(null, id, revision, account?.id) { value = games.store.get(id, account?.let { "steam:${it.id}" }); looked = true }
    val records by produceState<List<CompatRecord>>(emptyList(), id, revision) { value = games.store.records(id) }
    val about by produceState<JSONObject?>(null, id, account?.id) { if (id.startsWith("steam:")) value = runCatching { games.steam.about(id.substringAfter(':'), account) }.getOrNull() }
    val jobs by games.installer.jobs.collectAsState(); val job = jobs.lastOrNull { it.gameId == id && it.state != com.santiovox.quilproduction.games.InstallJob.State.DONE }
    var installing by remember { mutableStateOf(false) }; var updating by remember { mutableStateOf(false) }; var removing by remember { mutableStateOf(false) }; var verdict by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }; var said by remember { mutableStateOf<String?>(null) }; var menu by remember { mutableStateOf(false) }
    val game = g ?: return Page("Jogo", onBack) { pad -> if (looked) Blank(QIcons.Unlink, "Este jogo não está mais aqui", "Ele saiu da sua lista. Atualize a lista em Jogos ou adicione de novo.", Modifier.padding(pad)) }
    fun work(label: String, action: suspend () -> String?) { if (busy != null) return; busy = label; said = null; scope.launch { said = try { action() } catch (e: Exception) { e.message ?: "Não deu certo." }; busy = null } }

    Page(game.title, onBack, actions = {
        IconButton({ scope.launch { games.store.setFavorite(id, !game.favorite) } }) { Icon(QIcons.Heart, if (game.favorite) "Tirar dos favoritos" else "Favoritar", tint = if (game.favorite) MaterialTheme.colorScheme.primary else androidx.compose.material3.LocalContentColor.current) }
        IconButton({ menu = true }) { Icon(QIcons.EllipsisVertical, "Mais ações") }
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem({ Text(if (game.hidden) "Mostrar na estante" else "Esconder da estante") }, { menu = false; scope.launch { games.store.setHidden(id, !game.hidden) } })
            game.appId?.let { a -> DropdownMenuItem({ Text("Detalhes do app") }, { menu = false; onApp(a) }) }
            if (game.shop == Shop.STEAM) DropdownMenuItem({ Text("Ver na loja da Steam") }, { menu = false; runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://store.steampowered.com/app/${game.shopId}/"))) } })
        }
    }) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Banner(game)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    game.appId != null -> Button({ onPlay(game.appId) }, Modifier.firstFocus()) { Icon(QIcons.Play, null, Modifier.size(18.dp)); Text("Jogar no aparelho", Modifier.padding(start = 8.dp)) }
                    job == null -> Button({ installing = true }, Modifier.firstFocus()) { Icon(QIcons.Download, null, Modifier.size(18.dp)); Text("Instalar no aparelho", Modifier.padding(start = 8.dp)) }
                }
                if (game.shop != Shop.LOCAL || game.appId != null) FilledTonalButton({ verdict = true }) { Text("Dizer como rodou") }
            }
            busy?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, style = MaterialTheme.typography.bodySmall) }
            said?.let { Notice(it, action = "Fechar") { said = null } }
            if (job != null) JobsList(listOf(job))

            if (game.appId != null) {
                val origin = remember(game.appId, revision) { games.installer.origin(game.appId) }
                GroupTitle("Neste aparelho")
                Group {
                    Line("Espaço usado", icon = QIcons.HardDrive, note = bytes(game.bytes), trailing = {})
                    if (origin != null) {
                        Line("Conferir os arquivos", icon = QIcons.ShieldCheck, note = "Compara cada arquivo com o da instalação e conserta o que estiver diferente.", enabled = busy == null, onClick = {
                            work("Conferindo os arquivos…") {
                                val r = games.installer.check(game.appId, repair = true)
                                when { r.bad.isEmpty() -> "Os ${r.files} arquivos estão certos."; r.fixed == r.bad.size -> "${r.fixed} de ${r.files} arquivos estavam diferentes e foram consertados."; else -> "${r.bad.size - r.fixed} arquivos continuam diferentes. ${r.note}" }
                            }
                        })
                        Line("Atualizar", icon = QIcons.RefreshCw, note = "Copia só o que mudou. A versão atual continua valendo até o fim.", enabled = busy == null && job == null, onClick = {
                            if (origin.optString("kind") == "pasta") runCatching { games.installer.start(id, game.title, "pasta", origin.getString("source"), origin.optString("sub"), updateOf = game.appId) }.onFailure { said = it.message } else updating = true
                        })
                    }
                    Line("Desinstalar", icon = QIcons.Trash2, note = "O progresso pode ficar guardado.", enabled = busy == null, onClick = { removing = true })
                }
                SavesSection(game, busy == null, ::work)
            } else KeptSaves(id)

            GroupTitle("Compatibilidade neste aparelho")
            Group {
                Line(game.compat.label, icon = QIcons.CircleCheck, note = when { records.isEmpty() -> "Nenhum teste registrado."; else -> "${records.size} " + (if (records.size == 1) "registro" else "registros") + ", o último em ${date(records[0].at)}" }, noteColor = compatColor(game.compat), trailing = {})
                if (game.deck > 0) Line("Steam Deck: " + listOf("", "não roda", "jogável", "verificado").getOrElse(game.deck) { "sem nota" }, icon = QIcons.Joystick, note = "Nota da Valve para o aparelho dela, que é um PC. Não diz nada sobre este.", trailing = {})
                if (game.controller >= 0) Line(listOf("Sem suporte a controle", "Suporte parcial a controle", "Suporte completo a controle")[game.controller], icon = QIcons.Gamepad2, note = "Informado pela loja.", trailing = {})
                records.take(5).forEach { r -> Line(r.state.label + if (r.byPerson) " (você disse)" else "", note = listOfNotNull(date(r.at), r.engine.ifEmpty { null }, r.seconds.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60} min" else "$it s" }, r.device.optString("gpu").ifEmpty { null }, r.failure.ifEmpty { null }).joinToString(" · "), trailing = {}) }
            }

            if (game.shop == Shop.STEAM) StreamSection()

            about?.let { a ->
                GroupTitle("Sobre o jogo")
                if (a.optString("about").isNotEmpty()) Text(a.optString("about"), Modifier.padding(4.dp, 0.dp), style = MaterialTheme.typography.bodyMedium)
                Group {
                    if (a.optString("developers").isNotEmpty()) Line("Estúdio", note = a.optString("developers"), trailing = {})
                    if (a.optLong("released") > 0) Line("Lançamento", note = DateFormat.getDateInstance(DateFormat.LONG, PT).format(a.optLong("released")), trailing = {})
                    if (a.optInt("achievements") > 0) Line("Conquistas", note = "${a.optInt("achieved")} de ${a.optInt("achievements")}", trailing = { Ring(a.optInt("achieved").toFloat() / a.optInt("achievements"), size = 40.dp) })
                }
            }
            if (game.gone) Text("A loja não mostra mais este jogo, ou ele saiu da sua conta.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (installing || updating) AddGameDialog({ installing = false; updating = false }, null, { installing = false; updating = false }, game, updating)
    if (removing) AlertDialog({ removing = false }, { TextButton({ removing = false; work("Desinstalando…") { games.installer.uninstall(game.appId!!, keepSaves = true); if (game.shop == Shop.LOCAL) onBack(); "Desinstalado. O progresso ficou guardado e volta sozinho se você instalar de novo." } }) { Text("Guardar o progresso e desinstalar") } },
        dismissButton = { TextButton({ removing = false; work("Desinstalando…") { games.installer.uninstall(game.appId!!, keepSaves = false); if (game.shop == Shop.LOCAL) onBack(); "Desinstalado." } }) { Text("Apagar tudo", color = MaterialTheme.colorScheme.error) } },
        title = { Text("Desinstalar ${game.title}?") }, text = { Text("Libera ${bytes(game.bytes)}. “Apagar tudo” também apaga o progresso e o histórico dele, e isso não volta.") })
    if (verdict) VerdictDialog(game, records) { verdict = false }
}

@Composable
private fun Banner(g: Game) {
    val art = rememberCover(g.hero.ifEmpty { g.cover }, 1000)
    Box(Modifier.fillMaxWidth().heightIn(min = 200.dp).clip(MaterialTheme.shapes.large).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        if (art != null) { Image(art, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop); Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))) } else TitleArt("", Modifier.matchParentSize())
        Column(Modifier.align(Alignment.BottomStart).padding(20.dp)) {
            Text(g.title, Modifier.semantics { heading() }, color = Color.White, style = MaterialTheme.typography.headlineMedium)
            Text(listOf(g.shop.label, played(g)).joinToString(" · "), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------------------------------------------------------------------------------------------------- progresso
@Composable
private fun SavesSection(g: Game, free: Boolean, work: (String, suspend () -> String?) -> Unit) {
    val c = LocalContext.current; val saves = c.container.games.saves; var turn by remember { mutableStateOf(0) }; var history by remember { mutableStateOf(false) }
    val points by produceState<List<SavePoint>>(emptyList(), g.id, turn) { value = saves.history(g.id) }
    val conflicts by saves.conflictsFlow.collectAsState(); val conflict = conflicts[g.id]; var folder by remember { mutableStateOf(saves.folderUri()) }
    fun sync(choice: GameSaves.Choice? = null) = work("Sincronizando o progresso…") {
        val r = saves.sync(g.id, g.appId!!, g.title, choice); turn++
        when (r) { GameSaves.Outcome.SAME -> "O progresso já está igual dos dois lados."; GameSaves.Outcome.SENT -> "Progresso enviado para a pasta."; GameSaves.Outcome.RECEIVED -> "Progresso recebido. O de antes está no histórico."; GameSaves.Outcome.CONFLICT -> null }
    }
    val pick = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenFolder()) { u -> if (u != null) { runCatching { saves.setFolder(u) }; folder = saves.folderUri(); if (folder != null) sync() } }
    GroupTitle("Progresso salvo")
    Group {
        Line("Guardar uma cópia agora", icon = QIcons.Save, note = if (points.isEmpty()) "Nenhuma cópia ainda." else "${points.size} no histórico, a última em ${date(points[0].at)}", enabled = free, onClick = { work("Guardando…") { val p = saves.keep(g.id, g.appId!!, "guardado por você", kept = true); turn++; if (p == null) "O jogo ainda não gravou nada." else "Progresso guardado." } })
        if (points.isNotEmpty()) Line("Histórico", icon = QIcons.History, note = "Ver as cópias e voltar para uma delas.", onClick = { history = true })
        if (folder == null) Line("Sincronizar com uma pasta", icon = QIcons.Cloud, note = "Do Drive, do Syncthing ou compartilhada com o PC. Os arquivos ficam soltos em ${GameSaves.folderName(g.title)}/saves.", enabled = free, onClick = { pick.launch(null) })
        else Line("Sincronizar agora", icon = QIcons.Cloud, note = "Pasta: ${treeName(folder!!)}", enabled = free, onClick = { sync() }, trailing = { TextButton({ saves.setFolder(null); folder = null }) { Text("Trocar") } })
        if (g.shop == Shop.STEAM) Line("Steam Cloud", icon = QIcons.CloudOff, note = "Só o programa da Steam a alcança. Para levar o progresso do PC, use a pasta acima.", trailing = {})
    }
    if (conflict != null) AlertDialog({}, { TextButton({ sync(GameSaves.Choice.HERE) }) { Text("Usar o deste aparelho") } }, dismissButton = { TextButton({ sync(GameSaves.Choice.THERE) }) { Text("Usar o da pasta") } },
        title = { Text("Dois progressos diferentes") }, text = {
            Column(Modifier.verticalScrollable(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${g.title} avançou neste aparelho e também em outro lugar. Escolha qual continua; o outro fica no histórico.")
                Text("Neste aparelho: ${conflict.hereFiles} arquivos, gravado em ${date(conflict.hereAt)}")
                Text("Na pasta: ${conflict.thereFiles} arquivos, gravado em ${date(conflict.thereAt)}" + if (conflict.thereDevice.isNotEmpty()) " por ${conflict.thereDevice}" else "")
                Text("Diferem: " + conflict.different.take(6).joinToString() + if (conflict.different.size > 6) " e mais ${conflict.different.size - 6}" else "", style = MaterialTheme.typography.bodySmall)
            }
        })
    if (history) AlertDialog({ history = false }, { TextButton({ history = false }) { Text("Fechar") } }, title = { Text("Histórico do progresso") }, text = {
        Column(Modifier.verticalScrollable()) {
            points.forEach { p -> Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(date(p.at), style = MaterialTheme.typography.titleSmall); Text("${p.why} · ${p.files} arquivos · ${bytes(p.bytes)}" + if (p.device.isNotEmpty()) " · ${p.device}" else "", style = MaterialTheme.typography.bodySmall) }
                TextButton({ history = false; work("Voltando o progresso…") { saves.restore(g.id, g.appId!!, p.id); turn++; "Progresso de ${date(p.at)} de volta." } }) { Text("Usar") }
            } }
        }
    })
}

@Composable
private fun KeptSaves(id: String) {
    val saves = LocalContext.current.container.games.saves; val points by produceState<List<SavePoint>>(emptyList(), id) { value = saves.history(id) }
    points.firstOrNull { it.kept }?.let { Notice("Há progresso guardado de ${date(it.at)}. Ele volta sozinho quando você instalar.", icon = QIcons.Save) }
}

// ---------------------------------------------------------------------------------------------------- veredito e transmissão
@Composable
private fun VerdictDialog(g: Game, records: List<CompatRecord>, onDone: () -> Unit) {
    val c = LocalContext.current; val store = c.container.games.store; val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<CompatState?>(null) }; var note by remember { mutableStateOf("") }; val last = records.firstOrNull { !it.byPerson }
    AlertDialog(onDone, { TextButton({ val s = state ?: return@TextButton; onDone(); scope.launch(Dispatchers.IO) { store.record(g.id, g.appId, s, last?.engine.orEmpty(), last?.setup ?: JSONObject(), Compat.device(c), last?.seconds ?: 0, note.trim(), true) } }, enabled = state != null) { Text("Registrar") } },
        dismissButton = { TextButton(onDone) { Text("Cancelar") } }, title = { Text("Como ${g.title} rodou?") }, text = {
            Column(Modifier.verticalScrollable(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(CompatState.VALIDATED to "Joguei bastante, com som e controles certos", CompatState.PLAYABLE to "Dá para jogar", CompatState.MENU to "Chegou ao menu e parou", CompatState.REMOTE to "Só pela transmissão do PC", CompatState.BROKEN to "Não funciona").filter { g.appId != null || it.first == CompatState.REMOTE || it.first == CompatState.BROKEN }
                    .forEach { (s, t) -> FilterChip(state == s, { state = s }, { Text(t) }) }
                OutlinedTextField(note, { note = it.take(300) }, Modifier.fillMaxWidth(), label = { Text("O que aconteceu (opcional)") })
                if (last != null) Text("Vai junto: motor ${last.engine}, este aparelho e as opções usadas.", style = MaterialTheme.typography.bodySmall)
            }
        })
}

@Composable
private fun StreamSection() {
    val c = LocalContext.current
    GroupTitle("Transmitir do PC")
    Group {
        Streaming.clients.forEach { s ->
            val there = remember(s) { Streaming.installed(c, s) }
            Line(s.name, icon = QIcons.MonitorSmartphone, note = (if (there) "Abre o app ${s.name}, fora do Quil. " else "App de outra empresa, não instalado. ") + s.needs, onClick = { Streaming.open(c, s) })
        }
    }
    Text("Na transmissão o jogo roda no PC, que precisa estar ligado e na rede. Ela não conta como compatível com este aparelho.", Modifier.padding(4.dp, 0.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

// ---------------------------------------------------------------------------------------------------- adicionar e instalar
/** Traz um jogo: pasta, arquivo ou link. [game] preenchido = instalar (ou, com [update], atualizar) aquele jogo da estante. */
@Composable
fun AddGameDialog(onDismiss: () -> Unit, onSteam: (() -> Unit)?, onAdded: (String) -> Unit, game: Game? = null, update: Boolean = false) {
    val c = LocalContext.current; val games = c.container.games; val scope = rememberCoroutineScope()
    var looking by remember { mutableStateOf(false) }; var found by remember { mutableStateOf<List<FoundGame>?>(null) }; var tree by remember { mutableStateOf<Uri?>(null) }; var marked by remember { mutableStateOf(emptySet<FoundGame>()) }
    var link by remember { mutableStateOf(false) }; var url by remember { mutableStateOf("") }; var sha by remember { mutableStateOf("") }; var problem by remember { mutableStateOf<String?>(null) }
    suspend fun begin(shop: Shop, shopId: String, title: String, kind: String, source: String, sub: String, main: String?, hash: String = ""): String {
        val id = game?.id ?: games.store.add(shop, shopId, title)
        games.installer.start(id, game?.title ?: title, kind, source, sub, main, hash, game?.appId?.takeIf { update }); return id
    }
    fun go(action: suspend () -> String) { scope.launch { runCatching { action() }.onSuccess(onAdded).onFailure { problem = it.message } } }
    val pickFolder = rememberLauncherForActivityResult(com.santiovox.quilproduction.runtime.SystemPicker.OpenFolder()) { u ->
        if (u != null) { tree = u; looking = true; problem = null
            scope.launch {
                val l = runCatching { withContext(Dispatchers.IO) { runCatching { c.contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; GameFinder.find(TreeFolder(c, u), treeName(u)) } }
                looking = false; val list = l.getOrDefault(emptyList())
                when { l.isFailure -> problem = l.exceptionOrNull()?.message; list.isEmpty() -> problem = "Não há jogo nesta pasta. Escolha a pasta do jogo, a “steamapps” ou uma pasta com vários jogos."
                    list.size == 1 || game != null -> { val f = list.firstOrNull { it.shop == game?.shop && it.shopId == game.shopId } ?: list[0]; if (game != null && list.size > 1 && (f.shop != game.shop || f.shopId != game.shopId)) problem = "Esta pasta tem vários jogos e nenhum é ${game.title}. Escolha a pasta dele." else go { begin(f.shop, f.shopId, f.title, "pasta", u.toString(), f.path, f.main) } }
                    else -> { found = list; marked = emptySet() } }
            }
        }
    }
    val pickFile = rememberLauncherForActivityResult(SystemPicker.OpenOne()) { u -> if (u != null) { val n = fileName(c, u); go { begin(Shop.LOCAL, "arquivo-" + java.util.UUID.randomUUID().toString().take(8), n.substringBeforeLast('.'), "pacote", u.toString(), n, null) } } }

    val list = found
    when {
        list != null -> AlertDialog(onDismiss, { TextButton({ go { marked.map { begin(it.shop, it.shopId, it.title, "pasta", tree.toString(), it.path, it.main) }.first() } }, enabled = marked.isNotEmpty()) { Text(if (marked.size > 1) "Instalar ${marked.size}" else "Instalar") } }, dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
            title = { Text("${list.size} jogos na pasta") }, text = { Column(Modifier.verticalScrollable()) { list.forEach { f -> Line(f.title, note = listOfNotNull(f.shop.label, f.bytes.takeIf { it > 0 }?.let(::bytes), "download incompleto na loja".takeIf { !f.complete }).joinToString(" · "), enabled = f.complete, onClick = { marked = if (f in marked) marked - f else marked + f }, trailing = { Checkbox(f in marked, null, enabled = f.complete) }) } } })
        link -> AlertDialog(onDismiss, { TextButton({ val u = url.trim(); go { begin(Shop.LOCAL, "link-" + java.util.UUID.randomUUID().toString().take(8), (Uri.parse(u).lastPathSegment ?: "Jogo").substringBeforeLast('.'), "link", u, "", null, sha.trim()) } }, enabled = url.trim().startsWith("https://")) { Text("Baixar e instalar") } }, dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
            title = { Text("Baixar de um link") }, text = { Column(Modifier.verticalScrollable(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Só endereços que você tem direito de baixar. O programa vai rodar neste aparelho: confie em quem o publicou.")
                OutlinedTextField(url, { url = it }, Modifier.fillMaxWidth(), label = { Text("Endereço (https://…)") }, singleLine = true)
                OutlinedTextField(sha, { sha = it }, Modifier.fillMaxWidth(), label = { Text("SHA-256 (opcional)") }, singleLine = true)
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            } })
        else -> AlertDialog(onDismiss, { TextButton(onDismiss) { Text("Cancelar") } }, title = { Text(if (update) "Atualizar ${game!!.title}" else if (game != null) "Instalar ${game.title}" else "Adicionar um jogo") }, text = {
            Column(Modifier.verticalScrollable()) {
                if (game?.shop == Shop.STEAM && !update) Text("A Steam só entrega os arquivos pelo programa dela. Instale o jogo no PC, copie a pasta (steamapps/common) para o aparelho ou um pendrive e escolha-a aqui.", Modifier.padding(bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
                if (looking) Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(22.dp)); Text("Procurando jogos na pasta…") }
                else {
                    Line("Uma pasta", icon = QIcons.FolderOpen, note = "Do jogo, da Steam (steamapps), da GOG, da Epic ou com vários jogos.", onClick = { pickFolder.launch(null) })
                    Line("Um arquivo", icon = QIcons.Archive, note = "zip, 7z, rar, iso ou um programa .exe.", onClick = { pickFile.launch(arrayOf("*/*")) })
                    Line("Um link", icon = QIcons.Download, note = "O download continua de onde parou.", onClick = { problem = null; link = true })
                    if (onSteam != null) Line("Minha conta da Steam", icon = QIcons.User, note = "Traz a lista, as capas e as horas jogadas.", onClick = onSteam)
                }
                problem?.let { Text(it, Modifier.padding(16.dp, 8.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
            }
        })
    }
}
