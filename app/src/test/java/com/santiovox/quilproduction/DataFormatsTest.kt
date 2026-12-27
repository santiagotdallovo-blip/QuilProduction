package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.ArchiveLimits
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.ChunkedAead
import com.santiovox.quilproduction.runtime.TarReader
import com.santiovox.quilproduction.runtime.TarWriter
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DataFormatsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val limits = ArchiveLimits(maxBytes = 50L * 1024 * 1024, maxEntries = 1000)

    private fun code(block: () -> Unit): String = try {
        block(); "ok"
    } catch (e: BridgeException) {
        e.code
    }

    private fun random(n: Int) = ByteArray(n).also { Random(n.toLong()).nextBytes(it) }

    // ------------------------------------------------------------------ compactação

    @Test
    fun roundTripInAllFormats() {
        val src = tmp.newFolder("proj")
        File(src, "a.txt").writeText("olá")
        File(src, "sub").mkdirs()
        val big = random(300_000)
        File(src, "sub/b.bin").writeBytes(big)
        val long = "n".repeat(150) + ".txt"
        File(src, long).writeText("longo")
        for ((format, name) in listOf("zip" to "p.zip", "tar" to "p.tar", "tar.gz" to "p.tar.gz")) {
            val out = File(tmp.root, name)
            val created = Archives.create(listOf(src), out, format, limits)
            assertEquals(format, 3, created.files)
            val dest = tmp.newFolder("x-$format")
            val r = Archives.extract(out, dest, false, limits)
            assertEquals(format, 3, r.files)
            assertEquals("olá", File(dest, "proj/a.txt").readText())
            assertArrayEquals(big, File(dest, "proj/sub/b.bin").readBytes())
            assertEquals("longo", File(dest, "proj/$long").readText())
            assertTrue(Archives.list(out, limits).any { it.name.endsWith("a.txt") })
            assertEquals("exists", code { Archives.extract(out, dest, false, limits) })
        }
    }

    @Test
    fun entryNamesThatEscapeAreRejected() {
        for (bad in listOf("../x", "a/../../x", "/etc/passwd", "C:\\x", "a\\..\\b", "", "a\u0000b")) assertNull(bad, Archives.safeName(bad))
        assertEquals("a/b", Archives.safeName("./a//b"))
    }

    @Test
    fun zipSlipEntryIsSkippedAndNothingIsWrittenOutside() {
        val zip = File(tmp.root, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            for ((n, v) in listOf("../fora.txt" to "mal", "ok.txt" to "bom")) { z.putNextEntry(ZipEntry(n)); z.write(v.toByteArray()); z.closeEntry() }
        }
        val dest = tmp.newFolder("dest")
        val r = Archives.extract(zip, dest, false, limits)
        assertEquals(listOf("../fora.txt"), r.skipped)
        assertFalse(File(tmp.root, "fora.txt").exists())
        assertEquals("bom", File(dest, "ok.txt").readText())
    }

    @Test
    fun tarLinksAreIgnored() {
        val out = ByteArrayOutputStream()
        TarWriter(out).apply { file("real.txt", 2, 0, ByteArrayInputStream("ok".toByteArray())); close() }
        val bytes = out.toByteArray()
        // transforma a entrada num link simbólico (tamanho zero, sem bloco de dados) com o checksum correto
        val h = bytes.copyOfRange(0, 512)
        h[156] = '2'.code.toByte()
        "00000000000".toByteArray().copyInto(h, 124)
        for (i in 148 until 156) h[i] = 32
        var sum = 0L
        for (b in h) sum += b.toInt() and 0xFF
        sum.toString(8).padStart(6, '0').toByteArray().copyInto(h, 148)
        h[154] = 0
        val tar = File(tmp.root, "l.tar").apply { writeBytes(h + bytes.copyOfRange(1024, bytes.size)) }
        val r = Archives.extract(tar, tmp.newFolder("l"), false, limits)
        assertEquals(0, r.files)
        assertEquals(listOf("real.txt"), r.skipped)
    }

    @Test
    fun limitsStopBombs() {
        val zip = File(tmp.root, "big.zip")
        ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(ZipEntry("zeros")); z.write(ByteArray(4 * 1024 * 1024)); z.closeEntry() }
        assertEquals("too_large", code { Archives.extract(zip, tmp.newFolder("b1"), false, ArchiveLimits(1024 * 1024, 10)) })
        assertFalse(File(tmp.root, "b1/zeros").exists())
        val many = File(tmp.root, "many.zip")
        ZipOutputStream(many.outputStream()).use { z -> repeat(20) { z.putNextEntry(ZipEntry("f$it")); z.closeEntry() } }
        assertEquals("too_many_entries", code { Archives.extract(many, tmp.newFolder("b2"), false, ArchiveLimits(1024, 10)) })
    }

    @Test
    fun formatsAreDetectedByContent() {
        val gz = File(tmp.root, "nota.txt.gz")
        GZIPOutputStream(gz.outputStream()).use { it.write("conteúdo".toByteArray()) }
        assertEquals(Archives.Format.GZIP, Archives.detect(gz))
        val dest = tmp.newFolder("gz")
        Archives.extract(gz, dest, false, limits)
        assertEquals("conteúdo", File(dest, "nota.txt").readText())
        val xz = File(tmp.root, "a.xz").apply { writeBytes(byteArrayOf(0xFD.toByte(), '7'.code.toByte(), 'z'.code.toByte(), 'X'.code.toByte(), 'Z'.code.toByte(), 0)) }
        assertEquals("bad_archive", code { Archives.detect(xz) })
        val good = File(tmp.root, "b.txt.xz"); org.tukaani.xz.XZOutputStream(good.outputStream(), org.tukaani.xz.LZMA2Options()).use { it.write("xz de verdade".toByteArray()) }
        Archives.extract(good, dest, false, limits); assertEquals("xz de verdade", File(dest, "b.txt").readText())
        val seven = File(tmp.root, "s.7z"); Archives.create(listOf(File(dest, "nota.txt")), seven, "7z", limits, "segredo"); assertEquals(Archives.Format.SEVENZ, Archives.detect(seven))
        assertTrue(Archives.list(seven, limits).single().encrypted); assertEquals("password", code { Archives.extract(seven, tmp.newFolder("s1"), false, limits, "errada") }); val open = tmp.newFolder("s2"); Archives.extract(seven, open, false, limits, "segredo"); assertEquals("conteúdo", File(open, "nota.txt").readText())
        val junk = File(tmp.root, "j.bin").apply { writeBytes(random(600)) }
        assertEquals("bad_archive", code { Archives.detect(junk) })
    }

    /** Um arquivo que falha no meio não deixa metade dele no destino, e o que havia lá continua. */
    @Test
    fun anExtractionIsAllOrNothing() {
        val zip = File(tmp.root, "t.zip"); ZipOutputStream(zip.outputStream()).use { z -> for (n in listOf("a.txt", "p/b.txt", "p/c.txt")) { z.putNextEntry(ZipEntry(n)); z.write("novo $n".repeat(500).toByteArray()); z.closeEntry() } }
        val dest = tmp.newFolder("tudo"); File(dest, "p").mkdirs(); File(dest, "p/c.txt").writeText("meu")
        assertEquals("exists", code { Archives.extract(zip, dest, false, limits) }); assertEquals(listOf("p"), dest.list()!!.toList()); assertEquals("meu", File(dest, "p/c.txt").readText())
        val broken = File(tmp.root, "q.zip").apply { writeBytes(zip.readBytes()) }; java.io.RandomAccessFile(broken, "rw").use { f -> f.seek(java.util.zip.ZipFile(zip).use { 45L }); f.write(byteArrayOf(9, 9, 9, 9, 9, 9)) }
        assertTrue(code { Archives.extract(broken, File(tmp.root, "nova/pasta"), false, limits) } in setOf("bad_archive")); assertFalse(File(tmp.root, "nova").exists())
        var n = 0; assertEquals("cancelled", code { Archives.extract(zip, dest, true, limits) { ++n < 4 } }); assertEquals("meu", File(dest, "p/c.txt").readText()); assertEquals(listOf("p"), dest.list()!!.toList())
        val r = Archives.extract(zip, dest, true, limits, only = setOf("p")); assertEquals(2, r.files); assertEquals(listOf("p"), dest.list()!!.toList()); assertTrue(File(dest, "p/c.txt").readText().startsWith("novo p/c.txt"))
        assertEquals(3, Archives.test(zip, limits).files); assertEquals("bad_archive", code { Archives.test(broken, limits) })
    }

    @Test
    fun partsAreFoundInOrder() {
        val d = tmp.newFolder("partes"); fun all(vararg n: String) = n.forEach { File(d, it).writeText(it) }
        all("a.part1.rar", "a.part2.rar", "b.rar", "b.r00", "b.r01", "c.7z.001", "c.7z.002", "c.7z.004", "d.rar")
        assertEquals(listOf("a.part1.rar", "a.part2.rar"), Archives.volumes(File(d, "a.part2.rar")).map { it.name }); assertEquals(listOf("b.rar", "b.r00", "b.r01"), Archives.volumes(File(d, "b.r01")).map { it.name })
        assertEquals("missing_volume", code { Archives.volumes(File(d, "c.7z.001")) }); assertEquals(1, Archives.volumes(File(d, "d.rar")).size)
    }

    @Test
    fun tarReaderRejectsBadChecksum() {
        val out = ByteArrayOutputStream()
        TarWriter(out).apply { file("a", 1, 0, ByteArrayInputStream(byteArrayOf(1))); close() }
        val bytes = out.toByteArray().apply { this[0] = 'z'.code.toByte() }
        try {
            TarReader(ByteArrayInputStream(bytes)).next()
            throw AssertionError("deveria recusar")
        } catch (e: java.io.IOException) {
            assertTrue(e.message!!.contains("checksum"))
        }
    }

    // ------------------------------------------------------------------ cifragem do backup

    private val iterations = 1_000

    private fun seal(data: ByteArray, password: String = "senha-forte") =
        ByteArrayOutputStream().also { ChunkedAead.encrypt(ByteArrayInputStream(data), it, password.toCharArray(), iterations) }.toByteArray()

    private fun open(data: ByteArray, password: String = "senha-forte") =
        ByteArrayOutputStream().also { ChunkedAead.decrypt(ByteArrayInputStream(data), it, password.toCharArray()) }.toByteArray()

    @Test
    fun backupEncryptionRoundTripsAroundChunkBorders() {
        for (n in listOf(0, 1, 1024 * 1024 - 1, 1024 * 1024, 1024 * 1024 + 1, 3 * 1024 * 1024)) {
            val data = random(n)
            assertArrayEquals("tamanho $n", data, open(seal(data)))
        }
    }

    @Test
    fun backupDetectsWrongPasswordTruncationAndTampering() {
        val data = random(2 * 1024 * 1024 + 10)
        val sealed = seal(data)
        assertTrue(ChunkedAead.isEncrypted(sealed))
        assertEquals("bad_password", code { open(sealed, "outra-senha") })
        val header = 32
        val firstBlock = 4 + 1 + 1024 * 1024 + 16
        assertEquals("bad_backup", code { open(sealed.copyOf(header + firstBlock)) }) // cortado entre blocos
        assertEquals("bad_backup", code { open(sealed.copyOf(sealed.size - 5)) })
        assertEquals("bad_backup", code { open(sealed + byteArrayOf(1)) })
        val swapped = sealed.copyOf()
        sealed.copyInto(swapped, header, header + firstBlock, header + 2 * firstBlock)
        sealed.copyInto(swapped, header + firstBlock, header, header + firstBlock)
        assertEquals("bad_password", code { open(swapped) })
        val flipped = sealed.copyOf().also { it[header + 4] = 1 } // finge que o 1º bloco é o último
        assertEquals("bad_password", code { open(flipped) })
        assertEquals("bad_backup", code { open("nada a ver".toByteArray()) })
    }
}
