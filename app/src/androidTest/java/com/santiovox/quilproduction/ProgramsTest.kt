package com.santiovox.quilproduction

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.ImportException
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * AD-11, AD-13 e AD-24: programas de Windows e de DOS importados pelo botão Importar e EXECUTADOS. Os .exe são os de tools/windows-teste (fonte no projeto).
 * Cada prova lê algo que só existe se o programa rodou: o texto que ele escreve, o arquivo que ele grava, o código com que termina.
 */
@RunWith(AndroidJUnit4::class)
class ProgramsTest {
    private val quil = QuilHarness()
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val dir = File(inst.targetContext.getExternalFilesDir(null), "programas").apply { wipe(); mkdirs() }

    @After
    fun tearDown() { quil.cleanUp(); dir.wipe() }

    private fun exe(name: String) = inst.context.assets.open("programas/$name").use { it.readBytes() }
    private fun file(name: String, bytes: ByteArray) = File(dir, name).apply { writeBytes(bytes) }
    private fun zip(name: String, vararg entries: Pair<String, ByteArray>) = File(dir, name).also { f -> ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }
    private fun install(f: File): AppEntity = runBlocking {
        val s = quil.container.stager.stageUris(listOf(Uri.fromFile(f)))
        quil.container.repository.install(s.request, InstallMode.New, s.request.declaredPermissions.filter { QuilPermission.fromId(it) != null }.toSet()).also { quil.installedIds().add(it.id) }
    }
    private fun QuilHarness.Session.state(name: String, timeoutMs: Long = 120_000) {
        try { quil.waitFor(timeoutMs, "programa em «$name»") { raw("window.__programa?.caixa.dataset.estado || ''").trim('"').let { it == name || (it == "erro" && error("o motor falhou")) } } }
        catch (e: Throwable) { throw AssertionError("${e.message}\n${raw("JSON.stringify({tela: document.body.innerText.slice(0, 900), m: window.__programa?.medidas, motor: window.__programa?.sessao.estado.motor.slice(-12)})")}", e) }
    }
    private fun QuilHarness.Session.code() = raw("window.__programa.caixa.dataset.codigo").trim('"')
    private fun QuilHarness.Session.output() = raw("window.__programa.sessao.estado.saida")
    /** O que o programa gravou, lido do armazenamento do app (sobrevive ao fechamento). */
    private fun QuilHarness.Session.saved(path: String): String {
        raw("window.__s = null; __programa.gravar().then(() => Quil.fs.readText('programas/$path')).then(t => window.__s = t, e => window.__s = 'ERRO ' + e.message); 1")
        quil.waitFor(20_000, "arquivo gravado") { raw("String(window.__s)") != "\"null\"" }
        return raw("window.__s").trim('"')
    }
    /** Toca no botão Contar (janela em 40,40; botão em 20,120 dentro dela), com a demora de um dedo, e espera a contagem chegar ao arquivo guardado. */
    private fun QuilHarness.Session.tapCount(expected: String) {
        raw(TAP.replace("#X", "150").replace("#Y", "215")); var got = ""
        try { quil.waitFor(12_000, "contagem $expected") { SystemClock.sleep(400); got = saved("janela32.exe/programa/contagem.txt"); got == expected } }
        catch (e: AssertionError) { throw AssertionError("contagem esperada $expected, veio $got", e) }
    }
    private fun timing(what: String, s: QuilHarness.Session) { Log.i("QuilTeste", "$what: ${s.raw("JSON.stringify(window.__programa.medidas)")}") }

    @Test
    fun aWin32ConsoleProgramRunsWritesItsFileAndReturnsItsCode() {
        val s = quil.open(install(file("ola32.exe", exe("ola32.exe"))))
        s.state("terminou"); assertEquals("7", s.code()); timing("Win32 de texto", s)
        assertEquals("gravado pelo programa", s.saved("ola32.exe/programa/resultado.txt").replace("\\r\\n", "").trim())
    }

