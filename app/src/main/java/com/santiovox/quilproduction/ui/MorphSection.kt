package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.Morph

/** Ajustes: quem é a interface do Quil. Só aparece quando há um app que saiba ser. */
@Composable
fun MorphSection() {
    val c = LocalContext.current
    val apps by remember { c.container.repository.observeAll() }.collectAsState(emptyList())
    val options = Morph.candidates(apps)
    if (options.isEmpty()) return
    val tick by Morph.changes.collectAsState()
    val now = remember(tick, apps) { Morph.active(c) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Interface do Quil", style = MaterialTheme.typography.titleSmall)
            Text("Agora: " + (apps.firstOrNull { it.id == now }?.let { "${it.name} ${it.version}" } ?: "a original"), style = MaterialTheme.typography.bodyMedium)
            options.forEach { a -> if (a.id != now) MorphButton(a, "Experimentar ${a.name}") }
            if (now != null) OutlinedButton(onClick = { Morph.restore(c) }) { Text("Voltar à original") }
        }
    }
}

/** Detalhes do app: o mesmo botão, para quem chegou por ali. */
@Composable
fun MorphButton(app: AppEntity, label: String = "Usar como interface do Quil") {
    if (QuilPermission.INTERFACE.id !in app.declaredPermissions) return
    val c = LocalContext.current
    OutlinedButton(onClick = { Morph.begin(c, app) }, modifier = Modifier.fillMaxWidth()) { Text(label) }
}

/** A interface escolhida falhou e a original voltou: diz o motivo e deixa tentar de novo. */
@Composable
fun MorphNotice() {
    val c = LocalContext.current
    val tick by Morph.changes.collectAsState()
    val n = remember(tick) { Morph.notice(c) } ?: return
    val apps by remember { c.container.repository.observeAll() }.collectAsState(emptyList())
    fun close() = Morph.clearNotice(c)
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text("A interface original voltou") },
        text = { Text((if (n.name.isEmpty()) "Motivo: " else "«${n.name}» era a interface do Quil, e ") + n.reason + ". Seus apps, dados e permissões continuam iguais.") },
        confirmButton = { TextButton(onClick = ::close) { Text("Entendi") } },
        dismissButton = apps.firstOrNull { it.id == n.appId }?.let { a -> { TextButton(onClick = { close(); Morph.begin(c, a) }) { Text("Tentar de novo") } } },
    )
}

/** Só a exportação de um app, aberta por uma interface alternativa. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportScreen(appId: String, onBack: () -> Unit) {
    val c = LocalContext.current
    val app by remember(appId) { c.container.repository.observe(appId) }.collectAsState(null)
    Page("Exportar", onBack) { pad ->
        val a = app ?: return@Page
        Column(Modifier.fillMaxSize().padding(pad).verticalScroll(rememberScrollState()).padding(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) { AppIcon(a, size = 48.dp); Text(a.name, style = MaterialTheme.typography.titleLarge) }
            Group {
                Line("O que vai", icon = QIcons.CircleCheck, note = "O app como foi instalado: código, imagens, ícones e as bibliotecas que vieram com ele.")
                Line("O que não vai", icon = QIcons.Lock, note = "Seus dados, senhas, permissões e versões guardadas.")
            }
            ExportSection(a)
            Text("Para levar também os dados, use Continuar em outro aparelho, nos detalhes do app.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
