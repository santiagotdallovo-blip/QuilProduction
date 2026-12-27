package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Build
import com.santiovox.quilproduction.BuildConfig
import com.santiovox.quilproduction.data.AppEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/** Um registro da central Feedback e Erros (erro, falha, log, feedback). */
data class DiagRecord(
    val id: Long, val appId: String, val appName: String, val appVersion: String, val quilVersion: String,
    val created: Long, val lastSeen: Long, val tz: String, val severity: String, val category: String, val source: String,
    val code: String?, val title: String?, val message: String, val stack: String?, val file: String?, val line: Int?,
    val operationId: String?, val context: String?, val count: Int, val state: String, val fixedIn: String?,
) {
    val isFeedback get() = category == Diagnostics.FEEDBACK

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("appId", appId).put("appName", appName).put("appVersion", appVersion).put("quilVersion", quilVersion)
        .put("created", created).put("lastSeen", lastSeen).put("timeZone", tz).put("severity", severity).put("category", category)
        .put("source", source).put("code", code ?: JSONObject.NULL).put("title", title ?: JSONObject.NULL).put("message", message)
        .put("stack", stack ?: JSONObject.NULL).put("file", file ?: JSONObject.NULL).put("line", line ?: JSONObject.NULL)
        .put("operationId", operationId ?: JSONObject.NULL)
        .put("context", context?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject.NULL)
        .put("count", count).put("state", state).put("fixedIn", fixedIn ?: JSONObject.NULL)
}

/** Notas de desenvolvimento (quil.development.json) de uma versão do app. */
data class DevNotes(val appId: String, val appVersion: String, val imported: Long, val json: JSONObject)

private class DiagnosticsStore(context: Context) : SQLiteOpenHelper(context, "diagnostics.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE records(id INTEGER PRIMARY KEY AUTOINCREMENT, app_id TEXT NOT NULL, app_name TEXT NOT NULL, " +
                "app_version TEXT NOT NULL, quil_version TEXT NOT NULL, created INTEGER NOT NULL, last_seen INTEGER NOT NULL, " +
                "tz TEXT NOT NULL, severity TEXT NOT NULL, category TEXT NOT NULL, source TEXT NOT NULL, code TEXT, title TEXT, " +
                "message TEXT NOT NULL, stack TEXT, file TEXT, line INTEGER, operation_id TEXT, context TEXT, " +
                "count INTEGER NOT NULL DEFAULT 1, fingerprint TEXT, state TEXT NOT NULL DEFAULT 'new', fixed_in TEXT)",
        )
        db.execSQL("CREATE INDEX records_app ON records(app_id, last_seen)")
        db.execSQL("CREATE INDEX records_fp ON records(fingerprint)")
        db.execSQL(
            "CREATE TABLE notes(id INTEGER PRIMARY KEY AUTOINCREMENT, app_id TEXT NOT NULL, app_version TEXT NOT NULL, " +
                "sha TEXT NOT NULL, imported INTEGER NOT NULL, json TEXT NOT NULL, UNIQUE(app_id, sha))",
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
}

/**
 * Central Feedback e Erros: um banco próprio (`diagnostics.db`, separado do banco dos apps), local, sem envio para fora.
 * Os textos passam pelo [Redactor] antes de gravar. Erros iguais viram um registro com contagem.
 */