    @Test
    fun aWin32WindowAnswersTouchAndKeepsItsDataWhenReopened() {
        val app = install(file("janela32.exe", exe("janela32.exe")))
        val s = quil.open(app)
        s.state("rodando"); timing("Win32 de janela", s)
        quil.waitFor(60_000, "janela desenhada") { (s.raw(PIXEL).toIntOrNull() ?: 0) > 2000 }
        // toca no botão Contar (janela em 40,40; botão em 20,120 dentro dela) com o toque da página
        s.tapCount("1"); s.tapCount("2")
        s.close()
        // sair do app com o programa aberto também conta: uma linha de compatibilidade e a «última partida» da biblioteca
        val games = quil.container.games.store; val g = runBlocking { games.byApp(app.id) }!!
        assertEquals(listOf("windows-leve"), runBlocking { games.records(g) }.map { it.engine }); assertTrue(runBlocking { games.get(g, null) }!!.lastPlayed > 0)
        val again = quil.open(app)
        again.state("rodando"); quil.waitFor(60_000, "janela de novo") { (again.raw(PIXEL).toIntOrNull() ?: 0) > 2000 }
        again.tapCount("3") // continua de onde parou
    }

    /** Num pacote com vários arquivos: Voltar e abrir o mesmo programa em seguida espera a gravação anterior. O último toque não se perde. */
    @Test
    fun goingBackAndReopeningAtOnceKeepsTheLastChange() {
        val s = quil.open(install(zip("pacote.zip", "janela32.exe" to exe("janela32.exe"), "leia.txt" to "oi".toByteArray())))
        s.state("rodando"); quil.waitFor(60_000, "janela desenhada") { (s.raw(PIXEL).toIntOrNull() ?: 0) > 2000 }
        s.tapCount("1"); s.raw(TAP.replace("#X", "150").replace("#Y", "215")); SystemClock.sleep(1_500)
        assertEquals("abriu de novo pela lista", "true", s.raw("(() => { document.getElementById('back').click(); const b = [...document.querySelectorAll('.files button')].find((x) => x.textContent.includes('janela32')); b.click(); return !!b && document.getElementById('back').disabled; })()"))
        s.state("rodando"); quil.waitFor(60_000, "janela de novo") { (s.raw(PIXEL).toIntOrNull() ?: 0) > 2000 }
        s.tapCount("3")
    }

    @Test
    fun aBatThatCallsAnExeRunsOnTheWindowsEngine() {
        val bat = "@echo off\r\ncd dados\r\nif exist ..\\marca.txt exit /b 6\r\necho x>..\\marca.txt\r\ndel leia.txt\r\n..\\ola32.exe > saida.txt\r\nif errorlevel 7 echo sete>>saida.txt\r\nexit /b 4\r\n".toByteArray()
        val app = install(zip("pacote.zip", "iniciar.bat" to bat, "ola32.exe" to exe("ola32.exe"), "dados/leia.txt" to "oi".toByteArray()))
        val s = quil.open(app)
        s.state("terminou"); assertEquals("4", s.code()); assertEquals("um .bat comum usa o motor que abre depressa", "windows-leve", s.raw("window.__programa.medidas.motor").trim('"'))
        val t = s.saved("iniciar.bat/programa/dados/saida.txt")
        assertTrue(t, t.contains("QUIL-OLA x86") && t.contains("primo 2000: 17389") && t.contains("sete"))
        assertEquals("o que o programa apagou fica apagado", "[\\\"programa/dados/leia.txt\\\"]", s.saved("iniciar.bat/apagados.json").replace("\\n", "").replace(" ", ""))
        s.close()
        val again = quil.open(app)
        again.state("terminou"); assertEquals("a segunda abertura encontra o que a primeira gravou", "6", again.code())
    }

    @Test
    fun theEngineFollowsTheProgramAndThePersonsChoice() {
        val app = install(zip("jogo.zip", "ola32.exe" to exe("ola32.exe"), "motor.dll" to "MZ...DDRAW.dll...".toByteArray()))
        val s = quil.open(app)
        s.state("terminou"); assertEquals("DirectX pede o motor que traduz o código", "windows", s.raw("window.__programa.medidas.motor").trim('"')); timing("Win32 traduzido", s)
        // a escolha guardada da pessoa vence a automática
        s.raw("window.__s = null; Quil.fs.mkdir('programas').catch(() => 0).then(() => Quil.fs.writeJSON('programas/ola32.exe.json', {motor: 'windows-leve', versao: 'winxp'})).then(() => window.__s = 'ok'); 1")
        quil.waitFor(10_000, "preferência") { s.raw("String(window.__s)") == "\"ok\"" }
        s.close()
        val again = quil.open(app)
        again.state("terminou"); assertEquals("windows-leve", again.raw("window.__programa.medidas.motor").trim('"')); assertEquals("7", again.code())
    }

