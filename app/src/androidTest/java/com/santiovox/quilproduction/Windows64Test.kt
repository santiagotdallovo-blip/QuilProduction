package com.santiovox.quilproduction

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * AD-11 e AD-13: programas de 64 bits e .NET pelo Wine no Linux do Quil. Precisa de internet na primeira vez (baixa a Debian, o Wine e o .NET, cerca de 400 MB);
 * depois o motor fica no aparelho para os outros testes. Os programas rodam sem rede.
 */
@RunWith(AndroidJUnit4::class)
class Windows64Test {
    private val quil = QuilHarness()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dir = File(inst.targetContext.getExternalFilesDir(null), "programas64").apply { wipe(); mkdirs() }

    @Before fun ready() = quil.trusted(true)
    @After fun tearDown() { quil.cleanUp(); dir.wipe() }

    private fun install(name: String): AppEntity = runBlocking {
        val f = File(dir, name).apply { writeBytes((if (name == "cena3d.exe") inst.targetContext.assets.open("runtimes/windows/linux/$name") else inst.context.assets.open("programas/$name")).use { it.readBytes() }) }
        val s = quil.container.stager.stageUris(listOf(Uri.fromFile(f)))
        quil.container.repository.install(s.request, InstallMode.New, s.request.declaredPermissions.filter { QuilPermission.fromId(it) != null }.toSet()).also { quil.installedIds().add(it.id) }
    }
    /** Espera o estado, aceitando as confirmações do Quil como a pessoa faria. */
    private fun QuilHarness.Session.state(name: String, timeoutMs: Long = 25 * 60_000L) {
        var last = ""
        try {
            quil.waitFor(timeoutMs, "programa em «$name»") {
                inst.runOnMainSync { activity.pendingConfirm?.answer?.complete(true) }
                val now = raw("(document.querySelector('.veu')?.innerText || '').replace(/\\s+/g, ' ')"); if (now != last) { last = now; Log.i("QuilTeste", "64 bits: $now") }
                check(!now.contains("Não deu para abrir") && raw("document.body.innerText.includes('Não deu para abrir')") != "true") { "o abridor falhou" }
                raw("window.__programa?.caixa.dataset.estado || ''").trim('"').let { it == name || (it == "erro" && error("o motor falhou")) || (it == "terminou" && error("o programa saiu antes, com o código ${code()}")) }
            }
        } catch (e: Throwable) { throw AssertionError("${e.message}\n${raw("JSON.stringify({tela: document.body.innerText.slice(0, 900), m: window.__programa?.medidas, motor: window.__programa?.sessao.estado.motor.slice(-12)})")}", e) }
        Log.i("QuilTeste", "64 bits: ${raw("JSON.stringify(window.__programa.medidas)")}")
    }
    private fun QuilHarness.Session.code() = raw("window.__programa.caixa.dataset.codigo").trim('"')
    private fun QuilHarness.Session.output() = raw("window.__programa.sessao.estado.saida")
    private fun QuilHarness.Session.saved(path: String): String {
        raw("window.__s = null; __programa.gravar().then(() => Quil.fs.readText('programas/$path')).then(t => window.__s = t, e => window.__s = 'ERRO ' + e.message); 1")
        quil.waitFor(30_000, "arquivo gravado") { raw("String(window.__s)") != "\"null\"" }
        return raw("window.__s").trim('"')
    }
    /** Um dedo de verdade no ponto (x, y) da tela do Windows. A densidade vem do Android: o devicePixelRatio da página cai (×0,85) quando o modo automático economiza, e o toque caía fora. */
    private fun QuilHarness.Session.finger(x: Int, y: Int) {
        val p = raw("(() => { const r = document.querySelector('.palco canvas').getBoundingClientRect(), c = document.querySelector('.palco canvas'); return [r.left + $x * r.width / c.width, r.top + $y * r.height / c.height].join(' '); })()").trim('"').split(' ').map { it.toFloat() * web.resources.displayMetrics.density }
        val at = IntArray(2); inst.runOnMainSync { web.getLocationOnScreen(at) }
        val t = SystemClock.uptimeMillis()
        for ((action, late) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 90L)) { SystemClock.sleep(late); val e = MotionEvent.obtain(t, SystemClock.uptimeMillis(), action, at[0] + p[0], at[1] + p[1], 0); inst.sendPointerSync(e); e.recycle() }
    }

    /** Toca em «Contar» uma vez e espera o número gravado. */
    private fun QuilHarness.Session.count(at: String, expected: String) {
        finger(150, 215); var got = ""
        try { quil.waitFor(30_000, "contagem $expected") {
            SystemClock.sleep(300); got = saved(at)
            got == expected
        } } catch (e: AssertionError) {
            val shot = java.io.File(quil.context.getExternalFilesDir(null), "falha-janela.png") // a tela do momento diz se o toque caiu fora ou se o programa parou
            inst.uiAutomation.takeScreenshot()?.let { b -> shot.outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) } }
            throw AssertionError("contagem esperada $expected, veio $got (tela em $shot)", e)
        }
    }

    @Test
    fun anX64ConsoleProgramRunsWritesItsFileAndReturnsItsCode() {
        val s = quil.open(install("ola64.exe"))
        s.state("terminou"); assertEquals("7", s.code()); assertTrue(s.output(), s.output().contains("QUIL-OLA x64"))
        assertEquals("gravado pelo programa", s.saved("ola64.exe/programa/resultado.txt").replace("\\r\\n", "").trim())
    }

    @Test
    fun anX64WindowAnswersTheFingerAndKeepsItsDataWhenReopened() {
        val app = install("janela64.exe")
        var s = quil.open(app); s.state("rodando")
        fun count(expected: String) = s.count("janela64.exe/programa/contagem.txt", expected)
        count("1"); count("2"); s.close()
        s = quil.open(app); s.state("rodando"); count("3")
    }

    private fun QuilHarness.Session.later(js: String, timeoutMs: Long = 5 * 60_000L): String {
        raw("window.__s = null; (async () => { $js })().then(t => window.__s = t, e => window.__s = 'ERRO ' + e.message); 1")
        quil.waitFor(timeoutMs, "resposta da página") { inst.runOnMainSync { activity.pendingConfirm?.answer?.complete(true) }; raw("String(window.__s)") != "\"null\"" }
        return raw("window.__s").trim('"').replace("\\\"", "\"").also { if (it.startsWith("ERRO")) throw AssertionError(it) }
    }

    /** AD-12: a cena de referência abre em todas as APIs, com a mesma imagem, e o automático usa a medida deste aparelho. */
    @Test
    fun everyGraphicsPathIsMeasuredAndShowsTheSamePicture() {
        val s = quil.open(install("cena3d.exe")); s.state("rodando")
        val r = org.json.JSONObject(s.later("const m = await import(location.origin + '/_quil/runtime/windows/linux.js'); return JSON.stringify((await m.medirVideo()).medidas);"))
        Log.i("QuilTeste", "vídeo: $r"); val chosen = s.raw("window.__programa.medidas.video").trim('"'); Log.i("QuilTeste", "vídeo em uso: $chosen")
        for (api in listOf("gl", "d3d9", "d3d11", "d3d12")) assertTrue("$api no processador: $r", r.getJSONObject(api).getJSONObject("cpu").getBoolean("ok"))
        for (api in listOf("d3d9", "d3d11", "d3d12")) assertTrue("$api pelo Vulkan: $r", r.getJSONObject(api).getJSONObject("dxvk").getBoolean("ok"))
        for (api in listOf("gl", "d3d9")) assertTrue("$api pela GPU: $r", r.getJSONObject(api).getJSONObject("gpu").getBoolean("ok"))
        // a cena pede todas as bibliotecas: a principal dela é a mais nova, o Direct3D 12
        fun cost(via: String) = r.getJSONObject("d3d12").getJSONObject(via).let { it.getDouble("mediana") + it.getDouble("p95") }
        // AD-18: o limite do perfil segura o que chega à tela com a cena aberta. No emulador a GPU emulada só deixa passar de 4 a 28 mudanças por segundo da página: aqui se prova o teto, e em [theFrameLimitHoldsInsideTheProgram] que quem desenha obedece.
        fun now(): List<Double> = s.raw("window.__programa.sessao.quadros() + ' ' + performance.now()").trim('"').split(' ').map { it.toDouble() }
        fun rate(): Double { val a = now(); SystemClock.sleep(6_000); val b = now(); return (b[0] - a[0]) * 1000 / (b[1] - a[1]) }
        val free = rate(); val c = inst.targetContext; val id = quil.installedIds().last()
        PerfProfiles.choose(c, id, PerfChoices(PerfMode.CUSTOM, fps = 15)); SystemClock.sleep(1_500); val held = rate(); PerfProfiles.choose(c, id, null)
        Log.i("QuilTeste", "limite no Wine 64: livre %.1f, perfil 15 -> %.1f".format(java.util.Locale.ROOT, free, held)); assertTrue("livre $free, com 15: $held", held in 1.0..16.0)
        assertTrue("$chosen: $r", chosen.contains(if (cost("dxvk") < cost("cpu") * 0.9) "VKD3D-Proton" else "WineD3D no processador"))
    }

    /** AD-18: o limite chega a quem desenha. A própria cena conta o tempo dos seus quadros, sem depender de quão depressa a tela mostra. */
    @Test
    fun theFrameLimitHoldsInsideTheProgram() {
        val s = quil.open(install("cena3d.exe")); s.state("rodando")
        val r = org.json.JSONObject(s.later("""
            const { d } = await (await import(location.origin + '/_quil/runtime/windows/linux.js')).preparar({ net: false, bits32: false, onEstado() {}, signal: new AbortController().signal });
            await window.__programa.sessao.fechar(); await new Promise((r) => setTimeout(r, 1500));
            const x = await d.sh(`set -u; . /opt/quil/ambiente.sh; export WINEDEBUG=-all; P=/root/limite; cp -a ${'$'}Q/modelo ${'$'}P; chmod -R u+rwX ${'$'}P; mkdir -p ${'$'}P/drive_c/cena; cp ${'$'}Q/cena3d.exe ${'$'}P/drive_c/cena/; export WINEPREFIX=${'$'}P
tela 8 800x600 24 /tmp/quil-limite.vnc; cd ${'$'}P/drive_c/cena; LD_PRELOAD=${'$'}Q/quilexec.so ${'$'}WINESERVER -p60
for lim in 0 20; do QUADROS=${'$'}lim; graficos cpu dxvk dxvk; for a in d3d9 d3d11 d3d12; do R=${'$'}(LD_PRELOAD=${'$'}Q/quilexec.so timeout 40 ${'$'}W 'C:\\cena\\cena3d.exe' ${'$'}a 60 - mudo 640x480 2>/dev/null | tr -d '\r'); echo "@ ${'$'}a ${'$'}lim ${'$'}R"; done; done; ${'$'}WINESERVER -k; kill ${'$'}TELA; cd /; rm -rf /root/limite`, { timeout: 240000 });
            const o = {}; for (const m of x.stdout.matchAll(/^@ (\S+) (\d+) .*"mediana":([\d.]+)/gm)) (o[m[1]] ||= {})[m[2]] = +m[3]; return JSON.stringify(o);
        """))
        Log.i("QuilTeste", "limite dentro do programa (ms por quadro, livre e com 20): $r")
        // no Direct3D 12 o VKD3D-Proton descarta os quadros a mais em vez de segurar um jogo sem sincronia vertical (como a cena): só o que se vê obedece
        for (api in listOf("d3d9", "d3d11")) { val m = r.getJSONObject(api); assertTrue("$api: $m", m.getDouble("20") in 46.0..60.0 && m.getDouble("0") < 40.0) }
    }

    /** AD-12: som, teclado e imagem do mesmo programa, no caminho automático. */
    @Test
    fun aDirect3DProgramSoundsAndAnswersTheKeyboard() {
        val s = quil.open(install("cena3d.exe")); s.state("rodando")
        // o verde da cena em relação ao vermelho: a barra de espaço tira 60% do verde dos cubos (o fundo da área de trabalho tem muito mais verde que vermelho)
        val green = "(() => { const c = document.querySelector('.palco canvas'), d = c.getContext('2d').getImageData(60, 80, 560, 400).data; let r = 0, g = 0; for (let i = 0; i < d.length; i += 64) { r += d[i]; g += d[i + 1]; } return (g / (r + 1)).toFixed(3); })()"
        fun green() = s.raw(green).trim('"').toDouble()
        quil.waitFor(60_000, "a cena aparece") { SystemClock.sleep(200); green() in 0.5..1.2 }; SystemClock.sleep(500)
        val before = green(); s.raw("window.__programa.sessao.tocar('Space'); 1")
        quil.waitFor(20_000, "a cor da cena muda (era $before)") { SystemClock.sleep(200); green() < before * 0.85 }
        quil.waitFor(20_000, "som do programa") { SystemClock.sleep(200); s.raw("window.__programa.sessao.estado.som?.pico || 0").toDouble() > 0.2 }
        val n = s.raw("window.__programa.sessao.estado.som.blocos").toInt(); Log.i("QuilTeste", "som: $n blocos"); SystemClock.sleep(3000)
        assertTrue("em silêncio nada chega", s.raw("window.__programa.sessao.estado.som.blocos").toInt() - n < 100)
    }

    /** AD-12: pela GPU do aparelho; se ela para, o programa diz o que houve e a próxima abertura usa o processador. */
    @Test
    fun theDeviceGpuDrawsAndItsFailureIsContained() {
        val app = install("cena3d.exe"); var s = quil.open(app); s.state("rodando")
        s.later("await Quil.fs.mkdir('programas').catch(() => {}); const p = 'programas/cena3d.exe.json'; await Quil.fs.writeJSON(p, { ...(await Quil.fs.readJSON(p).catch(() => ({}))), grafico: 'gpu' }); return 'ok';"); s.close()
        s = quil.open(app); s.state("rodando"); assertTrue(s.raw("window.__programa.medidas.video"), s.raw("window.__programa.medidas.video").contains("GPU do aparelho"))
        SystemClock.sleep(1500); assertTrue("a cena continua viva", s.raw("window.__programa.caixa.dataset.estado").contains("rodando")); assertEquals(1, com.santiovox.quilproduction.runtime.LinuxGpu.count)
        com.santiovox.quilproduction.runtime.LinuxGpu.stopAll()
        quil.waitFor(30_000, "aviso da GPU") { SystemClock.sleep(200); s.raw("document.body.innerText").contains("A GPU do aparelho parou") }
        quil.waitFor(15_000, "o próximo usa o processador") { SystemClock.sleep(300); s.later("return (await Quil.fs.readJSON('programas/cena3d.exe.json')).grafico;") == "gl" }
        s.close(); quil.waitFor(20_000, "nenhum servidor gráfico sobra") { SystemClock.sleep(200); com.santiovox.quilproduction.runtime.LinuxGpu.count == 0 }
        s = quil.open(app); s.state("rodando"); assertTrue(s.raw("window.__programa.medidas.video").contains("processador"))
    }

    /** AD-13: o instalador roda, o programa que ele deixou abre, responde ao dedo e continua lá na próxima vez. */
    @Test
    fun anMsiInstallsAndItsProgramOpensFromThenOn() {
        val app = install("instala64.msi"); var s = quil.open(app); s.state("terminou"); assertEquals("0", s.code())
        quil.waitFor(15_000, "oferta de abrir") { SystemClock.sleep(200); s.raw("document.querySelector('.aviso')?.innerText || ''").contains("Janela do Quil") }
        s.raw("[...document.querySelectorAll('.aviso button')].find(b => b.textContent.startsWith('Abrir')).click(); 1")
        assertEquals("um toque só", "0", s.raw("document.querySelectorAll('.aviso button').length"))
        quil.waitFor(1_500, "resposta ao toque") { s.raw("document.body.innerText.includes('Abrindo…') || window.__programa?.caixa.dataset.estado !== 'trocando'") == "true" }; s.state("rodando")
        val at = "instala64.msi/linux/drive_c/Program Files/Quil Teste/contagem.txt"
        fun count(expected: String) = s.count(at, expected)
        count("1"); s.close(); s = quil.open(app); s.state("rodando"); count("2")
    }

    /** AD-11: um programa de 32 bits no mesmo Wine (wow64), a pedido da pessoa. Na primeira vez baixa mais 104 MB. */
    @Test
    fun a32BitWindowRunsOnTheSameWine() {
        val app = install("janela32.exe"); var s = quil.open(app); s.state("rodando", 4 * 60_000L)
        s.later("await Quil.fs.mkdir('programas').catch(() => {}); const p = 'programas/janela32.exe.json'; await Quil.fs.writeJSON(p, { ...(await Quil.fs.readJSON(p).catch(() => ({}))), motor: 'linux' }); return 'ok';"); s.close()
        s = quil.open(app); s.state("rodando"); assertEquals("linux", s.raw("window.__programa.medidas.motor").trim('"'))
        s.count("janela32.exe/programa/contagem.txt", "1")
    }

    @Test
    fun aDotNetProgramRunsOnWineMono() {
        val s = quil.open(install("ola-net.exe"))
        s.state("terminou"); assertEquals("5", s.code()); assertTrue(s.output(), s.output().contains("QUIL-NET"))
    }
}
