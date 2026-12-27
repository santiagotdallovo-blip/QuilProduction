package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.PasswordNeeded
import com.santiovox.quilproduction.runtime.ArchiveLimits
import com.santiovox.quilproduction.runtime.ArchiveModule
import com.santiovox.quilproduction.runtime.Archives
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.CRC32

/** AD-07 e AD-23: RAR e outros formatos lidos num processo isolado, com as amostras do próprio libarchive (native/libarchive/libarchive/test). */
@RunWith(AndroidJUnit4::class)
class ArchivesForeignTest {
    private val quil = QuilHarness()
    private val c get() = quil.context
    private val dir by lazy { File(c.cacheDir, "compactados-${System.nanoTime()}").apply { mkdirs() } }
    private val limits = ArchiveLimits(64L shl 20, 1000)
    private val foreign by lazy { ArchiveModule.foreign(c) }

    @After fun after() { dir.wipe(); quil.cleanUp() }

    private fun sample(name: String): File { val raw = InstrumentationRegistry.getInstrumentation().context.assets.open("compactados/$name").use { it.readBytes() }; val f = File(dir, name.removeSuffix(".Z")); f.writeBytes(if (name.endsWith(".Z")) org.apache.commons.compress.compressors.z.ZCompressorInputStream(raw.inputStream()).use { it.readBytes() } else raw); return f }
    private fun all(stem: String, n: Int, pad: Int = 1): File = (1..n).map { sample("$stem.part${it.toString().padStart(pad, '0')}.rar") }[0]
    private fun extract(f: File, password: String? = null, name: String = f.name): File = File(dir, "saida-$name").also { Archives.extract(f, it, false, limits, password, null, foreign) }
    private fun crc(f: File) = CRC32().apply { update(f.readBytes()) }.value
    private fun code(block: () -> Unit): String = try { block(); "nenhum erro" } catch (e: BridgeException) { e.code + ": " + e.message }
    private fun tree(d: File) = d.walkTopDown().filter { it.isFile }.map { it.relativeTo(d).path }.sorted().toList()

    @Test
    fun rarFourAndFiveOpenWithTheRightContent() {
        val old = extract(sample("rar.rar")); assertTrue(tree(old).toString(), "test.txt" in tree(old) && File(old, "test.txt").readText().startsWith("test text document"))
        for (n in listOf("rar5_compressed.rar", "rar5_multiple_files_solid.rar", "rar5_blake2.rar", "rar5_stored.rar")) {
            val f = sample(n); val listed = Archives.list(f, limits, null, foreign).filter { !it.isDir }; val out = extract(f)
            assertTrue(n, listed.isNotEmpty()); for (e in listed) assertEquals("$n ${e.name}", e.size, File(out, e.name).length()) // o próprio RAR confere o CRC de cada arquivo
        }
        assertEquals(listOf("test1.bin", "test2.bin", "test3.bin", "test4.bin"), tree(File(dir, "saida-rar5_multiple_files_solid.rar")))
        // links não são criados
        val link = sample("rar5_symlink.rar"); val r = Archives.extract(link, File(dir, "links"), false, limits, null, null, foreign); assertTrue(r.skipped.toString(), r.skipped.isNotEmpty()); assertTrue(File(dir, "links").walkTopDown().none { java.nio.file.Files.isSymbolicLink(it.toPath()) })
    }

    @Test
    fun splitArchivesAreJoinedAndAMissingPartIsNamed() {
        val first = all("rar5_multiarchive", 8, 2); val out = extract(first); assertTrue(tree(out).toString(), tree(out).isNotEmpty())
        // a partir de qualquer parte dá o mesmo resultado
        val again = File(dir, "de-novo"); Archives.extract(File(dir, "rar5_multiarchive.part05.rar"), again, false, limits, null, null, foreign); assertEquals(tree(out).map { it to crc(File(out, it)) }, tree(again).map { it to crc(File(again, it)) })
        val four = extract(all("rar_multivolume_multiple_files", 6)); assertTrue(tree(four).size > 1)
        File(dir, "rar5_multiarchive.part03.rar").delete(); val e = code { Archives.extract(first, File(dir, "sem-3"), false, limits, null, null, foreign) }; assertTrue(e, e.startsWith("missing_volume") && "part03" in e); assertFalse(File(dir, "sem-3").exists())
    }

