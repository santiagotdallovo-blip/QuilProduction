package com.santiovox.quilproduction.desk

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.text.Html
import android.util.Xml
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.OcrModule
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.zip.ZipFile

/** O texto de um documento, sem internet: texto puro, HTML, DOCX, ODT, PPTX, EPUB, RTF, PDF e imagem (as duas últimas, se preciso, por reconhecimento). */
object DocText {
    class Result(val title: String, val text: String, /** De onde veio, quando a pessoa precisa saber (texto reconhecido pode ter erros). */ val note: String? = null)

    private const val MAX_PART = 64L * 1024 * 1024
    const val MAX_CHARS = 8_000_000

    fun reads(name: String) = when (FileDesk.kind(name)) { FileKind.TEXT, FileKind.DOCUMENT, FileKind.PAGE, FileKind.IMAGE -> !name.endsWith(".svg", true); else -> false }

    /** [tell]: página de agora e total, nos documentos que demoram. */
    suspend fun read(c: Context, f: File, name: String = f.name, tell: (Int, Int) -> Unit = { _, _ -> }, go: () -> Boolean = { true }): Result {
        val title = name.substringBeforeLast('.'); val e = name.substringAfterLast('.', "").lowercase()
        val r = when (e) {
            "html", "htm" -> Result(title, html(plain(f)))
            "docx" -> Result(title, zip(f) { z -> xml(part(z, "word/document.xml"), setOf("p"), setOf("t"), mapOf("tab" to "\t", "br" to "\n")) })
            "odt" -> Result(title, zip(f) { z -> xml(part(z, "content.xml"), setOf("p", "h"), null, mapOf("tab" to "\t", "line-break" to "\n", "s" to " ")) })
            "pptx" -> Result(title, zip(f) { z -> z.entries().asSequence().map { it.name }.filter { Regex("ppt/slides/slide\\d+\\.xml").matches(it) }.sortedBy { it.filter(Char::isDigit).toInt() }.joinToString("\n\n") { xml(part(z, it), setOf("p"), setOf("t"), mapOf("br" to "\n")) } })
            "epub" -> epub(f, title)
            "rtf" -> Result(title, rtf(plain(f)))
            "pdf" -> pdf(c, f, title, tell, go)
            "png", "jpg", "jpeg", "webp", "bmp" -> Result(title, ocr(c, f), "Texto reconhecido da imagem: pode ter erros.")
            else -> Result(title, plain(f))
        }
        return Result(r.title, tidy(r.text).take(MAX_CHARS).ifBlank { throw BridgeException("empty", "Não há texto para ler em «$name».") }, r.note)
    }

    /** Linhas com espaços sobrando e três ou mais linhas vazias seguidas atrapalham a leitura. */
    internal fun tidy(s: String) = s.replace("\r\n", "\n").replace('\r', '\n').replace('\u00A0', ' ').replace("\u00AD", "").replace(Regex("[ \t]+\n"), "\n").replace(Regex("\n{3,}"), "\n\n").trim()

    private fun plain(f: File): String { if (f.length() > MAX_PART) throw BridgeException("too_large", "Este texto passa de 64 MB."); return decode(f.readBytes()) }

