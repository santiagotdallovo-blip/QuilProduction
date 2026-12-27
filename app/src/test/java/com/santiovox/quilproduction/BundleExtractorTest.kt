package com.santiovox.quilproduction

import com.santiovox.quilproduction.importer.BundleExtractor
import com.santiovox.quilproduction.importer.BundleExtractor.BundleException
import com.santiovox.quilproduction.runtime.StaticFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** O pacote .quil é arquivo de terceiros: zip-slip, bomba de descompressão e nomes ambíguos têm de falhar. */
class BundleExtractorTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val f = tmp.newFile()
        ZipOutputStream(f.outputStream()).use { z ->
            for ((name, data) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(data)
                z.closeEntry()
            }
        }
        return f
    }

    private fun s(text: String) = text.toByteArray()
    private fun out() = File(tmp.root, "out" + System.nanoTime())

    private fun expectFailure(zip: File, limits: BundleExtractor.Limits = BundleExtractor.Limits(), contains: String? = null) {
        val dest = out()
        try {
            BundleExtractor.extract(zip, dest, limits)
            fail("o pacote devia ser recusado")
        } catch (e: BundleException) {
            if (contains != null) assertTrue("mensagem: ${e.message}", e.message!!.contains(contains, ignoreCase = true))
        }
        assertFalse("nada pode ficar em disco depois de uma falha", dest.exists())
    }

    @Test
    fun extractsFilesAndFolders() {
        val dest = out()
        val r = BundleExtractor.extract(zip("index.html" to s("<html>"), "js/app.js" to s("x"), "img/a.png" to ByteArray(10)), dest)
        assertEquals(3, r.files)
        assertEquals(6L + 1L + 10L, r.totalBytes)
        assertTrue(File(dest, "js/app.js").isFile)
        assertEquals("<html>", File(dest, "index.html").readText())
    }

    @Test
    fun zipSlipIsRefused() {
        for (name in listOf("../fora.txt", "a/../../fora.txt", "/etc/passwd", "C:/Windows/x.txt", "..\\fora.txt", "ok/..\\..\\x")) {
            expectFailure(zip("index.html" to s("x"), name to s("pwned")))
        }
        assertFalse(File(tmp.root, "fora.txt").exists())
    }

    @Test
    fun nullByteInNameIsRefused() {
        expectFailure(zip("index.html" to s("x"), "a\u0000b" to s("x")))
    }

    @Test
    fun decompressionBombIsStoppedByRealBytes() {
        val big = ByteArray(5 * 1024 * 1024) // comprime a quase nada
        expectFailure(zip("index.html" to s("x"), "zero.bin" to big), BundleExtractor.Limits(maxTotalBytes = 1024 * 1024), "bomba")
        expectFailure(zip("index.html" to s("x"), "zero.bin" to big), BundleExtractor.Limits(maxFileBytes = 1024 * 1024), "grande demais")
    }

    @Test
    fun tooManyEntriesIsRefused() {
        val entries = (1..30).map { "f$it.txt" to s("x") }.toTypedArray()
        expectFailure(zip(*entries), BundleExtractor.Limits(maxEntries = 10), "demais")
    }

    @Test
    fun duplicateAndCaseInsensitiveDuplicateNamesAreRefused() {
        // O ZipOutputStream do Java não deixa criar duas entradas iguais: fabrica o zip trocando os bytes do nome depois.
        val f = zip("index.htmX" to s("a"), "index.html" to s("b"))
        val bytes = f.readBytes()
        val needle = "index.htmX".toByteArray()
        var i = 0
        while (i <= bytes.size - needle.size) {
            if (bytes.copyOfRange(i, i + needle.size).contentEquals(needle)) bytes[i + needle.size - 1] = 'l'.code.toByte()
            i++
        }
        f.writeBytes(bytes)
        expectFailure(f, contains = "repete")
        expectFailure(zip("index.html" to s("a"), "INDEX.HTML" to s("b")), contains = "repete")
    }

    @Test
    fun systemJunkIsIgnored() {
        val dest = out()
        val r = BundleExtractor.extract(zip("index.html" to s("x"), "__MACOSX/._index.html" to s("j"), ".DS_Store" to s("j"), "sub/Thumbs.db" to s("j")), dest)
        assertEquals(1, r.files)
        assertFalse(File(dest, "__MACOSX").exists())
        assertFalse(File(dest, ".DS_Store").exists())
    }

    @Test
    fun singleTopLevelFolderIsFlattened() {
        val dest = out()
        val r = BundleExtractor.extract(zip("meu-site/index.html" to s("x"), "meu-site/css/a.css" to s("c")), dest)
        assertTrue(File(dest, "index.html").isFile)
        assertTrue(File(dest, "css/a.css").isFile)
        assertFalse(File(dest, "meu-site").exists())
        assertTrue(r.warnings.isNotEmpty())
    }

    @Test
    fun aFolderWithTheSameNameAsItsParentDoesNotBreakFlattening() {
        val dest = out()
        BundleExtractor.extract(zip("site/site/index.html" to s("x"), "site/b.txt" to s("b")), dest)
        assertTrue(File(dest, "site/index.html").isFile)
        assertTrue(File(dest, "b.txt").isFile)
    }

    @Test
    fun emptyAndCorruptedPackagesAreRefused() {
        expectFailure(zip(), contains = "vazio")
        val junk = tmp.newFile().apply { writeBytes(ByteArray(100) { 'P'.code.toByte() }) }
        expectFailure(junk)
    }

    @Test
    fun zipSignatureDetection() {
        assertTrue(BundleExtractor.looksLikeZip(zip("a" to s("b"))))
        assertFalse(BundleExtractor.looksLikeZip(tmp.newFile().apply { writeText("<!doctype html>") }))
        assertFalse(BundleExtractor.looksLikeZip(tmp.newFile()))
    }

    @Test
    fun safeNameRules() {
        assertEquals("a/b.js", BundleExtractor.safeName("./a//b.js"))
        assertEquals("a/b/", BundleExtractor.safeName("a/b/"))
        assertEquals("a/b.js", BundleExtractor.safeName("a\\b.js"))
        assertNull(BundleExtractor.safeName(""))
        assertNull(BundleExtractor.safeName("__MACOSX/x"))
        for (bad in listOf("../x", "a/../../x", "/abs", "D:\\x", "a\u0001b")) {
            try { BundleExtractor.safeName(bad); fail("'$bad' devia ser recusado") } catch (_: BundleException) {}
        }
    }

    // ------------------------------------------------------------------ servir o pacote

    @Test
    fun staticFilesServeIndexesAndSpaFallback() {
        val root = tmp.newFolder("site")
        File(root, "index.html").writeText("home")
        File(root, "docs").mkdirs()
        File(root, "docs/index.html").writeText("docs")
        File(root, "app.js").writeText("js")
        assertEquals("home", StaticFiles.find(root, "/", false)!!.readText())
        assertEquals("docs", StaticFiles.find(root, "/docs/", false)!!.readText())
        assertEquals("docs", StaticFiles.find(root, "/docs", false)!!.readText())
        assertEquals("js", StaticFiles.find(root, "/app.js", false)!!.readText())
        assertNull(StaticFiles.find(root, "/rota-spa", false))
        assertEquals("home", StaticFiles.find(root, "/rota-spa", true)!!.readText())
        assertNull("arquivo inexistente com extensão não cai no SPA", StaticFiles.find(root, "/faltando.js", true))
        assertNotNull(StaticFiles.find(root, "/docs/index.html", false))
    }

    @Test
    fun staticFilesNeverEscapeTheRoot() {
        val root = tmp.newFolder("site2")
        File(tmp.root, "segredo.txt").writeText("segredo")
        File(root, "index.html").writeText("ok")
        for (p in listOf("/../segredo.txt", "/a/../../segredo.txt", "/%2e%2e/segredo.txt", "/..%2fsegredo.txt")) {
            val f = StaticFiles.find(root, p, true)
            assertTrue("'$p' não pode servir o segredo (achou ${f?.path})", f == null || f.readText() != "segredo")
        }
    }
}
