package com.santiovox.quilproduction.runtime

import android.content.Context
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.manifest.AppIntegration
import com.santiovox.quilproduction.nexus.InertBlocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Oficina (Forge): linguagens e motores feitos DEPOIS do Quil, dentro de apps comuns.
 *  - Linguagem: um script que define `compile({source, path, files, options})` e devolve `{js | wasm, map?, diagnostics?}`. Roda no processo
 *    isolado do Android (sem rede, arquivos nem ponte), com limite de tempo e memória. Associada a extensões de arquivo: o botão Importar
 *    passa a abrir esses arquivos, e cada app criado leva a SUA cópia do compilador e da biblioteca.
 *  - Motor: um módulo ES que exporta `create(host)`. O app que o usa guarda uma cópia fixada por versão e conteúdo; atualizar ou remover o
 *    app de origem não muda projetos que já o usam.
 */
object Forge {
    const val PREFS = "quil-oficina"
    const val PINS = "motores"
    private const val MAX_CODE = 900_000
    private const val MAX_FILES = 2_000
    private const val MAX_BYTES = 64L * 1024 * 1024
    private const val COMPILE_MS = 30_000L

    class Offer<T>(val app: AppEntity, val what: T)

    suspend fun languages(c: Context): List<Offer<AppIntegration.Language>> = apps(c).flatMap { a -> a.links.languages.map { Offer(a, it) } }
    suspend fun engines(c: Context): List<Offer<AppIntegration.Engine>> = apps(c).flatMap { a -> a.links.engines.map { Offer(a, it) } }
    private suspend fun apps(c: Context) = c.container.repository.observeAll().first().filter { it.integration.isNotEmpty() }

    // ------------------------------------------------------------------ associação por extensão (escolha do usuário)

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun value(o: Offer<AppIntegration.Language>) = o.app.manifestId + "/" + o.what.id
    fun association(c: Context, ext: String): String? = prefs(c).getString("ext:$ext", null)
    fun associate(c: Context, ext: String, to: Offer<AppIntegration.Language>?) = prefs(c).edit().apply { if (to == null) remove("ext:$ext") else putString("ext:$ext", value(to)) }.apply()

    /** Quem abre a extensão: a escolha guardada; sem escolha, [options] (o importador pergunta se houver mais de uma). */
    class Match(val chosen: Offer<AppIntegration.Language>?, val options: List<Offer<AppIntegration.Language>>)

    suspend fun match(c: Context, ext: String): Match {
        if (ext.isEmpty()) return Match(null, emptyList())
        val options = languages(c).filter { ext in it.what.extensions }
        val saved = association(c, ext)
        return Match(options.firstOrNull { value(it) == saved }, options)
    }

    // ------------------------------------------------------------------ código

    /** Texto de um arquivo do pacote ou de um bloco `<script type="quil+code" id="...">` da página. */
    fun read(www: File, entry: String, ref: String): String {
        if (ref.startsWith("#")) {
            val id = Regex("\\bid\\s*=\\s*[\"']?" + Regex.escape(ref.drop(1)) + "[\"'\\s>]")
            return InertBlocks.find(File(www, entry), "quil+code").firstOrNull { id.containsMatchIn(it.attrs) }?.text?.trim('\n', '\r') ?: throw BridgeException("not_found", "Não achei o script quil+code $ref no app")
        }
        val f = inside(www, ref) ?: throw BridgeException("not_found", "Não achei $ref no app")
        if (f.length() > MAX_CODE * 4L) throw BridgeException("too_large", "$ref é grande demais")
        return f.readText(Charsets.UTF_8)
    }

    fun inside(root: File, ref: String): File? = File(root, ref).canonicalFile.takeIf { it.isFile && it.path.startsWith(root.canonicalPath + File.separator) }

    class Built(val js: String, val wasm: String, val map: String, val html: String, val diagnostics: JSONArray) {
        val errors get() = (0 until diagnostics.length()).map { diagnostics.getJSONObject(it) }.filter { it.getString("severity") == "error" }
        fun explain(d: JSONObject) = (if (d.optInt("line") > 0) "linha ${d.getInt("line")}" + (if (d.optInt("col") > 0) ", coluna ${d.getInt("col")}" else "") + ": " else "") + d.getString("message")
    }

