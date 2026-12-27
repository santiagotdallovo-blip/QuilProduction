package com.santiovox.quilproduction.data

import android.content.Context
import com.santiovox.quilproduction.limitations.LimitationsScan
import com.santiovox.quilproduction.limitations.LimitationsStore
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.VirtualHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.SecureRandom
import com.santiovox.quilproduction.runtime.wipe
import com.santiovox.quilproduction.runtime.copyTree

sealed interface InstallMode {
    /** App novo (id interno novo, dados novos). */
    data object New : InstallMode

    /** Atualiza o app existente [appId]: o novo código herda os dados dele. */
    data class Update(val appId: String) : InstallMode
}

/** Dados já validados de um arquivo em quarentena, prontos para instalar. */
/** Um pedido igual, com outro nome na tela (cópia de um projeto que mudou nos dois aparelhos). */
fun InstallRequest.withName(name: String) = InstallRequest(stagedFile, manifestId, name, version, description, hasManifest, iconPng, declaredPermissions, sha256, sizeBytes, utf8, stagedDir, entry, fileCount, signer, developer, runtimes, dependencies, limitations, declaredCreatedAt, declaredDisplay, declaredZoom, legacy, threads, integration)

class InstallRequest(
    val stagedFile: File,
    val manifestId: String,
    val name: String,
    val version: String,
    val description: String,
    val hasManifest: Boolean,
    val iconPng: ByteArray?,
    val declaredPermissions: List<String>,
    val sha256: String,
    val sizeBytes: Long,
    val utf8: Boolean,
    /** Pacote (.quil/.zip): pasta JÁ EXTRAÍDA e validada, que vira www/ do app. null = arquivo único (stagedFile). */
    val stagedDir: File? = null,
    /** Arquivo HTML de entrada dentro de www/. */
    val entry: String = "index.html",
    val fileCount: Int = 1,
    val signer: String = "",
    val developer: String = "",
    val runtimes: Set<String> = emptySet(),
    val dependencies: Set<String> = emptySet(),
    /** Relatório de limitações percebidas pelas IAs, lido na quarentena como dado inerte (V5 item 16). */
    val limitations: LimitationsScan = LimitationsScan.Absent,
    /** Criação declarada pelo autor (ms UTC); 0 = não declarada. Atualização sem declaração mantém a que já existia. */
    val declaredCreatedAt: Long = 0,
    /** `display` e `zoom` do manifesto desta versão (vazio = não declarado). */
    val declaredDisplay: String = "",
    val declaredZoom: String = "",
    val legacy: Boolean = false,
    val threads: Boolean = false,
    /** [com.santiovox.quilproduction.manifest.AppIntegration] em JSON. */
    val integration: String = "",
)

class AppRepository(context: Context, private val dao: AppDao, private val limitationsStore: LimitationsStore? = null, private val library: LibraryStore? = null) {
    private val root = File(context.filesDir, "apps")
    private val random = SecureRandom()

    /** Versões anteriores de cada app (guardadas a cada atualização). */
    internal val appContext: Context = context.applicationContext
    val versions = VersionStore(this)

    /** Troca a versão instalada por uma guardada (usado pelo [VersionStore]). */
    internal suspend fun replaceEntity(before: AppEntity, after: AppEntity) {
        writeOver(before, after)
    }

    /** Chamado quando um app perde uma permissão (por decisão do usuário ou por atualização), aberto ou não. */
    @Volatile
    var onPermissionRevoked: (appId: String, permission: QuilPermission) -> Unit = { _, _ -> }

    /**
     * Quem responde "esta permissão vale?" ([AppRegistry]) fica sabendo da mudança ANTES de quem a fez seguir. Sem isto, por alguns milésimos o app
     * ainda usava a permissão retirada: o Quil apagava o widget dele e ele gravava outro logo em seguida, que ficava.
     */
    @Volatile
    var onChanged: suspend (AppEntity) -> Unit = {}
    private suspend fun publish(app: AppEntity) = withContext(NonCancellable) { onChanged(app) }

    /** Uma decisão de cada vez, na ordem em que foram tomadas: cada uma grava as listas inteiras, e duas juntas se desfaziam. */
    private val deciding = Mutex()

