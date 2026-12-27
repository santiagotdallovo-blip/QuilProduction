@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.agent.AgentException
import com.santiovox.quilproduction.agent.AgentStore
import com.santiovox.quilproduction.agent.OpenApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** O documento lido, esperando a pessoa conferir o endereço e pôr a chave. */
private class Found(val doc: JSONObject?, val spec: OpenApi.Spec, val api: AgentStore.Api)

/** Ajustes > Inteligência artificial: serviços da internet ou da rede, descritos por OpenAPI, como ferramentas do agente. */
@Composable
fun ApisSection() {
    val c = LocalContext.current; val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }; val apis = remember(refresh) { AgentStore.apis(c) }
    var adding by remember { mutableStateOf(false) }; var found by remember { mutableStateOf<Found?>(null) }; var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<String?>(null) }
    fun load(read: suspend () -> Pair<String, String?>) {
        busy = true; problem = null
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { val (text, from) = read(); val doc = OpenApi.json(text); val spec = OpenApi.parse(doc, from); Found(doc, spec, AgentStore.Api("", spec.title, spec.base, allowHttp = spec.base.startsWith("http://"), authKind = spec.auth.kind, authName = spec.auth.name, ops = spec.ops.size)) } }
                .fold({ found = it; adding = false }, { problem = (it as? AgentException)?.message ?: it.message ?: "Não deu para ler o documento." })
            busy = false
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) load { (c.contentResolver.openInputStream(uri)!!.use { i -> i.readNBytesCompat(OpenApi.MAX_TEXT + 1) }.toString(Charsets.UTF_8)) to null }
    }

    GroupTitle("Serviços (APIs)")
    Group {
        for (a in apis) Line(a.name, icon = QIcons.Plug, note = (if (a.enabled) "" else "Desligado · ") + "${a.ops} operações · ${a.host()}", trailing = {
            RowMenu(a.name,
                RowAction(if (a.enabled) "Desligar" else "Ligar", QIcons.Power) { AgentStore.saveApi(c, a.copy(enabled = !a.enabled), null, null); refresh++ },
                RowAction("Editar", QIcons.Pencil) { runCatching { Found(null, AgentStore.apiSpec(c, a), a) }.fold({ found = it }, { problem = it.message }) },
                RowAction("Remover", QIcons.Trash2, "Remover ${a.name}?" to "A descrição e a chave são apagadas do Quil.") { AgentStore.deleteApi(c, a.id); refresh++ })
        })
        Line("Adicionar serviço", icon = QIcons.Plus, note = if (apis.isEmpty()) "Com a descrição OpenAPI ou Swagger de um serviço, o agente passa a usá-lo. O que muda algo lá pede o seu sim toda vez." else null, onClick = { problem = null; adding = true })
    }
    if (!adding) problem?.let { Notice(it, bad = true, icon = QIcons.TriangleAlert) }

    if (adding) {
        var url by remember { mutableStateOf("") }
        AlertDialog({ if (!busy) adding = false }, { TextButton({ load { ApiFetch.get(url.trim()) to url.trim() } }, enabled = !busy && url.isNotBlank()) { Text("Ler") } }, title = { Text("Adicionar serviço") },
            dismissButton = { TextButton({ pick.launch(arrayOf("*/*")) }, enabled = !busy) { Text("Escolher arquivo") } }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(url, { url = it }, label = { Text("Endereço da descrição") }, supportingText = { Text("O arquivo openapi.json, openapi.yaml ou swagger.json do serviço.") }, singleLine = true, enabled = !busy)
                    if (busy) LinearProgressIndicator()
                    problem?.let { Notice(it, bad = true, icon = QIcons.TriangleAlert) }
                }
            })
    }
    found?.let { f ->
        var name by remember(f) { mutableStateOf(f.api.name) }; var base by remember(f) { mutableStateOf(f.api.base) }; var http by remember(f) { mutableStateOf(f.api.allowHttp) }; var key by remember(f) { mutableStateOf("") }; var bad by remember(f) { mutableStateOf<String?>(null) }
        val writes = f.spec.ops.count { !it.reads }
        AlertDialog({ found = null }, {
            TextButton({ runCatching { AgentStore.saveApi(c, f.api.copy(name = name, base = base, allowHttp = http), f.doc, key.ifEmpty { null }) }.fold({ found = null; refresh++ }, { bad = it.message }) }) { Text("Gravar") }
        }, title = { Text(f.spec.title) }, dismissButton = { TextButton({ found = null }) { Text("Cancelar") } }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${f.spec.ops.size - writes} de leitura e $writes de escrita, que mudam algo no serviço." + if (f.spec.skipped.isEmpty()) "" else " Ficaram de fora ${f.spec.skipped.size} que o Quil não sabe chamar, como envio de arquivo.")
                OutlinedTextField(name, { name = it }, label = { Text("Nome") }, singleLine = true)
                OutlinedTextField(base, { base = it }, label = { Text("Endereço do serviço") }, supportingText = { Text("A chave só é mandada para este servidor.") }, singleLine = true)
                if (f.spec.auth.kind != "none") OutlinedTextField(key, { key = it }, label = { Text(when { f.api.id.isNotEmpty() -> "Nova chave (opcional)"; f.spec.auth.kind == "basic" -> "usuário:senha"; else -> "Chave ou token" }) }, singleLine = true, visualTransformation = PasswordVisualTransformation(), supportingText = f.spec.auth.note.takeIf { it.isNotEmpty() }?.let { { Text(it) } })
                CheckLine("Aceitar http, sem criptografia", http, { http = it }, "Só para um servidor na sua rede.")
                bad?.let { Notice(it, bad = true, icon = QIcons.TriangleAlert) }
            }
        })
    }
}

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream(); val b = ByteArray(64 * 1024)
    while (out.size() < max) { val n = read(b, 0, minOf(b.size, max - out.size())); if (n < 0) break; out.write(b, 0, n) }
    return out.toByteArray()
}

/** Busca a descrição: https, ou http só na rede local. Segue redirecionamento entre endereços seguros, porque nada secreto vai junto. */
private object ApiFetch {
    fun get(url: String): String {
        var at = if ("://" in url) url else "https://$url"
        repeat(4) {
            com.santiovox.quilproduction.agent.Endpoint.check(at, allowHttp = true)
            val c = okhttp3.OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).callTimeout(40, java.util.concurrent.TimeUnit.SECONDS).dns(com.santiovox.quilproduction.agent.Endpoint.dnsFor(at.startsWith("http://", true))).build()
            c.newCall(okhttp3.Request.Builder().url(at).header("Accept", "application/json, application/yaml, text/*;q=0.8, */*;q=0.1").build()).execute().use { r ->
                if (r.code in 300..399) { at = r.request.url.resolve(r.header("Location").orEmpty())?.toString() ?: throw AgentException("bad_spec", "O endereço redireciona para lugar nenhum."); return@repeat }
                if (!r.isSuccessful) throw AgentException("bad_spec", "O servidor respondeu ${r.code} para este endereço.")
                return r.body!!.byteStream().readNBytesCompat(OpenApi.MAX_TEXT + 1).toString(Charsets.UTF_8)
            }
        }
        throw AgentException("bad_spec", "O endereço redireciona vezes demais.")
    }
}
