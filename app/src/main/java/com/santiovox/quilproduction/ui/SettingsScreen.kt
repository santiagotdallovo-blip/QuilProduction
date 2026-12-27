@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.LibraryView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.NativeSpawn
import com.santiovox.quilproduction.runtime.NativeWall
import com.santiovox.quilproduction.runtime.TermuxInternal
import com.santiovox.quilproduction.runtime.TrustedMode
import kotlinx.coroutines.flow.first

/** As páginas dos Ajustes, na ordem em que aparecem. [words]: o que a busca também encontra. */
enum class SettingsPage(val id: String, val title: String, val note: String, val icon: ImageVector, val words: String) {
    LOOK("aparencia", "Aparência e tela", "Tema, tela cheia e interface do Quil", QIcons.Palette, "tema claro escuro preto oled cor tela cheia ícone barras morph interface"),
    PERFORMANCE("desempenho", "Desempenho", "Perfil padrão dos apps e faixa do aparelho", QIcons.Gauge, "velocidade fps quadros economia bateria threads gpu npu"),
    CONTROLLER("controle", "Controles", "Xbox, PlayStation e modo console", QIcons.Gamepad2, "controle xbox playstation guia select start joystick sofá tv dex console"),
    CONNECTIONS("conexoes", "Conexões", "Steam, contas e serviços", QIcons.Link, "steam google conta oauth login epic gog"),
    AGENT("agente", "Inteligência artificial", "Agente, modelos e servidores MCP", QIcons.Bot, "ia agente modelo chave api mcp openai claude lm studio"),
    DATA("dados", "Backup e perfis", "Levar tudo, restaurar e perfis de uso", QIcons.Archive, "backup restaurar perfil exportar senha"),
    SECURITY("seguranca", "Segurança", "Código confiável e autorizações do Linux", QIcons.Shield, "confiável linux nativo autorização isolamento"),
}

/**
 * Ajustes do Quil. Em tela larga a lista fica à esquerda e a página à direita; no telefone, uma de cada vez.
 * O Modo de código confiável (V5 §09) só o usuário liga, em Segurança: nenhum app, runtime ou agente consegue (não existe método da ponte para isso).
 */
@Composable
fun SettingsScreen(page: String?, onPage: (String) -> Unit, onGo: (String) -> Unit, onBack: () -> Unit) {
    val wide = LocalConfiguration.current.screenWidthDp >= 900
    val at = SettingsPage.entries.firstOrNull { it.id == page }
    if (wide) Row(Modifier.fillMaxSize()) {
        Box(Modifier.width(340.dp)) { SettingsIndex(at ?: SettingsPage.LOOK, onPage, onGo, null) }
        Box(Modifier.weight(1f)) { SettingsBody(at ?: SettingsPage.LOOK, null, onGo) }
    } else if (at == null) SettingsIndex(null, onPage, onGo, null) else SettingsBody(at, onBack, onGo)
}

