package com.santiovox.quilproduction.ui

import androidx.compose.foundation.layout.heightIn
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.data.AppDates
import com.santiovox.quilproduction.data.LibraryView
import java.time.ZoneId
import java.util.TimeZone

/**
 * O fuso do aparelho, atualizado na hora em que o usuário o troca: os valores guardados são UTC e nunca mudam; só o texto muda
 * (V5 item 11). `TimeZone.setDefault(null)` descarta o fuso que o processo guardou antes de ler o novo.
 */
@Composable
fun rememberLocalZone(): ZoneId {
    val context = LocalContext.current
    var zone by remember { mutableStateOf(ZoneId.systemDefault()) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                TimeZone.setDefault(null)
                zone = ZoneId.systemDefault()
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_TIMEZONE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return zone
}

/** Guarda a ordem e o filtro da grade entre aberturas (só preferência de tela; não toca nos apps). */
class HomeViewStore(context: Context) {
    private val prefs = context.getSharedPreferences("quil-home-view", Context.MODE_PRIVATE)

    fun load(): AppDates.View = runCatching {
        AppDates.View(
            sortBy = AppDates.SortBy.valueOf(prefs.getString("sort", null) ?: AppDates.SortBy.MANUAL.name),
            descending = prefs.getBoolean("desc", true),
            on = AppDates.FilterOn.valueOf(prefs.getString("on", null) ?: AppDates.FilterOn.NONE.name),
            period = AppDates.Period.valueOf(prefs.getString("period", null) ?: AppDates.Period.ANY.name),
        )
    }.getOrDefault(AppDates.View())

    /** Grade, lista ou sofá. Sem escolha: sofá na TV, grade no resto. */
    fun layout(tv: Boolean): LibraryView.Layout =
        runCatching { LibraryView.Layout.valueOf(prefs.getString("layout", null)!!) }.getOrDefault(if (tv) LibraryView.Layout.TV else LibraryView.Layout.GRID)

    fun density(): LibraryView.Density = runCatching { LibraryView.Density.valueOf(prefs.getString("density", null)!!) }.getOrDefault(LibraryView.Density.MEDIUM)

    fun saveLayout(l: LibraryView.Layout, d: LibraryView.Density) = prefs.edit().putString("layout", l.name).putString("density", d.name).apply()

    fun save(view: AppDates.View) {
        prefs.edit().putString("sort", view.sortBy.name).putBoolean("desc", view.descending).putString("on", view.on.name).putString("period", view.period.name).apply()
    }
}

/** "Mostrando 3 de 12 · ordenado por Última atualização (mais recentes primeiro)". */
fun describeView(view: AppDates.View, shown: Int, total: Int): String {
    val parts = mutableListOf<String>()
    when (view.on) {
        AppDates.FilterOn.NONE -> Unit
        AppDates.FilterOn.CREATED_UNKNOWN -> parts += "sem criação declarada"
        else -> parts += "${view.on.label.lowercase()}: ${view.period.label.lowercase()}"
    }
    if (view.sortBy == AppDates.SortBy.NAME) parts += "ordenado por nome (${if (view.descending) "Z a A" else "A a Z"})"
    else if (view.sortBy != AppDates.SortBy.MANUAL) parts += "ordenado por ${view.sortBy.label.lowercase()} (${if (view.descending) "mais recentes primeiro" else "mais antigos primeiro"}; datas desconhecidas no fim)"
    return "Mostrando $shown de $total · " + parts.joinToString(" · ")
}

@Composable
private fun ChoiceRow(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect, role = Role.RadioButton).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun DatesViewDialog(view: AppDates.View, onApply: (AppDates.View) -> Unit, onDismiss: () -> Unit) {
    var sortBy by remember { mutableStateOf(view.sortBy) }
    var desc by remember { mutableStateOf(view.descending) }
    var on by remember { mutableStateOf(view.on) }
    var period by remember { mutableStateOf(view.period) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ordenar e filtrar") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Ordenar por", style = MaterialTheme.typography.titleSmall)
                AppDates.SortBy.entries.forEach { ChoiceRow(it.label, sortBy == it) { if (sortBy != it) desc = it != AppDates.SortBy.NAME; sortBy = it } }
                if (sortBy != AppDates.SortBy.MANUAL) {
                    val byName = sortBy == AppDates.SortBy.NAME
                    ChoiceRow(if (byName) "Z a A" else "Mais recentes primeiro", desc) { desc = true }
                    ChoiceRow(if (byName) "A a Z" else "Mais antigos primeiro", !desc) { desc = false }
                }
                Text("Mostrar só apps com", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
                AppDates.FilterOn.entries.forEach { ChoiceRow(it.label, on == it) { on = it } }
                if (on == AppDates.FilterOn.CREATED || on == AppDates.FilterOn.INSTALLED || on == AppDates.FilterOn.UPDATED) {
                    Text("Período", Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleSmall)
                    AppDates.Period.entries.forEach { ChoiceRow(it.label, period == it) { period = it } }
                }
                Text(
                    "A criação declarada é o que o autor escreveu no app: pode faltar, e o Quil não a inventa. Apps sem data ficam no fim " +
                        "da lista. Para mover cards à mão, volte para \"Minha ordem\" sem filtro.",
                    Modifier.padding(top = 10.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onApply(AppDates.View(sortBy, desc, on, period)) }) { Text("Aplicar") } },
        dismissButton = {
            Row {
                TextButton(onClick = { onApply(AppDates.View()) }) { Text("Limpar") }
                TextButton(onClick = onDismiss) { Text("Cancelar") }
            }
        },
    )
}
