package com.santiovox.quilproduction

import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfHistory
import com.santiovox.quilproduction.perf.PerfHub
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.runtime.WebEngine
import com.santiovox.quilproduction.runtime.WebEngines
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AD-17 a AD-20 no aparelho: cada opção muda o que a página, a IA e o Linux recebem, e o que se mede é o que aconteceu. */
@RunWith(AndroidJUnit4::class)
class PerfTest {
    private val quil = QuilHarness(); private val c get() = quil.context; private val screen = TestScreen()

    @After fun after() { if (android.os.Build.VERSION.SDK_INT >= 29) screen.shell("cmd thermalservice reset") else screen.shell("dumpsys battery reset"); quil.cleanUp() }
    private fun note(t: String) = Log.i("QuilTeste", "[desempenho] $t")
    private fun choose(a: AppEntity, p: PerfChoices?) = PerfProfiles.choose(c, a.id, p)

    /** Conta os quadros por [ms]. Sem pintar nada: no emulador sem janela cada pintura custa ~85 ms (medido), e o que se prova aqui é o ritmo. */
    private fun measure(s: QuilHarness.Session, ms: Int = 2000): JSONObject = s.obj("""
        const t0 = performance.now(); let n = 0, cancelado = 0;
        cancelAnimationFrame(requestAnimationFrame(() => cancelado++));
        await new Promise(ok => { const f = t => { n++; performance.now() - t0 < $ms ? requestAnimationFrame(f) : ok(); }; requestAnimationFrame(f); });
        const p = Quil.performance.current(); return { qps: (n - 1) * 1000 / (performance.now() - t0), dpr: devicePixelRatio, threads: navigator.hardwareConcurrency, modo: p.mode, teto: p.fps, cancelado }""")

    @Test fun twoAppsKeepOppositeProfilesAfterReopeningInBothEngines() {
        val many = minOf(5, Runtime.getRuntime().availableProcessors() - 1) // diferente do que o aparelho tem, para provar que é a escolha que vale
        for (e in WebEngine.entries.filter { it == WebEngine.GECKO || com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null }) {
            val a = quil.install("Economico ${e.id}"); val b = quil.install("Solto ${e.id}"); val auto = quil.install("Automatico ${e.id}"); runBlocking { for (x in listOf(a, b, auto)) WebEngines.choose(c, x.id, e) }
            choose(a, PerfChoices(PerfMode.CUSTOM, fps = 20, scale = 50, threads = 1)); choose(b, PerfChoices(PerfMode.CUSTOM, fps = 0, scale = 100, threads = many))
            val plain = quil.open(auto).let { s -> measure(s).also { s.close() } }; note("${e.id} automático: $plain")
            repeat(2) { turn ->
                val x = quil.open(a).let { s -> measure(s).also { s.close() } }; val y = quil.open(b).let { s -> measure(s).also { s.close() } }; note("${e.id} volta $turn: $x / $y")
                assertTrue("teto de 20: $x", x.getDouble("qps") in 17.0..21.0); assertTrue("sem teto: $y", y.getDouble("qps") > 35)
                assertEquals(plain.getDouble("dpr") / 2, x.getDouble("dpr"), 0.01); assertEquals(plain.getDouble("dpr"), y.getDouble("dpr"), 0.01); assertEquals(1, x.getInt("threads")); assertEquals(many, y.getInt("threads")); assertEquals(0, x.getInt("cancelado"))
            }
            assertEquals("no automático o app vê o aparelho como ele é", Runtime.getRuntime().availableProcessors(), plain.getInt("threads"))
        }
        assertEquals("personalizado", PerfProfiles.own(c).values.first().mode.id)
    }

    /** Finge o calor: 0 = frio, 3 = quente, 4 = no limite. No Android 8 e 9 ele não existe para os apps, e o Quil olha a temperatura da bateria. */
    private fun heat(status: Int) { if (android.os.Build.VERSION.SDK_INT >= 29) screen.shell("cmd thermalservice override-status $status") else screen.shell("dumpsys battery set temp ${when (status) { 0 -> 300; 3 -> 460; else -> 510 }}") }

