package com.santiovox.quilproduction.runtime

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.launch
import org.json.JSONObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/**
 * Agendamentos que valem com o app fechado: notificações, scripts (JavaScript isolado, ou Python/Node nativos desde a
 * 4.4.0, sem o Termux) e, para apps antigos com o Termux, um comando no Termux. Usa
 * AlarmManager sem alarme exato: o Android pode atrasar minutos (ou mais, em modo de economia). Persistidos em
 * `files/schedules.json` e recriados depois de reiniciar o aparelho ou atualizar o Quil.
 */
object Scheduler {
    private const val FILE = "schedules.json"
    const val MAX_PER_APP = 50
    const val MIN_REPEAT_MS = 15 * 60_000L

    @Synchronized
    fun load(c: Context): JSONObject {
        val f = File(c.filesDir, FILE)
        return if (f.isFile) runCatching { JSONObject(f.readText(Charsets.UTF_8)) }.getOrElse { JSONObject() } else JSONObject()
    }

    @Synchronized
    private fun save(c: Context, o: JSONObject) {
        val f = File(c.filesDir, FILE)
        val tmp = File(c.filesDir, "$FILE.tmp")
        tmp.writeText(o.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
    }

    private fun key(appId: String, id: String) = "$appId/$id"

    internal fun pendingIntent(c: Context, k: String): PendingIntent = PendingIntent.getBroadcast(
        c, 0, Intent(c, ScheduleReceiver::class.java).setData(Uri.parse("quil-schedule://job/${Uri.encode(k)}")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun arm(c: Context, k: String, at: Long) {
        val am = c.getSystemService(AlarmManager::class.java)
        // Na hora certa só com o acesso especial "Alarmes e lembretes exatos" (Android 12+; antes, sempre). Sem ele, o
        // Android pode atrasar alguns minutos.
        val exact = com.santiovox.quilproduction.permissions.SpecialAccesses.granted(c, com.santiovox.quilproduction.permissions.SpecialAccess.EXACT_ALARM)
        try {
            if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent(c, k))
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent(c, k))
        } catch (_: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pendingIntent(c, k)) // acesso revogado entre a consulta e o pedido
        }
    }

    @Synchronized
    fun put(c: Context, appId: String, id: String, job: JSONObject) {
        val o = load(c)
        val k = key(appId, id)
        if (o.optJSONObject(k)?.has("when") == true) Triggers.disarm(c, k) // trocou de gatilho, ou de gatilho para hora marcada
        if (!o.has(k) && o.keys().asSequence().count { it.startsWith("$appId/") } >= MAX_PER_APP) {
            throw BridgeException("limit_reached", "Máximo de $MAX_PER_APP agendamentos por app")
        }
        o.put(k, job.put("appId", appId).put("id", id))
        save(c, o)
        if (job.has("when")) {
            c.getSystemService(AlarmManager::class.java).cancel(pendingIntent(c, k))
            try { Triggers.arm(c, k, job) } catch (e: BridgeException) { o.remove(k); save(c, o); throw e }
        } else arm(c, k, job.getLong("at"))
    }

    @Synchronized
    fun remove(c: Context, appId: String, id: String): Boolean {
        val o = load(c)
        val k = key(appId, id)
        c.getSystemService(AlarmManager::class.java).cancel(pendingIntent(c, k))
        if (o.optJSONObject(k)?.has("when") == true) Triggers.disarm(c, k)
        val had = o.remove(k) != null
        if (had) save(c, o)
        return had
    }

    fun list(c: Context, appId: String): List<JSONObject> {
        val o = load(c)
        return o.keys().asSequence().filter { it.startsWith("$appId/") }.map { o.getJSONObject(it) }.sortedBy { it.optLong("at") }.toList()
    }

    @Synchronized
    fun removeApp(c: Context, appId: String) {
        list(c, appId).forEach { remove(c, appId, it.getString("id")) }
    }

