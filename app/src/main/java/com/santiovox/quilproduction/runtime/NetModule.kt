package com.santiovox.quilproduction.runtime

import android.util.Base64
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Decide, para um DESTINO, qual permissão de rede vale (internet x rede local) e pergunta ao usuário se preciso. */
object NetAccess {
    private val limiters = ConcurrentHashMap<String, RateLimiter>()

    /** Máx. 60 tentativas de conexão a cada 10 s por app (impede varredura de portas/hosts em massa). */
    fun throttle(appId: String) {
        if (!limiters.getOrPut(appId) { RateLimiter(60, 10_000) }.tryAcquire()) {
            throw BridgeException("rate_limited", "Conexões demais em pouco tempo")
        }
    }

    /** Destino permitido: a política de rede e a permissão que a autorizou (revogá-la fecha o canal). */
    class Route(val policy: NetPolicy, val permission: QuilPermission)

    /**
     * Endereço já conferido e a permissão que o autorizou. [candidates] são TODOS os endereços que a resolução devolveu e o guarda
     * conferiu (IPv4 primeiro, no máximo [MAX_CANDIDATES]): um nome com vários registros A pode ter um morto (medido: localhost.run
     * devolve 3, um deles não responde) e um cliente SSH de verdade tenta o próximo. Nunca se conecta a um endereço que o guarda não viu.
     */
    class Target(val address: InetAddress, val permission: QuilPermission, val candidates: List<InetAddress> = listOf(address))

    const val MAX_CANDIDATES = 4

    /** Ordem de tentativa: IPv4 antes de IPv6 (como já era a escolha do endereço único), sem repetir, no máximo [MAX_CANDIDATES]. */
    internal fun candidateOrder(all: List<InetAddress>): List<InetAddress> =
        (all.filterIsInstance<Inet4Address>() + all.filter { it !is Inet4Address }).distinct().take(MAX_CANDIDATES)

    /** Prazo de cada tentativa: o prazo total repartido entre até 3 endereços (um só endereço usa o prazo todo), nunca menos de 2 s. */
    internal fun perAttemptMs(totalMs: Int, candidates: Int): Int =
        if (candidates <= 1) totalMs else maxOf(2_000, totalMs / minOf(candidates, 3)).coerceAtMost(totalMs)

    /**
     * Conecta ao PRIMEIRO endereço que responder e devolve o socket já conectado. Só falha ao conectar (prazo, recusa, sem rota) passa
     * para o próximo; o prazo total [totalMs] não é ultrapassado. Se todos falharem, vale o erro do primeiro (o mesmo que o endereço
     * único daria).
     */
    fun connectAny(candidates: List<InetAddress>, port: Int, totalMs: Int): Socket {
        val deadline = System.currentTimeMillis() + totalMs
        val per = perAttemptMs(totalMs, candidates.size)
        var first: IOException? = null
        for ((i, a) in candidates.withIndex()) {
            val left = (deadline - System.currentTimeMillis()).toInt()
            if (left <= 0) break
            val s = Socket()
            try {
                s.connect(InetSocketAddress(a, port), minOf(per, left))
                // só registra a queda (índice e quantidade, nunca o endereço): é o que prova nos testes que o failover rodou de verdade
                if (i > 0) runCatching { android.util.Log.i("QuilNet", "failover: conectou no endereço ${i + 1} de ${candidates.size}") }
                return s
            } catch (e: IOException) {
                runCatching { s.close() }
                if (first == null) first = e
                if (i + 1 < candidates.size) runCatching { android.util.Log.i("QuilNet", "endereço ${i + 1} de ${candidates.size} sem resposta (${e.javaClass.simpleName}); tentando o próximo") }
            }
        }
        throw first ?: SocketTimeoutException("connect timed out")
    }

