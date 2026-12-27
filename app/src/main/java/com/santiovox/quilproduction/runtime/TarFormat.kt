package com.santiovox.quilproduction.runtime

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Uma entrada de um arquivo tar. [type]: '0' arquivo, '5' pasta, '1'/'2' links (o Quil ignora links). */
class TarEntry(val name: String, val size: Long, val type: Char, val mtimeSeconds: Long) {
    val isDirectory get() = type == '5' || name.endsWith("/")
    val isFile get() = (type == '0' || type == '\u0000' || type == '7') && !name.endsWith("/")
}

/**
 * Lê o que sobra depois do fim do tar. É ali que gzip, bzip2 e xz comparam a soma de tudo: sem chegar ao fim do fluxo, um `.tar.gz` danificado passaria sem aviso.
 * O enchimento normal tem poucos KB; mais que [max] é um arquivo feito para gastar o aparelho.
 */
fun drainTar(rest: InputStream, max: Long = 256L shl 20, keepGoing: () -> Unit = {}) {
    val b = ByteArray(64 * 1024); var n = 0L
    while (true) { keepGoing(); val r = rest.read(b); if (r < 0) return; n += r; if (n > max) throw java.io.IOException("sobra dado demais depois do fim do tar") }
}

/**
 * Leitor de tar (ustar, com nomes longos GNU 'L' e cabeçalhos PAX 'x'). Leia o conteúdo de cada entrada com [read]
 * antes de chamar [next] de novo (o que não for lido é pulado).
 */
class TarReader(private val input: InputStream) {
    private var remaining = 0L
    private var padding = 0

    fun next(): TarEntry? {
        skipCurrent()
        var longName: String? = null
        var paxSize: Long? = null
        while (true) {
            val h = ByteArray(512)
            if (!fill(h)) return null
            if (h.all { it.toInt() == 0 }) return null
            verifyChecksum(h)
            val size = parseNumber(h, 124, 12)
            val type = h[156].toInt().toChar()
            when (type) {
                'L', 'K' -> {
                    val data = readMeta(size)
                    if (type == 'L') longName = String(data, Charsets.UTF_8).trimEnd('\u0000')
                    continue
                }
                'x', 'g' -> {
                    val pax = parsePax(readMeta(size))
                    if (type == 'x') {
                        pax["path"]?.let { longName = it }
                        paxSize = pax["size"]?.toLongOrNull()
                    }
                    continue
                }
            }
            val prefix = if (String(h, 257, 5, Charsets.US_ASCII) == "ustar") string(h, 345, 155) else ""
            val base = string(h, 0, 100)
            val name = longName ?: if (prefix.isNotEmpty()) "$prefix/$base" else base
            val realSize = paxSize ?: size
            remaining = if (type == '1' || type == '2' || type == '5') 0 else realSize
            padding = ((512 - remaining % 512) % 512).toInt()
            return TarEntry(name, remaining, type, parseNumber(h, 136, 12))
        }
    }

    fun read(buf: ByteArray): Int {
        if (remaining <= 0) return -1
        val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
        if (n < 0) throw EOFException("tar truncado")
        remaining -= n
        return n
    }

    private fun skipCurrent() {
        val buf = ByteArray(8192)
        while (remaining > 0) read(buf)
        var p = padding
        while (p > 0) {
            val n = input.read(buf, 0, minOf(p, buf.size))
            if (n < 0) break
            p -= n
        }
        padding = 0
    }

    private fun readMeta(size: Long): ByteArray {
        if (size < 0 || size > 1024 * 1024) throw IOException("cabeçalho tar grande demais")
        val data = ByteArray(size.toInt())
        if (size > 0 && !fill(data)) throw EOFException("tar truncado")
        val pad = ((512 - size % 512) % 512).toInt()
        if (pad > 0 && !fill(ByteArray(pad))) throw EOFException("tar truncado")
        return data
    }

