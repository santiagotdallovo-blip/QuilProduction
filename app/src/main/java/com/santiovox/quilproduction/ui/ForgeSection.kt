package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.importer.LanguageChoice
import com.santiovox.quilproduction.manifest.AppIntegration
import com.santiovox.quilproduction.runtime.Forge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Linguagens e motores que os apps oferecem, e qual linguagem abre cada extensão. */
@Composable
fun ForgeSection(onApp: (String) -> Unit) {
    val c = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val data by produceState<Pair<List<Forge.Offer<AppIntegration.Language>>, List<Forge.Offer<AppIntegration.Engine>>>?>(null, tick) { value = withContext(Dispatchers.IO) { Forge.languages(c) to Forge.engines(c) } }
    val (languages, engines) = data ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        GroupTitle("Linguagens e motores")
        if (languages.isEmpty() && engines.isEmpty()) Group { Line("Nenhum app oferece", icon = QIcons.Code, note = "Um app pode criar uma linguagem de programação ou um motor de desenho e emprestar aos outros.") }
        languages.forEach { o ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${o.what.name} ${o.what.version}", style = MaterialTheme.typography.titleMedium)
                    Text("Linguagem do app ${o.app.name}. O botão Importar abre arquivos " + o.what.extensions.joinToString(", ") { ".$it" } + ".", style = MaterialTheme.typography.bodySmall)
                    o.what.extensions.forEach { ext ->
                        val rivals = languages.count { ext in it.what.extensions } > 1
                        val mine = remember(tick, ext) { Forge.association(c, ext) } == o.app.manifestId + "/" + o.what.id
                        if (mine) TextButton(onClick = { Forge.associate(c, ext, null); tick++ }) { Text("Deixar de abrir .$ext com esta") }
                        else OutlinedButton(onClick = { Forge.associate(c, ext, o); tick++ }) { Text(if (rivals) "Abrir .$ext com esta" else "Abrir sempre .$ext com esta") }
                    }
                    TextButton(onClick = { onApp(o.app.id) }) { Text("Ver o app") }
                }
            }
        }
        engines.forEach { o ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("${o.what.name} ${o.what.version}", style = MaterialTheme.typography.titleMedium)
                    Text("Motor do app ${o.app.name}" + if (o.what.handles.isEmpty()) "." else ", para projetos do tipo ${o.what.handles.joinToString(", ")}.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onApp(o.app.id) }) { Text("Ver o app") }
                }
            }
        }
    }
}

/** Na importação: duas linguagens abrem o mesmo tipo de arquivo. */
@Composable
fun LanguagePick(choice: LanguageChoice, modifier: Modifier, onPick: (Forge.Offer<AppIntegration.Language>) -> Unit) {
    Column(modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Qual linguagem abre .${choice.extension}?", style = MaterialTheme.typography.titleMedium)
        Text("A escolha fica guardada. Para mudar: Ferramentas dos apps, em Linguagens e motores.", style = MaterialTheme.typography.bodySmall)
        choice.options.forEach { o -> OutlinedButton(onClick = { onPick(o) }, modifier = Modifier.fillMaxWidth()) { Text("${o.what.name} ${o.what.version} (${o.app.name})") } }
    }
}
