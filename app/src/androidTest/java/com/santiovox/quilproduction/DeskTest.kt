package com.santiovox.quilproduction

import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.desk.DocText
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** AD-23: arquivos, compactados e leitura em voz alta pela tela do Quil, com o que dá certo e o que dá errado, e sem internet. */
@RunWith(AndroidJUnit4::class)
class DeskTest {
    private val quil = QuilHarness(); private val c get() = quil.context; private val screen = TestScreen(); private lateinit var dir: File

    @Before fun before() { dir = File(FileDesk.own(c), "Pasta de teste").apply { wipe(); mkdirs() } }
    @After fun after() { ReadAloud.close(c); FileDesk.seen(); dir.wipe(); File(FileDesk.own(c), "Aviso curto.wav").delete(); screen.shell("input keyevent KEYCODE_HOME"); quil.cleanUp() }

    private fun sample(name: String) = File(dir, name).also { f -> quil.instrumentation.context.assets.open("compactados/$name").use { i -> f.outputStream().use { i.copyTo(it) } } }
    private fun open(route: String) { c.startActivity(Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, route).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
    private fun finished(what: String): FileDesk.End { quil.waitFor(60_000, what) { FileDesk.work.value == null && FileDesk.end.value != null }; return FileDesk.end.value!! }
    private fun names() = dir.list()!!.sorted()

    @Test fun compressedFilesAreOpenedExtractedAndRefusedFromTheScreen() {
        sample("rar5_compressed.rar"); sample("rar5_bad_tables.rar"); sample("zip_winzip_aes256.zip")
        open("arquivos"); screen.tap("Pasta de teste"); screen.tap("rar5_compressed.rar"); screen.tap("Ver o que tem dentro"); screen.see("test.bin"); screen.tap("Extrair tudo")
        val a = finished("RAR extraído"); assertTrue(a.text, a.ok && a.at!!.walkTopDown().any { it.name == "test.bin" && it.length() > 0 }); FileDesk.seen()
        open("arquivos"); screen.tap("Pasta de teste"); val before = names(); screen.tap("rar5_bad_tables.rar"); screen.tap("Extrair aqui")
        val b = finished("RAR danificado"); assertFalse("um arquivo danificado não pode dar certo: ${b.text}", b.ok); assertTrue(b.text, b.text.isNotBlank()); assertEquals("sobrou parte do danificado", before, names()); screen.see(b.text.take(40)); FileDesk.seen()
        open("arquivos"); screen.tap("Pasta de teste"); screen.tap("zip_winzip_aes256.zip"); screen.tap("Extrair aqui"); quil.waitFor(20_000, "pede a senha") { FileDesk.end.value?.password == true }
        screen.see("Senha"); screen.type("errada"); FileDesk.end.value!!.retry!!("errada"); quil.waitFor(20_000, "senha errada") { FileDesk.work.value == null && FileDesk.end.value?.password == true }
        assertFalse(File(dir, "zip_winzip_aes256").exists()); FileDesk.end.value!!.retry!!("password"); val d = finished("zip com senha"); assertTrue(d.text, d.ok); assertEquals(6818L, File(dir, "zip_winzip_aes256/README").length())
    }

    @Test fun documentsBecomeReadableText() = runBlocking {
        val said = "A ação começou às três horas."
        fun zip(name: String, vararg parts: Pair<String, String>) = File(dir, name).also { f -> ZipOutputStream(f.outputStream()).use { z -> parts.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } } }
        val docx = zip("ata.docx", "word/document.xml" to "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p><w:r><w:t>A ação começou </w:t></w:r><w:r><w:t>às três horas.</w:t></w:r></w:p><w:p><w:r><w:t>Fim.</w:t></w:r></w:p></w:body></w:document>")
        val odt = zip("ata.odt", "content.xml" to "<office:document-content xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\"><office:body><office:text><text:p>$said</text:p><text:p>Fim.</text:p></office:text></office:body></office:document-content>")
        val epub = zip("livro.epub", "META-INF/container.xml" to "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"O/c.opf\"/></rootfiles></container>",
            "O/c.opf" to "<package xmlns=\"http://www.idpf.org/2007/opf\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><metadata><dc:title>Livro</dc:title></metadata><manifest><item id=\"b\" href=\"dois.xhtml\"/><item id=\"a\" href=\"um.xhtml\"/></manifest><spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>",
            "O/um.xhtml" to "<html><body><p>$said</p></body></html>", "O/dois.xhtml" to "<html><body><script>nada()</script><p>Fim.</p></body></html>")
        val html = File(dir, "p.html").apply { writeText("<html><head><title>x</title><style>p{color:red}</style></head><body><p>$said</p><p>Fim.</p></body></html>") }
        for (f in listOf(docx, odt, epub, html)) { val t = DocText.read(c, f).text; assertTrue("${f.name}: $t", said in t && "Fim." in t && t.indexOf(said) < t.indexOf("Fim.")); assertFalse("${f.name}: código virou fala: $t", "nada()" in t || "color" in t) }
        val pdf = File(dir, "conta.pdf"); PdfDocument().run { repeat(2) { n -> val p = startPage(PdfDocument.PageInfo.Builder(595, 842, n + 1).create()); p.canvas.drawText(if (n == 0) "A conta vence na sexta-feira." else "Segunda pagina do documento.", 60f, 120f, Paint().apply { textSize = 24f }); finishPage(p) }; pdf.outputStream().use { writeTo(it) }; close() }
        val seen = ArrayList<Pair<Int, Int>>(); val p = DocText.read(c, pdf, tell = { a, b -> seen += a to b }); assertTrue(p.text, "conta vence na sexta" in p.text && "Segunda pagina" in p.text); assertEquals(2, seen.last().second)
        val torn = zip("torto.docx", "word/document.xml" to "<w:document xmlns:w=\"x\"><w:body></w:p></w:document>"); val x = runCatching { DocText.read(c, torn) }.exceptionOrNull(); assertTrue("$x", x is com.santiovox.quilproduction.runtime.BridgeException && "danificado" in x.message!!)
        val broken = File(dir, "ruim.docx").apply { writeBytes(docx.readBytes().copyOf(60)) }; val e = runCatching { DocText.read(c, broken) }.exceptionOrNull(); assertTrue("$e", e is com.santiovox.quilproduction.runtime.BridgeException && e.message!!.isNotBlank())
    }