    /** A marca no começo decide; sem ela, UTF-8 se for válido, senão o alfabeto antigo do Windows (comum em textos brasileiros velhos). */
    internal fun decode(b: ByteArray): String = when {
        b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte() -> String(b, 3, b.size - 3, Charsets.UTF_8)
        b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16LE)
        b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, 2, b.size - 2, Charsets.UTF_16BE)
        else -> try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString() } catch (_: java.nio.charset.CharacterCodingException) { String(b, Charset.forName("windows-1252")) }
    }

    internal fun html(s: String): String = Html.fromHtml(s.replace(Regex("(?is)<(script|style|head|noscript|svg)\\b.*?</\\1\\s*>"), " ").replace(Regex("(?i)<img\\b[^>]*>"), ""), Html.FROM_HTML_MODE_LEGACY).toString().replace("\uFFFC", "")

    private fun <T> zip(f: File, read: (ZipFile) -> T): T = try { ZipFile(f).use(read) } catch (e: java.util.zip.ZipException) { throw BridgeException("bad_document", "Este documento está danificado ou não é do tipo que o nome diz.") } catch (e: org.xmlpull.v1.XmlPullParserException) { throw BridgeException("bad_document", "Este documento está danificado ou não é do tipo que o nome diz.") }
    private fun part(z: ZipFile, name: String): ByteArray {
        val e = z.getEntry(name) ?: throw BridgeException("bad_document", "Este documento está incompleto: falta $name.")
        return z.getInputStream(e).use { limited(it) }
    }
    private fun limited(i: InputStream): ByteArray { val o = java.io.ByteArrayOutputStream(); val b = ByteArray(64 * 1024); while (true) { val n = i.read(b); if (n < 0) return o.toByteArray(); o.write(b, 0, n); if (o.size() > MAX_PART) throw BridgeException("too_large", "Este documento é grande demais.") } }

    /** O texto de um XML de documento: [blocks] terminam linha, [only] são as únicas marcas com texto (null = todas), [marks] viram o que está à direita. */
    internal fun xml(b: ByteArray, blocks: Set<String>, only: Set<String>?, marks: Map<String, String>): String {
        val p = Xml.newPullParser(); p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); p.setInput(b.inputStream(), null)
        val o = StringBuilder(); val open = ArrayDeque<String>()
        while (true) when (p.next()) {
            XmlPullParser.START_TAG -> { open += p.name; marks[p.name]?.let { o.append(it) } }
            XmlPullParser.TEXT -> if (if (only != null) open.lastOrNull() in only else open.any { it in blocks }) o.append(p.text)
            XmlPullParser.END_TAG -> { open.removeLastOrNull(); if (p.name in blocks) o.append("\n\n") }
            XmlPullParser.END_DOCUMENT -> return o.toString()
        }
    }

    /** Os capítulos na ordem do livro, que é a do índice dele, não a do zip. */
    private fun epub(f: File, fallback: String): Result = zip(f) { z ->
        fun attributes(b: ByteArray, each: (String, Map<String, String>, String) -> Unit) {
            val p = Xml.newPullParser(); p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true); p.setInput(b.inputStream(), null)
            while (true) when (p.next()) { XmlPullParser.START_TAG -> { val n = p.name; val a = (0 until p.attributeCount).associate { p.getAttributeName(it) to p.getAttributeValue(it) }; each(n, a, if (n == "title") runCatching { p.nextText() }.getOrDefault("") else "") }; XmlPullParser.END_DOCUMENT -> return }
        }
        var opf = ""; attributes(part(z, "META-INF/container.xml")) { n, a, _ -> if (n == "rootfile" && opf.isEmpty()) opf = a["full-path"].orEmpty() }
        val items = HashMap<String, String>(); val order = ArrayList<String>(); var title = ""
        attributes(part(z, opf)) { n, a, t -> when (n) { "item" -> items[a["id"].orEmpty()] = a["href"].orEmpty(); "itemref" -> order += a["idref"].orEmpty(); "title" -> if (title.isEmpty()) title = t.trim() } }
        val base = opf.substringBeforeLast('/', "")
        val text = order.mapNotNull { items[it] }.mapNotNull { h -> z.getEntry(File("/$base", java.net.URLDecoder.decode(h.substringBefore('#').replace("+", "%2B"), "UTF-8")).normalize().path.replace('\\', '/').trimStart('/')) }.joinToString("\n\n") { e -> html(decode(z.getInputStream(e).use { limited(it) })) }
        Result(title.ifEmpty { fallback }, text)
    }

    /** RTF: só o texto. Grupos de tabelas de fontes, cores, estilos e imagens são pulados. */
    internal fun rtf(s: String): String {
        val o = StringBuilder(); var i = 0; val skip = ArrayDeque<Boolean>(); var mute = false; var uc = 1; val skipping = setOf("fonttbl", "colortbl", "stylesheet", "info", "pict", "header", "footer", "generator", "listtable", "listoverridetable", "themedata", "colorschememapping", "datastore", "latentstyles", "rsidtbl", "xmlnstbl")
        val cp = Charset.forName("windows-1252")
        while (i < s.length) when (val ch = s[i]) {
            '{' -> { skip += mute; i++ }
            '}' -> { mute = skip.removeLastOrNull() ?: false; i++ }
            '\\' -> {
                val n = s.getOrNull(i + 1) ?: break
                if (n == '\'') { val v = s.substring(minOf(i + 2, s.length), minOf(i + 4, s.length)).toIntOrNull(16); if (!mute && v != null) o.append(String(byteArrayOf(v.toByte()), cp)); i += 4 }
                else if (n == '*') { mute = true; i += 2 }
                else if (n in "\\{}") { if (!mute) o.append(n); i += 2 }
                else if (n == '~') { if (!mute) o.append(' '); i += 2 }
                else if (n == '\n' || n == '\r') { if (!mute) o.append('\n'); i += 2 }
                else if (!n.isLetter()) i += 2
                else {
                    var j = i + 1; while (j < s.length && s[j].isLetter() && s[j].code < 128) j++; val word = s.substring(i + 1, j)
                    val k = j; if (j < s.length && s[j] == '-') j++; while (j < s.length && s[j].isDigit()) j++; val arg = s.substring(k, j).toIntOrNull(); if (j < s.length && s[j] == ' ') j++; i = j
                    when (word) { in skipping -> mute = true; "par", "sect", "page", "row" -> if (!mute) o.append("\n\n"); "line" -> if (!mute) o.append('\n'); "tab", "cell" -> if (!mute) o.append('\t'); "emdash" -> if (!mute) o.append('—'); "endash" -> if (!mute) o.append('–'); "lquote" -> if (!mute) o.append('‘'); "rquote" -> if (!mute) o.append('’'); "ldblquote" -> if (!mute) o.append('“'); "rdblquote" -> if (!mute) o.append('”'); "bullet" -> if (!mute) o.append('•')
                        "uc" -> uc = arg ?: 1
                        "u" -> if (arg != null) { if (!mute) o.append((if (arg < 0) arg + 65536 else arg).toChar()); repeat(uc) { if (i < s.length) { if (s.startsWith("\\'", i)) i += 4 else if (s[i] != '\\' && s[i] != '{' && s[i] != '}') i++ } } }
                    }
                }
            }
            '\n', '\r' -> i++
            else -> { if (!mute) o.append(ch); i++ }
        }
        return o.toString()
    }

    /** Do Android 15 em diante o PDF entrega o próprio texto; antes disso, e nas páginas digitalizadas, a página é desenhada e reconhecida. */
    private suspend fun pdf(c: Context, f: File, title: String, tell: (Int, Int) -> Unit, go: () -> Boolean): Result {
        val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = try { PdfRenderer(fd) } catch (e: SecurityException) { fd.close(); throw BridgeException("password", "Este PDF tem senha.") } catch (e: IOException) { fd.close(); throw BridgeException("bad_document", "Este PDF está danificado.") }
        val o = StringBuilder(); var seen = 0
        r.use { doc ->
            for (n in 0 until doc.pageCount) {
                if (!go()) throw BridgeException("cancelled", "Cancelado"); tell(n + 1, doc.pageCount)
                var text = ""
                if (Build.VERSION.SDK_INT >= 35) doc.openPage(n).use { p -> text = p.textContents.joinToString("") { it.text } }
                if (text.count { it.isLetterOrDigit() } < 3) {
                    val shot = File.createTempFile("pagina", ".png", c.cacheDir)
                    try {
                        doc.openPage(n).use { p ->
                            val k = (2000f / maxOf(p.width, p.height)).coerceIn(1f, 4f); val b = Bitmap.createBitmap((p.width * k).toInt().coerceAtLeast(1), (p.height * k).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888); b.eraseColor(android.graphics.Color.WHITE)
                            p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY); shot.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }; b.recycle()
                        }
                        text = ocr(c, shot); if (text.isNotBlank()) seen++
                    } finally { shot.delete() }
                }
                o.append(join(text)).append("\n\n"); if (o.length > MAX_CHARS) break
            }
        }
        return Result(title, o.toString(), if (seen > 0) "${FileDesk.count(seen, "página reconhecida", "páginas reconhecidas")} por imagem: o texto pode ter erros." else null)
    }

    /** Um PDF quebra a linha no fim da margem, não no fim da frase: junta as linhas do mesmo parágrafo e desfaz a hifenização. */
    internal fun join(s: String): String = s.replace("\r\n", "\n").replace(Regex("(\\p{L})-\n(?=\\p{Ll})"), "$1").replace(Regex("(?<![.!?:;…\n])\n(?!\n|[•\\-–—*]|\\d+[.)])"), " ")

    private suspend fun ocr(c: Context, f: File): String = OcrModule.recognize(c, "quil", f, OcrModule.options(JSONObject().put("lang", "por+eng")) { it.let(::File) }).optString("text")
}
