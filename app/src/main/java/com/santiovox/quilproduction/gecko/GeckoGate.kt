package com.santiovox.quilproduction.gecko

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.santiovox.quilproduction.runtime.SecurityHeaders
import com.santiovox.quilproduction.runtime.VirtualHost
import com.santiovox.quilproduction.runtime.WsConnection
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * A única saída do GeckoView. O Gecko não deixa o app responder às requisições (não há shouldInterceptRequest), então ele é configurado com um proxy
 * que é este objeto, só em 127.0.0.1:
 *  - `http://<id>.localhost/…` é respondido aqui, pelo mesmo [com.santiovox.quilproduction.runtime.AppRequestHandler] do WebView. `*.localhost` é contexto
 *    seguro para o Gecko e cada app tem a sua origem, sem porta (a porta muda a cada abertura do Quil; a origem não).
 *  - `ws://<id>.localhost/_quil/ponte` é a ponte.
 *  - qualquer outro endereço só passa com a permissão de internet do app que o pediu. Quem diz qual app foi é a extensão embutida `gecko/porta`, que
 *    assina cada conexão ([may]); a permissão de um nunca serve a outro. Sem app aberto, nada sai, nem do próprio Gecko.
 *
 * Outros apps do aparelho alcançam 127.0.0.1: toda requisição de página traz um cookie que só a página recebeu, e toda saída para fora, a senha do proxy.
 */
internal object GeckoGate {
    const val SUFFIX = ".localhost"
    private const val COOKIE = "__quilPorta"
    const val HEADER = "X-Quil-Porta"
    const val USER = "quil"
    private const val MAX_HEAD = 64 * 1024
    private const val MAX_MESSAGE = 192L * 1024 * 1024

    fun origin(appId: String) = "http://$appId$SUFFIX"

    interface Talk { fun message(text: String?, bytes: ByteArray?); fun closed() }

    /** Uma página aberta no Gecko. */
    class Site(
        val appId: String,
        /** 0 = a janela principal; as outras (flutuantes) se identificam pelo agente. */
        val number: Int,
        val serve: (WebResourceRequest) -> WebResourceResponse?,
        val boot: () -> String,
        /** Página nova: sem `viewport`, vale a largura do aparelho. Um site antigo continua com a largura de computador. */
        val narrow: Boolean,
        val talk: (WsConnection, top: Boolean) -> Talk,
        /** A página pode falar com a internet? Pode perguntar à pessoa (nunca na thread principal). */
        val internet: () -> Boolean,
        /** O mesmo, sem perguntar. */
        val allowed: () -> Boolean = { false },
    )

