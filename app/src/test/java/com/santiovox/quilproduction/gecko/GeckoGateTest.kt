package com.santiovox.quilproduction.gecko

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A saída de cada app no GeckoView, sem o Gecko: quem pode, quem não pode e o que acontece com as conexões abertas quando a permissão cai. */
class GeckoGateTest {
    private val a = "aaaaaaaaaaaaaaaa"; private val b = "bbbbbbbbbbbbbbbb"
    private val opened = CopyOnWriteArrayList<AutoCloseable>(); private val reached = AtomicInteger()
    private val far = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).also { s ->
        thread(isDaemon = true) { while (!s.isClosed) { val c = runCatching { s.accept() }.getOrNull() ?: break; reached.incrementAndGet(); opened += c; thread(isDaemon = true) { runCatching { c.getInputStream().copyTo(c.getOutputStream()) } } } }
    }
    private val sites = ArrayList<GeckoGate.Site>()

    private inner class App(id: String, @Volatile var ok: Boolean, internet: (App) -> Boolean = { it.ok }) {
        val site = GeckoGate.Site(id, 0, { null }, { "" }, true, { _, _ -> error("sem ponte") }, { internet(this) }, { ok }).also { sites += it; GeckoGate.add(it) }
        fun revoke() { ok = false; GeckoGate.cut(site.appId) }
    }

    @After fun after() { sites.forEach(GeckoGate::remove); opened.forEach { runCatching { it.close() } }; far.close() }

    private fun socket() = Socket("127.0.0.1", GeckoGate.port()).also { it.soTimeout = 5_000; opened += it }

    /** O código da resposta do SOCKS5 (0 = ligado, 2 = não pode) e a conexão. */
    private fun signed(app: String, key: String = GeckoGate.key): Pair<Int, Socket> {
        val s = socket(); val o = s.getOutputStream(); val i = DataInputStream(s.getInputStream()); val host = "127.0.0.1".toByteArray()
        o.write(byteArrayOf(5, 1, 2)); assertEquals(5, i.read()); assertEquals(2, i.read())
        o.write(byteArrayOf(1, app.length.toByte()) + app.toByteArray() + byteArrayOf(key.length.toByte()) + key.toByteArray()); i.read(); if (i.read() != 0) return -1 to s
        o.write(byteArrayOf(5, 1, 0, 3, host.size.toByte()) + host + byteArrayOf((far.localPort shr 8).toByte(), far.localPort.toByte()))
        val r = ByteArray(10); i.readFully(r); return r[1].toInt() to s
    }
    private fun unsigned(): Pair<Int, Socket> {
        val s = socket(); s.getOutputStream().write("CONNECT 127.0.0.1:${far.localPort} HTTP/1.1\r\nHost: x\r\nProxy-Authorization: Basic ${Base64.getEncoder().encodeToString("${GeckoGate.USER}:${GeckoGate.key}".toByteArray())}\r\n\r\n".toByteArray())
        val head = StringBuilder(); while (!head.endsWith("\r\n\r\n")) { val c = s.getInputStream().read(); if (c < 0) break; head.append(c.toChar()) }
        return head.split(' ')[1].toInt() to s
    }
    private fun alive(s: Socket) = runCatching { s.getOutputStream().write(7); s.getInputStream().read() == 7 }.getOrDefault(false)
    private fun ends(s: Socket) = runCatching { s.getInputStream().read() }.getOrDefault(-1) == -1

    @Test fun onlyTheOwnerOfThePermissionGetsOut() {
        App(a, true); App(b, false)
        val (yes, s) = signed(a); assertEquals(0, yes); assertTrue(alive(s))
        assertEquals("o vizinho sem permissão", 2, signed(b).first); assertEquals("um app que não está aberto", 2, signed("cccccccccccccccc").first); assertEquals("chave errada", -1, signed(a, "0".repeat(48)).first)
        assertEquals("sem assinatura e com um app que não pode", 403, unsigned().first); assertEquals(1, reached.get())
    }

    @Test fun losingThePermissionCutsTheOpenConnectionsOfThatAppOnly() {
        val one = App(a, true); App(b, true)
        val mine = signed(a).second; val other = signed(b).second; val nobody = unsigned().also { assertEquals(200, it.first) }.second
        assertTrue(alive(mine) && alive(other) && alive(nobody)); one.revoke()
        assertTrue("a dele acaba", ends(mine)); assertTrue("a que podia ser dele também", ends(nobody)); assertTrue("a do vizinho continua", alive(other))
    }

    @Test fun openingAnAppWithoutPermissionEndsWhatHasNoOwner() {
        App(a, true); val nobody = unsigned().also { assertEquals(200, it.first) }.second; val mine = signed(a).second; assertTrue(alive(nobody)); App(b, false)
        assertTrue("o Gecko a reaproveitaria para o app novo", ends(nobody)); assertTrue(alive(mine))
    }

    /** A pessoa diz sim e volta atrás antes de a ligação ser anotada: não havia nada para cortar, e a conexão saía. */
    @Test fun aPermissionThatFallsWhileConnectingOpensNothing() {
        App(a, false) { true }
        assertEquals(2, signed(a).first); assertEquals(403, unsigned().first); assertEquals(0, reached.get())
    }

    @Test fun closingTheAppEndsItsConnections() {
        val one = App(a, true); val mine = signed(a).second; assertTrue(alive(mine)); GeckoGate.remove(one.site); assertTrue(ends(mine)); assertEquals(2, signed(a).first)
    }
}
