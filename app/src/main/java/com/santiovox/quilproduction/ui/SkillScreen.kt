@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.nexus.NexusDocs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A skill para QUALQUER agente de código criar apps para o Quil (gerada por tools/build-skill.py em assets/skill/). */
object SkillText {
    enum class Version(val asset: String, val label: String) {
        ESSENTIAL("skill/essencial.md", "Essencial"),
        COMPLETE("skill/completa.md", "Completa"),
    }

    const val PACKAGE_ASSET = "skill/quil-app-builder.zip"

    fun load(context: Context, version: Version): String =
        context.assets.open(version.asset).bufferedReader(Charsets.UTF_8).use { it.readText() }

    fun copy(context: Context, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("Skill do Quil", text))
        // Android 13+ já mostra a confirmação sozinho; nas versões antigas avisamos nós.
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Skill copiada", Toast.LENGTH_SHORT).show()
    }

    private fun send(context: Context, name: String, mime: String, write: (File) -> Unit) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, name)
        write(file)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND)
            .setType(mime)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        context.startActivity(Intent.createChooser(send, "Enviar skill").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }

    /** Compartilha o texto como arquivo (para salvar no Drive/Arquivos ou mandar para um agente). */
    fun shareText(context: Context, text: String, version: Version) =
        send(context, "quil-skill-${version.label.lowercase()}.txt", "text/plain") { it.writeText(text, Charsets.UTF_8) }

    /**
     * Pasta completa da skill (guias, referência da API, esquema, modelos, exemplos e scripts). Com [catalog], leva também o catálogo
     * vivo das ferramentas do Nexus (só quando o usuário ligou isso em Ferramentas dos apps).
     */
    fun sharePackage(context: Context, catalog: NexusDocs.Doc? = null) = send(context, "quil-app-builder.zip", "application/zip") { f ->
        context.assets.open(PACKAGE_ASSET).use { input ->
            f.outputStream().use { out -> if (catalog == null) input.copyTo(out) else NexusDocs.merge(input, out, catalog) }
        }
    }

    /** O catálogo do Nexus para a skill exportada: null enquanto o usuário não ligou "Incluir o catálogo na skill exportada". */
    suspend fun catalogForExport(context: Context): NexusDocs.Doc? = withContext(Dispatchers.IO) {
        val nexus = context.container.nexus
        if (!nexus.store.state().externalCatalog) return@withContext null
        nexus.refresh()
        NexusDocs.build(nexus.snapshot())
    }
}

@Composable
fun SkillScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var version by rememberSaveable { mutableStateOf(SkillText.Version.ESSENTIAL) }
    val text = remember(version) { SkillText.load(context, version) }
    // Linhas numa lista preguiçosa: o texto tem centenas de KB e não deve ser medido de uma vez.
    val lines = remember(text) { text.lines() }
    val scope = rememberCoroutineScope()
    var withCatalog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withCatalog = withContext(Dispatchers.IO) { context.container.nexus.store.state().externalCatalog } }

    Page("Skill para agentes", onBack) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Cole no agente de código (Claude Code, Codex, Cursor, Copilot…) junto com o pedido do app. Ele ensina o formato, " +
                        "as permissões e todas as funções do SDK. Essencial: regras e referência da API. Completa: com todos os guias e exemplos. " +
                        "O pacote .zip é a pasta da skill, com validador e scripts.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    SkillText.Version.entries.forEachIndexed { i, v ->
                        SegmentedButton(
                            selected = version == v,
                            onClick = { version = v },
                            shape = SegmentedButtonDefaults.itemShape(i, SkillText.Version.entries.size),
                        ) { Text(v.label) }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { SkillText.copy(context, text) }, modifier = Modifier.weight(1f)) { Text("Copiar") }
                    OutlinedButton(onClick = { SkillText.shareText(context, text, version) }, modifier = Modifier.weight(1f)) { Text("Enviar .txt") }
                }
                OutlinedButton(
                    onClick = { scope.launch { SkillText.sharePackage(context, SkillText.catalogForExport(context)) } },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Enviar pacote da skill (.zip)") }
                if (withCatalog) {
                    Text(
                        "O pacote leva também a lista das ferramentas dos seus apps instalados (você ligou isso em Ferramentas dos apps).",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    "${text.length / 1024} KB · ${lines.size} linhas",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider()
            val list = androidx.compose.foundation.lazy.rememberLazyListState()
            SelectionContainer(Modifier.weight(1f).arrowsRead(list)) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = PaddingValues(16.dp)) {
                    items(lines) { line ->
                        Text(line.ifEmpty { " " }, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp)
                    }
                }
            }
        }
    }
}
