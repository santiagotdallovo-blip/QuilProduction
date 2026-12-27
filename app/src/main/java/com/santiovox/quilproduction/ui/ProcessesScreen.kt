@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.runtime.BackgroundKeeper
import com.santiovox.quilproduction.runtime.ProcessRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Rótulos do tipo de processo (o `kind` do [ProcessRegistry]). */
object ProcessLabels {
    fun kind(k: String) = when (k) {
        "termux-internal" -> if (com.santiovox.quilproduction.runtime.NativeSpawn.walled) "Linux do Quil (só alcança os arquivos do app)" else "Linux do Quil (código confiável, sem isolamento)"
        "python-native" -> "Python nativo (isolado)"
        "node-native" -> "Node.js nativo (isolado)"
        "nexus-tool" -> "Ferramenta do Nexus (processo isolado)"
        else -> k
    }

    fun duration(ms: Long): String {
        val s = ms / 1000
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}min ${s % 60}s"
            else -> "${s / 3600}h ${(s % 3600) / 60}min"
        }
    }

    fun bytes(b: Long): String = when {
        b >= 1L shl 30 -> "%.1f GB".format(b / 1073741824.0)
        b >= 1L shl 20 -> "%.1f MB".format(b / 1048576.0)
        else -> "${b / 1024} KB"
    }
}

/**
 * Processos e Execução: o que os apps do Quil estão rodando agora fora da página (programas do Termux interno, Python e
 * Node nativos) e o que mantém o Quil vivo em segundo plano. Tudo pode ser encerrado daqui. Atualiza a cada segundo.
 */
@Composable
fun ProcessesScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as QuilApp).container
    var processes by remember { mutableStateOf<List<ProcessRegistry.Entry>>(emptyList()) }
    var usage by remember { mutableStateOf<Map<String, ProcessRegistry.Usage>>(emptyMap()) }
    var holds by remember { mutableStateOf<List<BackgroundKeeper.Hold>>(emptyList()) }
    var names by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var confirmAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        while (true) {
            val list = ProcessRegistry.list()
            processes = list
            holds = container.keeper.holds()
            usage = withContext(Dispatchers.IO) {
                list.filter { it.pid > 0 }.mapNotNull { e -> ProcessRegistry.groupUsage(e.pid)?.let { e.id to it } }.toMap()
            }
            val ids = (list.map { it.appId } + holds.map { it.appId }).toSet() - names.keys
            if (ids.isNotEmpty()) {
                names = names + withContext(Dispatchers.IO) { ids.associateWith { id -> container.repository.get(id)?.name ?: id } }
            }
            delay(1_000)
        }
    }

    Page("Processos e Execução", onBack, actions = { if (processes.isNotEmpty() || holds.isNotEmpty()) TextButton(onClick = { confirmAll = true }) { Text("Encerrar tudo") } }) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { GroupTitle("Programas rodando agora") }
            if (processes.isEmpty()) item { Group { Line("Nenhum programa rodando", icon = QIcons.CircleCheck, note = "Aqui aparece o que um app iniciar fora da página: Python, Node.js, Linux e servidores.") } }
            items(processes, key = { it.id }) { e ->
                val u = usage[e.id]
                Group {
                    Line(names[e.appId] ?: e.appId, icon = if (e.network) QIcons.Server else QIcons.Terminal, note = "${ProcessLabels.kind(e.kind)}${e.service?.let { " · serviço $it" } ?: ""}${if (e.network) " · com rede" else ""}",
                        trailing = { TextButton(onClick = { e.kill() }) { Text("Encerrar") } })
                    val parts = buildList {
                        add("há ${ProcessLabels.duration(System.currentTimeMillis() - e.startedAt)}")
                        if (e.pid > 0) add("pid ${e.pid}")
                        u?.let {
                            add("CPU ${ProcessLabels.duration(it.cpuMs)}")
                            add("memória ${ProcessLabels.bytes(it.rssBytes)}")
                            if (it.processes > 1) add("${it.processes} processos")
                        }
                    }
                    Column(Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(e.label, style = MaterialTheme.typography.bodyMedium, maxLines = 3)
                        Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (processes.count { it.appId == e.appId } > 1) TextButton(onClick = { ProcessRegistry.killApp(e.appId) }) { Text("Encerrar os deste app") }
                    }
                }
            }
            item { GroupTitle("Mantendo o Quil em segundo plano") }
            item {
                Group {
                    if (holds.isEmpty()) Line("Nada", icon = QIcons.Leaf, note = "O Quil fecha junto com os apps.")
                    holds.forEach { h -> Line(names[h.appId] ?: h.appId, icon = QIcons.Timer, note = h.name + if (h.retained) " · roda mesmo fechado" else "", trailing = { TextButton(onClick = { container.keeper.releaseApp(h.appId) }) { Text("Parar") } }) }
                }
            }
            item { GroupTitle("Tarefas com o app fechado") }
            item { BackgroundTasks() }
            item { Text("Com o Quil em segundo plano, o Android pode encerrar programas para poupar bateria.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    if (confirmAll) {
        AlertDialog(
            onDismissRequest = { confirmAll = false },
            title = { Text("Encerrar tudo?") },
            text = { Text("Encerra todos os programas acima e para os apps em segundo plano. Trabalho não salvo neles é perdido.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmAll = false
                    ProcessRegistry.list().forEach { it.kill() }
                    container.keeper.releaseAll()
                }) { Text("Encerrar") }
            },
            dismissButton = { TextButton(onClick = { confirmAll = false }) { Text("Cancelar") } },
        )
    }
}
