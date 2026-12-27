package com.santiovox.quilproduction.runtime

import java.util.ArrayDeque

/** Limita quantas vezes algo pode acontecer numa janela de tempo (ex.: 10 notificações por minuto). */
class RateLimiter(
    private val max: Int,
    private val windowMs: Long,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val stamps = ArrayDeque<Long>()

    @Synchronized
    fun tryAcquire(): Boolean {
        val now = clock()
        while (true) {
            val oldest: Long = stamps.peekFirst() ?: break
            if (now - oldest < windowMs) break
            stamps.pollFirst()
        }
        if (stamps.size >= max) return false
        stamps.addLast(now)
        return true
    }
}

/**
 * O `ZipFile` do Java e o do commons-compress descomprimem sem comparar a soma guardada no zip: um byte trocado num item sem compressão passaria sem aviso.
 * Este fluxo compara ao chegar ao fim. [crc] negativo = o zip não a informa.
 */
class CrcCheckedStream(source: java.io.InputStream, private val crc: Long, private val name: String) : java.io.FilterInputStream(source) {
    private val sum = java.util.zip.CRC32(); private var over = false
    override fun read(): Int { val b = super.read(); if (b < 0) finish() else sum.update(b); return b }
    override fun read(b: ByteArray, off: Int, len: Int): Int { val n = super.read(b, off, len); if (n < 0) finish() else sum.update(b, off, n); return n }
    override fun skip(n: Long): Long { val b = ByteArray(minOf(n, 8192L).toInt().coerceAtLeast(1)); return read(b, 0, minOf(n, b.size.toLong()).toInt()).coerceAtLeast(0).toLong() }
    override fun markSupported() = false
    private fun finish() { if (over) return; over = true; if (crc >= 0 && sum.value != crc) throw java.util.zip.ZipException("«${name.takeLast(80)}» está danificado: a soma não confere") }
}

object SafeNames {
    /** Nome de arquivo seguro: sem separadores, sem controle, sem pontos no começo, no máximo 120 caracteres. */
    fun fileName(raw: String?, fallback: String = "arquivo"): String {
        val cleaned = (raw ?: "")
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_")
            .trim().trimStart('.').trim()
            .take(120)
        return cleaned.ifEmpty { fallback }
    }
}
