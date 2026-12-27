package com.santiovox.quilproduction.runtime

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Servidor HTTP/1.1 + WebSocket próprio do Quil (puro Java: roda e é testado na JVM, sem Android).
 *
 * Por que não NanoHTTPD: aqui cada limite é nosso. Linha de pedido e cabeçalhos com tamanho máximo, prazo total para
 * receber os cabeçalhos (anti-slowloris), corpo com teto, rejeição de Content-Length duplicado/conflitante e de
 * Content-Length + Transfer-Encoding (anti request smuggling), pool de threads limitado, limite de pedidos por IP,
 * resposta sem injeção de cabeçalhos (CR/LF) e quadros WebSocket validados (máscara, RSV, UTF-8, tamanho).
 */
class HttpRequest(
    val method: String,
    val target: String,
    /** Caminho já decodificado (UTF-8, sem a query). */
    val path: String,
    val query: String,
    val version: String,
    /** Nomes em minúsculas; valores repetidos unidos por ", ". */
    val headers: Map<String, String>,
    val body: ByteArray,
    val remote: InetAddress,
    val remotePort: Int,
)

class HttpReply(
    val status: Int,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
    /** Alternativa a [body]: arquivo servido com Range/ETag. */
    val file: File? = null,
    val contentType: String? = null,
) {
    companion object {
        fun text(status: Int, text: String, contentType: String = "text/plain; charset=utf-8") =
            HttpReply(status, body = text.toByteArray(Charsets.UTF_8), contentType = contentType)
    }
}

interface ServerHandler {
    /** Antes de qualquer leitura: aceitar esta conexão? (filtro por origem) */
    fun acceptConnection(remote: InetAddress): Boolean

    /** Atende o pedido. Pode bloquear (a thread é da conexão). */
    fun handle(req: HttpRequest): HttpReply

    /** O pedido é um upgrade WebSocket válido: aceitar? (checagem de Origin etc.) */
    fun acceptWebSocket(req: HttpRequest): Boolean = false

    fun onWsOpen(conn: WsConnection, req: HttpRequest) {}
    fun onWsMessage(conn: WsConnection, text: String?, bytes: ByteArray?) {}
    fun onWsClose(conn: WsConnection) {}
}

class HttpError(val status: Int, message: String) : Exception(message)

class WsConnection internal constructor(val id: String, val remote: InetAddress, private val socket: Socket, private val out: OutputStream) : Closeable {
    @Volatile
    var closed = false
        private set

    fun sendText(text: String): Boolean = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))
    fun sendBinary(bytes: ByteArray): Boolean = sendFrame(0x2, bytes)

    fun closeWith(code: Int, reason: String = "") {
        if (closed) return
        val r = reason.toByteArray(Charsets.UTF_8).let { if (it.size > 120) it.copyOf(120) else it }
        val payload = ByteArray(2 + r.size)
        payload[0] = (code shr 8).toByte(); payload[1] = code.toByte()
        r.copyInto(payload, 2)
        sendFrame(0x8, payload)
        closed = true
        runCatching { socket.shutdownOutput() }
    }

    override fun close() {
        closeWith(1000)
        runCatching { socket.close() }
    }

    internal fun sendFrame(opcode: Int, payload: ByteArray): Boolean = synchronized(out) {
        if (closed && opcode != 0x8) return false
        try {
            val n = payload.size
            out.write(0x80 or opcode)
            when {
                n < 126 -> out.write(n)
                n <= 0xFFFF -> { out.write(126); out.write(n shr 8); out.write(n) }
                else -> { out.write(127); for (i in 7 downTo 0) out.write(((n.toLong() shr (8 * i)) and 0xFF).toInt()) }
            }
            out.write(payload)
            out.flush()
            true
        } catch (_: IOException) {
            closed = true
            false
        }
    }
}

