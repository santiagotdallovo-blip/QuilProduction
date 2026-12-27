package com.santiovox.quilproduction.runtime

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import com.santiovox.quilproduction.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.ceil

/**
 * V5 AD-02: mede UM modelo real em cada caminho de cálculo deste aparelho e escolhe pelo que mediu. A CPU é a referência: um caminho mais rápido que erra
 * além da tolerância não é escolhido. Cada caminho volta com cinco estados separados: o que foi pedido, se existe aqui, se carregou, se executou de fato
 * (pelo perfil por operador do ONNX Runtime, não pelo que se pediu) e para onde recuou.
 */
object ModelQualifier {
    class Input(val name: String, val type: String, val dims: List<Long>, val bytes: ByteArray)

    /** [driver]: pode usar o processo sem isolamento (NNAPI e perfil por operador)? Se não, [whyNot] diz a razão no relatório. */
    class Options(val runs: Int = 20, val tolerance: Double = 0.01, val threads: Int = 0, val dims: Map<String, Long> = emptyMap(), val driver: Boolean, val whyNot: String? = null)

    private class Path(val id: String, val plan: OnnxAccel.Plan)
    private const val WARM = 2
    private const val MAX_IO = 128L * 1024 * 1024

    suspend fun run(c: Context, model: File, inputs: List<Input>?, o: Options, step: (String) -> Unit = {}): JSONObject {
        val report = try { withContext(Dispatchers.Main.immediate) { AcceleratorReport.current(c).first } } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val proven = report?.let(AcceleratorReport::hasVerifiedAccelerator)
        val paths = listOf(
            Path("cpu", OnnxAccel.Plan(OnnxAccel.Kind.CPU, threads = o.threads)), Path("xnnpack", OnnxAccel.Plan(OnnxAccel.Kind.XNNPACK, threads = o.threads)),
            Path("nnapi", OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true, threads = o.threads)),
        ) + if (proven == true && o.driver) listOf(Path("nnapi-fp16", OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true, fp16 = true, threads = o.threads))) else emptyList()
        val work = File(c.cacheDir, "onnx/${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val results = ArrayList<JSONObject>(); var feeds = inputs; var reference: Pair<JSONArray, File>? = null; var made = false
            for (p in paths) {
                step(LABELS.getValue(p.id))
                val r = JSONObject().put("path", p.id).put("label", LABELS.getValue(p.id)); results += r
                val states = JSONObject().put("requested", p.id).put("available", true).put("loaded", false).put("executed", "no").put("fallback", JSONObject.NULL); r.put("states", states)
                val missing = when { p.plan.kind != OnnxAccel.Kind.NNAPI -> null; Build.VERSION.SDK_INT < 27 -> "o NNAPI começou no Android 8.1"; !o.driver -> o.whyNot; else -> null }
                if (missing != null) { states.put("available", false).put("why", missing); continue }
                if (p.plan.kind == OnnxAccel.Kind.NNAPI && proven != true) states.put("available", false).put("why", if (proven == null) "a sonda do NNAPI não respondeu" else "o Android não tem aqui NPU, DSP ou GPU que tenha executado o modelo de prova; a tentativa segue, para registrar o recuo")
                val out = File(work, "${p.id}.bin").apply { createNewFile() }
                val heat = HardwareProfile.thermal(c)
                val session = IsolatedBinding.open { OnnxSession(c, "medida-${UUID.randomUUID()}", o.driver) }
                try {
                    val info = ParcelFileDescriptor.open(model, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                        session.request(OnnxProtocol.LOAD, Bundle().apply { putParcelable("model", fd); putString("plan", p.plan.toJson().toString()); putBoolean("measure", true) }, 120_000)
                    }
                    states.put("loaded", true); r.put("loadMs", info.optDouble("loadMs"))
                    val given = feeds ?: synthetic(info.getJSONArray("inputs"), o.dims).also { feeds = it; made = true }
                    val file = File(work, "in.bin"); val request = JSONArray(); var at = 0L
                    withContext(Dispatchers.IO) { file.outputStream().use { s -> given.forEach { i -> s.write(i.bytes); request.put(JSONObject().put("name", i.name).put("type", i.type).put("dims", JSONArray(i.dims)).put("offset", at).put("length", i.bytes.size)); at += i.bytes.size } } }
                    val reply = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { a -> ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_WRITE).use { b ->
                        session.request(OnnxProtocol.RUN, Bundle().apply { putString("request", JSONObject().put("inputs", request).put("repeat", WARM + o.runs).put("measure", true).toString()); putParcelable("in", a); putParcelable("out", b) }, 300_000)
                    } }
                    val all = reply.getJSONArray("runs").let { a -> List(a.length()) { a.getDouble(it) } }; val times = all.drop(WARM).sorted()
                    r.put("firstRunMs", all[0]).put("medianMs", percentile(times, 0.5)).put("p95Ms", percentile(times, 0.95)).put("runs", times.size)
                    r.put("memory", JSONObject().put("beforeKb", info.optLong("pssBeforeKb")).put("loadedKb", info.optLong("pssAfterKb")).put("runningKb", reply.optLong("pssKb")))
                    r.put("thermal", JSONObject().put("before", heat).put("after", HardwareProfile.thermal(c)))
                    if (reference == null) reference = reply.getJSONArray("outputs") to out
                    val diff = compare(reference.first, reference.second.readBytes(), reply.getJSONArray("outputs"), out.readBytes())
                    r.put("error", diff.json()).put("withinTolerance", diff.within(o.tolerance))
                    executed(r, states, p.plan, session.request(OnnxProtocol.REPORT, Bundle(), 60_000), proven)
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    r.put("problem", (e.message ?: e.javaClass.simpleName).take(400)); if (!states.has("why")) states.put("why", r.getString("problem"))
                    if (p.id == "cpu") throw BridgeException((e as? BridgeException)?.code ?: "model_error", "O modelo não rodou nem na CPU de referência: ${e.message}" + if (made) ". As entradas foram inventadas a partir do formato declarado; mande as suas em inputs." else "")
                } finally { withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) { session.close() } }
            }
            val best = choose(results)
            withContext(Dispatchers.IO) { remember(c, model, best, results) }
            return JSONObject().put("format", "quil-inference/1").put("model", JSONObject().put("name", model.name).put("bytes", model.length()).put("sha256", sha(model)))
                .put("inputs", if (made) "inventadas a partir do formato declarado (sempre as mesmas)" else "fornecidas por quem pediu").put("tolerance", o.tolerance)
                .put("isolated", !o.driver).put("paths", JSONArray(results)).put("best", best.first).put("why", best.second)
        } finally { work.wipe() }
    }

    private val LABELS = mapOf("cpu" to "CPU", "xnnpack" to "CPU otimizada (XNNPACK)", "nnapi" to "NPU, DSP ou GPU (NNAPI)", "nnapi-fp16" to "NPU, DSP ou GPU em 16 bits (NNAPI)")

    /** O que o perfil prova: "all", "part" ou "none" dos operadores no provedor pedido; "unproven" = o NNAPI recebeu, mas não há acelerador provado; "unknown" = sem perfil. */
    internal fun executed(r: JSONObject, states: JSONObject, plan: OnnxAccel.Plan, profile: JSONObject, proven: Boolean?) {
        if (!profile.optBoolean("measured")) { states.put("executed", "unknown"); r.put("operators", JSONObject.NULL).put("operatorsWhy", profile.optString("reason")); return }
        val outside = profile.optInt("nodesOutsideCpuProvider"); val total = profile.optInt("nodesTotal")
        states.put("executed", when { plan.kind == OnnxAccel.Kind.CPU -> "all"; outside == 0 -> "none"; plan.kind == OnnxAccel.Kind.NNAPI && proven != true -> "unproven"; outside < total -> "part"; else -> "all" })
        if (plan.kind != OnnxAccel.Kind.CPU && outside < total) states.put("fallback", JSONObject().put("to", "cpu").put("nodes", total - outside).put("of", total))
        r.put("operators", profile.optJSONArray("operators")).put("providers", profile.optJSONObject("executionProviders"))
    }

    /** O mais rápido dentro da tolerância e que executou de fato. Sair do processo isolado só compensa com 10% de ganho. */
    internal fun choose(results: List<JSONObject>): Pair<String, String> {
        val ok = results.filter { it.has("medianMs") && it.optBoolean("withinTolerance") && it.getJSONObject("states").getString("executed") !in setOf("none", "unproven", "no") }
        val inside = ok.filter { !it.getString("path").startsWith("nnapi") }.minByOrNull { it.getDouble("medianMs") } ?: return "cpu" to "Só a CPU deu um resultado confiável."
        val out = ok.filter { it.getString("path").startsWith("nnapi") }.minByOrNull { it.getDouble("medianMs") }
        val best = out?.takeIf { it.getDouble("medianMs") < inside.getDouble("medianMs") * 0.9 } ?: inside
        val wrong = results.filter { it.has("withinTolerance") && !it.getBoolean("withinTolerance") }.joinToString { it.getString("label") }
        fun ms(v: Double) = String.format(java.util.Locale.ROOT, "%.1f", v).replace('.', ',')
        return best.getString("path") to "${best.getString("label")}: mediana de ${ms(best.getDouble("medianMs"))} ms" + (results.first { it.getString("path") == "cpu" }.takeIf { it !== best }?.let { ", contra ${ms(it.getDouble("medianMs"))} ms da CPU" } ?: "") + "." +
            if (wrong.isEmpty()) "" else " Fora por erro acima da tolerância: $wrong."
    }

    internal fun percentile(sorted: List<Double>, p: Double) = sorted[(ceil(p * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]

    // ------------------------------------------------------------------ entradas e comparação

    /** Entradas sempre iguais, do formato que o modelo declara: frações de 0 a 1 e inteiros 0 ou 1 (servem de índice para qualquer vocabulário). */
    internal fun synthetic(declared: JSONArray, dims: Map<String, Long>): List<Input> {
        val random = java.util.Random(7); var total = 0L
        return List(declared.length()) { declared.getJSONObject(it) }.map { d ->
            val type = d.getString("type"); val width = OnnxProtocol.TYPES[type]?.let(OnnxProtocol::bytesPer) ?: throw BridgeException("unsupported", "A entrada «${d.getString("name")}» é do tipo $type, que o Quil não sabe inventar: mande inputs.")
            val shape = d.getJSONArray("shape").let { a -> List(a.length()) { i -> a.getLong(i).let { v -> if (v > 0) v else dims["${d.getString("name")}.$i"] ?: dims[d.getString("name")] ?: 1L } } }
            val count = shape.fold(1L) { a, b -> if (b < 1 || a > MAX_IO / b) throw BridgeException("too_large", "Entrada grande demais para o teste") else a * b }
            total += count * width; if (total > MAX_IO) throw BridgeException("too_large", "Entradas grandes demais para o teste")
            val b = ByteBuffer.allocate((count * width).toInt()).order(ByteOrder.nativeOrder())
            repeat(count.toInt()) { when (type) { "float32" -> b.putFloat(random.nextFloat()); "float64" -> b.putDouble(random.nextDouble()); "int64" -> b.putLong(random.nextInt(2).toLong()); "int32" -> b.putInt(random.nextInt(2)); "int16" -> b.putShort(random.nextInt(2).toShort()); else -> b.put(random.nextInt(2).toByte()) } }
            Input(d.getString("name"), type, shape, b.array())
        }
    }

    /** [relative] é o maior desvio dividido pelo maior valor da referência; em inteiros e booleanos conta o que não é igual. */
    class Diff(val absolute: Double, val relative: Double, val different: Long, val sameTop: Boolean?, val broken: String?) {
        fun within(t: Double) = broken == null && relative <= t && different == 0L
        fun json(): JSONObject = JSONObject().put("maxAbsolute", absolute.takeIf { it.isFinite() } ?: JSONObject.NULL).put("maxRelative", relative.takeIf { it.isFinite() } ?: JSONObject.NULL).put("differentIntegers", different).put("sameTop", sameTop ?: JSONObject.NULL).apply { broken?.let { put("problem", it) } }
    }

    internal fun compare(refInfo: JSONArray, ref: ByteArray, gotInfo: JSONArray, got: ByteArray): Diff {
        var most = 0.0; var ratio = 0.0; var different = 0L; var top: Boolean? = null
        fun bad(why: String) = Diff(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 0, false, why)
        if (refInfo.length() != gotInfo.length()) return bad("número de saídas diferente")
        for (i in 0 until refInfo.length()) {
            val a = refInfo.getJSONObject(i); val b = gotInfo.getJSONObject(i); val n = a.getInt("length"); val name = a.getString("name")
            if (name != b.getString("name") || n != b.getInt("length") || a.getString("type") != b.getString("type")) return bad("a saída «$name» mudou de formato")
            if (a.getInt("offset") + n > ref.size || b.getInt("offset") + n > got.size) return bad("a saída «$name» veio incompleta")
            val x = ByteBuffer.wrap(ref, a.getInt("offset"), n).slice().order(ByteOrder.nativeOrder()); val y = ByteBuffer.wrap(got, b.getInt("offset"), n).slice().order(ByteOrder.nativeOrder())
            val at: (ByteBuffer, Int) -> Double; val count: Int
            when (a.getString("type")) {
                "float32" -> { count = n / 4; at = { s, k -> s.getFloat(k * 4).toDouble() } }
                "float64" -> { count = n / 8; at = { s, k -> s.getDouble(k * 8) } }
                else -> { for (k in 0 until n) if (x.get(k) != y.get(k)) different++; continue }
            }
            var scale = 0.0; var worst = 0.0; var bx = -1; var by = -1; var mx = Double.NEGATIVE_INFINITY; var my = Double.NEGATIVE_INFINITY
            for (k in 0 until count) {
                val p = at(x, k); val q = at(y, k)
                if (p.isNaN() != q.isNaN() || p.isInfinite() != q.isInfinite()) return bad("a saída «$name» tem valores que não são números")
                if (!p.isFinite()) continue
                if (abs(p) > scale) scale = abs(p); if (abs(p - q) > worst) worst = abs(p - q)
                if (p > mx) { mx = p; bx = k }; if (q > my) { my = q; by = k }
            }
            if (worst > most) most = worst
            (if (worst == 0.0) 0.0 else worst / maxOf(scale, 1e-9)).let { if (it > ratio) ratio = it }
            if (i == 0 && count > 1) top = bx == by
        }
        return Diff(most, ratio, different, top, null)
    }

    // ------------------------------------------------------------------ o que fica guardado: a escolha vale para este arquivo, neste sistema, nesta versão do Quil

    private fun prefs(c: Context) = c.getSharedPreferences("modelos_medidos", Context.MODE_PRIVATE)
    private fun mark() = "${Build.FINGERPRINT}|${BuildConfig.VERSION_CODE}"
    private val known = java.util.concurrent.ConcurrentHashMap<String, String>()

    internal fun sha(f: File): String = known.getOrPut("${f.path}|${f.length()}|${f.lastModified()}") {
        val d = MessageDigest.getInstance("SHA-256"); f.inputStream().use { s -> val b = ByteArray(1 shl 18); while (true) { val n = s.read(b); if (n < 0) break; d.update(b, 0, n) } }
        d.digest().joinToString("") { "%02x".format(it) }
    }

    private fun remember(c: Context, f: File, best: Pair<String, String>, all: List<JSONObject>) {
        val p = prefs(c); val o = JSONObject().put("best", best.first).put("why", best.second).put("mark", mark()).put("at", System.currentTimeMillis()).put("ms", JSONObject().apply { all.filter { it.has("medianMs") }.forEach { put(it.getString("path"), it.getDouble("medianMs")) } })
        val e = p.edit(); if (p.all.size > 60) p.all.keys.take(20).forEach(e::remove); e.putString(sha(f), o.toString()).apply()
    }

    /** O caminho medido como melhor para este arquivo, ou null se nunca foi medido aqui (ou se o Android ou o Quil mudaram desde então). */
    fun best(c: Context, f: File): String? {
        val p = prefs(c); if (p.all.isEmpty()) return null
        return p.getString(sha(f), null)?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optString("mark") == mark() }?.optString("best")
    }
}
