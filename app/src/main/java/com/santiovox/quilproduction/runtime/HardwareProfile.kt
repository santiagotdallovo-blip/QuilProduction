package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaCodecList
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import android.system.Os
import android.system.OsConstants
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Perfil do aparelho para o app (e a IA que o gera) escolher como computar. Só informa o que o Android público
 * mostra; o que exige biblioteca do fabricante (NPU, DSP) aparece como não verificado, nunca como disponível.
 */
object HardwareProfile {
    private val CPU_FLAGS = listOf(
        // ARM
        "asimd", "neon", "fphp", "asimdhp", "asimddp", "i8mm", "bf16", "sve", "sve2", "sme", "aes", "sha2",
        // x86
        "sse2", "pni", "ssse3", "sse4_1", "sse4_2", "avx", "avx2", "avx512f", "fma", "f16c",
    )

    private fun read(path: String): String? = runCatching { File(path).readText().trim() }.getOrNull()

    /** Frequência máxima de cada núcleo em kHz (0 quando o Android não deixa ler). */
    fun coreFrequencies(): List<Long> = (0 until Runtime.getRuntime().availableProcessors()).map {
        read("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq")?.toLongOrNull() ?: 0L
    }

    /** Núcleos rápidos: os de frequência próxima da maior. Sem leitura, usa metade dos núcleos. Entre 1 e 8. */
    fun performanceCores(frequencies: List<Long> = coreFrequencies()): Int {
        val top = frequencies.maxOrNull() ?: 0L
        val count = if (top > 0) frequencies.count { it >= top * 7 / 10 } else (frequencies.size + 1) / 2
        return count.coerceIn(1, 8)
    }

    /**
     * Threads para cálculo contínuo: os núcleos rápidos, deixando dois livres para o Android. Medido com o llama.cpp:
     * usar todos os núcleos derrubou a velocidade de ~98 para ~21 tokens por segundo.
     */
    fun recommendedThreads(frequencies: List<Long> = coreFrequencies()): Int =
        minOf(performanceCores(frequencies), frequencies.size - 2).coerceIn(1, 8)

    /**
     * V5 §12: agrupa os núcleos por frequência máxima (big.LITTLE / DynamIQ): do cluster mais rápido ao mais lento.
     * `capacity` vem de /sys/.../cpu_capacity (escala 0–1024 do agendador) quando o kernel expõe; senão fica null.
     */
    fun clusters(frequencies: List<Long>, capacities: List<Int?> = List(frequencies.size) { null }): JSONArray {
        val groups = frequencies.indices.groupBy { frequencies[it] }.toSortedMap(compareByDescending { it })
        val out = JSONArray()
        val names = listOf("prime", "performance", "efficiency")
        groups.entries.forEachIndexed { index, (freq, cores) ->
            val role = when {
                groups.size == 1 -> "uniform"
                index == groups.size - 1 -> "efficiency"
                groups.size == 2 -> "performance"
                else -> names.getOrElse(index) { "performance" }
            }
            val caps = cores.mapNotNull { capacities.getOrNull(it) }
            out.put(JSONObject().put("cores", JSONArray(cores)).put("count", cores.size)
                .put("maxFrequencyKHz", if (freq > 0) freq else JSONObject.NULL)
                .put("capacity", caps.maxOrNull() ?: JSONObject.NULL)
                .put("role", if (freq > 0) role else "unknown"))
        }
        return out
    }

    fun cpuFeatures(cpuinfo: String): List<String> {
        val line = cpuinfo.lineSequence().firstOrNull { it.startsWith("Features") || it.startsWith("flags") } ?: return emptyList()
        val all = line.substringAfter(':').trim().split(Regex("\\s+")).toSet()
        return CPU_FLAGS.filter { it in all }
    }

    private fun version(v: Int) = "${v shr 22}.${(v shr 12) and 0x3ff}.${v and 0xfff}"

