package com.santiovox.quilproduction.importer

import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.util.concurrent.ConcurrentHashMap

object Utf8 {
    fun isValid(file: File): Boolean {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val inBuf = ByteBuffer.allocate(64 * 1024)
        val outBuf = CharBuffer.allocate(64 * 1024)
        file.inputStream().channel.use { ch ->
            while (true) {
                val n = ch.read(inBuf)
                inBuf.flip()
                val r = decoder.decode(inBuf, outBuf, n < 0)
                if (r.isError) return false
                outBuf.clear()
                inBuf.compact()
                if (n < 0) break
            }
            return !decoder.flush(outBuf).isError
        }
    }

    private val known = ConcurrentHashMap<String, Boolean>()
    private const val MAX_CHECKED = 4L * 1024 * 1024

    /** O mesmo, lembrando o resultado: num site antigo cada página pode estar numa codificação, e isto é conferido ao servir. */
    fun isValidCached(file: File): Boolean {
        if (file.length() > MAX_CHECKED) return true
        if (known.size > 2000) known.clear()
        return known.getOrPut("${file.path}|${file.lastModified()}|${file.length()}") { runCatching { isValid(file) }.getOrDefault(true) }
    }
}
