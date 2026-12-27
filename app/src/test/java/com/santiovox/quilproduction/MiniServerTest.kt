package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.ByteRanges
import com.santiovox.quilproduction.runtime.HttpReply
import com.santiovox.quilproduction.runtime.HttpRequest
import com.santiovox.quilproduction.runtime.MiniServer
import com.santiovox.quilproduction.runtime.ServerHandler
import com.santiovox.quilproduction.runtime.WsConnection
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Servidor HTTP/WebSocket próprio: testado com soquetes de verdade em 127.0.0.1 (sem Android). */
class MiniServerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val servers = mutableListOf<MiniServer>()

    @After
    fun stopAll() {
        servers.forEach { it.close() }
    }

    private class Handler(var onHandle: (HttpRequest) -> HttpReply = { HttpReply.text(200, "ok") }) : ServerHandler {
        val events = LinkedBlockingQueue<String>()
        var wsAllowed = true
        var accept = true
        override fun acceptConnection(remote: InetAddress) = accept
        override fun handle(req: HttpRequest) = onHandle(req)
        override fun acceptWebSocket(req: HttpRequest) = wsAllowed
        override fun onWsOpen(conn: WsConnection, req: HttpRequest) { events.add("open:${req.path}") }
        override fun onWsMessage(conn: WsConnection, text: String?, bytes: ByteArray?) {
            if (text != null) { events.add("text:$text"); conn.sendText("echo:$text") } else { events.add("bin:${bytes!!.size}"); conn.sendBinary(bytes) }
        }
        override fun onWsClose(conn: WsConnection) { events.add("close") }
    }

    private fun start(h: ServerHandler, maxBody: Int = 1024, rate: Int = 600): Int {
        val s = MiniServer(0, h, maxBody = maxBody, rateLimitPer10s = rate)
        servers += s
        return s.start()
    }

    private class Resp(val status: Int, val headers: Map<String, String>, val body: ByteArray) {
        val text get() = String(body, Charsets.UTF_8)
    }

    private fun connect(port: Int) = Socket("127.0.0.1", port).apply { soTimeout = 5000 }

    private fun readLine(i: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = i.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(b.toChar())
        }
    }

    private fun readResponse(i: InputStream, head: Boolean = false): Resp? {
        val status = readLine(i)?.split(' ')?.get(1)?.toInt() ?: return null
        val h = LinkedHashMap<String, String>()
        while (true) {
            val l = readLine(i) ?: break
            if (l.isEmpty()) break
            h[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim()
        }
        val n = if (head || status == 304 || status == 204) 0 else h["content-length"]?.toInt() ?: 0
        val body = ByteArray(n)
        var off = 0
        while (off < n) { val r = i.read(body, off, n - off); if (r < 0) break; off += r }
        return Resp(status, h, body)
    }

    private fun roundTrip(port: Int, request: String, head: Boolean = false): Resp? =
        connect(port).use { s ->
            s.getOutputStream().apply { write(request.toByteArray(Charsets.ISO_8859_1)); flush() }
            readResponse(s.getInputStream(), head)
        }

    // ------------------------------------------------------------------ HTTP

    @Test
    fun postRoundTripWithDecodedPathAndLowercaseHeaders() {
        var seen: HttpRequest? = null
        val port = start(Handler { seen = it; HttpReply.text(201, "criado") })
        val r = roundTrip(port, "POST /a%20b/%C3%A9?x=1&y=2 HTTP/1.1\r\nHost: x\r\nX-Teste: Valor\r\nContent-Length: 5\r\nConnection: close\r\n\r\nhello")!!
        assertEquals(201, r.status)
        assertEquals("criado", r.text)
        val q = seen!!
        assertEquals("POST", q.method)
        assertEquals("/a b/é", q.path)
        assertEquals("x=1&y=2", q.query)
        assertEquals("Valor", q.headers["x-teste"])
        assertEquals("hello", String(q.body))
    }

    @Test
    fun keepAliveServesTwoRequestsOnOneConnection() {
        val port = start(Handler { HttpReply.text(200, "r:" + it.path) })
        connect(port).use { s ->
            val o = s.getOutputStream(); val i = s.getInputStream()
            o.write("GET /um HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); o.flush()
            assertEquals("r:/um", readResponse(i)!!.text)
            o.write("GET /dois HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray()); o.flush()
            assertEquals("r:/dois", readResponse(i)!!.text)
        }
    }

    @Test
    fun malformedRequestsAreRejected() {
        val port = start(Handler())
        assertEquals(400, roundTrip(port, "ISSO NAO E HTTP\r\n\r\n")!!.status)
        assertEquals(400, roundTrip(port, "GET relativo HTTP/1.1\r\n\r\n")!!.status)
        assertEquals(505, roundTrip(port, "GET / HTTP/2.0\r\n\r\n")!!.status)
        assertEquals(400, roundTrip(port, "GET /%zz HTTP/1.1\r\n\r\n")!!.status)
        assertEquals(400, roundTrip(port, "GET / HTTP/1.1\r\nBad Header: x\r\n\r\n")!!.status)
        assertEquals(400, roundTrip(port, "GET / HTTP/1.1\r\nHost: x\r\n folded\r\n\r\n")!!.status)
    }

    @Test
    fun requestSmugglingVectorsAreRejected() {
        val port = start(Handler())
        assertEquals(400, roundTrip(port, "POST / HTTP/1.1\r\nContent-Length: 3\r\nContent-Length: 4\r\n\r\nabcd")!!.status)
        assertEquals(400, roundTrip(port, "POST / HTTP/1.1\r\nContent-Length: 3\r\nTransfer-Encoding: chunked\r\n\r\n0\r\n\r\n")!!.status)
        assertEquals(400, roundTrip(port, "POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n")!!.status)
        assertEquals(501, roundTrip(port, "POST / HTTP/1.1\r\nTransfer-Encoding: gzip\r\n\r\n")!!.status)
    }

    @Test
    fun repeatedEqualContentLengthIsAccepted() {
        val port = start(Handler { HttpReply.text(200, String(it.body)) })
        assertEquals("abc", roundTrip(port, "POST / HTTP/1.1\r\nContent-Length: 3\r\nContent-Length: 3\r\nConnection: close\r\n\r\nabc")!!.text)
    }

    @Test
    fun oversizedBodyAndHeadersAreRefused() {
        val port = start(Handler(), maxBody = 1024)
        assertEquals(413, roundTrip(port, "POST / HTTP/1.1\r\nContent-Length: 5000\r\n\r\n")!!.status)
        assertEquals(431, roundTrip(port, "GET / HTTP/1.1\r\nX-Grande: ${"a".repeat(9000)}\r\n\r\n")!!.status)
    }

    @Test
    fun chunkedBodyIsDecodedAndBounded() {
        val port = start(Handler({ HttpReply.text(200, String(it.body)) }), maxBody = 20)
        val ok = roundTrip(port, "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\nConnection: close\r\n\r\n5\r\nhello\r\n6\r\n mundo\r\n0\r\n\r\n")!!
        assertEquals("hello mundo", ok.text)
        val big = roundTrip(port, "POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n20\r\n${"x".repeat(32)}\r\n0\r\n\r\n")!!
        assertEquals(413, big.status)
    }

    @Test
    fun responseHeadersCannotInjectNewHeaders() {
        val port = start(Handler { HttpReply(200, mapOf("X-A" to "v\r\nSet-Cookie: pwned=1", "Bad Name" to "x", "X-Ok" to "bom"), "ok".toByteArray()) })
        val r = roundTrip(port, "GET / HTTP/1.1\r\nConnection: close\r\n\r\n")!!
        assertNull(r.headers["set-cookie"])
        assertNull(r.headers["x-a"])
        assertEquals("bom", r.headers["x-ok"])
    }

    @Test
    fun fileRepliesSupportRangeEtagAndHead() {
        val f = tmp.newFile("dados.bin").apply { writeBytes(ByteArray(100) { it.toByte() }) }
        val port = start(Handler { HttpReply(200, file = f) })
        val whole = roundTrip(port, "GET / HTTP/1.1\r\nConnection: close\r\n\r\n")!!
        assertEquals(200, whole.status); assertEquals(100, whole.body.size)
        assertEquals("bytes", whole.headers["accept-ranges"])

        val part = roundTrip(port, "GET / HTTP/1.1\r\nRange: bytes=10-19\r\nConnection: close\r\n\r\n")!!
        assertEquals(206, part.status)
        assertEquals("bytes 10-19/100", part.headers["content-range"])
        assertArrayEquals(ByteArray(10) { (it + 10).toByte() }, part.body)

        val tail = roundTrip(port, "GET / HTTP/1.1\r\nRange: bytes=-5\r\nConnection: close\r\n\r\n")!!
        assertEquals(206, tail.status); assertArrayEquals(ByteArray(5) { (it + 95).toByte() }, tail.body)

        assertEquals(416, roundTrip(port, "GET / HTTP/1.1\r\nRange: bytes=500-\r\nConnection: close\r\n\r\n")!!.status)

        val etag = whole.headers["etag"]!!
        assertEquals(304, roundTrip(port, "GET / HTTP/1.1\r\nIf-None-Match: $etag\r\nConnection: close\r\n\r\n")!!.status)

        val head = roundTrip(port, "HEAD / HTTP/1.1\r\nConnection: close\r\n\r\n", head = true)!!
        assertEquals(200, head.status); assertEquals("100", head.headers["content-length"]); assertEquals(0, head.body.size)
    }

    @Test
    fun perIpRateLimitAnswers429() {
        val port = start(Handler(), rate = 3)
        val codes = (1..5).map { roundTrip(port, "GET / HTTP/1.1\r\nConnection: close\r\n\r\n")?.status }
        assertEquals(listOf(200, 200, 200), codes.take(3))
        assertEquals(429, codes[3])
    }

    @Test
    fun refusedConnectionsGetNoResponse() {
        val h = Handler().apply { accept = false }
        val port = start(h)
        val r = try { roundTrip(port, "GET / HTTP/1.1\r\n\r\n") } catch (_: Exception) { null }
        assertNull(r)
    }

    // ------------------------------------------------------------------ WebSocket

    private val key = "dGhlIHNhbXBsZSBub25jZQ=="

    private fun handshake(s: Socket, path: String = "/ws", origin: String? = null): Resp {
        val extra = if (origin != null) "Origin: $origin\r\n" else ""
        s.getOutputStream().apply {
            write("GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n$extra\r\n".toByteArray())
            flush()
        }
        val status = readLine(s.getInputStream())!!.split(' ')[1].toInt()
        val h = LinkedHashMap<String, String>()
        while (true) { val l = readLine(s.getInputStream()) ?: break; if (l.isEmpty()) break; h[l.substringBefore(':').lowercase()] = l.substringAfter(':').trim() }
        return Resp(status, h, ByteArray(0))
    }

    private fun send(o: OutputStream, opcode: Int, payload: ByteArray, fin: Boolean = true, mask: Boolean = true) {
        val b = ByteArrayOutputStream()
        b.write((if (fin) 0x80 else 0) or opcode)
        val m = if (mask) 0x80 else 0
        when {
            payload.size < 126 -> b.write(m or payload.size)
            payload.size <= 0xFFFF -> { b.write(m or 126); b.write(payload.size shr 8); b.write(payload.size) }
            else -> { b.write(m or 127); for (i in 7 downTo 0) b.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt()) }
        }
        if (mask) {
            val k = byteArrayOf(1, 2, 3, 4)
            b.write(k)
            b.write(ByteArray(payload.size) { (payload[it].toInt() xor k[it % 4].toInt()).toByte() })
        } else b.write(payload)
        o.write(b.toByteArray()); o.flush()
    }

    private fun recv(i: InputStream): Pair<Int, ByteArray> {
        val b0 = i.read(); val b1 = i.read()
        var len = (b1 and 0x7F).toLong()
        if (len == 126L) len = ((i.read() shl 8) or i.read()).toLong()
        val p = ByteArray(len.toInt()); var off = 0
        while (off < p.size) { val r = i.read(p, off, p.size - off); if (r < 0) break; off += r }
        return (b0 and 0x0F) to p
    }

    @Test
    fun webSocketHandshakeUsesTheRfcAcceptValue() {
        val port = start(Handler())
        connect(port).use { s ->
            val r = handshake(s)
            assertEquals(101, r.status)
            assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", r.headers["sec-websocket-accept"])
        }
    }

    @Test
    fun webSocketEchoPingBinaryAndClose() {
        val h = Handler()
        val port = start(h)
        connect(port).use { s ->
            handshake(s)
            val o = s.getOutputStream(); val i = s.getInputStream()
            assertEquals("open:/ws", h.events.poll(3, TimeUnit.SECONDS))

            send(o, 0x1, "oi".toByteArray())
            val (op, p) = recv(i)
            assertEquals(0x1, op); assertEquals("echo:oi", String(p))

            send(o, 0x9, "ping".toByteArray())
            val (op2, p2) = recv(i)
            assertEquals(0xA, op2); assertEquals("ping", String(p2))

            val bin = ByteArray(70_000) { (it % 251).toByte() } // usa o comprimento de 64 bits
            send(o, 0x2, bin)
            // o servidor limita mensagens a 1 MB por padrão; 70 KB passa
            val b0 = i.read(); val b1 = i.read()
            assertEquals(0x82, b0); assertEquals(127, b1)
            var len = 0L; repeat(8) { len = (len shl 8) or i.read().toLong() }
            assertEquals(70_000L, len)
            val got = ByteArray(70_000); var off = 0
            while (off < got.size) off += i.read(got, off, got.size - off)
            assertArrayEquals(bin, got)

            send(o, 0x8, byteArrayOf(0x03, 0xE8.toByte()))
            assertEquals(0x8, recv(i).first)
        }
        assertTrue("o handler precisa ter recebido a mensagem de texto", h.events.contains("text:oi"))
    }

    @Test
    fun webSocketReassemblesFragmentedMessages() {
        val port = start(Handler())
        connect(port).use { s ->
            handshake(s)
            val o = s.getOutputStream(); val i = s.getInputStream()
            send(o, 0x1, "he".toByteArray(), fin = false)
            send(o, 0x9, "p".toByteArray()) // controle no meio de uma mensagem fragmentada é permitido
            send(o, 0x0, "llo".toByteArray(), fin = true)
            val a = recv(i); assertEquals(0xA, a.first)
            val b = recv(i); assertEquals("echo:hello", String(b.second))
        }
    }

    @Test
    fun webSocketProtocolViolationsCloseTheConnection() {
        val port = start(Handler())
        // cliente sem máscara -> 1002
        connect(port).use { s ->
            handshake(s)
            send(s.getOutputStream(), 0x1, "x".toByteArray(), mask = false)
            val (op, p) = recv(s.getInputStream())
            assertEquals(0x8, op); assertEquals(1002, ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF))
        }
        // UTF-8 inválido -> 1007
        connect(port).use { s ->
            handshake(s)
            send(s.getOutputStream(), 0x1, byteArrayOf(0xC3.toByte(), 0x28))
            val (op, p) = recv(s.getInputStream())
            assertEquals(0x8, op); assertEquals(1007, ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF))
        }
        // bits RSV ligados -> 1002
        connect(port).use { s ->
            handshake(s)
            s.getOutputStream().apply { write(byteArrayOf(0xC1.toByte(), 0x80.toByte(), 1, 2, 3, 4)); flush() }
            val (op, p) = recv(s.getInputStream())
            assertEquals(0x8, op); assertEquals(1002, ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF))
        }
    }

    @Test
    fun webSocketMessagesAboveTheLimitAreRefused() {
        val h = Handler()
        val s0 = MiniServer(0, h, maxWsMessage = 1000).also { servers += it }
        val port = s0.start()
        connect(port).use { s ->
            handshake(s)
            send(s.getOutputStream(), 0x2, ByteArray(2000))
            val (op, p) = recv(s.getInputStream())
            assertEquals(0x8, op); assertEquals(1009, ((p[0].toInt() and 0xFF) shl 8) or (p[1].toInt() and 0xFF))
        }
    }

    @Test
    fun webSocketHandlerCanRefuseTheUpgrade() {
        val h = Handler().apply { wsAllowed = false }
        val port = start(h)
        connect(port).use { s -> assertEquals(403, handshake(s).status) }
    }

    // ------------------------------------------------------------------ utilidades

    @Test
    fun percentDecodeHandlesUtf8AndRejectsGarbage() {
        assertEquals("/a b/é", MiniServer.percentDecode("/a%20b/%C3%A9"))
        assertEquals("/já", MiniServer.percentDecode("/j\u00C3\u00A1")) // bytes crus UTF-8 lidos como ISO-8859-1
        assertEquals("a+b", MiniServer.percentDecode("a+b"))
        for (bad in listOf("%", "%4", "%zz", "%C3%28", "%FF")) {
            try { MiniServer.percentDecode(bad); throw AssertionError("'$bad' devia falhar") } catch (_: IllegalArgumentException) {}
        }
    }

    @Test
    fun limitedInputStreamCountsSkipsAgainstTheLimit() {
        // O Chromium pula o começo do fluxo com skip(); o trecho de um 206 tem de continuar com o tamanho certo
        // (bug medido no aparelho: "bytes=1-2" devolvia 3 bytes porque o skip não contava).
        val data = ByteArray(10) { it.toByte() }
        val s = com.santiovox.quilproduction.runtime.LimitedInputStream(java.io.ByteArrayInputStream(data), 3)
        assertEquals(1L, s.skip(1))
        assertArrayEquals(byteArrayOf(1, 2), s.readBytes())
        assertEquals(-1, s.read())
        assertEquals(0L, s.skip(5))
        val t = com.santiovox.quilproduction.runtime.LimitedInputStream(java.io.ByteArrayInputStream(data), 4)
        assertEquals(4, t.read(ByteArray(100)))
    }

    @Test
    fun byteRangesParsing() {
        fun p(h: String?, size: Long = 100) = ByteRanges.parse(h, size)
        assertEquals(ByteRanges.Result.Whole, p(null))
        assertEquals(ByteRanges.Result.Partial(0, 9), p("bytes=0-9"))
        assertEquals(ByteRanges.Result.Partial(90, 99), p("bytes=90-"))
        assertEquals(ByteRanges.Result.Partial(95, 99), p("bytes=-5"))
        assertEquals(ByteRanges.Result.Partial(0, 99), p("bytes=-500"))
        assertEquals(ByteRanges.Result.Partial(10, 99), p("bytes=10-5000"))
        assertEquals(ByteRanges.Result.Unsatisfiable, p("bytes=100-"))
        assertEquals(ByteRanges.Result.Unsatisfiable, p("bytes=-0"))
        assertEquals(ByteRanges.Result.Unsatisfiable, p("bytes=0-1", size = 0))
        assertEquals("vários intervalos: resposta inteira (permitido)", ByteRanges.Result.Whole, p("bytes=0-1,5-6"))
        assertEquals(ByteRanges.Result.Whole, p("items=0-1"))
        assertEquals(ByteRanges.Result.Whole, p("bytes=a-b"))
        assertEquals(ByteRanges.Result.Whole, p("bytes=9-3"))
        assertEquals("If-Range que não bate: inteiro", ByteRanges.Result.Whole, ByteRanges.parse("bytes=0-1", 100, "\"outro\"", "\"etag\""))
        assertEquals(ByteRanges.Result.Partial(0, 1), ByteRanges.parse("bytes=0-1", 100, "\"etag\"", "\"etag\""))
        assertFalse(MiniServer.safeHeader("A B", "x"))
        assertTrue(MiniServer.safeHeader("X-A", "valor"))
        assertFalse(MiniServer.safeHeader("X-A", "a\nb"))
        assertNotNull(MiniServer.reason(799))
    }
}
