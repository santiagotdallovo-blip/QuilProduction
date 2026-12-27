@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.agent.AgentException
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.agent.LlmClient
import com.santiovox.quilproduction.agent.McpClient
import com.santiovox.quilproduction.agent.explain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * Ajustes > Inteligência artificial (V5 §38–40). Desligado por padrão: sem pílula, sem conexão, nada enviado.
 */
@Composable
fun AgentSettingsSection() {
    val c = LocalContext.current
    val enabled by AgentStore.enabledFlow(c).collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    var editing by remember { mutableStateOf<AgentStore.Provider?>(null) }
    var editingMcp by remember { mutableStateOf<AgentStore.McpServer?>(null) }
    val providers = remember(refresh) { AgentStore.providers(c) }
    val active = remember(refresh) { AgentStore.activeProvider(c)?.id }
    val servers = remember(refresh) { AgentStore.mcpServers(c) }
    var status by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // o texto e se deu errado
    val scope = rememberCoroutineScope()
    fun said(text: String, bad: Boolean = false) { status = text to bad }
    fun test(name: String, block: () -> String) {
        said("Testando $name…")
        scope.launch { withContext(Dispatchers.IO) { runCatching(block) }.fold({ said("$name: $it") }, { said("$name não respondeu: ${(it as? AgentException)?.explain() ?: it.message}", true) }) }
    }

    Group {
        SwitchLine("Agente do Quil", enabled == true, { AgentStore.setEnabledByUser(c, it) }, QIcons.Bot, if (enabled == true) "Ligado. O botão dele aparece no Início." else "Conversa com a IA que você escolher e cria, testa e corrige apps. Desligado, nada é carregado nem enviado.")
    }
    status?.let { (t, bad) -> Notice(t, bad = bad, icon = if (bad) QIcons.TriangleAlert else QIcons.Info) }
    GroupTitle("IA em uso")
    Group {
        for (p in providers) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { ChoiceLine(p.name, p.id == active, { AgentStore.setActive(c, p.id); refresh++ }, p.model.ifEmpty { "Falta escolher o modelo" } + " · " + p.baseUrl.substringAfter("://").trimEnd('/') + if (AgentStore.hasKey(c, p.id)) " · com chave" else "") }
            RowMenu(p.name,
                RowAction("Testar", QIcons.Zap) {
                    test(p.name) {
                        val cl = LlmClient(p, AgentStore.keyFor(c, p)); val models = cl.models()
                        val reply = if (p.model.isNotEmpty()) cl.chat(JSONArray().put(org.json.JSONObject().put("role", "user").put("content", "Responda só: ok")), JSONArray()) {} else null
                        (if (models.isEmpty()) "respondeu, sem lista de modelos" else "${models.size} modelos, entre eles ${models.take(3).joinToString()}") + (reply?.let { ". ${p.model} disse «${it.content.trim().take(60)}»." } ?: ". Escolha um em Editar.")
                    }
                },
                RowAction("Editar", QIcons.Pencil) { editing = p },
                RowAction("Remover", QIcons.Trash2, "Remover ${p.name}?" to "O endereço e a chave são apagados do Quil. Para usar de novo, você informa os dois outra vez.") { AgentStore.deleteProvider(c, p.id); refresh++ })
        }
        Line(if (providers.isEmpty()) "Ligar uma IA" else "Adicionar outra", icon = QIcons.Plus, note = if (providers.isEmpty()) "No seu computador (LM Studio, Ollama), num servidor seu ou num serviço com chave." else null, onClick = { editing = AgentStore.Provider("", "", "", "") })
    }
    GroupTitle("Ferramentas de fora (MCP)")
    Group {
        for (s in servers) Line(s.name, icon = QIcons.Server, note = (if (s.enabled) "" else "Desligado · ") + s.url.substringAfter("://"), trailing = {
            RowMenu(s.name,
                RowAction("Testar", QIcons.Zap) { test(s.name) { val m = McpClient(s, AgentStore.mcpToken(c, s)); m.initialize(); val t = m.listTools(); "${m.serverInfo?.optString("name")?.ifEmpty { null } ?: "conectou"}, com ${t.length()} ferramentas." } },
                RowAction("Editar", QIcons.Pencil) { editingMcp = s },
                RowAction("Remover", QIcons.Trash2, "Remover ${s.name}?" to "O endereço e a chave são apagados do Quil. Para usar de novo, você informa os dois outra vez.") { AgentStore.deleteMcp(c, s.id); refresh++ })
        })
        Line("Adicionar servidor MCP", icon = QIcons.Plus, note = if (servers.isEmpty()) "Dá ao agente ferramentas de outros programas. Cada uma pede sua confirmação." else null, onClick = { editingMcp = AgentStore.McpServer("", "", "") })
    }
    ApisSection()
    McpHostSection()
    GroupTitle("O que o agente pode fazer")
    Text("Instalar, corrigir, testar ou ler o código de um app, mandar algo para um serviço e usar uma ferramenta pela primeira vez pedem a sua confirmação. Isso vale para o agente e para quem entra por MCP. Nenhum deles alcança o cofre, as contas, as lojas ou o Linux nativo.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

    editing?.let { p ->
        ProviderDialog(p, onDismiss = { editing = null }) { saved, key ->
            runCatching { AgentStore.saveProvider(c, saved, key) }.fold({ said("${saved.name.ifBlank { "Conexão" }} gravada. Use Testar, no menu dela, para conferir.") }, { said("Não gravei: ${it.message}", true) })
            editing = null; refresh++
        }
    }
    editingMcp?.let { s ->
        McpDialog(s, onDismiss = { editingMcp = null }) { saved, token ->
            runCatching { AgentStore.saveMcp(c, saved, token) }.fold({ said("${saved.name.ifBlank { "Servidor" }} gravado.") }, { said("Não gravei: ${it.message}", true) })
            editingMcp = null; refresh++
        }
    }
}

