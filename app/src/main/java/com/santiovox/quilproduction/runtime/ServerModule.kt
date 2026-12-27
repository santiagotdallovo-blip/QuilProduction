package com.santiovox.quilproduction.runtime

import android.util.Base64
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.security.MessageDigest
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Um servidor HTTP/WebSocket rodando NO celular, a serviço de UM app. Combina três modos:
 *  - arquivos estáticos de uma pasta do armazenamento privado do app (`root`), com Range, ETag e fallback de SPA;
 *  - rotas dinâmicas: cada pedido vira o evento `server.request` e o JavaScript responde com `server.respond`;
 *  - WebSocket: eventos `server.ws.*`.
 * Por padrão só aceita conexões da rede local (e do próprio aparelho); `token` exige senha; CORS é opt-in.
 */
class ServerStream(
    private val sid: String,
    private val hub: StreamHub,
    private val gate: PermissionGate,
    private val lanOnly: Boolean,
    private val root: File?,
    private val spa: Boolean,
    private val dynamic: Boolean,
    private val cors: String?,
    private val token: String?,
    private val allowOrigins: Set<String>,
    private val websocket: Boolean,
    private val scheme: String = "http",
    private val release: () -> Unit,
) : ServerHandler, Closeable, LocalPortOwner {
    /** Nome fixo na rede local (`loja.local`), se o app pediu `hostname`. */
    @Volatile var localName: LocalName? = null
    var fingerprint: String? = null
    private var network: Closeable? = null

    /** Endereços que valem AGORA: o nome fixo primeiro, depois os IPs da rede local e, por fim, o próprio aparelho. */
    fun urls(): JSONArray {
        val port = localPort
        return JSONArray().apply {
            if (NetModule.lanIpv4().isNotEmpty()) localName?.let { put("$scheme://${it.host}:$port") }
            NetModule.lanIpv4().forEach { put("$scheme://${it.hostAddress}:$port") }
            put("$scheme://127.0.0.1:$port")
        }
    }

    /** Trocar de Wi-Fi muda o IP: refaz o nome `.local` e avisa o app com os endereços novos. */
    fun watchNetwork(context: android.content.Context) {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return
        var last = urls().toString()
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: android.net.Network, link: android.net.LinkProperties) = changed()
            override fun onLost(network: android.net.Network) = changed()
            private fun changed() {
                val now = urls()
                if (now.toString() == last) return
                last = now.toString()
                localName?.refresh()
                hub.emit(sid, "server.network", JSONObject().put("urls", now))
            }
        }
        // todas as redes, não só a padrão: o hotspot e o Wi-Fi sem internet também servem para a rede local
        runCatching { cm.registerNetworkCallback(android.net.NetworkRequest.Builder().removeCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb); network = Closeable { cm.unregisterNetworkCallback(cb) } }
    }

    private val checkSecret = hub.newId("chk")

    /** Pede a si mesmo por cada endereço e confere se quem respondeu é ESTE servidor. Roda em IO. */
    fun check(): JSONArray {
        val out = JSONArray()
        val list = urls()
        for (i in 0 until list.length()) {
            val url = list.getString(i)
            val t0 = System.nanoTime()
            val r = JSONObject().put("url", url)
            try {
                val c = java.net.URL(url + CHECK_PATH).openConnection(java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
                // o certificado é do próprio app (autoassinado) e fixado pela impressão digital: o nome não acrescenta nada
                (c as? javax.net.ssl.HttpsURLConnection)?.let { h -> h.sslSocketFactory = Tls.pinnedFactory(fingerprint.orEmpty()); h.hostnameVerifier = javax.net.ssl.HostnameVerifier { _, _ -> true } }
                c.connectTimeout = 3000; c.readTimeout = 3000
                c.setRequestProperty("x-quil-check", checkSecret)
                val ok = c.responseCode == 200 && c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) } == sid
                r.put("ok", ok)
                if (!ok) r.put("error", "quem respondeu não é este servidor")
            } catch (e: java.net.UnknownHostException) {
                r.put("ok", false).put("error", "este Android não resolve nomes .local; outros aparelhos podem resolver")
            } catch (e: Exception) {
                r.put("ok", false).put("error", e.message?.take(200) ?: e.javaClass.simpleName)
            }
            out.put(r.put("ms", (System.nanoTime() - t0) / 1_000_000))
        }
        return out
    }

    override val localPort: Int get() = if (::server.isInitialized) server.localPort else -1

    /** Últimos pedidos atendidos (para `server.info`): método, caminho, status, origem e hora. Sem cabeçalhos nem corpo. */
    private val accessLog = ArrayDeque<JSONObject>()

    @Synchronized
    private fun logAccess(req: HttpRequest, status: Int) {
        if (accessLog.size >= MAX_LOG) accessLog.removeFirst()
        accessLog.addLast(
            JSONObject().put("t", System.currentTimeMillis()).put("method", req.method).put("path", req.path.take(200))
                .put("status", status).put("remote", req.remote.hostAddress ?: ""),
        )
    }

    @Synchronized
    fun recentRequests(): JSONArray = JSONArray().also { a -> accessLog.forEach { a.put(it) } }

    lateinit var server: MiniServer
    private val pending = ConcurrentHashMap<String, CompletableFuture<HttpReply>>()

    override fun acceptConnection(remote: InetAddress): Boolean = NetAccess.remoteAllowed(remote, lanOnly, gate)

    private enum class TokenVia { NONE, HEADER, QUERY, COOKIE }

    private fun tokenVia(req: HttpRequest): TokenVia {
        val t = token ?: return TokenVia.HEADER
        fun eq(a: String?) = a != null && MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), t.toByteArray(Charsets.UTF_8))
        val auth = req.headers["authorization"]
        if (auth != null && auth.startsWith("Bearer ", true) && eq(auth.substring(7).trim())) return TokenVia.HEADER
        if (eq(req.headers["x-quil-token"])) return TokenVia.HEADER
        if (eq(queryParam(req.query, "token"))) return TokenVia.QUERY
        val cookie = req.headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("quil_token=") }?.substringAfter('=')
        if (eq(cookie)) return TokenVia.COOKIE
        return TokenVia.NONE
    }

    override fun handle(req: HttpRequest): HttpReply = answer(req).also { logAccess(req, it.status) }

    private fun answer(req: HttpRequest): HttpReply {
        if (req.path == CHECK_PATH && req.headers["x-quil-check"] == checkSecret) return HttpReply.text(200, sid)
        val via = tokenVia(req)
        if (via == TokenVia.NONE) {
            return withCors(req, HttpReply(401, mapOf("WWW-Authenticate" to "Bearer"), "Não autorizado".toByteArray(), contentType = "text/plain; charset=utf-8"))
        }
        if (req.method == "OPTIONS" && cors != null && req.headers.containsKey("origin")) {
            return withCors(
                req,
                HttpReply(
                    204,
                    mapOf(
                        "Access-Control-Allow-Methods" to "GET, POST, PUT, PATCH, DELETE, OPTIONS",
                        "Access-Control-Allow-Headers" to (req.headers["access-control-request-headers"]?.takeIf { MiniServer.safeHeader("x", it) } ?: "content-type, authorization"),
                        "Access-Control-Max-Age" to "600",
                    ),
                ),
            )
        }
        var reply = route(req)
        if (via == TokenVia.QUERY) {
            reply = HttpReply(reply.status, reply.headers + ("Set-Cookie" to "quil_token=$token; Path=/; HttpOnly; SameSite=Strict"), reply.body, reply.file, reply.contentType)
        }
        return withCors(req, reply)
    }

    private fun withCors(req: HttpRequest, r: HttpReply): HttpReply {
        val c = cors ?: return r
        val origin = req.headers["origin"] ?: return r
        val allow = if (c == "*") "*" else if (origin == c) origin else return r
        return HttpReply(r.status, r.headers + mapOf("Access-Control-Allow-Origin" to allow, "Vary" to "Origin"), r.body, r.file, r.contentType)
    }

    private fun route(req: HttpRequest): HttpReply {
        if (root != null && (req.method == "GET" || req.method == "HEAD")) {
            StaticFiles.find(root, req.path, spa)?.let { return HttpReply(200, file = it) }
        }
        if (!dynamic) return HttpReply.text(if (req.method == "GET" || req.method == "HEAD") 404 else 405, if (req.method == "GET" || req.method == "HEAD") "Não encontrado" else "Método não permitido")
        if (pending.size >= MAX_PENDING) return HttpReply.text(503, "Servidor ocupado")

        val rid = hub.newId("r")
        val future = CompletableFuture<HttpReply>()
        pending[rid] = future
        try {
            val headers = JSONObject()
            req.headers.forEach { (k, v) -> if (k != "cookie" && k != "authorization") headers.put(k, v.take(2000)) }
            hub.emit(
                sid, "server.request",
                JSONObject().put("rid", rid).put("method", req.method).put("path", req.path).put("query", req.query)
                    .put("headers", headers).put("remote", req.remote.hostAddress ?: "")
                    .apply { if (req.body.isNotEmpty()) put("b64", Base64.encodeToString(req.body, Base64.NO_WRAP)) },
            )
            return try {
                future.get(REQUEST_TIMEOUT_S, TimeUnit.SECONDS)
            } catch (_: TimeoutException) {
                HttpReply.text(504, "O app não respondeu a tempo")
            }
        } finally {
            pending.remove(rid)
        }
    }

    fun respond(rid: String, reply: HttpReply): Boolean = pending[rid]?.complete(reply) ?: false

    // ------------------------------------------------------------------ WebSocket

    override fun acceptWebSocket(req: HttpRequest): Boolean {
        if (!websocket || !dynamic) return false
        if (tokenVia(req) == TokenVia.NONE) return false
        // Anti "cross-site WebSocket hijacking": uma página qualquer na internet não pode abrir este socket pelo navegador do usuário.
        val origin = req.headers["origin"] ?: return true // clientes que não são navegador não mandam Origin
        if ("*" in allowOrigins || origin in allowOrigins) return true
        val originHost = origin.substringAfter("://", "").substringBefore('/')
        return originHost.isNotEmpty() && originHost.equals(req.headers["host"], ignoreCase = true)
    }

    override fun onWsOpen(conn: WsConnection, req: HttpRequest) {
        val headers = JSONObject()
        req.headers.forEach { (k, v) -> if (k != "cookie" && k != "authorization" && !k.startsWith("sec-websocket")) headers.put(k, v.take(2000)) }
        hub.emit(
            sid, "server.ws.open",
            JSONObject().put("cid", conn.id).put("path", req.path).put("query", req.query).put("headers", headers).put("remote", conn.remote.hostAddress ?: ""),
        )
    }

    override fun onWsMessage(conn: WsConnection, text: String?, bytes: ByteArray?) {
        val d = JSONObject().put("cid", conn.id)
        if (text != null) d.put("text", text) else d.put("b64", Base64.encodeToString(bytes, Base64.NO_WRAP))
        hub.emit(sid, "server.ws.message", d)
    }

    override fun onWsClose(conn: WsConnection) {
        hub.emit(sid, "server.ws.close", JSONObject().put("cid", conn.id))
    }

    override fun close() {
        runCatching { network?.close() }
        runCatching { localName?.close() }
        runCatching { server.close() }
        pending.values.forEach { it.complete(HttpReply.text(503, "Servidor encerrado")) }
        pending.clear()
        release()
    }

    companion object {
        private const val MAX_PENDING = 64
        private const val MAX_LOG = 200
        private const val REQUEST_TIMEOUT_S = 30L
        const val CHECK_PATH = "/.well-known/quil-check"

        fun queryParam(query: String, name: String): String? {
            for (pair in query.split('&')) {
                val k = pair.substringBefore('=')
                if (k == name) {
                    return try { MiniServer.percentDecode(pair.substringAfter('=', "").replace('+', ' ')) } catch (_: IllegalArgumentException) { null }
                }
            }
            return null
        }
    }
}