    private fun vulkan(pm: PackageManager): JSONObject {
        val features = pm.systemAvailableFeatures.associateBy { it.name }
        val level = features[PackageManager.FEATURE_VULKAN_HARDWARE_LEVEL]
        val api = features[PackageManager.FEATURE_VULKAN_HARDWARE_VERSION]
        return JSONObject()
            .put("declared", api != null)
            .put("apiVersion", api?.let { version(it.version) } ?: JSONObject.NULL)
            .put("hardwareLevel", level?.version ?: JSONObject.NULL)
            .put("compute", pm.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_COMPUTE))
            .put("note", "declarado pelo Android; Quil.compute.vulkan.info() abre o dispositivo de verdade no processo isolado")
    }

    private fun codecs(): JSONObject {
        val hardware = JSONArray()
        var total = 0
        for (info in MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos) {
            total++
            if (Build.VERSION.SDK_INT >= 29 && info.isHardwareAccelerated) {
                for (type in info.supportedTypes.filter { it.startsWith("video/") }) {
                    hardware.put(JSONObject().put("name", info.name).put("type", type).put("encoder", info.isEncoder))
                }
            }
        }
        return JSONObject().put("total", total).put("hardwareVideo", hardware)
    }

    fun thermal(context: Context): JSONObject {
        val power = context.getSystemService(PowerManager::class.java)
        val names = listOf("none", "light", "moderate", "severe", "critical", "emergency", "shutdown")
        // Android 8 e 9 não informam o nível de aquecimento: fica "unknown" (não "none").
        val status = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else -1
        val headroom = if (Build.VERSION.SDK_INT >= 30) power.getThermalHeadroom(10).takeIf { !it.isNaN() } else null
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temperature = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        return JSONObject()
            .put("status", names.getOrElse(status) { "unknown" })
            .put("statusCode", status)
            .put("headroom10s", headroom?.toDouble() ?: JSONObject.NULL)
            .put("powerSave", power.isPowerSaveMode)
            .put("sustainedPerformanceSupported", power.isSustainedPerformanceModeSupported)
            .put("batteryPercent", if (level >= 0 && scale > 0) level * 100 / scale else JSONObject.NULL)
            .put("charging", (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0)
            .put("batteryTemperatureC", if (temperature != Int.MIN_VALUE) temperature / 10.0 else JSONObject.NULL)
    }

    fun profile(context: Context): JSONObject {
        val memory = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(memory)
        val storage = StatFs(context.filesDir.path)
        val frequencies = coreFrequencies()
        val cpuinfo = read("/proc/cpuinfo").orEmpty()
        val soc = JSONObject()
        if (Build.VERSION.SDK_INT >= 31) soc.put("manufacturer", Build.SOC_MANUFACTURER).put("model", Build.SOC_MODEL)
        else soc.put("manufacturer", JSONObject.NULL).put("model", Build.HARDWARE)
        return JSONObject()
            .put("format", "quil-device-profile/1")
            .put("generatedAt", System.currentTimeMillis())
            .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("brand", Build.BRAND).put("hardware", Build.HARDWARE))
            .put("soc", soc)
            .put("android", JSONObject().put("sdk", Build.VERSION.SDK_INT).put("release", Build.VERSION.RELEASE).put("securityPatch", Build.VERSION.SECURITY_PATCH)
                .put("pageSize", Os.sysconf(OsConstants._SC_PAGESIZE)))
            .put("cpu", JSONObject().put("abis", JSONArray(Build.SUPPORTED_ABIS.toList())).put("cores", frequencies.size)
                .put("maxFrequencyKHz", JSONArray(frequencies)).put("performanceCores", performanceCores(frequencies))
                .put("recommendedThreads", recommendedThreads(frequencies))
                .put("clusters", clusters(frequencies, frequencies.indices.map { read("/sys/devices/system/cpu/cpu$it/cpu_capacity")?.toIntOrNull() }))
                .put("features", JSONArray(cpuFeatures(cpuinfo))))
            .put("memory", JSONObject().put("totalBytes", memory.totalMem).put("availableBytes", memory.availMem).put("lowMemory", memory.lowMemory)
                .put("appHeapLimitMb", Runtime.getRuntime().maxMemory() / 1048576))
            .put("storage", JSONObject().put("freeBytes", storage.availableBytes).put("totalBytes", storage.totalBytes))
            .put("vulkan", vulkan(context.packageManager))
            .put("codecs", codecs())
            .put("npu", JSONObject().put("available", JSONObject.NULL)
                .put("note", "o perfil não abre drivers; Quil.compute.accelerators() lista os aceleradores do NNAPI e executa um modelo de teste em cada um"))
            .put("nnapi", JSONObject().put("platformApi", Build.VERSION.SDK_INT >= 27).put("deviceEnumeration", Build.VERSION.SDK_INT >= 29)
                .put("deprecated", Build.VERSION.SDK_INT >= 35))
            .put("thermal", thermal(context))
    }
}