class MiniServer(
    private val port: Int,
    private val handler: ServerHandler,
    private val maxBody: Int = 2 * 1024 * 1024,
    private val maxConnections: Int = 96,
    private val maxWebSockets: Int = 48,
    private val maxWsMessage: Int = 1024 * 1024,
    /** Pedidos por IP a cada 10 s. */
    private val rateLimitPer10s: Int = 600,
    /** TLS (HTTPS/WSS): passe a fábrica de [Tls.serverFactory]. */
    private val socketFactory: javax.net.ServerSocketFactory = javax.net.ServerSocketFactory.getDefault(),
) : Closeable {

    @Volatile
    private var server: ServerSocket? = null
    private val pool = ThreadPoolExecutor(0, maxConnections, 20, TimeUnit.SECONDS, SynchronousQueue()) { r ->
        Thread(r, "quil-http").apply { isDaemon = true }
    }
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val wsConns = ConcurrentHashMap<String, WsConnection>()
    private val limiters = ConcurrentHashMap<String, RateLimiter>()
    private val wsCounter = AtomicInteger()

    val localPort: Int get() = server?.localPort ?: -1

    fun start(): Int {
        val s = socketFactory.createServerSocket(port, 64)
        s.reuseAddress = true
        server = s
        Thread({ acceptLoop(s) }, "quil-http-accept").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun webSocketCount() = wsConns.size
    fun webSocket(id: String): WsConnection? = wsConns[id]
    fun allWebSockets(): Collection<WsConnection> = wsConns.values

    override fun close() {
        val s = server
        server = null
        runCatching { s?.close() }
        // ArrayList(c) e não c.toList(): numa coleção concorrente o toList() do Kotlin pode lançar NoSuchElementException
        // se uma conexão terminar entre o size() e o iterator() (corrida real, vista nos testes).
        ArrayList(sockets).forEach { runCatching { it.close() } }
        sockets.clear()
        wsConns.clear()
        pool.shutdownNow()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val sock = try { s.accept() } catch (_: SocketException) { break } catch (_: IOException) { break }
            if (!handler.acceptConnection(sock.inetAddress)) { runCatching { sock.close() }; continue }
            try {
                sockets += sock
                pool.execute {
                    try { serve(sock) } catch (_: Throwable) { /* conexão encerrada */ } finally {
                        sockets -= sock
                        runCatching { sock.close() }
                    }
                }
            } catch (_: RejectedExecutionException) {
                sockets -= sock
                runCatching { sock.close() } // servidor lotado: recusa em vez de enfileirar sem fim
            }
        }
    }

    // ------------------------------------------------------------------ conexão

    private fun serve(sock: Socket) {
        sock.tcpNoDelay = true
        val input = BufferedInputStream(sock.getInputStream(), 8192)
        val out = BufferedOutputStream(sock.getOutputStream(), 8192)
        var served = 0
        while (served < MAX_KEEPALIVE_REQUESTS && server != null) {
            sock.soTimeout = if (served == 0) 15_000 else 10_000
            val parsed: HttpRequest? = try {
                readRequest(input, out, sock)
            } catch (e: HttpError) {
                writeReply(out, null, HttpReply.text(e.status, e.message ?: "Erro"), forceClose = true)
                return
            } catch (_: SocketTimeoutException) {
                return
            } catch (_: IOException) {
                return
            }
            val req = parsed ?: return
            served++

            if (!allowedRate(req.remote)) {
                writeReply(out, req, HttpReply(429, mapOf("Retry-After" to "10"), "Muitas requisições".toByteArray()), forceClose = true)
                return
            }
            if (isWebSocketUpgrade(req)) {
                upgradeWebSocket(sock, input, out, req)
                return
            }
            val reply = try {
                handler.handle(req)
            } catch (_: Exception) {
                HttpReply.text(500, "Erro interno")
            }
            if (!writeReply(out, req, reply, forceClose = false)) return
        }
    }

    private fun allowedRate(ip: InetAddress): Boolean {
        if (limiters.size > 2000) limiters.clear()
        return limiters.getOrPut(ip.hostAddress ?: "?") { RateLimiter(rateLimitPer10s, 10_000) }.tryAcquire()
    }

    // ------------------------------------------------------------------ leitura do pedido

    private fun readRequest(input: BufferedInputStream, out: OutputStream, sock: Socket): HttpRequest? {
        input.mark(1)
        val first = input.read()
        if (first < 0) return null // o outro lado fechou, normalmente
        input.reset()
        val deadline = System.nanoTime() + HEADER_DEADLINE_NS
        var budget = MAX_HEADER_BYTES

        var line = readLine(input, deadline, MAX_LINE)
        var blank = 0
        while (line.isEmpty()) { // RFC 7230 §3.5: tolera linhas em branco antes do pedido
            if (++blank > 2) throw HttpError(400, "Pedido inválido")
            line = readLine(input, deadline, MAX_LINE)
        }
        budget -= line.length
        val parts = line.split(' ')
        if (parts.size != 3) throw HttpError(400, "Linha de pedido inválida")
        val (method, target, version) = parts
        if (!METHOD_RE.matches(method)) throw HttpError(400, "Método inválido")
        if (version != "HTTP/1.1" && version != "HTTP/1.0") throw HttpError(505, "Versão HTTP não suportada")
        if (target.isEmpty() || target.length > MAX_LINE || !(target.startsWith("/") || target == "*")) throw HttpError(400, "Alvo inválido")

        val headers = LinkedHashMap<String, String>()
        var count = 0
        while (true) {
            val h = readLine(input, deadline, MAX_LINE)
            if (h.isEmpty()) break
            budget -= h.length
            if (budget < 0 || ++count > MAX_HEADERS) throw HttpError(431, "Cabeçalhos grandes demais")
            if (h[0] == ' ' || h[0] == '\t') throw HttpError(400, "Cabeçalho dobrado não é aceito")
            val colon = h.indexOf(':')
            if (colon <= 0) throw HttpError(400, "Cabeçalho inválido")
            val name = h.substring(0, colon)
            if (!TOKEN_RE.matches(name)) throw HttpError(400, "Nome de cabeçalho inválido")
            val value = h.substring(colon + 1).trim()
            val key = name.lowercase()
            val prev = headers[key]
            if (prev == null) headers[key] = value
            else if (key == "content-length" && prev != value) throw HttpError(400, "Content-Length conflitante")
            else if (key != "content-length") headers[key] = "$prev, $value"
        }

        val te = headers["transfer-encoding"]
        val cl = headers["content-length"]
        if (te != null && cl != null) throw HttpError(400, "Content-Length e Transfer-Encoding juntos")
        if (headers["expect"]?.equals("100-continue", true) == true && version == "HTTP/1.1") {
            if (cl != null && cl.toLongOrNull()?.let { it > maxBody } == true) throw HttpError(413, "Corpo grande demais")
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush()
        }
        val body: ByteArray = when {
            te != null -> {
                if (!te.equals("chunked", true)) throw HttpError(501, "Transfer-Encoding não suportado")
                readChunked(input)
            }
            cl != null -> {
                if (!cl.all { it in '0'..'9' } || cl.length > 12) throw HttpError(400, "Content-Length inválido")
                val n = cl.toLong()
                if (n > maxBody) throw HttpError(413, "Corpo grande demais")
                readFully(input, n.toInt())
            }
            else -> ByteArray(0)
        }

        val qi = target.indexOf('?')
        val rawPath = if (qi >= 0) target.substring(0, qi) else target
        val query = if (qi >= 0) target.substring(qi + 1) else ""
        val path = try { percentDecode(rawPath) } catch (_: IllegalArgumentException) { throw HttpError(400, "Caminho inválido") }
        if (path.contains('\u0000')) throw HttpError(400, "Caminho inválido")
        return HttpRequest(method, target, path, query, version, headers, body, sock.inetAddress, sock.port)
    }

    /** Lê até CRLF (ou LF). Estoura se passar de [max] ou do [deadline] total. */
    private fun readLine(input: InputStream, deadlineNs: Long, max: Int): String {
        val sb = StringBuilder()
        while (true) {
            if (System.nanoTime() > deadlineNs) throw SocketTimeoutException("cabeçalhos lentos demais")
            val b = input.read()
            if (b < 0) throw IOException("fim inesperado")
            if (b == '\n'.code) {
                if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                return sb.toString()
            }
            if (b == 0) throw HttpError(400, "Byte nulo no cabeçalho")
            sb.append(b.toChar()) // ISO-8859-1: um byte, um char
            if (sb.length > max) throw HttpError(431, "Linha grande demais")
        }
    }

    private fun readFully(input: InputStream, n: Int): ByteArray {
        val data = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(data, off, n - off)
            if (r < 0) throw IOException("corpo incompleto")
            off += r
        }
        return data
    }

    private fun readChunked(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val deadline = System.nanoTime() + BODY_DEADLINE_NS
        while (true) {
            val sizeLine = readLine(input, deadline, 64).substringBefore(';').trim()
            if (sizeLine.isEmpty() || sizeLine.length > 8 || !sizeLine.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) throw HttpError(400, "Chunk inválido")
            val size = sizeLine.toInt(16)
            if (size == 0) break
            if (out.size() + size > maxBody) throw HttpError(413, "Corpo grande demais")
            out.write(readFully(input, size))
            if (readLine(input, deadline, 8).isNotEmpty()) throw HttpError(400, "Chunk malformado")
        }
        var trailers = 0
        while (readLine(input, deadline, MAX_LINE).isNotEmpty()) if (++trailers > 20) throw HttpError(431, "Trailers demais")
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ resposta

    /** Devolve true se a conexão pode continuar (keep-alive). */
    private fun writeReply(out: OutputStream, req: HttpRequest?, reply: HttpReply, forceClose: Boolean): Boolean {
        try {
            val head = req?.method == "HEAD"
            val file = reply.file
            var status = reply.status
            var rangeStart = 0L
            var rangeEnd = -1L
            var total = reply.body?.size?.toLong() ?: 0L
            val extra = LinkedHashMap<String, String>()
            reply.headers.forEach { (k, v) -> if (safeHeader(k, v)) extra[k] = v }
            for (banned in BANNED_REPLY_HEADERS) extra.keys.removeAll { it.equals(banned, true) }

            if (file != null) {
                total = file.length()
                val lastMod = file.lastModified()
                val etag = "W/\"${java.lang.Long.toHexString(total)}-${java.lang.Long.toHexString(lastMod)}\""
                extra["ETag"] = etag
                extra["Accept-Ranges"] = "bytes"
                if (req != null && status == 200) {
                    val inm = req.headers["if-none-match"]
                    if (inm != null && inm.split(',').any { it.trim() == etag || it.trim() == "*" }) {
                        status = 304
                    } else {
                        when (val r = ByteRanges.parse(req.headers["range"], total, req.headers["if-range"], etag)) {
                            is ByteRanges.Result.Partial -> {
                                status = 206; rangeStart = r.start; rangeEnd = r.end
                                extra["Content-Range"] = "bytes ${r.start}-${r.end}/$total"
                            }
                            ByteRanges.Result.Unsatisfiable -> {
                                status = 416; extra["Content-Range"] = "bytes */$total"
                            }
                            ByteRanges.Result.Whole -> {}
                        }
                    }
                }
            }

            val bodyLen: Long = when {
                status == 304 || status == 204 || status in 100..199 -> 0L
                status == 416 -> 0L
                file != null -> if (rangeEnd >= 0) rangeEnd - rangeStart + 1 else total
                else -> reply.body?.size?.toLong() ?: 0L
            }
            val keep = !forceClose && req != null && req.version == "HTTP/1.1" &&
                !(req.headers["connection"]?.contains("close", true) ?: false)

            val sb = StringBuilder()
            sb.append("HTTP/1.1 ").append(status).append(' ').append(reason(status)).append("\r\n")
            var ct = reply.contentType ?: if (file != null) MimeTypes.forName(file.name) else "application/octet-stream"
            // Texto sem charset obriga o navegador a adivinhar a codificação (acentos viram lixo): arquivos de texto saem em UTF-8.
            if (MimeTypes.isText(ct.substringBefore(';').trim()) && !ct.contains("charset", ignoreCase = true)) ct += "; charset=utf-8"
            if (bodyLen > 0 || head || status == 200) sb.append("Content-Type: ").append(ct).append("\r\n")
            if (status != 304 && status != 204) sb.append("Content-Length: ").append(bodyLen).append("\r\n")
            sb.append("Connection: ").append(if (keep) "keep-alive" else "close").append("\r\n")
            sb.append("X-Content-Type-Options: nosniff\r\n")
            extra.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
            sb.append("\r\n")
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))

            if (!head && bodyLen > 0) {
                if (file != null) {
                    file.inputStream().use { fin ->
                        if (rangeStart > 0) fin.skipFully(rangeStart)
                        var left = bodyLen
                        val buf = ByteArray(32 * 1024)
                        while (left > 0) {
                            val n = fin.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                            if (n < 0) throw IOException("arquivo mudou durante o envio")
                            out.write(buf, 0, n)
                            left -= n
                        }
                    }
                } else {
                    out.write(reply.body!!)
                }
            }
            out.flush()
            return keep
        } catch (_: IOException) {
            return false
        }
    }

    private fun InputStream.skipFully(n: Long) {
        var left = n
        while (left > 0) {
            val s = skip(left)
            if (s <= 0) { if (read() < 0) throw IOException("fim do arquivo"); left-- } else left -= s
        }
    }

    // ------------------------------------------------------------------ WebSocket

    private fun isWebSocketUpgrade(r: HttpRequest): Boolean =
        r.method == "GET" && r.version == "HTTP/1.1" &&
            r.headers["upgrade"]?.equals("websocket", true) == true &&
            (r.headers["connection"]?.split(',')?.any { it.trim().equals("upgrade", true) } == true) &&
            r.headers["sec-websocket-version"]?.trim() == "13" &&
            validKey(r.headers["sec-websocket-key"])

    private fun validKey(k: String?): Boolean {
        if (k == null) return false
        return try { Base64.getDecoder().decode(k.trim()).size == 16 } catch (_: IllegalArgumentException) { false }
    }

    private fun upgradeWebSocket(sock: Socket, input: BufferedInputStream, out: BufferedOutputStream, req: HttpRequest) {
        if (wsConns.size >= maxWebSockets) {
            writeReply(out, req, HttpReply.text(503, "WebSockets demais"), forceClose = true)
            return
        }
        if (!handler.acceptWebSocket(req)) {
            writeReply(out, req, HttpReply.text(403, "WebSocket recusado"), forceClose = true)
            return
        }
        val key = req.headers["sec-websocket-key"]!!.trim()
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + WS_GUID).toByteArray(Charsets.ISO_8859_1)))
        out.write(
            ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n")
                .toByteArray(Charsets.ISO_8859_1),
        )
        out.flush()

        val id = "c" + wsCounter.incrementAndGet()
        val conn = WsConnection(id, sock.inetAddress, sock, out)
        wsConns[id] = conn
        sock.soTimeout = 30_000
        try {
            handler.onWsOpen(conn, req)
            wsLoop(conn, sock, input)
        } finally {
            wsConns.remove(id)
            conn.closeWith(1001)
            runCatching { handler.onWsClose(conn) }
        }
    }

    private fun wsLoop(conn: WsConnection, sock: Socket, input: InputStream) {
        var fragOpcode = -1
        val frag = ByteArrayOutputStream()
        var pingPending = false
        while (!conn.closed && server != null) {
            val b0: Int
            try {
                b0 = input.read()
            } catch (_: SocketTimeoutException) {
                if (pingPending) { conn.closeWith(1001, "sem resposta"); return }
                pingPending = true
                conn.sendFrame(0x9, ByteArray(0))
                continue
            }
            if (b0 < 0) return
            pingPending = false
            val fin = b0 and 0x80 != 0
            val opcode = b0 and 0x0F
            if (b0 and 0x70 != 0) { conn.closeWith(1002, "RSV"); return }
            val b1 = input.read()
            if (b1 < 0) return
            if (b1 and 0x80 == 0) { conn.closeWith(1002, "cliente deve mascarar"); return }
            var len = (b1 and 0x7F).toLong()
            if (len == 126L) len = (readByte(input) shl 8 or readByte(input)).toLong()
            else if (len == 127L) {
                len = 0
                repeat(8) { len = (len shl 8) or readByte(input).toLong() }
                if (len < 0) { conn.closeWith(1009, "grande demais"); return }
            }
            val isControl = opcode >= 0x8
            if (isControl && (len > 125 || !fin)) { conn.closeWith(1002, "controle inválido"); return }
            if (len > maxWsMessage || frag.size() + len > maxWsMessage) { conn.closeWith(1009, "grande demais"); return }
            val mask = ByteArray(4).also { m -> repeat(4) { i -> m[i] = readByte(input).toByte() } }
            val payload = readFully(input, len.toInt())
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()

            when (opcode) {
                0x8 -> { // close
                    val code = if (payload.size >= 2) ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF) else 1005
                    conn.closeWith(if (code in 1000..4999 && code != 1005 && code != 1006) code else 1000)
                    return
                }
                0x9 -> conn.sendFrame(0xA, payload)
                0xA -> {}
                0x1, 0x2 -> {
                    if (fragOpcode != -1) { conn.closeWith(1002, "fragmento esperado"); return }
                    if (fin) deliver(conn, opcode, payload) ?: return
                    else { fragOpcode = opcode; frag.reset(); frag.write(payload) }
                }
                0x0 -> {
                    if (fragOpcode == -1) { conn.closeWith(1002, "continuação sem início"); return }
                    frag.write(payload)
                    if (fin) {
                        val data = frag.toByteArray()
                        val op = fragOpcode
                        fragOpcode = -1
                        frag.reset()
                        deliver(conn, op, data) ?: return
                    }
                }
                else -> { conn.closeWith(1002, "opcode inválido"); return }
            }
        }
    }

    private fun readByte(input: InputStream): Int {
        val b = input.read()
        if (b < 0) throw IOException("fim inesperado")
        return b
    }

    /** Entrega uma mensagem completa ao handler. Devolve null se a conexão foi encerrada por erro de protocolo. */
    private fun deliver(conn: WsConnection, opcode: Int, data: ByteArray): Unit? {
        if (opcode == 0x1) {
            val text = try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString()
            } catch (_: CharacterCodingException) {
                conn.closeWith(1007, "UTF-8 inválido")
                return null
            }
            handler.onWsMessage(conn, text, null)
        } else {
            handler.onWsMessage(conn, null, data)
        }
        return Unit
    }

    companion object {
        private const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val MAX_LINE = 8192
        private const val MAX_HEADER_BYTES = 32 * 1024
        private const val MAX_HEADERS = 100
        private const val MAX_KEEPALIVE_REQUESTS = 200
        private const val HEADER_DEADLINE_NS = 20_000_000_000L
        private const val BODY_DEADLINE_NS = 60_000_000_000L
        private val METHOD_RE = Regex("^[A-Z]{1,16}$")
        private val TOKEN_RE = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")
        private val BANNED_REPLY_HEADERS = setOf("content-length", "transfer-encoding", "connection", "upgrade", "keep-alive", "content-type", "x-content-type-options")

        fun safeHeader(name: String, value: String): Boolean =
            TOKEN_RE.matches(name) && value.none { it == '\r' || it == '\n' || it == '\u0000' } && value.length <= 8192

        fun reason(status: Int): String = when (status) {
            100 -> "Continue"; 101 -> "Switching Protocols"
            200 -> "OK"; 201 -> "Created"; 202 -> "Accepted"; 204 -> "No Content"; 206 -> "Partial Content"
            301 -> "Moved Permanently"; 302 -> "Found"; 303 -> "See Other"; 304 -> "Not Modified"; 307 -> "Temporary Redirect"; 308 -> "Permanent Redirect"
            400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"
            408 -> "Request Timeout"; 409 -> "Conflict"; 410 -> "Gone"; 413 -> "Payload Too Large"; 414 -> "URI Too Long"
            416 -> "Range Not Satisfiable"; 418 -> "I'm a teapot"; 422 -> "Unprocessable Entity"; 429 -> "Too Many Requests"
            431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"; 501 -> "Not Implemented"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"
            504 -> "Gateway Timeout"; 505 -> "HTTP Version Not Supported"
            else -> if (status in 200..299) "OK" else if (status in 300..399) "Redirect" else if (status in 400..499) "Client Error" else "Server Error"
        }

        /**
         * Decodifica %XX em UTF-8. A entrada vem do soquete lida como ISO-8859-1 (um char = um byte); bytes crus acima
         * de 0x7F (cliente que não codificou) também viram UTF-8. Lança IllegalArgumentException se malformado.
         * NÃO trata '+' (isso é só de query).
         */
        fun percentDecode(s: String): String {
            if (s.all { it.code < 0x80 && it != '%' }) return s
            val out = ByteArrayOutputStream(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c == '%') {
                    if (i + 2 >= s.length) throw IllegalArgumentException("percent truncado")
                    val hi = Character.digit(s[i + 1], 16)
                    val lo = Character.digit(s[i + 2], 16)
                    if (hi < 0 || lo < 0) throw IllegalArgumentException("percent inválido")
                    out.write(hi * 16 + lo)
                    i += 3
                } else {
                    if (c.code > 0xFF) throw IllegalArgumentException("caractere fora de ISO-8859-1")
                    out.write(c.code)
                    i++
                }
            }
            return try {
                Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(out.toByteArray())).toString()
            } catch (_: CharacterCodingException) {
                throw IllegalArgumentException("UTF-8 inválido")
            }
        }
    }
}

