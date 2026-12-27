package com.santiovox.quilproduction.importer

import java.io.File

/** Uma página sem manifesto é um site antigo? Só diz sim com marcas de época: uma página nova que esqueceu o viewport não muda de comportamento. */
object LegacySite {
    const val NOTICE = "site antigo: abre na largura de um computador, com zoom, e com as funções de navegador que já não existem (WebSQL, ActiveX de texto, Flash pelo Ruffle)"

    private val VIEWPORT = Regex("<meta[^>]+name\\s*=\\s*[\"']?viewport", RegexOption.IGNORE_CASE)
    private val MARKS = listOf(
        "<frameset", "<font[\\s>]", "<center>", "\\sbgcolor\\s*=", "<marquee", "<blink", "<applet", "<layer[\\s>]", "classid\\s*=", "application/x-shockwave-flash",
        "<!doctype html public", "language\\s*=\\s*[\"']?(javascript|vbscript|jscript)", "document\\.(all|layers)\\b", "ActiveXObject", "attachEvent", "openDatabase\\s*\\(",
        "<table[^>]+(cellpadding|cellspacing)", "(cordova|phonegap)[\\w.-]*\\.js", "applicationCache", "<html[^>]+manifest\\s*=",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }

    /** APIs que o navegador retirou: precisam do modo antigo mesmo numa página com viewport. */
    private val REMOVED = Regex("openDatabase\\s*\\(|ActiveXObject|(cordova|phonegap)[\\w.-]*\\.js|DOMNodeInserted|DOMSubtreeModified|applicationCache", RegexOption.IGNORE_CASE)

    fun looksOld(html: String): Boolean = if (VIEWPORT.containsMatchIn(html)) REMOVED.containsMatchIn(html) else MARKS.any { it.containsMatchIn(html) }

    fun looksOld(f: File): Boolean = f.inputStream().use { looksOld(String(it.readNBytesCompat(512 * 1024), Charsets.ISO_8859_1)) }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (out.size() < max) { val n = read(buf, 0, minOf(buf.size, max - out.size())); if (n < 0) break; out.write(buf, 0, n) }
        return out.toByteArray()
    }
}
