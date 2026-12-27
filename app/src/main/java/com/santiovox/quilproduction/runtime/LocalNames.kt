package com.santiovox.quilproduction.runtime

import android.content.Context
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface

/** Mensagens mDNS (RFC 6762) mínimas: só o registro A de um nome `.local`. Puro, testado na JVM. */
object Mdns {
    const val PORT = 5353
    private const val TYPE_A = 1
    private const val TYPE_ANY = 255
    private const val TTL = 120

    val GROUP: InetAddress get() = InetAddress.getByName("224.0.0.251")

    /** Uma etiqueta DNS: letras minúsculas, números e hífen (1 a 63). */
    fun validLabel(s: String): Boolean = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$").matches(s)

    private fun name(out: ByteArrayOutputStream, host: String) {
        for (l in host.split('.')) { val b = l.toByteArray(Charsets.UTF_8); out.write(b.size); out.write(b) }
        out.write(0)
    }

    private fun u16(out: ByteArrayOutputStream, v: Int) { out.write(v shr 8); out.write(v) }

    fun query(host: String): ByteArray = ByteArrayOutputStream().also { o ->
        listOf(0, 0, 1, 0, 0, 0).forEach { u16(o, it) }
        name(o, host); u16(o, TYPE_A); u16(o, 1)
    }.toByteArray()

    /** Resposta autoritativa. Com [id] diferente de 0 é uma resposta direta a quem perguntou de fora da porta 5353 (repete a pergunta). */
    fun answer(host: String, addresses: List<Inet4Address>, id: Int = 0, ttl: Int = TTL): ByteArray = ByteArrayOutputStream().also { o ->
        listOf(id, 0x8400, if (id != 0) 1 else 0, addresses.size, 0, 0).forEach { u16(o, it) }
        if (id != 0) { name(o, host); u16(o, TYPE_A); u16(o, 1) }
        for (a in addresses) { name(o, host); u16(o, TYPE_A); u16(o, if (id != 0) 1 else 0x8001); u16(o, 0); u16(o, ttl); u16(o, 4); o.write(a.address) }
    }.toByteArray()

    class Message(val id: Int, val response: Boolean, val questions: List<Pair<String, Int>>, val answers: Map<String, List<String>>)

    /** null = pacote inválido (nunca lança: vem da rede). */
    fun parse(b: ByteArray, length: Int = b.size): Message? = try {
        fun u8(i: Int): Int { if (i >= length) throw IndexOutOfBoundsException(); return b[i].toInt() and 0xFF }
        fun w(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun readName(start: Int): Pair<String, Int> {
            val sb = StringBuilder()
            var i = start
            var end = -1
            var hops = 0
            while (true) {
                val n = u8(i)
                if (n == 0) { if (end < 0) end = i + 1; break }
                if (n and 0xC0 == 0xC0) { if (end < 0) end = i + 2; if (++hops > 10) throw IndexOutOfBoundsException(); i = (n and 0x3F shl 8) or u8(i + 1); continue }
                u8(i + n)
                if (sb.isNotEmpty()) sb.append('.')
                sb.append(String(b, i + 1, n, Charsets.UTF_8))
                if (sb.length > 255) throw IndexOutOfBoundsException()
                i += n + 1
            }
            return sb.toString().lowercase() to end
        }
        var at = 12
        val questions = ArrayList<Pair<String, Int>>()
        repeat(minOf(w(4), 50)) { val (n, e) = readName(at); questions += n to w(e); at = e + 4 }
        val answers = HashMap<String, MutableList<String>>()
        repeat(minOf(w(6), 50)) {
            val (n, e) = readName(at)
            val len = w(e + 8)
            if (w(e) == TYPE_A && len == 4) answers.getOrPut(n) { ArrayList() } += (0 until 4).joinToString(".") { u8(e + 10 + it).toString() }
            at = e + 10 + len
        }
        Message(w(0), w(2) and 0x8000 != 0, questions, answers)
    } catch (_: IndexOutOfBoundsException) { null }

    fun asks(m: Message, host: String): Boolean = !m.response && m.questions.any { (n, t) -> n == host && (t == TYPE_A || t == TYPE_ANY) }
}

/**
 * Um endereço que não muda na rede local: responde por `<nome>.local` com o IP atual do aparelho, em todas as interfaces locais.
 * Windows 10+, macOS, iOS, Linux (avahi) e Android 12+ resolvem `.local` sozinhos; onde não resolver, valem os endereços com IP.
 */
class LocalName private constructor(val host: String, private val socket: MulticastSocket, private val lock: WifiManager.MulticastLock?, private val interfaces: MutableList<NetworkInterface>) : Closeable {
    @Volatile private var closed = false