    /** Senha do proxy e dos cookies, nova a cada processo. */
    val key: String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    private val sites = ConcurrentHashMap<String, Site>()
    private val numbers = AtomicInteger()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "quil-gecko").apply { isDaemon = true } }
    private var server: ServerSocket? = null

    @Synchronized fun port(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 128, InetAddress.getByName("127.0.0.1")); server = s
        pool.execute { while (!s.isClosed) { val c = try { s.accept() } catch (_: IOException) { break }; pool.execute { runCatching { c.use { Wire(it).run() } } } } }
        return s.localPort
    }

    /** O número da próxima janela deste app: 0 se for a única. */
    fun next() = numbers.incrementAndGet()
    fun number(appId: String) = if (sites.containsKey("$appId/0")) numbers.incrementAndGet() else 0
    fun add(s: Site) { sites["${s.appId}/${s.number}"] = s; if (!s.allowed()) cut(USER) }
    fun remove(s: Site) { sites.remove("${s.appId}/${s.number}", s); if (sites.values.none { it.appId == s.appId }) cut(s.appId) }

    private val tunnels = ConcurrentHashMap<Socket, String>()

    /** A permissão caiu ou o app fechou: as conexões externas dele acabam agora, inclusive as que o Gecko guardaria para reaproveitar. As sem assinatura também: podem ser dele. */
    fun cut(appId: String) { val mine = tunnels.filterValues { it == appId || it == USER }.keys; if (mine.isNotEmpty()) pool.execute { mine.forEach { runCatching { it.close() } } } }

    /** O dono da conexão, se puder sair; senão null. [user] é o app que a extensão assinou, ou [USER] quando o pedido não passou por ela. */
    internal fun may(user: String): String? {
        val open = sites.values.toList()
        // sem assinatura (WebRTC, ws:// ou a extensão ainda abrindo): com um app só aberto, é dele; com vários, só se todos puderem
        val who = if (user != USER) user else open.map { it.appId }.distinct().let { it.singleOrNull() ?: return if (it.isNotEmpty() && open.all { s -> s.allowed() }) USER else null }
        val mine = open.filter { it.appId == who }
        return who.takeIf { mine.any { it.allowed() } || mine.firstOrNull()?.internet() == true }
    }
    /** Ainda pode, agora que a conexão já está em [tunnels]? Uma permissão que caiu entre a resposta de [may] e o registro escapava de [cut]. */
    private fun still(owner: String) = sites.values.toList().let { all -> if (owner == USER) all.isNotEmpty() && all.all { it.allowed() } else all.any { it.appId == owner && it.allowed() } }
    val busy get() = sites.isNotEmpty()
    private fun site(appId: String, agent: String?): Site? =
        agent?.substringAfterLast(" QuilJanela/", "")?.toIntOrNull()?.let { sites["$appId/$it"] } ?: sites["$appId/0"] ?: sites.values.firstOrNull { it.appId == appId }

    private class Request(val method: String, val target: String, val headers: Map<String, String>)
    private class PageRequest(private val u: Uri, private val m: String, private val h: Map<String, String>) : WebResourceRequest {
        override fun getUrl() = u
        override fun isForMainFrame() = h["sec-fetch-dest"] == "document"
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = m
        override fun getRequestHeaders() = h
    }

    private class Wire(private val socket: Socket) {
        private val input = BufferedInputStream(socket.getInputStream(), 64 * 1024)
        private val out = BufferedOutputStream(socket.getOutputStream(), 64 * 1024)

        fun run() {
            socket.tcpNoDelay = true
            socket.soTimeout = 120_000 // conexão parada: o Gecko abre outra quando precisar
            input.mark(1); if (input.read() == 5) { socks(); return }; input.reset()
            var inside: String? = null // dentro de um CONNECT para uma página do Quil (é assim que o Gecko abre o WebSocket)
            while (true) {
                val r = read() ?: return
                if (r.method == "CONNECT") {
                    val host = r.target.substringBeforeLast(':').lowercase(); val port = r.target.substringAfterLast(':').toIntOrNull() ?: return
                    if (host.endsWith(SUFFIX)) { if (port != 80) { text(502, "Bad Gateway", "Quil: sem https nas páginas do app"); return }; ok(); inside = host; continue }
                    tunnel(r, host, port); return
                }
                val url = if (r.target.startsWith("/")) Uri.parse("http://" + (inside ?: r.headers["host"].orEmpty()) + r.target) else Uri.parse(r.target)
                val host = url.host.orEmpty().lowercase()
                if (!host.endsWith(SUFFIX) && inside == null && url.port in setOf(-1, 80) && (r.method == "GET" || r.method == "HEAD")) {
                    // site antigo com `http://` no código: vai pelo endereço seguro do mesmo servidor, e é lá que a permissão é conferida
                    send(307, "Temporary Redirect", mapOf("Location" to "https://$host" + r.target.substringAfter("://").let { t -> t.indexOf('/').let { i -> if (i < 0) "/" else t.substring(i) } }, "Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store"), "text/plain", ByteArrayInputStream(ByteArray(0)) to 0L, false); continue
                }
                if (!host.endsWith(SUFFIX) || (inside != null && inside != host)) { text(403, "Forbidden", "Quil: http puro só pela rede nativa (Quil.http.fetch)"); return }
                if (!page(r, url, host.removeSuffix(SUFFIX))) return
            }
        }

        private fun ok() { out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray()); out.flush() }

        private fun read(): Request? {
            val head = ByteArrayOutputStream(1024); var last = 0
            while (true) {
                val b = try { input.read() } catch (_: java.net.SocketTimeoutException) { return null }
                if (b < 0) return null
                head.write(b); last = (last shl 8) or b
                if (last == 0x0D0A0D0A) break
                if (head.size() > MAX_HEAD) { text(431, "Request Header Fields Too Large", ""); return null }
            }
            val lines = head.toString("ISO-8859-1").trimEnd().split("\r\n"); val first = lines[0].split(' ')
            if (first.size != 3) return null
            val h = HashMap<String, String>()
            for (l in lines.drop(1)) { val i = l.indexOf(':'); if (i > 0) { val k = l.substring(0, i).trim().lowercase(); val v = l.substring(i + 1).trim(); h[k] = h[k]?.let { "$it; $v" } ?: v } }
            // o corpo de um POST ao próprio app não interessa a ninguém, mas precisa sair do caminho da próxima requisição
            var n = h["content-length"]?.toLongOrNull() ?: 0L
            while (n > 0) { val s = input.skip(n); if (s <= 0) { if (input.read() < 0) return null; n-- } else n -= s }
            return Request(first[0].uppercase(), first[1], h)
        }

        /** false = fechar a conexão. */
        private fun page(r: Request, url: Uri, appId: String): Boolean {
            val site = site(appId, r.headers["user-agent"])
            val first = same(r.headers[HEADER.lowercase()])
            if (site == null || !(first || r.headers["cookie"].orEmpty().split(';').any { it.trim().let { c -> c.startsWith("$COOKIE=") && same(c.substringAfter('=')) } })) { text(403, "Forbidden", "Quil"); return false }
            val path = url.path.orEmpty()
            if (r.headers["upgrade"].equals("websocket", ignoreCase = true)) {
                if (path == "/_quil/ponte" && r.headers["origin"] == origin(appId)) bridge(site, r, url.query == "t") else text(403, "Forbidden", "Quil")
                return false
            }
            if (path == "/_quil/gecko.js") { send(200, "OK", mapOf("Cache-Control" to "no-store") + SecurityHeaders.CLOSED, "text/javascript; charset=utf-8", site.boot().toByteArray().let { ByteArrayInputStream(it) to it.size.toLong() }, r.method == "HEAD"); return true }
            // a página pede o que quer no Gecko; quem responde é o mesmo código do WebView, com o endereço de lá
            val asked = Uri.Builder().scheme("https").authority(VirtualHost.host(appId)).encodedPath(url.encodedPath?.ifEmpty { "/" } ?: "/").encodedQuery(url.encodedQuery).build()
            val a = site.serve(PageRequest(asked, r.method, r.headers))
            if (a == null) { text(502, "Bad Gateway", "Quil"); return false }
            val h = LinkedHashMap(a.responseHeaders.orEmpty())
            if (first) h["Set-Cookie"] = "$COOKIE=$key; Path=/; HttpOnly; SameSite=Strict"
            // os motores embutidos dizem "para sempre": no WebView isso não chega ao disco, no Gecko chegaria e uma atualização do Quil não seria vista
            if (h["Cache-Control"]?.contains("immutable") == true) h["Cache-Control"] = "no-cache"
            h["Content-Security-Policy"]?.let { h["Content-Security-Policy"] = it.replace("connect-src 'self'", "connect-src 'self' ws://$appId$SUFFIX").let { p -> if ("upgrade-insecure-requests" in p) p.replace("; upgrade-insecure-requests", "").replace("upgrade-insecure-requests", "").replace(" https:", " https: http:") else p } }
            val type = a.mimeType + (a.encoding?.let { "; charset=$it" } ?: "")
            var body = a.data ?: ByteArrayInputStream(ByteArray(0))
            body.use { source ->
                var size = when (source) { is FileInputStream -> source.channel.size(); is ByteArrayInputStream -> source.available().toLong(); else -> -1L }
                Regex("bytes (\\d+)-(\\d+)/\\d+").matchEntire(h["Content-Range"].orEmpty())?.let { m ->
                    // o fluxo vem do começo do arquivo (o WebView é quem pula); aqui quem pula é o Quil
                    var skip = m.groupValues[1].toLong(); size = m.groupValues[2].toLong() - skip + 1
                    if (r.method != "HEAD") while (skip > 0) { val n = source.skip(skip); if (n <= 0) throw EOFException(); skip -= n }
                }
                if (a.statusCode == 200 && a.mimeType == "text/html") { body = inject(source, site.narrow); size = -1 }
                send(a.statusCode, a.reasonPhrase ?: "OK", h, type, body to size, r.method == "HEAD")
            }
            return true
        }

        private fun same(v: String?) = v != null && MessageDigest.isEqual(v.toByteArray(), key.toByteArray())

        private fun text(code: Int, reason: String, body: String) = body.toByteArray().let { send(code, reason, mapOf("Cache-Control" to "no-store") + SecurityHeaders.CLOSED, "text/plain; charset=utf-8", ByteArrayInputStream(it) to it.size.toLong(), false, close = true) }

        private fun send(code: Int, reason: String, headers: Map<String, String>, type: String, body: Pair<InputStream, Long>, headOnly: Boolean, close: Boolean = false) {
            val (data, size) = body; val b = StringBuilder("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\n")
            for ((k, v) in headers) if (v.isNotBlank() && !k.equals("Content-Type", true) && !k.equals("Content-Length", true)) b.append(k).append(": ").append(v.replace('\r', ' ').replace('\n', ' ')).append("\r\n")
            b.append(if (size >= 0) "Content-Length: $size\r\n" else "Transfer-Encoding: chunked\r\n").append(if (close) "Connection: close\r\n\r\n" else "\r\n")
            out.write(b.toString().toByteArray(Charsets.ISO_8859_1))
            if (!headOnly) {
                val buf = ByteArray(64 * 1024); var left = size
                while (left != 0L) {
                    val n = data.read(buf, 0, if (left < 0) buf.size else minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) { if (left > 0) throw EOFException(); break } // o tamanho prometido não veio: a conexão cai e a página vê a falha
                    if (left < 0) { out.write((Integer.toHexString(n) + "\r\n").toByteArray()); out.write(buf, 0, n); out.write(CRLF) } else { out.write(buf, 0, n); left -= n }
                }
                if (size < 0) out.write("0\r\n\r\n".toByteArray())
            }
            out.flush()
        }

        // ---------------------------------------------------------------- para fora

        private fun byte(): Int = input.read().also { if (it < 0) throw EOFException() }
        private fun bytes(n: Int) = ByteArray(n) { byte().toByte() }
        private fun say(vararg b: Int) { out.write(ByteArray(b.size) { b[it].toByte() }); out.flush() }

        /**
         * SOCKS5 (RFC 1928 e 1929), a saída de cada app: a extensão põe o id do app no usuário e a chave do processo na senha. O cabeçalho de autorização do
         * proxy comum não servia: com proxy sem TLS o GeckoView o descarta sem avisar e manda a senha geral, igual para todos.
         */
        private fun socks() {
            val ways = bytes(byte()); if (2 !in ways.map { it.toInt() }) { say(5, 0xFF); return }
            say(5, 2); if (byte() != 1) return
            val user = String(bytes(byte()), Charsets.UTF_8); val pass = String(bytes(byte()), Charsets.UTF_8)
            if (!same(pass)) { say(1, 1); return }
            say(1, 0); if (byte() != 5) return
            val command = byte(); byte()
            val host = when (byte()) { 1 -> java.net.InetAddress.getByAddress(bytes(4)).hostAddress.orEmpty(); 3 -> String(bytes(byte()), Charsets.ISO_8859_1).lowercase(); 4 -> java.net.InetAddress.getByAddress(bytes(16)).hostAddress.orEmpty(); else -> return }
            val port = (byte() shl 8) or byte()
            fun end(code: Int) = say(5, code, 0, 1, 0, 0, 0, 0, 0, 0)
            val who = if (command != 1 || user == USER || host.endsWith(VirtualHost.SUFFIX) || host.endsWith(SUFFIX)) null else may(user)
            if (who == null) { end(2); return }
            tunnels[socket] = who
            try { if (still(who)) through(host, port, { end(0) }, { end(4) }) else end(2) } finally { tunnels.remove(socket) }
        }

        private fun tunnel(r: Request, host: String, port: Int) {
            val given = r.headers["proxy-authorization"]?.removePrefix("Basic ")?.let { runCatching { String(Base64.getDecoder().decode(it)) }.getOrNull() }
            if (!same(given?.substringAfter(':'))) { send(407, "Proxy Authentication Required", mapOf("Proxy-Authenticate" to "Basic realm=\"Quil\""), "text/plain", ByteArrayInputStream(ByteArray(0)) to 0L, false, close = true); return }
            tunnels[socket] = USER // o Gecko pode reaproveitar esta conexão para outro app: ela não é de ninguém
            try {
                if (host.endsWith(VirtualHost.SUFFIX) || may(given.orEmpty().substringBefore(':')) == null || !still(USER)) { text(403, "Forbidden", "Quil: este app não tem a permissão de internet"); return }
                through(host, port, ::ok) { text(502, "Bad Gateway", "Quil: ${it.message}") }
            } finally { tunnels.remove(socket) }
        }

        private fun through(host: String, port: Int, ok: () -> Unit, bad: (IOException) -> Unit) {
            Socket().use { far ->
                try { far.connect(InetSocketAddress(host.trim('[', ']'), port), 20_000) } catch (e: IOException) { bad(e); return }
                ok(); socket.soTimeout = 0; far.tcpNoDelay = true
                val back = pool.submit { runCatching { pump(far.getInputStream(), socket.getOutputStream()) }; runCatching { socket.shutdownOutput() } }
                runCatching { pump(input, far.getOutputStream()) }; runCatching { far.shutdownOutput() }
                runCatching { back.get() }
            }
        }

        private fun pump(from: InputStream, to: OutputStream) { val b = ByteArray(32 * 1024); while (true) { val n = from.read(b); if (n < 0) return; to.write(b, 0, n); to.flush() } }

        // ---------------------------------------------------------------- a ponte

        private fun bridge(site: Site, r: Request, top: Boolean) {
            val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((r.headers["sec-websocket-key"].orEmpty() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
            out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray()); out.flush()
            socket.soTimeout = 0
            val conn = WsConnection("g", socket.inetAddress, socket, out); val talk = site.talk(conn, top)
            try {
                val whole = ByteArrayOutputStream(); var kind = 0
                while (!conn.closed) {
                    val a = input.read(); if (a < 0) return; val b = need(); val op = a and 0xF; var n = (b and 0x7F).toLong()
                    if (b and 0x80 == 0) return
                    if (n == 126L) n = ((need() shl 8) or need()).toLong() else if (n == 127L) { n = 0; repeat(8) { n = (n shl 8) or need().toLong() } }
                    if (n < 0 || whole.size() + n > MAX_MESSAGE) { conn.closeWith(1009, "grande demais"); return }
                    val mask = IntArray(4) { need() }; val data = ByteArray(n.toInt()); var at = 0
                    while (at < data.size) { val k = input.read(data, at, data.size - at); if (k < 0) return; at += k }
                    for (i in data.indices) data[i] = (data[i].toInt() xor mask[i and 3]).toByte()
                    when (op) { 8 -> return; 9 -> { conn.sendFrame(0xA, data); continue }; 10 -> continue; 0 -> Unit; else -> { kind = op; whole.reset() } }
                    val message = if (a and 0x80 != 0 && op != 0) data else { whole.write(data); if (a and 0x80 == 0) continue; whole.toByteArray().also { whole.reset() } }
                    if (kind == 1) talk.message(String(message, Charsets.UTF_8), null) else talk.message(null, message)
                }
            } finally { runCatching { conn.close() }; talk.closed() }
        }

        private fun need(): Int = input.read().also { if (it < 0) throw EOFException() }
    }

    private val CRLF = "\r\n".toByteArray()
    private const val TAG = "<script src=\"/_quil/gecko.js\"></script>"
    /** O Gecko dá 980 px a uma página sem `viewport`; o WebView do Quil dá a largura do aparelho. Se a página trouxer a dela, a dela vale (a última ganha) e esta sai. */
    private const val NARROW = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\" data-quil=\"\"/>"

    /** Põe o SDK antes de tudo o que a página tem, sem mexer em mais nada. */
    internal fun inject(source: InputStream, narrow: Boolean = false): InputStream {
        val start = ByteArray(64 * 1024); var n = 0
        while (n < start.size) { val k = source.read(start, n, start.size - n); if (k < 0) break; n += k }
        val wide = if (n >= 2) when { start[0] == 0xFF.toByte() && start[1] == 0xFE.toByte() -> Charsets.UTF_16LE; start[0] == 0xFE.toByte() && start[1] == 0xFF.toByte() -> Charsets.UTF_16BE; else -> null } else null
        val at = if (wide != null) 2 + 2 * slot(String(start, 2, (n - 2) and 1.inv(), wide)) else slot(String(start, 0, n, Charsets.ISO_8859_1))
        val parts = listOf(ByteArrayInputStream(start, 0, at), ByteArrayInputStream(((if (narrow) NARROW else "") + TAG).toByteArray(wide ?: Charsets.ISO_8859_1)), ByteArrayInputStream(start, at, n - at), source)
        return java.io.SequenceInputStream(java.util.Collections.enumeration(parts))
    }

    /** Depois do doctype, dos comentários, de `<html …>` e de `<head …>`; antes de qualquer outra coisa. */
    internal fun slot(s: String): Int {
        var i = if (s.startsWith("\u00EF\u00BB\u00BF")) 3 else 0; var good = i
        while (true) {
            while (i < s.length && s[i].isWhitespace()) i++
            if (s.startsWith("<!--", i)) { val e = s.indexOf("-->", i + 4); if (e < 0) return good; i = e + 3; continue }
            val tag = listOf("<!doctype", "<?xml", "<html", "<head").firstOrNull { s.startsWith(it, i, ignoreCase = true) && s.getOrNull(i + it.length)?.isLetterOrDigit() != true } ?: return good
            var quote = 0.toChar(); var e = i + tag.length
            while (e < s.length) { val c = s[e]; if (quote != 0.toChar()) { if (c == quote) quote = 0.toChar() } else if (c == '"' || c == '\'') quote = c else if (c == '>') break; e++ }
            if (e >= s.length) return good
            i = e + 1; good = i
            if (tag == "<head") return good
        }
    }
}
