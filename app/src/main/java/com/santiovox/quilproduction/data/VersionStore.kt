package com.santiovox.quilproduction.data

import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.SafeRestore
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.WebData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.copyTree
import com.santiovox.quilproduction.runtime.files

/** Uma versão guardada de um app. [hasWeb]: também o que o navegador guardava para ele (localStorage, IndexedDB, arquivos). */
class AppVersion(val id: String, val name: String, val version: String, val savedAt: Long, val bytes: Long, val hasData: Boolean, val hasWeb: Boolean = false)

/**
 * Versões anteriores: a cada atualização o código atual (e os dados, se couberem em [MAX_DATA_BYTES]) é copiado para
 * `apps/<id>/versions/<momento>/`. Ficam as [KEEP] mais recentes. Restaurar guarda antes a versão atual, então a troca
 * pode ser desfeita.
 */
class VersionStore(private val repo: AppRepository, private val now: () -> Long = System::currentTimeMillis) {
    private fun root(appId: String) = File(repo.appDir(appId), "versions")

    suspend fun list(appId: String): List<AppVersion> = withContext(Dispatchers.IO) {
        root(appId).listFiles()?.mapNotNull { dir ->
            val meta = File(dir, META)
            runCatching {
                val o = JSONObject(meta.readText(Charsets.UTF_8))
                AppVersion(dir.name, o.getString("name"), o.getString("version"), o.getLong("savedAt"), o.getLong("bytes"), o.optBoolean("hasData"), o.optBoolean("hasWeb"))
            }.getOrNull()
        }?.sortedByDescending { it.savedAt }.orEmpty()
    }

    /**
     * Guarda o código (e os dados) atuais. Com [rotate] falso, NÃO apaga as versões mais antigas: quem chama decide depois, com
     * [trim] se a troca deu certo ou [delete] da cópia se falhou. Assim uma atualização que falha não gasta o histórico.
     */
    suspend fun snapshot(app: AppEntity, rotate: Boolean = true): AppVersion? = withContext(Dispatchers.IO) {
        val www = repo.wwwDir(app.id)
        if (!www.isDirectory) return@withContext null
        val code = size(www)
        val data = size(repo.dataDir(app.id)) + size(repo.dbDir(app.id))
        val free = repo.appDir(app.id).freeBytes
        if (code + MARGIN > free) return@withContext null // sem espaço nem para o código: não guarda
        val includeData = data <= MAX_DATA_BYTES && code + data + MARGIN <= free
        val at = now()
        var dir = File(root(app.id), at.toString())
        var n = 1
        while (dir.exists()) dir = File(root(app.id), "$at-${n++}")
        root(app.id).listFiles()?.filter { it.name.endsWith(".tmp") }?.forEach { it.wipe() } // cópia que o Android interrompeu
        val tmp = File(dir.path + ".tmp")
        try { fill(app, www, tmp, dir, at, includeData, rotate) } catch (e: Throwable) { tmp.wipe(); throw e }
    }

    private suspend fun fill(app: AppEntity, www: File, tmp: File, dir: File, at: Long, includeData: Boolean, rotate: Boolean): AppVersion? {
        www.copyTree(File(tmp, "www"))
        repo.iconFile(app.id).takeIf { it.isFile }?.copyTo(File(tmp, "icon.png"))
        if (includeData) {
            // o app pode estar aberto e gravando
            repo.dataDir(app.id).takeIf { it.isDirectory }?.let { it.copyTree(File(tmp, "data")) }
            repo.dbDir(app.id).takeIf { it.isDirectory }?.let { LiveCopy.databases(repo.appContext, app.id, it, File(tmp, "db")) }
            File(tmp, SESSION).writeText(Continuity.sessionsOf(repo.appContext, app.id).toString(), Charsets.UTF_8)
        }
        // um app que nunca abriu não tem nada no navegador; se a cópia falhar, a versão fica sem essa parte e a tela diz
        val web = File(tmp, WEB)
        val hasWeb = includeData && app.lastOpenedAt != null && runCatching { WebData.export(repo.appContext, app.id, web); size(web) <= MAX_DATA_BYTES }.getOrDefault(false)
        if (!hasWeb) web.wipe()
        val bytes = size(tmp)
        File(tmp, META).writeText(meta(app).put("savedAt", at).put("bytes", bytes).put("hasData", includeData).put("hasWeb", hasWeb).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(dir)) { tmp.wipe(); return null }
        if (rotate) trimNow(app.id)
        return AppVersion(dir.name, app.name, app.version, at, bytes, includeData, hasWeb)
    }

    private suspend fun trimNow(appId: String) = list(appId).drop(KEEP).forEach { File(root(appId), it.id).wipe() }

    /** Descarta as versões além do limite [KEEP] (depois de uma troca que deu certo). */
    suspend fun trim(appId: String) = withContext(Dispatchers.IO) { trimNow(appId) }

