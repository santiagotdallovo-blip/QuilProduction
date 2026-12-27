package com.santiovox.quilproduction

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.games.CompatState
import com.santiovox.quilproduction.games.InstallJob
import com.santiovox.quilproduction.games.Shop
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfHub
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.WebViewFactory
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * AD-26: o percurso de referência inteiro, num só programa: entra na biblioteca de jogos, a pessoa escolhe o motor, ele roda aqui, tem o desempenho ajustado,
 * guarda o progresso, fecha, reabre e continua em OUTRO aparelho; no fim, um aparelho em que ele não pode rodar explica o motivo.
 * tools/percurso-final.sh roda uma fase por emulador (sair, chegar, incompativel). Fora do script o teste é pulado. O título é um programa do próprio projeto
 * (tools/windows-teste): prova o caminho, não um jogo comercial.
 */
@RunWith(AndroidJUnit4::class)
class ReferenceJourneyTest {
    private val inst = InstrumentationRegistry.getInstrumentation(); private val fase = InstrumentationRegistry.getArguments().getString("fase")
    private val quil = QuilHarness(); private val c = quil.context; private val games get() = c.container.games; private val pack get() = File(c.cacheDir, "percurso.quilcont"); private val told get() = File(c.cacheDir, "percurso.json")
    private fun note(t: String) { Log.i("QuilTeste", "[percurso] $t") }
    private fun exe(name: String) = inst.context.assets.open("programas/$name").use { it.readBytes() }

    @Test
    fun oneTitleGoesFromImportToAnotherDevice() {
        when (fase) { "sair" -> leave(); "chegar" -> arrive(); "incompativel" -> incompatible(); else -> assumeTrue("só pelo script", false) }
    }

    private fun QuilHarness.Session.running() {
        quil.waitFor(180_000, "o programa rodando") { raw("window.__programa?.caixa.dataset.estado || ''").trim('"').let { it == "rodando" || (it == "erro" && error("o motor falhou: ${raw("document.body.innerText.slice(0, 600)")}")) } }
        quil.waitFor(90_000, "a janela desenhada") { (raw(PIXEL).toIntOrNull() ?: 0) > 2000 }
    }
    private fun QuilHarness.Session.engine() = raw("window.__programa.medidas.motor").trim('"')
    private fun QuilHarness.Session.saved(path: String): String {
        raw("window.__s = null; __programa.gravar().then(() => Quil.fs.readText('programas/$path')).then(t => window.__s = t, e => window.__s = 'ERRO ' + e.message); 1")
        quil.waitFor(20_000, "arquivo gravado") { raw("String(window.__s)") != "\"null\"" }; return raw("window.__s").trim('"')
    }
    private fun QuilHarness.Session.count(expected: String) {
        raw(TAP); var got = ""
        try { quil.waitFor(20_000, "contagem $expected") { SystemClock.sleep(400); got = saved("janela32.exe/programa/contagem.txt"); got == expected } } catch (e: AssertionError) { throw AssertionError("contagem esperada $expected, veio $got", e) }
    }

    private fun leave() {
        val from = File(c.filesDir, "teste-jogos/percurso/Contador").apply { wipe(); mkdirs(); File(this, "janela32.exe").writeBytes(exe("janela32.exe")); File(this, "leia.txt").writeText("programa do próprio projeto") }
        // 1) entra pela biblioteca de jogos
        val id = runBlocking { games.store.add(Shop.LOCAL, "teste-percurso", "Contador") }; val t0 = SystemClock.elapsedRealtime(); val job = games.installer.start(id, "Contador", "pasta", from.path)
        quil.waitFor(60_000, "a instalação") { games.installer.job(job.id)?.state?.live == false }; assertEquals(games.installer.job(job.id)!!.note, InstallJob.State.DONE, games.installer.job(job.id)!!.state)
        val app = quil.app(runBlocking { games.store.get(id, null) }!!.appId!!); quil.installedIds() += app.id; assertEquals(CompatState.INSTALLED, runBlocking { games.store.get(id, null) }!!.compat); note("instalado em ${SystemClock.elapsedRealtime() - t0} ms")
        // 2) o automático escolhe um motor; a pessoa escolhe outro, e é o dela que vale
        val auto = quil.open(app); auto.running(); assertEquals("windows-leve", auto.engine())
        auto.raw("window.__s = null; Quil.fs.mkdir('programas').catch(() => 0).then(() => Quil.fs.writeJSON('programas/janela32.exe.json', { motor: 'windows' })).then(() => window.__s = 'ok'); 1"); quil.waitFor(10_000, "a escolha guardada") { auto.raw("String(window.__s)") == "\"ok\"" }; auto.close()
        val s = quil.open(app); s.running(); assertEquals("windows", s.engine()); note("motor escolhido: ${s.raw("JSON.stringify(window.__programa.medidas)")}")
        // 3) ajusta o desempenho com ele aberto, 4) usa e guarda
        PerfProfiles.choose(c, app.id, PerfChoices(PerfMode.CUSTOM, fps = 30, scale = 75)); quil.waitFor(8_000, "o novo limite") { PerfHub.plan(app.id)?.fps == 30 }
        s.count("1"); s.count("2"); s.close()
        // 5) encerra, reabre e continua: progresso, motor e desempenho
        val again = quil.open(app); again.running(); assertEquals("windows", again.engine()); assertEquals(30, PerfHub.plan(app.id)?.fps); again.count("3")
        quil.waitFor(5_000, "o registro de compatibilidade") { runBlocking { games.store.records(id) }.any { it.engine == "windows" } }; runBlocking { games.store.get(id, null) }!!.let { note("compatibilidade: ${it.compat.label}; registros: ${runBlocking { games.store.records(id) }.map { r -> r.engine }}"); assertEquals(CompatState.STARTED, it.compat); assertTrue("aparece em «jogar de novo»", it.lastPlayed > 0) }
        assertEquals("uma linha por vez que abriu", listOf("windows", "windows", "windows-leve"), runBlocking { games.store.records(id) }.filter { it.state == CompatState.STARTED }.map { it.engine }) // a instalação tem a linha dela
        // 6) sai para outro aparelho
        val p = runBlocking { Continuity.quiesce(c, app.id); Continuity.pack(c, quil.app(app.id)) }; assertEquals(p.left.toString(), 0, p.left.size); p.file.copyTo(pack, overwrite = true); p.file.delete()
        told.writeText(JSONObject().put("app", app.id).put("tamanho", pack.length()).toString()); note("pacote de ${pack.length()} bytes")
        from.parentFile!!.wipe(); quil.installedIds() -= app.id; runBlocking { games.installer.uninstall(app.id, false) }; quil.cleanUp()
    }

