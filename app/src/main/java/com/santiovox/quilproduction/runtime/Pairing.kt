package com.santiovox.quilproduction.runtime

import android.content.Context
import android.net.ConnectivityManager
import com.santiovox.quilproduction.data.freeBytes
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Passar UM arquivo entre dois aparelhos na mesma rede, sem servidor no meio. O código mostrado na tela (QR ou texto) tem o endereço e uma
 * chave aleatória de 80 bits que nunca viaja pela rede: quem recebe prova que a tem, e o arquivo vai cifrado e autenticado com ela
 * ([ChunkedAead]). Vale para uma entrega só; o código espera dez minutos por alguém, e não vence no meio de uma transferência.
 *
 * Uma queda não perde o que já chegou: os blocos recebidos são autenticados, ficam no arquivo parcial, e a conexão seguinte pede só o resto. Quem
 * envia confere que o parcial é o começo do MESMO arquivo. O nonce avisa que este lado sabe continuar; a 4.12 ignora o aviso e tudo segue como antes.
 */
object Pairing {
    private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789" // sem I, O, 0 e 1, que se confundem
    private val HELLO = "QPR1".toByteArray()
    const val LIFE_MS = 10 * 60_000L
    private const val MAX_BYTES = 32L shl 30
    /** Sem nenhum byte andando por este tempo, a conexão é dada como morta (o TCP sozinho levaria uns 15 minutos para perceber). */
    private const val STALL_MS = 45_000L
    private const val RETRY_MS = 90_000L

    class Target(val address: InetAddress, val port: Int, val key: ByteArray)

    fun encode(t: Target): String {
        val b = t.address.address + byteArrayOf((t.port ushr 8).toByte(), t.port.toByte()) + t.key
        val all = b + MessageDigest.getInstance("SHA-256").digest(b).copyOf(4) // 160 bits = 32 letras; os 4 últimos bytes pegam erro de digitação
        val sb = StringBuilder(); var acc = 0; var bits = 0
        for (x in all) { acc = (acc shl 8) or (x.toInt() and 255); bits += 8; while (bits >= 5) { bits -= 5; sb.append(ALPHABET[(acc ushr bits) and 31]) }; acc = acc and ((1 shl bits) - 1) }
        return sb.chunked(4).joinToString("-")
    }

    fun decode(text: String): Target? {
        val s = text.uppercase().filter { it.isLetterOrDigit() }
        if (s.length != 32) return null
        val out = ArrayList<Byte>(); var acc = 0; var bits = 0
        for (ch in s) { val v = ALPHABET.indexOf(ch); if (v < 0) return null; acc = (acc shl 5) or v; bits += 5; if (bits >= 8) { bits -= 8; out += (acc ushr bits).toByte(); acc = acc and ((1 shl bits) - 1) } }
        val b = out.toByteArray()
        if (!MessageDigest.getInstance("SHA-256").digest(b.copyOf(16)).copyOf(4).contentEquals(b.copyOfRange(16, 20))) return null
        val address = InetAddress.getByAddress(b.copyOf(4))
        // só a rede local: um código de fora não faz o Quil ligar para um endereço da internet
        if (!address.isSiteLocalAddress && !address.isLoopbackAddress && !address.isLinkLocalAddress) return null
        return Target(address, ((b[4].toInt() and 255) shl 8) or (b[5].toInt() and 255), b.copyOfRange(6, 16))
    }

    private fun proof(key: ByteArray, what: String, nonce: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")); update(what.toByteArray()) }.doFinal(nonce)
    private fun password(key: ByteArray, nonce: ByteArray) = proof(key, "arquivo", nonce).joinToString("") { "%02x".format(it) }.toCharArray()

    /** 8 bytes ao acaso e 8 que só quem tem a chave reconhece: "sei continuar de onde parou". */
    private fun nonce(key: ByteArray): ByteArray = ByteArray(8).also { SecureRandom().nextBytes(it) }.let { it + proof(key, "retoma", it).copyOf(8) }
    private fun resumes(key: ByteArray, nonce: ByteArray) = MessageDigest.isEqual(nonce.copyOfRange(8, 16), proof(key, "retoma", nonce.copyOf(8)).copyOf(8))

    private fun digest(f: File, length: Long, tick: () -> Unit = {}): ByteArray {
        val md = MessageDigest.getInstance("SHA-256"); val buf = ByteArray(256 * 1024); var left = length
        f.inputStream().use { i -> while (left > 0) { val n = i.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n < 0) throw IOException("arquivo mudou"); md.update(buf, 0, n); left -= n; tick() } }
        return md.digest()
    }

