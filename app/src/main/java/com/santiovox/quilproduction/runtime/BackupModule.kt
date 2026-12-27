package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

/**
 * `Quil.backup`: exporta e restaura os arquivos privados e os bancos SQLite DESTE app, num zip (cifrado com senha, se
 * informada). Não inclui o cofre de segredos nem chaves do Keystore (não são exportáveis), nem localStorage/IndexedDB.
 */
object BackupModule {
    private val LIMITS = ArchiveLimits(maxBytes = 4L shl 30, maxEntries = 100_000)

    private fun workDir(ctx: BridgeContext) = File(ctx.services.context.cacheDir, "backup/${ctx.app.id}-${UUID.randomUUID()}").apply { mkdirs() }

    private fun closedDatabases(ctx: BridgeContext) {
        if (ctx.streams.countPrefix("db") > 0) throw BridgeException("close_databases_first", "Feche os bancos abertos (db.close()) antes do backup ou da restauração")
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["backup.export"] = BridgeMethod { ctx, p ->
            closedDatabases(ctx)
            val password = p.optString("password", "")
            if (password.isNotEmpty() && password.length < 8) throw BridgeException("bad_args", "Senha com pelo menos 8 caracteres")
            val publicName = p.optString("downloadName", "")
            val target = if (publicName.isEmpty()) {
                FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", p.optString("path", "")))
            } else {
                NetAccess.need(ctx, QuilPermission.STORAGE_FILES)
                null
            }
            withContext(Dispatchers.IO) {
                val work = workDir(ctx)
                try {
                    val data = ctx.services.repo.dataDir(ctx.app.id)
                    val db = ctx.services.repo.dbDir(ctx.app.id)
                    val stage = File(work, "stage").apply { mkdirs() }
                    File(stage, "quil-backup.json").writeText(
                        JSONObject().put("format", 1).put("manifestId", ctx.app.manifestId).put("version", ctx.app.version)
                            .put("created", System.currentTimeMillis()).toString(),
                    )
                    val sources = mutableListOf(File(stage, "quil-backup.json"))
                    if (data.isDirectory) sources += data
                    if (db.isDirectory) sources += db
                    val zip = File(work, "backup.zip")
                    Archives.create(sources, zip, "zip", LIMITS) { isActive }
                    val finalFile = if (password.isNotEmpty()) {
                        File(work, "backup.qbk").also { out ->
                            zip.inputStream().use { i -> out.outputStream().buffered().use { o -> ChunkedAead.encrypt(i, o, password.toCharArray()) } }
                        }
                    } else zip
                    val size = finalFile.length()
                    val path = if (target != null) {
                        target.parentFile?.mkdirs()
                        finalFile.copyTo(target, overwrite = true)
                        p.optString("path")
                    } else {
                        LegacyStorage.ensure(ctx)
                        val w = ctx.files.openDownload(publicName, "application/octet-stream")
                        try {
                            finalFile.inputStream().use { i -> val buf = ByteArray(256 * 1024); while (true) { val n = i.read(buf); if (n < 0) break; ctx.files.write(w.handle, buf.copyOf(n)) } }
                            ctx.files.finish(w.handle, abort = false) ?: publicName
                        } catch (e: Exception) {
                            runCatching { ctx.files.finish(w.handle, abort = true) }
                            throw e
                        }
                    }
                    ctx.audit("backup", "export ${if (password.isNotEmpty()) "cifrado" else "sem senha"} ($size bytes)")
                    JSONObject().put("path", path).put("bytes", size).put("encrypted", password.isNotEmpty())
                } finally {
                    work.wipe()
                }
            }
        }

        // path (privado) ou handle de um arquivo escolhido (Quil.files.pick → salve em fs primeiro).
        m["backup.import"] = BridgeMethod { ctx, p ->
            closedDatabases(ctx)
            val source = FsModule.resolve(ctx, JSONObject().put("scope", p.optString("scope", "private")).put("path", p.optString("path", "")))
            val password = p.optString("password", "")
            val replace = p.optBoolean("replace", true)
            withContext(Dispatchers.IO) {
                if (!source.isFile) throw BridgeException("not_found", "Backup não encontrado")
                val work = workDir(ctx)
                try {
                    // copia antes: o próprio arquivo de backup pode estar dentro da pasta que será substituída
                    val copy = File(work, "in.bin").also { source.copyTo(it) }
                    val head = ByteArray(4).also { b -> copy.inputStream().use { it.read(b) } }
                    val zip = if (ChunkedAead.isEncrypted(head)) {
                        if (password.isEmpty()) throw BridgeException("password_required", "Este backup é cifrado: informe a senha")
                        File(work, "dec.zip").also { out -> copy.inputStream().buffered().use { i -> out.outputStream().use { o -> ChunkedAead.decrypt(i, o, password.toCharArray()) } } }
                    } else copy
                    // arquivo truncado/corrompido ou que não é zip: recusa com código próprio (antes caía em "internal")
                    val meta = try {
                        ZipFile(zip).use { z ->
                            val e = z.getEntry("quil-backup.json") ?: throw BridgeException("bad_backup", "Não é um backup do Quil")
                            JSONObject(z.getInputStream(e).readBytes().toString(Charsets.UTF_8))
                        }
                    } catch (e: java.util.zip.ZipException) {
                        throw BridgeException("bad_backup", "Arquivo corrompido ou não é um backup do Quil (nada foi alterado)")
                    } catch (e: org.json.JSONException) {
                        throw BridgeException("bad_backup", "Descrição do backup ilegível (nada foi alterado)")
                    }
                    if (meta.optString("manifestId") != ctx.app.manifestId && !p.optBoolean("allowOtherApp", false)) {
                        throw BridgeException("other_app", "Este backup é de \"${meta.optString("manifestId")}\"; use allowOtherApp para importar mesmo assim")
                    }
                    val out = File(work, "out")
                    Archives.extract(zip, out, true, LIMITS) { isActive }
                    // Falta de espaço ou erro no meio não apagam os dados atuais (ver SafeRestore).
                    val restored = try {
                        SafeRestore.apply(
                            listOf(
                                File(out, "data") to ctx.services.repo.dataDir(ctx.app.id),
                                File(out, "db") to ctx.services.repo.dbDir(ctx.app.id),
                            ),
                            replace,
                        )
                    } catch (e: java.io.IOException) {
                        throw BridgeException("io_error", "A restauração falhou e os dados anteriores foram mantidos: ${e.message?.take(120)}")
                    }
                    ctx.audit("backup", "import ($restored arquivos)")
                    JSONObject().put("files", restored).put("from", meta.optString("manifestId")).put("created", meta.optLong("created"))
                } finally {
                    work.wipe()
                }
            }
        }
    }
}