    /**
     * O próprio aparelho: "localhost" ou um IP literal de loopback. Nomes que apenas RESOLVEM para loopback
     * (rebinding) continuam bloqueados — só o que o app escreveu como loopback entra por esta porta.
     */
    fun isLoopbackHost(host: String): Boolean {
        val h = host.trim().removePrefix("[").removeSuffix("]").lowercase()
        if (h == "localhost") return true
        return NetGuard.literalAddress(h)?.isLoopbackAddress == true
    }

    /**
     * [cleartext] = http:// ou ws:// (sem TLS). Para a internet pública isso nunca é permitido, então nem perguntamos ao
     * usuário: perguntar "permitir internet?" para uma chamada que será recusada de qualquer jeito só confunde.
     */
    /**
     * O próprio aparelho só existe para quem DECLAROU `network.loopback` (ou já teve uma decisão do usuário). Sem
     * isso vale o comportamento antigo: bloqueado, sem pergunta — apps feitos para versões anteriores não mudam.
     */
    private suspend fun needLoopback(ctx: BridgeContext) {
        val p = QuilPermission.NETWORK_LOOPBACK
        if (p.id !in ctx.app.declaredPermissions && ctx.gate.peek(p) == PermState.ASK) {
            throw BridgeException("network_blocked", NativeHttp.BLOCKED_MESSAGE)
        }
        need(ctx, p)
    }

    suspend fun routeFor(ctx: BridgeContext, host: String, cleartext: Boolean = false): Route {
        if (isLoopbackHost(host)) {
            needLoopback(ctx)
            return Route(
                NetPolicy(
                    allowPublic = ctx.gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW,
                    allowLan = ctx.gate.peek(QuilPermission.NETWORK_LOCAL) == PermState.ALLOW,
                    allowLoopback = true,
                ),
                QuilPermission.NETWORK_LOOPBACK,
            )
        }
        val classes = withContext(Dispatchers.IO) { ctx.services.http.classify(host) }
        return routeForClasses(ctx, classes, cleartext)
    }

    private suspend fun routeForClasses(ctx: BridgeContext, classes: Set<NetClass>, cleartext: Boolean = false): Route {
        if (classes.isEmpty() || NetClass.NEVER in classes || classes.size > 1) {
            throw BridgeException("network_blocked", NativeHttp.BLOCKED_MESSAGE)
        }
        val primary = classes.first()
        if (cleartext && primary == NetClass.PUBLIC) {
            throw BridgeException("cleartext_blocked", "Só https/wss é permitido para a internet (http/ws só na rede local, com network.local)")
        }
        val permission = if (primary == NetClass.PUBLIC) QuilPermission.NETWORK_INTERNET else QuilPermission.NETWORK_LOCAL
        need(ctx, permission)
        // A decisão que o usuário acabou de dar vale para o destino; o que JÁ estava permitido também vale nos
        // redirecionamentos (https público -> rede local só se as duas estiverem liberadas). Redirecionar de fora para o
        // próprio aparelho nunca é permitido: um servidor remoto não pode usar o app para alcançar o localhost.
        return Route(
            NetPolicy(
                allowPublic = primary == NetClass.PUBLIC || ctx.gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW,
                allowLan = primary == NetClass.LAN || ctx.gate.peek(QuilPermission.NETWORK_LOCAL) == PermState.ALLOW,
            ),
            permission,
        )
    }

    /** Resolve UMA vez, confere TODOS os endereços e devolve o endereço a usar (conecta-se direto a ele: sem rebinding). */
    suspend fun targetFor(ctx: BridgeContext, host: String): Target {
        if (isLoopbackHost(host)) {
            needLoopback(ctx)
            val h = host.trim().removePrefix("[").removeSuffix("]")
            val address = NetGuard.literalAddress(h) ?: InetAddress.getByAddress("localhost", byteArrayOf(127, 0, 0, 1))
            return Target(address, QuilPermission.NETWORK_LOOPBACK)
        }
        val all: List<InetAddress> = withContext(Dispatchers.IO) {
            val literal = NetGuard.literalAddress(host)
            val h = host.lowercase()
            if (literal != null) listOf(literal)
            else if (h.endsWith(".localhost") || h.endsWith(".invalid")) throw BridgeException("network_blocked", NativeHttp.BLOCKED_MESSAGE)
            else try { InetAddress.getAllByName(host).toList() } catch (_: UnknownHostException) { throw NetException("network_error", "Não foi possível resolver o endereço") }
        }
        val route = routeForClasses(ctx, all.map { NetGuard.classify(it) }.toSet())
        val ordered = candidateOrder(all)
        return Target(ordered.first(), route.permission, ordered)
    }

