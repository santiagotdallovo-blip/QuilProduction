package com.santiovox.quilproduction.runtime

import com.santiovox.quilproduction.data.AppEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** O que o usuário (ou o app) escreveu num feedback. */
data class FeedbackInput(
    val type: String = "bug",
    val title: String = "",
    val description: String = "",
    val priority: String = "normal",
    val screen: String? = null,
    val steps: String? = null,
    val expected: String? = null,
    val observed: String? = null,
    val rating: Int? = null,
    val includeLogs: Boolean = true,
    val extra: JSONObject? = null,
    /** O usuário marcou "anexar captura da tela" no formulário nativo (o app não pode pedir isso sozinho). */
    val screenshot: Boolean = false,
) {
    /** Texto principal do registro: a descrição, senão o título, o observado, os passos ou a nota. */
    fun summary(): String = description.ifBlank { title.ifBlank { observed ?: steps ?: expected ?: rating?.let { "Nota $it/5" } ?: "(sem texto)" } }

    companion object {
        val PRIORITIES = listOf("low", "normal", "high", "critical")

        fun from(p: JSONObject, lenient: Boolean = false): FeedbackInput {
            fun text(k: String, max: Int) = p.optString(k, "").takeIf { p.has(k) && !p.isNull(k) }?.trim()?.take(max)
            val type = p.optString("type", "bug").lowercase()
            if (!lenient && type !in Diagnostics.FEEDBACK_TYPES) {
                throw BridgeException("bad_args", "type: ${Diagnostics.FEEDBACK_TYPES.joinToString()}")
            }
            val priority = p.optString("priority", "normal").lowercase()
            if (!lenient && priority !in PRIORITIES) throw BridgeException("bad_args", "priority: ${PRIORITIES.joinToString()}")
            val rating = if (p.has("rating") && !p.isNull("rating")) p.optInt("rating", 0) else null
            if (!lenient && rating != null && rating !in 1..5) throw BridgeException("bad_args", "rating: de 1 a 5")
            val extra = p.optJSONObject("context")
            if (extra != null && extra.toString().length > 8_000) throw BridgeException("too_large", "context: até 8 KB")
            return FeedbackInput(
                type = type.takeIf { it in Diagnostics.FEEDBACK_TYPES } ?: "other",
                title = text("title", 200).orEmpty(),
                description = text("description", 4_000).orEmpty(),
                priority = priority.takeIf { it in PRIORITIES } ?: "normal",
                screen = text("screen", 200), steps = text("steps", 2_000), expected = text("expected", 1_000), observed = text("observed", 1_000),
                rating = rating?.coerceIn(1, 5), includeLogs = p.optBoolean("includeLogs", true), extra = extra,
            )
        }
    }
}

/**
 * Central Feedback e Erros pelo SDK: `Quil.feedback`, `Quil.errors`, `Quil.logs.write`, `Quil.diagnostics`.
 * Não pedem permissão: o app só grava e lê os PRÓPRIOS registros, que ficam no aparelho (nada é enviado para fora).
 */
object DiagnosticsModule {
    private const val MAX_FEEDBACK_PER_HOUR = 30
    private val feedbackTimes = ConcurrentHashMap<String, ArrayDeque<Long>>()

    private val LEVELS = mapOf(
        "trace" to "TRACE", "debug" to "DEBUG", "log" to "INFO", "info" to "INFO", "warn" to "WARNING", "warning" to "WARNING",
        "error" to "ERROR", "critical" to "CRITICAL", "fatal" to "CRITICAL",
    )

    private fun diagnostics(ctx: BridgeContext) =
        ctx.services.diagnostics ?: throw BridgeException("unsupported", "Central Feedback e Erros indisponível nesta janela")

    private fun allowFeedback(appId: String) {
        val now = System.currentTimeMillis()
        val q = feedbackTimes.getOrPut(appId) { ArrayDeque() }
        synchronized(q) {
            while (q.isNotEmpty() && now - q.first() > 3_600_000) q.removeFirst()
            if (q.size >= MAX_FEEDBACK_PER_HOUR) throw BridgeException("rate_limited", "No máximo $MAX_FEEDBACK_PER_HOUR feedbacks por hora")
            q.addLast(now)
        }
    }

    /** Caminho dentro do app, sem a origem (https://<id>.invalid). */
    internal fun shortFile(file: String?): String? =
        file?.trim()?.takeIf { it.isNotEmpty() }?.let { f -> if (f.contains(".invalid")) f.substringAfter(".invalid") else f }?.take(300)

