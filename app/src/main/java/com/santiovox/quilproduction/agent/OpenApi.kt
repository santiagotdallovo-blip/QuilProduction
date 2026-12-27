package com.santiovox.quilproduction.agent

import org.json.JSONArray
import org.json.JSONObject
import org.snakeyaml.engine.v2.api.Load
import org.snakeyaml.engine.v2.api.LoadSettings
import java.net.URI
import java.net.URLEncoder

/**
 * Lê uma descrição OpenAPI 3.x ou Swagger 2.0 (JSON ou YAML) e a transforma em operações que o agente pode chamar: nome, campos com esquema e a
 * montagem do pedido HTTP. Puro, testado na JVM. O texto do documento é dado de terceiros: descrições não mudam regra nenhuma, e um valor de campo não
 * consegue sair do caminho que a operação declara.
 */
object OpenApi {
    /** [where]: path, query ou header. */
    class Param(val name: String, val where: String, val required: Boolean, val schema: JSONObject)
    /** [form]: o corpo vai como formulário; senão, JSON. */
    class Op(val id: String, val method: String, val path: String, val title: String, val description: String, val params: List<Param>, val body: JSONObject?, val bodyRequired: Boolean, val form: Boolean) {
        val reads get() = method == "GET" || method == "HEAD"
    }
    /** [kind]: none, bearer, basic, header ou query. */
    class Auth(val kind: String, val name: String = "", val note: String = "")
    class Spec(val title: String, val version: String, val base: String, val ops: List<Op>, val auth: Auth, val skipped: List<String>)
    class Prepared(val method: String, val url: String, val headers: Map<String, String>, val body: String?, val type: String?)

    const val MAX_TEXT = 10 * 1024 * 1024
    private const val MAX_OPS = 2_000
    private val METHODS = listOf("get", "post", "put", "patch", "delete", "head")
    /** Cabeçalhos que a descrição não pode pedir ao modelo: são da conexão ou da chave. */
    private val RESERVED = setOf("authorization", "proxy-authorization", "cookie", "host", "content-length", "transfer-encoding", "connection")

    private fun bad(message: String) = AgentException("bad_spec", message)

    /** JSON do documento, venha ele em JSON ou YAML. */
    fun json(text: String): JSONObject {
        if (text.length > MAX_TEXT) throw bad("O documento passa de ${MAX_TEXT / 1048576} MB.")
        val t = text.trim().removePrefix("\uFEFF")
        if (t.startsWith("{")) return runCatching { JSONObject(t) }.getOrElse { throw bad("O documento não é um JSON válido: ${it.message?.take(120)}") }
        val y = try { Load(LoadSettings.builder().setCodePointLimit(MAX_TEXT).setMaxAliasesForCollections(50).build()).loadFromString(t) } catch (e: RuntimeException) { throw bad("O documento não é YAML nem JSON válido: ${e.message?.lineSequence()?.firstOrNull()?.take(160)}") }
        return tree(y, 0) as? JSONObject ?: throw bad("O documento não descreve uma API.")
    }

    private fun tree(v: Any?, depth: Int): Any = when {
        depth > 100 -> throw bad("O documento tem níveis demais.")
        v is Map<*, *> -> JSONObject().apply { v.forEach { (k, x) -> put(k.toString(), tree(x, depth + 1)) } }
        v is Iterable<*> -> JSONArray().apply { v.forEach { put(tree(it, depth + 1)) } }
        else -> v ?: JSONObject.NULL
    }

