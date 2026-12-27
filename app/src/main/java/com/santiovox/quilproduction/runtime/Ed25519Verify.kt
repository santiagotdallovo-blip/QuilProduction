package com.santiovox.quilproduction.runtime

import com.jcraft.jsch.SignatureEdDSA
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest

/**
 * Verificação de assinaturas Ed25519 (RFC 8032, seção 5.1.7), em Kotlin puro, para o JSch conferir servidores que só
 * têm chave `ssh-ed25519` (o padrão do OpenSSH atual). O Android não traz EdDSA para o JSch usar e trazer o Bouncy
 * Castle inteiro só para isto não vale. Só VERIFICA (chave do servidor); as chaves do usuário geradas pelo Quil são ECDSA.
 */
class Ed25519Verify : SignatureEdDSA {
    private var publicKey: ByteArray? = null
    private val message = ByteArrayOutputStream()

    override fun init() = message.reset()
    override fun setPubKey(y_arr: ByteArray) { publicKey = y_arr.copyOf() }
    override fun setPrvKey(bytes: ByteArray) = throw UnsupportedOperationException("Ed25519 do Quil só verifica")
    override fun update(H: ByteArray) = message.write(H)
    override fun sign(): ByteArray = throw UnsupportedOperationException("Ed25519 do Quil só verifica")

    override fun verify(sig: ByteArray): Boolean {
        val raw = if (sig.size == 64) sig else unwrap(sig) ?: return false
        return Ed25519.verify(publicKey ?: return false, message.toByteArray(), raw)
    }

    /** "string ssh-ed25519, string assinatura" -> assinatura. */
    private fun unwrap(blob: ByteArray): ByteArray? = runCatching {
        fun int(at: Int) = ((blob[at].toInt() and 0xff) shl 24) or ((blob[at + 1].toInt() and 0xff) shl 16) or ((blob[at + 2].toInt() and 0xff) shl 8) or (blob[at + 3].toInt() and 0xff)
        val n = int(0)
        if (String(blob, 4, n, Charsets.US_ASCII) != "ssh-ed25519") return null
        val m = int(4 + n)
        blob.copyOfRange(8 + n, 8 + n + m).takeIf { it.size == 64 }
    }.getOrNull()
}

/** Aritmética da curva Edwards25519 com BigInteger (coordenadas estendidas). Lento mas simples: uma verificação por conexão. */
object Ed25519 {
    private val TWO: BigInteger = BigInteger.valueOf(2)
    private val P: BigInteger = TWO.pow(255) - BigInteger.valueOf(19)
    private val L: BigInteger = TWO.pow(252) + BigInteger("27742317777372353535851937790883648493")
    private val D: BigInteger = BigInteger.valueOf(-121665).mod(P) * BigInteger.valueOf(121666).modInverse(P) % P
    private val D2: BigInteger = D * TWO % P
    private val SQRT_M1: BigInteger = TWO.modPow((P - BigInteger.ONE) / BigInteger.valueOf(4), P)

    /** Ponto (X:Y:Z:T), x = X/Z, y = Y/Z, x*y = T/Z. */
    private class Pt(val x: BigInteger, val y: BigInteger, val z: BigInteger, val t: BigInteger)

    private val ZERO = Pt(BigInteger.ZERO, BigInteger.ONE, BigInteger.ONE, BigInteger.ZERO)
    private val BASE: Pt = run {
        val y = BigInteger.valueOf(4) * BigInteger.valueOf(5).modInverse(P) % P
        val x = recoverX(y, 0) ?: error("ponto base")
        Pt(x, y, BigInteger.ONE, x * y % P)
    }

    private fun add(a: Pt, b: Pt): Pt {
        val aa = (a.y - a.x) * (b.y - b.x) % P
        val bb = (a.y + a.x) * (b.y + b.x) % P
        val cc = a.t * D2 % P * b.t % P
        val dd = a.z * TWO % P * b.z % P
        val e = bb - aa
        val f = dd - cc
        val g = dd + cc
        val h = bb + aa
        return Pt(e * f % P, g * h % P, f * g % P, e * h % P)
    }

    private fun mul(s: BigInteger, p: Pt): Pt {
        var q = ZERO
        for (i in s.bitLength() - 1 downTo 0) {
            q = add(q, q)
            if (s.testBit(i)) q = add(q, p)
        }
        return q
    }

    private fun recoverX(y: BigInteger, sign: Int): BigInteger? {
        if (y >= P) return null
        val y2 = y * y % P
        val u = (y2 - BigInteger.ONE).mod(P)
        val v = (D * y2 + BigInteger.ONE) % P
        val v3 = v.modPow(BigInteger.valueOf(3), P)
        val v7 = v3 * v3 % P * v % P
        var x = u * v3 % P * (u * v7 % P).modPow((P - BigInteger.valueOf(5)) / BigInteger.valueOf(8), P) % P
        val vx2 = v * x % P * x % P
        when {
            vx2 == u -> Unit
            vx2 == (P - u) % P -> x = x * SQRT_M1 % P
            else -> return null
        }
        if (x.signum() == 0 && sign == 1) return null
        if (x.testBit(0) != (sign == 1)) x = P - x
        return x
    }

    private fun decode(b: ByteArray): Pt? {
        if (b.size != 32) return null
        val sign = (b[31].toInt() shr 7) and 1
        val le = b.copyOf().also { it[31] = (it[31].toInt() and 0x7f).toByte() }
        val y = BigInteger(1, le.reversedArray())
        val x = recoverX(y, sign) ?: return null
        return Pt(x, y, BigInteger.ONE, x * y % P)
    }

    private fun scalar(b: ByteArray) = BigInteger(1, b.reversedArray())

    private fun equal(a: Pt, b: Pt): Boolean =
        (a.x * b.z - b.x * a.z).mod(P).signum() == 0 && (a.y * b.z - b.y * a.z).mod(P).signum() == 0

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val a = decode(publicKey) ?: return false
        val rBytes = signature.copyOfRange(0, 32)
        val r = decode(rBytes) ?: return false
        val s = scalar(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val h = MessageDigest.getInstance("SHA-512").run { update(rBytes); update(publicKey); update(message); digest() }
        val k = scalar(h).mod(L)
        // [S]B == R + [k]A
        return equal(mul(s, BASE), add(r, mul(k, a)))
    }
}
