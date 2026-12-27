package com.santiovox.quilproduction.limitations

import android.content.Context
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.manifest.SdkCatalog
import com.santiovox.quilproduction.manifest.SdkInventory
import kotlinx.coroutines.flow.first

/** Junta num só texto o relato das IAs, os erros que o Quil registrou, os SDKs dos apps envolvidos e o que o catálogo desta versão diz (V5 F08). */
object LimitationDossier {
    suspend fun build(c: Context, r: LimitationRow): String {
        val container = c.container
        val module = r.feature.substringBefore('.')
        val occ = container.limitations.occurrences(r.id)
        val ids = occ.map { it.appId }.distinct().take(12)
        val apps = container.repository.observeAll().first().filter { it.id in ids }
        val errors = ids.flatMap { id ->
            container.diagnostics.query(appId = id, limit = 200).filter { d -> !d.isFeedback && Regex("\\b${Regex.escape(module)}\\b", RegexOption.IGNORE_CASE).containsMatchIn(listOfNotNull(d.code, d.title, d.message, d.source).joinToString(" ")) }
        }.sortedByDescending { it.lastSeen }.take(12).map { "${it.count}× ${it.appName} ${it.appVersion} (Quil ${it.quilVersion}) ${it.code.orEmpty()}: ${it.message.take(240)}" }
        val catalog = runCatching { SdkCatalog.load(c) }.getOrNull()
        val since = catalog?.versionOf(r.feature)
        val known = when {
            since != null -> "O catálogo desta versão tem Quil.${r.feature} (desde a $since)." + if (occ.any { it.hostVersion.isNotEmpty() && LimitationsStore.compareVersions(it.hostVersion, since) < 0 }) " Chegou DEPOIS de um dos relatos: pode já estar resolvida, teste." else ""
            else -> "O catálogo desta versão não tem um método chamado Quil.${r.feature}."
        }
        val sdk = apps.map { a ->
            val report = runCatching { SdkInventory.inspect(c, container.repository.wwwDir(a.id), a.entry, a.isBundle) }.getOrNull()
            "${a.name} ${a.version}: SDK declarado ${report?.declaredMinQuil?.ifBlank { null } ?: "nenhum"}, SDK que o código usa ${report?.inferredMinQuil ?: "não identificado"}, dependências ${a.dependencies.sorted().joinToString().ifEmpty { "nenhuma" }}, motores ${a.runtimes.sorted().joinToString().ifEmpty { "nenhum" }}"
        }
        return container.limitations.dossier(r.id, errors, listOf(known) + sdk)
    }
}
