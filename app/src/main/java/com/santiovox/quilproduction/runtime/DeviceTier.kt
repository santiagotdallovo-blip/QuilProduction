package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * M-01: transforma as medidas do aparelho em DECISÃO. Uma faixa (básico, médio, alto), o motivo em palavras e escolhas prontas para o app
 * usar: resolução de desenho, quadros por segundo, threads, tamanho de modelo de IA. O usuário pode trocar a faixa (geral ou por app) e
 * voltar para a automática; a decisão automática continua visível ao lado.
 *
 * É uma estimativa por especificação, não um benchmark: por isso o motivo vai junto, e calor ou economia de energia baixam as escolhas do
 * momento sem mudar a faixa.
 */
object DeviceTier {
    const val PREFS = "quil-perfil"
    val TIERS = listOf("basic", "medium", "high")
    val LABELS = mapOf("basic" to "Básico", "medium" to "Médio", "high" to "Alto")

    class Input(
        val totalRamMb: Long, val freeRamMb: Long, val lowRam: Boolean, val cores: Int, val fastCores: Int, val maxFreqMhz: Long, val is64: Boolean,
        /** Versão do Vulkan declarada (major*100 + minor); 0 = nenhuma. */
        val vulkan: Int,
        /** Classe de desempenho de mídia declarada pelo fabricante (0 = não declarou, o caso comum). */
        val mediaClass: Int,
        val density: Double, val refreshHz: Double, val thermal: Int = 0, val powerSave: Boolean = false, val softwareGpu: Boolean = false,
    )

    /** Função pura: a mesma entrada dá sempre a mesma decisão (testada em tabela). */
    fun decide(i: Input, chosen: String? = null): JSONObject {
        val why = mutableListOf<String>()
        val gb = "%.1f".format(java.util.Locale.ROOT, i.totalRamMb / 1024.0).replace('.', ',')
        val auto = when {
            i.lowRam -> { why += "o fabricante marcou o aparelho como de pouca memória"; "basic" }
            i.totalRamMb < 2_800 -> { why += "$gb GB de memória"; "basic" }
            !i.is64 -> { why += "processador ou sistema de 32 bits"; "basic" }
            i.cores <= 4 && i.maxFreqMhz in 1..1_900 -> { why += "${i.cores} núcleos de até ${i.maxFreqMhz} MHz"; "basic" }
            i.softwareGpu -> { why += "a GPU é emulada por software"; "medium" }
            i.mediaClass >= 31 -> { why += "o fabricante declara a classe de desempenho ${i.mediaClass}"; "high" }
            i.totalRamMb >= 7_200 && i.cores >= 8 && i.vulkan >= 101 && (i.maxFreqMhz == 0L || i.maxFreqMhz >= 2_400) -> {
                why += "$gb GB de memória, ${i.cores} núcleos" + (if (i.maxFreqMhz > 0) " de até ${i.maxFreqMhz} MHz" else "") + " e Vulkan ${i.vulkan / 100}.${i.vulkan % 100}"; "high"
            }
            else -> {
                why += "$gb GB de memória e ${i.cores} núcleos"
                if (i.totalRamMb < 7_200) why += "para a faixa alta faltam 8 GB" else if (i.vulkan < 101) why += "para a faixa alta falta Vulkan 1.1"
                "medium"
            }
        }
        val tier = chosen?.takeIf { it in TIERS } ?: auto
        // o momento: quente ou economizando, o app deve pedir menos, sem trocar de faixa
        val hot = i.thermal >= 2
        if (hot) why += "o aparelho está quente agora: menos quadros e menos threads"
        if (i.powerSave) why += "a economia de energia está ligada: menos quadros"
        val eased = hot || i.powerSave
        val base = when (tier) { "high" -> 3; "medium" -> 2; else -> 1 } - (if (hot) 1 else 0)
        val level = base.coerceAtLeast(1)
        val threads = minOf(i.fastCores, i.cores - 2).coerceIn(1, 8).let { if (hot) (it / 2).coerceAtLeast(1) else it }
        val fps = when (level) { 3 -> minOf(i.refreshHz, 120.0); 2 -> 60.0; else -> 30.0 }.let { if (eased) minOf(it, if (tier == "basic") 30.0 else 60.0) else it }.let { minOf(it, i.refreshHz.coerceAtLeast(30.0)) }
        // um modelo precisa caber na memória LIVRE, com folga para o contexto e para o Android não encerrar o app
        val modelMb = if (!i.is64) 0 else (minOf(i.freeRamMb * 6 / 10, i.totalRamMb * 4 / 10)).coerceAtLeast(0)
        return JSONObject()
            .put("tier", tier).put("auto", auto).put("source", if (tier == chosen) "user" else "auto").put("reasons", JSONArray(why))
            .put("choices", JSONObject()
                .put("quality", when (level) { 3 -> "high"; 2 -> "medium"; else -> "low" })
                .put("pixelRatio", minOf(i.density, when (level) { 3 -> 2.5; 2 -> 2.0; else -> 1.5 }))
                .put("fps", fps.toInt()).put("shadows", level >= 2).put("antialias", level >= 2)
                .put("textureMax", when (level) { 3 -> 4096; 2 -> 2048; else -> 1024 })
                .put("threads", threads)
                .put("maxModelMb", modelMb).put("contextSize", when { modelMb >= 3_000 -> 4096; modelMb >= 900 -> 2048; else -> 1024 }))
            .put("measured", JSONObject().put("totalRamMb", i.totalRamMb).put("freeRamMb", i.freeRamMb).put("cores", i.cores).put("fastCores", i.fastCores)
                .put("maxFrequencyMhz", if (i.maxFreqMhz > 0) i.maxFreqMhz else JSONObject.NULL).put("vulkan", if (i.vulkan > 0) "${i.vulkan / 100}.${i.vulkan % 100}" else JSONObject.NULL)
                .put("mediaPerformanceClass", i.mediaClass).put("thermal", i.thermal).put("powerSave", i.powerSave))
            .put("note", "estimativa pelas especificações, não um teste de velocidade: meça o seu caso e ajuste")
    }