    @Test fun aChangeReachesTheOpenAppAndHeatReducesAndGivesBack() {
        val a = quil.install("Vivo"); val s = quil.open(a)
        s.raw("window.avisos = []; window.tamanhos = 0; addEventListener('resize', () => tamanhos++); Quil.performance.onChange(p => avisos.push(p.mode + ':' + p.fps + ':' + p.reduced)); 0")
        choose(a, PerfChoices(PerfMode.ECO)); quil.waitFor(8_000, "o app saber da economia") { s.read("avisos.length") != "0" }
        measure(s).let { note("economia ao vivo: $it"); assertTrue("$it", it.getDouble("qps") in 26.0..31.5) }; assertTrue(s.read("tamanhos").toInt() >= 1)
        choose(a, null); quil.waitFor(8_000, "voltar ao automático") { PerfHub.plan(a.id)?.mode == PerfMode.AUTO }
        s.raw("(function f() { requestAnimationFrame(f); })(); 0")
        heat(3); val t0 = SystemClock.elapsedRealtime()
        quil.waitFor(45_000, "reduzir com o aparelho quente") { (PerfHub.plan(a.id)?.ease ?: 0) >= 1 }; note("reduziu em ${SystemClock.elapsedRealtime() - t0} ms")
        measure(s).let { note("quente: $it"); assertTrue("$it", it.getDouble("qps") <= 62 && it.getDouble("dpr") < c.resources.displayMetrics.density) }
        heat(0); val from = PerfHub.plan(a.id)!!.ease
        quil.waitFor(120_000, "devolver ao esfriar") { PerfHub.plan(a.id)!!.ease < from }
        quil.waitFor(3_000, "registro") { PerfHistory.decisions(c, a.id).size >= 2 }; note(PerfHistory.decisions(c, a.id).joinToString { "${it.from}→${it.to} ${it.why}" })
        // o que a pessoa trava não muda nem no calor
        choose(a, PerfChoices(PerfMode.CUSTOM, fps = 45, scale = 100, threads = 2)); heat(4); SystemClock.sleep(14_000); assertEquals(0, PerfHub.plan(a.id)!!.ease); assertEquals(45, PerfHub.plan(a.id)!!.fps)
        s.close()
    }

    @Test fun theMeterShowsWhatIsHappeningAndKeepsTheRun() {
        val a = quil.install("Medido"); PerfProfiles.meter(c, a.id, true); choose(a, PerfChoices(PerfMode.CUSTOM, fps = 30)); val s = quil.open(a)
        s.raw("var k = document.body.appendChild(document.createElement('canvas')), g = k.getContext('webgl'); (function f() { requestAnimationFrame(f); })(); 0")
        screen.tap("Medidor de desempenho"); screen.see("Quadros (mediana, p95)"); screen.see("webgl · "); screen.see("indisponível") // o emulador não informa tudo, e a tela diz isso
        screen.tap("Medir 60 s"); quil.waitFor(80_000, "a medição de 60 s") { PerfHistory.runs(c, a.id).isNotEmpty() }
        val r = PerfHistory.runs(c, a.id).first(); note("medição: ${r.json()}")
        assertTrue("$r", r.fps in 27f..31.5f && r.samples >= 1500 && r.seconds == 60 && r.p50 in 16f..46f && r.p95 >= r.p50 /* o ritmo segue a tela: a 60 Hz são 33 ms sempre; a 45 Hz, 22 e 45 ms alternados (medido no Android 9) */ && r.gl.startsWith("webgl")); assertTrue("custo do medidor: ${r.meterCost}%", r.meterCost < 5f); assertNotNull(r.ramMb)
        screen.see("Medição guardada"); screen.tap("Esconder"); screen.gone("Medidor de desempenho"); assertTrue(!PerfProfiles.meter(c, a.id)); s.close()
    }

    @Test fun linuxProgramsRespectTheLimit() {
        org.junit.Assume.assumeTrue(com.santiovox.quilproduction.runtime.TermuxInternal.available(c)); quil.trusted(true)
        val a = quil.install("Nucleos", listOf("termux")); val s = quil.open(a); val ask = "return { t: (await Quil.termux.run('sh', ['-c', 'nproc; echo ${'$'}OMP_NUM_THREADS'])).stdout.trim().replace(/\\s+/g, ' ') }"
        val free = s.jsConfirming("livre", ask).getString("t"); choose(a, PerfChoices(PerfMode.CUSTOM, threads = 2)); quil.waitFor(8_000, "o novo plano") { PerfHub.plan(a.id)?.let { it.limits && it.threads == 2 } == true }
        val tied = s.obj(ask).getString("t"); note("linux: livre «$free», com 2 threads «$tied»"); assertEquals("2 2", tied); assertTrue(free.substringBefore(' ').toInt() > 2); s.close()
    }

    @Test fun theDeviceScreenMeasuresAndComparesWithItself() {
        PerfHistory.forget(c, "_aparelho"); c.startActivity(MainActivity.at(c, "desempenho")); screen.see("Perfil de todos os apps", 30_000)
        val r = List(2) { com.santiovox.quilproduction.perf.Bench.run(c) {} }; r.forEach { note("velocidade: ${it.json()}") }
        assertTrue(r.all { it.single > 10 && it.multi > it.single && it.memory > 0.2 && it.write > 1 }); assertTrue("repetível: ${r.map { it.single }}", r.maxOf { it.single } / r.minOf { it.single } < 1.6)
    }
}