    /** Endereço deste aparelho na rede local (Wi-Fi, cabo ou ponto de acesso). */
    fun localAddress(c: Context): InetAddress? {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        val active = cm.activeNetwork?.let { cm.getLinkProperties(it) }?.linkAddresses?.map { it.address }.orEmpty()
        val others = java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { runCatching { it.isUp && !it.isLoopback && !it.isPointToPoint }.getOrDefault(false) }.flatMap { it.inetAddresses.toList() }
        return (active + others).firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }

    /** Oferece [file] até alguém com o código levar. [on] recebe "sending", "progress:0.42", "interrupted:motivo" (o código ainda vale), "done" ou "failed:motivo". */
    class Sender(address: InetAddress, private val file: File, private val on: (String) -> Unit) : Closeable {
        private val key = ByteArray(10).also { SecureRandom().nextBytes(it) }
        private val server = ServerSocket().apply { bind(InetSocketAddress(address, 0)); soTimeout = 1_000 }
        val code: String = encode(Target(address, server.localPort, key))
        @Volatile private var open = true
        /** Quem provou ter o código por último. Um aparelho que sumiu da rede não prende o envio: o próximo com o código toma o lugar dele. */
        private var current: Socket? = null
        @Volatile private var moved = 0L // quando o último byte andou
        @Volatile private var end = System.nanoTime() + LIFE_MS * 1_000_000
        private val waiting = java.util.concurrent.Semaphore(8)

        init {
            thread(name = "quil-parear") {
                while (open && (System.nanoTime() < end || synchronized(this) { current != null })) {
                    synchronized(this) { current?.takeIf { System.nanoTime() - moved > STALL_MS * 1_000_000 } }?.let { runCatching { it.close() } }
                    val s = try { server.accept() } catch (_: java.net.SocketTimeoutException) { continue } catch (_: IOException) { break }
                    if (!waiting.tryAcquire()) { runCatching { s.close() }; continue }
                    thread(name = "quil-parear-envio") {
                        try {
                            if (serve(s)) finish("done")
                        } catch (e: Exception) {
                            // quem não provou ter o código (outro programa na rede) não muda nada na tela
                            synchronized(this) { if (open && current === s) { current = null; end = maxOf(end, System.nanoTime() + LIFE_MS * 1_000_000); on("interrupted:" + (e.message ?: "a conexão caiu")) } }
                        } finally { runCatching { s.close() }; waiting.release() }
                    }
                }
                finish("failed:o código venceu; gere outro")
            }
        }

        private fun finish(event: String) { synchronized(this) { if (!open) return; open = false; on(event) }; close() }

        private fun take(s: Socket) = synchronized(this) {
            if (!open) throw IOException("o código já foi usado")
            current?.let { old -> on("interrupted:o outro aparelho recomeçou"); runCatching { old.close() } }
            current = s; moved = System.nanoTime(); on("sending")
        }

        /** Conta o que saiu, para a tela e para perceber uma conexão parada. */
        private inner class Counted(out: java.io.OutputStream, private var sent: Long) : java.io.FilterOutputStream(out) {
            private var shown = -1L
            override fun write(b: ByteArray, off: Int, len: Int) {
                var at = off; val stop = off + len
                while (at < stop) { val n = minOf(64 * 1024, stop - at); out.write(b, at, n); at += n; sent += n; moved = System.nanoTime() }
                val pct = sent * 100 / file.length().coerceAtLeast(1)
                if (pct != shown) { shown = pct; on("progress:" + minOf(1.0, pct / 100.0)) }
            }
        }