    /** [from]: de onde o documento veio, para um servidor declarado como caminho relativo. */
    fun parse(doc: JSONObject, from: String? = null): Spec {
        val two = doc.optString("swagger").startsWith("2")
        if (!two && !doc.optString("openapi").startsWith("3")) throw bad("Não é uma descrição OpenAPI 3 nem Swagger 2.")
        val info = doc.optJSONObject("info") ?: JSONObject()
        val paths = doc.optJSONObject("paths") ?: throw bad("O documento não declara nenhum caminho (paths).")
        val ops = ArrayList<Op>(); val skipped = ArrayList<String>(); val used = HashSet<String>()
        for (path in paths.keys()) {
            val item = deref(doc, paths.optJSONObject(path) ?: continue)
            if (!path.startsWith("/")) continue
            for (m in METHODS) {
                val o = item.optJSONObject(m) ?: continue
                if (ops.size >= MAX_OPS) { skipped += "operações além de $MAX_OPS"; break }
                val op = try { operation(doc, two, path, m, item, o, used) } catch (e: AgentException) { skipped += "${m.uppercase()} $path: ${e.message}"; continue }
                ops += op
            }
        }
        if (ops.isEmpty()) throw bad("Nenhuma operação desta API pode ser usada" + (skipped.firstOrNull()?.let { " ($it)" } ?: "") + ".")
        return Spec(info.optString("title").take(80).ifEmpty { "API" }, info.optString("version").take(30), base(doc, two, from), ops, auth(doc, two), skipped)
    }

    private fun operation(doc: JSONObject, two: Boolean, path: String, m: String, item: JSONObject, o: JSONObject, used: MutableSet<String>): Op {
        val all = LinkedHashMap<String, JSONObject>()
        for (src in listOf(item, o)) src.optJSONArray("parameters")?.let { a -> for (i in 0 until a.length()) deref(doc, a.getJSONObject(i)).let { all[it.optString("in") + ":" + it.optString("name")] = it } }
        val params = ArrayList<Param>(); var body: JSONObject? = null; var need = false; var form = false
        val fields = JSONObject(); val needFields = JSONArray()
        for (p in all.values) {
            val name = p.optString("name"); val where = p.optString("in")
            val schema = if (two && where != "body") JSONObject().also { s -> for (k in listOf("type", "format", "enum", "items", "default", "minimum", "maximum")) if (p.has(k)) s.put(k, if (k == "items") inline(doc, p.getJSONObject(k)) else p.get(k)) }
                else inline(doc, p.optJSONObject("schema") ?: p.optJSONObject("content")?.let { c -> c.keys().asSequence().firstOrNull()?.let { c.optJSONObject(it)?.optJSONObject("schema") } } ?: JSONObject().put("type", "string"))
            if (p.optString("description").isNotEmpty()) schema.put("description", p.optString("description").take(400))
            when (where) {
                "path", "query" -> params += Param(name, where, where == "path" || p.optBoolean("required"), schema)
                "header" -> if (name.lowercase() !in RESERVED) params += Param(name, where, p.optBoolean("required"), schema)
                "body" -> { body = schema; need = p.optBoolean("required") }
                "formData" -> { if (p.optString("type") == "file") throw AgentException("unsupported", "envia arquivo"); form = true; fields.put(name, schema); if (p.optBoolean("required")) needFields.put(name) }
            }
        }
        if (form) { body = JSONObject().put("type", "object").put("properties", fields).put("required", needFields); need = needFields.length() > 0 }
        o.optJSONObject("requestBody")?.let { raw ->
            val rb = deref(doc, raw); val content = rb.optJSONObject("content") ?: JSONObject(); need = rb.optBoolean("required")
            val types = content.keys().asSequence().toList()
            val type = types.firstOrNull { it.substringBefore(';').trim().let { t -> t == "application/json" || t.endsWith("+json") } } ?: types.firstOrNull { it.startsWith("application/x-www-form-urlencoded") } ?: types.firstOrNull { it == "*/*" }
            if (type == null) { if (need && types.isNotEmpty()) throw AgentException("unsupported", "corpo ${types.first()}") }
            else { form = type.startsWith("application/x-www"); body = inline(doc, content.optJSONObject(type)?.optJSONObject("schema") ?: JSONObject().put("type", "object")) }
        }
        val raw = o.optString("operationId").ifEmpty { m + "_" + path.trim('/').replace(Regex("[{}]"), "") }.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(44).ifEmpty { m }
        var id = raw; var n = 2; while (!used.add(id)) id = "${raw}_${n++}"
        return Op(id, m.uppercase(), path, o.optString("summary").take(120).ifEmpty { "${m.uppercase()} $path" }, o.optString("description").take(600), params, body, need, form)
    }

