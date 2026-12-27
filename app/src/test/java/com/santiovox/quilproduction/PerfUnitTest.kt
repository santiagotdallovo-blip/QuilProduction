package com.santiovox.quilproduction

import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfGovernor
import com.santiovox.quilproduction.perf.PerfHistory
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AD-17 a AD-19: o plano que sai de cada perfil e o ajuste automático diante de calor e engasgo. */
class PerfUnitTest {
    private fun device(refresh: Int = 120, tier: String = "high", save: Boolean = false) = PerfProfiles.Device(refresh, 8, 4, tier, save)
    private fun plan(m: PerfMode, ease: Int = 0, d: PerfProfiles.Device = device()) = PerfProfiles.plan(PerfChoices(m), d, ease)

    @Test fun eachModeGivesItsOwnPlan() {
        plan(PerfMode.AUTO).let { assertEquals(0, it.fps); assertEquals(100, it.scale); assertEquals(4, it.threads); assertFalse(it.limits) }
        plan(PerfMode.ECO).let { assertEquals(30, it.fps); assertEquals(75, it.scale); assertEquals(2, it.threads); assertTrue(it.limits) }
        plan(PerfMode.BALANCED).let { assertEquals(60, it.fps); assertEquals(100, it.scale); assertFalse(it.limits) }
        plan(PerfMode.SUSTAINED).let { assertEquals(60, it.fps); assertEquals(90, it.scale); assertEquals(3, it.threads); assertTrue(it.sustained) }
        // numa tela de 60 quadros, um teto de 60 não é teto
        assertEquals(0, plan(PerfMode.BALANCED, d = device(60)).fps)
        assertEquals(60, plan(PerfMode.AUTO, d = device(save = true)).fps); assertEquals(85, plan(PerfMode.AUTO, d = device(tier = "basic")).scale)
    }

    @Test fun whatThePersonChoseIsNeverTouched() {
        val mine = PerfChoices(PerfMode.CUSTOM, fps = 90, threads = 6)
        for (ease in 0..3) PerfProfiles.plan(mine, device(tier = "basic", save = true), ease).let { assertEquals(90, it.fps); assertEquals(6, it.threads); assertEquals(setOf("fps", "threads"), it.locked) }
        assertTrue("o que ficou no automático ainda se ajusta", PerfProfiles.plan(mine, device(), 3).scale < 100)
        for (m in listOf(PerfMode.ECO, PerfMode.BALANCED)) { assertFalse(PerfProfiles.adapts(PerfChoices(m))); assertEquals(plan(m).copy(ease = 0), plan(m, 3)) }
        val scale = (0..3).map { plan(PerfMode.AUTO, it).scale }; assertEquals(scale.sortedDescending(), scale); assertEquals(listOf(0, 60, 45, 30), (0..3).map { plan(PerfMode.AUTO, it).fps })
    }

    @Test fun choicesSurviveTheTripAndRefuseNonsense() {
        val all = PerfChoices(PerfMode.CUSTOM, 45, 60, 3, true, false, "gpu", 4096); assertEquals(all, PerfChoices.of(JSONObject(all.json().toString())))
        assertEquals(PerfChoices(), PerfChoices.of(JSONObject(PerfChoices().json().toString()))); assertNull(PerfChoices.of(JSONObject("{}")))
        assertEquals(PerfChoices(PerfMode.CUSTOM), PerfChoices.of(JSONObject("""{"modo":"personalizado","fps":9999,"escala":"x","threads":-4,"ia":"npu","contexto":1}""")))
    }

    /** Quem pediu 30 quadros não vê 33 ms em vermelho; quem deixou livre vê. */
    @Test fun askingForThirtyFramesIsNotLate() {
        val late = com.santiovox.quilproduction.ui.lateMs(30); assertTrue("$late", 36.4f < late && late < 50f); assertTrue(34.6f > com.santiovox.quilproduction.ui.lateMs(0)); assertTrue(34.6f > com.santiovox.quilproduction.ui.lateMs(60))
    }

    /** Android 8 e 9 não dizem o calor: vale a bateria, e só então. */
    @Test fun withoutAThermalReadingTheBatteryDecides() {
        fun run(thermal: Int?, vararg temps: Float): Int { val g = PerfGovernor(); temps.forEachIndexed { i, t -> g.read(PerfGovernor.Reading(20_000L + i * 5_000L, thermal, null, null, 16.7f, batteryC = t)) }; return g.level }
        assertEquals(0, run(null, 44f, 44f, 44f, 44f)); assertEquals(1, run(null, 46f, 46f)); assertEquals(3, run(null, 51f))
        assertEquals("entre 42 e 45 não devolve nem reduz", 1, run(null, *(FloatArray(2) { 46f } + FloatArray(12) { 43.5f }))); assertEquals("esfriou", 0, run(null, *(FloatArray(2) { 46f } + FloatArray(8) { 38f })))
        assertEquals("com a leitura do Android, a bateria não opina", 0, run(0, 51f, 51f, 51f))
    }

