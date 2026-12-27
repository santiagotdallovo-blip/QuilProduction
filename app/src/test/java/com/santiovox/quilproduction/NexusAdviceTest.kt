package com.santiovox.quilproduction

import com.santiovox.quilproduction.nexus.Measured
import com.santiovox.quilproduction.nexus.NexusAdvice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** V5 AD-04: a recomendação de provedor usa fatos (medidas, contrato, aparelho) e diz por quê. */
class NexusAdviceTest {
    private fun tool(app: String, vararg kw: Pair<String, Any>, extra: String = "") = NexusTestKit.provider(app, NexusTestKit.contract(*kw, "extra" to extra)).tools.single()
    private val here = tool("aqui"); private val cloud = tool("nuvem", "network" to true, extra = ""","locality":"internet","cost":{"kind":"paid"}""")
    private fun names(m: Map<String, Measured> = emptyMap(), vararg t: com.santiovox.quilproduction.nexus.ToolEntry = arrayOf(here, cloud)) = NexusAdvice.rank(t.toList(), m, "pt-BR", 2_000).map { it.entry.app.id }

    @Test
    fun privacyAndCostDecideUntilThereAreMeasurements() {
        assertEquals(listOf("aqui", "nuvem"), names())
        val a = NexusAdvice.rank(listOf(cloud, here), emptyMap(), "pt-BR", 2_000)
        assertTrue("ficam no aparelho" in a[0].reasons.toString()); assertTrue("cobrança" in a[1].reasons.toString() && "internet" in a[1].reasons.toString())
        // duas chamadas não são prova; dez falhas são
        assertEquals("aqui", names(mapOf("aqui" to Measured(2, 0, 5, 5), "nuvem" to Measured(10, 10, 5, 5))).first())
        assertEquals("quem só falha perde até para quem cobra", "nuvem", names(mapOf("aqui" to Measured(10, 0, null, null), "nuvem" to Measured(10, 10, 90, 99))).first())
    }

    @Test
    fun languageMemoryAndSpeedCount() {
        val pt = tool("pt", extra = ""","languages":["pt","en"]"""); val en = tool("en", extra = ""","languages":["en"]"""); val heavy = tool("pesado", extra = ""","languages":["pt"],"cost":{"kind":"local","memoryMb":3000}""")
        assertEquals(listOf("pt", "pesado", "en"), names(emptyMap(), en, heavy, pt))
        val a = tool("a"); val b = tool("b")
        assertEquals("b", names(mapOf("a" to Measured(9, 9, 900, 950), "b" to Measured(9, 9, 100, 120)), a, b).first())
    }
}
