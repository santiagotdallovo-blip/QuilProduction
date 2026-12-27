package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.perf.DeviceMeter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Leitura do aparelho enquanto a tela está visível, de [every] em [every] milissegundos. */
@Composable
fun rememberDevice(every: Long = 2000): DeviceMeter.Sample? {
    val c = LocalContext.current; val owner = LocalLifecycleOwner.current; val meter = remember { DeviceMeter(c) }
    val s by produceState<DeviceMeter.Sample?>(null) { owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { value = withContext(Dispatchers.IO) { meter.sample() }; delay(if (value?.ownCpu == null) 500 else every) } } }
    return s
}

@Composable
internal fun heatColor(thermal: Int?, c: Float?): Color = LocalStatusColors.current.let { s -> if ((thermal ?: 0) >= 3 || (c ?: 0f) >= 45) s.bad else if ((thermal ?: 0) >= 1 || (c ?: 0f) >= 40) s.warn else s.good }

/** Um medidor com o anel: valor no meio, nome embaixo. */
@Composable
fun Meter(name: String, value: Float?, text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary, size: Dp = 84.dp) {
    val size = size.grown()
    Column(modifier.widthIn(min = size + 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Ring(value, size = size, color = color, label = "$name: $text") { Text(text, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center) }
        Text(name, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ferramentas: como o aparelho está agora e tudo o que cuida dos apps. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolsScreen(onGo: (String) -> Unit) {
    val c = LocalContext.current; val d = rememberDevice(); val diagnostics = c.container.diagnostics; val revision by diagnostics.revision.collectAsState()
    val errors by produceState(0, revision) { value = withContext(Dispatchers.IO) { runCatching { diagnostics.counts().optInt("openErrors") }.getOrDefault(0) } }
    Page("Ferramentas") { pad ->
        Column(Modifier.verticalScrollable().screenPadding(pad).padding(16.dp, 0.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface({ onGo("desempenho") }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.padding(16.dp, 20.dp)) {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        // quatro lado a lado ou dois e dois; nunca três e um
                        val four = maxWidth >= 288.dp && LocalConfiguration.current.fontScale < 1.3f; val size = if (four) minOf(84.dp, maxWidth / 4 - 12.dp) else 84.dp
                        val used = d?.let { 1f - it.ramFree.toFloat() / it.ramTotal }; val disk = d?.let { 1f - it.diskFree.toFloat() / it.diskTotal }
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalArrangement = Arrangement.spacedBy(16.dp), maxItemsInEachRow = if (four) 4 else 2) {
                            Meter("Memória", used, used?.let { "${(it * 100).toInt()}%" } ?: "…", size = size)
                            Meter("Espaço", disk, disk?.let { "${(it * 100).toInt()}%" } ?: "…", size = size)
                            Meter("Bateria", d?.batteryPercent?.let { it / 100f }, d?.batteryPercent?.let { "$it%" } ?: if (d == null) "…" else "sem", size = size)
                            Meter("Calor", d?.batteryC?.let { ((it - 20) / 30).coerceIn(0f, 1f) }, d?.batteryC?.let { "${it.toInt()} °C" } ?: "…", color = heatColor(d?.thermal, d?.batteryC), size = size)
                        }
                    }
                    Text("Monitor, perfis e testes de velocidade", Modifier.padding(top = 16.dp).align(Alignment.CenterHorizontally), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                }
            }
            GroupTitle("Agora")
            Group {
                Line("Processos e Execução", icon = QIcons.Activity, note = "O que está rodando, e como encerrar.", onClick = { onGo("processos") })
                Line("Central de controle", icon = QIcons.SlidersHorizontal, note = "Volume, brilho, apps e desempenho por cima de qualquer tela.", onClick = { com.santiovox.quilproduction.HubActivity.open(c) })
                Line("Feedback e Erros", icon = QIcons.TriangleAlert, note = if (errors == 0) "Nenhum erro aberto." else if (errors == 1) "1 erro aberto" else "$errors erros abertos", noteColor = if (errors > 0) LocalStatusColors.current.bad else MaterialTheme.colorScheme.onSurfaceVariant, onClick = { onGo("feedback") })
            }
            GroupTitle("Este aparelho")
            Group { Line("Conferir este aparelho", icon = QIcons.ClipboardList, note = "O que funciona aqui, testado de verdade: IA, placa gráfica, motores, voz.", onClick = { onGo("aparelho") }) }
            GroupTitle("Arquivos e motores")
            Group {
                Line("Arquivos", icon = QIcons.Folder, note = "Abrir, juntar, compactar e extrair (zip, 7z, rar, tar).", onClick = { onGo("arquivos") })
                Line("Leitura em voz alta", icon = QIcons.AudioLines, note = "Textos e documentos, sem internet.", onClick = { onGo("leitura") })
                Line("Linux", icon = QIcons.Terminal, note = "Ambientes dos apps, motores e espaço.", onClick = { onGo("linux") })
                Line("Modelos de IA", icon = QIcons.Bot, note = "Os arquivos de modelo e quem os usa.", onClick = { onGo("modelos") })
            }
            GroupTitle("Entre os apps e o Android")
            Group {
                Line("Ferramentas dos apps", icon = QIcons.Plug, note = "O que cada app oferece aos outros e à IA.", onClick = { onGo("ferramentas") })
                Line("Central de permissões", icon = QIcons.ShieldCheck, note = "Ver e revogar tudo num lugar só.", onClick = { onGo("permissoes") })
                Line("Telas iniciais", icon = QIcons.LayoutGrid, onClick = { onGo("telas-iniciais") })
                Line("Widgets", icon = QIcons.Blocks, onClick = { onGo("widgets") })
                Line("Limitações do Quil", icon = QIcons.CircleHelp, note = "O que não dá para fazer, e por quê.", onClick = { onGo("limitacoes") })
            }
        }
    }
}