    private fun receiveApp(): AppEntity = runBlocking {
        val s = c.container.stager.stageOwnFile(pack, "percurso.quilcont"); val e = c.container.repository.install(s.request, InstallMode.New, emptySet()); quil.installedIds() += e.id; Continuity.apply(c, e, s.incoming!!); quil.app(e.id)
    }

    private fun arrive() {
        assertEquals(JSONObject(told.readText()).getLong("tamanho"), pack.length()); val app = receiveApp(); assertTrue("nenhuma permissão veio junto", app.grantedPermissions.isEmpty())
        val s = quil.open(app); s.running(); assertEquals("o motor escolhido veio com o programa", "windows", s.engine()); note("no outro aparelho, em ${s.raw("location.host")}: ${s.raw("JSON.stringify(window.__programa.medidas)")}")
        s.count("4"); s.close(); pack.delete(); told.delete(); quil.cleanUp()
    }

    /** Um aparelho em que nenhum app abre: o programa entra inteiro, e o Quil diz por que não abre e o que fazer, em vez de uma tela em branco. */
    private fun incompatible() {
        val why = WebViewFactory.homeNotice(c)?.takeIf { it.second }?.first; assumeTrue("aqui os apps abrem", why != null)
        val app = receiveApp(); val screen = TestScreen(); c.startActivity(RunnerActivity.intent(c, app.id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        screen.see("WebView", 30_000); val said = screen.texts().joinToString(" | "); note("aparelho sem motor: $said"); assertTrue(said, said.contains("atualiz", true))
        assertTrue("o progresso chegou e espera", File(c.container.repository.dataDir(app.id), "programas").walk().any { it.isFile && it.length() > 0 }); screen.shell("input keyevent 4"); quil.cleanUp()
        // um programa para outro processador é recusado na hora, com o motivo
        val arm = File(c.cacheDir, "arm.exe").apply { writeBytes(exe("ola32.exe").also { b -> val pe = (0..3).sumOf { (b[0x3C + it].toInt() and 0xFF) shl (8 * it) }; b[pe + 4] = 0xC4.toByte(); b[pe + 5] = 1 }) }
        val refusal = runCatching { runBlocking { c.container.stager.stageUris(listOf(Uri.fromFile(arm))) } }.exceptionOrNull()?.message.orEmpty(); arm.delete(); note("programa de ARM: $refusal"); assertTrue(refusal, refusal.contains("ARM"))
    }

    private companion object {
        /** Quantos pontos da faixa lilás a janela de teste desenhou. */
        const val PIXEL = "(() => { const d = document.querySelector('.palco iframe')?.contentDocument; if (!d) return 0; const c = d.getElementById('boxedwine-webgl-canvas-0'); if (!c || !c.width || c.style.display === 'none') return 0; const p = c.getContext('2d').getImageData(0, 0, Math.min(640, c.width), Math.min(200, c.height)).data; let n = 0; for (let i = 0; i < p.length; i += 4) if (p[i] === 139 && p[i + 1] === 124 && p[i + 2] === 255) n++; return n; })()"
        /** Um dedo no botão «Contar» do programa. */
        const val TAP = "(() => { const f = document.querySelector('.palco iframe'), w = f.contentWindow, c = w.document.getElementById('boxedwine-webgl-canvas-0'), r = c.getBoundingClientRect(), x = r.left + 150 * r.width / c.width, y = r.top + 215 * r.height / c.height; const e = (t) => w.dispatchEvent(new w.PointerEvent(t, { pointerId: 5, pointerType: 'touch', clientX: x, clientY: y, bubbles: true, cancelable: true })); e('pointerdown'); setTimeout(() => e('pointerup'), 90); return 1; })()"
    }
}
