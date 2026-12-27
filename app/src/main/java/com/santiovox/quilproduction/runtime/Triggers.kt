package com.santiovox.quilproduction.runtime

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PersistableBundle
import com.santiovox.quilproduction.container
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.zip.CRC32

/**
 * Gatilhos: uma tarefa que dispara quando algo ACONTECE no aparelho, com o app (e o Quil) fechado. `scheduler.set(id, {when: 'charging', ...})`.
 * Só entram os acontecimentos que o Android entrega a um app fechado:
 *  - `charging`, `internet`, `unmetered`: JobScheduler espera a condição. Depois de disparar, a tarefa só vale de novo quando a condição
 *    acabar (ou a rede for outra), o que é conferido a cada 15 minutos: não repete enquanto o aparelho continua na tomada.
 *    `registerNetworkCallback` com PendingIntent não serve: o Android o descarta depois do primeiro aviso.
 *  - `bluetooth`: aparelho pareado conectou (transmissão liberada pelo Android para apps fechados); `device` filtra por nome ou endereço.
 *  - `boot`: o aparelho ligou.
 * Fone com fio, tela e lugar ficam de fora: o Android não avisa um app fechado, ou exige localização o tempo todo.
 */
object Triggers {
    val EVENTS = listOf("charging", "internet", "unmetered", "bluetooth", "boot")
    private val WATCHED = setOf("charging", "internet", "unmetered")
    const val MIN_COOLDOWN_MS = 60_000L

    fun parse(p: JSONObject): JSONObject {
        val o = p.optJSONObject("when") ?: JSONObject().put("event", p.optString("when"))
        val event = o.optString("event")
        if (event !in EVENTS) throw BridgeException("bad_args", "when: ${EVENTS.joinToString()}")
        return JSONObject().put("event", event).put("device", o.optString("device").trim().take(60)).put("once", o.optBoolean("once"))
            .put("cooldownMs", o.optLong("cooldownMs", 15 * 60_000L).coerceIn(MIN_COOLDOWN_MS, 7 * 86_400_000L))
    }

    internal fun jobId(key: String) = (CRC32().apply { update(("gatilho:$key").toByteArray()) }.value.toInt() and 0x3fffffff) or 0x40000000

    /** A condição já vale quando a tarefa é criada? Então o que conta é a PRÓXIMA vez. */
    fun arm(c: Context, key: String, job: JSONObject) {
        val event = job.getJSONObject("when").getString("event")
        if (event in WATCHED) watch(c, key, event, waitGone = active(c, event), network = network(c))
    }

    fun missing(c: Context, key: String, job: JSONObject) = job.getJSONObject("when").getString("event") in WATCHED && c.getSystemService(JobScheduler::class.java).getPendingJob(jobId(key)) == null

    fun disarm(c: Context, key: String) = c.getSystemService(JobScheduler::class.java).cancel(jobId(key))

    internal fun network(c: Context): Long = c.getSystemService(ConnectivityManager::class.java).activeNetwork?.networkHandle ?: 0

    internal fun active(c: Context, event: String): Boolean {
        if (event == "charging") return (c.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).isCharging
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && (event != "unmetered" || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    }

    internal fun watch(c: Context, key: String, event: String, waitGone: Boolean, network: Long) {
        val b = JobInfo.Builder(jobId(key), ComponentName(c, TriggerJobService::class.java))
            .setExtras(PersistableBundle().apply { putString("key", key); putString("event", event); putBoolean("gone", waitGone); putLong("network", network) })
        when {
            waitGone -> b.setMinimumLatency(Scheduler.MIN_REPEAT_MS).setOverrideDeadline(2 * Scheduler.MIN_REPEAT_MS)
            event == "charging" -> b.setRequiresCharging(true)
            event == "unmetered" -> b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            else -> b.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
        }
        // o Android aceita no máximo 150 trabalhos por app: a recusa precisa chegar a quem pediu
        val ok = runCatching { c.getSystemService(JobScheduler::class.java).schedule(b.build()) == JobScheduler.RESULT_SUCCESS }.getOrDefault(false)
        if (!ok) throw BridgeException("limit_reached", "O Android recusou mais um gatilho: há tarefas demais no Quil")
    }

    /** O acontecimento veio: dispara se o intervalo mínimo já passou. */
    suspend fun happened(c: Context, key: String, detail: String = "") {
        val job = Scheduler.load(c).optJSONObject(key) ?: run { disarm(c, key); return }
        val w = job.optJSONObject("when") ?: return
        if (System.currentTimeMillis() - job.optLong("lastFired") < w.optLong("cooldownMs", MIN_COOLDOWN_MS)) return
        Scheduler.fireTrigger(c, key, w.getString("event") + if (detail.isEmpty()) "" else ": $detail")
    }

    /** Todos os gatilhos de um acontecimento (aparelho ligou, Bluetooth conectou). */
    suspend fun broadcast(c: Context, event: String, name: String = "", address: String = "") {
        val all = Scheduler.load(c)
        for (k in all.keys().asSequence().toList()) {
            val w = all.optJSONObject(k)?.optJSONObject("when") ?: continue
            if (w.optString("event") != event) continue
            val wanted = w.optString("device")
            if (wanted.isNotEmpty() && !wanted.equals(address, true) && !name.contains(wanted, true)) continue
            happened(c, k, name)
        }
    }
}

class TriggerJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val key = params.extras.getString("key") ?: return false
        val event = params.extras.getString("event") ?: return false
        val before = params.extras.getLong("network")
        val gone = params.extras.getBoolean("gone")
        val app = applicationContext
        container.appScope.launch {
            val active = Triggers.active(app, event)
            val network = Triggers.network(app)
            // esperando a condição acabar: outra rede também conta como "apareceu uma rede"
            val fire = active && (!gone || (event != "charging" && network != before))
            try { if (fire) Triggers.happened(app, key) } finally {
                // devolve ANTES de reagendar: o mesmo número de trabalho interromperia este
                jobFinished(params, false)
                if (Scheduler.load(app).optJSONObject(key)?.has("when") == true) runCatching { Triggers.watch(app, key, event, waitGone = active, network = network) }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters) = false
}

class TriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        val app = context.applicationContext
        val pending = goAsync()
        app.container.appScope.launch {
            try {
                @Suppress("DEPRECATION") val d = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                val name = try { d?.name } catch (_: SecurityException) { null } // o Android pode ter retirado o acesso a aparelhos próximos
                Triggers.broadcast(app, "bluetooth", name.orEmpty(), d?.address.orEmpty())
            } finally { pending.finish() }
        }
    }
}
