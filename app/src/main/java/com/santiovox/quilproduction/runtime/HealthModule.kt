package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.pm.PackageManager
import android.health.connect.AggregateRecordsRequest
import android.health.connect.AggregateRecordsResponse
import android.health.connect.HealthConnectException
import android.health.connect.HealthConnectManager
import android.health.connect.ReadRecordsRequestUsingFilters
import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.DistanceRecord
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.ExerciseSessionType
import android.health.connect.datatypes.HeartRateRecord
import android.health.connect.datatypes.Metadata
import android.health.connect.datatypes.Record
import android.health.connect.datatypes.StepsRecord
import android.health.connect.datatypes.WeightRecord
import android.health.connect.datatypes.units.Length
import android.health.connect.datatypes.units.Mass
import android.os.Build
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * `Quil.health`: Conexão Saúde (Health Connect) do próprio Android 14 ou mais novo. Duas travas: a permissão do Quil
 * por app (ler/gravar) e a permissão do Android por tipo de dado. A permissão do Android é do Quil inteiro, por isso a
 * do Quil por app é conferida em toda chamada.
 */
object HealthModule {
    val TYPES = listOf("steps", "heartRate", "weight", "exercise", "distance")
    private val ANDROID_NAMES = mapOf("steps" to "STEPS", "heartRate" to "HEART_RATE", "weight" to "WEIGHT", "exercise" to "EXERCISE", "distance" to "DISTANCE")
    private val EXERCISES = listOf("walking", "running", "biking", "hiking", "swimming", "strength", "yoga", "other")

    fun androidPermission(type: String, write: Boolean) = "android.permission.health.${if (write) "WRITE" else "READ"}_${ANDROID_NAMES.getValue(type)}"

    private fun type(value: String): String = value.takeIf { it in ANDROID_NAMES } ?: throw BridgeException("bad_args", "type: ${TYPES.joinToString()}")

    private fun types(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).map { type(a.optString(it)) }

    private fun requireSupport() {
        if (Build.VERSION.SDK_INT < 34) throw BridgeException("unsupported", "O Conexão Saúde do sistema exige Android 14 ou mais novo")
    }

    private fun granted(c: Context, permission: String) = ContextCompat.checkSelfPermission(c, permission) == PackageManager.PERMISSION_GRANTED

    private suspend fun ensure(ctx: BridgeContext, permissions: List<String>) {
        if (permissions.all { granted(ctx.services.context, it) }) return
        if (!ctx.services.host.requestPermissions(permissions, true)) {
            ctx.services.host.notifyBlocked("O Android não autorizou o acesso aos dados de saúde. Libere no Conexão Saúde.", offerSettings = false)
            throw BridgeException("android_permission_denied", "Acesso aos dados de saúde negado no Android")
        }
    }