    @Test
    fun damagedArchivesAndCancellingLeaveNothingBehind() {
        for (n in listOf("rar5_invalid_dict_reference.rar", "rar5_distance_overflow.rar", "rar5_bad_tables.rar", "rar5_loop_bug.rar")) {
            val f = sample(n); val out = File(dir, "x-$n"); val e = code { Archives.extract(f, out, false, limits, null, null, foreign) }
            if (e != "nenhum erro") assertFalse("$n: $e", out.exists()) else assertTrue(n, out.isDirectory)
        }
        // um RAR bom cortado no meio e um com um byte trocado
        val good = sample("rar5_multiple_files_solid.rar"); val keep = File(dir, "destino").apply { mkdirs() }; File(keep, "meu.txt").writeText("meu")
        val cut = File(dir, "cortado.rar").apply { writeBytes(good.readBytes().copyOf((good.length() * 2 / 3).toInt())) }; val flip = File(dir, "trocado.rar").apply { writeBytes(good.readBytes().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }) }
        for (f in listOf(cut, flip)) { val e = code { Archives.extract(f, keep, false, limits, null, null, foreign) }; assertTrue("${f.name}: $e", e.startsWith("bad_archive") || e.startsWith("sandbox_error")); assertEquals(listOf("meu.txt"), keep.list()!!.toList()) }
        var asked = 0; val e = code { Archives.extract(good, keep, false, limits, null, null, foreign) { ++asked < 3 } }; assertTrue(e, e.startsWith("cancelled")); assertEquals(listOf("meu.txt"), keep.list()!!.toList())
        assertTrue(code { Archives.extract(good, keep, false, ArchiveLimits(5000, 1000), null, null, foreign) }.startsWith("too_large")); assertEquals(listOf("meu.txt"), keep.list()!!.toList())
        // o leitor morreu ou recusou, e o Quil continua inteiro para o próximo
        assertTrue(tree(extract(good)).isNotEmpty())
    }

    @Test
    fun passwordsWorkWhereTheFreeReadersCanAndAreExplainedWhereTheyCannot() {
        val aes = sample("zip_winzip_aes256.zip"); assertTrue(Archives.list(aes, limits, null, foreign).single().encrypted)
        assertTrue(code { extract(aes, null, "a") }.startsWith("password")); assertTrue(code { extract(aes, "errada", "b") }.startsWith("password")); val out = extract(aes, "password"); assertEquals(6818L, File(out, "README").length())
        assertEquals(crc(File(out, "README")), crc(File(extract(sample("zip_winzip_aes128.zip"), "password"), "README"))); extract(sample("zip_winzip_aes256_stored.zip"), "password")
        val old = extract(sample("zip_traditional_encryption_data.zip"), "12345678"); assertEquals(495L, File(old, "bar.txt").length()); assertEquals(495L, File(old, "foo.txt").length())
        for (n in listOf("rar4_encrypted.rar", "rar5_encrypted.rar", "rar5_encrypted_filenames.rar")) { val e = code { extract(sample(n), "password", "r-$n") }; assertTrue("$n: $e", e.startsWith("unsupported_encryption")); assertFalse(File(dir, "saida-r-$n").exists()) }
        // 7z com senha feito aqui e lido de volta
        File(dir, "segredo.txt").writeText("ção".repeat(5000)); val z = File(dir, "s.7z"); Archives.create(listOf(File(dir, "segredo.txt")), z, "7z", limits, "sênha"); assertTrue(code { extract(z, "outra", "z1") }.startsWith("password")); assertEquals("ção".repeat(5000), File(extract(z, "sênha"), "segredo.txt").readText())
    }

    /** AD-23: RAR de centenas de MB, montado aqui (formatos 4 e 5, sem compressão), abre em pedaços; um bit trocado no meio é denunciado. */
    @Test fun aBigRar4IsReadInPiecesAndASingleWrongBitIsNoticed() = big("RAR 4", 384, ::rar4)
    @Test fun aBigRar5IsReadInPiecesAndASingleWrongBitIsNoticed() = big("RAR 5", 384, ::rar5)

    private fun big(kind: String, blocks: Int, write: (java.io.OutputStream, List<Triple<String, Long, Long>>, (Int) -> Unit) -> Unit) {
        val block = ByteArray(1 shl 20).also { java.util.Random(7).nextBytes(it) }; val small = "fim".toByteArray(); val f = File(dir, "grande.rar")
        val sum = CRC32().apply { repeat(blocks) { update(block) } }.value
        java.io.BufferedOutputStream(f.outputStream(), 1 shl 20).use { o -> write(o, listOf(Triple("grande.bin", blocks * block.size.toLong(), sum), Triple("depois.txt", small.size.toLong(), CRC32().apply { update(small) }.value))) { if (it == 0) repeat(blocks) { o.write(block) } else o.write(small) } }
        val room = ArchiveLimits(1L shl 30, 1000); val out = File(dir, "saida-grande"); val t0 = System.nanoTime(); Archives.extract(f, out, false, room, null, null, foreign); val s = (System.nanoTime() - t0) / 1e9
        android.util.Log.i("QuilTeste", "$kind de ${f.length() shr 20} MB em %.1f s (%.0f MB/s)".format(s, blocks / s))
        assertEquals(blocks * block.size.toLong(), File(out, "grande.bin").length()); assertEquals("fim", File(out, "depois.txt").readText())
        val got = CRC32(); File(out, "grande.bin").inputStream().use { i -> val b = ByteArray(1 shl 20); while (true) { val n = i.read(b); if (n < 0) break; got.update(b, 0, n) } }; assertEquals(sum, got.value); out.wipe()
        java.io.RandomAccessFile(f, "rw").use { r -> r.seek(200L shl 20); val b = r.read(); r.seek(200L shl 20); r.write(b xor 1) }
        val bad = File(dir, "saida-errada"); val e = code { Archives.extract(f, bad, false, room, null, null, foreign) }; android.util.Log.i("QuilTeste", "$kind com um bit trocado: $e"); assertTrue(e, e.startsWith("bad_archive")); assertFalse(bad.exists())
    }

    private fun rar4(o: java.io.OutputStream, files: List<Triple<String, Long, Long>>, data: (Int) -> Unit) {
        fun le(n: Int, fill: java.nio.ByteBuffer.() -> Unit) = java.nio.ByteBuffer.allocate(n).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply(fill).array()
        fun header(type: Int, flags: Int, body: ByteArray = ByteArray(0)) { val h = le(5 + body.size) { put(type.toByte()); putShort(flags.toShort()); putShort((7 + body.size).toShort()); put(body) }; val k = CRC32().apply { update(h) }.value.toInt(); o.write(k and 255); o.write(k shr 8 and 255); o.write(h) }
        o.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)); header(0x73, 0, ByteArray(6))
        files.forEachIndexed { i, (name, size, crc) -> header(0x74, 0x8000, le(25 + name.length) { putInt(size.toInt()); putInt(size.toInt()); put(3); putInt(crc.toInt()); putInt(0x5C210000); put(20); put(0x30); putShort(name.length.toShort()); putInt(33188); put(name.toByteArray()) }); data(i) }
        header(0x7B, 0x4000)
    }

    private fun rar5(o: java.io.OutputStream, files: List<Triple<String, Long, Long>>, data: (Int) -> Unit) {
        fun java.io.ByteArrayOutputStream.v(n: Long) { var x = n; while (true) { val b = (x and 127).toInt(); x = x ushr 7; if (x == 0L) { write(b); break }; write(b or 128) } }
        fun u32(n: Int) = java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(n).array()
        fun header(fill: java.io.ByteArrayOutputStream.() -> Unit) { val body = java.io.ByteArrayOutputStream().apply(fill).toByteArray(); val h = java.io.ByteArrayOutputStream().apply { v(body.size.toLong()); write(body) }.toByteArray(); o.write(u32(CRC32().apply { update(h) }.value.toInt())); o.write(h) }
        o.write(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)); header { v(1); v(0); v(0) }
        files.forEachIndexed { i, (name, size, crc) -> header { v(2); v(2); v(size); v(4); v(size); v(33188); write(u32(crc.toInt())); v(0); v(1); v(name.length.toLong()); write(name.toByteArray()) }; data(i) }
        header { v(5); v(0); v(0) }
    }

    /** Um bit trocado em qualquer ponto de um formato que guarda soma: ou dá erro, ou o que sai é idêntico (o bit caiu num campo sem uso). Nunca um arquivo diferente em silêncio. */
    @Test
    fun aWrongBitIsNeverAcceptedInSilence() {
        val text = File(dir, "texto.txt").apply { writeText((1..4000).joinToString("\n") { "linha $it com ção" }) }; val raw = File(dir, "ruido.bin").apply { writeBytes(ByteArray(60_000).also { java.util.Random(3).nextBytes(it) }) }
        val made = listOf("zip", "7z", "tar.gz").map { k -> File(dir, "feito.$k").also { Archives.create(listOf(text, raw), it, k, limits, null) } }
        val stored = File(dir, "guardado.zip").also { f -> java.util.zip.ZipOutputStream(f.outputStream()).use { z -> z.setMethod(java.util.zip.ZipOutputStream.STORED); for (s in listOf(text, raw)) { z.putNextEntry(java.util.zip.ZipEntry(s.name).apply { size = s.length(); compressedSize = size; crc = crc(s) }); z.write(s.readBytes()); z.closeEntry() } } }
        val all = made + stored + listOf("rar.rar", "rar5_compressed.rar", "rar5_stored.rar", "rar5_blake2.rar", "rar5_multiple_files_solid.rar", "cab_lzx_16bit.cab", "lha_header1.lzh", "lha_lh7.lzh").map { sample(it) }
        fun sums(d: File) = d.walkTopDown().filter { it.isFile }.map { it.length() to crc(it) }.sortedBy { it.second }.toList()
        val silent = ArrayList<String>(); var refused = 0; var same = 0; var n = 0
        for (f in all) {
            val good = extract(f, null, "bom-${f.name}").let { d -> sums(d).also { d.wipe() } }; assertTrue(f.name, good.isNotEmpty()); val bytes = f.readBytes()
            for (k in 1..7) {
                val at = (bytes.size.toLong() * k / 8).toInt(); val bad = File(dir, "ruim-${n++}-${f.name}").apply { writeBytes(bytes.copyOf().also { it[at] = (it[at].toInt() xor 4).toByte() }) }; val out = File(dir, "saida-${bad.name}")
                try { Archives.extract(bad, out, false, limits, null, null, foreign); if (sums(out) == good) same++ else silent += "${f.name}@$at de ${bytes.size}" } catch (e: BridgeException) { refused++; assertFalse("${f.name}: sobrou arquivo depois do erro", out.exists()) }
                out.wipe(); bad.delete()
            }
        }
        android.util.Log.i("QuilTeste", "bit trocado: $refused recusados, $same sem efeito, em silêncio: $silent"); assertEquals(emptyList<String>(), silent)
    }

    @Test
    fun otherOldFormatsOpenToo() {
        for ((n, min) in listOf("cab_1.cab" to 1, "cab_lzx_16bit.cab" to 1, "lha_header1.lzh" to 1, "lha_lh7.lzh" to 1, "iso_joliet.iso.Z" to 1, "iso_rockridge.iso.Z" to 1, "compat_cpio_1.cpio" to 1)) {
            val f = sample(n); val out = try { extract(f) } catch (e: BridgeException) { throw AssertionError("$n: ${e.code} ${e.message}") }; assertTrue("$n: ${tree(out)}", tree(out).size >= min)
        }
    }

    @Test
    fun anAppUsesRarThroughTheSdkAndOnlyInItsOwnFolder() {
        val a = quil.install("Compactados"); val s = quil.open(a); val app = File(quil.container.repository.appDir(a.id), "data").apply { mkdirs() }; sample("rar5_multiple_files_solid.rar").copyTo(File(app, "a.rar"))
        val o = s.obj("const l = await Quil.archive.list('a.rar'), t = await Quil.archive.test('a.rar'), x = await Quil.archive.extract('a.rar', 'fora', { only: ['test2.bin'] }); await Quil.archive.create(['fora'], 'novo.7z', { password: 'x' }); const p = await Quil.archive.list('novo.7z', { password: 'x' }); let fora = ''; try { await Quil.archive.extract('a.rar', '../../x') } catch (e) { fora = e.code } return { f: l.format, n: l.count, ok: t.ok, tf: t.files, x: x.files, p: p.entries.map(e => e.name).join(), fora }")
        assertEquals("rar", o.getString("f")); assertEquals(4, o.getInt("n")); assertTrue(o.getBoolean("ok")); assertEquals(4, o.getInt("tf")); assertEquals(1, o.getInt("x")); assertTrue(o.getString("p"), "fora/test2.bin" in o.getString("p")); assertTrue(o.toString(), o.getString("fora").isNotEmpty())
        assertEquals(listOf("a.rar", "fora", "novo.7z"), app.list()!!.sorted())
    }

    @Test
    fun aRarAndAProtectedZipAreImportedAsApps() = runBlocking {
        val stager = quil.container.stager
        val r = stager.stageOwnFile(sample("rar.rar"), "Coisas.rar"); assertNotNull(r.request.stagedDir); val e = quil.container.repository.install(r.request, InstallMode.New, emptySet()); quil.installedIds().add(e.id); assertTrue(quil.container.repository.wwwDir(e.id).walkTopDown().any { it.name == "test.txt" })
        val z = sample("zip_winzip_aes256.zip"); try { stager.stageOwnFile(z, "Fechado.zip"); fail("sem senha não abre") } catch (x: PasswordNeeded) { assertFalse(x.wrong) }; try { stager.stageOwnFile(z, "Fechado.zip", "não") ; fail("senha errada não abre") } catch (x: PasswordNeeded) { assertTrue(x.wrong) }
        val ok = stager.stageOwnFile(z, "Fechado.zip", "password"); assertTrue(ok.request.stagedDir!!.walkTopDown().any { it.name == "README" }); stager.discard(ok)
        all("rar5_multiarchive", 8, 2); val shared = File(c.cacheDir, "recebidos/partes").apply { mkdirs() }; val uris = dir.listFiles()!!.filter { "multiarchive" in it.name }.shuffled().map { androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".fileprovider", it.copyTo(File(shared, it.name), true)) }; val parts = stager.stageUris(uris); shared.wipe(); assertTrue(parts.request.stagedDir!!.walkTopDown().count { it.isFile } > 1); stager.discard(parts)
    }
}