    private fun input(c: Context): Input {
        val am = c.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val freq = HardwareProfile.coreFrequencies()
        val vk = c.packageManager.systemAvailableFeatures.firstOrNull { it.name == PackageManager.FEATURE_VULKAN_HARDWARE_VERSION }?.version ?: 0
        val power = c.getSystemService(PowerManager::class.java)
        val display = c.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        return Input(
            totalRamMb = mem.totalMem / 1_048_576, freeRamMb = mem.availMem / 1_048_576, lowRam = am.isLowRamDevice,
            cores = freq.size, fastCores = HardwareProfile.performanceCores(freq), maxFreqMhz = (freq.maxOrNull() ?: 0) / 1000, is64 = android.os.Process.is64Bit(),
            vulkan = if (vk == 0) 0 else (vk shr 22) * 100 + ((vk shr 12) and 0x3ff), mediaClass = if (Build.VERSION.SDK_INT >= 31) Build.VERSION.MEDIA_PERFORMANCE_CLASS else 0,
            density = c.resources.displayMetrics.density.toDouble(), refreshHz = (display?.refreshRate ?: 60f).toDouble(),
            thermal = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else 0, powerSave = power.isPowerSaveMode,
            softwareGpu = Build.HARDWARE.let { it.contains("ranchu") || it.contains("goldfish") },
        )
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Escolha do usuário para o app (ou a geral, com [appId] vazio); null = automática. */
    fun chosen(c: Context, appId: String = ""): String? = prefs(c).getString("faixa:$appId", null)?.takeIf { it in TIERS }

    /** null volta para a automática. */
    fun choose(c: Context, tier: String?, appId: String = "") {
        require(tier == null || tier in TIERS)
        prefs(c).edit().apply { if (tier == null) remove("faixa:$appId") else putString("faixa:$appId", tier) }.apply()
    }

    fun forget(c: Context, appId: String) { if (appId.isNotEmpty()) choose(c, null, appId) }

    fun current(c: Context, appId: String = ""): JSONObject = decide(input(c), chosen(c, appId) ?: chosen(c))
}
