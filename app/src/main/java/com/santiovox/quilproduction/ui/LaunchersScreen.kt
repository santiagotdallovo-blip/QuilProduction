@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.santiovox.quilproduction.QuilApp
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.HomeApp
import kotlinx.coroutines.delay

/**
 * Gerenciador de telas iniciais (4.5.0): qual app do Quil o botão Início abre, a lista do Quil como tela inicial
 * (também a recuperação), o histórico das escolhas e a volta ao launcher original do aparelho.
 */
@Composable
fun LaunchersScreen(onBack: () -> Unit, onApp: (String) -> Unit) {
    val context = LocalContext.current
    val container = (context.applicationContext as QuilApp).container
    val apps by container.repository.observeAll().collectAsState(initial = emptyList())
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(1_500); refresh++ } }
    val chosen = remember(refresh) { HomeApp.get(context) }
    val recovery = remember(refresh) { HomeApp.recovery(context) }
    val isDefault = remember(refresh) { HomeApp.isQuilDefaultHome(context) }
    val history = remember(refresh) { HomeApp.history(context) }
    val roleRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }

    fun name(id: String?) = when (id) {
        null -> "nenhuma (o Quil não é a tela inicial)"
        HomeApp.QUIL_LIST -> "a lista de apps do Quil"
        else -> apps.firstOrNull { it.id == id }?.name ?: "app removido"
    }

    /** Grava a escolha e, se o Quil ainda não é o launcher padrão, pede ao Android (papel de tela inicial). */
    fun choose(id: String) {
        HomeApp.set(context, id)
        refresh++
        if (HomeApp.isQuilDefaultHome(context)) return
        if (Build.VERSION.SDK_INT >= 29) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                roleRequest.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                return
            }
        }
        runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    val candidates = apps.filter { QuilPermission.LAUNCHER.id in it.declaredPermissions }

    Page("Telas iniciais", onBack) { pad ->
        LazyColumn(Modifier.fillMaxSize().padding(pad), contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Group { Line(if (isDefault) "O botão Início abre o Quil" else "O botão Início abre a tela do aparelho", icon = if (isDefault) QIcons.CircleCheck else QIcons.Smartphone, note = "Escolhida: ${name(chosen)}") }
            }
            if (recovery != null) item { Notice("«${name(recovery)}» falhou ${HomeApp.MAX_FAILURES} vezes seguidas ao carregar. O Início mostra a lista do Quil até você escolher de novo.", icon = QIcons.TriangleAlert, bad = true) }
            item { GroupTitle("Escolher") }
            item {
                OptionCard("Lista de apps do Quil", "O botão Início mostra os apps do Quil. Também é a recuperação quando uma tela inicial falha.", selected = chosen == HomeApp.QUIL_LIST) { choose(HomeApp.QUIL_LIST) }
            }
            if (candidates.isEmpty()) {
                item { Text("Nenhum dos seus apps é uma tela inicial. Peça a uma IA um app com a permissão launcher.", Modifier.padding(horizontal = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            items(candidates, key = { it.id }) { a ->
                OptionCard(a.name, "App do Quil com a permissão \"Tela inicial e apps instalados\".", selected = chosen == a.id && recovery != a.id) {
                    choose(a.id)
                }
            }
            if (isDefault || chosen != null) item {
                OutlinedButton(
                    onClick = {
                        HomeApp.set(context, null)
                        refresh++
                        runCatching { context.startActivity(Intent(Settings.ACTION_HOME_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Voltar à tela inicial do aparelho") }
            }
            if (history.isNotEmpty()) {
                item { GroupTitle("Histórico") }
                items(history, key = { it.optString("appId") + it.optLong("since") }) { h ->
                    val id = h.optString("appId")
                    val removed = id != HomeApp.QUIL_LIST && apps.none { it.id == id }
                    Group {
                        Line(name(id).replaceFirstChar { it.uppercase() }, icon = QIcons.History, note = "Escolhida " + ago(h.optLong("since")), onClick = if (!removed && id != HomeApp.QUIL_LIST) ({ onApp(id) }) else null,
                            trailing = if (!removed && id != chosen) ({ TextButton(onClick = { choose(id) }) { Text("Usar de novo") } }) else null)
                    }
                }
            }
        }
    }
}

@Composable
private fun OptionCard(title: String, detail: String, selected: Boolean, onChoose: () -> Unit) {
    Group {
        Line(title, icon = QIcons.House, note = detail, trailing = if (selected) ({ StatusTag("Em uso", LocalStatusColors.current.good) }) else null)
        if (!selected) FilledTonalButton(onChoose, Modifier.padding(start = 56.dp, bottom = 12.dp)) { Text("Usar como tela inicial") }
    }
}