    private fun base(doc: JSONObject, two: Boolean, from: String?): String {
        val raw = if (two) {
            val schemes = doc.optJSONArray("schemes"); val https = schemes == null || (0 until schemes.length()).any { schemes.optString(it) == "https" }
            val host = doc.optString("host"); if (host.isEmpty()) doc.optString("basePath", "/") else (if (https) "https://" else "http://") + host + doc.optString("basePath")
        } else doc.optJSONArray("servers")?.optJSONObject(0)?.let { s ->
            var u = s.optString("url"); s.optJSONObject("variables")?.let { v -> v.keys().forEach { k -> u = u.replace("{$k}", v.optJSONObject(k)?.optString("default").orEmpty()) } }; u
        } ?: "/"
        val whole = if (raw.contains("://")) raw else runCatching { from?.let { URI(it).resolve(raw).toString() } }.getOrNull().orEmpty()
        return whole.trimEnd('/')
    }

    private fun auth(doc: JSONObject, two: Boolean): Auth {
        val all = (if (two) doc.optJSONObject("securityDefinitions") else doc.optJSONObject("components")?.optJSONObject("securitySchemes")) ?: return Auth("none")
        val found = all.keys().asSequence().mapNotNull { all.optJSONObject(it) }.map { deref(doc, it) }.mapNotNull { s ->
            when (s.optString("type")) {
                "http" -> if (s.optString("scheme").equals("basic", true)) Auth("basic") else if (s.optString("scheme").equals("bearer", true)) Auth("bearer") else null
                "basic" -> Auth("basic")
                "apiKey" -> when (s.optString("in")) { "header" -> s.optString("name").let { if (it.equals("authorization", true)) Auth("bearer") else Auth("header", it) }; "query" -> Auth("query", s.optString("name")); else -> null }
                "oauth2", "openIdConnect" -> Auth("bearer", note = "Esta API usa login (OAuth). Cole um token de acesso; o Quil não o renova.")
                else -> null
            }
        }.toList()
        return found.minByOrNull { listOf("bearer", "header", "basic", "query").indexOf(it.kind) + if (it.note.isNotEmpty()) 10 else 0 } ?: Auth("none")
    }

    // ------------------------------------------------------------------ referências

    private fun deref(doc: JSONObject, o: JSONObject): JSONObject {
        var cur = o
        repeat(10) {
            val ref = cur.optString("\$ref"); if (ref.isEmpty()) return cur
            if (!ref.startsWith("#/")) throw AgentException("unsupported", "depende de outro documento ($ref)".take(120))
            var at: Any? = doc
            for (part in ref.removePrefix("#/").split('/')) { val k = java.net.URLDecoder.decode(part.replace("+", "%2B"), "UTF-8").replace("~1", "/").replace("~0", "~"); at = (at as? JSONObject)?.opt(k) }
            cur = at as? JSONObject ?: throw AgentException("unsupported", "referência que não existe ($ref)".take(120))
        }
        throw AgentException("unsupported", "referências em círculo")
    }

    /** Esquema sem `$ref`: o que se repete dentro de si vira um objeto livre, e o tamanho tem teto para caber na conversa com o modelo. */
    private fun inline(doc: JSONObject, s: JSONObject): JSONObject { val left = intArrayOf(400); return inline(doc, s, emptyList(), left) }
    private fun inline(doc: JSONObject, s: JSONObject, open: List<String>, left: IntArray): JSONObject {
        val ref = s.optString("\$ref")
        if (ref in open || open.size > 6 || left[0]-- <= 0) return JSONObject().put("type", "object")
        val o = if (ref.isEmpty()) s else deref(doc, s); val next = if (ref.isEmpty()) open else open + ref
        val out = JSONObject()
        for (k in o.keys()) when (k) {
            "properties" -> out.put(k, JSONObject().also { p -> o.optJSONObject(k)?.let { q -> q.keys().forEach { n -> q.optJSONObject(n)?.let { v -> if (!v.optBoolean("readOnly")) p.put(n, inline(doc, v, next, left)) } } } })
            "items", "additionalProperties", "not" -> out.put(k, o.optJSONObject(k)?.let { inline(doc, it, next, left) } ?: o.get(k))
            "allOf", "anyOf", "oneOf" -> out.put(k, JSONArray().also { a -> o.optJSONArray(k)?.let { b -> for (i in 0 until b.length()) b.optJSONObject(i)?.let { a.put(inline(doc, it, next, left)) } } })
            "type", "format", "enum", "const", "default", "required", "minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems", "pattern" -> out.put(k, o.get(k))
            "description" -> out.put(k, o.optString(k).take(240))
            "nullable" -> Unit
        }
        return out
    }

