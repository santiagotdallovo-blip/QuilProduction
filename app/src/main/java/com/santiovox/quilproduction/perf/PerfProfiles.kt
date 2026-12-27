package com.santiovox.quilproduction.perf

import android.content.Context
import com.santiovox.quilproduction.runtime.DeviceTier
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Os cinco modos de desempenho (AD-17). */
enum class PerfMode(val id: String, val label: String, val hint: String) {
    AUTO("automatico", "Automático", "Começa no máximo que a tela mostra e reduz sozinho se o aparelho esquentar ou o app engasgar."),
    ECO("economia", "Economia", "30 quadros por segundo, desenho mais leve e metade das threads. Gasta e esquenta menos."),
    BALANCED("equilibrado", "Equilibrado", "60 quadros por segundo na resolução cheia, sem mudar sozinho."),
    SUSTAINED("sustentado", "Desempenho sustentado", "Um ritmo que o aparelho aguenta por muito tempo, para partidas e trabalhos longos."),
    CUSTOM("personalizado", "Personalizado", "Você decide cada opção. O que ficar em automático continua sendo ajustado.");

    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } }
}

/** O que a pessoa escolheu. Um campo nulo é "automático". Os campos só valem no modo personalizado. */
data class PerfChoices(
    val mode: PerfMode = PerfMode.AUTO,
    /** Teto de quadros por segundo; 0 = o da tela. */
    val fps: Int? = null,
    /** Resolução do desenho, em % da tela. */
    val scale: Int? = null,
    val threads: Int? = null,
    /** Pede ao Android o ritmo constante (onde o fabricante oferece). */
    val sustained: Boolean? = null,
    val keepOn: Boolean? = null,
    /** Onde rodar modelos de linguagem: "cpu" ou "gpu"; null = o que o app pedir. */
    val ai: String? = null,
    /** Teto do contexto dos modelos de linguagem, em tokens. */
    val context: Int? = null,
) {
    fun json(): JSONObject = JSONObject().put("modo", mode.id).apply {
        fps?.let { put("fps", it) }; scale?.let { put("escala", it) }; threads?.let { put("threads", it) }; sustained?.let { put("sustentado", it) }; keepOn?.let { put("tela", it) }; ai?.let { put("ia", it) }; context?.let { put("contexto", it) }
    }

    companion object {
        val FPS = listOf(0, 120, 90, 60, 45, 30, 20); val SCALE = listOf(100, 85, 75, 60, 50); val CONTEXT = listOf(1024, 2048, 4096, 8192)

        /** Lê o que está guardado (ou veio numa cópia de segurança): o que não é uma opção conhecida vira automático. */
        fun of(o: JSONObject): PerfChoices? {
            fun int(k: String, ok: (Int) -> Boolean) = if (o.has(k)) o.optInt(k, -1).takeIf(ok) else null
            return PerfChoices(
                PerfMode.of(o.optString("modo")) ?: return null, int("fps") { it == 0 || it in 10..240 }, int("escala") { it in 30..100 }, int("threads") { it in 1..32 },
                if (o.has("sustentado")) o.optBoolean("sustentado") else null, if (o.has("tela")) o.optBoolean("tela") else null, o.optString("ia").takeIf { it == "cpu" || it == "gpu" }, int("contexto") { it in 256..32_768 },
            )
        }
    }
}

/** O que está valendo agora, com o porquê. [locked]: decidido pela pessoa, o ajuste automático não toca. */
data class PerfPlan(
    val mode: PerfMode, val fps: Int, val scale: Int, val threads: Int, val sustained: Boolean, val keepOn: Boolean, val ai: String?, val context: Int?,
    /** 0 = sem redução; 1 a 3 = o quanto o ajuste automático já reduziu. */
    val ease: Int, val locked: Set<String>, val reasons: List<String>,
) {
    /** Há o que limitar? Num perfil automático e sem calor, o app e os programas dele veem o aparelho como ele é. */
    val limits get() = mode == PerfMode.ECO || mode == PerfMode.SUSTAINED || ease > 0 || "threads" in locked

    /** O que a página recebe em `Quil.performance.current()`. */
    fun json(): JSONObject = JSONObject().put("mode", mode.id).put("fps", if (fps == 0) JSONObject.NULL else fps).put("scale", scale / 100.0).put("threads", threads).put("limited", limits).put("reduced", ease).put("reasons", JSONArray(reasons)).put("locked", JSONArray(locked.toList()))
}

object PerfProfiles {
    const val PREFS = "quil-desempenho"
    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** A escolha da pessoa para o app; com [appId] vazio, a geral. null = segue a geral (ou, na geral, automático). */
    fun chosen(c: Context, appId: String = ""): PerfChoices? = prefs(c).getString("app:$appId", null)?.let { runCatching { PerfChoices.of(JSONObject(it)) }.getOrNull() }
    fun choose(c: Context, appId: String, choices: PerfChoices?) { prefs(c).edit().apply { if (choices == null) remove("app:$appId") else putString("app:$appId", choices.json().toString()) }.apply(); PerfHub.changed(appId) }
    fun forget(c: Context, appId: String) { if (appId.isNotEmpty()) { prefs(c).edit().remove("app:$appId").remove("medidor:$appId").apply(); PerfHistory.forget(c, appId) } }
    /** Os apps com perfil próprio. */
    fun own(c: Context): Map<String, PerfChoices> = prefs(c).all.keys.filter { it.startsWith("app:") && it.length > 4 }.mapNotNull { k -> chosen(c, k.drop(4))?.let { k.drop(4) to it } }.toMap()

