package com.santiovox.quilproduction.importer

import android.content.Context
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.data.VersionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.files

/**
 * Aplica um `.quilpatch` ([QuilPatchFormat]) pelo MESMO caminho da atualização: o resultado passa pelas conferências da
 * importação (manifesto, assinatura, dependências, compatibilidade) e pela troca transacional do [AppRepository] (cópia do
 * código e dos dados antes, diário de troca, volta automática se falhar). O Desfazer restaura essa cópia, código E dados.
 */
class PatchInstaller(private val context: Context, private val repo: AppRepository, private val stager: ImportStager) {

    class Result(
        val app: AppEntity,
        /** Cópia de versão feita antes da troca: o que o Desfazer restaura. */
        val undoVersion: String?,
        /** O Desfazer volta também os dados: só quando o patch migra dados (senão o que foi gravado depois se perderia). */
        val undoHasData: Boolean,
        /** Permissões novas que o resultado declara e que NÃO foram concedidas (ficam "perguntar ao usar"). */
        val newPermissions: Set<String>,
        val changes: List<QuilPatchFormat.Change>,
    )

    suspend fun preview(appId: String, patchFile: File): QuilPatchFormat.Plan = withContext(Dispatchers.IO) {
        val app = repo.get(appId) ?: throw QuilPatchFormat.PatchException("app_gone", "O app não existe mais.")
        QuilPatchFormat.plan(QuilPatchFormat.read(patchFile), app.manifestId, app.version, repo.wwwDir(appId))
    }

    suspend fun apply(appId: String, patchFile: File): Result = withContext(Dispatchers.IO) {
        val app = repo.get(appId) ?: throw QuilPatchFormat.PatchException("app_gone", "O app não existe mais.")
        val www = repo.wwwDir(appId)
        val plan = QuilPatchFormat.plan(QuilPatchFormat.read(patchFile), app.manifestId, app.version, www)
        if (!plan.ok) throw QuilPatchFormat.PatchException("base_mismatch", plan.problems.joinToString("\n"))
        if (plan.patch.dataMigration) {
            val data = size(repo.dataDir(appId)) + size(repo.dbDir(appId))
            if (data > VersionStore.MAX_DATA_BYTES) {
                throw QuilPatchFormat.PatchException("data_too_large", "O patch migra os dados, mas eles (${data / 1048576} MB) passam do que a cópia de segurança guarda: o Desfazer não poderia voltá-los. Faça um backup antes e aplique o patch como atualização normal.")
            }
        }
        val work = File(context.cacheDir, "quilpatch-" + UUID.randomUUID())
        try {
            val out = File(work, "www")
            QuilPatchFormat.materialize(plan, www, out)
            val staged = if (app.isBundle) {
                val zip = File(work, "resultado.quil")
                zipDir(out, zip)
                stager.stageOwnFile(zip, "${app.name}.quil")
            } else {
                val html = File(out, "index.html")
                if (!html.isFile || out.listFiles()?.size != 1) throw QuilPatchFormat.PatchException("invalid", "Um app de arquivo único só pode ter o index.html; o patch criaria outros arquivos.")
                stager.stageOwnFile(html, "${app.name}.html")
            }
            try {
                val r = staged.request
                if (r.manifestId != app.manifestId) throw QuilPatchFormat.PatchException("base_mismatch", "O resultado mudou o id do manifesto para «${r.manifestId}».")
                if (r.version != plan.patch.toVersion) throw QuilPatchFormat.PatchException("version_mismatch", "O patch promete a versão ${plan.patch.toVersion}, mas o manifesto do resultado diz ${r.version}.")
                // um app assinado não vira "sem assinatura" (nem de outra chave) por um patch: o autor publica uma versão assinada
                if (staged.signerChanged) throw QuilPatchFormat.PatchException("signed", "«${app.name}» é assinado por ${app.signer.take(16)}…; o resultado do patch não tem essa assinatura. Peça ao autor uma versão assinada.")
                if (staged.blockers.isNotEmpty()) throw QuilPatchFormat.PatchException("incompatible", staged.blockers.joinToString("\n"))
                val before = repo.versions.list(appId).map { it.id }.toSet()
                // mantém só o que já estava concedido; o que for novo fica "perguntar ao usar"
                val updated = repo.install(r, InstallMode.Update(appId), app.grantedPermissions)
                val snap = repo.versions.list(appId).firstOrNull { it.id !in before }
                if (plan.patch.dataMigration && snap?.hasData != true) {
                    // a cópia não levou os dados (falta de espaço): sem Desfazer completo não se migra
                    snap?.let { repo.versions.restore(appId, it.id, withData = false) }
                    throw QuilPatchFormat.PatchException("no_data_snapshot", "Não houve espaço para guardar os dados antes da migração; o patch foi desfeito.")
                }
                val undoData = plan.patch.dataMigration && snap?.hasData == true
                if (snap != null) remember(appId, snap.id, updated.version, undoData)
                Result(updated, snap?.id, undoData, r.declaredPermissions.toSet() - app.declaredPermissions, plan.changes)
            } finally {
                stager.discard(staged)
            }
        } finally {
            work.wipe()
        }
    }

    /**
     * Volta o app para a cópia feita antes do patch. [withData] só quando o patch migrou os dados: aí os dados voltam ao
     * que eram antes (o gravado depois do patch se perde, e a tela avisa); sem migração os dados atuais continuam.
     */
    suspend fun undo(appId: String, undoVersion: String, withData: Boolean) {
        val hasData = withData && repo.versions.list(appId).firstOrNull { it.id == undoVersion }?.hasData == true
        repo.versions.restore(appId, undoVersion, withData = hasData)
        prefs.edit().remove(appId).commit()
    }

    /** O último patch aplicado a este app, enquanto ele continuar na versão do patch e a cópia de antes existir. */
    class PendingUndo(val undoVersion: String, val patchedVersion: String, /** o Desfazer volta os dados (patch com migração) */ val hasData: Boolean)

    suspend fun pendingUndo(appId: String): PendingUndo? = withContext(Dispatchers.IO) {
        val parts = prefs.getString(appId, null)?.split('|')?.takeIf { it.size == 3 } ?: return@withContext null
        val p = PendingUndo(parts[0], parts[1], parts[2] == "1")
        val app = repo.get(appId)
        if (app?.version != p.patchedVersion || repo.versions.list(appId).none { it.id == p.undoVersion }) {
            prefs.edit().remove(appId).commit()
            null
        } else p
    }

    private val prefs get() = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun remember(appId: String, undoVersion: String, patchedVersion: String, hasData: Boolean) {
        prefs.edit().putString(appId, "$undoVersion|$patchedVersion|${if (hasData) 1 else 0}").commit()
    }

    companion object {
        const val PREFS = "quilpatch"
    }

    private fun zipDir(dir: File, zip: File) {
        ZipOutputStream(zip.outputStream().buffered()).use { z ->
            dir.files().forEach { f ->
                z.putNextEntry(ZipEntry(f.relativeTo(dir).invariantSeparatorsPath))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
    }

    private fun size(f: File): Long = if (!f.exists()) 0 else f.files().sumOf { it.length() }
}
