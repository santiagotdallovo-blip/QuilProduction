@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.santiovox.quilproduction.BuildConfig
import org.json.JSONArray
import org.json.JSONObject

/** Avisos obrigatórios e licenças de tudo o que vai dentro do Quil (assets/licencas, gerado por tools/licencas.py). */
object Licenses {
    /** Texto exigido pelo Google para apps que usam o ARCore (developers.google.com/ar/develop/privacy-requirements). */
    const val ARCORE_NOTICE =
        "This application runs on Google Play Services for AR (ARCore), which is provided by Google and governed by the Google Privacy Policy."
    const val ARCORE_NOTICE_PT =
        "Este aplicativo usa o Google Play Services para RA (ARCore), fornecido pelo Google e regido pela Política de Privacidade do Google."
    const val ARCORE_PLAY_URL = "https://play.google.com/store/apps/details?id=com.google.ar.core"
    const val GOOGLE_PRIVACY_URL = "https://policies.google.com/privacy"

    class Item(val title: String, val detail: String, val url: String?, val text: String?)

    class Section(val title: String, val items: List<Item>, val note: String = "")

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

    private fun sources(root: JSONObject, key: String, title: String, note: String = "") = Section(title, root.optJSONArray(key)?.objects().orEmpty().map {
        Item(it.getString("nome"), "${it.getString("versao")} · ${it.getString("licenca")}", it.getString("fonte"), null)
    }, note)

    fun parse(json: String): List<Section> {
        val root = JSONObject(json)
        return listOf(
            Section("Componentes embutidos", root.getJSONArray("embutidos").objects().map {
                Item(it.getString("nome"), "${it.getString("versao")} · ${it.getString("licenca")}", it.getString("fonte"),
                    if (it.isNull("texto")) null else it.getString("texto"))
            }),
            Section("Textos das licenças", root.getJSONArray("textos").objects().map {
                Item(it.getString("nome"), "texto completo", null, it.getString("arquivo"))
            }),
            sources(root, "base", "Linux do Quil (Alpine)", "a receita e o código-fonte de cada versão estão no endereço indicado"),
            sources(root, "linux", "Máquina virtual (Alpine)"),
            sources(root, "node", "Node nativo (Alpine)"),
            sources(root, "baixados", "Windows completo", "o aparelho só baixa quando um programa de 64 bits precisa"),
            Section("Bibliotecas Android", root.getJSONArray("android").objects().map {
                Item(it.getString("nome"), "${it.getString("versao")} · ${it.getString("licenca")}", null, null)
            }),
        )
    }

    fun load(context: Context): List<Section> =
        parse(context.assets.open("licencas/inventario.json").bufferedReader().use { it.readText() })

    fun text(context: Context, file: String): String =
        context.assets.open("licencas/$file").bufferedReader().use { it.readText() }

    fun openLink(context: Context, url: String) {
        if (!com.santiovox.quilproduction.runtime.SystemPicker.hasBrowser(context, url.toUri())) return Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: android.content.ActivityNotFoundException) {
            Toast.makeText(context, url, Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val sections = remember { Licenses.load(context) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    BackHandler(enabled = open != null) { open = null }

    Page(open?.substringBefore(".txt") ?: "Sobre e licenças", { if (open != null) open = null else onBack() }) { padding ->
        val file = open
        if (file != null) {
            val lines = remember(file) { Licenses.text(context, file).lines() }
            SelectionContainer {
                LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                    items(lines) { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
                }
            }
            return@Page
        }
        var shown by rememberSaveable { mutableStateOf("") }
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Ring(1f, size = 96.dp, thickness = 14.dp)
                    Text("Quil Production", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium)
                    Text("Versão ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            item { GroupTitle("Realidade aumentada") }
            item {
                Group {
                    Text(Licenses.ARCORE_NOTICE, Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp), style = MaterialTheme.typography.bodyMedium)
                    Text(Licenses.ARCORE_NOTICE_PT, Modifier.padding(16.dp, 0.dp, 16.dp, 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Line("Google Play Services for AR", icon = QIcons.ExternalLink, onClick = { Licenses.openLink(context, Licenses.ARCORE_PLAY_URL) })
                    Line("Google Privacy Policy", icon = QIcons.ExternalLink, onClick = { Licenses.openLink(context, Licenses.GOOGLE_PRIVACY_URL) })
                }
            }
            item { GroupTitle("Software de outras pessoas") }
            item { Text("O Quil usa programas livres (GPL, LGPL, MPL, MIT e outras). Cada item traz a licença e o endereço do código-fonte.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            for (section in sections) {
                val on = shown == section.title
                item(key = section.title) { Group { Line(section.title, note = (if (section.items.size == 1) "1 item" else "${section.items.size} itens") + if (section.note.isEmpty()) "" else "; ${section.note}", onClick = { shown = if (on) "" else section.title }, trailing = { Icon(if (on) QIcons.ChevronDown else QIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }) } }
                if (on) items(section.items) { entry ->
                    val action: (() -> Unit)? = when {
                        entry.text != null -> ({ open = entry.text })
                        entry.url != null -> ({ Licenses.openLink(context, entry.url) })
                        else -> null
                    }
                    Line(entry.title, note = entry.detail + if (entry.url != null) "\n" + entry.url else "", onClick = action, trailing = if (action == null) null else ({ Icon(if (entry.text != null) QIcons.FileText else QIcons.ExternalLink, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }))
                }
            }
        }
    }
}