    private fun fill(b: ByteArray): Boolean {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) {
                if (off == 0) return false
                throw EOFException("tar truncado")
            }
            off += n
        }
        return true
    }

    private fun verifyChecksum(h: ByteArray) {
        val stored = parseNumber(h, 148, 8)
        var sum = 0L
        for (i in h.indices) sum += if (i in 148 until 156) 32 else (h[i].toInt() and 0xFF)
        if (sum != stored) throw IOException("não é um tar válido (checksum)")
    }

    private fun string(h: ByteArray, off: Int, len: Int): String {
        var end = off
        while (end < off + len && h[end].toInt() != 0) end++
        return String(h, off, end - off, Charsets.UTF_8)
    }

    private fun parseNumber(h: ByteArray, off: Int, len: Int): Long {
        if (h[off].toInt() and 0x80 != 0) { // base 256 (GNU) para números grandes
            var v = (h[off].toInt() and 0x7F).toLong()
            for (i in off + 1 until off + len) v = (v shl 8) or (h[i].toInt() and 0xFF).toLong()
            return v
        }
        val s = String(h, off, len, Charsets.US_ASCII).trim { it == ' ' || it == '\u0000' }
        if (s.isEmpty()) return 0
        return s.toLongOrNull(8) ?: throw IOException("número inválido no tar")
    }

    private fun parsePax(data: ByteArray): Map<String, String> {
        val out = HashMap<String, String>()
        var i = 0
        while (i < data.size) {
            var sp = i
            while (sp < data.size && data[sp] != ' '.code.toByte()) sp++
            val len = String(data, i, sp - i, Charsets.US_ASCII).toIntOrNull() ?: break
            if (len <= 0 || i + len > data.size) break
            val record = String(data, sp + 1, i + len - sp - 2, Charsets.UTF_8)
            val eq = record.indexOf('=')
            if (eq > 0) out[record.substring(0, eq)] = record.substring(eq + 1)
            i += len
        }
        return out
    }
}

/** Escritor ustar (nomes longos pelo formato GNU 'L'). Chame [file]/[directory] e [close] no fim. */
class TarWriter(private val out: OutputStream) {
    fun directory(name: String, mtimeSeconds: Long) = header(name.trimEnd('/') + "/", 0, '5', mtimeSeconds)

    fun file(name: String, size: Long, mtimeSeconds: Long, content: InputStream) {
        header(name, size, '0', mtimeSeconds)
        val buf = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val n = content.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw IOException("arquivo mudou durante a compactação: $name")
            out.write(buf, 0, n)
            left -= n
        }
        pad(size)
    }

    fun close() {
        out.write(ByteArray(1024))
        out.flush()
    }

    private fun pad(size: Long) {
        val p = ((512 - size % 512) % 512).toInt()
        if (p > 0) out.write(ByteArray(p))
    }

    private fun header(name: String, size: Long, type: Char, mtime: Long) {
        val bytes = name.toByteArray(Charsets.UTF_8)
        if (bytes.size > 100) {
            val data = bytes + 0
            rawHeader("././@LongLink".toByteArray(), data.size.toLong(), 'L', 0)
            out.write(data)
            pad(data.size.toLong())
        }
        rawHeader(if (bytes.size > 100) bytes.copyOf(100) else bytes, size, type, mtime)
    }

    private fun rawHeader(name: ByteArray, size: Long, type: Char, mtime: Long) {
        val h = ByteArray(512)
        name.copyInto(h, 0, 0, minOf(name.size, 100))
        octal(h, 100, 8, if (type == '5') 493 else 420) // 0755 / 0644
        octal(h, 108, 8, 0)
        octal(h, 116, 8, 0)
        if (size >= 1L shl 33) { // acima de 8 GB: base 256
            h[124] = 0x80.toByte()
            var v = size
            for (i in 135 downTo 125) { h[i] = (v and 0xFF).toByte(); v = v ushr 8 }
        } else octal(h, 124, 12, size)
        octal(h, 136, 12, mtime.coerceAtLeast(0))
        h[156] = type.code.toByte()
        "ustar\u000000".toByteArray(Charsets.US_ASCII).copyInto(h, 257)
        for (i in 148 until 156) h[i] = 32
        var sum = 0L
        for (b in h) sum += b.toInt() and 0xFF
        val cs = sum.toString(8).padStart(6, '0')
        cs.toByteArray(Charsets.US_ASCII).copyInto(h, 148)
        h[154] = 0
        h[155] = 32
        out.write(h)
    }

    private fun octal(h: ByteArray, off: Int, len: Int, value: Long) {
        val s = value.toString(8).padStart(len - 1, '0')
        s.toByteArray(Charsets.US_ASCII).copyInto(h, off, 0, len - 1)
        h[off + len - 1] = 0
    }
}