/** A última porta de cada servidor do app (por `name`): o endereço que a pessoa salvou no computador continua valendo amanhã. */
object ServerPorts {
    private fun prefs(c: android.content.Context) = c.getSharedPreferences("quil-servidores", android.content.Context.MODE_PRIVATE)
    fun last(c: android.content.Context, appId: String, name: String): Int = prefs(c).getInt("$appId|$name", 0)
    fun remember(c: android.content.Context, appId: String, name: String, port: Int) = prefs(c).edit().putInt("$appId|$name", port).apply()
    fun forget(c: android.content.Context, appId: String) = prefs(c).run { edit().apply { all.keys.filter { it.startsWith("$appId|") }.forEach { remove(it) } }.apply() }
}

object ServerModule {
    fun register(m: MutableMap<String, BridgeMethod>) {
        m["server.start"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            val port = p.optInt("port", 0)
            if (port != 0 && port !in 1024..65535) throw BridgeException("bad_port", "Use uma porta entre 1024 e 65535 (ou 0 para o Quil escolher)")
            val name = p.optString("name", "").ifEmpty { "padrao" }.take(60)
            val hostname = p.optString("hostname", "").trim().lowercase().removeSuffix(".local").takeIf { it.isNotEmpty() }
            if (hostname != null && !Mdns.validLabel(hostname)) throw BridgeException("bad_args", "hostname: letras sem acento, números e hífen (ex.: 'loja' vira http://loja.local)")
            val lanOnly = p.optBoolean("lanOnly", true)
            if (!lanOnly) NetAccess.confirmPublic(ctx, if (port == 0) "um servidor" else "o servidor da porta $port")
            val root = p.optString("root", "").takeIf { it.isNotEmpty() }?.let { rel ->
                // "@app" ou "@app/sub" = os arquivos do próprio app (www/ do pacote, ou uma subpasta), somente leitura.
                // Qualquer outro valor = uma pasta da área privada (Quil.fs).
                val fromApp = rel == "@app" || rel.startsWith("@app/")
                val base = (if (fromApp) ctx.services.repo.wwwDir(ctx.app.id) else ctx.services.repo.dataDir(ctx.app.id).also { it.mkdirs() }).canonicalFile
                val segs = (if (fromApp) rel.removePrefix("@app") else rel).split('/').filter { it.isNotEmpty() }
                if (segs.any { it == ".." || it == "." || it.contains('\\') || it.contains('\u0000') }) throw BridgeException("bad_path", "Caminho de root inválido")
                File(base, segs.joinToString("/")).canonicalFile.also {
                    if (it.path != base.path && !it.path.startsWith(base.path + File.separator)) throw BridgeException("bad_path", "root fora da pasta do app")
                    if (fromApp) { if (!it.isDirectory) throw BridgeException("not_found", "Pasta do pacote não encontrada: $rel") } else it.mkdirs()
                }
            }
            val dynamic = p.optBoolean("dynamic", root == null)
            if (root == null && !dynamic) throw BridgeException("bad_args", "Sem root e sem dynamic o servidor não teria o que servir")
            val cors: String? = when (val c = p.opt("cors")) {
                true -> "*"
                is String -> c.takeIf { it.isNotEmpty() }
                else -> null
            }
            val token = p.optString("token", "").takeIf { it.isNotEmpty() }
            if (token != null && (token.length < 8 || token.length > 200 || token.any { it.code < 33 || it.code > 126 || it == ';' || it == ',' })) {
                throw BridgeException("bad_token", "token: 8 a 200 caracteres visíveis, sem ; ou ,")
            }
            val allowOrigins = p.optJSONArray("allowOrigins")?.let { a -> (0 until minOf(a.length(), 20)).map { a.optString(it) } }?.toSet().orEmpty()
            val maxBody = p.optInt("maxBody", 2 * 1024 * 1024).coerceIn(1024, 16 * 1024 * 1024)

            val tls = p.optBoolean("tls", false)
            val certificate = if (tls) withContext(Dispatchers.IO) { AppKeys.tlsCertificate(ctx.app.id, ctx.app.name) } else null
            val factory = certificate?.let { Tls.serverFactory(it.first) } ?: javax.net.ServerSocketFactory.getDefault()

            val sid = ctx.streams.newId("srv")
            val keeperKey = "${ctx.app.id}:srv:$sid"
            val stream = ServerStream(
                sid, ctx.streams, ctx.gate, lanOnly, root, p.optBoolean("spa", false), dynamic, cors, token, allowOrigins,
                p.optBoolean("websocket", true), if (tls) "https" else "http",
            ) { ctx.services.keeper.release(keeperKey) }
            stream.fingerprint = certificate?.let { AppKeys.fingerprint(it.second) }
            // sem porta pedida, tenta a mesma da última vez: o endereço continua valendo
            val remembered = if (port == 0) ServerPorts.last(ctx.services.context, ctx.app.id, name) else 0
            val actual = withContext(Dispatchers.IO) {
                fun open(at: Int): Int { val s = MiniServer(at, stream, maxBody = maxBody, socketFactory = factory); stream.server = s; return s.start() }
                try {
                    if (remembered != 0) try { open(remembered) } catch (_: java.io.IOException) { open(0) } else open(port)
                } catch (e: java.io.IOException) {
                    throw BridgeException("port_in_use", "Não foi possível abrir a porta $port: ${e.message?.take(100)}")
                }
            }
            ServerPorts.remember(ctx.services.context, ctx.app.id, name, actual)
            if (hostname != null) withContext(Dispatchers.IO) {
                // sem multicast (algumas redes e VPNs) o servidor continua valendo pelos endereços com IP
                stream.localName = runCatching { LocalName.open(ctx.services.context, hostname) }.getOrNull()
            }
            stream.watchNetwork(ctx.services.context)
            ctx.services.keeper.acquire(keeperKey, "Servidor :$actual")
            try {
                ctx.streams.register(sid, stream, QuilPermission.NETWORK_SERVER)
            } catch (e: IllegalStateException) {
                stream.close()
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            val scheme = if (tls) "https" else "http"
            ctx.audit("server", "$scheme :$actual lanOnly=$lanOnly token=${token != null}")
            JSONObject().put("sid", sid).put("port", actual).put("urls", stream.urls()).put("hostname", stream.localName?.host ?: JSONObject.NULL).put("lanOnly", lanOnly).put("tokenRequired", token != null)
                .put("tls", tls).apply { certificate?.let { put("fingerprint", AppKeys.fingerprint(it.second)) } }
        }

        m["server.respond"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            var status = p.optInt("status", 200)
            if (status !in 200..599) status = 200
            var contentType: String? = null
            val headers = LinkedHashMap<String, String>()
            p.optJSONObject("headers")?.let { h ->
                h.keys().forEach { k ->
                    val v = h.opt(k) as? String ?: return@forEach
                    if (k.equals("content-type", true)) { if (MiniServer.safeHeader("content-type", v)) contentType = v } else headers[k] = v
                }
            }
            val reply = when {
                p.has("file") -> {
                    val base = ctx.services.repo.dataDir(ctx.app.id).also { it.mkdirs() }
                    val f = PathResolver.resolve(base, p.optString("file", "")) ?: throw BridgeException("not_found", "Arquivo não encontrado na pasta privada do app")
                    HttpReply(status, headers, file = f, contentType = contentType)
                }
                p.has("b64") -> HttpReply(status, headers, Base64.decode(p.optString("b64", ""), Base64.DEFAULT), contentType = contentType ?: "application/octet-stream")
                else -> HttpReply(status, headers, p.optString("text", "").toByteArray(Charsets.UTF_8), contentType = contentType ?: "text/plain; charset=utf-8")
            }
            if (!s.respond(p.optString("rid", ""), reply)) throw BridgeException("request_expired", "Pedido já respondido ou expirado")
            JSONObject()
        }

        m["server.ws.send"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            val c = s.server.webSocket(p.optString("cid", "")) ?: throw BridgeException("bad_handle", "Cliente WebSocket não está conectado")
            // Escrever no soquete na thread principal lança NetworkOnMainThreadException: sempre em IO.
            val ok = withContext(Dispatchers.IO) {
                if (p.has("b64")) c.sendBinary(Base64.decode(p.optString("b64"), Base64.DEFAULT)) else c.sendText(p.optString("text", ""))
            }
            JSONObject().put("sent", ok)
        }

        m["server.ws.broadcast"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            val except = p.optString("except", "")
            val bin = if (p.has("b64")) Base64.decode(p.optString("b64"), Base64.DEFAULT) else null
            val text = p.optString("text", "")
            val n = withContext(Dispatchers.IO) {
                var sent = 0
                for (c in s.server.allWebSockets()) {
                    if (c.id == except) continue
                    if (if (bin != null) c.sendBinary(bin) else c.sendText(text)) sent++
                }
                sent
            }
            JSONObject().put("sent", n)
        }

        m["server.ws.close"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            val c = s.server.webSocket(p.optString("cid", ""))
            val code = p.optInt("code", 1000).takeIf { it in 1000..4999 } ?: 1000
            withContext(Dispatchers.IO) { c?.closeWith(code) }
            JSONObject()
        }

        m["server.info"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            JSONObject().put("port", s.server.localPort).put("urls", s.urls()).put("hostname", s.localName?.host ?: JSONObject.NULL)
                .put("websockets", s.server.webSocketCount()).put("requests", s.recentRequests())
        }

        // Testa cada endereço de verdade, a partir do próprio aparelho.
        m["server.check"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ServerStream ?: throw BridgeException("bad_handle", "Servidor não está aberto")
            JSONObject().put("results", withContext(Dispatchers.IO) { s.check() })
        }
    }
}