        private fun serve(s: Socket): Boolean {
            s.soTimeout = 3_000
            val input = DataInputStream(s.getInputStream()); val out = DataOutputStream(s.getOutputStream().buffered())
            val nonce = nonce(key)
            out.write(HELLO); out.write(nonce); out.flush()
            val got = ByteArray(32).also { input.readFully(it) }
            val more = MessageDigest.isEqual(got, proof(key, "continua", nonce))
            if (!more && !MessageDigest.isEqual(got, proof(key, "pedido", nonce))) return false
            var from = 0L
            if (more) {
                // quanto o outro lado já tem, e a marca disso; assinado, para um intruso na rede não escolher de onde recomeçar
                val ask = ByteArray(40).also { input.readFully(it) }; val mac = ByteArray(32).also { input.readFully(it) }
                if (!MessageDigest.isEqual(mac, proof(key, "daqui", nonce + ask))) return false
                take(s)
                val at = java.nio.ByteBuffer.wrap(ask).long
                if (at in 1..file.length() && MessageDigest.isEqual(digest(file, at) { moved = System.nanoTime() }, ask.copyOfRange(8, 40))) from = at
                moved = System.nanoTime()
                out.writeLong(file.length()); out.writeLong(from)
            } else { take(s); out.writeLong(file.length()) }
            java.io.RandomAccessFile(file, "r").use { f ->
                f.seek(from)
                val counted = Counted(out, from)
                ChunkedAead.encrypt(java.nio.channels.Channels.newInputStream(f.channel), counted, password(key, nonce), 10_000)
            }
            out.flush()
            s.soTimeout = STALL_MS.toInt() - 5_000 // quem recebe confere tudo antes de responder
            moved = System.nanoTime()
            val done = ByteArray(32).also { input.readFully(it) }
            if (!MessageDigest.isEqual(done, proof(key, "recebido", nonce))) throw IOException("o outro aparelho não confirmou")
            return true
        }

        override fun close() { val s = synchronized(this) { open = false; current.also { current = null } }; runCatching { server.close() }; runCatching { s?.close() } }
    }

    /**
     * Busca o arquivo de quem mostrou [code]. Grava em [out] só o que foi autenticado. Se a conexão cair, tenta de novo sozinho e pede só o que falta,
     * enquanto o outro lado responder dentro de [RETRY_MS]; se desistir, [out] é apagado. [progress] recebe (chegou, total); [state], "retry" ou "".
     */
    fun receive(code: String, out: File, cancelled: () -> Boolean = { false }, state: (String) -> Unit = {}, patience: Long = RETRY_MS, progress: (Long, Long) -> Unit = { _, _ -> }): Long {
        val t = decode(code) ?: throw BridgeException("bad_code", "Código inválido. São 32 letras e números; confira se copiou tudo.")
        val part = File(out.path + ".parcial"); part.delete()
        var lost = 0L // desde quando não chega nada novo
        try {
            while (true) {
                val before = part.length()
                try {
                    val n = attempt(t, part, cancelled, progress)
                    if (!part.renameTo(out)) throw BridgeException("io_error", "Não foi possível guardar o que chegou")
                    return n
                } catch (e: IOException) {
                    if (cancelled()) throw BridgeException("cancelled", "Cancelado")
                    val now = System.nanoTime()
                    if (part.length() > before || lost == 0L) lost = now
                    if (part.length() == 0L || (now - lost) / 1_000_000 > patience) throw BridgeException("io_error", "A transferência foi interrompida: ${e.message ?: "a conexão caiu"}")
                    state("retry"); Thread.sleep(1_500); state("")
                } catch (e: BridgeException) {
                    // a rede ainda não voltou: insiste enquanto houver algo a continuar
                    if (e.code != "unreachable" || part.length() == 0L || (System.nanoTime() - lost) / 1_000_000 > patience || cancelled()) throw e
                    state("retry"); Thread.sleep(1_500); state("")
                }
            }
        } catch (e: BridgeException) {
            out.delete()
            throw if (e.code in setOf("bad_backup", "bad_password")) BridgeException("tampered", "O que chegou veio incompleto ou alterado e foi descartado") else e
        } catch (e: Throwable) { out.delete(); throw e } finally { part.delete() }
    }

