package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.ProcessRegistry
import com.santiovox.quilproduction.runtime.TermuxInternal
import com.santiovox.quilproduction.runtime.TrustedMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File

private class Env(val app: AppEntity, val old: Boolean, val keptOld: Boolean, val system: Long, val home: Long, val oldSize: Long, val distros: List<Pair<String, Long>>, val running: Int)

private fun environments(c: android.content.Context, apps: List<AppEntity>): List<Env> = apps.mapNotNull { a ->
    val base = TermuxInternal.paths(c, a.id).base; if (!base.isDirectory) return@mapNotNull null
    val now = TermuxInternal.current(c, a.id); val old = LinuxBase.usesOld(base); val list = LinuxDistro.list(c, a.id)
    Env(a, old, !old && LinuxBase.hasOld(base), TermuxInternal.sizeBytes(now.distro?.root ?: now.usr), TermuxInternal.sizeBytes(now.home), if (!old && LinuxBase.hasOld(base)) listOf("usr", "cache", "raiz").sumOf { TermuxInternal.sizeBytes(File(base, it)) } else 0,
        (0 until list.length()).map { list.getJSONObject(it).getString("name") }.map { it to TermuxInternal.sizeBytes(LinuxDistro.Tree(base, it).root) }, ProcessRegistry.list(a.id).size)
}.filter { it.system + it.home + it.oldSize > 0 || it.distros.isNotEmpty() }

/** O Linux do Quil: o ambiente de cada app, os motores que todos usam e quanto cada coisa ocupa. */
@Composable
fun LinuxScreen(onBack: () -> Unit, onApp: (String) -> Unit, onProcesses: () -> Unit, onSecurity: () -> Unit) {
    val c = LocalContext.current; val apps by remember { c.container.repository.observeAll() }.collectAsState(initial = null); val change by FileDesk.changes.collectAsState()
    val envs by produceState<List<Env>?>(null, apps, change) { val l = apps ?: return@produceState; value = withContext(Dispatchers.IO) { environments(c, l) } }
    val engines by produceState<List<Triple<String, String, Long>>>(emptyList(), change) { value = withContext(Dispatchers.IO) { LinuxDistro.engines(c) } }
    var ask by remember { mutableStateOf<Job?>(null) }; val trusted = remember(change) { TrustedMode.enabled(c) }
    Page("Linux", onBack) { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            WorkCard()
            if (!TermuxInternal.available(c)) Notice(LinuxBase.missing(c) ?: "O Linux do Quil não está disponível neste aparelho: faltam componentes para este processador.", icon = QIcons.TriangleAlert, bad = true)
            Group {
                Line("Linux do Quil", icon = QIcons.Terminal, note = "${LinuxBase.label(c)}, dentro do próprio aplicativo. Não precisa do Termux.", trailing = {})
                Line("Código confiável", icon = QIcons.Shield, note = if (trusted) "Ligado: os apps que você autorizar podem usar o Linux." else "Desligado: nenhum app roda programas do Linux.", onClick = onSecurity)
                Line("O que está rodando", icon = QIcons.Activity, onClick = onProcesses)
            }
            GroupTitle("Ambientes dos apps")
            val list = envs
            if (list == null) Row(Modifier.fillMaxWidth().padding(24.dp), Arrangement.Center, Alignment.CenterVertically) { CircularProgressIndicator() }
            else if (list.isEmpty()) Card { Text("Nenhum app instalou um ambiente Linux. Cada app que usa Linux ganha o seu, separado dos outros.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else list.sortedByDescending { it.system + it.home + it.oldSize }.forEach { e ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp, 14.dp, 16.dp, 4.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
                        AppIcon(e.app, size = 40.dp)
                        Column(Modifier.weight(1f)) { Text(e.app.name, style = MaterialTheme.typography.titleMedium); Text((if (e.old) "Ambiente antigo, no formato do Termux" else "Linux do Quil") + if (e.running > 0) " · ${FileDesk.count(e.running, "processo rodando", "processos rodando")}" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Text(bytes(e.system + e.home + e.oldSize + e.distros.sumOf { it.second }), style = MaterialTheme.typography.titleSmall.tabular())
                    }
                    Column(Modifier.padding(16.dp, 4.dp)) {
                        Size("Sistema e pacotes", e.system); Size("Arquivos pessoais", e.home); if (e.keptOld) Size("Ambiente antigo guardado", e.oldSize); e.distros.forEach { (n, b) -> Size(n.replaceFirstChar { it.uppercase() }, b) }
                    }
                    if (e.old) Line("Passar para o Linux do Quil", icon = QIcons.ArrowRight, note = "Copia, confere e reinstala os pacotes. O antigo fica guardado.", onClick = { ask = Job.Migrate(e.app) })
                    if (e.keptOld) { Line("Voltar ao ambiente antigo", icon = QIcons.History, onClick = { ask = Job.Back(e.app) }); Line("Apagar o ambiente antigo", icon = QIcons.Trash2, note = "Libera ${bytes(e.oldSize)}.", onClick = { ask = Job.Forget(e.app) }) }
                    e.distros.forEach { (n, b) -> Line("Apagar ${n.replaceFirstChar { it.uppercase() }}", icon = QIcons.Trash2, note = "Libera ${bytes(b)}.", onClick = { ask = Job.Distro(e.app, n) }) }
                    if (!e.old) Line("Reinstalar do zero", icon = QIcons.RefreshCw, note = "Apaga os pacotes. Os arquivos pessoais ficam.", onClick = { ask = Job.Reset(e.app) })
                    Line("Detalhes do app", icon = QIcons.Info, onClick = { onApp(e.app.id) })
                }
            }
            GroupTitle("Motores que os apps dividem")
            if (engines.isEmpty()) Card { Text("Nenhum. O Windows de 64 bits baixa o dele na primeira vez que um programa precisar.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            else Group { engines.forEach { (id, label, size) -> Line(label.removePrefix("o ").replaceFirstChar { it.uppercase() }, icon = QIcons.AppWindow, note = "${bytes(size)}. Toque para apagar; ele volta quando um programa precisar.", trailing = {}, onClick = { ask = Job.Engine(id, label) }) } }
        }
    }
    ask?.let { j ->
        AlertDialog({ ask = null }, title = { Text(j.title) }, text = { Text(j.text) }, dismissButton = { TextButton({ ask = null }) { Text("Cancelar") } },
            confirmButton = { TextButton({ ask = null; if (!j.run(c.applicationContext)) android.widget.Toast.makeText(c, "Espere a operação de agora terminar", android.widget.Toast.LENGTH_LONG).show() }) { Text(j.button, color = if (j.destroys) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) } })
    }
}

@Composable
private fun Size(name: String, b: Long) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), Arrangement.SpaceBetween) { Text(name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant); Text(bytes(b), style = MaterialTheme.typography.bodyMedium.tabular()) }