    private fun instant(p: JSONObject, key: String, fallback: Long): Instant = Instant.ofEpochMilli(p.optLong(key, fallback))

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["health.status"] = BridgeMethod { ctx, _ ->
            val available = Build.VERSION.SDK_INT >= 34
            val read = JSONArray()
            val write = JSONArray()
            if (available) TYPES.forEach { t ->
                if (granted(ctx.services.context, androidPermission(t, false))) read.put(t)
                if (granted(ctx.services.context, androidPermission(t, true))) write.put(t)
            }
            JSONObject().put("available", available).put("types", JSONArray(TYPES)).put("androidRead", read).put("androidWrite", write)
                .put("exerciseTypes", JSONArray(EXERCISES))
        }
        m["health.request"] = BridgeMethod { ctx, p ->
            requireSupport()
            val read = types(p.optJSONArray("read"))
            val write = types(p.optJSONArray("write"))
            if (read.isEmpty() && write.isEmpty()) throw BridgeException("bad_args", "Informe read e/ou write")
            if (read.isNotEmpty()) NetAccess.need(ctx, QuilPermission.HEALTH_READ)
            if (write.isNotEmpty()) NetAccess.need(ctx, QuilPermission.HEALTH_WRITE)
            val wanted = read.map { androidPermission(it, false) } + write.map { androidPermission(it, true) }
            ctx.services.host.requestPermissions(wanted, true)
            val context = ctx.services.context
            JSONObject()
                .put("read", JSONArray(read.filter { granted(context, androidPermission(it, false)) }))
                .put("write", JSONArray(write.filter { granted(context, androidPermission(it, true)) }))
        }
        m["health.read"] = BridgeMethod(QuilPermission.HEALTH_READ) { ctx, p ->
            requireSupport()
            val t = type(p.optString("type"))
            ensure(ctx, listOf(androidPermission(t, false)))
            val now = System.currentTimeMillis()
            val from = instant(p, "from", now - 7 * 86_400_000L)
            val to = instant(p, "to", now)
            if (!from.isBefore(to)) throw BridgeException("bad_args", "from precisa ser anterior a to")
            val limit = p.optInt("limit", 200).coerceIn(1, 1000)
            if (Build.VERSION.SDK_INT >= 34) {
                JSONObject().put("type", t).put("records", Platform.read(ctx.services.context, t, from, to, limit))
            } else JSONObject()
        }
        m["health.total"] = BridgeMethod(QuilPermission.HEALTH_READ) { ctx, p ->
            requireSupport()
            val t = type(p.optString("type"))
            if (t != "steps" && t != "distance") throw BridgeException("bad_args", "total: steps ou distance")
            ensure(ctx, listOf(androidPermission(t, false)))
            val now = System.currentTimeMillis()
            val from = instant(p, "from", now - 86_400_000L)
            val to = instant(p, "to", now)
            if (!from.isBefore(to)) throw BridgeException("bad_args", "from precisa ser anterior a to")
            if (Build.VERSION.SDK_INT >= 34) {
                JSONObject().put("type", t).put("total", Platform.total(ctx.services.context, t, from, to))
            } else JSONObject()
        }
        m["health.write"] = BridgeMethod(QuilPermission.HEALTH_WRITE) { ctx, p ->
            requireSupport()
            val list = p.optJSONArray("records") ?: throw BridgeException("bad_args", "records é obrigatório")
            if (list.length() == 0 || list.length() > 500) throw BridgeException("bad_args", "records: de 1 a 500")
            val items = (0 until list.length()).map { list.optJSONObject(it) ?: throw BridgeException("bad_args", "Registro inválido") }
            val used = items.map { type(it.optString("type")) }.distinct()
            ensure(ctx, used.map { androidPermission(it, true) })
            ctx.audit("health", "gravou ${items.size} registro(s): ${used.joinToString()}")
            if (Build.VERSION.SDK_INT >= 34) JSONObject().put("ids", Platform.write(ctx.services.context, items)) else JSONObject()
        }
    }

    @RequiresApi(34)
    private object Platform {
        private fun manager(c: Context) = c.getSystemService(HealthConnectManager::class.java)
            ?: throw BridgeException("unsupported", "Conexão Saúde indisponível neste aparelho")

        private suspend fun <T> await(call: (Executor, OutcomeReceiver<T, HealthConnectException>) -> Unit): T = suspendCancellableCoroutine { c ->
            try {
                call(Dispatchers.IO.asExecutor(), object : OutcomeReceiver<T, HealthConnectException> {
                    override fun onResult(result: T) { c.resume(result) }
                    override fun onError(error: HealthConnectException) {
                        c.resumeWithException(BridgeException("health_error", "Conexão Saúde (código ${error.errorCode}): ${error.message?.take(160)}"))
                    }
                })
            } catch (e: SecurityException) {
                c.resumeWithException(BridgeException("android_permission_denied", "Acesso aos dados de saúde negado no Android"))
            } catch (e: IllegalArgumentException) {
                c.resumeWithException(BridgeException("bad_args", e.message?.take(160) ?: "Registro inválido"))
            }
        }

        private fun range(from: Instant, to: Instant) = TimeInstantRangeFilter.Builder().setStartTime(from).setEndTime(to).build()

        private suspend fun <T : Record> records(c: Context, type: Class<T>, from: Instant, to: Instant, limit: Int): List<T> {
            val request = ReadRecordsRequestUsingFilters.Builder(type).setTimeRangeFilter(range(from, to)).setPageSize(limit).build()
            val response = await<android.health.connect.ReadRecordsResponse<T>> { ex, out -> manager(c).readRecords(request, ex, out) }
            return response.records
        }

        suspend fun read(c: Context, type: String, from: Instant, to: Instant, limit: Int): JSONArray {
            val out = JSONArray()
            fun base(r: Record) = JSONObject().put("id", r.metadata.id).put("source", r.metadata.dataOrigin.packageName.orEmpty())
            when (type) {
                "steps" -> records(c, StepsRecord::class.java, from, to, limit).forEach {
                    out.put(base(it).put("start", it.startTime.toEpochMilli()).put("end", it.endTime.toEpochMilli()).put("count", it.count))
                }
                "distance" -> records(c, DistanceRecord::class.java, from, to, limit).forEach {
                    out.put(base(it).put("start", it.startTime.toEpochMilli()).put("end", it.endTime.toEpochMilli()).put("meters", it.distance.inMeters))
                }
                "weight" -> records(c, WeightRecord::class.java, from, to, limit).forEach {
                    out.put(base(it).put("time", it.time.toEpochMilli()).put("kg", it.weight.inGrams / 1000.0))
                }
                "heartRate" -> records(c, HeartRateRecord::class.java, from, to, limit).forEach { r ->
                    val samples = JSONArray()
                    r.samples.forEach { s -> samples.put(JSONObject().put("time", s.time.toEpochMilli()).put("bpm", s.beatsPerMinute)) }
                    out.put(base(r).put("start", r.startTime.toEpochMilli()).put("end", r.endTime.toEpochMilli()).put("samples", samples))
                }
                else -> records(c, ExerciseSessionRecord::class.java, from, to, limit).forEach {
                    out.put(
                        base(it).put("start", it.startTime.toEpochMilli()).put("end", it.endTime.toEpochMilli())
                            .put("exercise", exerciseName(it.exerciseType)).put("title", it.title?.toString() ?: JSONObject.NULL),
                    )
                }
            }
            return out
        }

        suspend fun total(c: Context, type: String, from: Instant, to: Instant): Double = if (type == "steps") {
            val request = AggregateRecordsRequest.Builder<Long>(range(from, to)).addAggregationType(StepsRecord.STEPS_COUNT_TOTAL).build()
            val r = await<AggregateRecordsResponse<Long>> { ex, out -> manager(c).aggregate(request, ex, out) }
            (r.get(StepsRecord.STEPS_COUNT_TOTAL) ?: 0L).toDouble()
        } else {
            val request = AggregateRecordsRequest.Builder<Length>(range(from, to)).addAggregationType(DistanceRecord.DISTANCE_TOTAL).build()
            val r = await<AggregateRecordsResponse<Length>> { ex, out -> manager(c).aggregate(request, ex, out) }
            r.get(DistanceRecord.DISTANCE_TOTAL)?.inMeters ?: 0.0
        }

        private fun exerciseType(name: String) = when (name) {
            "walking" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING
            "running" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING
            "biking" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING
            "hiking" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_HIKING
            "swimming" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL
            "strength" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_STRENGTH_TRAINING
            "yoga" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_YOGA
            "other" -> ExerciseSessionType.EXERCISE_SESSION_TYPE_OTHER_WORKOUT
            else -> throw BridgeException("bad_args", "exercise: ${EXERCISES.joinToString()}")
        }

        private fun exerciseName(type: Int) = EXERCISES.firstOrNull { exerciseType(it) == type } ?: "tipo-$type"

        suspend fun write(c: Context, items: List<JSONObject>): JSONArray {
            val now = System.currentTimeMillis()
            val records: List<Record> = items.map { o ->
                val meta = Metadata.Builder().build()
                fun time(key: String): Instant {
                    if (!o.has(key)) throw BridgeException("bad_args", "${o.optString("type")}: $key é obrigatório (milissegundos)")
                    val v = o.optLong(key)
                    if (v <= 0 || v > now + 60_000) throw BridgeException("bad_args", "$key precisa estar no passado")
                    return Instant.ofEpochMilli(v)
                }
                try {
                    when (o.optString("type")) {
                        "steps" -> StepsRecord.Builder(meta, time("start"), time("end"), o.optLong("count")).build()
                        "distance" -> DistanceRecord.Builder(meta, time("start"), time("end"), Length.fromMeters(o.optDouble("meters"))).build()
                        "weight" -> WeightRecord.Builder(meta, time("time"), Mass.fromGrams(o.optDouble("kg") * 1000)).build()
                        "heartRate" -> {
                            val s = o.optJSONArray("samples") ?: throw BridgeException("bad_args", "heartRate: samples é obrigatório")
                            val samples = (0 until s.length()).map { i ->
                                val x = s.getJSONObject(i)
                                HeartRateRecord.HeartRateSample(x.getLong("bpm"), Instant.ofEpochMilli(x.getLong("time")))
                            }
                            HeartRateRecord.Builder(meta, time("start"), time("end"), samples).build()
                        }
                        else -> {
                            val b = ExerciseSessionRecord.Builder(meta, time("start"), time("end"), exerciseType(o.optString("exercise", "other")))
                            o.optString("title", "").takeIf { it.isNotEmpty() }?.let { b.setTitle(it.take(100)) }
                            b.build()
                        }
                    }
                } catch (e: BridgeException) {
                    throw e
                } catch (e: Exception) {
                    // Os construtores do Android recusam valores fora da faixa (ex.: peso negativo, fim antes do início).
                    throw BridgeException("bad_args", "Registro inválido: ${e.message?.take(160)}")
                }
            }
            val r = await<android.health.connect.InsertRecordsResponse> { ex, out -> manager(c).insertRecords(records, ex, out) }
            return JSONArray(r.records.map { it.metadata.id })
        }
    }
}
