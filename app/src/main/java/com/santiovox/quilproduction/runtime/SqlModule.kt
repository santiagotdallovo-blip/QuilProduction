package com.santiovox.quilproduction.runtime

import android.database.Cursor
import android.database.SQLException
import android.util.Base64
import androidx.sqlite.db.SupportSQLiteProgram
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File

/**
 * Banco de dados SQLite NATIVO por app (arquivos em apps/<id>/db/). É o mesmo SQLite do Android: transações,
 * índices, FTS, JSON1, tamanhos de GB. O app usa o seu próprio banco, sem permissão; ele não enxerga o de outros apps.
 * Para servir o banco a outros aparelhos, combine com `Quil.server`.
 */
class SqlDb(val name: String, val db: SqlEngine) : Closeable {
    /**
     * Transação aberta por `sql.begin`: no Android ela pertence à THREAD que a abriu, então, enquanto dura, tudo deste banco roda numa thread só.
     * null = sem transação (cada chamada usa o pool, e leituras podem andar juntas).
     */
    @Volatile private var tx: kotlinx.coroutines.ExecutorCoroutineDispatcher? = null
    val dispatcher: kotlinx.coroutines.CoroutineDispatcher get() = tx ?: Dispatchers.IO

    suspend fun begin() {
        val d = synchronized(this) {
            if (tx != null) throw BridgeException("busy", "Este banco já tem uma transação aberta: termine com commit() ou rollback()")
            java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "quil-sql-tx").apply { isDaemon = true } }.asCoroutineDispatcher().also { tx = it }
        }
        try { withContext(d) { db.begin() } } catch (e: Exception) { synchronized(this) { tx = null }; d.close(); throw e }
    }

    suspend fun finish(commit: Boolean) {
        val d = synchronized(this) { tx ?: throw BridgeException("bad_request", "Não há transação aberta neste banco") }
        try {
            withContext(d) { try { if (commit) db.succeed() } finally { db.end() } }
        } catch (e: SQLException) {
            throw BridgeException("sql_error", e.message?.take(300) ?: "Erro ao terminar a transação")
        } finally { synchronized(this) { tx = null }; d.close() }
    }

    override fun close() {
        // página recarregada no meio: desfaz na thread dona antes de fechar
        val d = synchronized(this) { tx.also { tx = null } } ?: return db.close()
        d.executor.execute { runCatching { db.end() }; runCatching { db.close() } }
        d.close()
    }
}

