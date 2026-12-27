package com.santiovox.quilproduction.perf

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File
import kotlin.math.abs

/**
 * O que dá para LER deste aparelho sem root, e só isso. Um valor que o Android não entrega fica null, e quem mostra escreve "indisponível": nunca uma
 * estimativa com cara de medida (AD-20). [sample] deve ser chamado de fora da tela, no intervalo que se quer medir: as taxas são entre duas chamadas.
 */
class DeviceMeter(context: Context) {
    private val c = context.applicationContext
    private val power = c.getSystemService(PowerManager::class.java)
    private val battery = c.getSystemService(BatteryManager::class.java)
    private val activity = c.getSystemService(ActivityManager::class.java)
    private val health = if (Build.VERSION.SDK_INT >= 36) c.getSystemService(android.os.health.SystemHealthManager::class.java) else null
    private val tick = Os.sysconf(OsConstants._SC_CLK_TCK).coerceAtLeast(1)
    private val cores = Runtime.getRuntime().availableProcessors()
    private var lastAt = 0L; private var lastTicks = 0L; private var lastRx = 0L; private var lastTx = 0L
    private var headroomAt = 0L; private var headroom: Float? = null; private var cpuFree: Float? = null; private var gpuFree: Float? = null

    private val limits: Map<Int, Float> by lazy { if (Build.VERSION.SDK_INT >= 35) runCatching { power.thermalHeadroomThresholds.filterValues { !it.isNaN() && it > 0 } }.getOrDefault(emptyMap()) else emptyMap() }

    class Sample(
        val at: Long,
        /** Uso da CPU por todos os programas do Quil que o Android deixa ler (o próprio Quil e o Linux; a página roda noutro usuário do sistema), 0..1 do aparelho inteiro. */
        val ownCpu: Float?,
        /** Folga da CPU e da GPU do aparelho inteiro, 0..1, dita pelo Android 16+. */
        val cpuFree: Float?, val gpuFree: Float?,
        /** Uso da GPU lido do driver, 0..1, onde o fabricante deixa. */
        val gpuBusy: Float?,
        val ramTotal: Long, val ramFree: Long, val ownRam: Long?,
        val batteryPercent: Int?, val charging: Boolean, val batteryC: Float?,
        /** Potência que sai da bateria, em watts; null na tomada (a corrente então é a de carga). */
        val watts: Float?,
        /** 0 = frio … 6 = desligando; null antes do Android 10. */
        val thermal: Int?,
        /** Perto do limite de calor: 1,0 = o aparelho começa a cortar desempenho. */
        val heat: Float?,
        /** Em [heat], onde este aparelho passa a morno e a quente; null antes do Android 15 ou se o fabricante não disser. */
        val warmAt: Float?, val hotAt: Float?,
        val freqMhz: Int?, val rxPerSec: Long?, val txPerSec: Long?, val diskFree: Long, val diskTotal: Long, val powerSave: Boolean,
        /** Quanto custou esta leitura, em microssegundos de CPU. */
        val costUs: Long,
    )