    /** Compila no processo isolado. Um compilador em laço infinito termina no tempo limite, sem tocar no Quil. */
    suspend fun compile(c: Context, compiler: String, source: String, path: String, files: JSONObject = JSONObject(), options: Any? = null, timeoutMs: Long = COMPILE_MS): Built {
        if (compiler.length > MAX_CODE) throw BridgeException("too_large", "Compilador grande demais")
        val out = try {
            IsolateRunner.run(c, IsolateRequest(
                script = compiler + "\n;if (typeof compile !== 'function') throw new Error('o compilador precisa definir a função compile({source, path, files, options})');\nreturn await compile(input);",
                input = JSONObject().put("source", source).put("path", path).put("files", files).put("options", options ?: JSONObject.NULL), timeoutMs = timeoutMs, memoryMb = 256,
            ))
        } catch (e: BridgeException) {
            throw BridgeException(if (e.code == "timeout") "timeout" else "compiler_error", if (e.code == "timeout") "O compilador passou do tempo limite e foi encerrado" else "O compilador falhou: ${e.message}")
        }
        val r = out.optJSONObject("result") ?: throw BridgeException("compiler_error", "O compilador precisa devolver um objeto {js, diagnostics}")
        val list = JSONArray()
        r.optJSONArray("diagnostics")?.let { d ->
            for (i in 0 until minOf(d.length(), 200)) d.optJSONObject(i)?.let { x ->
                list.put(JSONObject().put("line", x.optInt("line")).put("col", x.optInt("col", x.optInt("column"))).put("message", x.optString("message").take(500)).put("severity", if (x.optString("severity", "error") in setOf("warning", "info")) x.getString("severity") else "error").put("path", x.optString("path", path).take(300)))
            }
        }
        val built = Built(r.optString("js"), r.optString("wasm"), r.opt("map")?.takeIf { it != JSONObject.NULL }?.toString().orEmpty(), r.optString("html"), list)
        if (built.errors.isEmpty() && built.js.isEmpty() && built.wasm.isEmpty() && built.html.isEmpty()) throw BridgeException("compiler_error", "O compilador não devolveu nada para executar (js, wasm ou html)")
        return built
    }

