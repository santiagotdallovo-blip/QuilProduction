package com.santiovox.quilproduction.manifest

import android.content.Context
import android.net.Uri
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.ImportStager
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.copyTree
import com.santiovox.quilproduction.runtime.files

/**
 * V5 M-21: aplica a mudança de manifesto que o inventário PROPÔS ([ManifestChange]), pelo caminho normal de atualização:
 *  - o `id` do app e todos os dados ficam (a atualização herda a pasta do app; as permissões concedidas são repassadas);
 *  - o Quil guarda ANTES a versão atual (código e dados, [com.santiovox.quilproduction.data.VersionStore]): voltar é restaurar essa cópia;
 *  - se a instalação falhar, o Quil já desfaz sozinho (pasta antiga de volta, cópia descartada).
 * Só altera o texto do campo `minQuil`: o resto do arquivo fica byte a byte igual. Pacote assinado é recusado (qualquer byte muda o hash).
 */
object SdkMigration {
    class MigrationException(val code: String, message: String) : Exception(message)

    private val SCRIPT = Regex("""(?is)(<script\b[^>]*\bquil\+json[^>]*>)(.*?)(</script)""")
    private val MIN_QUIL = Regex(""""minQuil"\s*:\s*"[^"]*"""")

    /** Troca (ou põe) `minQuil` no texto do manifesto sem reformatá-lo. null = não há onde. */
    internal fun patchMinQuil(manifestText: String, to: String): String? {
        require(Regex("\\d{1,3}(\\.\\d{1,4}){0,2}").matches(to)) { "versão inválida: $to" }
        val value = "\"minQuil\": \"$to\""
        if (MIN_QUIL.containsMatchIn(manifestText)) return MIN_QUIL.replaceFirst(manifestText, java.util.regex.Matcher.quoteReplacement(value))
        val brace = manifestText.indexOf('{')
        if (brace < 0) return null
        val rest = manifestText.substring(brace + 1)
        return manifestText.substring(0, brace + 1) + value + (if (rest.trimStart().startsWith("}")) "" else ", ") + rest
    }

    internal fun patchHtml(html: String, to: String): String? {
        val m = SCRIPT.find(html) ?: return null
        val patched = patchMinQuil(m.groupValues[2], to) ?: return null
        return html.substring(0, m.groups[2]!!.range.first) + patched + html.substring(m.groups[2]!!.range.last + 1)
    }

    private fun zipDir(dir: File, out: File) {
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            dir.files().forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(dir).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    /** Devolve o app atualizado. Lança [MigrationException] (nada foi mexido) ou a falha da instalação (o Quil já desfez). */
    suspend fun applyMinQuil(context: Context, repo: AppRepository, stager: ImportStager, appId: String, to: String): AppEntity {
        val app = repo.get(appId) ?: throw MigrationException("app_not_found", "O app não existe mais.")
        if (app.signer.isNotEmpty()) throw MigrationException("signed", "O pacote é assinado: mudar o manifesto invalidaria a assinatura. Peça ao autor uma versão nova.")
        val www = repo.wwwDir(appId)
        val staged = if (app.isBundle) {
            val qj = File(www, "quil.json")
            val patchedJson = qj.takeIf { it.isFile }?.let { patchMinQuil(it.readText(Charsets.UTF_8), to) }
            val entry = File(www, app.entry)
            val patchedEntry = if (patchedJson == null && entry.isFile) patchHtml(entry.readText(Charsets.UTF_8), to) else null
            if (patchedJson == null && patchedEntry == null) throw MigrationException("no_manifest", "O pacote não tem quil.json nem bloco quil+json para editar.")
            val work = File(context.externalCacheDir ?: throw MigrationException("no_storage", "Sem pasta temporária para montar o pacote."), "sdk-migracao-${UUID.randomUUID()}").also { it.mkdirs() }
            try {
                val copy = File(work, "pacote").also { www.copyTree(it) }
                if (patchedJson != null) File(copy, "quil.json").writeText(patchedJson, Charsets.UTF_8)
                else File(copy, app.entry).writeText(patchedEntry!!, Charsets.UTF_8)
                val zip = File(work, "app.quil").also { zipDir(copy, it) }
                stager.stageUri(Uri.fromFile(zip))
            } finally { work.wipe() }
        } else {
            val file = File(www, "index.html")
            val patched = file.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.let { patchHtml(it, to) }
                ?: throw MigrationException("no_manifest", "O app não tem bloco quil+json para editar.")
            stager.stageText(patched, pageOnly = true)
        }
        if (staged.request.manifestId != app.manifestId) {
            stager.discard(staged)
            throw MigrationException("identity_changed", "A mudança alteraria a identidade do app; nada foi feito.")
        }
        return try {
            repo.install(staged.request, InstallMode.Update(appId), app.grantedPermissions)
        } catch (t: Throwable) {
            stager.discard(staged)
            throw t
        }
    }
}
