@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.window.WindowPolicy
import com.santiovox.quilproduction.window.WindowPolicy.ExitIcon

/** O que cada escolha faz, com a saída que sobra (ninguém fica preso na tela cheia). */
internal fun exitIconHelp(mode: ExitIcon): String = when (mode) {
    ExitIcon.SHOW -> "O ícone fica no canto enquanto o app está em tela cheia."
    ExitIcon.FADE -> "O ícone aparece por 4 segundos ao abrir ou voltar ao app e some. Com o TalkBack ligado ele não some."
    ExitIcon.HIDE -> "O ícone não aparece. Para sair: passe o dedo na borda e use Voltar, ou desligue a tela cheia do app em Detalhes → Janela."
}

/** Escolha em fichas que quebram linha: cabe em tela estreita e com fonte grande (os botões segmentados cortavam o texto). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> ExitIconChoice(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o -> FilterChip(selected = o == selected, onClick = { onSelect(o) }, label = { Text(label(o)) }) }
    }
}

/** Ajustes → Tela cheia: a escolha geral, para os apps que não têm uma própria. */
@Composable
fun FullscreenSettingsSection() {
    val prefs = LocalContext.current.container.windowPrefs
    var mode by remember { mutableStateOf(WindowPolicy.exitIcon(null, prefs.generalExitIcon())) }
    var full by remember { mutableStateOf(prefs.fullscreenByDefault()) }
    GroupTitle("Tela cheia dos apps")
    Group {
        SwitchLine("Abrir em tela cheia", full, { full = it; prefs.setFullscreenByDefault(it) }, QIcons.Maximize, "Vale para os apps que não escolhem sozinhos. Desligado, eles abrem com as barras do Android.")
        PickLine("Ícone de sair, no canto", ExitIcon.entries, mode, { it.label }, { mode = it; prefs.setGeneralExitIcon(it) }, QIcons.Minimize, exitIconHelp(mode))
        Text("Cada app pode ter a própria escolha, em Detalhes, Janela.", Modifier.padding(start = 56.dp, end = 16.dp, bottom = 12.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ajustes → Controle: o que o botão Xbox/Guia faz. */
@Composable
fun ControllerSettingsSection() {
    val c = LocalContext.current
    var inside by remember { mutableStateOf(com.santiovox.quilproduction.window.ControllerPrefs.inside(c)) }; var outside by remember { mutableStateOf(com.santiovox.quilproduction.window.ControllerPrefs.outside(c)) }
    var full by remember { mutableStateOf(com.santiovox.quilproduction.window.DesktopMode.choice(c)) }; var tick by remember { mutableIntStateOf(0) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { tick++; onPauseOrDispose { } }
    val service = remember(tick) { com.santiovox.quilproduction.runtime.QuilTouchService.running != null }; val touch = com.santiovox.quilproduction.permissions.SpecialAccess.TOUCH_SERVICE
    GroupTitle("Botão Xbox, PS ou Guia")
    Group {
        SwitchLine("Abre a Central dentro do Quil", inside, { inside = it; com.santiovox.quilproduction.window.ControllerPrefs.setInside(c, it) }, QIcons.Gamepad2, "Desligado, o botão fica para o app. Segurar Select + Start faz o mesmo, para controles sem esse botão.")
        SwitchLine("Abre a Central em qualquer app", outside, { outside = it; com.santiovox.quilproduction.window.ControllerPrefs.setOutside(c, it) }, QIcons.LayoutGrid, "Usa o serviço de acessibilidade “Quil: toques fora do app”, que passa a receber os botões do controle.")
        if (outside && !service) Line("Ligar o serviço de acessibilidade", icon = QIcons.TriangleAlert, note = "Sem ele, o Android não entrega o botão quando outro app está aberto.", onClick = { com.santiovox.quilproduction.permissions.SpecialAccesses.open(c, touch) })
        Line("Personalizar a Central", icon = QIcons.SlidersHorizontal, note = "Blocos, ordem, alça na borda e configurações rápidas.", onClick = { com.santiovox.quilproduction.HubActivity.open(c) })
    }
    var console by remember { mutableStateOf(com.santiovox.quilproduction.window.ControllerPrefs.console(c)) }
    GroupTitle("Modo console")
    Group {
        Line("Abrir o modo console", icon = QIcons.Tv, note = "Tela inteira, cartazes grandes, tudo com o controle.", onClick = { c.startActivity(com.santiovox.quilproduction.MainActivity.at(c, "console")) })
        SwitchLine("Começar nele com um controle ligado", console, { console = it; com.santiovox.quilproduction.window.ControllerPrefs.setConsole(c, it) }, QIcons.Gamepad2, "Vale ao abrir o Quil pelo ícone.")
    }
    GroupTitle("Samsung DeX e telas com janelas")
    Group { com.santiovox.quilproduction.window.DesktopMode.Full.entries.forEach { f -> Line(f.label, onClick = { full = f; com.santiovox.quilproduction.window.DesktopMode.choose(c, f) }, trailing = { androidx.compose.material3.RadioButton(f == full, null) }) } }
    Notice("Escolhe o que abre já ocupando a tela inteira. Em telas comuns nada muda.")
    GroupTitle("Nas telas do Quil")
    Group { Line("A escolhe, B volta", note = "Direcional ou alavanca andam; L1 e R1 pulam entre os itens; Menu (≡) abre as ações do item."); Line("Sem tela de toque", note = "Tudo no Quil funciona só com o controle, o teclado ou o mouse.") }
}