/** Cabeçalho `Range` (RFC 7233), um único intervalo. Vários intervalos são ignorados (resposta inteira, permitido pela RFC). */
object ByteRanges {
    sealed interface Result {
        data object Whole : Result
        data object Unsatisfiable : Result
        data class Partial(val start: Long, val end: Long) : Result
    }

    fun parse(header: String?, size: Long, ifRange: String? = null, etag: String? = null): Result {
        if (header == null) return Result.Whole
        if (ifRange != null && ifRange.trim() != etag) return Result.Whole // validador não bate: resposta inteira
        val h = header.trim()
        if (!h.startsWith("bytes=", ignoreCase = true)) return Result.Whole
        val spec = h.substring(6).trim()
        if (spec.contains(',')) return Result.Whole
        val dash = spec.indexOf('-')
        if (dash < 0) return Result.Whole
        val a = spec.substring(0, dash).trim()
        val b = spec.substring(dash + 1).trim()
        if ((a.isNotEmpty() && !a.all { it.isDigit() }) || (b.isNotEmpty() && !b.all { it.isDigit() }) || a.length > 18 || b.length > 18) return Result.Whole
        if (a.isEmpty() && b.isEmpty()) return Result.Whole
        if (size <= 0) return Result.Unsatisfiable
        return if (a.isEmpty()) {
            val n = b.toLong()
            if (n == 0L) Result.Unsatisfiable else Result.Partial((size - n).coerceAtLeast(0), size - 1)
        } else {
            val start = a.toLong()
            if (start >= size) return Result.Unsatisfiable
            val end = if (b.isEmpty()) size - 1 else minOf(b.toLong(), size - 1)
            if (end < start) Result.Whole else Result.Partial(start, end)
        }
    }
}