    /** O texto continua sendo lido depois que a pessoa sai do Quil e apaga a tela: cada parte pede o som de novo ao Android. */
    @Test fun readingGoesOnWithTheScreenOff() {
        val text = (1..9).joinToString("\n\n") { "Parte $it do texto, lida com a tela apagada, sem parar no meio do caminho." }; val seen = java.util.concurrent.CopyOnWriteArraySet<Int>()
        open("leitura"); SystemClock.sleep(1_500); quil.instrumentation.runOnMainSync { ReadAloud.open(c, "Tela apagada", text); ReadAloud.play(c) }
        quil.waitFor(15_000, "primeira palavra") { ReadAloud.state.value?.word != null }; screen.shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(500); screen.shell("input keyevent KEYCODE_SLEEP")
        try {
            val end = SystemClock.elapsedRealtime() + 80_000; while (SystemClock.elapsedRealtime() < end) { val s = ReadAloud.state.value!!; seen += s.at; if (!s.playing) break; SystemClock.sleep(100) }
            val s = ReadAloud.state.value!!; Log.i("QuilTeste", "leitura com a tela apagada: partes $seen, erro ${s.error}"); assertNull(s.error); assertFalse("parou no meio: $seen", s.playing); assertEquals((0..8).toSet(), seen.toSet())
        } finally { screen.shell("input keyevent KEYCODE_WAKEUP"); screen.shell("wm dismiss-keyguard") }
    }

    /** Um fone de verdade para o Android (tecla de aparelho, que atravessa a tela apagada); antes do 12 não há como criá-lo e vai o comando do sistema. */
    private fun headset(fone: VirtualKeys?, key: Int, old: String) { if (fone != null) fone.press(key) else screen.shell("media dispatch $old") }