object SqlModule {
    private val NAME_RE = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,63}$")
    private const val MAX_DBS = 16
    private const val MAX_RESULT_CHARS = 32_000_000
    private val keyVaults = java.util.concurrent.ConcurrentHashMap<String, SecretVault>()

    private fun vaultOf(ctx: BridgeContext): SecretVault = keyVaults.getOrPut(ctx.app.id) {
        SecretVault(File(ctx.services.repo.appDir(ctx.app.id), "dbkeys.json"), "${AppKeys.prefix(ctx.app.id)}dbkeys")
    }

    /** Chave aleatória de um banco cifrado sem senha: guardada cifrada pelo Android Keystore, só deste app. */
    private fun deviceKey(ctx: BridgeContext, name: String, create: Boolean): ByteArray {
        val vault = vaultOf(ctx)
        synchronized(vault) {
            vault.get(name)?.let { return it.toByteArray(Charsets.US_ASCII) }
            if (!create) throw BridgeException("wrong_key", "Este banco foi cifrado com uma senha (ou a chave dele não existe mais)")
            val random = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            val text = Base64.encodeToString(random, Base64.NO_WRAP)
            vault.set(name, text)
            return text.toByteArray(Charsets.US_ASCII)
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["sql.open"] = BridgeMethod { ctx, p ->
            val name = p.optString("name", "")
            if (!NAME_RE.matches(name) || name.endsWith("-wal") || name.endsWith("-shm") || name.endsWith("-journal")) {
                throw BridgeException("bad_name", "Nome de banco inválido (use letras, números, _ . -)")
            }
            if (ctx.streams.countPrefix("db") >= MAX_DBS) throw BridgeException("limit_reached", "Bancos abertos demais (máx. $MAX_DBS ao mesmo tempo); feche os que não usa com db.close()")
            if (ctx.streams.count() >= 60) throw BridgeException("limit_reached", "Canais abertos demais")
            val file = File(ctx.services.repo.dbDir(ctx.app.id), name)
            val readOnly = p.optBoolean("readOnly", false)
            val password = if (p.has("password") && !p.isNull("password")) p.optString("password") else null
            if (password != null && password.length !in 8..512) throw BridgeException("bad_args", "password: de 8 a 512 caracteres")
            val encrypted = password != null || p.optBoolean("encrypted", false)
            val id = ctx.streams.newId("db")
            withContext(Dispatchers.IO) {
                file.parentFile?.mkdirs()
                val existing = file.isFile && file.length() > 0
                if (existing && encrypted != SqlEngine.looksEncrypted(file)) {
                    throw BridgeException(
                        "wrong_key",
                        if (encrypted) "Este banco já existe sem criptografia" else "Este banco é cifrado: abra com encrypted: true ou password",
                    )
                }
                val engine = try {
                    if (encrypted) CipherEngine(file, password?.toByteArray(Charsets.UTF_8) ?: deviceKey(ctx, name, create = !existing), readOnly)
                    else FrameworkEngine(file, readOnly)
                } catch (e: SQLException) {
                    throw if (encrypted && existing) BridgeException("wrong_key", "Senha ou chave errada para este banco")
                    else BridgeException("sql_error", e.message?.take(200) ?: "Não foi possível abrir o banco")
                }
                try {
                    ctx.streams.register(id, SqlDb(name, engine))
                } catch (e: IllegalStateException) {
                    engine.close()
                    throw BridgeException("limit_reached", e.message ?: "limite")
                }
            }
            JSONObject().put("db", id).put("name", name).put("encrypted", encrypted)
        }

        m["sql.exec"] = BridgeMethod { ctx, p ->
            val db = dbOf(ctx, p)
            withContext(db.dispatcher) { exec(db.db, p.optString("sql", ""), p.optJSONArray("params")) }
        }

        // Transação interativa: ler, decidir no JavaScript e gravar, tudo ou nada. Para gravar em lote sem decidir nada, `sql.batch` é mais rápido.
        m["sql.begin"] = BridgeMethod { ctx, p -> dbOf(ctx, p).begin(); JSONObject() }
        m["sql.commit"] = BridgeMethod { ctx, p -> dbOf(ctx, p).finish(commit = true); JSONObject() }
        m["sql.rollback"] = BridgeMethod { ctx, p -> dbOf(ctx, p).finish(commit = false); JSONObject() }

        m["sql.query"] = BridgeMethod { ctx, p ->
            val db = dbOf(ctx, p)
            val maxRows = p.optInt("maxRows", 10_000).coerceIn(1, 200_000)
            withContext(db.dispatcher) { query(db.db, p.optString("sql", ""), p.optJSONArray("params"), maxRows) }
        }

        m["sql.batch"] = BridgeMethod { ctx, p ->
            val handle = dbOf(ctx, p)
            val db = handle.db
            val list = p.optJSONArray("statements") ?: throw BridgeException("bad_request", "statements ausente")
            if (list.length() > 5000) throw BridgeException("limit_reached", "Instruções demais (máx. 5000)")
            val transaction = p.optBoolean("transaction", true)
            withContext(handle.dispatcher) {
                val results = JSONArray()
                if (transaction) db.begin()
                try {
                    for (i in 0 until list.length()) {
                        val s = list.getJSONObject(i)
                        val sql = s.optString("sql", "")
                        results.put(
                            if (s.optBoolean("query", false)) query(db, sql, s.optJSONArray("params"), s.optInt("maxRows", 10_000).coerceIn(1, 200_000))
                            else exec(db, sql, s.optJSONArray("params")),
                        )
                    }
                    if (transaction) db.succeed()
                } finally {
                    if (transaction) db.end()
                }
                JSONObject().put("results", results)
            }
        }

        m["sql.close"] = BridgeMethod { ctx, p ->
            withContext(Dispatchers.IO) { ctx.streams.close(p.optString("db", "")) }
            JSONObject()
        }

        m["sql.list"] = BridgeMethod { ctx, _ ->
            val arr = JSONArray()
            ctx.services.repo.dbDir(ctx.app.id).listFiles()
                ?.filter { !it.name.endsWith("-wal") && !it.name.endsWith("-shm") && !it.name.endsWith("-journal") }
                ?.sortedBy { it.name }
                ?.forEach { arr.put(JSONObject().put("name", it.name).put("size", it.length())) }
            JSONObject().put("databases", arr)
        }

        m["sql.delete"] = BridgeMethod { ctx, p ->
            val name = p.optString("name", "")
            if (!NAME_RE.matches(name)) throw BridgeException("bad_name", "Nome de banco inválido")
            val dir = ctx.services.repo.dbDir(ctx.app.id)
            withContext(Dispatchers.IO) {
                for (suffix in listOf("", "-wal", "-shm", "-journal")) File(dir, name + suffix).delete()
                if (File(ctx.services.repo.appDir(ctx.app.id), "dbkeys.json").isFile) vaultOf(ctx).delete(name)
            }
            JSONObject()
        }
    }

    private fun dbOf(ctx: BridgeContext, p: JSONObject): SqlDb =
        ctx.streams.get(p.optString("db", "")) as? SqlDb ?: throw BridgeException("bad_handle", "Banco não aberto (use sql.open)")

    private fun guard(sql: String) {
        SqlGuard.check(sql)?.let { throw BridgeException("sql_blocked", it) }
    }

    private fun exec(db: SqlEngine, sql: String, params: JSONArray?): JSONObject {
        guard(sql)
        try {
            val stmt = db.statement(sql)
            stmt.use { st ->
                bind(st, params)
                val head = sql.trimStart().take(8).lowercase()
                when {
                    head.startsWith("insert") || head.startsWith("replace") -> {
                        // changes() precisa rodar na MESMA conexão do INSERT; no modo WAL a leitura pode cair em outra
                        // conexão do pool e devolver 0. Dentro de uma transação (do chamador ou nossa) tudo usa a primária.
                        val own = !db.inTransaction()
                        if (own) db.begin()
                        try {
                            val id = st.executeInsert()
                            val n = changes(db)
                            if (own) db.succeed()
                            return JSONObject().put("changes", n).put("lastInsertId", if (id < 0) JSONObject.NULL else id)
                        } finally {
                            if (own) db.end()
                        }
                    }
                    head.startsWith("update") || head.startsWith("delete") -> {
                        return JSONObject().put("changes", st.executeUpdateDelete()).put("lastInsertId", JSONObject.NULL)
                    }
                    else -> {
                        st.execute()
                        return JSONObject().put("changes", 0).put("lastInsertId", JSONObject.NULL)
                    }
                }
            }
        } catch (e: SQLException) {
            throw BridgeException("sql_error", e.message?.take(300) ?: "Erro de SQL")
        }
    }

    private fun changes(db: SqlEngine): Long =
        db.cursor("SELECT changes()") {}.use { c -> if (c.moveToFirst()) c.getLong(0) else 0L }

    private fun query(db: SqlEngine, sql: String, params: JSONArray?, maxRows: Int): JSONObject {
        guard(sql)
        try {
            db.cursor(sql) { bind(it, params) }.use { c ->
                val cols = JSONArray()
                for (i in 0 until c.columnCount) cols.put(c.getColumnName(i))
                val rows = JSONArray()
                var chars = 0L
                var truncated = false
                while (c.moveToNext()) {
                    if (rows.length() >= maxRows) { truncated = true; break }
                    val row = JSONArray()
                    for (i in 0 until c.columnCount) {
                        val v = value(c, i)
                        if (v is String) chars += v.length
                        row.put(v)
                    }
                    if (chars > MAX_RESULT_CHARS) throw BridgeException("result_too_large", "Resultado grande demais; use LIMIT ou colunas menores")
                    rows.put(row)
                }
                return JSONObject().put("columns", cols).put("rows", rows).put("truncated", truncated)
            }
        } catch (e: SQLException) {
            throw BridgeException("sql_error", e.message?.take(300) ?: "Erro de SQL")
        }
    }

    private fun value(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
        Cursor.FIELD_TYPE_INTEGER -> {
            val l = c.getLong(i)
            if (l > 9_007_199_254_740_991L || l < -9_007_199_254_740_991L) l.toString() else l // JS perde precisão acima de 2^53
        }
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i).let { if (it.isNaN() || it.isInfinite()) JSONObject.NULL else it }
        Cursor.FIELD_TYPE_BLOB -> JSONObject().put("\$b64", Base64.encodeToString(c.getBlob(i), Base64.NO_WRAP))
        else -> c.getString(i)
    }

    /** Liga parâmetros TIPADOS (número, texto, null, {"$b64": "..."} para blob, booleano -> 0/1). */
    private fun bind(st: SupportSQLiteProgram, params: JSONArray?) {
        if (params == null) return
        for (i in 0 until params.length()) {
            val idx = i + 1
            when (val v = params.get(i)) {
                JSONObject.NULL -> st.bindNull(idx)
                is Boolean -> st.bindLong(idx, if (v) 1 else 0)
                is Int -> st.bindLong(idx, v.toLong())
                is Long -> st.bindLong(idx, v)
                is Double -> if (v % 1.0 == 0.0 && Math.abs(v) < 9.0e15) st.bindLong(idx, v.toLong()) else st.bindDouble(idx, v)
                is String -> st.bindString(idx, v)
                is JSONObject -> {
                    val b64 = v.optString("\$b64", null) ?: throw BridgeException("bad_param", "Parâmetro ${i} inválido: objeto sem \$b64")
                    st.bindBlob(idx, Base64.decode(b64, Base64.DEFAULT))
                }
                else -> throw BridgeException("bad_param", "Parâmetro ${i} de tipo não suportado")
            }
        }
    }
}
