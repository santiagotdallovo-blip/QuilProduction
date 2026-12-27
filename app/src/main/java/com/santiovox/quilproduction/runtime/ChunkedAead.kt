package com.santiovox.quilproduction.runtime

import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cifragem por senha em blocos (para arquivos grandes sem guardar tudo na memória):
 * `QBK1` + sal(16) + iterações(4) + prefixo do nonce(8) + blocos `tamanho(4) | final(1) | AES-GCM(bloco)`.
 * Cada bloco tem nonce = prefixo + contador e autentica a marca "final": cortar, reordenar ou juntar blocos falha.
 */
object ChunkedAead {
    private val MAGIC = "QBK1".toByteArray()
    private const val CHUNK = 1024 * 1024
    private const val TAG = 16
    const val DEFAULT_ITERATIONS = 310_000

    private fun key(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    private fun nonce(prefix: ByteArray, counter: Int) = prefix + byteArrayOf(
        (counter ushr 24).toByte(), (counter ushr 16).toByte(), (counter ushr 8).toByte(), counter.toByte(),
    )

    private fun writeInt(o: OutputStream, v: Int) = o.write(byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte()))

    fun encrypt(input: InputStream, output: OutputStream, password: CharArray, iterations: Int = DEFAULT_ITERATIONS) {
        val random = SecureRandom()
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val prefix = ByteArray(8).also { random.nextBytes(it) }
        val key = key(password, salt, iterations)
        output.write(MAGIC)
        output.write(salt)
        writeInt(output, iterations)
        output.write(prefix)
        var buf = ByteArray(CHUNK)
        var next = ByteArray(CHUNK)
        var len = fill(input, buf)
        var counter = 0
        while (true) {
            val nextLen = if (len == CHUNK) fill(input, next) else 0
            val last = nextLen == 0
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(prefix, counter)))
            c.updateAAD(byteArrayOf(if (last) 1 else 0))
            val sealed = c.doFinal(buf, 0, len)
            writeInt(output, sealed.size)
            output.write(if (last) 1 else 0)
            output.write(sealed)
            if (last) break
            val t = buf; buf = next; next = t; len = nextLen
            counter++
        }
        output.flush()
    }

    fun decrypt(input: InputStream, output: OutputStream, password: CharArray) {
        val data = DataInputStream(input)
        try {
            val magic = ByteArray(4).also { data.readFully(it) }
            if (!magic.contentEquals(MAGIC)) throw BridgeException("bad_backup", "Não é um backup do Quil")
            val salt = ByteArray(16).also { data.readFully(it) }
            val iterations = data.readInt()
            if (iterations !in 1_000..10_000_000) throw BridgeException("bad_backup", "Cabeçalho inválido")
            val prefix = ByteArray(8).also { data.readFully(it) }
            val key = key(password, salt, iterations)
            var counter = 0
            while (true) {
                val size = data.readInt()
                if (size < TAG || size > CHUNK + TAG) throw BridgeException("bad_backup", "Bloco inválido")
                val flag = data.readUnsignedByte()
                val sealed = ByteArray(size).also { data.readFully(it) }
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(prefix, counter)))
                c.updateAAD(byteArrayOf(flag.toByte()))
                val plain = try {
                    c.doFinal(sealed)
                } catch (_: AEADBadTagException) {
                    throw BridgeException("bad_password", "Senha errada ou arquivo alterado")
                }
                output.write(plain)
                if (flag == 1) break
                counter++
            }
            if (data.read() != -1) throw BridgeException("bad_backup", "Há dados sobrando depois do fim")
            output.flush()
        } catch (_: EOFException) {
            throw BridgeException("bad_backup", "Backup incompleto (cortado)")
        } catch (e: BridgeException) {
            throw e
        } catch (e: IOException) {
            throw BridgeException("io_error", e.message?.take(160) ?: "Erro de leitura")
        }
    }

    private fun fill(input: InputStream, b: ByteArray): Int {
        var off = 0
        while (off < b.size) {
            val n = input.read(b, off, b.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    /** true se o arquivo começa com a marca de backup cifrado. */
    fun isEncrypted(head: ByteArray) = head.size >= 4 && head.copyOf(4).contentEquals(MAGIC)
}
