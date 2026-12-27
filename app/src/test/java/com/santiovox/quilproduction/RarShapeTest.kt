package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.RarShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** O conferente dos cabeçalhos de RAR, com as amostras do libarchive: nenhum corte passa por arquivo inteiro. */
class RarShapeTest {
    @get:Rule val tmp = TemporaryFolder()
    private val dir = listOf("src/androidTest/assets/compactados", "app/src/androidTest/assets/compactados").map(::File).first { it.isDirectory }
    private fun shape(n: String) = RarShape.of(File(dir, n))!!

    @Test
    fun wholeArchivesPassAndLockedOnesAreRecognized() {
        for (f in dir.listFiles()!!.filter { it.name.endsWith(".rar") && "encrypted" !in it.name && !it.name.matches(Regex("rar5_(invalid|distance|bad|loop).*")) }) { val s = RarShape.of(f)!!; assertFalse("${f.name} inteiro", s.truncated); assertFalse("${f.name} sem senha", s.encrypted) }
        for (n in listOf("rar4_encrypted.rar", "rar5_encrypted.rar", "rar5_encrypted_filenames.rar")) assertTrue(n, shape(n).encrypted)
        assertEquals(null, RarShape.of(File(dir, "cab_1.cab")))
    }

    @Test
    fun everyCutOfARarFiveIsNoticed() {
        val b = File(dir, "rar5_multiple_files_solid.rar").readBytes(); val f = tmp.newFile("c.rar"); var missed = ""
        for (n in 9 until b.size - 8 step 7) { f.writeBytes(b.copyOf(n)); if (!RarShape.of(f)!!.truncated) missed += "$n " }
        assertEquals("", missed)
        try { f.writeBytes(b.copyOf(b.size / 2)); RarShape.check(listOf(f)); fail() } catch (e: BridgeException) { assertEquals("bad_archive", e.code) }
        // no RAR 4 só o corte exato entre dois arquivos não tem como ser visto (o bloco de fim é opcional)
        val four = File(dir, "rar.rar").readBytes(); var seen = 0; for (n in 20 until four.size - 8) { f.writeBytes(four.copyOf(n)); if (RarShape.of(f)!!.truncated) seen++ }; assertTrue("$seen de ${four.size - 28}", seen > (four.size - 28) * 0.97)
        val r = java.util.Random(7); repeat(3000) { val x = b.clone(); repeat(4) { x[8 + r.nextInt(x.size - 8)] = r.nextInt().toByte() }; f.writeBytes(x); RarShape.of(f) } // nada derruba
    }
}
