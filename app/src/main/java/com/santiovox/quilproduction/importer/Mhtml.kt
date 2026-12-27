package com.santiovox.quilproduction.importer

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64

/**
 * Página salva em .mht/.mhtml (Internet Explorer, Chrome, Edge) → uma pasta comum: `index.html` e os arquivos que ela usa, com os endereços
 * trocados pelos locais. Só reescreve texto; nada é executado nem baixado.
 */
object Mhtml {
    private class Part(val type: String, val charset: String, val location: String, val cid: String, val body: ByteArray)

    fun unpack(source: File, dest: File): Int {
        val text = String(source.readBytes(), Charsets.ISO_8859_1) // um byte por caractere: o corpo binário não se perde
        val (head, start) = headers(text, 0)
        val boundary = param(head["content-type"].orEmpty(), "boundary") ?: throw ImportException("Página MHTML sem separador: o arquivo está incompleto.")
        val parts = parts(text, start, boundary)
        val main = parts.firstOrNull { it.type == "text/html" } ?: throw ImportException("A página MHTML não tem HTML dentro.")
        dest.mkdirs()
        val names = LinkedHashMap<Part, String>()
        parts.forEachIndexed { i, p -> names[p] = if (p === main) "index.html" else "arquivos/$i${extension(p)}" }
        // endereço original (e o mesmo com &amp;) e cid: → nome local; os mais compridos primeiro, para um não cortar o outro
        val map = names.flatMap { (p, n) ->
            listOf(p.location, p.location.replace("&", "&amp;"), if (p.cid.isEmpty()) "" else "cid:${p.cid}").filter { it.length > 3 && p !== main }.distinct().map { it to n }
        }.sortedByDescending { it.first.length }
        for ((p, n) in names) {
            val out = File(dest, n).apply { parentFile?.mkdirs() }
            if (p.type !in setOf("text/html", "text/css", "image/svg+xml")) { out.writeBytes(p.body); continue }
            var s = String(p.body, runCatching { charset(p.charset.ifEmpty { "UTF-8" }) }.getOrDefault(Charsets.UTF_8))
            val up = if (n.startsWith("arquivos/")) "../" else ""
            for ((from, to) in map) s = s.replace(from, up + to)
            if (p === main) {
                s = s.replace(Regex("<meta[^>]+charset=[^>]*>", RegexOption.IGNORE_CASE), "").replace(Regex("<base\\s[^>]*>", RegexOption.IGNORE_CASE), "")
                s = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(s)?.let { m -> s.replaceRange(m.range, m.value + "<meta charset=\"utf-8\">") } ?: "<!doctype html><meta charset=\"utf-8\">$s"
            }
            out.writeText(s, Charsets.UTF_8)
        }
        return parts.size
    }

    private fun parts(text: String, start: Int, boundary: String): List<Part> {
        val out = mutableListOf<Part>()
        val mark = "--$boundary"
        var at = text.indexOf(mark, start)
        while (at >= 0 && out.size < 5000) {
            at += mark.length
            if (text.startsWith("--", at)) break
            val (h, body) = headers(text, text.indexOf('\n', at).let { if (it < 0) text.length else it + 1 })
            val next = text.indexOf("\n$mark", maxOf(0, body - 1)).let { if (it < 0) text.length else it }
            val raw = text.substring(minOf(body, next), next).removeSuffix("\r")
            val type = h["content-type"].orEmpty()
            val bytes = when (h["content-transfer-encoding"].orEmpty().trim().lowercase()) {
                "base64" -> Base64.getMimeDecoder().decode(raw)
                "quoted-printable" -> quoted(raw)
                else -> raw.toByteArray(Charsets.ISO_8859_1)
            }
            out += Part(type.substringBefore(';').trim().lowercase(), param(type, "charset").orEmpty(), h["content-location"].orEmpty().trim(), h["content-id"].orEmpty().trim().removeSurrounding("<", ">"), bytes)
            at = if (next >= text.length) -1 else next + 1
        }
        return out
    }

    /** Cabeçalhos (com linhas continuadas) a partir de [at]; devolve também onde começa o corpo. */
    private fun headers(text: String, at: Int): Pair<Map<String, String>, Int> {
        val map = HashMap<String, String>()
        var last = ""
        var i = at
        while (i < text.length) {
            val end = text.indexOf('\n', i).let { if (it < 0) text.length else it }
            val line = text.substring(i, end).trimEnd('\r')
            i = end + 1
            if (line.isEmpty()) break
            if (line[0] == ' ' || line[0] == '\t') map[last] = map[last].orEmpty() + " " + line.trim()
            else { last = line.substringBefore(':').trim().lowercase(); map[last] = line.substringAfter(':', "").trim() }
        }
        return map to i
    }

    private fun param(header: String, name: String): String? =
        Regex("""$name\s*=\s*(?:"([^"]*)"|([^;\s]+))""", RegexOption.IGNORE_CASE).find(header)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }

    internal fun quoted(s: String): ByteArray {
        val out = ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '=') { out.write(c.code); i++; continue }
            if (s.startsWith("\r\n", i + 1)) { i += 3; continue }
            if (s.startsWith("\n", i + 1)) { i += 2; continue }
            val v = if (i + 2 < s.length + 0 && i + 3 <= s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
            if (v == null) { out.write('='.code); i++ } else { out.write(v); i += 3 }
        }
        return out.toByteArray()
    }

    private fun extension(p: Part): String {
        val fromUrl = p.location.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        val byType = mapOf("text/css" to "css", "image/png" to "png", "image/jpeg" to "jpg", "image/gif" to "gif", "image/webp" to "webp", "image/svg+xml" to "svg", "text/html" to "html",
            "text/javascript" to "js", "application/javascript" to "js", "font/woff2" to "woff2", "font/woff" to "woff", "image/bmp" to "bmp", "image/x-icon" to "ico")[p.type]
        return (byType ?: fromUrl.takeIf { it.matches(Regex("[a-z0-9]{1,6}")) })?.let { ".$it" }.orEmpty()
    }
}
