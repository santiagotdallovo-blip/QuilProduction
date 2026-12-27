package com.santiovox.quilproduction.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.accounts.GoogleAccounts
import com.santiovox.quilproduction.accounts.OAuthGateway
import com.santiovox.quilproduction.container
import kotlinx.coroutines.launch

/**
 * Ajustes > Contas conectadas (V5 §32): cada conta, os apps que podem usá-la (com os escopos), remover um app ou
 * desconectar (revoga no provedor). Também mostra o que registrar no Google Cloud para as contas Google funcionarem.
 */
@Composable
fun AccountsSection() {
    val c = LocalContext.current
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<String?>(null) }
    var showGoogle by remember { mutableStateOf(false) }
    val connections = remember(version) { OAuthGateway.connections(c) }
    val providers = remember(version) { OAuthGateway.providers(c) }

    GroupTitle("Contas nos apps")
    Group {
        if (connections.isEmpty()) Line("Nenhuma conta conectada", icon = QIcons.User, note = "Quando um app pedir para entrar numa conta, ela aparece aqui. O app nunca recebe a senha: o Quil faz as chamadas por ele.")
        connections.forEach { conn ->
            val name = conn.email ?: conn.name ?: conn.id
            Line(name, icon = QIcons.User, note = (providers.firstOrNull { it.key == conn.providerKey }?.name ?: conn.providerKey) + " · usada por " + (c.container.registry.get(conn.appId)?.name ?: conn.appId) + " · " + conn.scopes.joinToString { it.substringAfterLast('/') }, trailing = {
                RowMenu(name, RowAction("Desconectar", QIcons.LogOut, "Desconectar $name?" to "O Quil apaga o acesso daqui e pede ao serviço que o cancele também. O app terá de pedir de novo.") {
                    scope.launch {
                        status = runCatching { OAuthGateway.disconnect(c, conn.id) }.fold({ if (it.optBoolean("revokedAtProvider")) "Conta desconectada, e o serviço cancelou o acesso." else "Conta desconectada. ${it.optString("note")}" }, { "Não desconectei: ${it.message}" }); version++
                    }
                })
            })
        }
    }
    status?.let { Notice(it, bad = it.startsWith("Não")) }
    if (providers.isNotEmpty()) {
        GroupTitle("Serviços de login")
        Group {
            providers.forEach { p ->
                val owner = p.owner?.let { c.container.registry.get(it)?.name ?: it }
                Line(p.name, icon = QIcons.Link, note = p.apiHosts.joinToString() + (owner?.let { " · cadastrado por $it" } ?: ""), trailing = {
                    if (connections.none { it.providerKey == p.key }) RowMenu(p.name, RowAction("Remover", QIcons.Trash2, "Remover ${p.name}?" to "Os dados deste serviço são apagados do Quil. Para entrar por ele de novo, será preciso cadastrá-lo outra vez.") { OAuthGateway.removeProvider(c, p.key); version++ })
                })
            }
        }
    }
    GroupTitle("Para quem cria apps")
    Group {
        Line("Login com Google nos seus apps", icon = QIcons.Code, note = "O que registrar no Google Cloud.", onClick = { showGoogle = !showGoogle }, trailing = { androidx.compose.material3.Icon(if (showGoogle) QIcons.ChevronUp else QIcons.ChevronDown, null, Modifier.size(18.dp)) })
        if (showGoogle) Column(Modifier.padding(16.dp, 0.dp, 16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val info = remember { GoogleAccounts.registrationInfo(c) }; val sha1 = info.getJSONArray("sha1").let { a -> (0 until a.length()).map { a.getString(it) } }; val steps = info.getJSONArray("steps")
            if (!info.getBoolean("playServices")) Text("Este aparelho não tem o Google Play services: contas Google não funcionam nele.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            for (i in 0 until steps.length()) Text("${i + 1}. ${steps.getString(i)}", style = MaterialTheme.typography.bodyMedium)
            androidx.compose.foundation.text.selection.SelectionContainer { Text("Pacote: ${info.getString("packageName")}\n" + sha1.joinToString("\n") { "SHA-1: $it" } + "\nRetorno para outros serviços: ${OAuthGateway.redirectUri(c)}", style = MaterialTheme.typography.bodySmall, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            Text("O Quil não cria credenciais: sem esse registro, o Google recusa a entrada (DEVELOPER_ERROR).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.OutlinedButton({
                c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Quil Google OAuth", "Pacote: ${info.getString("packageName")}\n" + sha1.joinToString("\n") { "SHA-1: $it" })); status = "Pacote e SHA-1 copiados."
            }) { Text("Copiar pacote e SHA-1") }
        }
    }
}