    fun choices(c: Context, appId: String): PerfChoices = chosen(c, appId) ?: chosen(c) ?: PerfChoices()

    class Device(val refresh: Int, val cores: Int, val threads: Int, val tier: String, val powerSave: Boolean)
    fun device(c: Context, appId: String): Device {
        val t = DeviceTier.current(c, appId); val m = t.getJSONObject("measured")
        val hz = c.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 60f
        return Device(hz.roundToInt().coerceAtLeast(30), m.getInt("cores"), t.getJSONObject("choices").getInt("threads"), t.getString("tier"), m.getBoolean("powerSave"))
    }

    fun plan(c: Context, appId: String, ease: Int = 0): PerfPlan = plan(choices(c, appId), device(c, appId), ease)

    /** Pura: a mesma escolha no mesmo aparelho dá sempre o mesmo plano. */
    fun plan(ch: PerfChoices, d: Device, ease: Int): PerfPlan {
        val why = ArrayList<String>(); val mode = ch.mode; val custom = mode == PerfMode.CUSTOM
        var fps = when (mode) { PerfMode.ECO -> 30; PerfMode.BALANCED, PerfMode.SUSTAINED -> 60; else -> 0 }
        var scale = when (mode) { PerfMode.ECO -> 75; PerfMode.SUSTAINED -> 90; else -> 100 }
        var threads = when (mode) { PerfMode.ECO -> (d.threads / 2).coerceAtLeast(1); PerfMode.SUSTAINED -> (d.threads * 3 / 4).coerceAtLeast(1); else -> d.threads }
        if (mode == PerfMode.AUTO || custom) {
            if (d.tier == "basic") { fps = 60; scale = 85; why += "aparelho da faixa básica: 60 quadros e desenho a 85%" }
            if (d.powerSave) { fps = if (fps == 0) 60 else fps; why += "economia de bateria do Android ligada: no máximo 60 quadros" }
        } else why += mode.hint
        val level = if (adapts(ch)) ease.coerceIn(0, 3) else 0
        if (level > 0) {
            val cap = intArrayOf(0, 60, 45, 30)[level]; fps = if (fps == 0) cap else minOf(fps, cap)
            scale = (scale * intArrayOf(100, 85, 70, 60)[level] / 100).coerceAtLeast(50); threads = (threads * intArrayOf(4, 4, 3, 2)[level] / 4).coerceAtLeast(1)
        }
        val locked = LinkedHashSet<String>()
        if (custom) {
            ch.fps?.let { fps = it; locked += "fps" }; ch.scale?.let { scale = it; locked += "scale" }; ch.threads?.let { threads = it.coerceAtMost(d.cores); locked += "threads" }
            if (locked.isNotEmpty()) why += "escolhido por você: " + locked.joinToString { mapOf("fps" to "quadros", "scale" to "resolução", "threads" to "threads")[it]!! }
        }
        if (fps >= d.refresh) fps = 0 // a tela já não passa disso: sem limitador no meio
        return PerfPlan(mode, fps, scale, threads, if (custom) ch.sustained ?: false else mode == PerfMode.SUSTAINED, custom && ch.keepOn == true, if (custom) ch.ai else null, if (custom) ch.context else null, level, locked, why)
    }

    /** O ajuste automático mexe neste perfil? No equilibrado e na economia, não: a pessoa pediu um ritmo fixo. */
    fun adapts(ch: PerfChoices) = when (ch.mode) { PerfMode.AUTO, PerfMode.SUSTAINED -> true; PerfMode.CUSTOM -> ch.fps == null || ch.scale == null || ch.threads == null; else -> false }

    /** Threads para um motor nativo do app (IA, Linux): as do plano em vigor, já com a redução por calor. */
    fun threads(c: Context, appId: String): Int = PerfHub.plan(appId)?.threads ?: plan(c, appId).threads
    /** Mostrar o medidor sobre o app? Vale até a pessoa desligar. */
    fun meter(c: Context, appId: String) = prefs(c).getBoolean("medidor:$appId", false)
    fun meter(c: Context, appId: String, on: Boolean) { prefs(c).edit().apply { if (on) putBoolean("medidor:$appId", true) else remove("medidor:$appId") }.apply(); PerfHub.changed(appId) }

    /** Os núcleos de um plano, como máscara: os mais econômicos na economia, os mais rápidos nos outros modos. */
    fun cores(p: PerfPlan, frequencies: List<Long>): Long {
        val order = frequencies.indices.sortedWith(if (p.mode == PerfMode.ECO) compareBy({ frequencies[it] }, { it }) else compareByDescending<Int> { frequencies[it] }.thenBy { it })
        return order.take(p.threads.coerceIn(1, frequencies.size)).fold(0L) { m, i -> m or (1L shl i) }
    }

    /** Só quando há o que limitar: programas comuns do Linux não devem mudar de comportamento por causa de um perfil automático. */
    fun limits(c: Context, appId: String): PerfPlan? = (PerfHub.plan(appId) ?: plan(c, appId)).takeIf { it.limits }
}
