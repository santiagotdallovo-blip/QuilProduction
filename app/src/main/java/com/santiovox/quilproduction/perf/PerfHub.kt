package com.santiovox.quilproduction.perf

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeMethod
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * O que a página contou de si no último intervalo. Vem do app: serve para mostrar e para o ajuste automático, nunca para decidir permissão. Tudo é
 * conferido e limitado na entrada.
 */
class PageStats(
    val at: Long, val frames: Int, val fps: Float, val p50: Float, val p95: Float, val p99: Float, val worst: Float, val janks: Int, /** O app desenha por rAF? Se não, os quadros são os da tela. */ val animates: Boolean,
    val inputP50: Float?, val inputP95: Float?, val inputs: Int, val longTasks: Int, val heapMb: Float?, val gl: String,
    /** O tempo entre cada quadro do intervalo, em ms (só na medição completa), e quanto a própria conta custou à página. */
    val gaps: FloatArray, val costMs: Float,
) {
    companion object {
        fun of(o: JSONObject): PageStats {
            fun num(k: String, max: Double): Float? = o.optDouble(k).takeIf { it.isFinite() && it >= 0 }?.coerceAtMost(max)?.toFloat()
            return PageStats(
                System.currentTimeMillis(), num("frames", 1e6)?.toInt() ?: 0, num("fps", 1000.0) ?: 0f, num("p50", 60_000.0) ?: 0f, num("p95", 60_000.0) ?: 0f, num("p99", 60_000.0) ?: 0f, num("worst", 60_000.0) ?: 0f, num("janks", 1e6)?.toInt() ?: 0, o.optBoolean("animates"),
                num("inputP50", 60_000.0), num("inputP95", 60_000.0), num("inputs", 1e6)?.toInt() ?: 0, num("longTasks", 1e6)?.toInt() ?: 0, num("heapMb", 1e6), o.optString("gl").take(120),
                o.optJSONArray("gaps")?.let { a -> FloatArray(minOf(a.length(), 600)) { i -> a.optDouble(i).takeIf { it.isFinite() }?.coerceIn(0.0, 60_000.0)?.toFloat() ?: 0f } } ?: FloatArray(0), num("cost", 1000.0) ?: 0f,
            )
        }
    }
}

/** Liga a tela que executa o app (que decide e mede) à página dele (que obedece e conta), nos dois motores de navegação. */
object PerfHub {
    private val pages = ConcurrentHashMap<String, CopyOnWriteArrayList<(String, JSONObject) -> Unit>>()
    private val plans = ConcurrentHashMap<String, PerfPlan>()
    private val stats = ConcurrentHashMap<String, MutableStateFlow<PageStats?>>()
    private val meter = ConcurrentHashMap<String, Int>()
    private val revision = MutableStateFlow(0L)
    /** Muda quando alguém escolhe outro perfil: quem está com o app aberto refaz o plano. */
    val changes: StateFlow<Long> = revision
    internal fun changed(@Suppress("UNUSED_PARAMETER") appId: String) { revision.value++ }

    /** O plano do app aberto agora; null = fechado. */
    fun plan(appId: String): PerfPlan? = plans[appId]
    fun statsOf(appId: String): StateFlow<PageStats?> = stats.getOrPut(appId) { MutableStateFlow(null) }

    /** Vale para as páginas abertas e para as que abrirem. */
    fun apply(appId: String, plan: PerfPlan?) { if (plan == null) plans.remove(appId) else { val was = plans.put(appId, plan); if (was != plan) pages[appId]?.forEach { it("performance.plan", plan.json()) } } }

    /** De quanto em quanto tempo a página conta como está; 0 = não conta. [everything]: também latência de toque, tarefas longas e quadros da tela. */
    fun measure(appId: String, everyMs: Int, everything: Boolean) { val v = everyMs * 2 + if (everything) 1 else 0; if (v < 2) { meter.remove(appId); stats[appId]?.value = null } else meter[appId] = v; pages[appId]?.forEach { it("performance.meter", meterJson(appId)) } }
    private fun meterJson(appId: String): JSONObject = (meter[appId] ?: 0).let { JSONObject().put("every", it / 2).put("all", it % 2 == 1) }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["performance.watch"] = BridgeMethod { ctx, _ ->
            val id = ctx.app.id; val sid = ctx.streams.newId("perf")
            val tell: (String, JSONObject) -> Unit = { e, d -> ctx.streams.emit(sid, e, d) }
            val list = pages.getOrPut(id) { CopyOnWriteArrayList() }; if (list.size >= 32) throw BridgeException("busy", "páginas demais acompanhando o desempenho")
            list += tell
            ctx.streams.registerOrClose(sid, Closeable { list -= tell })
            JSONObject().put("sid", sid).put("plan", (plan(id) ?: PerfProfiles.plan(ctx.services.context, id)).json()).put("meter", meterJson(id))
        }
        m["performance.report"] = BridgeMethod { ctx, p -> 
            val now = PageStats.of(p); val flow = stats.getOrPut(ctx.app.id) { MutableStateFlow(null) }; val was = flow.value
            // um jogo dentro de um quadro (iframe) e a página em volta contam separado: vale quem está desenhando
            if (now.animates || was == null || !was.animates || now.at - was.at > 4_000) flow.value = now
            JSONObject()
        }
    }
}
