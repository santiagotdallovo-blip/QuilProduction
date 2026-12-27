package com.santiovox.quilproduction

import com.santiovox.quilproduction.desk.DocText
import com.santiovox.quilproduction.desk.FileDesk
import com.santiovox.quilproduction.desk.FileKind
import com.santiovox.quilproduction.desk.ReadAloud
import com.santiovox.quilproduction.desk.Tongue
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.ui.CentralBlock
import com.santiovox.quilproduction.ui.ago
import com.santiovox.quilproduction.window.DesktopMode
import com.santiovox.quilproduction.window.DesktopMode.Full
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Calendar

/** AD-06, AD-23: as regras da Central, dos arquivos e da leitura que não dependem de um aparelho. */
class DeskUnitTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun fullScreenInWindowsFollowsTheChoice() {
        assertTrue(DesktopMode.wants(Full.CENTRAL, game = true, central = false)); assertTrue(DesktopMode.wants(Full.CENTRAL, game = false, central = true))
        assertFalse("um app comum abre em janela", DesktopMode.wants(Full.CENTRAL, game = false, central = false))
        assertTrue(DesktopMode.wants(Full.ALWAYS, false, false)); assertFalse(DesktopMode.wants(Full.NEVER, true, true))
    }

    @Test fun centralBlocksKeepTheOrderAndSurviveOldOrBrokenChoices() {
        val fresh = CentralBlock.parse(null)
        assertEquals(CentralBlock.entries, fresh.map { it.first }); assertFalse("texto de outros apps só aparece se a pessoa ligar", fresh.first { it.first == CentralBlock.NOTES }.second)
        val mine = CentralBlock.parse("desempenho,-apps,sumiu,desempenho")
        assertEquals(listOf(CentralBlock.PERF to true, CentralBlock.APPS to false), mine.take(2)); assertEquals("nenhum bloco some nem se repete", CentralBlock.entries.toSet(), mine.map { it.first }.toSet()); assertEquals(CentralBlock.entries.size, mine.size)
        assertEquals(CentralBlock.entries.size, CentralBlock.parse("").size)
    }

    @Test fun timeIsSaidInWords() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 23, 15, 0, 0) }.timeInMillis; val min = 60_000L
        assertEquals("agora", ago(now - 20_000, now)); assertEquals("há 5 min", ago(now - 5 * min, now)); assertTrue(ago(now - 24 * 60 * min, now).startsWith("ontem"))
        assertEquals("relógio adiantado em outro aparelho não vira tempo negativo", "agora", ago(now + 3 * min, now))
    }

    @Test fun languageIsGuessedOnlyWithEvidence() {
        assertEquals("pt", Tongue.guess("O rato roeu a roupa do rei de Roma e a rainha, com raiva, não quis mais saber dele para nada.")?.take(2))
        assertEquals("en", Tongue.guess("The quick brown fox jumps over the lazy dog and then it goes back to the house with the others.")?.take(2))
        assertEquals("es", Tongue.guess("El perro de la casa no quiere salir porque hace mucho frío y los niños están en la escuela.")?.take(2))
        assertEquals("ru", Tongue.guess("Быстрая лиса прыгает через ленивую собаку")?.take(2)); assertEquals("ja", Tongue.guess("これは日本語の文章です")?.take(2))
        assertEquals("pt-BR", Tongue.guess("O ônibus para a escola sai às sete da manhã.\n\nNão se esqueça de levar o lanche e a água.")); assertEquals("pt-BR", Tongue.guess("Misture a farinha com os ovos e leve ao forno por quarenta minutos."))
        assertEquals("it", Tongue.guess("Non ho tempo di andare al mercato, ma il pane della nonna è più buono.")); assertEquals("fr", Tongue.guess("Le chat est sur la table et il ne veut pas descendre avec nous.")); assertEquals("de", Tongue.guess("Der Hund ist nicht im Haus und die Tür ist auch noch auf."))
        assertNull("poucas palavras não provam nada", Tongue.guess("Total: 12,5 km")); assertNull(Tongue.guess("")); assertNull(Tongue.guess("12345 67890"))
    }

    @Test fun filesAreOrderedAndNamedWithoutSurprises() {
        assertEquals(listOf("foto1", "Foto2", "foto10", "foto010b"), listOf("foto10", "foto010b", "Foto2", "foto1").sortedWith { a, b -> FileDesk.natural(a, b) })
        assertEquals(FileKind.ARCHIVE, FileDesk.kind("a.tar.gz")); assertEquals(FileKind.ARCHIVE, FileDesk.kind("Jogo.RAR")); assertEquals(FileKind.DOCUMENT, FileDesk.kind("conta.pdf")); assertEquals(FileKind.OTHER, FileDesk.kind("semextensao"))
        for (bad in listOf("", "  ", "..", ".", "a/b", "a\\b", "x\u0000", "a:b")) assertNotNull("«$bad» não pode virar nome", FileDesk.checkName(bad)); assertNull(FileDesk.checkName("Relatório de março (2).txt"))
        val d = tmp.newFolder(); File(d, "a.txt").writeText("1"); File(d, "b.tar.gz").writeText("1")
        assertEquals("a (2).txt", FileDesk.free(d, "a.txt").name); assertEquals("b (2).tar.gz", FileDesk.free(d, "b.tar.gz").name); assertEquals("c.txt", FileDesk.free(d, "c.txt").name)
    }

    @Test fun copyingACancelledFolderLeavesNothing() {
        val from = tmp.newFolder("origem"); repeat(4) { File(from, "$it.bin").writeBytes(ByteArray(100_000)) }; val to = tmp.newFolder("destino"); var n = 0
        assertTrue(runCatching { FileDesk.copy(from, to, { n++ }, { n < 3 }) }.isFailure); assertEquals("sobrou parte da cópia", emptyList<String>(), to.list()!!.toList())
        val made = FileDesk.copy(from, to, {}, { true }); assertEquals(4, made.list()!!.size); assertEquals(400_000L, FileDesk.size(made))
        assertTrue("copiar uma pasta para dentro dela mesma não tem fim", runCatching { FileDesk.copy(from, File(from, "dentro").apply { mkdirs() }, {}, { true }) }.isFailure)
    }

    @Test fun textComesOutReadable() {
        assertEquals("Esta palavra foi partida no fim da linha.", DocText.join("Esta pala-\nvra foi partida\nno fim da linha."))
        assertEquals("Fim.\nOutra frase", DocText.join("Fim.\nOutra frase")); assertEquals("a\n\nb", DocText.tidy("a \r\n\r\n\r\n\r\nb\u00AD "))
        assertEquals("ação", DocText.decode("ação".toByteArray(Charsets.UTF_8))); assertEquals("ação", DocText.decode("ação".toByteArray(charset("windows-1252")))); assertEquals("ação", DocText.decode(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "ação".toByteArray(Charsets.UTF_16LE)))
        assertEquals("Olá, ação", DocText.rtf("{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}Ol\\'e1, \\u97?\\'e7\\'e3o}").trim())
    }

    @Test fun readingPartsCoverTheTextInOrder() {
        val t = "Primeiro parágrafo.\n\nSegundo, mais longo. " + "Uma frase qualquer aqui. ".repeat(400) + "\n\n\n\nÚltimo."; val parts = ReadAloud.split(t)
        assertTrue(parts.size > 3); parts.zipWithNext { a, b -> assertTrue(a.last < b.first) }; assertTrue("parte vazia", parts.all { t.substring(it).isNotBlank() })
        assertEquals("nenhuma letra pode ficar sem ser lida", t.filter { !it.isWhitespace() }, parts.joinToString("") { t.substring(it) }.filter { !it.isWhitespace() }); assertEquals(emptyList<IntRange>(), ReadAloud.split("  \n "))
    }

    @Test fun linuxVersionIsReadable() { assertEquals("Alpine 3.25.1", LinuxBase.label("alpine-3.25.1-a4fbcf7206")); assertEquals("?", LinuxBase.label("?")) }
}