    @Test
    fun aDosComRunsInDosBoxAndKeepsItsFile() {
        val s = quil.open(install(file("programa longo.com", DOS_COM)))
        s.state("terminou"); assertEquals("9", s.code()); assertTrue(s.output(), s.output().contains("QUIL DOS VIVO")); timing("DOS", s)
        s.raw("window.__s = null; __programa.sessao.ler('OI.TXT').then(b => window.__s = new TextDecoder().decode(b), e => window.__s = 'ERRO ' + e); 1")
        quil.waitFor(10_000, "arquivo do DOS") { s.raw("String(window.__s)") == "\"salvo\"" }
        assertTrue("o disco do programa foi guardado", s.saved("programa_longo.com/estado.zip").startsWith("PK"))
    }

    /** Quadros que chegaram à tela por segundo, em 5 s. */
    private fun QuilHarness.Session.framesPerSecond(): Double {
        fun now() = raw("window.__programa.sessao.quadros() + ' ' + performance.now()").trim('"').split(' ').map { it.toDouble() }
        val a = now(); SystemClock.sleep(5_000); val b = now(); return (b[0] - a[0]) * 1000 / (b[1] - a[1])
    }
    /** AD-18: o limite do perfil segura a tela do programa com ele aberto; o limite do próprio programa também, e vale o menor. */
    private fun limitHolds(what: String, app: AppEntity, s: QuilHarness.Session) {
        val c = inst.targetContext; val free = s.framesPerSecond()
        PerfProfiles.choose(c, app.id, PerfChoices(PerfMode.CUSTOM, fps = 20)); SystemClock.sleep(1_500); val held = s.framesPerSecond()
        s.raw("[...document.querySelectorAll('button')].find(b => b.textContent === 'Ajustes').click(); (() => { const d = document.querySelector('.prog-dialogo'); d.querySelector('[name=fps]').value = '15'; d.querySelector('button[value=ok]').click(); })(); 1")
        SystemClock.sleep(1_500); val own = s.framesPerSecond(); assertEquals("mudar só o limite não reabre o programa", "rodando", s.raw("window.__programa.caixa.dataset.estado").trim('"'))
        PerfProfiles.choose(c, app.id, null); Log.i("QuilTeste", "limite em $what: livre %.1f, perfil 20 -> %.1f, programa 15 -> %.1f".format(java.util.Locale.ROOT, free, held, own))
        assertTrue("$what livre: $free", free > 22); assertTrue("$what com 20: $held", held in 12.0..21.0); assertTrue("$what com 15: $own", own in 9.0..16.0)
    }

    @Test
    fun theFrameLimitHoldsADosProgram() {
        // modo 13h, a tela inteira de uma cor, a cor muda sem parar até uma tecla
        val code = intArrayOf(0xB8, 0x13, 0, 0xCD, 0x10, 0xB8, 0, 0xA0, 0x8E, 0xC0, 0xFE, 0xC3, 0x88, 0xD8, 0x88, 0xDC, 0x31, 0xFF, 0xB9, 0, 0x7D, 0xF3, 0xAB, 0xB4, 1, 0xCD, 0x16, 0x74, 0xED, 0xB8, 0, 0x4C, 0xCD, 0x21)
        val app = install(file("cores.com", ByteArray(code.size) { code[it].toByte() })); val s = quil.open(app); s.state("rodando"); limitHolds("DOS", app, s); s.close()
    }

    @Test
    fun theFrameLimitHoldsAWindowsProgram() {
        val app = install(file("laco.bat", "@echo off\r\n:a\r\necho %random% %random% %random%\r\ngoto a\r\n".toByteArray()))
        // um .bat simples abre no intérprete do Quil; o motor do Windows fica a um toque, e com a janela de texto a tela rola sem parar
        fun QuilHarness.Session.inWindows() { quil.waitFor(20_000, "o botão do Windows") { raw("[...document.querySelectorAll('button')].some(b => b.textContent === 'No Windows')") == "true" }; raw("[...document.querySelectorAll('button')].find(b => b.textContent === 'No Windows').click(); 1") }
        val first = quil.open(app)
        first.raw("window.__p = 0; Quil.fs.mkdir('programas').catch(() => {}).then(() => Quil.fs.writeJSON('programas/laco.bat.json', { console: 'sempre' })).then(() => window.__p = 1); 1"); quil.waitFor(10_000, "ajuste gravado") { first.raw("window.__p") == "1" }; first.close()
        val s = quil.open(app); s.inWindows(); s.state("rodando"); quil.waitFor(60_000, "a janela de texto") { s.raw("window.__programa.sessao.quadros()").toDouble() > 60 }; limitHolds("Windows", app, s); s.close()
    }

