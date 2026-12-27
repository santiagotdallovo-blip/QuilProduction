package com.santiovox.quilproduction.runtime

import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Leitura do zip com senha AES (WinZip AE-1 e AE-2: o que o 7-Zip, o WinRAR e o WinZip gravam). Chaves por PBKDF2-SHA1, AES em modo contador
 * com contador em ordem inversa (por isso não serve o CTR do Android) e HMAC-SHA1 de 10 bytes no fim, conferido antes de dizer que acabou.
 */
internal class ZipAes private constructor(private val strength: Int, private val method: Int) {
    fun open(raw: InputStream, size: Long, password: String): InputStream {
        val saltLen = 4 + strength * 4; val keyLen = 8 + strength * 8; val i = DataInputStream(raw)
        val salt = ByteArray(saltLen).also { i.readFully(it) }; val check = ByteArray(2).also { i.readFully(it) }
        val all = pbkdf2(password, salt, keyLen * 2 + 2)
        if (all[keyLen * 2] != check[0] || all[keyLen * 2 + 1] != check[1]) throw BridgeException("password", "Senha incorreta")
        val body = Body(i, size - saltLen - 2 - 10, all.copyOf(keyLen), all.copyOfRange(keyLen, keyLen * 2)); if (size - saltLen - 12 < 0) throw IOException("entrada curta demais")
        return when (method) { 0 -> body; 8 -> object : InflaterInputStream(body, Inflater(true), 32 * 1024) { override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n < 0) body.finish(); return n }; override fun close() { inf.end(); super.close() } }; else -> throw BridgeException("unsupported_format", "Método de compressão $method dentro do zip") }
    }

    /** As senhas do zip são bytes; a do Java aceita só ASCII em alguns aparelhos, então o PBKDF2 é feito aqui sobre UTF-8. */
    private fun pbkdf2(password: String, salt: ByteArray, len: Int): ByteArray {
        if (password.all { it.code in 1..127 }) return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(PBEKeySpec(password.toCharArray(), salt, 1000, len * 8)).encoded
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(password.toByteArray(Charsets.UTF_8), "HmacSHA1")) }; val out = ByteArray(len); var at = 0; var block = 1
        while (at < len) { mac.update(salt); var u = mac.doFinal(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte())); val t = u.copyOf(); repeat(999) { u = mac.doFinal(u); for (k in t.indices) t[k] = (t[k].toInt() xor u[k].toInt()).toByte() }; val n = minOf(t.size, len - at); t.copyInto(out, at, 0, n); at += n; block++ }
        return out
    }

    private class Body(private val raw: DataInputStream, private var left: Long, key: ByteArray, macKey: ByteArray) : FilterInputStream(raw) {
        private val aes = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES")) }
        private val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(macKey, "HmacSHA1")) }
        private val counters = ByteArray(16 * 512); private var stream = ByteArray(0); private var at = 0; private var count = 0L; private var finished = false

        private fun refill() { for (b in 0 until 512) { count++; for (k in 0 until 8) counters[b * 16 + k] = (count ushr (8 * k)).toByte() }; stream = aes.doFinal(counters); at = 0 }
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left <= 0) { finish(); return -1 }
            val n = raw.read(b, off, minOf(len.toLong(), left).toInt()); if (n < 0) throw IOException("dados cifrados incompletos")
            mac.update(b, off, n); left -= n
            for (k in 0 until n) { if (at >= stream.size) refill(); b[off + k] = (b[off + k].toInt() xor stream[at++].toInt()).toByte() }
            return n
        }
        fun finish() {
            if (finished) return; finished = true
            while (left > 0) { val t = ByteArray(minOf(8192L, left).toInt()); raw.readFully(t); mac.update(t); left -= t.size }
            val want = ByteArray(10).also { raw.readFully(it) }; if (!java.security.MessageDigest.isEqual(want, mac.doFinal().copyOf(10))) throw IOException("a verificação da entrada cifrada falhou")
        }
        override fun available() = 0
        override fun markSupported() = false
    }

    companion object {
        /** null: a entrada não usa AES. */
        fun of(e: ZipArchiveEntry): ZipAes? {
            if (e.method != 99) return null
            val x = e.localFileDataExtra?.let { find(it) } ?: e.centralDirectoryExtra?.let { find(it) } ?: throw IOException("entrada AES sem cabeçalho")
            val strength = x[4].toInt(); if (strength !in 1..3) throw IOException("força AES desconhecida")
            return ZipAes(strength, (x[5].toInt() and 0xFF) or ((x[6].toInt() and 0xFF) shl 8))
        }

        private fun find(extra: ByteArray): ByteArray? {
            val i = DataInputStream(ByteArrayInputStream(extra))
            fun le(): Int { val a = i.readUnsignedByte(); return a or (i.readUnsignedByte() shl 8) }
            while (i.available() >= 4) { val id = le(); val n = le(); if (n > i.available()) return null; val d = ByteArray(n).also { i.readFully(it) }; if (id == 0x9901 && n >= 7) return d }
            return null
        }
    }
}
