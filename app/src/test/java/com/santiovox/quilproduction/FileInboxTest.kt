package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.FileInbox
import com.santiovox.quilproduction.runtime.SystemPicker
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.Socket
import java.net.URLEncoder
import kotlin.random.Random

/** Receber arquivos pelo navegador de outro aparelho: pedidos de verdade por soquete em 127.0.0.1. */
class FileInboxTest {
    @get:Rule val tmp = TemporaryFolder()
    private val open = mutableListOf<FileInbox>()
    @After fun closeAll() = open.forEach { it.close() }

    private fun inbox(multiple: Boolean = true) = FileInbox(tmp.root, multiple).start().also { open += it }

    private fun ask(b: FileInbox, path: String, body: ByteArray? = null, host: String = "127.0.0.1:${b.port}", extra: String = ""): Pair<Int, String> =
        Socket("127.0.0.1", b.port).use { s ->
            s.soTimeout = 10_000
            val o = s.getOutputStream()
            o.write("${if (body == null) "GET" else "POST"} $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n$extra${if (body != null) "Content-Length: ${body.size}\r\n" else ""}\r\n".toByteArray())
            body?.let { o.write(it) }; o.flush()
            val all = String(s.getInputStream().readBytes(), Charsets.UTF_8)
            all.substringAfter(' ').substringBefore(' ').toInt() to all.substringAfter("\r\n\r\n")
        }

    private fun part(b: FileInbox, id: String, name: String, data: ByteArray, from: Int, to: Int, extra: String = "") =
        ask(b, "/${b.code}/parte?id=$id&de=$from&total=${data.size}&nome=${URLEncoder.encode(name, "UTF-8")}", data.copyOfRange(from, to), extra = extra)

    @Test fun aLargeFileArrivesInPiecesAndRepeatedPiecesDoNotDuplicate() {
        val b = inbox(); val data = Random(7).nextBytes(FileInbox.PIECE * 2 + 1234)
        assertEquals(200 to "${FileInbox.PIECE}", part(b, "abcdef0123", "meu app.html", data, 0, FileInbox.PIECE))
        assertEquals("a resposta se perdeu e a página repetiu", 409 to "${FileInbox.PIECE}", part(b, "abcdef0123", "meu app.html", data, 0, FileInbox.PIECE))
        assertFalse(b.items.single().done)
        assertEquals(200, part(b, "abcdef0123", "meu app.html", data, FileInbox.PIECE, FileInbox.PIECE * 2).first)
        assertEquals(200, part(b, "abcdef0123", "meu app.html", data, FileInbox.PIECE * 2, data.size).first)
        assertTrue(b.items.single().done); assertEquals("meu app.html", b.items.single().file.name)
        assertArrayEquals(data, b.items.single().file.readBytes())
    }

    @Test fun leftoversOfAWriteThatFailedHalfwayDoNotEnterTheFile() {
        val b = inbox(); val data = Random(9).nextBytes(FileInbox.PIECE + 500)
        java.io.File(tmp.root, "abcdef0123").mkdirs(); java.io.File(tmp.root, "abcdef0123/a.bin").writeBytes(ByteArray(300)) // sobra no mesmo lugar
        part(b, "abcdef0123", "a.bin", data, 0, FileInbox.PIECE)
        b.items.single().file.appendBytes(ByteArray(77)) // o disco encheu no meio do pedaço seguinte, que a página repete
        part(b, "abcdef0123", "a.bin", data, FileInbox.PIECE, data.size)
        assertArrayEquals(data, b.items.single().file.readBytes())
    }

    @Test fun onlyTheCodeOnTheScreenOpensThePageAndGuessingIsBlocked() {
        val b = inbox()
        assertTrue(ask(b, "/").second.contains("Digite o código")); assertTrue(ask(b, "/${b.code.lowercase()}").second.contains("Enviar para o Quil"))
        assertEquals("o ícone que o navegador pede não conta como erro", 404, ask(b, "/favicon.ico").first)
        val wrong = if (b.code == "AAAA") "BBBB" else "AAAA"
        repeat(FileInbox.MAX_WRONG) { assertEquals(404, ask(b, "/$wrong").first) }
        assertEquals(429, ask(b, "/${b.code}").first)
    }

    @Test fun otherSitesOutsidersAndPathsAreRefused() {
        val b = inbox(); val d = "x".toByteArray()
        assertEquals("nome que aponta para cá (rebinding)", 403, ask(b, "/${b.code}", host = "malvado.example").first)
        assertEquals("página de outro site", 403, part(b, "abcdef0123", "a.html", d, 0, 1, "Origin: http://malvado.example\r\n").first)
        assertEquals(200, part(b, "abcdef0124", "../../fora.html", d, 0, 1, "Origin: http://127.0.0.1:${b.port}\r\n").first)
        val f = b.items.single().file; assertEquals("fora.html", f.name); assertTrue(f.canonicalPath.startsWith(tmp.root.canonicalPath))
        assertFalse(b.acceptConnection(InetAddress.getByName("8.8.8.8"))); assertTrue(b.acceptConnection(InetAddress.getByName("192.168.0.7")))
        assertEquals("maior que o limite", 413, ask(b, "/${b.code}/parte?id=abcdef0125&de=0&total=${FileInbox.MAX_BYTES + 1}&nome=a", d).first)
        assertEquals("sem o começo", 409 to "0", ask(b, "/${b.code}/parte?id=abcdef0126&de=5&total=9&nome=a", d))
    }

    @Test fun singleModeStopsAfterTheFirstFile() {
        val b = inbox(multiple = false); val d = "oi".toByteArray()
        assertFalse(ask(b, "/${b.code}").second.contains(" multiple>"))
        assertEquals(200, part(b, "abcdef0123", "um.html", d, 0, 2).first); assertEquals(410, part(b, "abcdef0124", "dois.html", d, 0, 2).first)
    }

    @Test fun namesAreCleanedAndTvStubsRecognized() {
        assertEquals("a_b_.html", FileInbox.cleanName("C:\\x\\a:b?.html")); assertEquals("arquivo", FileInbox.cleanName("..")); assertEquals(120, FileInbox.cleanName("n".repeat(300) + ".html").length)
        assertTrue(SystemPicker.isStub("com.android.tv.frameworkpackagestubs", "com.android.tv.frameworkpackagestubs.Stubs\$DocumentsStub"))
        assertFalse(SystemPicker.isStub("com.google.android.documentsui", "com.android.documentsui.picker.PickActivity"))
    }
}
