package com.santiovox.quilproduction.perf

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.ceil

/** Uma medição guardada de um app (AD-20): o que foi medido, com que ajustes e em que motor. Campos nulos não foram lidos. */
data class PerfRun(
    val at: Long, val seconds: Int, val samples: Int, val mode: String, val fpsCap: Int, val scale: Int, val threads: Int, val engine: String, val gl: String, val version: String,
    val fps: Float, val p50: Float, val p95: Float, val p99: Float, val inputP95: Float?, val ramMb: Int?, val tempStart: Float?, val tempEnd: Float?, val watts: Float?, val cpu: Float?, val eased: Int,
    /** Quadros por segundo no primeiro e no último quinto da medição: a queda mostra o aparelho cortando desempenho. */ val fpsStart: Float?, val fpsEnd: Float?,
    /** CPU que o próprio monitor gastou, em % de um núcleo. */ val meterCost: Float,
) {
    fun json(): JSONObject = JSONObject().put("at", at).put("s", seconds).put("n", samples).put("modo", mode).put("teto", fpsCap).put("escala", scale).put("threads", threads).put("motor", engine).put("gl", gl).put("versao", version)
        .put("fps", fps.toDouble()).put("p50", p50.toDouble()).put("p95", p95.toDouble()).put("p99", p99.toDouble()).put("reduziu", eased).put("custo", meterCost.toDouble()).apply {
            fun num(k: String, v: Number?) { if (v != null) put(k, v.toDouble()) }
            num("toque", inputP95); num("ram", ramMb); num("t0", tempStart); num("t1", tempEnd); num("w", watts); num("cpu", cpu); num("f0", fpsStart); num("f1", fpsEnd)
        }

    companion object {
        fun of(o: JSONObject): PerfRun {
            fun num(k: String) = if (o.has(k)) o.optDouble(k).toFloat() else null
            return PerfRun(o.optLong("at"), o.optInt("s"), o.optInt("n"), o.optString("modo"), o.optInt("teto"), o.optInt("escala"), o.optInt("threads"), o.optString("motor"), o.optString("gl"), o.optString("versao"), num("fps") ?: 0f, num("p50") ?: 0f, num("p95") ?: 0f, num("p99") ?: 0f,
                num("toque"), num("ram")?.toInt(), num("t0"), num("t1"), num("w"), num("cpu"), o.optInt("reduziu"), num("f0"), num("f1"), num("custo") ?: 0f)
        }
    }
}

/** Junta uma medição de [seconds] segundos, uma leitura por segundo. */
class PerfRecorder(val seconds: Int) {
    private var gaps = FloatArray(4096); private var count = 0; private val perSecond = ArrayList<Float>()
    private val inputs = ArrayList<Float>(); private val watts = ArrayList<Float>(); private val cpu = ArrayList<Float>()
    private var ram = 0L; private var t0: Float? = null; private var t1: Float? = null; private var cost = 0f; private var ease = 0; private var lastAt = 0L; private var gl = ""
    var elapsed = 0; private set
    val done get() = elapsed >= seconds

    fun add(p: PageStats?, d: DeviceMeter.Sample, plan: PerfPlan?) {
        elapsed++
        if (p != null && p.at != lastAt) {
            lastAt = p.at; if (p.gl.isNotEmpty()) gl = p.gl
            if (count + p.gaps.size > gaps.size) gaps = gaps.copyOf(maxOf(gaps.size * 2, count + p.gaps.size)); p.gaps.copyInto(gaps, count); count += p.gaps.size
            if (p.gaps.isNotEmpty()) perSecond += p.fps; p.inputP95?.let { inputs += it }; cost += p.costMs
        }
        d.watts?.let { watts += it }; d.ownCpu?.let { cpu += it }; ram = maxOf(ram, d.ownRam ?: 0); if (t0 == null) t0 = d.batteryC; t1 = d.batteryC ?: t1; cost += d.costUs / 1000f; ease = maxOf(ease, plan?.ease ?: 0)
    }