class Diagnostics(
    private val context: Context,
    private val executor: Executor = Executors.newSingleThreadExecutor { r -> Thread(r, "quil-diagnostics").apply { isDaemon = true } },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        val SEVERITIES = listOf("TRACE", "DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL")
        const val FEEDBACK = "feedback"
        val FEEDBACK_TYPES = listOf("bug", "suggestion", "complaint", "improvement", "feature", "rating", "other")

        /** Estados de um problema (item 45): nada vira "validado" sozinho. */
        val STATES = listOf("new", "analyzing", "confirmed", "planned", "fix_proposed", "fixed_by_developer", "awaiting_validation", "validated", "reopened", "archived")
        const val MAX_PER_APP = 3_000
        const val MAX_PER_MINUTE = 120
        /** Notas de desenvolvimento maiores que isto são ignoradas com aviso (mesmo limite que a skill valida). */
        const val MAX_NOTES_BYTES = 512 * 1024
        private const val PENDING = "diagnostics/pending"
        private const val ATTACHMENTS = "diagnostics/attachments"

        fun severityRank(s: String) = SEVERITIES.indexOf(s).coerceAtLeast(0)

        /** Mesma origem e mesma mensagem (sem números) = mesmo problema. */
        fun fingerprint(appId: String, category: String, source: String, code: String?, message: String, file: String?, line: Int?): String {
            val normal = message.replace(Regex("\\d+"), "#").replace(Regex("\\s+"), " ").trim().take(300)
            val raw = listOf(appId, category, source, code.orEmpty(), normal, file.orEmpty(), line?.toString().orEmpty()).joinToString("|")
            return MessageDigest.getInstance("SHA-1").digest(raw.toByteArray()).joinToString("") { "%02x".format(it) }
        }

        /**
         * Falha do próprio Quil que derruba o processo: grava o rastro num arquivo na hora (o banco pode não estar
         * pronto) e passa adiante para o Android. Importado na próxima abertura.
         */
        fun installCrashHandler(context: Context) {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                runCatching {
                    val dir = File(context.filesDir, PENDING).apply { mkdirs() }
                    File(dir, "crash-${System.currentTimeMillis()}.json").writeText(
                        JSONObject().put("time", System.currentTimeMillis()).put("thread", thread.name)
                            .put("message", "${error.javaClass.name}: ${error.message}").put("stack", error.stackTraceToString().take(16_000))
                            .toString(),
                    )
                }
                previous?.uncaughtException(thread, error)
            }
        }
    }

    private val store by lazy { DiagnosticsStore(context) }
    private val minute = ConcurrentHashMap<String, Pair<Long, Int>>()
    private val _revision = MutableStateFlow(0L)

    /** Muda a cada gravação (as telas recarregam). */
    val revision: StateFlow<Long> = _revision

    private val zone get() = TimeZone.getDefault().id

    private fun allowed(appId: String): Boolean {
        val now = clock() / 60_000
        val (slot, n) = minute[appId] ?: (now to 0)
        val next = if (slot == now) n + 1 else 1
        minute[appId] = now to next
        return next <= MAX_PER_MINUTE
    }

    /** Grava (em segundo plano). Feedbacks e notas nunca são juntados; erros iguais somam [count]. */
    fun record(
        app: AppEntity?, severity: String, category: String, source: String, message: String,
        code: String? = null, title: String? = null, stack: String? = null, file: String? = null, line: Int? = null,
        operationId: String? = null, context: JSONObject? = null, groupByLocation: Boolean = true,
    ) {
        val appId = app?.id ?: ""
        // logs têm cota própria: um app que escreve muito no console não apaga a vez dos erros
        if (category != FEEDBACK && !allowed(if (category == "log") "$appId#log" else appId)) return
        val t = clock()
        executor.execute {
            runCatching { insert(app, t, severity, category, source, message, code, title, stack, file, line, operationId, context, groupByLocation) }
        }
    }

    private val recentUncaught = ConcurrentHashMap<String, Pair<Long, String>>()

    /**
     * Erro não tratado da página. Chega por dois caminhos: o SDK (com o rastro, quando o navegador mostra os detalhes)
     * e o console do WebView (sempre com a mensagem, mesmo nos erros que o navegador esconde do SDK, como os de scripts
     * de outra origem). O mesmo erro pelos dois caminhos em até 3 s conta uma vez; o rastro do SDK completa o registro.
     */
    fun recordUncaught(app: AppEntity?, via: String, rawMessage: String, name: String?, stack: String?, file: String?, line: Int?, context: JSONObject?) {
        val message = rawMessage.removePrefix("Uncaught (in promise) ").removePrefix("Uncaught ").trim()
            .let { if (name != null && !it.startsWith(name)) "$name: $it" else it }
        val code = name ?: Regex("^([A-Z][A-Za-z]*(?:Error|Exception))\\b").find(message)?.groupValues?.get(1)
        val key = "${app?.id}|" + fingerprint(app?.id ?: "", "error", "js", code, message, null, null)
        val now = clock()
        val previous = recentUncaught[key]
        recentUncaught[key] = now to via
        if (recentUncaught.size > 500) recentUncaught.entries.removeIf { now - it.value.first > 10_000 }
        if (previous != null && previous.second != via && now - previous.first < 3_000) {
            if (stack != null) {
                val fp = fingerprint(app?.id ?: "", "error", "js", code, Redactor.clean(message.take(4_000)).orEmpty(), null, null)
                executor.execute {
                    runCatching {
                        store.writableDatabase.execSQL("UPDATE records SET stack = COALESCE(stack, ?) WHERE fingerprint = ?", arrayOf<Any>(Redactor.clean(stack.take(16_000))!!, fp))
                        _revision.value = clock()
                    }
                }
            }
            return
        }
        record(app, "ERROR", "error", "js", message, code = code, stack = stack, file = file, line = line, context = context, groupByLocation = false)
    }

    /** Grava já e devolve o id (feedback). Chame fora da thread principal. */
    fun recordNow(
        app: AppEntity?, severity: String, category: String, source: String, message: String,
        code: String? = null, title: String? = null, context: JSONObject? = null,
    ): Long = insert(app, clock(), severity, category, source, message, code, title, null, null, null, null, context, true)

    @Synchronized
    private fun insert(
        app: AppEntity?, t: Long, severity: String, category: String, source: String, rawMessage: String,
        code: String?, title: String?, stack: String?, file: String?, line: Int?, operationId: String?, ctx: JSONObject?,
        groupByLocation: Boolean,
    ): Long {
        val db = store.writableDatabase
        val appId = app?.id ?: ""
        val sev = severity.uppercase().takeIf { it in SEVERITIES } ?: "ERROR"
        val message = Redactor.clean(rawMessage.take(4_000)).orEmpty().ifBlank { "(sem mensagem)" }
        val cleanStack = Redactor.clean(stack?.take(16_000))
        val cleanContext = ctx?.let { Redactor.clean(it.toString().take(16_000)) }
        val fp = when {
            category == FEEDBACK -> null
            groupByLocation -> fingerprint(appId, category, source, code, message, file, line)
            else -> fingerprint(appId, category, source, code, message, null, null)
        }
        if (fp != null) {
            db.rawQuery("SELECT id FROM records WHERE fingerprint = ? AND state != 'archived' LIMIT 1", arrayOf(fp)).use { c ->
                if (c.moveToFirst()) {
                    val id = c.getLong(0)
                    db.execSQL(
                        "UPDATE records SET count = count + 1, last_seen = ?, stack = COALESCE(?, stack), app_version = ?, " +
                            "state = CASE WHEN state IN ('fixed_by_developer','validated') THEN 'reopened' ELSE state END WHERE id = ?",
                        arrayOf<Any?>(t, cleanStack, app?.version ?: "", id),
                    )
                    _revision.value = t
                    return id
                }
            }
        }
        val values = ContentValues().apply {
            put("app_id", appId); put("app_name", app?.name ?: "Quil"); put("app_version", app?.version ?: "")
            put("quil_version", BuildConfig.VERSION_NAME); put("created", t); put("last_seen", t); put("tz", zone)
            put("severity", sev); put("category", category.take(40)); put("source", source.take(40)); put("code", code?.take(120))
            put("title", Redactor.clean(title?.take(300))); put("message", message); put("stack", cleanStack)
            put("file", file?.take(500)); line?.let { put("line", it) }; put("operation_id", operationId?.take(120))
            put("context", cleanContext); put("fingerprint", fp)
        }
        val id = db.insert("records", null, values)
        prune(db, appId)
        _revision.value = t
        return id
    }

    /** Guarda no máximo [MAX_PER_APP] registros por app: some primeiro o que é log, arquivado ou validado; feedback fica. */
    private fun prune(db: SQLiteDatabase, appId: String) {
        val total = db.rawQuery("SELECT COUNT(*) FROM records WHERE app_id = ?", arrayOf(appId)).use { it.moveToFirst(); it.getInt(0) }
        if (total <= MAX_PER_APP) return
        db.execSQL(
            "DELETE FROM records WHERE id IN (SELECT id FROM records WHERE app_id = ? AND category != 'feedback' " +
                "ORDER BY (state IN ('archived','validated')) DESC, (severity IN ('TRACE','DEBUG','INFO')) DESC, last_seen ASC LIMIT ?)",
            arrayOf<Any>(appId, total - MAX_PER_APP),
        )
    }

    private fun row(c: Cursor) = DiagRecord(
        id = c.getLong(0), appId = c.getString(1), appName = c.getString(2), appVersion = c.getString(3), quilVersion = c.getString(4),
        created = c.getLong(5), lastSeen = c.getLong(6), tz = c.getString(7), severity = c.getString(8), category = c.getString(9),
        source = c.getString(10), code = c.getString(11), title = c.getString(12), message = c.getString(13), stack = c.getString(14),
        file = c.getString(15), line = if (c.isNull(16)) null else c.getInt(16), operationId = c.getString(17), context = c.getString(18),
        count = c.getInt(19), state = c.getString(20), fixedIn = c.getString(21),
    )

    private val columns = "id, app_id, app_name, app_version, quil_version, created, last_seen, tz, severity, category, source, " +
        "code, title, message, stack, file, line, operation_id, context, count, state, fixed_in"

    /** Consulta. [appId] null = todos os apps; [text] procura em título, mensagem, código e rastro. */
    fun query(
        appId: String? = null, categories: Set<String>? = null, minSeverity: String? = null, states: Set<String>? = null,
        text: String? = null, limit: Int = 500,
    ): List<DiagRecord> {
        val where = mutableListOf<String>()
        val args = mutableListOf<String>()
        appId?.let { where += "app_id = ?"; args += it }
        categories?.takeIf { it.isNotEmpty() }?.let { where += "category IN (${it.joinToString { "?" }})"; args += it }
        minSeverity?.let { min -> where += "severity IN (${SEVERITIES.drop(severityRank(min)).joinToString { "'$it'" }})" }
        states?.takeIf { it.isNotEmpty() }?.let { where += "state IN (${it.joinToString { "?" }})"; args += it }
        text?.trim()?.takeIf { it.isNotEmpty() }?.let { q ->
            where += "(title LIKE ? OR message LIKE ? OR code LIKE ? OR stack LIKE ?)"
            repeat(4) { args += "%$q%" }
        }
        val sql = "SELECT $columns FROM records" + (if (where.isEmpty()) "" else " WHERE " + where.joinToString(" AND ")) +
            " ORDER BY last_seen DESC LIMIT ${limit.coerceIn(1, 5_000)}"
        return store.readableDatabase.rawQuery(sql, args.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(row(c)) } }
    }

    fun get(id: Long): DiagRecord? =
        store.readableDatabase.rawQuery("SELECT $columns FROM records WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) row(it) else null }

    fun setState(id: Long, state: String) {
        require(state in STATES)
        store.writableDatabase.execSQL("UPDATE records SET state = ? WHERE id = ?", arrayOf<Any>(state, id))
        _revision.value = clock()
    }

    fun delete(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        store.writableDatabase.execSQL("DELETE FROM records WHERE id IN (${ids.joinToString()})")
        _revision.value = clock()
    }

    /** Ao remover o app, os registros dele vão junto. */
    fun deleteApp(appId: String) {
        store.writableDatabase.apply {
            execSQL("DELETE FROM records WHERE app_id = ?", arrayOf(appId))
            execSQL("DELETE FROM notes WHERE app_id = ?", arrayOf(appId))
        }
        File(context.filesDir, "$ATTACHMENTS/$appId").wipe()
        _revision.value = clock()
    }

    /** O usuário limpa os registros de um app (as notas de versão ficam). [keepFeedback]: só erros e logs. */
    fun clearRecords(appId: String, keepFeedback: Boolean) {
        store.writableDatabase.execSQL(
            "DELETE FROM records WHERE app_id = ?" + if (keepFeedback) " AND category != 'feedback'" else "", arrayOf(appId),
        )
        if (!keepFeedback) File(context.filesDir, "$ATTACHMENTS/$appId").wipe()
        _revision.value = clock()
    }

    /** Anexo de um feedback (captura da tela do app), fora da pasta do app: o app não o lê nem o apaga. */
    fun attachmentFile(appId: String, recordId: Long): File = File(context.filesDir, "$ATTACHMENTS/${appId.ifEmpty { "quil" }}/$recordId.png")

    fun saveAttachment(appId: String, recordId: Long, png: ByteArray) {
        attachmentFile(appId, recordId).apply { parentFile?.mkdirs() }.writeBytes(png)
        _revision.value = clock()
    }

    // ------------------------------------------------------------------ notas de desenvolvimento (item 43)

    /**
     * Lê `quil.development.json` (pacote .quil) ou `<script type="application/quil-dev+json">` (HTML) e guarda as notas
     * desta versão; versões anteriores ficam. `fixedIssues` marca registros como "corrigido segundo o desenvolvedor"
     * (nunca como validado).
     */
    fun syncNotes(app: AppEntity, wwwDir: File) {
        val found = notesText(app, wwwDir) ?: return
        val text = found.text
        // Metadado opcional de um app (possivelmente antigo): se estiver ilegível, o app abre do mesmo jeito, nada é executado
        // e o problema aparece como AVISO na central, com o arquivo de origem. Antes isto era engolido em silêncio.
        val json = runCatching { JSONObject(text) }.getOrNull() ?: run {
            noteProblem(app, found.origin, "dev_notes_unreadable", "as notas de desenvolvimento não são um objeto JSON válido (${found.origin}); foram ignoradas")
            return
        }
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
        val db = store.writableDatabase
        val values = ContentValues().apply {
            put("app_id", app.id); put("app_version", json.optString("appVersion", app.version).take(60)); put("sha", sha)
            put("imported", clock()); put("json", Redactor.clean(json.toString()))
        }
        if (db.insertWithOnConflict("notes", null, values, SQLiteDatabase.CONFLICT_IGNORE) == -1L) return
        json.optJSONArray("fixedIssues")?.let { fixed ->
            for (i in 0 until fixed.length()) {
                val ref = fixed.opt(i)
                val id = when (ref) { is Number -> ref.toLong(); is JSONObject -> ref.optLong("id", -1); else -> -1L }
                if (id > 0) {
                    db.execSQL(
                        "UPDATE records SET state = 'fixed_by_developer', fixed_in = ? WHERE id = ? AND app_id = ? AND state NOT IN ('validated','archived')",
                        arrayOf<Any>(app.version, id, app.id),
                    )
                }
            }
        }
        _revision.value = clock()
    }

    /** O texto das notas e de onde veio (para o aviso dizer o arquivo certo). */
    private class NotesSource(val text: String, val origin: String)

    private fun notesText(app: AppEntity, wwwDir: File): NotesSource? {
        val file = File(wwwDir, "quil.development.json")
        if (file.isFile) {
            if (file.length() >= MAX_NOTES_BYTES) {
                noteProblem(app, "quil.development.json", "dev_notes_too_large", "quil.development.json tem ${file.length() / 1024} KiB (o limite é ${MAX_NOTES_BYTES / 1024} KiB); foi ignorado")
                return null
            }
            return NotesSource(file.readText(), "quil.development.json")
        }
        val entry = File(wwwDir, app.entry).takeIf { it.isFile && it.length() < 64L * 1024 * 1024 } ?: return null
        val html = entry.readText()
        val text = Regex("<script[^>]*type\\s*=\\s*[\"']application/quil-dev\\+json[\"'][^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)?.trim() ?: return null
        if (text.length >= MAX_NOTES_BYTES) {
            noteProblem(app, app.entry, "dev_notes_too_large", "o bloco quil-dev+json de ${app.entry} tem ${text.length / 1024} KiB (o limite é ${MAX_NOTES_BYTES / 1024} KiB); foi ignorado")
            return null
        }
        return NotesSource(text, "bloco quil-dev+json de ${app.entry}")
    }

    /** Aviso visível (nunca erro que impeça o app): metadado opcional ilegível ou grande demais. Iguais somam contagem. */
    private fun noteProblem(app: AppEntity, origin: String, code: String, message: String) {
        record(app, "WARNING", "error", "quil", message, code = code, title = "Metadado opcional ignorado", file = origin, groupByLocation = true)
    }

    fun notes(appId: String): List<DevNotes> =
        store.readableDatabase.rawQuery("SELECT app_id, app_version, imported, json FROM notes WHERE app_id = ? ORDER BY imported DESC", arrayOf(appId)).use { c ->
            buildList { while (c.moveToNext()) add(DevNotes(c.getString(0), c.getString(1), c.getLong(2), JSONObject(c.getString(3)))) }
        }

    fun notesCount(): Map<String, Int> =
        store.readableDatabase.rawQuery("SELECT app_id, COUNT(*) FROM notes GROUP BY app_id", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) }
        }

    // ------------------------------------------------------------------ falhas do próprio Quil

    /** Falhas guardadas pelo [installCrashHandler] e, no Android 11+, os fins anormais registrados pelo sistema. */
    fun importSystemFailures() = executor.execute {
        runCatching {
            File(context.filesDir, PENDING).listFiles().orEmpty().sortedBy { it.name }.forEach { f ->
                runCatching {
                    val j = JSONObject(f.readText())
                    insert(null, j.optLong("time", clock()), "CRITICAL", "crash", "android", j.optString("message"), "uncaught", null,
                        j.optString("stack"), null, null, null, JSONObject().put("thread", j.optString("thread")), true)
                }
                f.delete()
            }
        }
        if (Build.VERSION.SDK_INT >= 30) runCatching { importExitReasons() }
    }

    @androidx.annotation.RequiresApi(30)
    private fun importExitReasons() {
        val prefs = context.getSharedPreferences("diagnostics", Context.MODE_PRIVATE)
        val since = prefs.getLong("exitSince", 0L)
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val reasons = am.getHistoricalProcessExitReasons(context.packageName, 0, 32)
        var newest = since
        for (info in reasons) {
            if (info.timestamp <= since) continue
            newest = maxOf(newest, info.timestamp)
            val process = info.processName.orEmpty()
            // uma falha Java do processo principal já veio com o rastro completo pelo installCrashHandler
            if (info.reason == ApplicationExitInfo.REASON_CRASH && process == context.packageName) continue
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
                ApplicationExitInfo.REASON_ANR -> "anr"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "init_failure"
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resources"
                else -> continue
            }
            val source = when {
                "RuntimeSandbox" in process -> "native_runtime"
                "OnnxSandbox" in process -> "onnx"
                "LlmSandbox" in process -> "llm"
                "GpuSandbox" in process -> "gpu"
                "ShellSandbox" in process -> "shell"
                "sandboxed_process" in process -> "webview"
                else -> "android"
            }
            insert(
                null, info.timestamp, if (kind == "low_memory") "WARNING" else "CRITICAL", "crash", source,
                "${info.description ?: kind} (processo ${process.substringAfter(':', "principal")})", kind, null, null, null, null, null,
                JSONObject().put("pid", info.pid).put("importance", info.importance).put("pssKb", info.pss).put("rssKb", info.rss), true,
            )
        }
        prefs.edit().putLong("exitSince", newest).apply()
    }

    fun counts(appId: String? = null): JSONObject {
        val args = if (appId == null) emptyArray() else arrayOf(appId)
        val filter = if (appId == null) "" else "WHERE app_id = ?"
        return store.readableDatabase.rawQuery(
            "SELECT SUM(category != 'feedback' AND severity = 'CRITICAL' AND state NOT IN ('validated','archived')), " +
                "SUM(category != 'feedback' AND severity IN ('ERROR','CRITICAL') AND state NOT IN ('validated','archived')), " +
                "SUM(category = 'feedback' AND state NOT IN ('validated','archived')), COUNT(*), " +
                "SUM(category != 'feedback' AND severity IN ('ERROR','CRITICAL') AND count > 1 AND state NOT IN ('validated','archived')), " +
                "SUM(category = 'feedback' AND code IN ('suggestion','improvement','feature') AND state NOT IN ('validated','archived')), " +
                "SUM(state IN ('fixed_by_developer','validated')) FROM records $filter",
            args,
        ).use { c ->
            c.moveToFirst()
            JSONObject().put("critical", c.getInt(0)).put("openErrors", c.getInt(1)).put("pendingFeedback", c.getInt(2)).put("total", c.getInt(3))
                .put("recurrent", c.getInt(4)).put("pendingSuggestions", c.getInt(5)).put("fixed", c.getInt(6))
        }
    }

    /** Apps com mais erros abertos: (appId, nome, quantos erros diferentes). A soma bate com `openErrors`; um erro que se repete conta uma vez. */
    fun topApps(limit: Int = 5): List<Triple<String, String, Int>> =
        store.readableDatabase.rawQuery(
            "SELECT app_id, app_name, COUNT(*) AS n FROM records WHERE category != 'feedback' AND severity IN ('ERROR','CRITICAL') " +
                "AND state NOT IN ('validated','archived') GROUP BY app_id ORDER BY n DESC, SUM(count) DESC LIMIT $limit",
            null,
        ).use { c -> buildList { while (c.moveToNext()) add(Triple(c.getString(0), c.getString(1), c.getInt(2))) } }

    fun allRecordsJson(appId: String, feedback: Boolean): JSONArray =
        JSONArray(query(appId = appId, limit = 5_000).filter { it.isFeedback == feedback }.map { it.toJson() })
}
