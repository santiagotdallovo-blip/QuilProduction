package com.santiovox.quilproduction

import com.santiovox.quilproduction.importer.ArchiveUnpacker
import com.santiovox.quilproduction.importer.BundleExtractor
import com.santiovox.quilproduction.importer.FormatSniffer
import com.santiovox.quilproduction.importer.Mhtml
import com.santiovox.quilproduction.importer.Utf8
import com.santiovox.quilproduction.importer.Wrappers
import com.santiovox.quilproduction.runtime.StaticFiles
import com.santiovox.quilproduction.runtime.VirtualHost
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ImportAnythingFormatsTest {
    @get:Rule val tmp = TemporaryFolder()
    private var n = 0

    private fun file(bytes: ByteArray, name: String = "f${n++}"): File = File(tmp.newFolder(), name).apply { writeBytes(bytes) }
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }
    private fun kind(bytes: ByteArray, name: String = "x.bin") = FormatSniffer.sniff(file(bytes), name).kind
    private fun kind(text: String, name: String = "x") = kind(text.toByteArray(), name)

    private fun exe(sig: String?, machine: Int = 0x8664, subsystem: Int = 2, net: Boolean = false): ByteArray {
        val out = ByteArray(1024)
        out[0] = 'M'.code.toByte(); out[1] = 'Z'.code.toByte()
        out[0x18] = if (sig == null) 0x1C else 0x40
        if (sig != null) {
            out[0x3C] = 0x80.toByte()
            sig.forEachIndexed { i, c -> out[0x80 + i] = c.code.toByte() }
            if (sig == "PE") {
                out[0x84] = machine.toByte(); out[0x85] = (machine shr 8).toByte()
                out[0x80 + 24] = 0x0B; out[0x80 + 25] = 2
                out[0x80 + 24 + 68] = subsystem.toByte()
                if (net) out[0x80 + 24 + 112 + 14 * 8] = 1
            }
        }
        return out
    }

    @Test
    fun theContentDecidesNotTheExtension() {
        assertEquals("image", kind(b(0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10), "falso.exe"))
        assertEquals(FormatSniffer.ZIP, kind(b(0x50, 0x4B, 3, 4, 0, 0), "a.jpg"))
        assertEquals("flash", kind("FWS\u0006abc".toByteArray(Charsets.ISO_8859_1)))
        assertEquals("pdf", kind("%PDF-1.7"))
        assertEquals("wasm", kind(b(0, 0x61, 0x73, 0x6D, 1, 0, 0, 0)))
        assertEquals(FormatSniffer.ARCHIVE, kind(b(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0, 4)))
        assertEquals("audio", kind("ID3\u0003".toByteArray()))
        assertEquals("video", kind(b(0, 0, 0, 0x18) + "ftypisom".toByteArray()))
        assertEquals("image", kind(b(0, 0, 0, 0x18) + "ftypavif".toByteArray()))
        assertEquals("model3d", kind("glTF\u0002".toByteArray()))
        assertEquals("archive", kind("Rar!\u001A\u0007".toByteArray())); assertEquals("archive", kind("MSCF\u0000\u0000".toByteArray()))
        assertEquals("report", kind("GGUF\u0003".toByteArray()))
        assertEquals(FormatSniffer.UNKNOWN, kind(ByteArray(300) { (it * 37).toByte() }))
    }

    @Test
    fun windowsProgramsAreToldApartFromDosPrograms() {
        assertEquals("dos", kind(exe(null), "JOGO.EXE"))
        FormatSniffer.sniff(file(exe("NE")), "ANTIGO.EXE").let { assertEquals("windows", it.kind); assertEquals("win16", it.lang) }
        val pe = FormatSniffer.sniff(file(exe("PE", net = true, subsystem = 3)), "app.exe")
        assertEquals("windows", pe.kind)
        assertEquals("x64 (64 bits)", pe.details["Processador"])
        assertEquals("console (texto)", pe.details["Tipo"])
        assertEquals("sim", pe.details[".NET"])
        assertEquals("net", pe.lang)
        assertEquals("x86", FormatSniffer.sniff(file(exe("PE", machine = 0x14C)), "a.exe").lang)
        assertEquals("x64", FormatSniffer.sniff(file(exe("PE")), "a.exe").lang)
        assertEquals("driver não abre sozinho", "report", kind(exe("PE", subsystem = 1), "x.sys"))
        val dll = FormatSniffer.sniff(file(exe("PE").also { it[0x80 + 23] = 0x20 }), "falso.exe")
        assertEquals("DLL com nome de .exe", "report", dll.kind); assertTrue(Wrappers.explain(dll).contains("não abre sozinha"))
        assertEquals("processador sem motor", "report", kind(exe("PE", machine = 0x1C4), "arm.exe"))
        val ole = b(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) + ByteArray(600)
        assertEquals("x64", FormatSniffer.sniff(file(ole + "x64;1033".toByteArray()), "i.msi").lang)
        assertEquals("x86", FormatSniffer.sniff(file(ole + "Intel;1046".toByteArray()), "i.msi").lang)
        assertEquals("ARM64", FormatSniffer.sniff(file(exe("PE", machine = 0xAA64)), "a.exe").details["Processador"])
        assertEquals("dos", kind(b(0xB4, 9, 0xBA, 8, 1, 0xCD, 0x21, 0xC3), "OLA.COM"))
        assertEquals("um .com que é texto não é programa", "text", kind("apenas um texto comum", "lista.com"))
    }

    @Test
    fun scriptsAndSourceAreRecognizedByNameShebangAndContent() {
        assertEquals("batch", kind("@echo off\r\necho oi", "x"))
        assertEquals("batch", kind("echo oi", "rodar.CMD"))
        for ((name, lang) in listOf("a.py" to "python", "a.js" to "javascript", "a.ts" to "typescript", "a.go" to "go", "a.cpp" to "cpp", "a.lua" to "lua", "a.sh" to "bash", "a.ipynb" to "python")) {
            val f = FormatSniffer.sniff(file("conteudo {}".toByteArray()), name)
            assertEquals(name, "code", f.kind); assertEquals(name, lang, f.lang)
        }
        assertEquals("python", FormatSniffer.sniff(file("#!/usr/bin/env python3\nprint(1)".toByteArray()), "sem-extensao").lang)
        assertEquals("react", kind("export default function App(){return <div className='p-4'>oi</div>}", "App.jsx"))
        assertEquals("report", kind("Get-Process", "x.ps1"))
        assertEquals("json", kind("{\"a\":1}", "dados"))
        assertEquals("csv", kind("a;b\n1;2", "t.csv"))
    }

    @Test
    fun oldPagesWithoutHtmlTagAreStillPages() {
        for (html in listOf("<title>Oi</title><p>texto", "<frameset cols=\"20%,80%\"><frame src=menu.htm></frameset>", "<center><font size=7>Bem-vindo</font></center>", "<TABLE BORDER=1><TR><TD>a</TABLE><BR>",
            "<HTML><BODY BGCOLOR=#000000></BODY></HTML>", "<!-- Gerado pelo FrontPage -->\n<title>x</title>")) assertEquals(html, FormatSniffer.HTML, kind(html, "pagina.htm"))
        assertEquals(FormatSniffer.HTML, kind(b(0xFF, 0xFE) + "<html><body>olá</body></html>".toByteArray(Charsets.UTF_16LE), "u.htm"))
        assertEquals(FormatSniffer.HTML, kind("<html><body>olá</body></html>".toByteArray(Charsets.UTF_16LE), "u.htm"))
        assertEquals(FormatSniffer.HTML, kind("<html><body>ação</body></html>".toByteArray(Charsets.ISO_8859_1), "u.htm"))
        assertEquals("image", kind("<svg xmlns='http://www.w3.org/2000/svg'/>", "a.svg"))
        assertEquals("text", kind("Se 3 < 5 e a > b, então está certo.", "nota.txt"))
    }

    @Test
    fun codeWithHtmlInsideKeepsItsLanguageWhenItHasAName() {
        assertEquals("code", kind("html = '<html><body>x</body></html>'\nprint(html)", "gera.py"))
        assertEquals("react", kind("export default () => <main><h1>x</h1></main>", "a.tsx"))
        assertEquals("batch", kind("@echo off\necho ^<html^>^<body^> > x.html", "x.bat"))
    }

    // ------------------------------------------------------------------ compactados

    private fun tar(out: OutputStream, vararg files: Pair<String, String>, link: Boolean = false) = TarArchiveOutputStream(out).use { t ->
        for ((name, text) in files) { val e = TarArchiveEntry(name); e.size = text.length.toLong(); t.putArchiveEntry(e); t.write(text.toByteArray()); t.closeArchiveEntry() }
        if (link) { val e = TarArchiveEntry("fuga", TarConstants.LF_SYMLINK); e.linkName = "/etc/passwd"; t.putArchiveEntry(e); t.closeArchiveEntry() }
    }

    @Test
    fun sevenZipAndCompressedTarsAreUnpackedWithTheSameDefenses() {
        val z = File(tmp.newFolder(), "a.7z")
        SevenZOutputFile(z).use { o ->
            for ((name, text) in listOf("site/index.html" to "<html>", "site/js/a.js" to "1")) { val e = o.createArchiveEntry(z, name); o.putArchiveEntry(e); o.write(text.toByteArray()); o.closeArchiveEntry() }
        }
        val d = File(tmp.newFolder(), "d")
        ArchiveUnpacker.extract(z, "7z", "a.7z", d)
        assertTrue("a pasta única some", File(d, "index.html").isFile && File(d, "js/a.js").isFile)

        for ((format, wrap) in listOf<Pair<String, (OutputStream) -> OutputStream>>("gz" to { GzipCompressorOutputStream(it) }, "bz2" to { BZip2CompressorOutputStream(it) }, "xz" to { XZCompressorOutputStream(it) }, "tar" to { it })) {
            val bytes = ByteArrayOutputStream()
            tar(wrap(bytes), "index.html" to "<html>$format", "b/c.txt" to "c", link = true)
            val f = file(bytes.toByteArray(), "p.tar.$format")
            assertEquals(format, FormatSniffer.sniff(f, null).lang)
            val dest = File(tmp.newFolder(), "x")
            ArchiveUnpacker.extract(f, format, f.name, dest)
            assertEquals("<html>$format", File(dest, "index.html").readText())
            assertFalse("links nunca são criados", File(dest, "fuga").exists())
        }
        val evil = ByteArrayOutputStream()
        tar(evil, "../fora.txt" to "x")
        val dest = File(tmp.newFolder(), "x")
        try { ArchiveUnpacker.extract(file(evil.toByteArray()), "tar", "e.tar", dest); fail("devia recusar") } catch (e: BundleExtractor.BundleException) { assertTrue(e.message!!.contains("sair da própria pasta")) }
        assertFalse(dest.exists())
    }

    @Test
    fun aSingleCompressedFileKeepsItsNameAndABombIsStopped() {
        val gz = ByteArrayOutputStream().also { o -> GzipCompressorOutputStream(o).use { it.write("a,b\n1,2".toByteArray()) } }
        val d = File(tmp.newFolder(), "x")
        ArchiveUnpacker.extract(file(gz.toByteArray()), "gz", "tabela.csv.gz", d)
        assertEquals("a,b\n1,2", File(d, "tabela.csv").readText())
        val bomb = ByteArrayOutputStream().also { o -> XZCompressorOutputStream(o).use { x -> repeat(64) { x.write(ByteArray(1 shl 16)) } } }
        try { ArchiveUnpacker.extract(file(bomb.toByteArray()), "xz", "b.xz", File(tmp.newFolder(), "y"), BundleExtractor.Limits(maxTotalBytes = 1 shl 20)); fail("devia parar") } catch (e: BundleExtractor.BundleException) { assertTrue(e.message!!.contains("bomba")) }
    }

    @Test
    fun zipsMadeOnOldWindowsKeepTheirAccents() {
        for (cs in listOf("IBM850", "Shift_JIS")) {
            val name = if (cs == "IBM850") "página/ação.html" else "日本/頁.html"
            val out = ByteArrayOutputStream()
            ZipOutputStream(out, Charset.forName(cs)).use { z -> z.putNextEntry(ZipEntry(name)); z.write("<html>".toByteArray()); z.closeEntry(); z.putNextEntry(ZipEntry("raiz.txt")); z.closeEntry() }
            val d = File(tmp.newFolder(), "x")
            val r = BundleExtractor.extract(file(out.toByteArray()), d)
            assertEquals(2, r.files)
            if (cs == "IBM850") assertTrue(d.walk().joinToString(), File(d, name).isFile)
            assertTrue(r.warnings.any { it.contains("UTF-8") })
        }
    }

    // ------------------------------------------------------------------ entrada e servidor de arquivos

    private fun site(vararg files: Pair<String, String>): File = tmp.newFolder().also { d -> files.forEach { (p, t) -> File(d, p).apply { parentFile!!.mkdirs(); writeText(t) } } }

    @Test
    fun theEntryOfASiteWithoutManifestIsFound() {
        assertEquals("Index.HTM", Wrappers.findEntry(site("Index.HTM" to "<html>", "b.html" to "x"))!!.first)
        assertEquals("default.htm", Wrappers.findEntry(site("default.htm" to "<html>", "b.html" to "x"))!!.first)
        assertEquals("dist/index.html", Wrappers.findEntry(site("package.json" to "{}", "dist/index.html" to "x", "exemplo/index.html" to "y", "node_modules/a/index.html" to "z"))!!.first)
        assertEquals("capa.html", Wrappers.findEntry(site("capa.html" to "<a href=p1.html><a href=p2.html>", "p1.html" to "<a href=capa.html>", "p2.html" to ""))!!.first)
        assertEquals("quadros.htm", Wrappers.findEntry(site("menu.htm" to "<a href=corpo.htm><a href=quadros.htm>", "quadros.htm" to "<FRAMESET><FRAME SRC=menu.htm>", "corpo.htm" to ""))!!.first)
        assertNull(Wrappers.findEntry(site("main.py" to "print(1)")))
    }

    @Test
    fun filesAreServedWithOldSiteTolerancesButNeverOutsideTheFolder() {
        val root = site("Index.htm" to "home", "Imagens/Logo.GIF" to "gif", "dist/index.html" to "app", "dist/assets/a.js" to "js", "a.txt" to "minúsculo")
        assertEquals("home", StaticFiles.find(root, "/", false)!!.readText())
        assertEquals("gif", StaticFiles.find(root, "/imagens/logo.gif", false)!!.readText())
        assertEquals("gif", StaticFiles.find(root, "/imagens\\logo.gif", false)!!.readText())
        assertEquals("js", StaticFiles.find(root, "/assets/a.js", false, "dist/index.html")!!.readText())
        assertEquals("app", StaticFiles.find(root, "/rota", true, "dist/index.html")!!.readText())
        assertNull(StaticFiles.find(root, "/assets/a.js", false))
        for (bad in listOf("/../x", "/imagens/../../x", "/..\\x", "/%2e%2e/x\u0000")) assertNull(bad, StaticFiles.find(root, bad, true))
        assertEquals("/", VirtualHost.startPath("index.html"))
        assertEquals("/dist/p%C3%A1gina%201.html", VirtualHost.startPath("dist/página 1.html"))
    }

    @Test
    fun wrappingListsEveryFileAndAsksOnlyForWhatItNeeds() {
        fun wrap(vararg files: Pair<String, ByteArray>): JSONObject {
            val d = tmp.newFolder()
            files.forEach { (p, c) -> File(d, "arquivo/$p").apply { parentFile!!.mkdirs(); writeBytes(c) } }
            Wrappers.wrap(d, "<html></html>", "file.teste", "Teste")
            return JSONObject(File(d, "quil.json").readText()).put("abrir", JSONObject(File(d, "abrir.json").readText()))
        }
        val py = wrap("main.py" to "print(1)".toByteArray(), "dados.csv" to "a,b".toByteArray())
        assertEquals("main.py", py.getJSONObject("abrir").getString("main"))
        assertEquals("[\"abridor\",\"pyodide\"]", py.getJSONArray("runtimes").toString())
        assertEquals("nada de permissão para Python embutido", 0, py.getJSONArray("permissions").length())
        val dos = wrap("JOGO/JOGO.EXE" to exe(null), "JOGO/INSTALL.EXE" to exe(null), "JOGO/DADOS.DAT" to b(0, 1, 2, 3, 0, 250, 251, 0, 4))
        assertEquals("JOGO/JOGO.EXE", dos.getJSONObject("abrir").getString("main"))
        assertEquals("[\"linux\",\"storage.files\"]", dos.getJSONArray("permissions").toString())
        val many = wrap("a.png" to b(0x89, 0x50, 0x4E, 0x47), "b.txt" to "oi".toByteArray())
        assertTrue("sem programa, mostra a lista", many.getJSONObject("abrir").isNull("main"))
        assertEquals(2, many.getJSONObject("abrir").getJSONArray("files").length())
        assertEquals("react", wrap("App.jsx" to "export default ()=><p/>".toByteArray()).getJSONArray("runtimes").getString(1))
    }

    @Test
    fun packagesThatAreNotSitesAreExplained() {
        assertTrue(Wrappers.explain(Wrappers.special(site("AndroidManifest.xml" to "x", "classes.dex" to "x"))!!).contains("instalado pelo próprio Android"))
        assertTrue(Wrappers.explain(Wrappers.special(site("quilpatch.json" to "{}"))!!).contains("já instalado"))
        assertEquals("office", Wrappers.special(site("[Content_Types].xml" to "x"))!!.kind)
        assertEquals("epub", Wrappers.special(site("META-INF/container.xml" to "x"))!!.kind)
        assertNull(Wrappers.special(site("index.html" to "x")))
        val src = site("package.json" to "{}", "index.html" to "<script type=module src=\"/src/main.tsx\"></script>")
        assertNotNull(Wrappers.sourceProjectNotice(src, File(src, "index.html")))
    }

    // ------------------------------------------------------------------ páginas salvas

    @Test
    fun aSavedPageBecomesAFolderWithLocalAddresses() {
        val png = java.util.Base64.getEncoder().encodeToString(b(0x89, 0x50, 0x4E, 0x47))
        val mht = listOf(
            "From: <Saved by Blink>", "Subject: x", "MIME-Version: 1.0", "Content-Type: multipart/related;", "\ttype=\"text/html\";", "\tboundary=\"----Sep\"", "", "",
            "------Sep", "Content-Type: text/html; charset=utf-8", "Content-ID: <frame@mhtml>", "Content-Transfer-Encoding: quoted-printable", "Content-Location: https://ex.com/", "",
            "<html><head><meta charset=3D\"windows-1252\"><base href=3D\"https://ex.com/\"></head><body>a=C3=A7=C3=A3o <img src=3D\"https://ex.com/a.png?x=3D1&amp;y=3D2\"><link rel=", "=3Dstylesheet href=3D\"cid:css-1\"></body></html>", "",
            "------Sep", "Content-Type: image/png", "Content-Transfer-Encoding: base64", "Content-Location: https://ex.com/a.png?x=1&y=2", "", png, "",
            "------Sep", "Content-Type: text/css", "Content-ID: <css-1>", "Content-Transfer-Encoding: 8bit", "", "body{background:url(https://ex.com/a.png?x=1&y=2)}", "", "------Sep--", "",
        ).joinToString("\r\n")
        val f = file(mht.toByteArray(), "p.mhtml")
        assertEquals(FormatSniffer.MHTML, FormatSniffer.sniff(f, "p.mhtml").kind)
        val d = File(tmp.newFolder(), "x")
        assertEquals(3, Mhtml.unpack(f, d))
        val html = File(d, "index.html").readText()
        assertTrue(html, html.contains("ação") && html.contains("src=\"arquivos/1.png\"") && html.contains("href=\"arquivos/2.css\""))
        assertFalse(html, html.contains("ex.com") || html.contains("windows-1252"))
        assertEquals("body{background:url(../arquivos/1.png)}", File(d, "arquivos/2.css").readText().trim())
        assertEquals(4, File(d, "arquivos/1.png").length())
        assertTrue(Utf8.isValid(File(d, "index.html")))
    }
}