    /** Troca o registro inteiro. O que o usuário negou DEPOIS de [before] ter sido lido (enquanto os arquivos eram copiados) continua negado. */
    private suspend fun writeOver(before: AppEntity, after: AppEntity): AppEntity = deciding.withLock {
        val late = dao.get(before.id)?.deniedPermissions.orEmpty() - before.deniedPermissions
        val row = if (late.isEmpty()) after else after.copy(grantedPermissions = after.grantedPermissions - late, deniedPermissions = after.deniedPermissions + late)
        dao.update(row)
        publish(row)
        notifyRevocations(before, row)
        row
    }

    private fun notifyRevocations(before: AppEntity, after: AppEntity) {
        QuilPermission.entries.forEach { p ->
            if (com.santiovox.quilproduction.runtime.isRevocation(before.stateOf(p), after.stateOf(p))) onPermissionRevoked(before.id, p)
        }
    }

    fun appDir(id: String): File {
        require(VirtualHost.isValidId(id)) { "id de app inválido" }
        return File(root, id)
    }

    /** Pasta servida em `https://<id>.invalid/`. Fica separada do ícone e de outros metadados. */
    fun wwwDir(id: String): File = File(appDir(id), "www")
    fun iconFile(id: String): File = File(appDir(id), "icon.png")

    /** Armazenamento privado do app (Quil.fs, scope "private"); também servido em /_quil/data/. */
    fun dataDir(id: String): File = File(appDir(id), "data")

    /** Bancos SQLite do app (Quil.sql). */
    fun dbDir(id: String): File = File(appDir(id), "db")

    fun observeAll(): Flow<List<AppEntity>> = dao.observeAll()
    fun observe(id: String): Flow<AppEntity?> = dao.observe(id)
    suspend fun get(id: String): AppEntity? = dao.get(id)
    suspend fun findByManifestId(manifestId: String): AppEntity? = dao.findByManifestId(manifestId)

    suspend fun markOpened(id: String) = dao.touch(id, System.currentTimeMillis())

    fun thumbFile(id: String): File = File(appDir(id), "thumb.jpg")

    suspend fun cycleTileSize(id: String) {
        val app = dao.get(id) ?: return
        dao.setTileSize(id, app.tile.next().value)
    }

    /** Grava a prévia (JPEG) do app e avisa a grade. */
    suspend fun saveThumb(id: String, jpeg: ByteArray) = withContext(Dispatchers.IO) {
        if (dao.get(id) == null) return@withContext // app removido enquanto a captura terminava
        val tmp = File(appDir(id), "thumb.tmp")
        tmp.writeBytes(jpeg)
        if (!tmp.renameTo(thumbFile(id))) { tmp.copyTo(thumbFile(id), overwrite = true); tmp.delete() }
        dao.setThumbAt(id, System.currentTimeMillis())
    }

    /** Define a decisão permanente sobre uma permissão: permitir, negar ou voltar a perguntar quando o app usar. */
    suspend fun setPermissionState(id: String, permission: QuilPermission, state: PermState) = deciding.withLock {
        val app = dao.get(id) ?: return@withLock
        val granted = app.grantedPermissions - permission.id
        val denied = app.deniedPermissions - permission.id
        when (state) {
            PermState.ALLOW -> dao.setPermissionLists(id, granted + permission.id, denied)
            PermState.DENY -> dao.setPermissionLists(id, granted, denied + permission.id)
            PermState.ASK -> dao.setPermissionLists(id, granted, denied)
        }
        dao.get(id)?.let { publish(it); notifyRevocations(app, it) }
    }

