package com.santiovox.quilproduction.runtime

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.util.Base64
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.CRC32

/**
 * Código agendado que roda com o app fechado, no [IsolateRunner] (processo isolado, sem rede e sem arquivos). O Quil
 * faz por ele só o que o app declarou no agendamento: busca endereços (com as permissões de rede salvas), entrega os
 * dados ao script, grava o resultado na pasta do app e mostra a notificação que o script pedir.
 */
object ScriptJobs {
    const val MAX_CODE_CHARS = 128 * 1024
    const val MAX_INPUT_CHARS = 128 * 1024
    const val MAX_FETCH = 5
    private const val MAX_FETCH_BODY = 512 * 1024
    private const val TIMEOUT_MS = 60_000L

    private fun dir(c: Context) = File(c.filesDir, "script-jobs").apply { mkdirs() }

    private fun jobId(key: String) = CRC32().apply { update(key.toByteArray()) }.value.toInt() and 0x3fffffff

    /**
     * Até o Android 11 o JobScheduler não roda nada com o aparelho em repouso: o alarme tocava na hora e o script só saía quando a pessoa pegava o aparelho
     * (medido no Android 9 em 24/12/2026). Com a tela apagada, ele roda aqui mesmo, sob a notificação de segundo plano. Do 12 em diante existe o trabalho "expresso".
     */
    private fun runAwake(c: Context, job: JSONObject, file: File): Boolean {
        if (Build.VERSION.SDK_INT >= 31 || c.getSystemService(android.os.PowerManager::class.java).isInteractive) return false
        val keeper = c.container.keeper; val hold = "${job.optString("appId")}:hora:${job.optString("id")}"
        if (!keeper.acquire(hold, "Tarefa agendada")) return false // sem licença para abrir o serviço agora: fica com o JobScheduler
        c.container.appScope.launch {
            try { kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) { execute(c, file) } } finally { file.delete(); keeper.release(hold) }
        }
        return true
    }

    /** Guarda uma cópia do agendamento e pede ao Android para executá-la agora (JobScheduler, até ~10 min). */
    fun enqueue(c: Context, key: String, job: JSONObject) {
        val id = jobId(key)
        val file = File(dir(c), "$id.json"); file.writeText(job.toString(), Charsets.UTF_8)
        if (runAwake(c, job, file)) return
        val extras = PersistableBundle().apply { putString("file", "$id.json") }
        val builder = JobInfo.Builder(id, ComponentName(c, ScriptJobService::class.java)).setExtras(extras)
        if (Build.VERSION.SDK_INT >= 31) builder.setExpedited(true) else builder.setOverrideDeadline(0)
        val scheduler = c.getSystemService(JobScheduler::class.java)
        if (scheduler.schedule(builder.build()) != JobScheduler.RESULT_SUCCESS) {
            // Sem vaga para trabalho "expresso": agenda normal.
            scheduler.schedule(JobInfo.Builder(id, ComponentName(c, ScriptJobService::class.java)).setExtras(extras).setOverrideDeadline(0).build())
        }
    }

    suspend fun execute(c: Context, file: File) {
        val job = withContext(Dispatchers.IO) { runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() } ?: return
        val appId = job.optString("appId")
        val id = job.optString("id")
        val container = c.container
        val app = container.repository.get(appId) ?: return
        if (app.stateOf(QuilPermission.SCHEDULE) != PermState.ALLOW) {
            container.audit.log(appId, "schedule", "$id: script ignorado (permissão revogada)")
            return
        }
        val script = job.getJSONObject("script")
        val result = JSONObject().put("id", id).put("at", System.currentTimeMillis())
        val startedAt = android.os.SystemClock.elapsedRealtime()
        try {
            val fetched = JSONArray()
            val urls = script.optJSONArray("fetch") ?: JSONArray()
            for (i in 0 until minOf(urls.length(), MAX_FETCH)) fetched.put(fetch(c, app, urls.getString(i)))
            val outputFile = resultFile(c, appId, id)
            val previous = withContext(Dispatchers.IO) {
                if (outputFile.isFile) runCatching { JSONObject(outputFile.readText(Charsets.UTF_8)).opt("result") }.getOrNull() else null
            }
            val input = JSONObject().put("data", script.opt("input") ?: JSONObject.NULL).put("fetched", fetched)
                .put("previous", previous ?: JSONObject.NULL).put("now", System.currentTimeMillis())
                .put("action", job.opt("action") ?: JSONObject.NULL).put("text", job.opt("text") ?: JSONObject.NULL)
            val engine = script.optString("engine", "js")
            val value: Any?
            if (engine == "python" || engine == "node") {
                // motor nativo isolado (substitui o comando agendado do Termux)
                val out = NativeJobs.run(c, app, engine, script.getString("code"), input)
                value = out.opt("result")
                result.put("ok", out.optBoolean("ok")).put("result", value).put("stdout", out.optString("stdout"))
                    .put("stderr", out.optString("stderr")).put("ms", out.optLong("ms")).put("exitCode", out.optInt("exitCode"))
                    .put("engine", engine)
                if (!out.optBoolean("ok")) {
                    container.diagnostics.record(app, "ERROR", "runtime", engine, out.optString("stderr").trim().lineSequence().lastOrNull { it.isNotBlank() }
                        ?.take(400) ?: "agendamento $id terminou com código ${out.optInt("exitCode")}", code = "schedule_exit_${out.optInt("exitCode")}",
                        stack = out.optString("stderr").takeLast(8_000), operationId = "schedule:$id")
                }
            } else {
                val out = IsolateRunner.run(c, IsolateRequest(script = script.getString("code"), input = input, timeoutMs = TIMEOUT_MS, memoryMb = 64))
                value = out.opt("result")
                result.put("ok", true).put("result", value).put("stdout", out.optString("stdout").take(20_000))
                    .put("stderr", out.optString("stderr").take(20_000)).put("ms", out.optLong("ms"))
            }
            val note = (value as? JSONObject)?.optJSONObject("notify")
            if (note != null) {
                if (app.stateOf(QuilPermission.NOTIFICATIONS) == PermState.ALLOW) {
                    container.notifier.show(app, note.optString("title").take(80), note.optString("body").take(400), "schedule:$id")
                } else result.put("notice", "notificação não mostrada: permissão não está como Permitir")
            }
            // `return {widget: {...}}` (ou uma lista): o script atualiza widgets com o app fechado
            (value as? JSONObject)?.opt("widget")?.let { w ->
                if (app.stateOf(QuilPermission.WIDGETS) != PermState.ALLOW) result.put("notice", "widget não atualizado: permissão não está como Permitir")
                else (w as? JSONArray ?: JSONArray().put(w)).let { a -> for (i in 0 until minOf(a.length(), WidgetSpec.MAX_NAMES)) a.optJSONObject(i)?.let { WidgetStore.publish(c, appId, WidgetSpec.parse(it, app.name)) } }
            }
            container.audit.log(appId, "schedule", "$id: script executado")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val code = (e as? BridgeException)?.code ?: (e as? NetException)?.code ?: "internal"
            result.put("ok", false).put("error", JSONObject().put("code", code).put("message", e.message?.take(500) ?: e.javaClass.simpleName))
            container.audit.log(appId, "schedule", "$id: script falhou ($code)")
        }
        withContext(Dispatchers.IO) {
            val failure = if (result.optBoolean("ok")) null else result.optJSONObject("error")?.optString("message") ?: result.optString("stderr").trim().lineSequence().lastOrNull { it.isNotBlank() } ?: "falhou"
            runCatching { ScheduleLog.finished(c, "$appId/$id", failure == null, android.os.SystemClock.elapsedRealtime() - startedAt, failure) }
            val out = resultFile(c, appId, id)
            out.parentFile?.mkdirs()
            out.writeText(result.toString(), Charsets.UTF_8)
        }
    }

    /** Resultado do último disparo, na pasta privada do app: `jobs/<id>.json`. */
    fun resultFile(c: Context, appId: String, id: String): File = File(c.container.repository.dataDir(appId), "jobs/$id.json")

    /** Busca com as permissões SALVAS do app (não há como perguntar com o app fechado). */
    private suspend fun fetch(c: Context, app: AppEntity, url: String): JSONObject = withContext(Dispatchers.IO) {
        val out = JSONObject().put("url", url)
        try {
            val parsed = url.toHttpUrlOrNull() ?: throw NetException("bad_url", "URL inválida")
            val http = c.container.http
            val loopback = NetAccess.isLoopbackHost(parsed.host)
            val classes = if (loopback) emptySet() else http.classify(parsed.host)
            if (!loopback && (classes.size != 1 || NetClass.NEVER in classes)) throw NetException("network_blocked", NativeHttp.BLOCKED_MESSAGE)
            val permission = when {
                loopback -> QuilPermission.NETWORK_LOOPBACK
                NetClass.PUBLIC in classes -> QuilPermission.NETWORK_INTERNET
                else -> QuilPermission.NETWORK_LOCAL
            }
            if (app.stateOf(permission) != PermState.ALLOW) throw NetException("permission_denied", "Permissão '${permission.id}' não está como Permitir")
            val policy = NetPolicy(
                allowPublic = app.stateOf(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW,
                allowLan = app.stateOf(QuilPermission.NETWORK_LOCAL) == PermState.ALLOW,
                allowLoopback = loopback,
            )
            val r = http.fetch(HttpRequestSpec(url, timeoutMs = 20_000), policy)
            val text = r.body.size <= MAX_FETCH_BODY
            val body = if (r.body.size > MAX_FETCH_BODY) r.body.copyOf(MAX_FETCH_BODY) else r.body
            out.put("status", r.status).put("truncated", !text).put("body", body.toString(Charsets.UTF_8))
                .put("headers", JSONObject(r.headers)).put("base64", Base64.encodeToString(body.copyOf(minOf(body.size, 64 * 1024)), Base64.NO_WRAP))
        } catch (e: NetException) {
            out.put("error", JSONObject().put("code", e.code).put("message", e.message))
        }
        out
    }
}

class ScriptJobService : JobService() {
    private val running = java.util.concurrent.ConcurrentHashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        val name = params.extras.getString("file") ?: return false
        val file = File(File(filesDir, "script-jobs"), name)
        running[params.jobId] = container.appScope.launch {
            try {
                ScriptJobs.execute(applicationContext, file)
            } finally {
                file.delete()
                running.remove(params.jobId)
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return false
    }
}
