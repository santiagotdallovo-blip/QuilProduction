package com.santiovox.quilproduction.runtime

import java.io.File
import java.io.RandomAccessFile

/**
 * Percorre só os cabeçalhos de um RAR (4 e 5), sem descompactar nada, para saber duas coisas que o libarchive não conta direito: se o arquivo foi
 * cortado (ele trata o fim antes da hora como fim normal, e sairiam arquivos a menos sem nenhum aviso) e se há senha (ele tenta abrir o conteúdo
 * cifrado e acusa «dados inválidos»). Formato: https://www.rarlab.com/technote.htm (RAR 5) e o unrar.txt do RAR 4.
 */
internal object RarShape {
    class Shape(val encrypted: Boolean, val truncated: Boolean)
    private class Cut : Exception()
    private const val MAX_BLOCKS = 2_000_000

    /** null: não começa como RAR (por exemplo, um executável com RAR dentro). */
    fun of(file: File): Shape? = RandomAccessFile(file, "r").use { f ->
        val h = ByteArray(8); val n = f.read(h)
        if (n < 7 || String(h, 0, 4, Charsets.ISO_8859_1) != "Rar!" || h[4] != 0x1A.toByte() || h[5] != 7.toByte()) return null
        when { h[6] == 0.toByte() -> four(f); n == 8 && h[6] == 1.toByte() && h[7] == 0.toByte() -> five(f); else -> null }
    }

    /** Todas as partes. Lança com a explicação; não faz nada se estiver tudo certo ou se não for RAR. */
    fun check(volumes: List<File>) {
        val all = volumes.map { it to (of(it) ?: return) }
        if (all.any { it.second.encrypted }) throw BridgeException("unsupported_encryption", "RAR com senha: o leitor livre do Quil (libarchive) não abre RAR cifrado. Descompacte-o num programa de RAR, ou refaça como .7z ou .zip com senha, que o Quil abre")
        all.firstOrNull { it.second.truncated }?.let { throw BridgeException("bad_archive", if (volumes.size > 1) "A parte «${it.first.name}» está incompleta: copie-a de novo" else "O arquivo está incompleto: o fim dele não chegou") }
    }

    private fun four(f: RandomAccessFile): Shape {
        val end = f.length(); var at = 7L; var locked = false; val h = ByteArray(40)
        repeat(MAX_BLOCKS) {
            if (at == end) return Shape(locked, false) // versões antigas não escrevem o bloco de fim
            if (end - at < 7) return Shape(locked, !zeros(f, at, end))
            f.seek(at); val got = f.read(h)
            fun u(i: Int) = h[i].toInt() and 0xFF
            fun u4(i: Int) = u(i).toLong() or (u(i + 1).toLong() shl 8) or (u(i + 2).toLong() shl 16) or (u(i + 3).toLong() shl 24)
            val type = u(2); val flags = u(3) or (u(4) shl 8); val size = u(5) or (u(6) shl 8)
            if (type !in 0x72..0x7B || size < 7) return Shape(locked, !zeros(f, at, end))
            if (type == 0x73 && flags and 0x80 != 0) return Shape(true, false) // até os nomes estão cifrados
            if (type == 0x7B) return Shape(locked, false)
            var data = 0L
            if (type == 0x74 || type == 0x7A) { if (got < 40) return Shape(locked, true); if (type == 0x74 && flags and 4 != 0) locked = true; data = u4(7); if (flags and 0x100 != 0) data += u4(32) shl 32 }
            else if (flags and 0x8000 != 0) { if (got < 11) return Shape(locked, true); data = u4(7) }
            if (data < 0 || at + size + data > end) return Shape(locked, true)
            at += size + data
        }
        return Shape(locked, false)
    }

    private fun five(f: RandomAccessFile): Shape {
        val end = f.length(); var at = 8L; var locked = false
        try {
            repeat(MAX_BLOCKS) {
                if (at >= end) throw Cut() // o RAR 5 sempre termina com o bloco de fim
                f.seek(at + 4)
                val first = ByteArray(3); val got = f.read(first); var size = 0L; var len = 0
                while (true) { if (len >= got) throw Cut(); val b = first[len].toInt(); size = size or ((b and 0x7F).toLong() shl (7 * len)); len++; if (b and 0x80 == 0) break; if (len == 3) return Shape(locked, false) }
                if (size == 0L || size > 2L shl 20) return Shape(locked, false) // estragado, não cortado: o libarchive explica melhor
                val body = at + 4 + len; if (body + size > end) throw Cut()
                val h = ByteArray(size.toInt()); f.seek(body); f.readFully(h); var i = 0
                fun v(): Long { var r = 0L; var s = 0; while (i < h.size && s < 63) { val b = h[i++].toInt(); r = r or ((b and 0x7F).toLong() shl s); if (b and 0x80 == 0) return r; s += 7 }; return -1 }
                val type = v(); val flags = v(); val extra = if (flags and 1L != 0L) v() else 0L; val data = if (flags and 2L != 0L) v() else 0L
                if (type < 0 || flags < 0 || extra < 0 || data < 0 || extra > h.size) return Shape(locked, false)
                if (type == 4L) return Shape(true, false) // cabeçalhos cifrados
                if (type == 5L) return Shape(locked, false)
                if (type == 2L && extra > 0) { i = h.size - extra.toInt(); while (i < h.size) { val n = v(); val from = i; val kind = v(); if (n <= 0 || kind < 0 || from + n > h.size) break; if (kind == 1L) locked = true; i = (from + n).toInt() } }
                if (data > end - body - size) throw Cut()
                at = body + size + data
            }
        } catch (_: Cut) { return Shape(locked, true) }
        return Shape(locked, false)
    }

    /** Alguns programas completam o arquivo com zeros. */
    private fun zeros(f: RandomAccessFile, from: Long, end: Long): Boolean { f.seek(from); val b = ByteArray(minOf(4096L, end - from).toInt()); f.readFully(b); return b.all { it == 0.toByte() } }
}