    private val thread = Thread({
        val buf = ByteArray(9000)
        while (!closed) {
            try {
                val p = DatagramPacket(buf, buf.size)
                socket.receive(p)
                val m = Mdns.parse(p.data, p.length) ?: continue
                if (!Mdns.asks(m, host)) continue
                val addrs = NetModule.lanIpv4()
                if (addrs.isEmpty()) continue
                if (p.port != Mdns.PORT) { val a = Mdns.answer(host, addrs, m.id.coerceAtLeast(1)); socket.send(DatagramPacket(a, a.size, p.socketAddress)) } else multicast(Mdns.answer(host, addrs))
            } catch (_: java.io.IOException) { if (!closed) Thread.sleep(200) }
        }
    }, "quil-mdns").apply { isDaemon = true }

    private fun multicast(data: ByteArray) {
        for (i in synchronized(interfaces) { interfaces.toList() }) runCatching { socket.networkInterface = i; socket.send(DatagramPacket(data, data.size, Mdns.GROUP, Mdns.PORT)) }
    }

    /** Rede nova: entra no grupo nas interfaces que apareceram e anuncia o IP atual. */
    fun refresh() {
        for (i in NetModule.lanInterfaces()) if (synchronized(interfaces) { interfaces.none { it.name == i.name } }) runCatching { socket.joinGroup(InetSocketAddress(Mdns.GROUP, 0), i); synchronized(interfaces) { interfaces += i } }
        val addrs = NetModule.lanIpv4()
        if (addrs.isNotEmpty()) Thread({ repeat(2) { if (!closed) { multicast(Mdns.answer(host, addrs)); Thread.sleep(1000) } } }, "quil-mdns-anuncio").start()
    }

    override fun close() {
        if (closed) return
        val addrs = NetModule.lanIpv4()
        Thread({
            if (addrs.isNotEmpty()) multicast(Mdns.answer(host, addrs, ttl = 0)) // despedida: os outros esquecem o nome na hora
            closed = true
            socket.close()
            runCatching { lock?.release() }
        }, "quil-mdns-fim").start()
    }

    companion object {
        /** Pergunta se outro aparelho já usa o nome; se usa, tenta `nome-2`, `nome-3`... Roda fora da thread principal. */
        fun open(context: Context, wanted: String): LocalName {
            val lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)?.createMulticastLock("quil-mdns")?.apply { setReferenceCounted(false); runCatching { acquire() } }
            try {
                val socket = MulticastSocket(null as java.net.SocketAddress?).apply { reuseAddress = true; bind(InetSocketAddress(Mdns.PORT)); timeToLive = 255 }
                val joined = ArrayList<NetworkInterface>()
                for (i in NetModule.lanInterfaces()) runCatching { socket.joinGroup(InetSocketAddress(Mdns.GROUP, 0), i); joined += i }
                val mine = NetModule.lanIpv4().map { it.hostAddress }.toSet()
                var label = wanted
                for (n in 1..9) {
                    label = if (n == 1) wanted else "${wanted.take(60)}-$n"
                    if (!taken(socket, joined, "$label.local", mine)) break
                }
                socket.soTimeout = 0
                return LocalName("$label.local", socket, lock, joined).also { it.thread.start(); it.refresh() }
            } catch (e: Exception) {
                runCatching { lock?.release() }
                throw e
            }
        }

        private fun taken(socket: MulticastSocket, nets: List<NetworkInterface>, host: String, mine: Set<String?>): Boolean {
            val q = Mdns.query(host)
            for (i in nets) runCatching { socket.networkInterface = i; socket.send(DatagramPacket(q, q.size, Mdns.GROUP, Mdns.PORT)) }
            val end = System.currentTimeMillis() + 350
            val buf = ByteArray(9000)
            while (true) {
                val left = (end - System.currentTimeMillis()).toInt()
                if (left <= 0) return false
                try {
                    socket.soTimeout = left
                    val p = DatagramPacket(buf, buf.size)
                    socket.receive(p)
                    if (Mdns.parse(p.data, p.length)?.answers?.get(host)?.any { it !in mine } == true) return true
                } catch (_: java.net.SocketTimeoutException) { return false }
            }
        }
    }
}