    @Synchronized
    fun rearmAll(c: Context) {
        val o = load(c)
        val now = System.currentTimeMillis()
        o.keys().asSequence().toList().forEach { k ->
            val job = o.getJSONObject(k)
            if (job.has("when")) runCatching { Triggers.arm(c, k, job) } else arm(c, k, maxOf(job.optLong("at"), now + 5_000))
        }
    }

    /**
     * O Android apaga os alarmes sem avisar numa parada forçada e quando o acesso a alarmes exatos é retirado (e aí encerra o Quil): a cada início o que
     * falta volta. Os atrasados ([overdue]) só depois de o disparo que talvez tenha acordado o Quil terminar, para não rodar duas vezes.
     */
    @Synchronized
    fun heal(c: Context, overdue: Boolean) {
        val o = load(c); val now = System.currentTimeMillis()
        o.keys().asSequence().toList().forEach { k ->
            val job = o.getJSONObject(k)
            runCatching {
                if (job.has("when")) { if (!overdue && Triggers.missing(c, k, job)) Triggers.arm(c, k, job) }
                else if (overdue == (job.optLong("at") <= now)) arm(c, k, maxOf(job.optLong("at"), now + 5_000))
            }
        }
    }

    /** Condições conferidas na hora do disparo; se não valerem, tenta de novo mais tarde. */
    private fun conditionsOk(c: Context, job: JSONObject): Boolean {
        if (job.optBoolean("requireCharging")) {
            if (!(c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).isCharging) return false
        }
        if (job.optBoolean("requireNetwork") || job.optBoolean("requireUnmetered")) {
            val cm = c.getSystemService(ConnectivityManager::class.java)
            val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
            // "validated" = o Android confirmou que há internet de verdade (não só Wi-Fi conectado).
            if (job.optBoolean("requireNetwork") && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return false
            if (job.optBoolean("requireUnmetered") && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) return false
        }
        return true
    }

    /**
     * Um agendamento dispara com o app fechado, quando respostas "só desta vez" já não existem: só vale o que está
     * salvo como "sempre". Devolve o que falta.
     */
    fun missingPermanent(needed: List<QuilPermission>, stateOf: (QuilPermission) -> PermState): List<QuilPermission> =
        needed.filter { stateOf(it) != PermState.ALLOW }

    /**
     * Roda AGORA o script de um agendamento, sem mexer no horário dele (botão de widget com `run`). O script recebe `input.action` com o botão.
     * As mesmas conferências do disparo normal valem: permissão salva e app instalado.
     */
    suspend fun runNow(c: Context, appId: String, id: String, action: String, text: String? = null): Boolean {
        val k = key(appId, id)
        val job = load(c).optJSONObject(k)?.takeIf { it.has("script") } ?: return false.also { c.container.audit.log(appId, "schedule", "botão sem efeito: não há agendamento «$id» com script") }
        if (c.container.repository.get(appId)?.stateOf(QuilPermission.SCHEDULE) != PermState.ALLOW) return false
        ScheduleLog.started(c, k, if (action.isEmpty()) "manual" else "botão: ${action.take(60)}", 0)
        ScriptJobs.enqueue(c, k, JSONObject(job.toString()).put("action", action.take(60)).apply { if (text != null) put("text", text) })
        return true
    }

    /** Executa um agendamento (chamado pelo receptor). A permissão é conferida de novo AGORA. */
    suspend fun fire(c: Context, k: String) {
        val job = load(c).optJSONObject(k) ?: return
        val appId = job.optString("appId")
        val id = job.optString("id")
        val container = c.container
        val app = container.repository.get(appId)
        if (app == null) { remove(c, appId, id); return }
        if (app.stateOf(QuilPermission.SCHEDULE) != PermState.ALLOW) {
            container.audit.log(appId, "schedule", "$id ignorado: permissão revogada")
            ScheduleLog.skipped(c, k, "a permissão de agendar foi tirada do app")
            return
        }
        val now = System.currentTimeMillis()
        if (!conditionsOk(c, job)) {
            ScheduleLog.skipped(c, k, waitingFor(c, job), now + MIN_REPEAT_MS)
            // a hora marcada original fica guardada: o atraso contado é o que o usuário sente
            put(c, appId, id, job.put("planned", job.optLong("planned", job.optLong("at"))).put("at", now + MIN_REPEAT_MS))
            return
        }
        ScheduleLog.started(c, k, "horário", job.optLong("planned", job.optLong("at")), now)
        deliver(c, app, k, job)
        container.audit.log(appId, "schedule", "$id executado")
        val repeat = job.optLong("repeat", 0)
        if (repeat >= MIN_REPEAT_MS) {
            var next = job.optLong("planned", job.optLong("at")) + repeat
            job.remove("planned")
            while (next <= now) next += repeat
            put(c, appId, id, job.put("at", next))
        } else {
            remove(c, appId, id)
        }
    }

    /** Um gatilho aconteceu ([Triggers]). As mesmas conferências do horário valem AGORA. */
    internal suspend fun fireTrigger(c: Context, k: String, cause: String) {
        val job = load(c).optJSONObject(k) ?: return
        val appId = job.optString("appId"); val id = job.optString("id")
        val app = c.container.repository.get(appId)
        if (app == null) { remove(c, appId, id); return }
        if (app.stateOf(QuilPermission.SCHEDULE) != PermState.ALLOW) { ScheduleLog.skipped(c, k, "a permissão de agendar foi tirada do app"); return }
        if (!conditionsOk(c, job)) { ScheduleLog.skipped(c, k, waitingFor(c, job)); return }
        ScheduleLog.started(c, k, cause, 0)
        deliver(c, app, k, JSONObject(job.toString()).put("action", cause))
        c.container.audit.log(appId, "schedule", "$id executado ($cause)")
        if (job.getJSONObject("when").optBoolean("once")) remove(c, appId, id) else markFired(c, k)
    }

    /** Só anota a hora: rearmar aqui criaria um laço (registrar a rede de novo dispara na hora se ela já existe). */
    @Synchronized
    private fun markFired(c: Context, k: String) {
        val o = load(c)
        o.optJSONObject(k)?.put("lastFired", System.currentTimeMillis()) ?: return
        save(c, o)
    }

    /** O que falta para a tarefa poder rodar, em palavras. */
    private fun waitingFor(c: Context, job: JSONObject): String {
        if (job.optBoolean("requireCharging") && !(c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).isCharging) return "esperando o carregador"
        return if (job.optBoolean("requireUnmetered")) "esperando uma rede sem limite de dados (Wi-Fi)" else "esperando internet"
    }

    private fun deliver(c: Context, app: com.santiovox.quilproduction.data.AppEntity, k: String, job: JSONObject) {
        val container = c.container
        val appId = app.id; val id = job.optString("id")
        job.optJSONObject("notification")?.let { n ->
            if (app.stateOf(QuilPermission.NOTIFICATIONS) == PermState.ALLOW) {
                runCatching { container.notifier.show(app, n.optString("title"), n.optString("body"), "schedule:$id") }
                    .onFailure { container.audit.log(appId, "schedule", "$id sem notificação: ${it.message}") }
            } else container.audit.log(appId, "schedule", "$id sem notificação: permissão não está como Permitir")
        }
        // V5: comandos agendados do app Termux (versões antigas) não rodam mais: o Quil não chama outro app.
        if (job.has("termux")) container.audit.log(appId, "schedule", "$id: comando do app Termux ignorado (use script com engine python, node ou js)")
        if (job.has("script")) ScriptJobs.enqueue(c, k, job)
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val k = intent.data?.lastPathSegment ?: return
        val pending = goAsync()
        context.container.appScope.launch {
            try { Scheduler.fire(context.applicationContext, k) } finally { pending.finish() }
        }
    }
}

/** Recria os alarmes depois de reiniciar o aparelho, atualizar o Quil ou ganhar o acesso a alarmes exatos. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED")) return
        runCatching { Scheduler.rearmAll(context.applicationContext) }
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            val pending = goAsync()
            context.container.appScope.launch { try { Triggers.broadcast(context.applicationContext, "boot") } finally { pending.finish() } }
        }
    }
}

object SchedulerModule {
    private val ID = Regex("[A-Za-z0-9_.-]{1,64}")

    private fun id(p: JSONObject) = p.optString("id", "").also { if (!ID.matches(it)) throw BridgeException("bad_args", "id: letras, números, ponto, _ e - (até 64)") }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["scheduler.set"] = BridgeMethod(QuilPermission.SCHEDULE) { ctx, p ->
            val id = id(p)
            val now = System.currentTimeMillis()
            val trigger = if (p.has("when")) Triggers.parse(p) else null
            if (trigger != null && (p.has("at") || p.has("inMs") || p.has("repeat"))) throw BridgeException("bad_args", "Use when OU at/inMs/repeat, não os dois")
            if (trigger?.optString("event") == "bluetooth" && android.os.Build.VERSION.SDK_INT >= 31) {
                NetAccess.need(ctx, QuilPermission.BLUETOOTH)
                if (!ctx.services.host.requestPermissions(listOf("android.permission.BLUETOOTH_CONNECT"), true)) throw BridgeException("android_permission_denied", "Permissão de Bluetooth negada no Android")
            }
            val at = when {
                trigger != null -> 0L
                p.has("at") -> p.optLong("at")
                p.has("inMs") -> now + p.optLong("inMs")
                else -> throw BridgeException("bad_args", "Informe at (ms), inMs ou when (gatilho)")
            }
            if (trigger == null && (at < now - 1000 || at > now + 3L * 366 * 86_400_000L)) throw BridgeException("bad_args", "Horário no passado ou longe demais")
            val repeat = p.optLong("repeat", 0)
            if (repeat != 0L && repeat < Scheduler.MIN_REPEAT_MS) throw BridgeException("bad_args", "repeat mínimo: 15 minutos")
            val job = (if (trigger != null) JSONObject().put("at", 0L).put("when", trigger) else JSONObject().put("at", maxOf(at, now + 5_000))).put("repeat", repeat)
                .put("requireCharging", p.optBoolean("requireCharging")).put("requireUnmetered", p.optBoolean("requireUnmetered"))
                .put("requireNetwork", p.optBoolean("requireNetwork"))
            val needed = mutableListOf(QuilPermission.SCHEDULE)
            p.optJSONObject("notification")?.let {
                NetAccess.need(ctx, QuilPermission.NOTIFICATIONS)
                needed += QuilPermission.NOTIFICATIONS
                if (android.os.Build.VERSION.SDK_INT >= 33 && !ctx.services.host.requestPermissions(listOf(android.Manifest.permission.POST_NOTIFICATIONS), true)) {
                    throw BridgeException("android_permission_denied", "Permissão de notificação negada no Android")
                }
                job.put("notification", JSONObject().put("title", it.optString("title").take(80)).put("body", it.optString("body").take(400)))
            }
            if (p.has("termux")) {
                throw BridgeException(
                    "unsupported",
                    "O Quil não agenda comandos no app Termux. Use script com engine 'python' ou 'node' (motores nativos " +
                        "isolados), script em JavaScript, ou o crond do Linux com Quil.background.keepAlive(true, {afterClose: true}).",
                )
            }
            p.optJSONObject("script")?.let { s ->
                val code = s.optString("code", "")
                if (code.isBlank() || code.length > ScriptJobs.MAX_CODE_CHARS) throw BridgeException("bad_args", "script.code: até 128 mil caracteres")
                if ((s.opt("input")?.toString()?.length ?: 0) > ScriptJobs.MAX_INPUT_CHARS) throw BridgeException("too_large", "script.input grande demais")
                // engine: 'js' (padrão, isolado do WebView), 'python' ou 'node' (motores nativos isolados, 64 bits)
                val engine = s.optString("engine", "js")
                if (engine != "js") {
                    val rt = NativeJobs.runtime(engine) ?: throw BridgeException("bad_args", "script.engine: js, python ou node")
                    rt.missing(ctx.services.context)?.let { throw BridgeException("unsupported", it) }
                } else if (!IsolateRunner.isSupported(ctx.services.context)) throw BridgeException("unsupported", "Este WebView não executa scripts agendados")
                val urls = s.optJSONArray("fetch") ?: org.json.JSONArray()
                if (urls.length() > ScriptJobs.MAX_FETCH) throw BridgeException("bad_args", "fetch: até ${ScriptJobs.MAX_FETCH} endereços")
                for (i in 0 until urls.length()) {
                    val u = urls.optString(i).toHttpUrlOrNull() ?: throw BridgeException("bad_url", "URL inválida em fetch")
                    needed += NetAccess.routeFor(ctx, u.host, cleartext = u.scheme == "http").permission
                }
                job.put("script", JSONObject().put("code", code).put("input", s.opt("input") ?: JSONObject.NULL).put("fetch", urls).put("engine", engine))
            }
            if (!job.has("notification") && !job.has("termux") && !job.has("script")) {
                throw BridgeException("bad_args", "Informe notification, termux e/ou script")
            }
            val saved = ctx.services.repo.get(ctx.app.id) ?: throw BridgeException("app_not_found", "App não encontrado")
            val missing = Scheduler.missingPermanent(needed) { saved.stateOf(it) }
            if (missing.isNotEmpty()) {
                throw BridgeException(
                    "permission_not_permanent",
                    "Agendamentos disparam com o app fechado: é preciso \"Permitir sempre\" para ${missing.joinToString(", ") { it.id }}. " +
                        "Ajuste em Detalhes do app, no Quil.",
                    missing.first().id,
                )
            }
            Scheduler.put(ctx.services.context, ctx.app.id, id, job)
            ctx.audit("schedule", "$id para ${job.getLong("at")} repeat=$repeat")
            JSONObject().put("id", id).put("at", job.getLong("at"))
        }
        m["scheduler.cancel"] = BridgeMethod { ctx, p -> JSONObject().put("cancelled", Scheduler.remove(ctx.services.context, ctx.app.id, id(p))) }
        m["scheduler.cancelAll"] = BridgeMethod { ctx, _ ->
            Scheduler.removeApp(ctx.services.context, ctx.app.id)
            JSONObject()
        }
        m["scheduler.list"] = BridgeMethod { ctx, _ ->
            val arr = org.json.JSONArray()
            Scheduler.list(ctx.services.context, ctx.app.id).forEach { j ->
                ScheduleLog.list(ctx.services.context, "${ctx.app.id}/${j.optString("id")}").optJSONObject(0)?.let { j.put("last", it) }
                arr.put(j)
            }
            JSONObject().put("jobs", arr)
        }
        // o que cada tarefa fez de verdade: hora, atraso e motivo, resultado (inclusive das que já terminaram)
        m["scheduler.history"] = BridgeMethod { ctx, p -> JSONObject().put("runs", ScheduleLog.list(ctx.services.context, "${ctx.app.id}/${id(p)}")) }
        m["scheduler.runNow"] = BridgeMethod(QuilPermission.SCHEDULE) { ctx, p ->
            if (!Scheduler.runNow(ctx.services.context, ctx.app.id, id(p), "")) throw BridgeException("not_found", "Não há agendamento com script e esse id, ou a permissão não está como Permitir")
            JSONObject().put("started", true)
        }
    }
}
