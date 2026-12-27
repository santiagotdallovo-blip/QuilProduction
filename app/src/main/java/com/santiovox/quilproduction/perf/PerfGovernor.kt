package com.santiovox.quilproduction.perf

/**
 * O ajuste automático (AD-19): decide o quanto reduzir (0 a 3) a partir do calor e da fluidez medida. Reage com calma: só reduz quando o problema
 * se repete, só devolve depois de um bom tempo sem ele, e a cada vez que devolver deu errado espera o dobro. Se reduzir a imagem não melhorou o
 * engasgo, desfaz: o app está lento por outro motivo, e a pessoa não perde qualidade à toa. Sem Android dentro: testado na JVM.
 */
class PerfGovernor(private val every: Long = 5_000) {
    class Reading(
        val at: Long, val thermal: Int?, /** 1,0 = o aparelho vai cortar desempenho. */ val heat: Float?, /** p95 do tempo entre quadros do app; null = nada se mexendo. */ val p95: Float?,
        /** Quanto um quadro deveria durar com o teto em vigor. */ val target: Float,
        /** De [heat]: a partir de quanto está quente, e abaixo de quanto esfriou. O Android 15+ diz os números do aparelho. */ val hotAt: Float = 0.95f, val coolAt: Float = 0.85f,
        /** Só vale quando o Android não diz o calor (8 e 9): a temperatura da bateria, em °C. */ batteryC: Float? = null,
    ) { val battery = batteryC.takeIf { thermal == null && heat == null } }
    class Decision(val at: Long, val from: Int, val to: Int, val why: String)

    var level = 0; private set
    /** Por que está reduzido: calor (devolve ao esfriar) ou engasgo (devolve ao ficar fluido). */
    private var byHeat = false
    private var hot = 0; private var slow = 0; private var calm = 0
    private var changedAt = Long.MIN_VALUE / 2; private var loweredAt = Long.MIN_VALUE / 2
    private var patience = CALM
    private val recent = ArrayDeque<Float>()
    /** Experiência em andamento: o quanto engasgava antes de reduzir, em vezes a duração certa do quadro. */
    private var before: Float? = null
    private var leaveAloneUntil = Long.MIN_VALUE / 2

    /** Uma leitura a cada ~5 s. Devolve a decisão, quando há uma. */
    fun read(r: Reading): Decision? {
        val drag = r.p95?.let { it / r.target }
        val burning = (r.thermal ?: 0) >= 2 || (r.heat ?: 0f) >= r.hotAt || (r.battery ?: 0f) >= HOT_C; val cool = (r.thermal ?: 0) <= 1 && (r.heat ?: 0f) < r.coolAt && (r.battery ?: 0f) < COOL_C
        val choking = drag != null && drag > 1.7f
        hot = if (burning) hot + 1 else 0; slow = if (choking) slow + 1 else 0; calm = if (cool && (byHeat || drag == null || drag < 1.25f)) calm + 1 else 0
        if (drag != null) { recent.addLast(drag); while (recent.size > 3) recent.removeFirst() }
        val critical = (r.thermal ?: 0) >= 4 || (r.battery ?: 0f) >= LIMIT_C; val waited = r.at - changedAt >= every * 3 - 200
        if (critical && level < 3) return change(r, 3, true, "o aparelho está perto do limite de calor")
        if (hot >= 2 && level < 3 && waited) { lateAgain(r); return change(r, level + 1, true, "o aparelho está quente" + (r.heat?.let { " (${(it * 100).toInt()}% do limite)" } ?: r.battery?.let { " (bateria a ${it.toInt()} °C)" } ?: "")) }
        val was = before
        if (was != null && recent.size == 3) {
            before = null
            if (recent.sorted()[1] > was * 0.85f && !byHeat) { leaveAloneUntil = r.at + 600_000; return change(r, level - 1, false, "reduzir a imagem não ajudou: o app está lento por outro motivo") }
        }
        // engasgo sozinho só reduz até 2: a 30 quadros quem engasga é o próprio app, e reduzir mais só pioraria a imagem
        if (slow >= 3 && level < 2 && waited && r.at >= leaveAloneUntil) {
            lateAgain(r); val now = recent.sorted()[recent.size / 2]
            return change(r, level + 1, false, "o app não acompanhava: 1 em cada 20 quadros levou ${r.p95!!.toInt()} ms ou mais").also { before = now }
        }
        if (level > 0 && calm >= patience) return change(r, level - 1, byHeat, (if (byHeat) "esfriou" else "ficou fluido") + " por ${patience * every / 1000} s").also { loweredAt = r.at }
        if (level == 0 && calm >= CALM * 8) patience = CALM
        return null
    }

    /** Devolveu há pouco e já precisou reduzir de novo: da próxima vez, espera mais. */
    private fun lateAgain(r: Reading) { if (r.at - loweredAt < 90_000) patience = (patience * 2).coerceAtMost(CALM * 8) }

    private fun change(r: Reading, to: Int, heat: Boolean, why: String): Decision {
        val d = Decision(r.at, level, to, why); level = to; byHeat = heat && to > 0; changedAt = r.at; hot = 0; slow = 0; calm = 0; recent.clear(); before = null; return d
    }

    companion object { private const val CALM = 6; private const val HOT_C = 45f; private const val COOL_C = 42f; private const val LIMIT_C = 50f }
}