    /**
     * Monta em [dir] um app completo a partir de um programa: página, programa compilado, mapa, o original e a cópia do compilador e da
     * biblioteca da linguagem. Funciona sem o app da linguagem e sem internet.
     */
    fun project(c: Context, dir: File, lang: Offer<AppIntegration.Language>, compiler: String, library: String, main: String, built: Built, id: String, title: String) {
        val l = lang.what
        File(dir, "lingua").mkdirs()
        File(dir, "lingua/compilador.js").writeText(compiler, Charsets.UTF_8)
        File(dir, "lingua/biblioteca.js").writeText(library, Charsets.UTF_8)
        File(dir, "programa.js").writeText(built.js, Charsets.UTF_8)
        if (built.map.isNotEmpty()) File(dir, "programa.js.map").writeText(built.map, Charsets.UTF_8)
        if (built.wasm.isNotEmpty()) File(dir, "programa.wasm").writeBytes(java.util.Base64.getDecoder().decode(built.wasm))
        val info = JSONObject().put("language", l.id).put("name", l.name).put("version", l.version).put("from", lang.app.manifestId).put("compilerSha256", sha(compiler.toByteArray())).put("main", main)
        val page = built.html.ifEmpty { c.assets.open("forge/index.html").bufferedReader().use { it.readText() } }
        File(dir, "index.html").writeText(page.replace("/*@projeto*/null", info.toString().replace("</", "<\\/")).replace("@titulo@", title.replace("&", "&amp;").replace("<", "&lt;")), Charsets.UTF_8)
        File(dir, "quil.json").writeText(JSONObject().put("id", id).put("name", title.take(40)).put("version", "1").put("entry", "index.html").put("description", "Programa em ${l.name} ${l.version}").put("builtWith", info).toString(1), Charsets.UTF_8)
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ motores fixados no app que os usa

    private fun pins(data: File) = File(data, "$PINS/fixados.json")
    private fun readPins(data: File): JSONObject = runCatching { JSONObject(pins(data).readText()) }.getOrDefault(JSONObject())

    /** O motor em uso, ou o de uma versão já guardada (voltar atrás funciona sem o app de origem e sem internet). */
    fun pinned(data: File, id: String, version: String = ""): JSONObject? = readPins(data).optJSONObject(if (version.isEmpty()) id else "$id@$version")?.takeIf { File(data, it.optString("path")).isFile }

    /** Copia o motor para a pasta do projeto. A pasta tem o conteúdo no nome: versões diferentes convivem. */
    fun pin(data: File, www: File, from: Offer<AppIntegration.Engine>): JSONObject {
        val e = from.what
        val sources: List<Pair<String, ByteArray>> = if (e.module.startsWith("#")) listOf("index.js" to read(www, from.app.entry, e.module).toByteArray()) else {
            val main = inside(www, e.module) ?: throw BridgeException("not_found", "O motor não traz ${e.module}")
            // o módulo na raiz do pacote leva só a si mesmo: copiar a raiz levaria o app inteiro
            if (main.parentFile!!.canonicalFile == www.canonicalFile) listOf(main.name to main.readBytes()) else {
                val folder = main.parentFile!!
                val files = folder.walkTopDown().onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) }.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) }.take(MAX_FILES + 1).toList()
                if (files.size > MAX_FILES || files.sumOf { it.length() } > MAX_BYTES) throw BridgeException("too_large", "O motor passa de $MAX_FILES arquivos ou 64 MB")
                files.map { it.relativeTo(folder).invariantSeparatorsPath to it.readBytes() }.sortedBy { it.first }
            }
        }
        val md = MessageDigest.getInstance("SHA-256")
        for ((n, b) in sources) { md.update("$n\u0000${b.size}\u0000".toByteArray()); md.update(b) }
        val hash = md.digest().joinToString("") { "%02x".format(it) }
        val rel = "$PINS/${e.id}/${e.version}-${hash.take(12)}"
        val dir = File(data, rel)
        val mainName = if (e.module.startsWith("#")) "index.js" else e.module.substringAfterLast('/')
        if (!dir.isDirectory) {
            val tmp = File(data, "$PINS/.novo-${java.util.UUID.randomUUID()}")
            for ((n, b) in sources) File(tmp, n).apply { parentFile!!.mkdirs(); writeBytes(b) }
            dir.parentFile!!.mkdirs()
            if (!tmp.renameTo(dir)) { tmp.wipe(); if (!dir.isDirectory) throw BridgeException("io_error", "Não foi possível guardar o motor") }
        }
        val info = JSONObject().put("id", e.id).put("name", e.name).put("version", e.version).put("from", from.app.manifestId).put("fromName", from.app.name).put("sha256", hash).put("path", "$rel/$mainName").put("handles", JSONArray(e.handles)).put("at", System.currentTimeMillis())
        synchronized(this) { val all = readPins(data).put(e.id, info).put("${e.id}@${e.version}", info); pins(data).writeText(all.toString()) }
        return info
    }

    // ------------------------------------------------------------------ ponte

    private fun json(o: Offer<AppIntegration.Language>, chosen: Map<String, String?>) = JSONObject().put("id", o.what.id).put("name", o.what.name).put("version", o.what.version).put("extensions", JSONArray(o.what.extensions))
        .put("app", o.app.name).put("from", o.app.manifestId).put("default", o.what.extensions.any { chosen[it] == value(o) })

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["forge.list"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val langs = languages(c)
            val chosen = langs.flatMap { it.what.extensions }.distinct().associateWith { association(c, it) }
            val pinned = readPins(ctx.services.repo.dataDir(ctx.app.id))
            JSONObject().put("languages", JSONArray(langs.map { json(it, chosen) }))
                .put("engines", JSONArray(engines(c).map { JSONObject().put("id", it.what.id).put("name", it.what.name).put("version", it.what.version).put("handles", JSONArray(it.what.handles)).put("app", it.app.name).put("from", it.app.manifestId) }))
                .put("pinned", JSONArray(pinned.keys().asSequence().filter { '@' !in it }.map { pinned.getJSONObject(it) }.toList()))
        }

        // compila com uma linguagem instalada, ou com um compilador do próprio app (caminho) ou escrito na hora (código)
        m["forge.compile"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val repo = ctx.services.repo
            val compiler = when {
                p.optString("code").isNotEmpty() -> p.getString("code")
                p.optString("compiler").isNotEmpty() -> withContext(Dispatchers.IO) { read(repo.wwwDir(ctx.app.id), ctx.app.entry, AppIntegration.codeRef(p.getString("compiler")) ?: throw BridgeException("bad_args", "compiler: caminho no pacote deste app")) }
                else -> {
                    val id = p.optString("language"); val from = p.optString("from")
                    val o = languages(c).filter { it.what.id == id && (from.isEmpty() || it.app.manifestId == from) }.let { l -> if (l.size > 1 && from.isEmpty()) throw BridgeException("ambiguous", "Mais de um app oferece «$id»: informe from (${l.joinToString { it.app.manifestId }})") else l.firstOrNull() }
                        ?: throw BridgeException("not_found", "Nenhum app instalado oferece a linguagem «$id»")
                    withContext(Dispatchers.IO) { read(repo.wwwDir(o.app.id), o.app.entry, o.what.compiler) }
                }
            }
            val b = compile(c, compiler, p.optString("source"), p.optString("path", "programa").take(300), p.optJSONObject("files") ?: JSONObject(), p.opt("options"), p.optLong("timeout", COMPILE_MS).coerceIn(500, 120_000))
            JSONObject().put("ok", b.errors.isEmpty()).put("js", b.js).put("wasm", b.wasm).put("html", b.html).put("map", if (b.map.isEmpty()) JSONObject.NULL else runCatching { JSONObject(b.map) as Any }.getOrDefault(b.map)).put("diagnostics", b.diagnostics)
        }

        /** O motor fixado neste projeto; na primeira vez (ou com `update`), pergunta e copia o do app que o oferece. */
        m["forge.engine"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            val id = p.optString("id")
            val data = ctx.services.repo.dataDir(ctx.app.id)
            val version = p.optString("version")
            val from = p.optString("from")
            // o motor do próprio app acompanha o app: a cópia é refeita sempre que ele muda
            val own = ctx.app.links.engines.firstOrNull { it.id == id && (from.isEmpty() || from == ctx.app.manifestId) && (version.isEmpty() || version == it.version) }
            if (own != null) return@BridgeMethod withContext(Dispatchers.IO) { pin(data, ctx.services.repo.wwwDir(ctx.app.id), Offer(ctx.app, own)) }.put("reused", false)
            val had = withContext(Dispatchers.IO) { pinned(data, id, version) }
            if (had != null && !p.optBoolean("update")) return@BridgeMethod had.put("reused", true)
            val options = engines(c).filter { it.what.id == id && (from.isEmpty() || it.app.manifestId == from) && (version.isEmpty() || it.what.version == version) }
            if (options.size > 1) throw BridgeException("ambiguous", "Mais de um app oferece o motor «$id»: informe from (${options.joinToString { it.app.manifestId }})")
            val o = options.firstOrNull() ?: throw BridgeException("not_found", "Nenhum app instalado oferece o motor «$id»" + if (version.isEmpty()) "" else " na versão $version")
            val ok = ctx.services.host.confirm("Usar o motor «${o.what.name}»?", "«${ctx.app.name}» quer usar o motor ${o.what.name} ${o.what.version}, que vem do app «${o.app.name}». O código dele vai rodar dentro de «${ctx.app.name}», com as permissões que você deu a este app. Uma cópia fica guardada: atualizar ou remover «${o.app.name}» não muda este projeto.", "Usar")
            if (!ok) throw BridgeException("cancelled", "O usuário não aceitou o motor")
            withContext(Dispatchers.IO) { pin(data, ctx.services.repo.wwwDir(o.app.id), o) }.also { ctx.audit("forge", "motor ${o.what.id} ${o.what.version} de ${o.app.name}") }.put("reused", false)
        }

        m["forge.removeEngine"] = BridgeMethod { ctx, p ->
            val data = ctx.services.repo.dataDir(ctx.app.id)
            withContext(Dispatchers.IO) {
                val id = p.optString("id")
                if (id.isEmpty() || '/' in id || id.startsWith(".")) throw BridgeException("bad_args", "id do motor inválido")
                val all = readPins(data); val had = all.remove(id) != null
                all.keys().asSequence().filter { it.startsWith("$id@") }.toList().forEach { all.remove(it) }
                if (had) { pins(data).writeText(all.toString()); File(data, "$PINS/$id").wipe() }
                JSONObject().put("removed", had)
            }
        }
    }
}