/** Endereços conhecidos: a pessoa só troca o IP, ou cola a chave. O último campo diz se é um programa na rede da casa. */
private val KNOWN = listOf(
    Triple("LM Studio", "http://192.168.0.10:1234/v1", true), Triple("Ollama", "http://192.168.0.10:11434/v1", true), Triple("llama.cpp", "http://192.168.0.10:8080/v1", true),
    Triple("OpenAI", "https://api.openai.com/v1", false), Triple("Claude", "https://api.anthropic.com/v1", false), Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", false), Triple("OpenRouter", "https://openrouter.ai/api/v1", false),
)

@Composable
private fun ProviderDialog(p: AgentStore.Provider, onDismiss: () -> Unit, onSave: (AgentStore.Provider, String?) -> Unit) {
    var name by remember { mutableStateOf(p.name) }
    var url by remember { mutableStateOf(p.baseUrl) }
    var model by remember { mutableStateOf(p.model) }
    var key by remember { mutableStateOf("") }
    var http by remember { mutableStateOf(p.allowHttp) }
    var temp by remember { mutableStateOf(p.temperature?.toString().orEmpty()) }
    var maxTokens by remember { mutableStateOf(p.maxTokens?.toString().orEmpty()) }
    var timeout by remember { mutableStateOf(p.timeoutSec.toString()) }
    var tools by remember { mutableStateOf(p.tools) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (p.id.isEmpty()) "Ligar uma IA" else p.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (p.id.isEmpty()) androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    KNOWN.forEach { (n, u, local) -> androidx.compose.material3.FilterChip(name == n, { name = n; url = u; http = local }, { Text(n) }) }
                }
                OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("Endereço") }, supportingText = { Text(if (http) "Troque pelo IP do computador na sua rede." else "Termina em /v1 na maioria dos serviços.") }, singleLine = true)
                OutlinedTextField(model, { model = it }, label = { Text("Modelo") }, supportingText = { Text("Pode ficar vazio: depois de gravar, Testar mostra os disponíveis.") }, singleLine = true)
                OutlinedTextField(key, { key = it }, label = { Text(if (p.id.isEmpty()) "Chave da API (opcional)" else "Nova chave (opcional)") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation())
                CheckLine("Aceitar http, sem criptografia", http, { http = it }, "Só para um servidor na sua rede.")
                CheckLine("Usar as ferramentas do Quil", tools, { tools = it })
                OutlinedTextField(temp, { temp = it }, label = { Text("Temperatura (opcional)") }, singleLine = true)
                OutlinedTextField(maxTokens, { maxTokens = it }, label = { Text("Tamanho máximo da resposta, em tokens (opcional)") }, singleLine = true)
                OutlinedTextField(timeout, { timeout = it }, label = { Text("Tempo limite em segundos") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(p.copy(name = name, baseUrl = url, model = model, allowHttp = http, temperature = temp.toDoubleOrNull(),
                    maxTokens = maxTokens.toIntOrNull(), timeoutSec = timeout.toIntOrNull() ?: 120, tools = tools), key.ifEmpty { null })
            }) { Text("Gravar") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

@Composable
private fun McpDialog(s: AgentStore.McpServer, onDismiss: () -> Unit, onSave: (AgentStore.McpServer, String?) -> Unit) {
    var name by remember { mutableStateOf(s.name) }
    var url by remember { mutableStateOf(s.url) }
    var token by remember { mutableStateOf("") }
    var http by remember { mutableStateOf(s.allowHttp) }
    var on by remember { mutableStateOf(s.enabled) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (s.id.isEmpty()) "Novo servidor MCP" else s.name) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true)
                OutlinedTextField(url, { url = it }, label = { Text("Endereço") }, supportingText = { Text("Ex.: http://192.168.0.10:3001/mcp") }, singleLine = true)
                OutlinedTextField(token, { token = it }, label = { Text(if (s.id.isEmpty()) "Token (opcional)" else "Novo token (opcional)") }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation())
                CheckLine("Aceitar http, sem criptografia", http, { http = it }, "Só para um servidor na sua rede.")
                CheckLine("Ligado", on, { on = it })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(s.copy(name = name, url = url, allowHttp = http, enabled = on), token.ifEmpty { null }) }) { Text("Gravar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
