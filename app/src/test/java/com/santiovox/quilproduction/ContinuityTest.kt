package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.Continuity.Relation
import com.santiovox.quilproduction.runtime.Pairing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class ContinuityTest {
    @get:Rule val tmp = TemporaryFolder()
    private val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private fun waitFor(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 5_000_000_000; while (!ok()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(10) } }

    @Test
    fun relationsNeverCallTwoDifferentWorksTheSame() {
        assertEquals(Relation.SAME, Continuity.relate("b", listOf("a", "b"), "b", listOf("a")))
        assertEquals(Relation.FORWARD, Continuity.relate("b", listOf("a", "b"), "c", listOf("a", "b")))
        assertEquals(Relation.BEHIND, Continuity.relate("c", listOf("a", "b"), "b", listOf("a")))
        assertEquals("os dois mudaram depois de b", Relation.CONFLICT, Continuity.relate("x", listOf("a", "b"), "y", listOf("a", "b")))
        val f = listOf(Triple("app", "a", "1"), Triple("data", "b", "2"))
        assertEquals(Continuity.revision(f, "s"), Continuity.revision(f.reversed(), "s"))
        for (other in listOf(listOf(Triple("data", "a", "1"), Triple("data", "b", "2")), listOf(Triple("app", "a", "2"), Triple("data", "b", "2")), f.take(1))) assertNotEquals(Continuity.revision(f, "s"), Continuity.revision(other, "s"))
        assertNotEquals(Continuity.revision(f, "s"), Continuity.revision(f, "t"))
    }

    @Test
    fun codesSurviveHandTypingAndRejectMistakesAndInternetAddresses() {
        val t = Pairing.Target(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 200.toByte())), 54321, ByteArray(10) { (it * 37).toByte() })
        val code = Pairing.encode(t)
        assertEquals(39, code.length)
        val back = Pairing.decode(" " + code.lowercase().replace("-", " ") + "\n")!!
        assertEquals(t.address, back.address); assertEquals(54321, back.port); assertArrayEquals(t.key, back.key)
        val plain = code.replace("-", "")
        for (i in plain.indices) { val wrong = plain.toCharArray().also { it[i] = if (it[i] == 'A') 'B' else 'A' }.concatToString(); assertNull("letra $i trocada", Pairing.decode(wrong)) }
        assertNull(Pairing.decode(plain.dropLast(1))); assertNull(Pairing.decode("")); assertNull(Pairing.decode(plain.dropLast(1) + "0"))
        assertNull("fora da rede local", Pairing.decode(Pairing.encode(Pairing.Target(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8)), 80, t.key))))
    }

    private fun send(file: File, block: (Pairing.Sender, MutableList<String>) -> Unit) { val log = CopyOnWriteArrayList<String>(); Pairing.Sender(here, file) { if (!it.startsWith("progress:")) log += it }.use { block(it, log) } }

    @Test
    fun aFileCrossesOnceAndStrangersOnTheNetworkDoNotDisturb() {
        for (size in listOf(1, 1024 * 1024, 3 * 1024 * 1024 + 17)) {
            val file = tmp.newFile().apply { writeBytes(ByteArray(size) { (it * 31 + it / 251).toByte() }) }; val out = File(tmp.root, "chegou-$size")
            send(file) { s, log ->
                val t = Pairing.decode(s.code)!!
                Socket(here, t.port).use { it.getOutputStream().write("GET / HTTP/1.1\r\nHost: abcdefghijklmnopq\r\n\r\n".toByteArray()); it.getInputStream().read() } // outro programa
                val wrong = Pairing.encode(Pairing.Target(t.address, t.port, ByteArray(10)))
                assertEquals("refused", assertThrows(BridgeException::class.java) { Pairing.receive(wrong, out) }.code); assertFalse(out.exists())
                assertTrue("estranhos não aparecem na tela: $log", log.isEmpty())
                assertEquals(size.toLong(), Pairing.receive(s.code, out)); assertArrayEquals(file.readBytes(), out.readBytes())
                waitFor("aviso de entregue: $log") { log.toList() == listOf("sending", "done") }
                waitFor("uma vez só") { runCatching { Pairing.receive(s.code, File(tmp.root, "de-novo")) }.exceptionOrNull() is BridgeException }
            }
        }
    }

    @Test
    fun whatWasChangedOrCutOnTheWayIsThrownAway() {
        val file = tmp.newFile().apply { writeBytes(ByteArray(2_500_000) { it.toByte() }) }
        send(file) { s, log ->
            val t = Pairing.decode(s.code)!!
            fun through(change: (ByteArray, Long, Int) -> Int): BridgeException {
                ServerSocket(0, 1, here).use { proxy ->
                    thread(isDaemon = true) {
                        runCatching {
                            proxy.accept().use { a -> Socket(here, t.port).use { b ->
                                thread(isDaemon = true) { runCatching { a.getInputStream().copyTo(b.getOutputStream()) } }
                                val buf = ByteArray(8192); var at = 0L
                                while (true) { val n = b.getInputStream().read(buf); if (n < 0) break; val k = change(buf, at, n); if (k < 0) break; a.getOutputStream().write(buf, 0, k); at += n }
                            } }
                        }
                    }
                    val out = File(tmp.root, "x")
                    val e = assertThrows(BridgeException::class.java) { Pairing.receive(Pairing.encode(Pairing.Target(here, proxy.localPort, t.key)), out, patience = 500) }
                    assertFalse("nada fica no disco", out.exists()); return e
                }
            }
            assertEquals("tampered", through { b, at, n -> if (1_500_000 in at until at + n) b[(1_500_000 - at).toInt()] = (b[(1_500_000 - at).toInt()] + 1).toByte(); n }.code)
            assertTrue(through { _, at, n -> if (at > 1_200_000) -1 else n }.code in setOf("io_error", "tampered"))
            // um aparelho com o código que some no meio (sem fechar a conexão) não prende os próximos
            val gone = Socket(here, t.port); gone.getInputStream().read(ByteArray(8))
            Pairing.encode(t).let { code -> val stuck = thread(isDaemon = true) { ServerSocket(0, 1, here).use { hole -> thread(isDaemon = true) { runCatching { hole.accept().use { a -> Socket(here, t.port).use { b ->
                thread(isDaemon = true) { runCatching { a.getInputStream().copyTo(b.getOutputStream()) } }; val few = ByteArray(200); val n = b.getInputStream().read(few); a.getOutputStream().write(few, 0, n); Thread.sleep(60_000) } } } }
                runCatching { Pairing.receive(Pairing.encode(Pairing.Target(here, hole.localPort, t.key)), File(tmp.root, "sumiu")) } } }
                waitFor("o que sumiu começou: $log") { log.count { it == "sending" } == 3 }; assertTrue(stuck.isAlive); assertEquals(s.code, code) }
            // o código continua valendo depois das quedas
            waitFor("volta a atender") { runCatching { Pairing.receive(s.code, File(tmp.root, "enfim")) }.isSuccess }
            assertArrayEquals(file.readBytes(), File(tmp.root, "enfim").readBytes()); gone.close(); assertTrue(log.toString(), log.any { it.startsWith("interrupted:") })
        }
    }

    /** Uma rede que cai a cada tanto: o que já chegou não é pedido de novo, e o resultado é o mesmo arquivo. */
    @Test
    fun aDroppedConnectionContinuesFromWhereItStopped() {
        val file = tmp.newFile().apply { writeBytes(ByteArray(6 * 1024 * 1024 + 5) { (it * 7 + it / 300).toByte() }) }
        send(file) { s, log ->
            val t = Pairing.decode(s.code)!!; val passed = java.util.concurrent.atomic.AtomicLong(); val links = java.util.concurrent.atomic.AtomicInteger()
            ServerSocket(0, 5, here).use { proxy ->
                thread(isDaemon = true) { while (true) { val a = runCatching { proxy.accept() }.getOrNull() ?: break; val turn = links.incrementAndGet()
                    runCatching { a.use { Socket(here, t.port).use { b ->
                        thread(isDaemon = true) { runCatching { a.getInputStream().copyTo(b.getOutputStream()) } }
                        val buf = ByteArray(8192); var at = 0L
                        while (true) { val n = b.getInputStream().read(buf); if (n < 0) break; if (turn < 3 && at > 2_300_000) break; a.getOutputStream().write(buf, 0, n); at += n; passed.addAndGet(n.toLong()) }
                    } } } } }
                val out = File(tmp.root, "retomado"); val states = CopyOnWriteArrayList<String>()
                assertEquals(file.length(), Pairing.receive(Pairing.encode(Pairing.Target(here, proxy.localPort, t.key)), out, state = { states += it }))
                assertArrayEquals(file.readBytes(), out.readBytes()); assertFalse(File(out.path + ".parcial").exists())
                assertEquals("duas quedas", 3, links.get()); assertEquals(listOf("retry", "", "retry", ""), states.toList())
                assertTrue("mandou de novo só o bloco que não terminou: ${passed.get()} de ${file.length()}", passed.get() < file.length() + 2 * 1_100_000)
                waitFor("entregue: $log") { log.lastOrNull() == "done" }
            }
        }
    }

    private fun mac(key: ByteArray, what: String, nonce: ByteArray): ByteArray = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256")); update(what.toByteArray()) }.doFinal(nonce)
    private fun pass(key: ByteArray, nonce: ByteArray) = mac(key, "arquivo", nonce).joinToString("") { "%02x".format(it) }.toCharArray()

    /** Um dos dois aparelhos ainda na 4.12: a conversa é a antiga, sem retomada, nos dois sentidos. */
    @Test
    fun aDeviceStillOnThePreviousVersionIsUnderstood() {
        val file = tmp.newFile().apply { writeBytes(ByteArray(1_500_000) { (it * 13).toByte() }) }
        send(file) { s, log -> // recebe com o protocolo da 4.12
            val t = Pairing.decode(s.code)!!
            Socket(here, t.port).use { k ->
                val i = java.io.DataInputStream(k.getInputStream()); val o = k.getOutputStream()
                val hello = ByteArray(4).also { i.readFully(it) }; assertEquals("QPR1", String(hello)); val nonce = ByteArray(16).also { i.readFully(it) }
                o.write(mac(t.key, "pedido", nonce)); o.flush(); assertEquals(file.length(), i.readLong())
                val got = java.io.ByteArrayOutputStream(); val rest = java.io.ByteArrayOutputStream()
                // cabeçalho de 32 bytes e blocos «tamanho, final, dados»
                val head = ByteArray(32).also { i.readFully(it) }; rest.write(head)
                while (true) { val n = i.readInt(); val last = i.readUnsignedByte(); val b = ByteArray(n).also { i.readFully(it) }; java.io.DataOutputStream(rest).apply { writeInt(n); writeByte(last); write(b) }; if (last == 1) break }
                com.santiovox.quilproduction.runtime.ChunkedAead.decrypt(rest.toByteArray().inputStream(), got, pass(t.key, nonce)); assertArrayEquals(file.readBytes(), got.toByteArray())
                o.write(mac(t.key, "recebido", nonce)); o.flush()
            }
            waitFor("entregue: $log") { log.lastOrNull() == "done" }
        }
        val key = ByteArray(10) { (it + 3).toByte() } // envia com o protocolo da 4.12
        ServerSocket(0, 1, here).use { old ->
            thread(isDaemon = true) { runCatching { old.accept().use { k ->
                val nonce = ByteArray(16) { (it * 5).toByte() }; val o = java.io.DataOutputStream(k.getOutputStream().buffered()); val i = java.io.DataInputStream(k.getInputStream())
                o.write("QPR1".toByteArray()); o.write(nonce); o.flush(); val ask = ByteArray(32).also { i.readFully(it) }; check(ask.contentEquals(mac(key, "pedido", nonce)))
                o.writeLong(file.length()); file.inputStream().use { com.santiovox.quilproduction.runtime.ChunkedAead.encrypt(it, o, pass(key, nonce), 10_000) }; o.flush(); i.readFully(ByteArray(32))
            } } }
            val out = File(tmp.root, "da-412"); assertEquals(file.length(), Pairing.receive(Pairing.encode(Pairing.Target(here, old.localPort, key)), out)); assertArrayEquals(file.readBytes(), out.readBytes())
        }
    }
}