@Composable
private fun SettingsIndex(at: SettingsPage?, onPage: (String) -> Unit, onGo: (String) -> Unit, onBack: (() -> Unit)?) {
    var find by rememberSaveable { mutableStateOf("") }
    Page("Ajustes", onBack, arrive = false) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(find, { find = it.take(40) }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Buscar nos ajustes") }, leadingIcon = { Icon(QIcons.Search, null) }, shape = MaterialTheme.shapes.extraLarge)
            fun hit(text: String) = find.isBlank() || LibraryView.fold(text).contains(LibraryView.fold(find.trim()))
            val pages = SettingsPage.entries.filter { hit(it.title + " " + it.note + " " + it.words) }
            if (pages.isNotEmpty()) Group(Modifier.arrival(at == null)) { pages.forEach { p -> Line(p.title, if (p == at) Modifier.firstFocus().padding(horizontal = 6.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.secondaryContainer) else Modifier, p.icon, p.note, onClick = { onPage(p.id) }) } }
            val more = listOf(Triple("Ajuda e novidades", "ajuda", QIcons.CircleHelp), Triple("Sobre", "sobre", QIcons.Info)).filter { hit(it.first + " versão licenças") }
            if (more.isNotEmpty()) Group { more.forEach { (t, r, i) -> Line(t, icon = i, onClick = { onGo(r) }) } }
            if (pages.isEmpty() && more.isEmpty()) Text("Nenhum ajuste com “${find.trim()}”.", Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun SettingsBody(page: SettingsPage, onBack: (() -> Unit)?, onGo: (String) -> Unit) {
    val c = LocalContext.current
    Page(page.title, onBack, arrive = onBack != null) { pad ->
        if (page == SettingsPage.SECURITY) return@Page SecurityPage(pad)
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (page) {
                SettingsPage.LOOK -> {
                    val look by Look.flow(c).collectAsState()
                    GroupTitle("Tema")
                    Group { Look.entries.forEach { l -> Line(l.label, onClick = { Look.set(c, l) }, trailing = { RadioButton(l == look, null) }) } }
                    FullscreenSettingsSection(); MorphSection()
                }
                SettingsPage.PERFORMANCE -> { Group { Line("Monitor, perfis e testes", icon = QIcons.Activity, note = "Leituras ao vivo e o perfil que os apps usam.", onClick = { onGo("desempenho") }) }; DeviceTierSection() }
                SettingsPage.CONTROLLER -> ControllerSettingsSection()
                SettingsPage.CONNECTIONS -> { ConnectionsGroup(onGo); AccountsSection() }
                SettingsPage.AGENT -> AgentSettingsSection()
                SettingsPage.DATA -> { BackupSection(); ProfilesSection() }
                SettingsPage.SECURITY -> Unit
            }
        }
    }
}

@Composable
private fun ConnectionsGroup(onGo: (String) -> Unit) {
    val steam = LocalContext.current.container.games.steam; val accounts by steam.accountsFlow.collectAsState()
    GroupTitle("Lojas de jogos")
    Group {
        Line("Steam", icon = QIcons.Gamepad2, note = if (accounts.isEmpty()) "Sua lista de jogos, capas e horas jogadas." else accounts.joinToString { it.name }, onClick = { onGo("steam") })
        Line("GOG e Epic Games", icon = QIcons.Package, note = "Sem conta por enquanto: as duas lojas não têm login aberto a outros apps. Os jogos instalados por elas no PC entram em Jogos > Adicionar.", trailing = {})
    }
}

@Composable
private fun SecurityPage(pad: PaddingValues) {
    val context = LocalContext.current
    val container = (context.applicationContext as QuilApp).container
    val trusted by TrustedMode.flow(context).collectAsState()
    var askOn by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<AppEntity>>(emptyList()) }
    var refresh by remember { mutableIntStateOf(0) }

    LaunchedEffect(refresh) { apps = container.repository.observeAll().first() }
    val on = trusted == true; val consented = apps.filter { on && TermuxInternal.hasConsent(context, it.id) }
    LazyColumn(Modifier.fillMaxSize().screenPadding(pad), contentPadding = PaddingValues(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Group { SwitchLine("Modo de código confiável", on, { want -> if (want) askOn = true else TrustedMode.setEnabledByUser(context, false) }, QIcons.ShieldAlert, "Libera o Linux nativo: shell, compilador C, Python, Node.js, Git e milhares de pacotes, muito mais rápido que a máquina virtual.") } }
        item {
            if (on) Notice("${NativeWall.inWords} Cada app ainda precisa da permissão “Linux nativo” e da sua confirmação. Desligar encerra todos os programas na hora.", bad = !NativeSpawn.walled, icon = QIcons.TriangleAlert)
            else Notice("Desligado, os apps usam só os motores isolados: a máquina virtual, o Python e o Node.")
        }
        if (on) item { GroupTitle("Apps autorizados no Linux nativo") }
        if (on) item {
            Group {
                if (consented.isEmpty()) Line("Nenhum app ainda", icon = QIcons.Terminal, note = "Quando você autorizar um, ele aparece aqui.")
                consented.forEach { app ->
                    var every by remember(app.id, refresh) { mutableStateOf(TrustedMode.everyRun(context, app.id)) }
                    SwitchLine(app.name, every, { every = it; TrustedMode.setEveryRun(context, app.id, it) }, note = "Confirmar a cada execução")
                    TextButton({ TermuxInternal.revoke(context, app.id); refresh++ }, Modifier.padding(start = 4.dp)) { Text("Revogar a autorização de ${app.name}", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
    }

    if (askOn) {
        AlertDialog(
            onDismissRequest = { askOn = false },
            title = { Text("Ligar o modo de código confiável?") },
            text = {
                Text(
                    "Os apps que você autorizar poderão rodar programas de verdade, na velocidade do processador e com acesso aos arquivos do próprio app. " +
                        "${NativeWall.inWords}\n\nLigue só se você confia no código dos apps a que vai dar a permissão. " +
                        "Este aviso fica visível na tela inicial enquanto o modo estiver ligado.",
                )
            },
            confirmButton = { TextButton(onClick = { askOn = false; TrustedMode.setEnabledByUser(context, true); refresh++ }) { Text("Ligar mesmo assim") } },
            dismissButton = { TextButton(onClick = { askOn = false }) { Text("Cancelar") } },
        )
    }
}
