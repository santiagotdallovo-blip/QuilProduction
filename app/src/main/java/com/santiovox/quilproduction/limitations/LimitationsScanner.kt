package com.santiovox.quilproduction.limitations

import java.io.File
import java.io.RandomAccessFile

/**
 * Acha o relatório de limitações dentro de um app: `quil.limitations.json` na raiz do pacote, ou o bloco inerte
 * `<script type="application/quil-limitations+json">` do HTML de entrada. Nunca executa nada, e o arquivo original não é
 * alterado (a assinatura do pacote continua valendo).
 *
 * O HTML pode ter dezenas de MB (base64): a busca é por bytes, em blocos, sem carregar o arquivo inteiro.
 */
object LimitationsScanner {
    const val TYPE = "quil-limitations+json"
    const val FILE_NAME = "quil.limitations.json"
    private val NEEDLE = TYPE.toByteArray(Charsets.US_ASCII)
    private val TYPE_ATTR = Regex("""\btype\s*=\s*(["'])\s*application/quil-limitations\+json\s*\1""", RegexOption.IGNORE_CASE)
    private const val MAX_BLOCKS = 32

    private class TooLarge : Exception()
    private class Block(val text: String, val end: Long)

    /** Pacote: arquivo da raiz e/ou bloco do HTML de entrada. Duas fontes diferentes são ambíguas e ninguém entra. */
    fun scanBundle(dir: File, entry: String): LimitationsScan {
        val file = File(dir, FILE_NAME)
        val fromFile: LimitationsScan = when {
            !file.isFile -> LimitationsScan.Absent
            file.length() > LimitationLimits.MAX_REPORT_BYTES -> LimitationsScan.Invalid(
                FILE_NAME,
                "o arquivo tem ${file.length() / 1024} KiB (o limite é ${LimitationLimits.MAX_REPORT_BYTES / 1024} KiB); não foi lido, e o original continua intacto",
            )
            else -> LimitationsParser.parse(file.readText(Charsets.UTF_8), FILE_NAME)
        }
        val entryFile = File(dir, entry)
        val fromHtml = if (entryFile.isFile) scanHtml(entryFile, entry) else LimitationsScan.Absent
        return merge(fromFile, fromHtml)
    }

    /** Arquivo HTML único (ou o HTML de entrada de um pacote). */
    fun scanHtml(file: File, label: String = file.name): LimitationsScan {
        val texts = mutableListOf<String>()
        try {
            RandomAccessFile(file, "r").use { raf ->
                var from = 0L
                var guard = 0
                while (guard++ < MAX_BLOCKS * 4 && texts.size <= MAX_BLOCKS) {
                    val occ = indexOf(raf, from) ?: break
                    val block = extract(raf, occ)
                    if (block == null) { from = occ + 1; continue }
                    texts += block.text
                    from = maxOf(block.end, occ + 1)
                }
            }
        } catch (e: TooLarge) {
            return LimitationsScan.Invalid(
                "bloco $TYPE de $label",
                "o bloco passa de ${LimitationLimits.MAX_REPORT_BYTES / 1024} KiB ou não termina; não foi lido, e o original continua intacto",
            )
        }
        if (texts.isEmpty()) return LimitationsScan.Absent
        if (texts.size > MAX_BLOCKS) return LimitationsScan.Invalid("bloco $TYPE de $label", "blocos demais ($MAX_BLOCKS no máximo)")
        val scans = texts.map { LimitationsParser.parse(it, "bloco $TYPE de $label") }
        scans.firstOrNull { it is LimitationsScan.Invalid }?.let { return it }
        val reports = scans.filterIsInstance<LimitationsScan.Found>()
        if (reports.map { it.report.sha256 }.toSet().size > 1) {
            return LimitationsScan.Invalid("bloco $TYPE de $label", "há mais de um bloco com conteúdo diferente; nenhum foi aceito (duplicidade ambígua)")
        }
        return reports.first()
    }

    /** Texto em memória (testes e entradas pequenas). */
    fun scanText(html: String, tmp: File): LimitationsScan {
        tmp.writeText(html, Charsets.UTF_8)
        return scanHtml(tmp)
    }

    private fun merge(a: LimitationsScan, b: LimitationsScan): LimitationsScan = when {
        a is LimitationsScan.Absent -> b
        b is LimitationsScan.Absent -> a
        a is LimitationsScan.Invalid -> a
        b is LimitationsScan.Invalid -> b
        a is LimitationsScan.Found && b is LimitationsScan.Found ->
            if (a.report.sha256 == b.report.sha256) a
            else LimitationsScan.Invalid(FILE_NAME, "o pacote traz $FILE_NAME e um bloco no HTML com conteúdo diferente; nenhum foi aceito (duplicidade ambígua)")
        else -> a
    }

    // ---------------------------------------------------------------- busca por bytes

    private fun indexOf(raf: RandomAccessFile, from: Long): Long? {
        val chunk = ByteArray(256 * 1024)
        val length = raf.length()
        var pos = from
        while (pos < length) {
            val n = minOf(chunk.size.toLong(), length - pos).toInt()
            raf.seek(pos)
            raf.readFully(chunk, 0, n)
            val idx = find(chunk, n)
            if (idx >= 0) return pos + idx
            if (pos + n >= length) return null
            pos += n - (NEEDLE.size - 1)
        }
        return null
    }

    private fun find(buf: ByteArray, n: Int): Int {
        outer@ for (i in 0..(n - NEEDLE.size)) {
            for (j in NEEDLE.indices) {
                var b = buf[i + j].toInt() and 0xFF
                if (b in 'A'.code..'Z'.code) b += 32
                if (b != NEEDLE[j].toInt()) continue@outer
            }
            return i
        }
        return -1
    }

    /** O texto do bloco se a ocorrência está mesmo dentro de uma tag `<script type="application/quil-limitations+json">`. */
    private fun extract(raf: RandomAccessFile, occ: Long): Block? {
        val back = 4096L
        val start = maxOf(0L, occ - back)
        val want = (occ - start) + LimitationLimits.MAX_REPORT_BYTES + 8192L
        val size = minOf(want, raf.length() - start).toInt()
        val bytes = ByteArray(size)
        raf.seek(start)
        raf.readFully(bytes)
        // ISO-8859-1: 1 byte = 1 char, então os índices coincidem com os bytes do arquivo
        val text = String(bytes, Charsets.ISO_8859_1)
        val o = (occ - start).toInt()
        val lt = text.lastIndexOf("<script", o, ignoreCase = true)
        if (lt < 0) return null
        val gt = text.indexOf('>', lt)
        if (gt < 0 || gt < o) return null
        if (!TYPE_ATTR.containsMatchIn(text.substring(lt, gt + 1))) return null
        val end = text.indexOf("</script", gt + 1, ignoreCase = true)
        if (end < 0 || end - (gt + 1) > LimitationLimits.MAX_REPORT_BYTES) throw TooLarge()
        val raw = text.substring(gt + 1, end).toByteArray(Charsets.ISO_8859_1)
        return Block(String(raw, Charsets.UTF_8), start + end)
    }
}
