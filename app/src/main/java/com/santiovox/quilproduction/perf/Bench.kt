package com.santiovox.quilproduction.perf

import android.content.Context
import android.os.SystemClock
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * Teste de velocidade curto (~8 s), para comparar ESTE aparelho com ele mesmo: frio e quente, na tomada e na bateria, antes e depois de uma
 * atualização. Leitura do armazenamento não entra: sem root, o que se mede é a memória do Android. Cada prova roda várias vezes e fica a mediana. Não é comparável com notas de outros programas.
 */
object Bench {
    class Result(val at: Long, /** Milhões de operações por segundo. */ val single: Double, val multi: Double, /** GB/s de cópia. */ val memory: Double, /** MB/s, com a gravação confirmada no armazenamento. */ val write: Double, val tempStart: Float?, val tempEnd: Float?) {
        fun json(): JSONObject = JSONObject().put("at", at).put("um", single).put("todos", multi).put("memoria", memory).put("grava", write).apply { tempStart?.let { put("t0", it.toDouble()) }; tempEnd?.let { put("t1", it.toDouble()) } }
    }
    fun of(o: JSONObject) = Result(o.optLong("at"), o.optDouble("um"), o.optDouble("todos"), o.optDouble("memoria"), o.optDouble("grava"), if (o.has("t0")) o.getDouble("t0").toFloat() else null, if (o.has("t1")) o.getDouble("t1").toFloat() else null)

    private fun median(n: Int, run: () -> Double): Double = List(n) { run() }.sorted()[n / 2]

    /** Conta de inteiros e de ponto flutuante com dependência entre os passos: o compilador não consegue pular. */
    @Volatile private var sink = 0.0
    private fun work(ops: Int): Double { var x = 0x9E3779B9.toInt(); var f = 1.0; for (i in 0 until ops) { x = x xor (x shl 13); x = x xor (x ushr 17); x = x xor (x shl 5); f = f * 0.999999 + (x and 0xff) * 1e-6 }; return f }
    private const val OPS = 12_000_000
    private fun cpu(threads: Int): Double {
        val pool = Executors.newFixedThreadPool(threads)
        try { val t = SystemClock.elapsedRealtimeNanos(); pool.invokeAll(List(threads) { Callable { work(OPS) } }).forEach { sink += it.get() }; return threads * OPS.toDouble() / ((SystemClock.elapsedRealtimeNanos() - t) / 1e3) } finally { pool.shutdown() }
    }

    fun run(c: Context, step: (String) -> Unit): Result {
        val meter = DeviceMeter(c); val before = meter.sample().batteryC; val cores = Runtime.getRuntime().availableProcessors()
        step("Processador, um núcleo"); cpu(1); val one = median(5) { cpu(1) }
        step("Processador, $cores núcleos"); val all = median(5) { cpu(cores) }
        step("Memória"); val a = ByteArray(64 shl 20) { it.toByte() }; val b = ByteArray(a.size); val mem = median(7) { val t = SystemClock.elapsedRealtimeNanos(); System.arraycopy(a, 0, b, 0, a.size); sink += b[(t and 0xffff).toInt()]; a.size / (SystemClock.elapsedRealtimeNanos() - t).toDouble() }
        step("Armazenamento"); val f = File(c.cacheDir, "teste-de-velocidade.bin"); val part = a.copyOf(4 shl 20)
        try {
            val w = median(3) { val t = SystemClock.elapsedRealtimeNanos(); RandomAccessFile(f, "rw").use { r -> r.setLength(0); repeat(16) { r.write(part) }; r.fd.sync() }; 64.0 / ((SystemClock.elapsedRealtimeNanos() - t) / 1e9) }
            return Result(System.currentTimeMillis(), one, all, mem, w, before, meter.sample().batteryC)
        } finally { f.delete() }
    }
}