    // ------------------------------------------------------------------ chamada

    /** O esquema de entrada da ferramenta: os parâmetros pelo nome e o corpo em `body`. */
    fun input(op: Op): JSONObject {
        val p = JSONObject(); val need = JSONArray()
        for (x in op.params) { p.put(field(op, x), x.schema); if (x.required) need.put(field(op, x)) }
        op.body?.let { p.put("body", it); if (op.bodyRequired) need.put("body") }
        if (op.reads) p.put(NEXT, JSONObject().put("type", "string").put("description", "endereço da próxima página, como veio em «next» na resposta anterior"))
        return JSONObject().put("type", "object").put("properties", p).put("required", need)
    }

    const val NEXT = "_next"
    /** Dois parâmetros com o mesmo nome em lugares diferentes, ou um chamado `body`, ganham o lugar no nome. */
    private fun field(op: Op, p: Param) = if (p.name == "body" || p.name == NEXT || op.params.count { it.name == p.name } > 1) "${p.where}_${p.name}" else p.name

    fun prepare(op: Op, base: String, args: JSONObject): Prepared {
        val next = args.optString(NEXT)
        if (next.isNotEmpty() && op.reads) {
            val to = runCatching { URI(base + "/").resolve(next) }.getOrNull(); val home = URI(base)
            if (to == null || to.scheme != home.scheme || to.host != home.host || to.port != home.port || to.rawUserInfo != null) throw AgentException("bad_args", "A próxima página precisa estar no mesmo servidor.")
            return Prepared(op.method, to.toString(), emptyMap(), null, null)
        }
        var path = op.path; val query = ArrayList<String>(); val headers = LinkedHashMap<String, String>()
        for (p in op.params) {
            val v = args.opt(field(op, p)).takeIf { it != null && it != JSONObject.NULL }
            if (v == null) { if (p.required) throw AgentException("bad_args", "Falta «${field(op, p)}»."); continue }
            when (p.where) {
                "path" -> {
                    val t = (if (v is JSONArray) (0 until v.length()).joinToString(",") { v.get(it).toString() } else v.toString())
                    if (t.isEmpty() || t == "." || t == "..") throw AgentException("bad_args", "Valor inválido em «${p.name}».")
                    path = path.replace("{${p.name}}", enc(t))
                }
                "query" -> if (v is JSONArray) for (i in 0 until v.length()) query += enc(p.name) + "=" + enc(v.get(i).toString()) else query += enc(p.name) + "=" + enc(v.toString())
                "header" -> v.toString().let { t -> if (t.any { it < ' ' || it.code > 126 }) throw AgentException("bad_args", "Valor inválido no cabeçalho «${p.name}»."); headers[p.name] = t }
            }
        }
        if ('{' in path) throw AgentException("bad_args", "Falta um valor do caminho ${op.path}.")
        val body = args.opt("body").takeIf { op.body != null && it != null && it != JSONObject.NULL }
        if (body == null && op.bodyRequired) throw AgentException("bad_args", "Falta «body».")
        val text = when {
            body == null -> null
            !op.form -> (body as? JSONObject)?.toString() ?: (body as? JSONArray)?.toString() ?: JSONObject.wrap(body).let { if (it is String) JSONObject.quote(it) else it.toString() }
            else -> (body as? JSONObject)?.let { b -> b.keys().asSequence().joinToString("&") { enc(it) + "=" + enc(b.get(it).toString()) } } ?: throw AgentException("bad_args", "«body» precisa ser um objeto.")
        }
        return Prepared(op.method, base + path + if (query.isEmpty()) "" else "?" + query.joinToString("&"), headers, text, text?.let { if (op.form) "application/x-www-form-urlencoded" else "application/json" })
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20").replace("%7E", "~")
}