    /** [keepVersion] falso: não guarda a versão anterior no histórico (a troca continua desfazendo sozinha se falhar). Só para jogos, de vários GB. */
    suspend fun install(request: InstallRequest, mode: InstallMode, grants: Set<String>, keepVersion: Boolean = true): AppEntity =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            // O relatório de limitações só entra no índice se o arquivo aprovado ainda é o mesmo (hash conferido ANTES da ingestão).
            if (request.limitations is LimitationsScan.Found && request.stagedDir == null) {
                check(sha256Of(request.stagedFile) == request.sha256) { "O arquivo mudou depois da aprovação (o hash não confere). Importe de novo." }
            }
            val existing = (mode as? InstallMode.Update)?.let {
                dao.get(it.appId) ?: error("O app que seria atualizado não existe mais.")
            }
            val id = existing?.id ?: newUniqueId()
            // Antes de trocar o código, guarda a versão atual (código e dados) para poder voltar.
            // Sem rotação: se a atualização falhar, a cópia é descartada e o histórico fica exatamente como estava.
            val snapshot = if (existing != null && keepVersion) runCatching { versions.snapshot(existing, rotate = false) }.getOrNull() else null
            val dir = appDir(id)
            val createdDir = !dir.exists()
            val www = wwwDir(id)
            val backup = File(dir, "www.old")
            val fresh = File(dir, "www.new")
            var swapped = false
            // o ícone também faz parte da troca: se ela falhar, volta o que estava
            val iconBefore: ByteArray? = runCatching { iconFile(id).takeIf { it.isFile }?.readBytes() }.getOrNull()
            try {
                if (request.stagedDir != null) {
                    // Pacote: troca a pasta www inteira de uma vez (a antiga fica de reserva até tudo dar certo).
                    backup.wipe()
                    dir.mkdirs()
                    if (existing != null) writeSwapJournal(dir, request.sha256, now, snapshot?.id)
                    if (www.exists()) check(www.renameTo(backup)) { "Não foi possível substituir os arquivos do app." }
                    swapped = true
                    if (!request.stagedDir.renameTo(www)) {
                        request.stagedDir.copyTree(www)
                        request.stagedDir.wipe()
                    }
                } else {
                    // Arquivo único: o novo é montado ao lado e trocado de uma vez, e a pasta antiga fica de reserva até tudo dar certo
                    // (igual ao pacote). Antes ele era sobrescrito no lugar: se algo falhasse depois, o app ficava com o código novo e o
                    // registro antigo (versão, hash e permissões que não são os do arquivo). Se o app era um pacote, nada antigo sobra.
                    fresh.wipe()
                    check(fresh.mkdirs()) { "Não foi possível criar a pasta do app." }
                    request.stagedFile.copyTo(File(fresh, "index.html"), overwrite = true)
                    backup.wipe()
                    dir.mkdirs()
                    if (existing != null) writeSwapJournal(dir, request.sha256, now, snapshot?.id)
                    if (www.exists()) check(www.renameTo(backup)) { "Não foi possível substituir os arquivos do app." }
                    swapped = true
                    check(fresh.renameTo(www)) { "Não foi possível instalar os arquivos do app." }
                }
                val hasIcon = request.iconPng != null
                if (hasIcon) iconFile(id).writeBytes(request.iconPng!!) else iconFile(id).delete()

                val declared = request.declaredPermissions.toSet()
                // Só concede o que foi declarado e o Quil conhece. O resto fica "perguntar ao usar".
                val granted = QuilPermission.grantable(grants).intersect(declared)
                // Numa atualização, o que o usuário negou para sempre continua negado, a menos que agora o tenha permitido.
                val denied = (existing?.deniedPermissions ?: emptySet()) - granted
                val entity = AppEntity(
                    id = id,
                    manifestId = request.manifestId,
                    name = request.name,
                    version = request.version,
                    description = request.description,
                    hasManifest = request.hasManifest,
                    hasIcon = hasIcon,
                    declaredPermissions = declared,
                    grantedPermissions = granted,
                    deniedPermissions = denied,
                    sha256 = request.sha256,
                    sizeBytes = request.sizeBytes,
                    utf8 = request.utf8,
                    installedAt = existing?.installedAt ?: now,
                    updatedAt = now,
                    lastOpenedAt = existing?.lastOpenedAt,
                    // Atualização preserva o lugar e o tamanho na grade; app novo entra na frente.
                    tileSize = existing?.tileSize ?: 0,
                    sortOrder = existing?.sortOrder ?: (dao.minOrder() - 1),
                    thumbAt = existing?.thumbAt ?: 0,
                    kind = if (request.stagedDir != null) 1 else 0,
                    entry = request.entry,
                    signer = request.signer,
                    developer = request.developer,
                    runtimes = request.runtimes,
                    dependencies = request.dependencies,
                    // a nova declaração vale; sem ela, fica a que o app já tinha (a criação do app não "desaparece" numa atualização)
                    declaredCreatedAt = request.declaredCreatedAt.takeIf { it > AppDates.UNKNOWN } ?: existing?.declaredCreatedAt ?: AppDates.UNKNOWN,
                    // a janela de cada versão é a que o manifesto DELA declara: uma versão sem `display` volta ao padrão
                    declaredDisplay = request.declaredDisplay,
                    declaredZoom = request.declaredZoom,
                    legacy = request.legacy,
                    threads = request.threads,
                    integration = request.integration,
                )
                // O índice de limitações entra na mesma transação lógica da instalação: se o banco do app falhar depois, desfaz.
                val ingest = (request.limitations as? LimitationsScan.Found)?.let { found ->
                    limitationsStore?.ingest(id, request.name, request.version, request.sha256, com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION, found.report)
                }
                val saved = try {
                    if (existing == null) { dao.insert(entity); publish(entity); entity } else writeOver(existing, entity)
                } catch (t: Throwable) {
                    if (ingest != null && !ingest.duplicate) runCatching { limitationsStore?.undo(ingest.reportId) }
                    throw t
                }
                backup.wipe()
                File(dir, SWAP_JOURNAL).delete()
                if (snapshot != null) runCatching { versions.trim(id) }
                saved
            } catch (t: Throwable) {
                if (snapshot != null) runCatching { versions.delete(id, snapshot.id) }
                fresh.wipe()
                if (!createdDir) runCatching { if (iconBefore != null) iconFile(id).writeBytes(iconBefore) else iconFile(id).delete() }
                if (createdDir) dir.wipe()
                else if (swapped && backup.exists()) {
                    // Falhou no meio de uma atualização: volta a pasta antiga.
                    www.wipe()
                    backup.renameTo(www)
                }
                if (!createdDir) File(dir, SWAP_JOURNAL).delete()
                throw t
            }
        }

    private fun writeSwapJournal(dir: File, target: String, at: Long, snapshot: String?) {
        val tmp = File(dir, "$SWAP_JOURNAL.tmp")
        tmp.writeText(org.json.JSONObject().put("target", target).put("at", at).put("snapshot", snapshot ?: "").toString(), Charsets.UTF_8)
        check(tmp.renameTo(File(dir, SWAP_JOURNAL))) { "Não foi possível registrar a troca dos arquivos do app." }
    }

    /**
     * Uma atualização interrompida no meio (processo morto, bateria) deixa o diário `troca.json`. Ao iniciar o Quil: se o banco
     * já registra a versão nova (hash igual ao do diário), a troca terminou e só falta limpar; senão, volta a pasta antiga e
     * descarta a cópia de versão que a atualização tinha feito. Devolve "id: confirmada|desfeita" de cada app tratado.
     */
    suspend fun recoverInterruptedSwaps(): List<String> = withContext(Dispatchers.IO) {
        val out = ArrayList<String>()
        root.listFiles()?.filter { File(it, SWAP_JOURNAL).isFile && VirtualHost.isValidId(it.name) }?.forEach { dir ->
            val id = dir.name
            val journal = runCatching { org.json.JSONObject(File(dir, SWAP_JOURNAL).readText(Charsets.UTF_8)) }.getOrNull()
            val entity = dao.get(id)
            val www = File(dir, "www")
            val backup = File(dir, "www.old")
            val committed = journal != null && entity != null && entity.sha256 == journal.optString("target") && entity.updatedAt >= journal.optLong("at") && www.isDirectory
            if (committed || !backup.exists()) {
                backup.wipe()
                out += "$id: confirmada"
            } else {
                www.wipe()
                check(backup.renameTo(www)) { "Não foi possível voltar os arquivos de $id." }
                journal?.optString("snapshot")?.takeIf { it.isNotEmpty() }?.let { runCatching { versions.delete(id, it) } }
                out += "$id: desfeita"
            }
            File(dir, "www.new").wipe()
            File(dir, SWAP_JOURNAL).delete()
        }
        out
    }

    private fun sha256Of(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Remove registro e arquivos. Os dados web (localStorage etc.) são limpos por [WebDataCleaner]. */
    // sem cancelamento: a tela que pediu fecha assim que o app some da lista, e a pasta ficaria para trás
    suspend fun remove(id: String) = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
        val app = dao.get(id)
        dao.delete(id)
        app?.let { publish(it) }
        library?.forgetApp(id)
        appDir(id).wipe()
    }

    private suspend fun newUniqueId(): String {
        val alphabet = "abcdefghijklmnopqrstuvwxyz234567"
        while (true) {
            val sb = StringBuilder(16)
            sb.append(alphabet[random.nextInt(26)]) // primeiro caractere sempre letra
            repeat(15) { sb.append(alphabet[random.nextInt(alphabet.length)]) }
            val id = sb.toString()
            if (dao.get(id) == null && !appDir(id).exists()) return id
        }
    }

    companion object {
        /** Diário da troca de arquivos numa atualização (ver [recoverInterruptedSwaps]). */
        const val SWAP_JOURNAL = "troca.json"
    }
}