    /** Volta o app para a versão [versionId]. [withData] também troca os arquivos e bancos pelos daquela época. */
    suspend fun restore(appId: String, versionId: String, withData: Boolean) = withContext(Dispatchers.IO) {
        require(ID.matches(versionId)) { "versão inválida" }
        val dir = File(root(appId), versionId)
        val meta = JSONObject(File(dir, META).readText(Charsets.UTF_8))
        val current = repo.get(appId) ?: error("App não existe mais.")
        if (withData && meta.optBoolean("hasData")) Continuity.quiesce(repo.appContext, appId) // não se troca um banco aberto: a cópia de antes sairia pela metade
        // Copia o que vai ser restaurado ANTES do novo instantâneo: a rotação não pode apagar a origem no meio.
        val staging = File(repo.appDir(appId), "restore-source")
        staging.wipe()
        dir.copyTree(staging)
        try {
            snapshot(current)
            val pairs = mutableListOf(File(staging, "www") to repo.wwwDir(appId))
            if (withData && meta.optBoolean("hasData")) {
                val data = File(staging, "data").apply { mkdirs() }
                val db = File(staging, "db").apply { mkdirs() }
                pairs += data to repo.dataDir(appId)
                pairs += db to repo.dbDir(appId)
                // a sessão e os dados do navegador trocam junto, pelo mesmo diário; uma versão da 4.12 tem uma sessão só e nada do navegador
                val saved = File(staging, SESSION).takeIf { it.isFile }?.let { JSONObject(it.readText(Charsets.UTF_8)) } ?: JSONObject()
                val change = if (saved.has("people")) saved else JSONObject().put("session", if (saved.has("state")) saved else JSONObject.NULL).put("people", JSONObject.NULL)
                val arrival = File(staging, "chegada")
                Continuity.prepareArrival(arrival, change.put("arrived", JSONObject.NULL).put("problem", JSONObject.NULL), File(staging, WEB).takeIf { meta.optBoolean("hasWeb") && it.isDirectory })
                pairs += arrival to Continuity.arrivalDir(repo, appId)
            }
            SafeRestore.apply(pairs, replace = true)
            val icon = File(staging, "icon.png")
            if (icon.isFile) icon.copyTo(repo.iconFile(appId), overwrite = true) else repo.iconFile(appId).delete()
            val declared = strings(meta.getJSONArray("declaredPermissions"))
            val restored = current.copy(
                name = meta.getString("name"),
                version = meta.getString("version"),
                description = meta.optString("description"),
                hasManifest = meta.optBoolean("hasManifest"),
                hasIcon = icon.isFile,
                declaredPermissions = declared,
                // Permissão só continua concedida se a versão restaurada a declarar; negadas continuam negadas.
                grantedPermissions = current.grantedPermissions.intersect(declared)
                    .filter { QuilPermission.fromId(it) != null }.toSet(),
                sha256 = meta.getString("sha256"),
                sizeBytes = meta.getLong("sizeBytes"),
                utf8 = meta.optBoolean("utf8", true),
                kind = meta.optInt("kind"),
                entry = meta.optString("entry", "index.html"),
                signer = meta.optString("signer"),
                developer = meta.optString("developer"),
                runtimes = strings(meta.optJSONArray("runtimes") ?: JSONArray()),
                dependencies = strings(meta.optJSONArray("dependencies") ?: JSONArray()),
                // mesma regra da atualização: a declaração da versão restaurada vale; sem ela, fica a que o app já tinha.
                // A primeira instalação NÃO muda (o app é o mesmo); a última atualização aplicada passa a ser agora.
                declaredCreatedAt = meta.optLong("declaredCreatedAt", 0).takeIf { it > AppDates.UNKNOWN } ?: current.declaredCreatedAt,
                declaredDisplay = meta.optString("declaredDisplay", ""),
                declaredZoom = meta.optString("declaredZoom", ""),
                legacy = meta.optBoolean("legacy", false),
                threads = meta.optBoolean("threads", false),
                integration = meta.optString("integration", ""),
                updatedAt = now(),
            )
            repo.replaceEntity(current, restored)
            Continuity.settle(repo.appContext, appId)
        } finally {
            staging.wipe()
        }
    }

    suspend fun delete(appId: String, versionId: String) = withContext(Dispatchers.IO) {
        require(ID.matches(versionId)) { "versão inválida" }
        File(root(appId), versionId).wipe()
    }

    private fun meta(a: AppEntity) = JSONObject()
        .put("name", a.name).put("version", a.version).put("description", a.description).put("hasManifest", a.hasManifest)
        .put("declaredPermissions", JSONArray(a.declaredPermissions.toList())).put("sha256", a.sha256).put("sizeBytes", a.sizeBytes)
        .put("utf8", a.utf8).put("kind", a.kind).put("entry", a.entry).put("signer", a.signer).put("developer", a.developer)
        .put("runtimes", JSONArray(a.runtimes.toList())).put("dependencies", JSONArray(a.dependencies.toList()))
        .put("declaredCreatedAt", a.declaredCreatedAt).put("declaredDisplay", a.declaredDisplay).put("declaredZoom", a.declaredZoom).put("legacy", a.legacy).put("threads", a.threads).put("integration", a.integration)

    private fun strings(a: JSONArray): Set<String> = (0 until a.length()).map { a.getString(it) }.toSet()

    private fun size(f: File): Long = if (!f.exists()) 0 else f.files().sumOf { it.length() }

    companion object {
        const val KEEP = 5
        const val MAX_DATA_BYTES = 512L * 1024 * 1024
        private const val MARGIN = 128L * 1024 * 1024
        private const val META = "meta.json"
        private const val SESSION = "sessao.json"
        private const val WEB = "web"
        private val ID = Regex("\\d{1,20}(-\\d{1,3})?")
    }
}
