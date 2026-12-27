package com.santiovox.quilproduction.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.games.Steam
import com.santiovox.quilproduction.games.SteamAccount
import com.santiovox.quilproduction.games.SteamException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.text.DateFormat

/** Ajustes > Conexões > Steam: vincular, trocar de conta, o que foi autorizado e desligar (AD-08). */
@Composable
fun SteamScreen(onBack: () -> Unit, onGames: () -> Unit) {
    val c = LocalContext.current; val steam = c.container.games.steam; val scope = rememberCoroutineScope()
    val accounts by steam.accountsFlow.collectAsState(); val active = remember(accounts) { steam.active() }
    var login by remember { mutableStateOf<Job?>(null) }; var said by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var keyFor by remember { mutableStateOf<SteamAccount?>(null) }; var leaving by remember { mutableStateOf<SteamAccount?>(null) }; var syncing by remember { mutableStateOf<String?>(null) }
    fun link() { said = null; login = scope.launch { try { val a = steam.login(); said = "Conta ${a.name} vinculada." to false } catch (e: SteamException) { said = e.message.orEmpty() to true } finally { login = null } } }
    fun sync(a: SteamAccount) { said = null; scope.launch { syncing = "Falando com a Steam…"; try { val r = steam.sync(a) { syncing = it }; said = (r.warning ?: "${r.games} jogos na estante.") to (r.warning != null) } catch (e: SteamException) { said = e.message.orEmpty() to true } finally { syncing = null } } }

    Page("Steam", onBack) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            said?.let { (t, bad) -> Notice(t, icon = if (bad) QIcons.TriangleAlert else QIcons.CircleCheck, bad = bad, action = "Fechar") { said = null } }
            syncing?.let { LinearProgressIndicator(Modifier.fillMaxWidth()); Text(it, style = MaterialTheme.typography.bodySmall) }
            if (login != null) Notice("Entre na página da Steam que abriu no navegador. A senha e o Steam Guard ficam lá: o Quil não os vê.", icon = QIcons.ExternalLink, action = "Cancelar") { steam.cancelLogin() }
            if (accounts.isEmpty() && login == null) Blank(QIcons.Link, "Ligue sua conta da Steam", "O login é na página oficial da Steam. O Quil recebe só o número da sua conta, nunca a senha.") { Button(::link) { Text("Entrar com a Steam") } }
            accounts.forEach { a -> AccountCard(a, a.id == active?.id, accounts.size > 1, syncing == null, { steam.choose(a.id) }, { keyFor = a }, { steam.removeKey(a.id); said = "Chave apagada deste aparelho. Para invalidá-la também na Steam, revogue-a em steamcommunity.com/dev/apikey." to false }, { sync(a) }, { leaving = a }) }
            if (accounts.isNotEmpty() && login == null) {
                Group {
                    Line("Vincular outra conta", icon = QIcons.Plus, onClick = ::link)
                    Line("Ir para a estante de jogos", icon = QIcons.Gamepad2, onClick = onGames)
                }
                GroupTitle("O que o Quil pode e não pode")
                Group {
                    Line("Sabe quem você é", icon = QIcons.Check, note = "O número e o nome público do perfil.", trailing = {})
                    Line("Lê sua lista de jogos", icon = if (active?.hasKey == true) QIcons.Check else QIcons.X, note = if (active?.hasKey == true) "Com a chave que você criou. Ela fica cifrada neste aparelho e só vai para api.steampowered.com." else "Falta a sua chave da Web API.", trailing = {})
                    Line("Não compra, não conversa e não mexe na conta", icon = QIcons.X, note = "O login oficial da Steam não dá esses poderes a ninguém.", trailing = {})
                    Line("Não baixa jogos da loja", icon = QIcons.X, note = "Ter o jogo na lista não dá os arquivos dele: isso só o programa da Steam faz. Traga a pasta do PC em Jogos > Adicionar.", trailing = {})
                }
            }
        }
    }
    keyFor?.let { a -> var key by remember { mutableStateOf("") }; var busy by remember { mutableStateOf(false) }; var wrong by remember { mutableStateOf<String?>(null) }
        AlertDialog({ keyFor = null }, { TextButton({ busy = true; scope.launch { try { steam.setKey(a.id, key); keyFor = null; sync(steam.accounts().first { it.id == a.id }) } catch (e: SteamException) { wrong = e.message } finally { busy = false } } }, enabled = !busy && key.isNotBlank()) { Text(if (busy) "Conferindo…" else "Guardar") } },
            dismissButton = { TextButton({ keyFor = null }) { Text("Cancelar") } }, title = { Text("Chave da Web API") }, text = {
                Column(Modifier.verticalScrollable(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("A Steam só mostra a lista de jogos a quem tem uma chave, e ela é sua. Crie na página da Steam (qualquer nome de domínio serve) e cole aqui.")
                    TextButton({ runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Steam.KEY_PAGE))) } }) { Text("Abrir a página da chave") }
                    OutlinedTextField(key, { key = it; wrong = null }, Modifier.fillMaxWidth(), label = { Text("Chave (32 letras e números)") }, singleLine = true, isError = wrong != null, visualTransformation = PasswordVisualTransformation())
                    wrong?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                }
            })
    }
    leaving?.let { a -> AlertDialog({ leaving = null }, { TextButton({ leaving = null; scope.launch { steam.disconnect(a.id); said = "Conta ${a.name} desligada." to false } }) { Text("Desligar") } }, dismissButton = { TextButton({ leaving = null }) { Text("Cancelar") } },
        title = { Text("Desligar ${a.name}?") }, text = { Text("Apaga deste aparelho o nome, a chave e a lista desta conta. Jogos instalados, favoritos e progresso ficam.") }) }
}

@Composable
private fun AccountCard(a: SteamAccount, active: Boolean, many: Boolean, free: Boolean, onChoose: () -> Unit, onKey: () -> Unit, onDropKey: () -> Unit, onSync: () -> Unit, onLeave: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(vertical = 4.dp)) {
            Row(Modifier.padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val face = if (a.avatar.isEmpty()) null else rememberCover(a.avatar, 128)
                if (face != null) Image(face, null, Modifier.size(52.dp).clip(CircleShape)) else Ring(1f, size = 52.dp) { Icon(QIcons.User, null, Modifier.size(22.dp)) }
                Column(Modifier.weight(1f)) {
                    Text(a.name, style = MaterialTheme.typography.titleMedium)
                    Text(if (a.syncedAt > 0) "Lista de ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, PT).format(a.syncedAt)}" else "Lista ainda não lida", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (many) RadioButton(active, onChoose)
            }
            if (a.hasKey) {
                Line("Atualizar a lista", icon = QIcons.RefreshCw, enabled = free, onClick = onSync)
                Line("Apagar a chave da Web API", icon = QIcons.Key, note = "A lista guardada continua.", onClick = onDropKey)
            } else Line("Trazer minha lista de jogos", icon = QIcons.Key, note = "Precisa de uma chave da Web API, que você cria na Steam.", onClick = onKey)
            Line("Desligar esta conta", icon = QIcons.LogOut, onClick = onLeave)
        }
    }
}