    /** null = a página não desenhou nada que desse para medir. */
    fun finish(plan: PerfPlan, engine: String, version: String): PerfRun? {
        if (count < 10 || elapsed == 0) return null
        val v = gaps.copyOf(count).also { it.sort() }; var sum = 0.0; for (g in v) sum += g; if (sum <= 0) return null
        fun at(p: Int) = v[(ceil(v.size * p / 100.0).toInt() - 1).coerceIn(0, v.size - 1)]
        fun mid(l: List<Float>) = PerfHistory.percentile(l, 50)
        val fifth = perSecond.size / 5
        return PerfRun(System.currentTimeMillis(), elapsed, count, plan.mode.id, plan.fps, plan.scale, plan.threads, engine, gl, version, (count * 1000 / sum).toFloat(), at(50), at(95), at(99), mid(inputs), (ram shr 20).toInt().takeIf { it > 0 },
            t0, t1, mid(watts), mid(cpu), ease, if (fifth > 0) mid(perSecond.take(fifth)) else null, if (fifth > 0) mid(perSecond.takeLast(fifth)) else null, cost / (elapsed * 10f))
    }
}

/** Medições e decisões do ajuste automático, por app, em `files/desempenho/<app>.json`. */
object PerfHistory {
    private const val MAX = 40
    private fun file(c: Context, appId: String): File { require(Regex("[A-Za-z0-9_-]{1,80}").matches(appId)); return File(c.filesDir, "desempenho/$appId.json") }
    @Synchronized private fun load(c: Context, appId: String): JSONObject = runCatching { JSONObject(file(c, appId).readText()) }.getOrDefault(JSONObject())
    @Synchronized private fun add(c: Context, appId: String, list: String, o: JSONObject) {
        val all = load(c, appId); val a = all.optJSONArray(list) ?: JSONArray(); a.put(o); while (a.length() > MAX) a.remove(0)
        all.put(list, a); val f = file(c, appId); f.parentFile?.mkdirs(); val t = File(f.path + ".tmp"); t.writeText(all.toString()); t.renameTo(f)
    }
    private fun list(c: Context, appId: String, name: String): List<JSONObject> = load(c, appId).optJSONArray(name)?.let { a -> (0 until a.length()).map { a.getJSONObject(it) } }.orEmpty().reversed()

    fun add(c: Context, appId: String, r: PerfRun) = add(c, appId, "medidas", r.json())
    fun runs(c: Context, appId: String): List<PerfRun> = list(c, appId, "medidas").map(PerfRun::of)
    fun decided(c: Context, appId: String, d: PerfGovernor.Decision, atMs: Long) = add(c, appId, "decisoes", JSONObject().put("at", atMs).put("de", d.from).put("para", d.to).put("por", d.why))
    class Note(val at: Long, val from: Int, val to: Int, val why: String)
    fun decisions(c: Context, appId: String): List<Note> = list(c, appId, "decisoes").map { Note(it.optLong("at"), it.optInt("de"), it.optInt("para"), it.optString("por")) }
    /** Testes de velocidade do aparelho, do mais novo para o mais antigo. */
    fun benches(c: Context): List<Bench.Result> = list(c, DEVICE, "velocidade").map(Bench::of)
    fun add(c: Context, r: Bench.Result) = add(c, DEVICE, "velocidade", r.json())
    private const val DEVICE = "_aparelho"
    fun forget(c: Context, appId: String) { file(c, appId).delete() }

    /** O valor abaixo do qual ficam [p]% das medidas (posto mais próximo, sem inventar valor entre duas). */
    fun percentile(v: List<Float>, p: Int): Float? = if (v.isEmpty()) null else v.sorted()[(ceil(v.size * p / 100.0).toInt() - 1).coerceIn(0, v.size - 1)]
}