    @Test
    fun whatCannotRunIsRefusedWithTheReason() {
        fun refused(name: String, bytes: ByteArray, vararg say: String) {
            try { runBlocking { quil.container.stager.stageUris(listOf(Uri.fromFile(file(name, bytes)))) }; fail("$name deveria ser recusado") }
            catch (e: ImportException) { say.forEach { assertTrue("$name: ${e.message}", e.message!!.contains(it)) } }
        }
        val dll = exe("ola32.exe").also { it[u32(it, 0x3C) + 23] = (it[u32(it, 0x3C) + 23].toInt() or 0x20).toByte() }
        refused("peca.exe", dll, "Biblioteca do Windows", "não abre sozinha")
        val arm = exe("ola32.exe").also { it[u32(it, 0x3C) + 4] = 0xC4.toByte(); it[u32(it, 0x3C) + 5] = 1 }
        refused("arm.exe", arm, "ARM")
        // extensão falsa: vale o conteúdo; um texto chamado .exe abre como texto, nunca "roda"
        val s = quil.open(install(file("falso.exe", "isto é um texto".toByteArray())))
        quil.waitFor(20_000, "texto") { s.raw("document.body.innerText").contains("isto é um texto") }
        assertEquals("false", s.raw("!!window.__programa"))
    }

    private fun u32(b: ByteArray, o: Int) = (0..3).sumOf { (b[o + it].toInt() and 0xFF) shl (8 * it) }

    private companion object {
        /** Quantos pontos da faixa lilás a janela de teste desenhou. */
        const val PIXEL = "(() => { const d = document.querySelector('.palco iframe')?.contentDocument; if (!d) return 0; const c = d.getElementById('boxedwine-webgl-canvas-0'); if (!c.width || c.style.display === 'none') return 0; const p = c.getContext('2d').getImageData(0, 0, Math.min(640, c.width), Math.min(200, c.height)).data; let n = 0; for (let i = 0; i < p.length; i += 4) if (p[i] === 139 && p[i + 1] === 124 && p[i + 2] === 255) n++; return n; })()"
        const val TAP = "(() => { const f = document.querySelector('.palco iframe'), w = f.contentWindow, c = w.document.getElementById('boxedwine-webgl-canvas-0'), r = c.getBoundingClientRect(), x = r.left + #X * r.width / c.width, y = r.top + #Y * r.height / c.height; const e = (t) => w.dispatchEvent(new w.PointerEvent(t, { pointerId: 5, pointerType: 'touch', clientX: x, clientY: y, bubbles: true, cancelable: true })); e('pointerdown'); setTimeout(() => e('pointerup'), 90); return 1; })()"

        /** .COM próprio: escreve "QUIL DOS VIVO", grava OI.TXT com "salvo" e sai com o código 9. */
        val DOS_COM: ByteArray = run {
            val code = java.io.ByteArrayOutputStream(); val fix = ArrayList<Pair<Int, Int>>()
            fun b(vararg v: Int) = v.forEach { code.write(it) }
            fun dx(label: Int) { b(0xBA); fix += code.size() to label; b(0, 0) }
            b(0xB4, 9); dx(0); b(0xCD, 0x21); b(0xB4, 0x3C, 0x31, 0xC9); dx(1); b(0xCD, 0x21, 0x89, 0xC3); b(0xB4, 0x40, 0xB9, 5, 0); dx(2); b(0xCD, 0x21, 0xB4, 0x3E, 0xCD, 0x21, 0xB8, 9, 0x4C, 0xCD, 0x21)
            val data = listOf("QUIL DOS VIVO\r\n$", "OI.TXT\u0000", "salvo"); val at = IntArray(3); val out = java.io.ByteArrayOutputStream(); out.write(code.toByteArray())
            data.forEachIndexed { i, s -> at[i] = 0x100 + out.size(); out.write(s.toByteArray()) }
            out.toByteArray().also { r -> fix.forEach { (o, l) -> r[o] = at[l].toByte(); r[o + 1] = (at[l] shr 8).toByte() } }
        }
    }
}