    suspend fun need(ctx: BridgeContext, p: QuilPermission) {
        if (!ctx.gate.check(p)) throw BridgeException("permission_denied", "Permissão '${p.id}' negada", p.id)
    }

    /**
     * `lanOnly: false` abre a porta para a internet (um aparelho com IPv6 público pode ser alcançado de fora). Além das
     * permissões, o usuário confirma cada vez, como no túnel.
     */
    suspend fun confirmPublic(ctx: BridgeContext, what: String) {
        val ok = ctx.services.host.confirm(
            "Aceitar conexões da internet",
            "«${ctx.app.name}» quer aceitar conexões de qualquer lugar da internet em $what, não só da sua rede. " +
                "Quem alcançar este aparelho poderá tentar acessar.",
            "Aceitar",
        )
        if (!ok) throw BridgeException("cancelled", "Cancelado pelo usuário")
        ctx.audit("server", "aceita internet: $what")
    }

    /** Uma conexão que chega de [remote] é aceitável? Loopback e rede local sempre; internet só com permissão e lanOnly desligado. */
    fun remoteAllowed(remote: InetAddress, lanOnly: Boolean, gate: PermissionGate): Boolean {
        if (remote.isLoopbackAddress) return true
        return when (NetGuard.classify(remote)) {
            NetClass.LAN -> true
            NetClass.PUBLIC -> !lanOnly && gate.peek(QuilPermission.NETWORK_INTERNET) == PermState.ALLOW
            NetClass.NEVER -> false
        }
    }
}

private class WsStream(val ws: WebSocket) : Closeable {
    override fun close() {
        runCatching { ws.close(1000, "fechado") }
    }
}

class TcpStream(val socket: Socket) : Closeable {
    override fun close() {
        runCatching { socket.close() }
    }
}

private class UdpStream(val socket: DatagramSocket, private val release: () -> Unit = {}) : Closeable {
    override fun close() {
        runCatching { socket.close() }
        runCatching(release)
    }
}

private class ListenStream(val server: ServerSocket, val release: () -> Unit) : Closeable, LocalPortOwner {
    override val localPort: Int get() = server.localPort

    override fun close() {
        runCatching { server.close() }
        release()
    }
}

/** Canais de rede: WebSocket, TCP (cliente e servidor), UDP, e informações das interfaces. */
object NetModule {
    private const val MAX_TCP_BACKLOG = 16
    private const val MAX_CONNS_PER_LISTENER = 32
    /** Clientes aceitos não podem ocupar todos os canais do app (sobra espaço para o resto). */
    private const val MAX_ACCEPTED_TOTAL = 48

