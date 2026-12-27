package com.santiovox.quilproduction.nexus

/**
 * Qual app o Quil recomenda para uma ferramenta, e por quê. Só recomenda: quem escolhe é a pessoa, e a escolha guardada dela vale mais que qualquer nota.
 * Quatro critérios, com os fatos que existem: qualidade (o que já deu certo neste aparelho), compatibilidade (idioma e versão), custo (dinheiro, tempo,
 * memória) e privacidade (para onde vão os dados). Sem medida, o critério fica neutro em vez de virar um palpite. Puro, testado na JVM.
 */
object NexusAdvice {
    class Advice(val entry: ToolEntry, val score: Int, val reasons: List<String>)

    /** Do melhor para o pior. Empate: vence quem respondeu mais vezes; depois, o nome. */
    fun rank(candidates: List<ToolEntry>, measured: Map<String, Measured>, language: String, freeMb: Int): List<Advice> {
        val fast = candidates.mapNotNull { e -> measured[e.app.id]?.takeIf { it.calls >= MIN_CALLS }?.p50Ms }.minOrNull()
        return candidates.map { e -> one(e, measured[e.app.id], language, freeMb, fast) }
            .sortedWith(compareByDescending<Advice> { it.score }.thenByDescending { measured[it.entry.app.id]?.ok ?: 0 }.thenBy { it.entry.app.name.lowercase() })
    }

    private fun one(e: ToolEntry, m: Measured?, language: String, freeMb: Int, fast: Long?): Advice {
        val c = e.contract; val why = ArrayList<String>(); var s = 0
        when (c.locality) { "internet" -> { s -= 30; why += "os dados saem pela internet" }; "lan" -> { s -= 10; why += "os dados saem pela rede local" }; else -> { s += 30; why += "os dados ficam no aparelho" } }
        if (c.cost.kind == "paid") { s -= 25; why += "pode gerar cobrança" }
        if (m != null && m.calls >= MIN_CALLS) {
            val rate = m.ok * 100 / m.calls; s += (rate - 50) * 4 / 5; why += "deu certo em ${m.ok} de ${m.calls} usos"
            if (fast != null && m.p50Ms != null && m.p50Ms <= fast && rate >= 80) { s += 8; why += "o mais rápido aqui" }
        }
        if (c.languages.isNotEmpty()) { val me = language.substringBefore('-').lowercase(); if (c.languages.any { it.substringBefore('-').lowercase() == me }) { s += 15; why += "entende o seu idioma" } else { s -= 15; why += "não cita o seu idioma" } }
        c.cost.memoryMb?.let { if (freeMb in 1 until it) { s -= 20; why += "pede mais memória do que há livre" } }
        if (Semver.major(c.version) == 0L) { s -= 5; why += "versão de teste" }
        return Advice(e, s, why)
    }

    private const val MIN_CALLS = 3
}
