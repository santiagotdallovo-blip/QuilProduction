@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import androidx.compose.ui.Alignment
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccesses
import kotlinx.coroutines.delay

/**
 * Central de permissões em duas camadas:
 *  1. do Android para o Quil — acessos especiais (cada um ligado pelo usuário numa tela do Android) e permissões comuns;
 *  2. do Quil para os apps — cada permissão do Quil e o estado dela em cada app (tocar abre os Detalhes do app).
 * Nada aqui concede algo sozinho: os botões abrem as telas onde o usuário decide.
 */
@Composable
fun PermissionsCenterScreen(onBack: () -> Unit, onApp: (String) -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as QuilApp).container
    val apps by container.repository.observeAll().collectAsState(initial = emptyList())
    var tab by remember { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_500); refresh++ } } // a volta das Configurações atualiza sozinha

    Page("Central de permissões", onBack) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            androidx.compose.foundation.layout.FlowRow(Modifier.padding(16.dp, 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(tab == 0, { tab = 0 }, { Text("Acessos do Quil") }); FilterChip(tab == 1, { tab = 1 }, { Text("Acessos dos apps") })
            }
            if (tab == 0) AndroidLayer(refresh) else QuilLayer(apps, onApp)
        }
    }
}

/** O nome que o próprio Android dá à permissão, no idioma do aparelho. Permissão que esta versão não tem fica com o nome técnico. */
private fun androidName(context: android.content.Context, perm: String): String = runCatching {
    context.packageManager.getPermissionInfo(perm, 0).loadLabel(context.packageManager).toString().takeIf { it.isNotBlank() && it != perm }
}.getOrNull()?.replaceFirstChar { it.uppercase() } ?: perm.substringAfterLast('.')

@Composable
private fun AndroidLayer(refresh: Int) {
    val context = LocalContext.current
    var turnedOff by remember { mutableIntStateOf(0) }
    val special = remember(refresh, turnedOff) { SpecialAccesses.all.map { it to (SpecialAccesses.supported(context, it.kind) && SpecialAccesses.granted(context, it.kind)) } }
    val runtime = remember(refresh) {
        QuilPermission.entries.flatMap { it.androidPermissions }.distinct().map { p ->
            p to (context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED)
        }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Text("Um app só usa um destes acessos se também tiver a permissão correspondente no Quil. Você liga e desliga nas configurações do Android.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        items(special, key = { it.first.id }) { (info, granted) ->
            val supported = SpecialAccesses.supported(context, info.kind); val off = supported && granted && SpecialAccesses.canTurnOff(info.kind)
            Group {
                Line(info.title, note = info.purpose, enabled = supported, onClick = if (!supported) null else ({ if (off) { SpecialAccesses.turnOff(context, info.kind); turnedOff++ } else SpecialAccesses.open(context, info.kind) }), trailing = {
                    Column(horizontalAlignment = Alignment.End) {
                        StatusTag(if (!supported) "Não existe aqui" else if (granted) "Ligado" else "Desligado", if (granted) LocalStatusColors.current.good else MaterialTheme.colorScheme.outline)
                        if (supported) Text(if (off) "Desligar" else if (granted) "Revisar" else "Abrir", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                })
            }
        }
        item { GroupTitle("Permissões comuns do Android") }
        item {
            Group {
                runtime.forEach { (perm, granted) -> Line(androidName(context, perm), trailing = { StatusTag(if (granted) "Concedida" else "Não concedida", if (granted) LocalStatusColors.current.good else MaterialTheme.colorScheme.outline) }) }
                Line("Permissões do Quil no Android", icon = QIcons.ExternalLink, onClick = { runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } })
            }
        }
    }
}

@Composable
private fun QuilLayer(apps: List<com.santiovox.quilproduction.data.AppEntity>, onApp: (String) -> Unit) {
    var open by remember { mutableStateOf<String?>(null) }
    // permissões que algum app declarou ou que têm decisão salva
    val rows = QuilPermission.entries.map { p ->
        p to apps.filter { a -> p.id in a.declaredPermissions || a.stateOf(p) != PermState.ASK }
    }.filter { it.second.isNotEmpty() }
    if (rows.isEmpty()) { Blank(QIcons.ShieldCheck, "Nenhum pedido ainda", "Quando um app declarar ou usar uma permissão, ela aparece aqui."); return }
    LazyColumn(contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(rows, key = { it.first.id }) { (p, list) ->
            val allowed = list.count { it.stateOf(p) == PermState.ALLOW }
            Group {
                Line(p.title, icon = p.icon, note = (if (allowed == 0) "Nenhum app com permissão" else if (allowed == 1) "1 app pode usar" else "$allowed apps podem usar") + " · " + p.risk.label.lowercase(), onClick = { open = if (open == p.id) null else p.id },
                    trailing = { Icon(if (open == p.id) QIcons.ChevronDown else QIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) })
                if (open == p.id) {
                    Text(p.description, Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    list.forEach { a -> Line(a.name, note = when (a.stateOf(p)) { PermState.ALLOW -> "Permitir"; PermState.DENY -> "Negar"; PermState.ASK -> "Perguntar" }, onClick = { onApp(a.id) }) }
                }
            }
        }
    }
}
