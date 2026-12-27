package com.santiovox.quilproduction.manifest

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Site com `manifest.webmanifest` (PWA) importado como app do Quil, sem o autor reescrever nada: nome, descrição, ícone, página inicial,
 * tela cheia, atalhos e "Compartilhar com". O que não tem equivalente é dito nos avisos, nunca fingido.
 */
object WebManifest {
    private const val MAX = 512 * 1024L
    private val LINK = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val REL = Regex("""\brel\s*=\s*["']?[^"'>]*\bmanifest\b""", RegexOption.IGNORE_CASE)
    private val HREF = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""", RegexOption.IGNORE_CASE)

    private val VERSION = Regex("[0-9A-Za-z][0-9A-Za-z._+\\-]{0,23}")

    class Converted(val quil: JSONObject, val icon: File?, val notes: List<String>)

    /** Arquivo do manifesto: o que a página aponta, ou os nomes de costume na raiz do pacote. Nunca sai de [root]. */
    fun find(root: File, page: File): File? {
        val html = runCatching { page.inputStream().use { s -> ByteArray(256 * 1024).let { b -> val n = s.read(b); String(b, 0, maxOf(n, 0), Charsets.UTF_8) } } }.getOrDefault("")
        val href = LINK.findAll(html).map { it.value }.firstOrNull { REL.containsMatchIn(it) }?.let { tag -> HREF.find(tag)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() } }
        val named = href?.let { resolve(root, page.parentFile ?: root, it) }
        return (listOf(named) + listOf("manifest.webmanifest", "site.webmanifest", "manifest.json").map { File(root, it) }).firstOrNull { it != null && it.isFile && it.length() in 2..MAX && looksWeb(it) }
    }

    /** `manifest.json` também é nome de manifesto de extensão e de outras coisas. */
    private fun looksWeb(f: File) = runCatching { JSONObject(f.readText().trimStart(Char(0xFEFF))).let { o -> miniApp(o) || !o.has("manifest_version") && (o.has("start_url") || o.has("display") || o.has("icons") || o.has("short_name")) } }.getOrDefault(false)

    /** MiniApp do W3C (rascunho descontinuado em 11/08/2026): estende o manifesto web com app_id, pages, version como objeto e req_permissions. */
    private fun miniApp(o: JSONObject) = o.has("app_id") && o.optJSONArray("pages") != null
    private val MINIAPP_PERMISSIONS = mapOf("LOCATION" to "location", "CAMERA" to "camera", "MICROPHONE" to "microphone", "RECORD_AUDIO" to "microphone", "BLUETOOTH" to "bluetooth", "NOTIFICATION" to "notifications", "NOTIFICATIONS" to "notifications", "NFC" to "nfc")

    private fun convertMiniApp(root: File, o: JSONObject, q: JSONObject, notes: MutableList<String>) {
        o.optString("app_id").lowercase().takeIf { ManifestScanner.validId(it) }?.let { q.put("id", it) }
        o.optJSONObject("version")?.optString("name")?.takeIf { VERSION.matches(it) }?.let { q.put("version", it) }
        val pages = o.getJSONArray("pages")
        resolve(root, root, pages.optString(0) + ".html")?.takeIf { it.isFile }?.let { q.put("entry", it.relativeTo(root.canonicalFile).invariantSeparatorsPath) }
        val w = o.optJSONObject("window")
        if (w?.optBoolean("fullscreen") == true) q.put("display", "immersive")
        val asked = o.optJSONArray("req_permissions")?.let { a -> (0 until minOf(a.length(), 60)).mapNotNull { a.optJSONObject(it)?.optString("name") } }.orEmpty()
        val known = asked.associateWith { MINIAPP_PERMISSIONS[it.substringAfterLast('.').uppercase()] }
        q.put("permissions", JSONArray(known.values.filterNotNull().distinct()))
        known.filterValues { it == null }.keys.takeIf { it.isNotEmpty() }?.let { notes += "permissões de miniapp sem equivalente no Quil: ${it.joinToString(", ").take(200)}" }
        if ((o.optJSONArray("widgets")?.length() ?: 0) > 0) notes += "os widgets do miniapp não viram widgets do Quil: use Quil.widgets"
        notes += "miniapp (padrão do W3C, descontinuado em 2026): as ${pages.length()} páginas abrem como HTML; App(), Page(), a barra de título e os componentes próprios do motor de miniapps não existem no Quil"
    }

    private fun resolve(root: File, base: File, raw: String): File? {
        val clean = raw.substringBefore('#').substringBefore('?').let { runCatching { java.net.URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }.getOrDefault(it) }
        if (clean.isEmpty() || clean.startsWith("//") || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(clean)) return null
        val f = (if (clean.startsWith("/")) File(root, clean.trimStart('/')) else File(base, clean)).canonicalFile
        return f.takeIf { it.path.startsWith(root.canonicalPath + File.separator) }
    }

    fun convert(root: File, file: File, id: String, entry: String): Converted {
        val o = JSONObject(file.readText(Charsets.UTF_8).trimStart(Char(0xFEFF)))
        val base = file.parentFile ?: root
        val notes = mutableListOf<String>()
        fun text(k: String, max: Int) = o.optString(k).filterNot { it.isISOControl() }.trim().take(max)
        fun inside(raw: String): String? = resolve(root, base, raw)?.relativeTo(root.canonicalFile)?.invariantSeparatorsPath
        val full = text("name", 200); val short = text("short_name", 200)
        val name = (if (full.length in 1..40) full else short.ifEmpty { full }).take(40).trim()
        val q = JSONObject().put("id", id).put("name", name.ifEmpty { "Site" }).put("version", text("version", 24).takeIf { VERSION.matches(it) } ?: "1.0.0").put("description", text("description", 200))
        val start = text("start_url", 300)
        val target = inside(start.ifEmpty { "./" })
        if (target != null && File(root, target).isFile && Regex(".*\\.html?", RegexOption.IGNORE_CASE).matches(target)) q.put("entry", target) else if (entry.isNotEmpty()) q.put("entry", entry)
        if (text("display", 20) == "fullscreen") q.put("display", "immersive")
        if (miniApp(o)) convertMiniApp(root, o, q, notes)
        val icon = pickIcon(o.optJSONArray("icons"), ::inside, root)
        if (o.optJSONArray("icons")?.length() ?: 0 > 0 && icon == null) notes += "nenhum ícone do site está no pacote em PNG, JPEG ou WebP: o Quil usa a inicial do nome"
        // um endereço do manifesto é relativo ao arquivo dele; no Quil, à raiz do pacote
        fun url(raw: String): String {
            val tail = raw.drop(raw.indexOfFirst { it == '?' || it == '#' }.let { if (it < 0) raw.length else it })
            val head = raw.dropLast(tail.length)
            // "./" e "/" são pastas: valem a página inicial delas
            var f = (if (head.isEmpty()) base.canonicalFile else if (head.all { it == '.' || it == '/' } && ".." !in head) (if (head.startsWith("/")) root else base).canonicalFile else resolve(root, base, head)) ?: return ""
            if (f.isDirectory && f != root.canonicalFile) f = File(f, "index.html")
            return if (f == root.canonicalFile) "/$tail" else "/" + f.relativeTo(root.canonicalFile).invariantSeparatorsPath + tail
        }
        o.optJSONArray("shortcuts")?.let { a ->
            // atalho para outro site não vira atalho do app; o número acompanha a posição no manifesto, para um atalho fixado continuar o mesmo
            q.put("shortcuts", JSONArray((0 until minOf(a.length(), 40)).mapNotNull { i ->
                val s = a.optJSONObject(i) ?: return@mapNotNull null
                val target = url(s.optString("url")).ifEmpty { return@mapNotNull null }
                JSONObject().put("id", "s${i + 1}").put("name", s.optString("short_name").ifEmpty { s.optString("name") }).put("url", target)
            }.take(AppIntegration.MAX_SHORTCUTS)))
        }
        o.optJSONObject("share_target")?.let { t ->
            val p = t.optJSONObject("params") ?: JSONObject()
            val post = t.optString("method", "GET").equals("POST", true)
            val files = p.optJSONArray("files") ?: p.optJSONObject("files")?.let { JSONArray().put(it) }
            val accept = JSONArray()
            for (i in 0 until (files?.length() ?: 0)) files!!.optJSONObject(i)?.opt("accept").let { a ->
                (if (a is JSONArray) (0 until a.length()).map { a.optString(it) } else listOfNotNull(a as? String)).filter { '/' in it }.forEach { accept.put(it) }
            }
            if (post) notes += "o site recebe arquivos compartilhados por POST, que só um servidor atende: aqui eles chegam por Quil.app.shared()"
            q.put("share", JSONObject().put("accept", accept).put("text", p.has("text") || p.has("title") || p.has("url")).put("url", if (post) "" else url(t.optString("action")))
                .put("params", JSONObject().apply { for (k in listOf("title", "text", "url")) p.optString(k).takeIf { it.isNotEmpty() }?.let { put(k, it) } }))
        }
        if (o.has("related_applications") && o.optBoolean("prefer_related_applications")) notes += "o site prefere o app da loja; o Quil instala o site"
        for (k in listOf("protocol_handlers", "file_handlers", "launch_handler")) if (o.has(k)) notes += "$k do manifesto do site não tem equivalente no Quil"
        if (!miniApp(o)) notes += "site com manifesto de PWA (${file.name}): nome, ícone, página inicial, atalhos e compartilhar foram aproveitados"
        return Converted(q, icon, notes)
    }

    /** O maior ícone em formato que o Android lê; "maskable" perde para o comum, porque o Quil já aplica a própria moldura. */
    private fun pickIcon(icons: JSONArray?, inside: (String) -> String?, root: File): File? {
        icons ?: return null
        return (0 until minOf(icons.length(), 40)).mapNotNull { icons.optJSONObject(it) }.mapNotNull { i ->
            val f = inside(i.optString("src"))?.let { File(root, it) }?.takeIf { it.isFile && it.length() in 1..(4L * 1024 * 1024) } ?: return@mapNotNull null
            val head = f.inputStream().use { s -> ByteArray(16).also { s.read(it) } }
            if (!ManifestScanner.looksLikeImage(head)) return@mapNotNull null
            val size = i.optString("sizes").split(' ').maxOfOrNull { it.substringBefore('x').toIntOrNull() ?: 0 } ?: 0
            Triple(f, minOf(size, 1024), i.optString("purpose").let { "maskable" in it && "any" !in it })
        }.maxWithOrNull(compareBy({ !it.third }, { it.second }))?.first
    }
}
