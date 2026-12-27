package com.santiovox.quilproduction.runtime

import android.os.Build
import android.os.Environment
import com.santiovox.quilproduction.data.freeBytes
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Sistema de arquivos para os apps, em dois escopos:
 *
 *  - "private" (padrão): a pasta PRÓPRIA do app (apps/<id>/data). Sem permissão. Cabem modelos de IA, bancos de
 *    arquivos, caches, projetos. Também é servida em `/_quil/data/<caminho>` (com Range), então `fetch()`, `<video>` e
 *    carregadores WASM leem de lá. Somem junto com o app.
 *  - "all": o armazenamento compartilhado do aparelho (/storage/...). Exige `storage.all` E "Acesso a todos os
 *    arquivos" liberado no Android. Nunca alcança os dados do Quil nem de outros apps (/data, /system, Android/data).
 */
object FsModule {
    private const val MAX_LIST = 5000
    private const val PRIVATE_QUOTA = 16L * 1024 * 1024 * 1024
    private const val MIN_FREE = 128L * 1024 * 1024

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["fs.list"] = BridgeMethod { ctx, p ->
            val dir = resolve(ctx, p, allowRoot = true)
            withContext(Dispatchers.IO) {
                if (!dir.isDirectory) throw BridgeException("not_found", "Pasta não encontrada")
                val files = dir.listFiles() ?: throw BridgeException("io_error", "Sem permissão para listar")
                val arr = JSONArray()
                files.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })).take(MAX_LIST).forEach { arr.put(entry(it)) }
                JSONObject().put("entries", arr).put("truncated", files.size > MAX_LIST)
            }
        }

        m["fs.stat"] = BridgeMethod { ctx, p ->
            val f = resolve(ctx, p, allowRoot = true)
            withContext(Dispatchers.IO) {
                if (!f.exists()) JSONObject().put("exists", false) else entry(f).put("exists", true)
            }
        }

        m["fs.mkdir"] = BridgeMethod { ctx, p ->
            val f = resolve(ctx, p, allowRoot = true)
            withContext(Dispatchers.IO) { if (!f.isDirectory && !f.mkdirs()) throw BridgeException("io_error", "Não foi possível criar a pasta") }
            JSONObject()
        }

        m["fs.remove"] = BridgeMethod { ctx, p ->
            val f = resolve(ctx, p)
            if (isStorageRoot(f.path)) throw BridgeException("path_blocked", "A raiz do armazenamento não pode ser apagada")
            val recursive = p.optBoolean("recursive", false)
            withContext(Dispatchers.IO) {
                if (!f.exists()) return@withContext JSONObject().put("removed", false)
                val ok = if (f.isDirectory) { if (recursive) f.wipe() else f.delete() } else f.delete()
                if (!ok) throw BridgeException("io_error", "Não foi possível apagar (pasta com conteúdo? use recursive)")
                JSONObject().put("removed", true)
            }
        }

        m["fs.rename"] = BridgeMethod { ctx, p ->
            val from = resolve(ctx, p, key = "from")
            val to = resolve(ctx, p, key = "to")
            if (isStorageRoot(from.path) || isStorageRoot(to.path)) throw BridgeException("path_blocked", "A raiz do armazenamento não pode ser movida")
            withContext(Dispatchers.IO) {
                if (!from.exists()) throw BridgeException("not_found", "Origem não existe")
                if (to.exists()) throw BridgeException("exists", "O destino já existe")
                to.parentFile?.mkdirs()
                if (!from.renameTo(to)) throw BridgeException("io_error", "Não foi possível mover")
            }
            JSONObject()
        }

        // Abre para ler em pedaços (use files.read / files.close com o handle).
        m["fs.openRead"] = BridgeMethod { ctx, p ->
            val f = resolve(ctx, p)
            withContext(Dispatchers.IO) {
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                try {
                    val info = ctx.files.openReadFile(f, MimeTypes.forName(f.name), deleteOnClose = false, tag = scopeTag(p))
                    JSONObject().put("handle", info.handle).put("name", info.name).put("size", info.size).put("mime", info.mime)
                } catch (e: IOException) {
                    throw BridgeException("io_error", e.message?.take(160) ?: "Erro de arquivo")
                } catch (e: IllegalStateException) {
                    throw BridgeException("limit_reached", e.message ?: "limite")
                }
            }
        }

        // Abre para gravar em pedaços (use files.write / files.finish com o handle).
        m["fs.openWrite"] = BridgeMethod { ctx, p ->
            val f = resolve(ctx, p)
            val append = p.optBoolean("append", false)
            withContext(Dispatchers.IO) {
                if (f.isDirectory) throw BridgeException("is_directory", "O caminho é uma pasta")
                if (p.optString("scope", "private") == "private") checkQuota(ctx)
                try {
                    val w = ctx.files.openWriteFile(f, append, scopeTag(p))
                    JSONObject().put("handle", w.handle).put("name", w.name)
                } catch (e: IOException) {
                    throw BridgeException("io_error", e.message?.take(160) ?: "Erro de arquivo")
                } catch (e: IllegalStateException) {
                    throw BridgeException("limit_reached", e.message ?: "limite")
                }
            }
        }

        m["fs.usage"] = BridgeMethod { ctx, _ ->
            val root = ctx.services.repo.dataDir(ctx.app.id)
            withContext(Dispatchers.IO) {
                JSONObject()
                    .put("privateBytes", dirSize(root, Long.MAX_VALUE))
                    .put("quotaBytes", PRIVATE_QUOTA)
                    .put("freeBytes", root.freeBytes)
                    .put("urlPrefix", "/_quil/data/")
            }
        }
    }

    private fun scopeTag(p: JSONObject) = if (p.optString("scope", "private") == "all") QuilPermission.STORAGE_ALL else null

    private fun entry(f: File) = JSONObject()
        .put("name", f.name).put("isDir", f.isDirectory).put("size", if (f.isFile) f.length() else 0L).put("mtime", f.lastModified())

    private fun dirSize(dir: File, stopAt: Long): Long {
        var total = 0L
        val stack = ArrayDeque<File>().apply { add(dir) }
        while (stack.isNotEmpty()) {
            val d = stack.removeLast()
            d.listFiles()?.forEach { if (!it.isDirectory) total += it.length() else if (!it.isLink()) stack.add(it) } // dois links em laço dobravam o trabalho a cada nível
            if (total > stopAt) return total
        }
        return total
    }

    internal fun checkQuota(ctx: BridgeContext) {
        val root = ctx.services.repo.dataDir(ctx.app.id)
        if (root.freeBytes < MIN_FREE) throw BridgeException("no_space", "Pouco espaço livre no aparelho")
        if (dirSize(root, PRIVATE_QUOTA) > PRIVATE_QUOTA) throw BridgeException("quota_exceeded", "Limite de ${PRIVATE_QUOTA / (1024 * 1024 * 1024)} GB do app atingido")
    }

    /** Resolve o caminho do pedido em um File seguro, já conferindo (e perguntando) as permissões do escopo. */
    internal suspend fun resolve(ctx: BridgeContext, p: JSONObject, key: String = "path", allowRoot: Boolean = false): File {
        val scope = p.optString("scope", "private")
        val raw = p.optString(key, "")
        return when (scope) {
            "private" -> {
                val root = ctx.services.repo.dataDir(ctx.app.id).also { it.mkdirs() }.canonicalFile
                val rel = raw.split('/').filter { it.isNotEmpty() }
                if (rel.isEmpty() && !allowRoot) throw BridgeException("bad_path", "Caminho vazio (a raiz não pode ser alvo desta operação)")
                if (rel.any { it == ".." || it == "." || it.contains('\u0000') || it.contains('\\') }) throw BridgeException("bad_path", "Caminho inválido")
                val f = File(root, rel.joinToString("/")).canonicalFile
                if (f.path != root.path && !f.path.startsWith(root.path + File.separator)) throw BridgeException("bad_path", "Caminho fora da pasta do app")
                f
            }
            "all" -> {
                requireAllFiles(ctx)
                allowedShared(ctx, raw)
            }
            else -> throw BridgeException("bad_scope", "scope deve ser \"private\" ou \"all\"")
        }
    }

    private suspend fun requireAllFiles(ctx: BridgeContext) {
        if (!ctx.gate.check(QuilPermission.STORAGE_ALL)) {
            throw BridgeException("permission_denied", "Permissão 'storage.all' negada", QuilPermission.STORAGE_ALL.id)
        }
        // Antes do Android 11 não existe "Acesso a todos os arquivos"; com targetSdk 36 o Android 10 também restringe o armazenamento.
        if (Build.VERSION.SDK_INT < 30) {
            throw BridgeException("android_too_old", "O acesso a todos os arquivos exige Android 11 ou superior", QuilPermission.STORAGE_ALL.id)
        }
        if (!Environment.isExternalStorageManager()) {
            ctx.services.host.openSpecialAccessSettings(SpecialAccess.ALL_FILES)
            throw BridgeException(
                "android_special_permission_needed",
                "Libere \"Acesso a todos os arquivos\" para o Quil nas Configurações do Android e tente de novo",
                QuilPermission.STORAGE_ALL.id,
            )
        }
    }

    internal fun allowedShared(ctx: BridgeContext, raw: String): File {
        if (!raw.startsWith("/") || raw.contains('\u0000')) throw BridgeException("bad_path", "Use um caminho absoluto, ex.: /storage/emulated/0/Download")
        val f = try { File(raw).canonicalFile } catch (_: IOException) { throw BridgeException("bad_path", "Caminho inválido") }
        if (!isSharedStoragePath(f.path, ctx.services.context.dataDir.path)) {
            throw BridgeException("path_blocked", "Só o armazenamento compartilhado (/storage/...) é acessível; dados do Quil e de outros apps nunca")
        }
        return f
    }

    /** /storage/emulated/0, /storage/XXXX-XXXX: nunca apagar nem mover (um erro de caminho apagaria tudo). */
    internal fun isStorageRoot(canonical: String): Boolean =
        Regex("^/storage/(emulated/[0-9]+|[^/]+)/?$").matches(canonical) || canonical == "/storage"

    /** Pura (testável): é um caminho do armazenamento compartilhado permitido? */
    internal fun isSharedStoragePath(canonical: String, ownDataDir: String): Boolean {
        if (!canonical.startsWith("/storage/")) return false
        if (canonical.startsWith(ownDataDir)) return false
        // Android/data e Android/obb de OUTROS apps (o Android já bloqueia; aqui é cinto e suspensório)
        val lower = canonical.lowercase()
        return !Regex("^/storage/[^/]+/(\\d+/)?android/(data|obb)(/|$)").containsMatchIn(lower)
    }
}