    fun sample(): Sample {
        val began = android.os.Debug.threadCpuTimeNanos()
        val now = SystemClock.elapsedRealtime(); val span = (now - lastAt).takeIf { lastAt > 0 && it > 0 }
        val ticks = ownTicks(); val cpu = if (span != null && lastTicks in 1..ticks) ((ticks - lastTicks).toFloat() / tick / (span / 1000f) / cores).coerceIn(0f, 1f) else null
        val rx = TrafficStats.getUidRxBytes(Process.myUid()); val tx = TrafficStats.getUidTxBytes(Process.myUid())
        val rxs = if (span != null && rx >= lastRx && rx >= 0) (rx - lastRx) * 1000 / span else null; val txs = if (span != null && tx >= lastTx && tx >= 0) (tx - lastTx) * 1000 / span else null
        lastAt = now; lastTicks = ticks; lastRx = rx; lastTx = tx
        val mem = ActivityManager.MemoryInfo().also { activity.getMemoryInfo(it) }
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (b?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)?.takeIf { it >= 0 }; val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeIf { it != Int.MIN_VALUE && it != 0 }
        slow(now)
        val disk = StatFs(Environment.getDataDirectory().path)
        return Sample(
            System.currentTimeMillis(), cpu, cpuFree, gpuFree, gpuBusy(), mem.totalMem, mem.availMem, ownRam(), level?.let { it * 100 / scale }, plugged, temp?.let { it / 10f },
            if (plugged) null else watts(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW), b?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0),
            if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else null, headroom, limits[PowerManager.THERMAL_STATUS_LIGHT], limits[PowerManager.THERMAL_STATUS_MODERATE], frequency(), rxs, txs, disk.availableBytes, disk.totalBytes, power.isPowerSaveMode, (android.os.Debug.threadCpuTimeNanos() - began) / 1000,
        )
    }

    /** O Android recusa (NaN) quem pergunta a folga de calor mais de uma vez por segundo, e a de CPU/GPU tem intervalo mínimo próprio. */
    private fun slow(now: Long) {
        if (now - headroomAt < 1500) return; headroomAt = now
        headroom = if (Build.VERSION.SDK_INT >= 30) runCatching { power.getThermalHeadroom(0) }.getOrNull()?.takeIf { !it.isNaN() && it > 0 } else null
        val health = health
        if (Build.VERSION.SDK_INT >= 36 && health != null) {
            cpuFree = runCatching { health.getCpuHeadroom(null) }.getOrNull()?.takeIf { !it.isNaN() }?.let { it / 100f }
            gpuFree = runCatching { health.getGpuHeadroom(null) }.getOrNull()?.takeIf { !it.isNaN() }?.let { it / 100f }
        }
    }

    /** utime + stime (e os filhos já encerrados) de cada processo com o mesmo usuário do Quil: o Android esconde os outros. */
    private fun ownTicks(): Long = ownPids().sumOf { pid -> stat(read("/proc/$pid/stat")) ?: 0L }
    private fun ownPids(): List<String> = File("/proc").list()?.filter { it[0].isDigit() }.orEmpty()
    private fun ownRam(): Long? = ownPids().mapNotNull { pid -> read("/proc/$pid/statm")?.split(' ')?.let { p -> (p.getOrNull(1)?.toLongOrNull() ?: 0) - (p.getOrNull(2)?.toLongOrNull() ?: 0) } }.takeIf { it.isNotEmpty() }?.sum()?.let { it * page }
    private val page = Os.sysconf(OsConstants._SC_PAGESIZE)

    private fun frequency(): Int? = (0 until cores).mapNotNull { read("/sys/devices/system/cpu/cpu$it/cpufreq/scaling_cur_freq")?.trim()?.toIntOrNull() }.maxOrNull()?.let { it / 1000 }?.takeIf { it > 0 }
    private fun gpuBusy(): Float? {
        read("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage")?.filter { it.isDigit() }?.toIntOrNull()?.let { return (it / 100f).coerceIn(0f, 1f) }
        return read("/sys/class/misc/mali0/device/utilization")?.trim()?.toIntOrNull()?.let { (it / 100f).coerceIn(0f, 1f) }
    }
    private fun read(path: String): String? = try { File(path).readText() } catch (_: Exception) { null }

    companion object {
        /** Campos 14 a 17 de /proc/pid/stat. O nome do programa vem entre parênteses e pode ter espaços: conta-se a partir do último ")". */
        fun stat(line: String?): Long? { val f = line?.substringAfterLast(") ", "")?.split(' ') ?: return null; return if (f.size < 15) null else (11..14).sumOf { f[it].toLongOrNull() ?: 0L } }

        /** O sinal e a unidade variam por fabricante: alguns dizem mA em vez de µA. Fora do que um telefone gasta, não é leitura. */
        fun watts(current: Int, millivolts: Int): Float? {
            if (current == Int.MIN_VALUE || current == 0 || millivolts <= 0) return null
            val a = abs(current.toLong()).let { if (it < 20_000) it * 1000 else it } / 1e6f
            return (a * millivolts / 1000f).takeIf { it in 0.02f..60f }
        }
        fun thermalLabel(s: Int?): String = when (s) { null -> "indisponível"; 0 -> "normal"; 1 -> "morno"; 2 -> "quente"; 3 -> "muito quente"; else -> "crítico" }
    }
}
