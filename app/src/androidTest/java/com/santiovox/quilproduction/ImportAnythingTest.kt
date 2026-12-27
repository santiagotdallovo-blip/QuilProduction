package com.santiovox.quilproduction

import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.ImportException
import com.santiovox.quilproduction.importer.StagedImport
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** M-17 e M-10: um botão Importar para qualquer arquivo. Cada formato é importado e ABERTO de verdade; o teste lê o que apareceu na tela. */
@RunWith(AndroidJUnit4::class)
class ImportAnythingTest {
    private val quil = QuilHarness()
    private val dir = File(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null), "importar").apply { wipe(); mkdirs() }

    @After
    fun tearDown() { quil.cleanUp(); dir.wipe() }

    private fun file(name: String, bytes: ByteArray) = File(dir, name).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun file(name: String, text: String) = file(name, text.toByteArray())
    private fun stage(vararg files: File): StagedImport = runBlocking { quil.container.stager.stageUris(files.map { Uri.fromFile(it) }) }
    private fun install(s: StagedImport): AppEntity = runBlocking {
        quil.container.repository.install(s.request, InstallMode.New, s.request.declaredPermissions.filter { QuilPermission.fromId(it) != null }.toSet()).also { quil.installedIds().add(it.id) }
    }
    private fun open(vararg files: File) = quil.open(install(stage(*files)))
    private fun QuilHarness.Session.waitText(text: String, timeoutMs: Long = 60_000, where: String = "document.body.innerText") {
        try { quil.waitFor(timeoutMs, "«$text» na tela") { raw("String($where).includes(${org.json.JSONObject.quote(text)})") == "true" } } catch (e: AssertionError) { throw AssertionError("${e.message}\nTela: ${raw(where).take(1500)}") }
    }
    private fun zip(name: String, vararg entries: Pair<String, ByteArray>) = file(name, ByteArray(0)).also { f -> ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } } }
    private fun shot(s: QuilHarness.Session): Bitmap { SystemClock.sleep(600); return InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() }

    @Test
    fun aPythonFileRunsWithItsDataFileAndNoPermission() {
        val staged = stage(file("main.py", "import csv\nlinhas = list(csv.reader(open('dados.csv')))\nprint('soma', sum(int(l[1]) for l in linhas))"), file("dados.csv", "a,2\nb,40"))
        assertTrue(staged.request.declaredPermissions.isEmpty())
        quil.open(install(staged)).waitText("soma 42")
    }

    @Test
    fun aBatFileRunsAndAsksTheUser() {
        val s = open(file("Meu script.bat", "@echo off\r\nset /p nome=Seu nome: \r\necho Ola, %nome%!\r\nset /a x=6*7\r\necho x=%x%\r\n"))
        s.waitText("Seu nome:")
        s.raw("(() => { const i = document.querySelector('form input'); i.value = 'Ana'; i.form.requestSubmit(); })()")
        s.waitText("Ola, Ana!"); s.waitText("x=42")
    }

    @Test
    fun aDosProgramRunsInsideTheVirtualMachineAndKeepsItsFile() {
        // .COM: cria o arquivo OI.TXT e escreve na tela
        val msg = "PROGRAMA DE DOS VIVO$".toByteArray()
        val com = byteArrayOf(0xB4.toByte(), 9, 0xBA.toByte(), 8, 1, 0xCD.toByte(), 0x21, 0xC3.toByte()) + msg
        val t0 = SystemClock.elapsedRealtime()
        // o DOS comum abre no DOSBox (ProgramsTest); aqui, o computador inteiro, escolhido pela pessoa
        val app = install(stage(file("VIVO.COM", com)))
        val first = quil.open(app)
        first.raw("window.__ok = 0; Quil.fs.mkdir('programas').catch(() => 0).then(() => Quil.fs.writeJSON('programas/VIVO.COM.json', {motor: 'freedos'})).then(() => window.__ok = 1); 1")
        quil.waitFor(10_000, "preferência") { first.raw("window.__ok") == "1" }
        first.close()
        val s = quil.open(app)
        quil.waitFor(90_000, "tela do DOS") { s.raw("window.__pc ? window.__pc.text() : ''").contains("PROGRAMA DE DOS VIVO") }
        Log.i("QuilTeste", "DOS no WebView: ${SystemClock.elapsedRealtime() - t0} ms")
    }

    @Test
    fun aFlashMovieAndAnOldSiteWithFlashInsideArePlayed() {
        val swf = InstrumentationRegistry.getInstrumentation().context.assets.open("importar/verde.swf").readBytes()
        val alone = open(file("filme.swf", swf))
        assertGreen(alone, "swf sozinho")
        val old = stage(zip("velho.zip", "Index.HTM" to ("<HTML><HEAD><TITLE>Site de 1999</TITLE></HEAD><BODY BGCOLOR=white><OBJECT CLASSID=\"clsid:D27CDB6E-AE6D-11cf-96B8-444553540000\" WIDTH=300 HEIGHT=300>" +
            "<PARAM NAME=movie VALUE=\"FILMES/Verde.SWF\"><EMBED SRC=\"FILMES/Verde.SWF\" WIDTH=300 HEIGHT=300 TYPE=\"application/x-shockwave-flash\"></OBJECT></BODY></HTML>").toByteArray(), "filmes/verde.swf" to swf))
        assertEquals("Site de 1999", old.request.name)
        assertGreen(quil.open(install(old)), "site antigo")
    }

    @Test
    fun anOldSiteFindsTheBrowserFunctionsThatNoLongerExist() {
        val s = open(file("velho.html", """
            <html><head><title>Loja 2003</title><script language="JavaScript" src="phonegap.js"></script></head><body bgcolor="#ffffff"><table width="900" cellpadding="0"><tr><td id="c">x</td></tr></table>
            <script>
            var log = [];
            var db = openDatabase('Loja', '1.0', 'Loja', 1000000);
            db.transaction(function (t) {
              t.executeSql('CREATE TABLE IF NOT EXISTS itens (id INTEGER PRIMARY KEY, nome TEXT)');
              t.executeSql('INSERT INTO itens (nome) VALUES (?)', ['caneca'], function (t2, r) { log.push('id' + r.insertId);
                t2.executeSql('SELECT * FROM itens', [], function (_, q) { log.push(q.rows.length + q.rows.item(0).nome); }); });
            }, null, function () {
              db.transaction(function (t) { t.executeSql("INSERT INTO itens (nome) VALUES ('some')"); t.executeSql('ISTO NAO E SQL'); }, function (e) {
                log.push('erro' + e.code);
                db.readTransaction(function (t) { t.executeSql('SELECT count(*) n FROM itens', [], function (_, q) { log.push('restam' + q.rows.item(0).n); }); });
              });
            });
            window.attachEvent('onload', function () { log.push('attach'); });
            document.addEventListener('DOMNodeInserted', function (e) { if (e.target.id === 'novo') log.push('mutacao'); });
            document.addEventListener('deviceready', function () { log.push('deviceready:' + device.platform); var d = document.createElement('i'); d.id = 'novo'; document.body.appendChild(d); });
            var x = new ActiveXObject('Msxml2.DOMDocument'); x.loadXML('<a><b>7</b></a>'); log.push('xml' + x.documentElement.firstChild.firstChild.nodeValue);
            log.push('gl' + !!document.createElement('canvas').getContext('experimental-webgl'));
            </script></body></html>""".trimIndent()))
        for (w in listOf("id1", "1caneca", "erro5", "restam1", "attach", "mutacao", "deviceready:Android", "xml7", "gltrue")) s.waitText(w, 15_000, "log.join(' ')")
        val width = s.raw("innerWidth").toInt()
        assertTrue("largura de computador: $width", width >= 900)
        // uma página nova sem viewport continua com a largura do aparelho e sem nada disso
        val modern = open(file("novo.html", "<!doctype html><title>Novo</title><main>oi</main>"))
        assertEquals("\"undefined\"", modern.raw("typeof openDatabase")); assertTrue(modern.raw("innerWidth").toInt() < 900)
    }

    private fun assertGreen(s: QuilHarness.Session, what: String) {
        var seen = ""
        try {
            quil.waitFor(60_000, "verde do filme ($what)") {
                val b = shot(s).copy(Bitmap.Config.ARGB_8888, false)
                var green = 0
                for (y in 0 until b.height step 12) for (x in 0 until b.width step 12) { val c = b.getPixel(x, y); if (android.graphics.Color.green(c) in 140..180 && android.graphics.Color.red(c) < 30 && android.graphics.Color.blue(c) < 30) green++ }
                seen = "pontos verdes $green"; green > 60
            }
        } catch (e: AssertionError) { throw AssertionError("${e.message} ($seen)\n${s.raw("document.documentElement.outerHTML.slice(0,3000)")}") }
    }

    @Test
    fun aReactComponentFromAnAiRunsWithTailwindAndIcons() {
        val s = open(file("Contador.jsx", """
            import React, { useState } from 'react';
            import { Plus } from 'lucide-react';
            import { Card, CardTitle } from '@/components/ui/card';
            export default function Contador() {
              const [n, setN] = useState(0);
              return <Card className="p-8 bg-blue-500"><CardTitle id="t">Total: {n}</CardTitle><button id="mais" className="rounded" onClick={() => setN(n + 1)}><Plus size={20}/> somar</button></Card>;
            }""".trimIndent()))
        s.waitText("Total: 0")
        s.raw("document.getElementById('mais').click()")
        s.waitText("Total: 1")
        quil.waitFor(20_000, "estilo do Tailwind") { s.raw("getComputedStyle(document.getElementById('t').parentElement).paddingTop") == "\"32px\"" }
    }

    @Test
    fun aBookADocumentAndATableAreReadable() {
        val opf = "<package xmlns=\"http://www.idpf.org/2007/opf\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>Livro teste</dc:title></metadata><manifest><item id=\"a\" href=\"c1.xhtml\"/><item id=\"b\" href=\"c2.xhtml\"/></manifest><spine><itemref idref=\"a\"/><itemref idref=\"b\"/></spine></package>"
        fun page(t: String) = "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>x</title></head><body><p>$t</p></body></html>".toByteArray()
        val epub = open(zip("livro.epub", "mimetype" to "application/epub+zip".toByteArray(), "META-INF/container.xml" to "<container><rootfiles><rootfile full-path=\"OEBPS/l.opf\"/></rootfiles></container>".toByteArray(),
            "OEBPS/l.opf" to opf.toByteArray(), "OEBPS/c1.xhtml" to page("Capítulo um"), "OEBPS/c2.xhtml" to page("Capítulo dois")))
        epub.waitText("Capítulo um", where = "document.querySelector('iframe') && document.querySelector('iframe').contentDocument.body && document.querySelector('iframe').contentDocument.body.textContent")
        epub.raw("[...document.querySelectorAll('#tools button')].at(-1).click()")
        epub.waitText("Capítulo dois", where = "document.querySelector('iframe').contentDocument.body && document.querySelector('iframe').contentDocument.body.textContent")
        assertEquals("\"Livro teste\"", epub.raw("document.getElementById('title').textContent"))

        val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
        open(zip("carta.docx", "[Content_Types].xml" to "<Types/>".toByteArray(), "word/document.xml" to "<w:document $w><w:body><w:p><w:r><w:t>Prezada Ana,</w:t></w:r></w:p><w:tbl><w:tr><w:tc><w:p><w:r><w:t>célula</w:t></w:r></w:p></w:tc></w:tr></w:tbl></w:body></w:document>".toByteArray()))
            .apply { waitText("Prezada Ana,"); waitText("célula") }
        open(file("notas.csv", "nome;nota\nAna;10\nBia;\"9;5\"")).apply { waitText("9;5"); assertEquals("2", raw("document.querySelectorAll('tbody tr').length")) }
    }

    @Test
    fun anOldLatinPageAndItsScriptKeepTheAccentsAndAnUtf16PageOpens() {
        val latin = Charsets.ISO_8859_1
        val s = open(zip("site.zip", "index.htm" to "<html><head><meta http-equiv=Content-Type content=\"text/html; charset=iso-8859-1\"><title>Página</title></head><body>Promoção<script src=\"JS/Texto.js\"></script></body></html>".toByteArray(latin),
            "js/texto.js" to "document.write('<p id=j>coração</p>')".toByteArray(latin)))
        s.waitText("Promoção"); s.waitText("coração")
        open(file("bloco.html", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "<html><head><title>U</title></head><body>Olá em UTF-16</body></html>".toByteArray(Charsets.UTF_16LE))).waitText("Olá em UTF-16")
    }

    @Test
    fun aBuiltSiteInASubfolderFindsItsAbsoluteAndRelativeFiles() {
        val s = open(zip("projeto.zip", "package.json" to "{}".toByteArray(), "LEIAME.md" to "# oi".toByteArray(),
            "dist/index.html" to "<!doctype html><title>Compilado</title><div id=a></div><script src=\"/assets/abs.js\"></script><script src=\"rel.js\"></script>".toByteArray(),
            "dist/assets/abs.js" to "document.getElementById('a').textContent += 'absoluto '".toByteArray(), "dist/rel.js" to "document.getElementById('a').textContent += 'relativo'".toByteArray()))
        s.waitText("absoluto relativo")
    }

    @Test
    fun aFolderOfMixedFilesShowsAListAndEachOneOpens() {
        val png = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val s = open(file("foto.png", png), file("nota.md", "# Título\n\n**forte** e `código`"), file("t.json", "{\"a\":[1,2]}"))
        s.waitText("foto.png"); s.waitText("nota.md")
        s.raw("[...document.querySelectorAll('.files button')].find(b => b.textContent.includes('nota.md')).click()")
        s.waitText("Título"); assertEquals("\"forte\"", s.raw("document.querySelector('strong').textContent"))
        s.raw("document.getElementById('back').click()"); s.waitText("t.json")
        s.raw("[...document.querySelectorAll('.files button')].find(b => b.textContent.includes('foto.png')).click()")
        quil.waitFor(10_000, "imagem") { s.raw("(document.querySelector('main img') || {}).naturalWidth") == "8" }
    }

    @Test
    fun whatCannotRunIsExplainedAndNothingIsInstalled() {
        fun leftovers() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "staging").list().orEmpty().toSet()
        val before = leftovers()
        val pe = ByteArray(1024).also { it[0] = 'M'.code.toByte(); it[1] = 'Z'.code.toByte(); it[0x18] = 0x40; it[0x3C] = 0x80.toByte(); it[0x80] = 'P'.code.toByte(); it[0x81] = 'E'.code.toByte(); it[0x84] = 0xC4.toByte(); it[0x85] = 1 }
        try { stage(file("app.exe", pe)); fail("devia explicar") } catch (e: ImportException) { assertTrue(e.message!!, e.message!!.contains("nenhum motor do Quil executa") && e.message!!.contains("O que dá para fazer")) }
        assertEquals("a recusa deixou arquivos para trás", before, leftovers())
    }
}