    suspend fun send(ctx: BridgeContext, f: FeedbackInput, origin: String): JSONObject {
        if (f.title.isBlank() && f.description.isBlank() && f.rating == null && f.observed.isNullOrBlank() && f.steps.isNullOrBlank() && f.expected.isNullOrBlank()) {
            throw BridgeException("bad_args", "Escreva um título, uma descrição ou uma nota")
        }
        allowFeedback(ctx.app.id)
        val d = diagnostics(ctx)
        // captura só quando o USUÁRIO marcou no formulário nativo; só a área do app (o formulário já fechou)
        val png = if (f.screenshot) {
            withContext(Dispatchers.Main.immediate) { runCatching { ctx.services.host.captureScreen() }.getOrNull() }?.let { bmp ->
                withContext(Dispatchers.Default) { java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
            }
        } else null
        val id = withContext(Dispatchers.IO) {
            val related = if (f.includeLogs) {
                d.query(appId = ctx.app.id, minSeverity = "WARNING", limit = 30).filter { !it.isFeedback }.map { it.id }
            } else emptyList()
            val context = JSONObject()
                .put("priority", f.priority).put("origin", origin)
                .apply {
                    f.screen?.let { put("screen", it) }; f.steps?.let { put("steps", it) }
                    f.expected?.let { put("expected", it) }; f.observed?.let { put("observed", it) }
                    f.rating?.let { put("rating", it) }
                    if (related.isNotEmpty()) put("relatedRecords", JSONArray(related))
                    f.extra?.let { put("app", it) }
                    if (png != null) put("screenshot", true)
                }
            d.recordNow(
                ctx.app, if (f.priority == "critical") "CRITICAL" else if (f.priority == "high") "WARNING" else "INFO",
                Diagnostics.FEEDBACK, origin, f.summary(),
                code = f.type, title = f.title.ifBlank { null }, context = context,
            ).also { rid -> if (png != null) d.saveAttachment(ctx.app.id, rid, png) }
        }
        ctx.audit("feedback", f.type)
        return JSONObject().put("id", id).put("sent", true)
    }

    /**
     * Feedback escrito nas telas do Quil (não pelo app): central, tela de falha, aviso de erro no app aberto. Funciona
     * em apps antigos, sem botão, com a interface quebrada ou que nem abriram (item 42).
     */
    suspend fun submitNative(d: Diagnostics, app: AppEntity?, f: FeedbackInput, origin: String, host: RunnerHost? = null): Long {
        val png = if (f.screenshot && host != null) {
            withContext(Dispatchers.Main.immediate) { runCatching { host.captureScreen() }.getOrNull() }?.let { bmp ->
                withContext(Dispatchers.Default) { java.io.ByteArrayOutputStream().also { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
            }
        } else null
        return withContext(Dispatchers.IO) {
            val related = if (f.includeLogs && app != null) {
                d.query(appId = app.id, minSeverity = "WARNING", limit = 30).filter { !it.isFeedback }.map { it.id }
            } else emptyList()
            val context = JSONObject().put("priority", f.priority).put("origin", origin).apply {
                f.screen?.let { put("screen", it) }; f.steps?.let { put("steps", it) }
                f.expected?.let { put("expected", it) }; f.observed?.let { put("observed", it) }
                f.rating?.let { put("rating", it) }
                if (related.isNotEmpty()) put("relatedRecords", JSONArray(related))
                if (png != null) put("screenshot", true)
            }
            d.recordNow(
                app, if (f.priority == "critical") "CRITICAL" else if (f.priority == "high") "WARNING" else "INFO",
                Diagnostics.FEEDBACK, origin, f.summary(),
                code = f.type, title = f.title.ifBlank { null }, context = context,
            ).also { rid -> if (png != null) d.saveAttachment(app?.id ?: "", rid, png) }
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["feedback.send"] = BridgeMethod { ctx, p -> send(ctx, FeedbackInput.from(p), "app") }

        // Formulário nativo do Quil (o usuário escreve; o app só pode sugerir o texto inicial).
        m["feedback.open"] = BridgeMethod { ctx, p ->
            diagnostics(ctx)
            val prefill = FeedbackInput.from(p.optJSONObject("prefill") ?: JSONObject(), lenient = true)
            val written = withContext(Dispatchers.Main.immediate) { ctx.services.host.openFeedback(ctx.app.name, prefill) }
                ?: return@BridgeMethod JSONObject().put("sent", false)
            send(ctx, written, "dialog")
        }

        m["errors.report"] = BridgeMethod { ctx, p ->
            val message = p.optString("message", "").trim()
            if (message.isEmpty()) throw BridgeException("bad_args", "Informe message")
            val severity = p.optString("severity", "ERROR").uppercase().takeIf { it in Diagnostics.SEVERITIES } ?: "ERROR"
            val auto = p.optBoolean("auto", false)
            val name = p.optString("name", "").take(80).ifBlank { null }
            val context = (p.optJSONObject("context") ?: JSONObject()).let { c ->
                if (c.toString().length > 8_000) throw BridgeException("too_large", "context: até 8 KB")
                JSONObject(c.toString()).apply {
                    if (p.has("column")) put("column", p.optInt("column"))
                    p.optString("kind", "").takeIf { it.isNotEmpty() }?.let { put("kind", it.take(40)) }
                    p.optString("url", "").takeIf { it.isNotEmpty() }?.let { put("page", shortFile(it)) }
                }
            }
            val kind = p.optString("kind", "")
            if (auto && (kind == "error" || kind == "unhandledrejection")) {
                // o mesmo erro também chega pelo console do WebView: a central junta os dois
                diagnostics(ctx).recordUncaught(
                    ctx.app, "sdk", message, name, p.optString("stack", "").take(16_000).ifBlank { null }, shortFile(p.optString("file", "")),
                    if (p.has("line") && !p.isNull("line")) p.optInt("line") else null, context.takeIf { it.length() > 0 },
                )
                return@BridgeMethod JSONObject()
            }
            diagnostics(ctx).record(
                ctx.app, severity, "error", if (auto) "js" else "app",
                if (name != null && !message.startsWith(name)) "$name: $message" else message,
                code = p.optString("code", "").take(120).ifBlank { name }, title = p.optString("title", "").take(200).ifBlank { null },
                stack = p.optString("stack", "").take(16_000).ifBlank { null }, file = shortFile(p.optString("file", "")),
                line = if (p.has("line") && !p.isNull("line")) p.optInt("line") else null,
                operationId = p.optString("operationId", "").take(120).ifBlank { null }, context = context.takeIf { it.length() > 0 },
            )
            JSONObject()
        }

        m["logs.write"] = BridgeMethod { ctx, p ->
            val level = LEVELS[p.optString("level", "info").lowercase()] ?: throw BridgeException("bad_args", "level: ${LEVELS.keys.joinToString()}")
            val message = p.optString("message", "").trim()
            if (message.isEmpty()) throw BridgeException("bad_args", "Informe message")
            val data = when (val v = p.opt("data")) {
                null, JSONObject.NULL -> null
                is JSONObject -> v
                else -> JSONObject().put("value", v)
            }
            if (data != null && data.toString().length > 8_000) throw BridgeException("too_large", "data: até 8 KB")
            diagnostics(ctx).record(
                ctx.app, level, if (Diagnostics.severityRank(level) >= Diagnostics.severityRank("ERROR")) "error" else "log", "app",
                message, code = p.optString("code", "").take(120).ifBlank { null }, context = data,
                operationId = p.optString("operationId", "").take(120).ifBlank { null },
            )
            JSONObject()
        }

        // O app lê os PRÓPRIOS registros (para mostrar "problemas conhecidos", por exemplo). Nunca os de outro app.
        m["diagnostics.list"] = BridgeMethod { ctx, p ->
            val cats = p.optJSONArray("categories")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
            val states = p.optJSONArray("states")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }
            val min = p.optString("minSeverity", "").uppercase().takeIf { it in Diagnostics.SEVERITIES }
            val list = withContext(Dispatchers.IO) {
                diagnostics(ctx).query(ctx.app.id, cats, min, states, p.optString("text", "").take(200), p.optInt("limit", 100).coerceIn(1, 500))
            }
            JSONObject().put("records", JSONArray(list.map { it.toJson() }))
        }

        m["diagnostics.summary"] = BridgeMethod { ctx, _ -> withContext(Dispatchers.IO) { diagnostics(ctx).counts(ctx.app.id) } }

        m["diagnostics.notes"] = BridgeMethod { ctx, _ ->
            val notes = withContext(Dispatchers.IO) { diagnostics(ctx).notes(ctx.app.id) }
            JSONObject().put("versions", JSONArray(notes.map { JSONObject().put("appVersion", it.appVersion).put("imported", it.imported).put("notes", it.json) }))
        }
    }
}