    @Test fun coresFollowTheMode() {
        val f = listOf(1800L, 1800, 1800, 1800, 2400, 2400, 3000, 3000)
        assertEquals("os mais econômicos", 0b0000_0011L, PerfProfiles.cores(plan(PerfMode.ECO), f)); assertEquals("os mais rápidos", 0b1101_0000L, PerfProfiles.cores(plan(PerfMode.SUSTAINED), f))
        assertEquals("sem leitura de frequência ainda há núcleos", 0b0011L, PerfProfiles.cores(plan(PerfMode.ECO), List(8) { 0L })); assertEquals(1L, PerfProfiles.cores(plan(PerfMode.SUSTAINED), listOf(0L)))
    }

    /** Um aparelho de mentira: esquenta conforme o trabalho pedido e esfria sozinho. */
    private class Body(val load: Float) { var heat = 0.5f; fun step(level: Int, on: Boolean) { val work = if (on) load * floatArrayOf(1f, 0.72f, 0.5f, 0.3f)[level] else 0f; heat += (work - (heat - 0.4f)) * 0.06f } }
    private fun live(b: Body, g: PerfGovernor, from: Int, steps: Int, on: Boolean = true) = (from until from + steps).mapNotNull { i -> b.step(g.level, on); g.read(PerfGovernor.Reading(i * 5_000L, if (b.heat > 1f) 2 else 0, b.heat, if (on) 17f else null, 16.7f)) }

    @Test fun heatReducesStepByStepAndRecoversWithoutFlapping() {
        val b = Body(0.9f); val g = PerfGovernor(); val hot = live(b, g, 0, 240) // 20 minutos de carga
        assertTrue("reduziu", hot.isNotEmpty() && hot.first().to == 1); assertTrue("um passo por vez", hot.all { kotlin.math.abs(it.to - it.from) == 1 })
        assertTrue("não passa do ponto por muito tempo: ${b.heat}", b.heat < 1f)
        // alternar é o defeito: em 20 minutos cabem poucas mudanças, e cada nova tentativa demora mais que a anterior
        assertTrue("mudou ${hot.size} vezes: " + hot.joinToString { "${it.at / 1000}s ${it.from}→${it.to}" }, hot.size <= 9)
        val lowered = hot.filter { it.to < it.from }.map { it.at }; val waits = lowered.zipWithNext { a, c -> c - a }; assertEquals("as tentativas se espaçam", waits.sorted(), waits)
        val cool = live(b, g, 240, 120, on = false); assertEquals("parado, volta ao normal", 0, g.level); assertTrue(cool.all { it.to < it.from })
    }

    @Test fun jankNeedsToRepeatAndIsOnlyTradedForAnImageThatHelps() {
        fun read(g: PerfGovernor, i: Int, p95: Float?, thermal: Int? = 0) = g.read(PerfGovernor.Reading(i * 5_000L, thermal, null, p95, 16.7f))
        val g = PerfGovernor()
        assertNull(read(g, 0, 80f)); assertNull(read(g, 1, 17f)); assertNull("um engasgo solto não conta", read(g, 2, 80f)); assertNull(read(g, 3, 80f)); assertEquals(1, read(g, 4, 80f)!!.to)
        // o app continua igual: a imagem volta, e o Quil não insiste
        val undone = (5..60).mapNotNull { read(g, it, 80f) }; assertEquals(1, undone.size); assertEquals(0, undone[0].to); assertTrue(undone[0].why, undone[0].why.contains("não ajudou")); assertTrue(undone[0].at <= 40_000)
        // aqui reduzir ajuda, um passo de cada vez, e com o app fluido a qualidade volta
        val h = PerfGovernor(); fun app(level: Int) = floatArrayOf(60f, 40f, 17f, 17f)[level]
        val steps = (0..20).mapNotNull { read(h, it, app(h.level)) }; assertEquals(listOf(1, 2), steps.take(2).map { it.to })
        assertEquals("perto de desligar, vai direto ao mínimo", 3, read(h, 61, 17f, thermal = 4)!!.to)
        val still = PerfGovernor(); for (i in 0..50) assertNull("nada se mexendo não é engasgo", still.read(PerfGovernor.Reading(i * 5_000L, null, null, null, 16.7f)))
    }

    @Test fun afterTheHeatTheQualityReturnsEvenIfTheAppIsSlow() {
        val g = PerfGovernor(); fun read(i: Int, thermal: Int) = g.read(PerfGovernor.Reading(i * 5_000L, thermal, null, 24f, 16.7f))
        // 24 ms: nem fluido nem engasgado
        for (i in 0..12) read(i, 3); assertTrue(g.level >= 2); for (i in 13..60) read(i, 0); assertEquals(0, g.level)
    }

    @Test fun percentilesAreRealReadings() {
        val v = (1..100).map { it.toFloat() }.shuffled(); assertEquals(50f, PerfHistory.percentile(v, 50)); assertEquals(95f, PerfHistory.percentile(v, 95)); assertEquals(7f, PerfHistory.percentile(listOf(7f), 95)); assertNull(PerfHistory.percentile(emptyList(), 50))
    }
}