private fun JSONArray?.words() = if (this == null) emptyList() else (0 until length()).map { optString(it) }

private sealed class Job(val title: String, val text: String, val button: String, val destroys: Boolean, val run: (android.content.Context) -> Boolean) {
    class Migrate(a: AppEntity) : Job("Passar «${a.name}» para o Linux do Quil?", "O Quil copia os arquivos pessoais, confere um por um e reinstala os pacotes pela internet. Se algo falhar, nada muda. O ambiente antigo fica guardado até você apagar.", "Passar", false, { c ->
        FileDesk.start(c, "Passando «${a.name}» para o Linux do Quil") { _, _ -> val r = LinuxBase.migrate(c, a.id, network = true) { FileDesk.note(it) }.json; val gone = r.optJSONArray("missing").words(); val redo = r.optJSONArray("rebuild").words()
            "«${a.name}» já usa o Linux do Quil: ${r.optInt("files")} arquivos conferidos." + (if (gone.isNotEmpty()) " Não existem na base nova: ${gone.joinToString()}." else "") + (if (redo.isNotEmpty()) " Precisam ser recompilados: ${redo.take(5).joinToString()}." else "") to null } })
    class Back(a: AppEntity) : Job("Voltar ao ambiente antigo?", "«${a.name}» volta a usar o ambiente de antes. O que foi feito no novo continua guardado.", "Voltar", false, { c -> FileDesk.start(c, "Voltando o Linux de «${a.name}»") { _, _ -> (if (LinuxBase.rollback(c, a.id)) "«${a.name}» voltou ao ambiente antigo." else "Não havia ambiente antigo.") to null } })
    class Forget(a: AppEntity) : Job("Apagar o ambiente antigo de «${a.name}»?", "Os pacotes e a pasta pessoal que ficaram nele somem de vez. O ambiente novo não muda.", "Apagar", true, { c -> FileDesk.start(c, "Apagando o ambiente antigo") { _, _ -> "${bytes(LinuxBase.forget(c, a.id))} liberados." to null } })
    class Distro(a: AppEntity, n: String) : Job("Apagar ${n.replaceFirstChar { it.uppercase() }} de «${a.name}»?", "Todos os programas e arquivos dentro dela somem de vez. A pasta pessoal do Linux do Quil fica.", "Apagar", true, { c ->
        FileDesk.start(c, "Apagando $n") { _, _ -> TermuxInternal.stopApp(a.id); val p = TermuxInternal.paths(c, a.id, n); val t = LinuxDistro.Tree(p.base, n); t.marker.delete(); TermuxInternal.deleteTree(t.dir); TermuxInternal.deleteTree(p.short); "$n apagada." to null } })
    class Reset(a: AppEntity) : Job("Reinstalar o Linux de «${a.name}»?", "Os pacotes instalados somem e a base limpa volta na próxima vez que ele usar o Linux. A pasta pessoal fica.", "Reinstalar", true, { c ->
        FileDesk.start(c, "Limpando o Linux de «${a.name}»") { _, _ -> TermuxInternal.stopApp(a.id); val p = TermuxInternal.current(c, a.id); p.distro?.let { it.marker.delete(); TermuxInternal.deleteTree(it.dir); TermuxInternal.deleteTree(p.short) }; "O Linux de «${a.name}» volta limpo na próxima vez." to null } })
    class Engine(id: String, label: String) : Job("Apagar $label?", "Todos os apps usam o mesmo. O que os programas gravaram na pasta pessoal do motor também some; os programas importados ficam.", "Apagar", true, { c -> FileDesk.start(c, "Apagando $label") { _, _ -> LinuxDistro.removeEngine(c, id); "Motor apagado." to null } })
}
