@file:OptIn(ExperimentalMaterial3Api::class)

package com.santiovox.quilproduction.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.json.JSONObject

/**
 * V5 M-23: boas-vindas e novidades. Um card DENTRO da tela inicial (nunca uma janela por cima, nunca outra tela no
 * caminho): quem abre o Quil por um widget, uma notificação ou pelo retorno do OAuth não passa por ele, e quem o ignora
 * continua usando a tela inicial normalmente. Aparece uma vez por versão; fechar vale até a próxima versão; a Ajuda mostra
 * o mesmo conteúdo quando o usuário quiser rever. Tudo local: nenhum acesso à rede.
 */
object WelcomePolicy {
    enum class Kind { NONE, FIRST_RUN, WHATS_NEW }

    /**
     * [dismissedVersionCode]: a versão cujo card o usuário já fechou (-1: nunca). [freshInstall]: este aparelho nunca
     * atualizou o Quil (primeira instalação igual à última atualização). Voltar para uma versão mais antiga não reabre o card.
     */
    fun decide(versionCode: Int, dismissedVersionCode: Int, freshInstall: Boolean): Kind = when {
        dismissedVersionCode >= versionCode -> Kind.NONE
        dismissedVersionCode < 0 && freshInstall -> Kind.FIRST_RUN
        else -> Kind.WHATS_NEW
    }
}

/** Conteúdo do card, lido de `assets/novidades.json` (cada novidade aponta a seção do CHANGELOG que a comprova). */
class WelcomeContent(
    val title: String,
    val intro: String,
    val versionName: String,
    val versionCode: Int,
    val features: List<Pair<String, String>>,
    val news: List<String>,
    /** Nomes curtos das novidades principais, para caberem numa linha do card. */
    val short: List<String> = emptyList(),
    /** Nome curto e texto de cada novidade, para a Ajuda. */
    val newsTitled: List<Pair<String, String>> = news.map { "" to it },
) {
    companion object {
        fun parse(json: String): WelcomeContent {
            val j = JSONObject(json)
            val f = j.getJSONArray("recursos")
            val n = j.getJSONArray("novidades")
            return WelcomeContent(
                j.getString("titulo"), j.getString("intro"), j.getString("versionName"), j.getInt("versionCode"),
                List(f.length()) { f.getJSONObject(it).let { o -> o.getString("titulo") to o.getString("texto") } },
                List(n.length()) { n.getJSONObject(it).getString("texto") },
                List(n.length()) { n.getJSONObject(it).optString("titulo") }.filter { it.isNotEmpty() },
                List(n.length()) { n.getJSONObject(it).let { o -> o.optString("titulo") to o.getString("texto") } },
            )
        }

        fun load(context: Context): WelcomeContent =
            parse(context.assets.open("novidades.json").bufferedReader().use { it.readText() })
    }
}

/** A versão do card que o usuário já fechou. Preferência local, fora do banco: não migra, não vai para a rede. */
class WelcomeStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("boas_vindas", Context.MODE_PRIVATE)

    fun dismissedVersionCode(): Int = prefs.getInt("fechada", -1)

    fun dismiss(versionCode: Int) {
        prefs.edit().putInt("fechada", versionCode).apply()
    }

    companion object {
        fun freshInstall(context: Context): Boolean = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.firstInstallTime == info.lastUpdateTime
        }.getOrDefault(false)

        fun kind(context: Context): WelcomePolicy.Kind =
            WelcomePolicy.decide(com.santiovox.quilproduction.BuildConfig.VERSION_CODE, WelcomeStore(context).dismissedVersionCode(), freshInstall(context))
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun WelcomeBanner(onImport: () -> Unit, onSettings: () -> Unit, onMore: () -> Unit, side: androidx.compose.ui.unit.Dp = 16.dp) {
    val context = LocalContext.current
    var kind by remember { mutableStateOf(WelcomeStore.kind(context)) }
    if (kind == WelcomePolicy.Kind.NONE) return
    val content = remember { runCatching { WelcomeContent.load(context) }.getOrNull() } ?: return
    Card(
        modifier = Modifier.fillMaxWidth().padding(side, 4.dp).testTag("boas-vindas"),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (kind == WelcomePolicy.Kind.FIRST_RUN) "Bem-vindo ao ${content.title}" else "Novidades do Quil ${content.versionName}",
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(onClick = {
                    WelcomeStore(context).dismiss(com.santiovox.quilproduction.BuildConfig.VERSION_CODE)
                    kind = WelcomePolicy.Kind.NONE
                }, modifier = Modifier.testTag("boas-vindas-fechar")) { Icon(QIcons.X, contentDescription = "Fechar") }
            }
            Text(
                if (kind == WelcomePolicy.Kind.FIRST_RUN) content.intro else content.short.take(5).joinToString(", ").ifEmpty { content.news.take(2).joinToString(" ") },
                style = MaterialTheme.typography.bodyMedium,
            )
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (kind == WelcomePolicy.Kind.FIRST_RUN) Button(onClick = onImport) { Text("Importar um app") }
                OutlinedButton(onClick = onMore) { Text(if (kind == WelcomePolicy.Kind.FIRST_RUN) "Ver como funciona" else "Ver tudo") }
                TextButton(onClick = onSettings) { Text("Ajustes") }
            }
        }
    }
}

/** A Ajuda: o mesmo conteúdo, completo, sempre disponível (não depende de o card ter sido fechado). */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun WelcomeScreen(onBack: () -> Unit, onImport: () -> Unit, onSettings: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val content = remember { runCatching { WelcomeContent.load(context) }.getOrNull() }
    Page("Ajuda e novidades", onBack) { padding ->
        if (content == null) { Text("Não foi possível ler o conteúdo de ajuda.", Modifier.padding(padding).padding(16.dp)); return@Page }
        LazyColumn(Modifier.padding(padding).fillMaxSize().testTag("ajuda"), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp, 4.dp, 16.dp, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(content.title, Modifier.padding(4.dp, 8.dp, 4.dp, 4.dp).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                Text(content.intro, Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Button(onClick = onImport) { Text("Importar um app") }; OutlinedButton(onClick = onSettings) { Text("Ajustes") } }
            }
            item { GroupTitle("Para começar") }
            item { Group { content.features.forEachIndexed { i, (t, x) -> Line(t, icon = listOf(QIcons.Download, QIcons.ShieldCheck, QIcons.Sparkles, QIcons.Gamepad2)[i % 4], note = x) } } }
            item { GroupTitle("O que há de novo na ${content.versionName}") }
            item { Group { content.newsTitled.forEach { (t, x) -> if (t.isEmpty()) Text(x, Modifier.padding(16.dp, 10.dp), style = MaterialTheme.typography.bodyMedium) else Line(t, note = x) } } }
        }
    }
}
