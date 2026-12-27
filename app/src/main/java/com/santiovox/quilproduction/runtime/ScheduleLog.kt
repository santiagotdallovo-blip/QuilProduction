package com.santiovox.quilproduction.runtime

import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.permissions.SpecialAccesses
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * M-14: o que cada tarefa em segundo plano fez de verdade. Última execução, quanto atrasou, por quê e se deu certo; até [MAX] registros por
 * tarefa. O Android atrasa tarefas para poupar bateria e o app fechado não tem como contar isso: sem este registro, "não rodou" não tem causa.
 */
object ScheduleLog {
    const val MAX = 20
    private const val LATE_MS = 60_000L

    /** Situação do aparelho no disparo; função pura para o texto do motivo ser testável. */
    class Conditions(val dozing: Boolean, val powerSave: Boolean, val bucket: Int, val unrestricted: Boolean, val exactAllowed: Boolean, val bootedAfterPlan: Boolean)

    fun reason(delayMs: Long, c: Conditions): String? = when {
        delayMs < LATE_MS -> null
        c.bootedAfterPlan -> "o aparelho estava desligado ou reiniciando na hora marcada"
        c.dozing -> "o Android estava em repouso (tela apagada e parado) e juntou as tarefas"
        c.bucket >= 45 -> "o Android restringiu o Quil por falta de uso"
        c.bucket >= 40 -> "o Quil é pouco usado e o Android adia as tarefas dele"
        c.powerSave -> "a economia de energia estava ligada"
        !c.exactAllowed -> "sem o acesso \"Alarmes e lembretes exatos\", o Android escolhe o momento"
        !c.unrestricted -> "a otimização de bateria está ligada para o Quil"
        else -> "o Android adiou sem dizer o motivo"
    }

    private fun conditions(c: Context, planned: Long, now: Long): Conditions {
        val power = c.getSystemService(PowerManager::class.java)
        val bucket = if (Build.VERSION.SDK_INT >= 28) runCatching { c.getSystemService(UsageStatsManager::class.java).appStandbyBucket }.getOrDefault(0) else 0
        return Conditions(
            dozing = power.isDeviceIdleMode, powerSave = power.isPowerSaveMode, bucket = bucket,
            unrestricted = SpecialAccesses.granted(c, SpecialAccess.BATTERY), exactAllowed = SpecialAccesses.granted(c, SpecialAccess.EXACT_ALARM),
            bootedAfterPlan = now - SystemClock.elapsedRealtime() > planned,
        )
    }

    private fun store(c: Context) = Notifier.LockedJson(File(c.filesDir, "schedule-log.json"))

    private fun add(c: Context, key: String, entry: JSONObject) = store(c).update { root ->
        val old = root.optJSONArray(key) ?: JSONArray()
        val next = JSONArray().put(entry)
        for (i in 0 until minOf(old.length(), MAX - 1)) next.put(old.get(i))
        root.put(key, next); Unit
    }

    /** Uma execução começou. [planned] = hora marcada (0 = gatilho ou botão, sem hora). */
    fun started(c: Context, key: String, cause: String, planned: Long, now: Long = System.currentTimeMillis()) {
        val delay = if (planned > 0) (now - planned).coerceAtLeast(0) else 0
        val why = if (planned > 0) reason(delay, conditions(c, planned, now)) else null
        add(c, key, JSONObject().put("at", now).put("cause", cause).put("status", "ok").apply {
            if (planned > 0) put("planned", planned).put("delayMs", delay)
            if (why != null) put("delayReason", why)
        })
    }

    /** Não rodou agora: condição não atendida, permissão tirada. Avisos iguais seguidos viram um só. */
    fun skipped(c: Context, key: String, why: String, retryAt: Long? = null) = store(c).update { root ->
        val list = root.optJSONArray(key) ?: JSONArray().also { root.put(key, it) }
        val last = list.optJSONObject(0)
        val entry = if (last?.optString("status") == "waiting" && last.optString("why") == why) last.put("times", last.optInt("times", 1) + 1)
            else JSONObject().put("status", "waiting").put("why", why).also { e ->
                val next = JSONArray().put(e); for (i in 0 until minOf(list.length(), MAX - 1)) next.put(list.get(i)); root.put(key, next)
            }
        entry.put("at", System.currentTimeMillis()); if (retryAt != null) entry.put("retryAt", retryAt)
        Unit
    }

    /** O script terminou: completa o registro mais novo. */
    fun finished(c: Context, key: String, ok: Boolean, ms: Long, error: String? = null) = store(c).update { root ->
        root.optJSONArray(key)?.optJSONObject(0)?.let { e ->
            e.put("status", if (ok) "ok" else "failed").put("ms", ms)
            if (error != null) e.put("error", error.take(300))
        }
        Unit
    }

    fun list(c: Context, key: String): JSONArray = store(c).update { it.optJSONArray(key) ?: JSONArray() }

    fun forgetApp(c: Context, appId: String) = store(c).update { root -> root.keys().asSequence().filter { it.startsWith("$appId/") }.toList().forEach { root.remove(it) } }
}
