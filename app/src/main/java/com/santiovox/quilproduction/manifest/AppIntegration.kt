package com.santiovox.quilproduction.manifest

import org.json.JSONArray
import org.json.JSONObject

/**
 * Como o app aparece no Android fora da própria tela: `shortcuts` (atalhos com nome) e `share` (o que ele aceita receber do menu
 * Compartilhar de outros apps). Vem do manifesto do Quil ou de um `manifest.webmanifest` ([WebManifest]). Valor errado nunca recusa o app:
 * vira aviso e é ignorado.
 */
class AppIntegration(
    val shortcuts: List<Shortcut> = emptyList(), val share: Share? = null,
    /** Linguagens e motores que este app OFERECE aos outros. Ver [com.santiovox.quilproduction.runtime.Forge]. */
    val languages: List<Language> = emptyList(), val engines: List<Engine> = emptyList(),
) {
    /** [url]: página do app a abrir (relativa); vazio = o app recebe a ação `shortcut:<id>` em `Quil.app.onLaunch`. */
    class Shortcut(val id: String, val name: String, val url: String)

    /** [accept]: tipos MIME (imagem de qualquer formato, `application/pdf`); [url] e [params]: site PWA que recebe por endereço (`share_target` com GET). */
    class Share(val accept: List<String>, val text: Boolean, val url: String = "", val params: Map<String, String> = emptyMap())

    /** [compiler], [library] e [sample]: arquivo do pacote, ou `#id` de um `<script type="quil+code" id="...">` da página. */
    class Language(val id: String, val name: String, val version: String, val extensions: List<String>, val compiler: String, val library: String, val sample: String)

    /** [module]: módulo ES que exporta `create(host)`. A pasta dele inteira vai junto para quem usar. */
    class Engine(val id: String, val name: String, val version: String, val module: String, val handles: List<String>)

    val empty get() = shortcuts.isEmpty() && share == null && languages.isEmpty() && engines.isEmpty()

    /** Este app recebe tudo o que está sendo compartilhado? */
    fun accepts(mimes: List<String>, text: Boolean): Boolean {
        val s = share ?: return false
        if (mimes.isEmpty()) return text && s.text
        return mimes.all { m -> s.accept.any { matches(it, m) } }
    }

    fun toJson(): String = if (empty) "" else JSONObject().apply {
        if (shortcuts.isNotEmpty()) put("shortcuts", JSONArray(shortcuts.map { JSONObject().put("id", it.id).put("name", it.name).put("url", it.url) }))
        share?.let { put("share", JSONObject().put("accept", JSONArray(it.accept)).put("text", it.text).put("url", it.url).put("params", JSONObject(it.params))) }
        if (languages.isNotEmpty()) put("languages", JSONArray(languages.map { JSONObject().put("id", it.id).put("name", it.name).put("version", it.version).put("extensions", JSONArray(it.extensions)).put("compiler", it.compiler).put("library", it.library).put("sample", it.sample) }))
        if (engines.isNotEmpty()) put("engines", JSONArray(engines.map { JSONObject().put("id", it.id).put("name", it.name).put("version", it.version).put("module", it.module).put("handles", JSONArray(it.handles)) }))
    }.toString()

    companion object {
        const val MAX_SHORTCUTS = 6
        private val ID = Regex("[A-Za-z0-9_.-]{1,40}")
        private val MIME = Regex("""(\*|[a-z0-9.+-]{1,40})/(\*|[A-Za-z0-9.+-]{1,80})""")

        fun matches(pattern: String, mime: String): Boolean {
            val (pt, ps) = pattern.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "*" } }
            val (mt, ms) = mime.lowercase().split('/', limit = 2).let { it[0] to it.getOrElse(1) { "*" } }
            return (pt == "*" || mt == "*" || pt == mt) && (ps == "*" || ms == "*" || ps.equals(ms, true))
        }

        /** Endereço de dentro do pacote: relativo, sem `..`, sem outro site. */
        fun safeUrl(raw: String, max: Int = 300): String? {
            val s = raw.trim()
            if (s.isEmpty() || s.length > max || s.any { it.isISOControl() || it == '\\' } || s.startsWith("//") || Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(s)) return null
            val path = s.substringBefore('#').substringBefore('?')
            if (path.split('/').any { it == ".." }) return null
            return "/" + s.removePrefix("./").trimStart('/')
        }

        fun parse(o: JSONObject, warnings: MutableList<String>): AppIntegration {
            val shortcuts = mutableListOf<Shortcut>()
            when (val raw = o.opt("shortcuts")) {
                null, JSONObject.NULL -> Unit
                is JSONArray -> for (i in 0 until raw.length()) {
                    val s = raw.optJSONObject(i)
                    val id = s?.optString("id").orEmpty(); val name = s?.optString("name").orEmpty().trim().filterNot { it.isISOControl() }.take(30)
                    val url = s?.optString("url").orEmpty()
                    val safe = if (url.isEmpty()) "" else safeUrl(url)
                    when {
                        shortcuts.size >= MAX_SHORTCUTS -> { warnings += "shortcuts: só os $MAX_SHORTCUTS primeiros valem"; break }
                        !ID.matches(id) || name.isEmpty() || shortcuts.any { it.id == id } -> warnings += "shortcuts[$i] ignorado: precisa de id único (letras, números, _ . -) e name"
                        safe == null -> warnings += "shortcuts[$i] ignorado: url precisa ser uma página do próprio app"
                        else -> shortcuts += Shortcut(id, name, safe)
                    }
                }
                else -> warnings += "shortcuts ignorado: deve ser uma lista"
            }
            val share = when (val raw = o.opt("share")) {
                null, JSONObject.NULL, false -> null
                is JSONObject -> {
                    val a = raw.opt("accept")
                    val list = if (a is JSONArray) (0 until a.length()).map { a.optString(it).trim() } else listOfNotNull((a as? String)?.trim())
                    val (good, bad) = list.partition { MIME.matches(it) }
                    if (bad.isNotEmpty()) warnings += "share.accept: ignorado ${bad.take(5).joinToString()} (use tipos como image/* ou application/pdf)"
                    val text = raw.optBoolean("text", good.isEmpty() || good.any { matches(it, "text/plain") })
                    val params = raw.optJSONObject("params")?.let { p -> p.keys().asSequence().filter { it in setOf("title", "text", "url") }.associateWith { p.optString(it).take(40) }.filterValues { it.isNotEmpty() } }.orEmpty()
                    if (good.isEmpty() && !text) { warnings += "share ignorado: não aceita nada"; null }
                    else Share(good.take(30), text, raw.optString("url").takeIf { it.isNotEmpty() }?.let { safeUrl(it) }.orEmpty(), params)
                }
                else -> { warnings += "share ignorado: use {\"accept\": [\"image/*\"], \"text\": true}"; null }
            }
            return AppIntegration(shortcuts, share, offers(o, "languages", warnings) { e, id, name, version ->
                val ext = texts(e.opt("extensions")).map { it.lowercase().removePrefix(".") }.filter { EXT.matches(it) }.distinct().take(8)
                val compiler = codeRef(e.optString("compiler"))
                if (ext.isEmpty()) throw IllegalArgumentException("extensions: ao menos uma, como \"sol\"")
                if (compiler.isNullOrEmpty()) throw IllegalArgumentException("compiler: caminho no pacote ou #id de um script quil+code")
                Language(id, name, version, ext, compiler, codeRef(e.optString("library")).orEmpty(), codeRef(e.optString("sample")).orEmpty())
            }, offers(o, "engines", warnings) { e, id, name, version ->
                val module = codeRef(e.optString("module"))
                if (module.isNullOrEmpty()) throw IllegalArgumentException("module: caminho no pacote ou #id de um script quil+code")
                Engine(id, name, version, module, texts(e.opt("handles")).filter { ID.matches(it) }.take(20))
            })
        }

        private val EXT = Regex("[a-z0-9_+-]{1,16}")
        private val VERSION = Regex("[0-9A-Za-z][0-9A-Za-z._+-]{0,23}")

        private fun texts(raw: Any?): List<String> = if (raw is JSONArray) (0 until raw.length()).map { raw.optString(it).trim() } else listOfNotNull((raw as? String)?.trim())

        /** `#id` ou caminho relativo de dentro do pacote; null = inválido. */
        fun codeRef(raw: String): String? = when {
            raw.isEmpty() -> ""
            raw.startsWith("#") -> raw.takeIf { ID.matches(it.drop(1)) }
            else -> safeUrl(raw)?.drop(1)?.takeIf { it.isNotEmpty() && '?' !in it && '#' !in it }
        }

        private fun <T> offers(o: JSONObject, field: String, warnings: MutableList<String>, build: (JSONObject, String, String, String) -> T): List<T> {
            val raw = o.opt(field) ?: return emptyList()
            val list = raw as? JSONArray ?: return emptyList<T>().also { if (raw != JSONObject.NULL) warnings += "$field ignorado: deve ser uma lista" }
            val seen = HashSet<String>()
            return (0 until minOf(list.length(), 12)).mapNotNull { i ->
                try {
                    val e = list.optJSONObject(i) ?: throw IllegalArgumentException("deve ser um objeto")
                    val id = e.optString("id"); val version = e.optString("version", "1.0.0")
                    if (!ID.matches(id) || !seen.add(id)) throw IllegalArgumentException("id único, com letras, números, _ . -")
                    if (!VERSION.matches(version)) throw IllegalArgumentException("version inválida")
                    build(e, id, e.optString("name").filterNot { it.isISOControl() }.trim().take(40).ifEmpty { id }, version)
                } catch (e: IllegalArgumentException) { warnings += "$field[$i] ignorado: ${e.message}"; null }
            }
        }

        fun of(json: String): AppIntegration = if (json.isEmpty()) AppIntegration() else runCatching { parse(JSONObject(json), mutableListOf()) }.getOrDefault(AppIntegration())
    }
}