    fun register(m: MutableMap<String, BridgeMethod>) {
        // ------------------------------------------------------------ informação (sem permissão)
        m["net.info"] = BridgeMethod { _, _ ->
            JSONObject().put("interfaces", interfaces()).put("lanAddresses", JSONArray(lanAddresses()))
        }

        // Consulta DNS. A própria consulta sai para a rede: exige network.local para nomes .local, network.internet para o resto.
        m["net.resolve"] = BridgeMethod { ctx, p ->
            val host = p.optString("host", "").trim().removeSuffix(".")
            if (host.length !in 1..253 || !host.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' }) {
                throw BridgeException("bad_args", "host: nome de domínio, sem esquema nem porta")
            }
            val permission = if (host.endsWith(".local", true)) QuilPermission.NETWORK_LOCAL else QuilPermission.NETWORK_INTERNET
            NetAccess.need(ctx, permission)
            NetAccess.throttle(ctx.app.id)
            val all = withContext(Dispatchers.IO) {
                try {
                    InetAddress.getAllByName(host).toList()
                } catch (_: UnknownHostException) {
                    throw BridgeException("network_error", "Não foi possível resolver o nome")
                }
            }
            val list = JSONArray()
            all.forEach { a ->
                val scope = when (NetGuard.classify(a)) { NetClass.PUBLIC -> "public"; NetClass.LAN -> "lan"; NetClass.NEVER -> "reserved" }
                list.put(JSONObject().put("address", a.hostAddress).put("family", if (a is java.net.Inet6Address) 6 else 4).put("scope", scope))
            }
            JSONObject().put("host", host).put("addresses", list)
        }

        // ------------------------------------------------------------ WebSocket cliente
        m["ws.connect"] = BridgeMethod { ctx, p ->
            val url = p.optString("url", "")
            // O host é lido pelo MESMO parser que o OkHttp usa para conectar (nada de regex própria: "a:b@host" confundiria).
            val httpForm = when {
                url.startsWith("wss://", true) -> "https://" + url.substring(6)
                url.startsWith("ws://", true) -> "http://" + url.substring(5)
                else -> throw BridgeException("bad_url", "Use ws:// ou wss://")
            }
            val host = httpForm.toHttpUrlOrNull()?.host ?: throw BridgeException("bad_url", "URL inválida")
            NetAccess.throttle(ctx.app.id)
            val route = NetAccess.routeFor(ctx, host, cleartext = httpForm.startsWith("http://"))
            ctx.audit("net", "websocket $host")
            val typed = LinkedHashMap<String, String>()
            p.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> (h.opt(k) as? String)?.let { v -> typed[k] = v } } }
            val headers = SecretsModule.injectHeaders(ctx, typed, host, secure = httpForm.startsWith("https://"))
            val sid = ctx.streams.newId("ws")
            val hub = ctx.streams
            val ws = withContext(Dispatchers.IO) {
                ctx.services.http.webSocket(url, route.policy, headers, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        hub.emit(sid, "ws.open", JSONObject().put("protocol", response.header("Sec-WebSocket-Protocol") ?: ""))
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        hub.emit(sid, "ws.message", JSONObject().put("text", text))
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        hub.emitBytes(sid, "ws.message", JSONObject(), bytes.toByteArray(), joins = false)
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }

                    override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                        hub.emit(sid, "ws.close", JSONObject().put("code", code).put("reason", reason))
                        hub.close(sid)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        hub.emit(sid, "ws.error", JSONObject().put("message", (t.message ?: "falha").take(200)).put("status", response?.code ?: 0))
                        hub.emit(sid, "ws.close", JSONObject().put("code", 1006).put("reason", "falha"))
                        hub.close(sid)
                    }
                })
            }
            try {
                ctx.streams.register(sid, WsStream(ws), route.permission)
            } catch (e: IllegalStateException) {
                ws.cancel()
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            JSONObject().put("sid", sid)
        }

        m["ws.send"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? WsStream ?: throw BridgeException("bad_handle", "WebSocket não está aberto")
            val ok = if (p.has("b64")) s.ws.send(Base64.decode(p.optString("b64"), Base64.DEFAULT).toByteString()) else s.ws.send(p.optString("text", ""))
            if (!ok) throw BridgeException("backpressure", "Fila de envio cheia ou conexão fechada")
            JSONObject()
        }

        // ------------------------------------------------------------ TCP cliente
        m["tcp.connect"] = BridgeMethod { ctx, p ->
            val host = p.optString("host", "")
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            NetAccess.throttle(ctx.app.id)
            val target = NetAccess.targetFor(ctx, host)
            val timeout = p.optInt("timeout", 10_000).coerceIn(500, 60_000)
            val sid = ctx.streams.newId("tcp")
            val tls = p.optBoolean("tls", false)
            val pin = p.optString("pinnedSha256", "").takeIf { it.isNotEmpty() }
            val serverName = p.optString("serverName", "").ifEmpty { host }
            ctx.audit("net", "tcp $host:$port${if (tls) " (tls)" else ""}")
            val socket = withContext(Dispatchers.IO) {
                var plain: Socket? = null
                try {
                    plain = NetAccess.connectAny(target.candidates, port, timeout)
                    plain.tcpNoDelay = true
                    if (tls) Tls.client(plain, serverName, port, pin, timeout) else plain
                } catch (e: java.net.SocketTimeoutException) {
                    plain?.close()
                    throw BridgeException("timeout", "Tempo esgotado")
                } catch (e: javax.net.ssl.SSLException) {
                    plain?.close()
                    throw BridgeException("tls_error", e.message?.take(160) ?: "Falha no TLS")
                } catch (e: java.io.IOException) {
                    plain?.close()
                    throw BridgeException("network_error", e.message?.take(160) ?: "Falha de conexão")
                }
            }
            val info = (socket as? javax.net.ssl.SSLSocket)?.session?.let { s ->
                JSONObject().put("protocol", s.protocol).put("cipher", s.cipherSuite)
                    .put("peerSha256", (s.peerCertificates.firstOrNull() as? java.security.cert.X509Certificate)?.let { Tls.sha256(it) })
            }
            try {
                ctx.streams.register(sid, TcpStream(socket), target.permission)
            } catch (e: IllegalStateException) {
                socket.close()
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            startReader(ctx.streams, sid, socket)
            JSONObject().put("sid", sid).apply { info?.let { put("tls", it) } }
        }

        m["tcp.send"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? TcpStream ?: throw BridgeException("bad_handle", "Conexão não está aberta")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            withContext(Dispatchers.IO) {
                try {
                    s.socket.getOutputStream().apply { write(data); flush() }
                } catch (e: java.io.IOException) {
                    throw BridgeException("network_error", e.message?.take(160) ?: "Falha ao enviar")
                }
            }
            JSONObject()
        }

        // ------------------------------------------------------------ TCP servidor
        m["tcp.listen"] = BridgeMethod(QuilPermission.NETWORK_SERVER) { ctx, p ->
            val port = p.optInt("port", 0)
            if (port != 0 && port !in 1024..65535) throw BridgeException("bad_port", "Use uma porta entre 1024 e 65535 (ou 0 para o Quil escolher)")
            val lanOnly = p.optBoolean("lanOnly", true)
            if (!lanOnly) NetAccess.confirmPublic(ctx, if (port == 0) "uma porta TCP" else "a porta TCP $port")
            ctx.audit("server", "tcp :$port lanOnly=$lanOnly")
            val sid = ctx.streams.newId("tcpl")
            val server = withContext(Dispatchers.IO) {
                try {
                    ServerSocket(port, MAX_TCP_BACKLOG)
                } catch (e: java.io.IOException) {
                    throw BridgeException("port_in_use", "Não foi possível abrir a porta $port: ${e.message?.take(100)}")
                }
            }
            val keeperKey = "${ctx.app.id}:tcp:$sid"
            ctx.services.keeper.acquire(keeperKey, "TCP :${server.localPort}")
            try {
                ctx.streams.register(sid, ListenStream(server) { ctx.services.keeper.release(keeperKey) }, QuilPermission.NETWORK_SERVER)
            } catch (e: IllegalStateException) {
                server.close()
                ctx.services.keeper.release(keeperKey)
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            val hub = ctx.streams
            val gate = ctx.gate
            thread(isDaemon = true, name = "quil-tcp-listen") {
                var open = 0
                while (!server.isClosed) {
                    val c = try { server.accept() } catch (_: SocketException) { break } catch (_: java.io.IOException) { break }
                    if (!NetAccess.remoteAllowed(c.inetAddress, lanOnly, gate) || hub.count() >= MAX_ACCEPTED_TOTAL || open >= MAX_CONNS_PER_LISTENER) {
                        runCatching { c.close() }
                        continue
                    }
                    val cid = hub.newId("tcpc")
                    try { hub.register(cid, TcpStream(c), QuilPermission.NETWORK_SERVER) } catch (_: IllegalStateException) { runCatching { c.close() }; continue }
                    open++
                    hub.emit(sid, "tcp.accept", JSONObject().put("cid", cid).put("remote", c.inetAddress.hostAddress).put("remotePort", c.port))
                    startReader(hub, cid, c) { open-- }
                }
            }
            JSONObject().put("sid", sid).put("port", server.localPort).put("urls", JSONArray(lanAddresses().map { "$it:${server.localPort}" }))
        }

        // ------------------------------------------------------------ UDP
        m["udp.open"] = BridgeMethod(QuilPermission.NETWORK_LOCAL) { ctx, p ->
            val port = p.optInt("port", 0)
            if (port !in 0..65535) throw BridgeException("bad_port", "Porta inválida")
            val sid = ctx.streams.newId("udp")
            val group = p.optString("group", "").takeIf { it.isNotEmpty() }?.let { g ->
                NetGuard.literalAddress(g)?.takeIf { it.isMulticastAddress } ?: throw BridgeException("bad_args", "group: endereço multicast (224.0.0.0 a 239.255.255.255 ou ff00::/8)")
            }
            ctx.audit("net", "udp :$port${group?.let { " grupo ${it.hostAddress}" } ?: ""}")
            val socket = withContext(Dispatchers.IO) {
                try {
                    if (group != null) {
                        java.net.MulticastSocket(port).apply {
                            reuseAddress = true
                            @Suppress("DEPRECATION")
                            joinGroup(group)
                        }
                    } else {
                        DatagramSocket(port).apply { broadcast = p.optBoolean("broadcast", false); reuseAddress = true }
                    }
                } catch (e: java.io.IOException) {
                    throw BridgeException("port_in_use", "Não foi possível abrir a porta UDP: ${e.message?.take(100)}")
                }
            }
            // Sem esta trava o Wi-Fi descarta pacotes multicast para economizar bateria.
            val lock = if (group != null) {
                val wifi = ctx.services.context.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
                wifi.createMulticastLock("quil-$sid").apply { setReferenceCounted(false); acquire() }
            } else null
            ctx.streams.registerOrClose(sid, UdpStream(socket) { lock?.takeIf { it.isHeld }?.release() }, QuilPermission.NETWORK_LOCAL)
            val hub = ctx.streams
            val gate = ctx.gate
            thread(isDaemon = true, name = "quil-udp") {
                val buf = ByteArray(65_507)
                while (!socket.isClosed) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try { socket.receive(pkt) } catch (_: java.io.IOException) { break }
                    if (!NetAccess.remoteAllowed(pkt.address, lanOnly = false, gate = gate)) continue
                    hub.emit(
                        sid, "udp.message",
                        JSONObject().put("host", pkt.address.hostAddress).put("port", pkt.port)
                            .put("b64", Base64.encodeToString(pkt.data, pkt.offset, pkt.length, Base64.NO_WRAP)),
                    )
                }
            }
            JSONObject().put("sid", sid).put("port", socket.localPort)
        }

        m["udp.send"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? UdpStream ?: throw BridgeException("bad_handle", "Socket UDP não está aberto")
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > 65_507) throw BridgeException("too_large", "Datagrama maior que 65507 bytes")
            NetAccess.throttle(ctx.app.id)
            val host = p.optString("host", "")
            val multicast = NetGuard.literalAddress(host)?.takeIf { it.isMulticastAddress }
            val target = if (multicast != null) {
                NetAccess.need(ctx, QuilPermission.NETWORK_LOCAL)
                NetAccess.Target(multicast, QuilPermission.NETWORK_LOCAL)
            } else NetAccess.targetFor(ctx, host)
            withContext(Dispatchers.IO) {
                try { s.socket.send(DatagramPacket(data, data.size, target.address, port)) } catch (e: java.io.IOException) {
                    throw BridgeException("network_error", e.message?.take(160) ?: "Falha ao enviar")
                }
            }
            JSONObject()
        }

        // Broadcast na rede local (descoberta de dispositivos). Vai para o endereço de broadcast de cada interface.
        m["udp.broadcast"] = BridgeMethod(QuilPermission.NETWORK_LOCAL) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? UdpStream ?: throw BridgeException("bad_handle", "Socket UDP não está aberto")
            val port = p.optInt("port", -1)
            if (port !in 1..65535) throw BridgeException("bad_port", "Porta inválida")
            val data = Base64.decode(p.optString("b64", ""), Base64.DEFAULT)
            if (data.size > 65_507) throw BridgeException("too_large", "Datagrama maior que 65507 bytes")
            NetAccess.throttle(ctx.app.id)
            var sent = 0
            withContext(Dispatchers.IO) {
                s.socket.broadcast = true
                for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) {
                        val b = ia.broadcast ?: continue
                        if (NetGuard.classify(b) != NetClass.LAN) continue
                        runCatching { s.socket.send(DatagramPacket(data, data.size, b, port)); sent++ }
                    }
                }
            }
            JSONObject().put("sent", sent)
        }

        // ------------------------------------------------------------ fechar qualquer canal
        m["stream.close"] = BridgeMethod { ctx, p ->
            // Fechar pode bloquear (soquete com escrita pendente, banco em transação): fora da thread principal.
            JSONObject().put("closed", withContext(Dispatchers.IO) { ctx.streams.close(p.optString("sid", "")) })
        }
    }

    private fun startReader(hub: StreamHub, sid: String, socket: Socket, onEnd: () -> Unit = {}) {
        thread(isDaemon = true, name = "quil-tcp-read") {
            val buf = ByteArray(32 * 1024)
            try {
                val input = socket.getInputStream()
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    hub.emitBytes(sid, "tcp.data", JSONObject(), buf, n)
                }
            } catch (_: java.io.IOException) {
                // fechado pelo outro lado ou por nós
            } finally {
                hub.emit(sid, "tcp.close")
                hub.close(sid)
                onEnd()
            }
        }
    }

    // ------------------------------------------------------------------ interfaces

    private fun interfaces(): JSONArray {
        val arr = JSONArray()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                val addrs = JSONArray()
                for (a in ni.inetAddresses) {
                    addrs.put(JSONObject().put("address", a.hostAddress?.substringBefore('%')).put("class", NetGuard.classify(a).name).put("ipv6", a !is Inet4Address))
                }
                arr.put(JSONObject().put("name", ni.name).put("up", ni.isUp).put("loopback", ni.isLoopback).put("addresses", addrs))
            }
        } catch (_: SocketException) {
            // sem interfaces
        }
        return arr
    }

    /**
     * Interfaces em que outro aparelho pode alcançar este (Wi-Fi, hotspot, cabo, Tailscale...). A rede móvel fica de fora: a operadora
     * também entrega endereços 10.x, que ninguém na sua casa consegue abrir.
     */
    fun lanInterfaces(): List<NetworkInterface> = try {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !CELLULAR.containsMatchIn(it.name) }
    } catch (_: SocketException) {
        emptyList()
    }

    private val CELLULAR = Regex("^(v4-)?(rmnet|ccmni|pdp|wwan|clat|seth_|rev_rmnet)")

    fun lanIpv4(): List<Inet4Address> = lanInterfaces().flatMap { i -> i.inetAddresses.toList().filterIsInstance<Inet4Address>().filter { NetGuard.classify(it) == NetClass.LAN } }

    /** Endereços IPv4 da rede local deste aparelho, como "http://192.168.0.5". */
    fun lanAddresses(): List<String> = lanIpv4().map { "http://${it.hostAddress}" }
}