    private fun attempt(t: Target, part: File, cancelled: () -> Boolean, progress: (Long, Long) -> Unit): Long = Socket().use { s ->
        val at = part.length()
        val mark = if (at > 0) digest(part, at) else ByteArray(32) // antes de ligar: quem envia só espera 3 s pelo pedido
        try { s.connect(InetSocketAddress(t.address, t.port), 8_000) } catch (_: IOException) { throw BridgeException("unreachable", "O outro aparelho não respondeu. Os dois precisam estar na mesma rede, com o código ainda na tela.") }
        s.soTimeout = 30_000
        val input = DataInputStream(s.getInputStream().buffered()); val o = DataOutputStream(s.getOutputStream())
        if (!ByteArray(4).also { input.readFully(it) }.contentEquals(HELLO)) throw BridgeException("bad_peer", "Quem respondeu não é o Quil")
        val nonce = ByteArray(16).also { input.readFully(it) }
        val more = resumes(t.key, nonce)
        if (!more) part.delete()
        if (more) {
            val ask = java.nio.ByteBuffer.allocate(40).putLong(at).put(mark).array()
            o.write(proof(t.key, "continua", nonce) + ask + proof(t.key, "daqui", nonce + ask))
        } else o.write(proof(t.key, "pedido", nonce))
        o.flush()
        s.soTimeout = 120_000 // ele confere o que já mandou
        val size = try { input.readLong() } catch (e: IOException) { if (part.length() > 0) throw e; throw BridgeException("refused", "O outro aparelho não aceitou este código") }
        if (size !in 1..MAX_BYTES) throw BridgeException("too_large", "Tamanho inesperado")
        val from = if (more) input.readLong() else 0
        if (from != 0L && from != part.length()) throw BridgeException("bad_peer", "Resposta inesperada do outro aparelho")
        if (part.absoluteFile.parentFile!!.freeBytes < size - from + 32L * 1024 * 1024) throw BridgeException("no_space", "Não há espaço para receber ${size / 1_048_576} MB")
        s.soTimeout = 30_000
        var got = from
        val sink = object : java.io.FilterOutputStream(java.io.FileOutputStream(part, from > 0)) {
            override fun write(b: ByteArray, off: Int, len: Int) {
                got += len
                if (got > size) throw BridgeException("bad_backup", "veio mais do que o anunciado")
                if (cancelled()) throw IOException("cancelado")
                this.out.write(b, off, len); progress(got, size)
            }
        }
        try { sink.use { ChunkedAead.decrypt(Framed(input), it, password(t.key, nonce)) } } catch (e: BridgeException) {
            // a cifra chama de "cortado" o que aqui é a conexão caindo: o que já foi autenticado vale
            if (e.message.orEmpty().contains("cortado") || e.code == "io_error") throw IOException("a conexão caiu") else throw e
        }
        if (got != size) throw BridgeException("bad_backup", "chegou incompleto")
        o.write(proof(t.key, "recebido", nonce)); o.flush()
        got
    }

    /** O leitor da cifra confere que nada sobra depois do último bloco; a conexão continua aberta para a confirmação, então o fim é marcado aqui. */
    private class Framed(private val input: DataInputStream) : java.io.InputStream() {
        private var header = 32; private var left = 0; private var last = false
        private val five = ByteArray(5); private var fivePos = 5
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (header > 0) return input.read(b, off, minOf(len, header)).also { if (it > 0) header -= it }
            if (left == 0 && fivePos == 5) { if (last) return -1; input.readFully(five); fivePos = 0; left = ((five[0].toInt() and 255) shl 24) or ((five[1].toInt() and 255) shl 16) or ((five[2].toInt() and 255) shl 8) or (five[3].toInt() and 255); last = five[4].toInt() == 1; if (left < 0) throw IOException("bloco inválido") }
            if (fivePos < 5) { val n = minOf(len, 5 - fivePos); five.copyInto(b, off, fivePos, fivePos + n); fivePos += n; return n }
            return input.read(b, off, minOf(len, left)).also { if (it > 0) left -= it }
        }
    }
}
