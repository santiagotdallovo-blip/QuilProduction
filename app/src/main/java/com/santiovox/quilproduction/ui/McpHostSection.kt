@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.agent.McpHost
import com.santiovox.quilproduction.agent.McpScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Ajustes > Inteligência artificial: deixar uma IA de fora (no computador, por exemplo) usar o Quil por MCP. */
@Composable
fun McpHostSection() {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    val s by remember { McpHost.state(c) }.collectAsState()
    var adding by remember { mutableStateOf(false) }; var made by remember { mutableStateOf<Pair<McpHost.Grant, String>?>(null) }
    fun work(f: () -> Unit) { scope.launch(Dispatchers.IO) { f() } }
    LaunchedEffect(s.on, s.lan) { withContext(Dispatchers.IO) { McpHost.refreshAddress(c) } }

    GroupTitle("Usar o Quil de outro programa")
    Group {
        SwitchLine("Servidor MCP", s.on, { on -> work { McpHost.set(c, on = on) } }, QIcons.Network,
            if (s.on) "Ligado enquanto a notificação do Quil estiver aberta." else "Uma IA no seu computador cria, testa e corrige apps aqui. Só entra quem tiver uma chave criada por você.")
        if (s.on) {
            SwitchLine("Aceitar da rede local", s.lan, { v -> work { McpHost.set(c, lan = v) } }, QIcons.Wifi,
                if (s.lan) "Sem criptografia: use só no Wi-Fi da sua casa. Quem estiver nele e captar a chave pode usá-la." else "Agora só programas deste aparelho, ou o computador ligado pelo cabo com «adb forward», alcançam o servidor.")
            s.address?.let { a -> Line(a, icon = QIcons.Link, note = "Toque para copiar o endereço", onClick = { copy(c, "Endereço MCP", a, secret = false) }, trailing = {}) }
        }
    }
    s.error?.let { Notice(it, bad = true, icon = QIcons.TriangleAlert) }
    if (s.on || s.grants.isNotEmpty()) Group {
        for (g in s.grants) Line(g.name, icon = QIcons.Key, note = g.scopes.joinToString(", ") { it.label }.ifEmpty { "Sem permissão" } + " · " + validity(g) + " · " + if (g.last == 0L) "ainda não usou" else "usou ${ago(g.last)}",
            noteColor = if (g.expired()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            trailing = { RowMenu(g.name, RowAction("Revogar", QIcons.Trash2, "Revogar o acesso de ${g.name}?" to "Vale na hora, até para o que estiver em andamento. Para ligar de novo, você cria outra chave.") { work { McpHost.revoke(c, g.id) } }) })
        Line("Novo acesso", icon = QIcons.Plus, note = if (s.grants.isEmpty()) "Cada programa tem a própria chave, com o que pode fazer e até quando." else null, onClick = { adding = true })
    }
    if (adding) NewAccess({ adding = false }) { name, scopes, days -> adding = false; work { val r = McpHost.create(c, name, scopes, days); made = r } }
    made?.let { (g, key) -> ShowKey(g, key, s.address ?: "http://127.0.0.1:${s.port}/mcp") { made = null } }
}

private fun validity(g: McpHost.Grant) = when { g.expires == 0L -> "sem prazo"; g.expired() -> "vencido"; else -> "até " + java.text.SimpleDateFormat("d 'de' MMMM", java.util.Locale("pt", "BR")).format(java.util.Date(g.expires)) }
private fun ago(at: Long): String { val m = (System.currentTimeMillis() - at) / 60_000; return when { m < 2 -> "agora há pouco"; m < 60 -> "há $m min"; m < 48 * 60 -> "há ${m / 60} h"; else -> "há ${m / 1440} dias" } }

private val TERMS = listOf(1 to "1 dia", 7 to "7 dias", 30 to "30 dias", 365 to "1 ano", 0 to "Sem prazo")

@Composable
private fun NewAccess(onDismiss: () -> Unit, onCreate: (String, Set<McpScope>, Int) -> Unit) {
    var name by remember { mutableStateOf("") }; var scopes by remember { mutableStateOf(setOf(McpScope.READ, McpScope.PROJECTS)) }; var days by remember { mutableStateOf(30) }
    AlertDialog(onDismiss, { TextButton({ onCreate(name, scopes, days) }, enabled = scopes.isNotEmpty()) { Text("Criar a chave") } }, dismissButton = { TextButton(onDismiss) { Text("Cancelar") } },
        title = { Text("Novo acesso") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(name, { name = it.take(40) }, label = { Text("Que programa é") }, supportingText = { Text("O nome aparece em cada pergunta. Ex.: Claude no PC") }, singleLine = true)
                McpScope.entries.forEach { e -> CheckLine(e.label, e in scopes, { on -> scopes = if (on) scopes + e else scopes - e }, e.note) }
                PickLine("Vale por", TERMS, TERMS.first { it.first == days }, { it.second }, { days = it.first })
            }
        })
}

@Composable
private fun ShowKey(g: McpHost.Grant, key: String, url: String, onDone: () -> Unit) {
    val c = LocalContext.current
    val config = JSONObject().put("mcpServers", JSONObject().put("quil", JSONObject().put("type", "http").put("url", url).put("headers", JSONObject().put("Authorization", "Bearer $key")))).toString(2).replace("\\/", "/")
    AlertDialog(onDismissRequest = {}, confirmButton = { TextButton(onDone) { Text("Já guardei") } }, title = { Text("Chave de ${g.name}") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Copie agora: a chave não aparece de novo.")
            SelectionContainer { Text(key, style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace) }
            Group {
                Line("Copiar só a chave", icon = QIcons.Key, onClick = { copy(c, "Chave MCP", key, secret = true) }, trailing = {})
                Line("Copiar a configuração", icon = QIcons.Copy, note = "Endereço e chave no formato mcpServers, que a maioria dos programas aceita", onClick = { copy(c, "Configuração MCP", config, secret = true) }, trailing = {})
            }
        }
    })
}

private fun copy(c: Context, label: String, text: String, secret: Boolean) {
    val clip = ClipData.newPlainText(label, text)
    if (secret) clip.description.extras = PersistableBundle().apply { putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
    c.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    if (android.os.Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(c, "Copiado", android.widget.Toast.LENGTH_SHORT).show()
}