    /** Pausar em qualquer instante segura: nem a palavra que estava saindo nem o trecho seguinte passam por cima da pausa. */
    @Test fun pausingAtAnyMomentHolds() {
        quil.instrumentation.runOnMainSync { ReadAloud.open(c, "Pausas", (1..40).joinToString("\n\n") { "Um dois três." }) }; val lost = ArrayList<String>(); val chance = java.util.Random(7)
        repeat(120) { i ->
            quil.instrumentation.runOnMainSync { ReadAloud.play(c) }; Thread.sleep(if (i < 5) 700L else 40L + chance.nextInt(260))
            quil.instrumentation.runOnMainSync { ReadAloud.pause(c) }; val a = ReadAloud.state.value!!; Thread.sleep(90); val b = ReadAloud.state.value!!
            if (a.playing || b.playing || a.at != b.at || a.word != b.word) lost += "$i: ${a.playing}/${b.playing} ${a.at}->${b.at} ${a.word}->${b.word}"
        }
        Log.i("QuilTeste", "pausas perdidas: ${lost.size} de 120 $lost"); assertTrue(lost.toString(), lost.isEmpty())
    }

    /** Pausar e continuar pelo botão do fone, com a tela apagada: na pausa o Quil solta o serviço, e o Android precisa deixar que ele volte a falar. */
    @Test fun theHeadsetButtonPausesAndContinuesWithTheScreenOff() {
        val text = (1..12).joinToString("\n\n") { "Trecho $it, ouvido pelo fone com a tela apagada, do começo ao fim." }
        val fone = if (android.os.Build.VERSION.SDK_INT >= 31) VirtualKeys("Fone de teste", listOf(VirtualKeys.PLAY, VirtualKeys.PAUSE)) else null
        open("leitura"); SystemClock.sleep(1_500); quil.instrumentation.runOnMainSync { ReadAloud.open(c, "Fone", text); ReadAloud.play(c) }
        quil.waitFor(15_000, "primeira palavra") { ReadAloud.state.value?.word != null }; screen.shell("input keyevent KEYCODE_HOME"); SystemClock.sleep(500); screen.shell("input keyevent KEYCODE_SLEEP")
        try {
            SystemClock.sleep(3_000); headset(fone, VirtualKeys.PAUSE, "pause"); quil.waitFor(10_000, "o fone pausa") { ReadAloud.state.value?.playing == false }; val at = ReadAloud.state.value!!.at
            SystemClock.sleep(15_000); headset(fone, VirtualKeys.PLAY, "play"); quil.waitFor(15_000, "o fone continua") { ReadAloud.state.value!!.let { it.error != null || it.playing && it.at > at } }
            val s = ReadAloud.state.value!!; Log.i("QuilTeste", "fone com a tela apagada: parou em $at, seguiu em ${s.at}, erro ${s.error}"); assertNull(s.error)
        } finally { fone?.close(); screen.shell("input keyevent KEYCODE_WAKEUP"); screen.shell("wm dismiss-keyguard") }
    }

    @Test fun portugueseIsReadWithoutInternetAndSavedAsAudio() {
        val f = File(dir, "Aviso curto.txt").apply { writeText("O ônibus para a escola sai às sete da manhã.\n\nNão se esqueça de levar o lanche e a água.") }
        screen.shell("cmd connectivity airplane-mode enable"); try {
            SystemClock.sleep(1_500); open("arquivos"); screen.tap("Pasta de teste"); screen.tap("Aviso curto.txt"); screen.tap("Ler em voz alta")
            quil.waitFor(20_000, "texto carregado: ${ReadAloud.problem.value}") { ReadAloud.state.value != null }; val s = ReadAloud.state.value!!; assertEquals("pt", s.lang?.take(2)); assertEquals(2, s.parts.size); assertTrue(ReadAloud.voice(c).file, ReadAloud.voice(c).file.startsWith("roa/pt"))
            val t = SystemClock.elapsedRealtime(); quil.instrumentation.runOnMainSync { if (!ReadAloud.state.value!!.playing) ReadAloud.play(c) }; quil.waitFor(15_000, "primeira palavra") { ReadAloud.state.value?.word != null }; Log.i("QuilTeste", "leitura: primeira palavra em ${SystemClock.elapsedRealtime() - t} ms, modo avião")
            quil.waitFor(30_000, "segunda parte") { ReadAloud.state.value?.at == 1 }; quil.waitFor(30_000, "fim da leitura") { ReadAloud.state.value?.playing == false }; assertNull(ReadAloud.state.value!!.error)
            assertTrue(ReadAloud.save(c)); val e = finished("áudio gravado"); assertTrue(e.text, e.ok); val wav = e.at!!.readBytes(); assertEquals("RIFF", String(wav, 0, 4)); assertTrue("tamanho ${wav.size}", wav.size > 150_000)
        } finally { screen.shell("cmd connectivity airplane-mode disable") }
    }
}
