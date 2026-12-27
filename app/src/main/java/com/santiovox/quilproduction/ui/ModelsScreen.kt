@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.ModelInventory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** M-08: modelos de IA guardados no aparelho, de todos os apps: tamanho, licença, se cabe na memória, conferência e exclusão. */
@Composable
fun ModelsScreen(onBack: () -> Unit, onApp: (String) -> Unit) {
    val c = LocalContext.current
    val repo = c.container.repository
    val scope = rememberCoroutineScope()
    var models by remember { mutableStateOf<List<ModelInventory.Model>?>(null) }
    var tick by remember { mutableIntStateOf(0) }
    var deleting by remember { mutableStateOf<ModelInventory.Model?>(null) }
    val hashes = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(tick) {
        val apps = repo.observeAll().first()
        models = withContext(Dispatchers.IO) { ModelInventory.scan(c, apps) { repo.dataDir(it.id) to repo.wwwDir(it.id) } }
    }
    fun hash(m: ModelInventory.Model) = scope.launch {
        hashes[m.file.path] = "Calculando…"
        hashes[m.file.path] = withContext(Dispatchers.IO) {
            runCatching {
                val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(1 shl 20)
                m.file.inputStream().use { s -> while (isActive) { val n = s.read(buf); if (n < 0) break; md.update(buf, 0, n) } }
                md.digest().joinToString("") { "%02x".format(it) }
            }.getOrElse { "Não foi possível ler o arquivo" }
        }
    }
    Page("Modelos de IA", onBack) { pad ->
        if (models?.isEmpty() == true) { Blank(QIcons.Bot, "Nenhum modelo guardado", "Quando um app baixar ou importar um arquivo .gguf, .onnx, .tflite ou parecido, ele aparece aqui, com tamanho e licença.", Modifier.padding(pad)); return@Page }
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val list = models
            item {
                Text(
                    when {
                        list == null -> "Procurando…"
                        else -> (if (list.size == 1) "1 modelo" else "${list.size} modelos") + ", ${ProcessLabels.bytes(list.sumOf { it.bytes })}. Os modelos rodam no próprio aparelho."
                    }, style = MaterialTheme.typography.bodyMedium,
                )
            }
            items(list.orEmpty(), key = { it.file.path }) { m ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(m.name, style = MaterialTheme.typography.titleMedium)
                        val kind = listOfNotNull(m.file.extension.uppercase(), m.advice?.optString("architecture")?.ifEmpty { null }, m.advice?.opt("quantization")?.toString()?.takeIf { it != "null" }, ProcessLabels.bytes(m.bytes))
                        Text("${m.app} · ${kind.joinToString(" · ")}", style = MaterialTheme.typography.bodySmall)
                        Text(m.path + if (m.bundled) " (veio dentro do app)" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        m.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                        m.advice?.let { Text(it.optString("message"), style = MaterialTheme.typography.bodySmall, color = if (it.optString("verdict") == "no") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
                        Text(if (m.license.isEmpty()) "Licença: o arquivo não informa. Confira na página de onde ele veio." else "Licença informada no arquivo: ${m.license}" + if (m.author.isNotEmpty()) " (${m.author})" else "", style = MaterialTheme.typography.bodySmall)
                        val h = hashes[m.file.path]
                        if (h != null) SelectionContainer { Text("SHA-256: $h", style = MaterialTheme.typography.bodySmall) }
                        // o mesmo arquivo em dois apps ocupa espaço duas vezes: só a conferência prova que é o mesmo
                        val twin = list.orEmpty().filter { it !== m && it.bytes == m.bytes }
                        if (twin.isNotEmpty()) Text(
                            if (h != null && h.length == 64 && twin.any { hashes[it.file.path] == h }) "É o mesmo arquivo guardado em ${twin.first { hashes[it.file.path] == h }.app}." else "Tem o mesmo tamanho de um modelo de ${twin.first().app}: confira os dois para saber se é repetido.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (h == null) OutlinedButton(onClick = { hash(m) }) { Text("Conferir (SHA-256)") }
                            TextButton(onClick = { onApp(m.appId) }) { Text("Ver o app") }
                            if (!m.bundled) TextButton(onClick = { deleting = m }) { Text("Apagar", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    deleting?.let { m ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Apagar ${m.name}?") },
            text = { Text("O arquivo ${m.path}, de ${m.app}, sai do aparelho (${ProcessLabels.bytes(m.bytes)}). O app pode precisar baixá-lo de novo. Não dá para desfazer.") },
            confirmButton = { TextButton(onClick = { deleting = null; scope.launch { withContext(Dispatchers.IO) { deleteInside(repo.dataDir(m.appId), m.file) }; c.container.audit.log(m.appId, "ai", "modelo apagado pelo usuário: ${m.path}"); tick++ } }) { Text("Apagar") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancelar") } },
        )
    }
}

private fun deleteInside(root: File, f: File) { if (f.canonicalPath.startsWith(root.canonicalPath + File.separator)) f.delete() }
