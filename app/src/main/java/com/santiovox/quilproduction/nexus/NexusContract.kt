package com.santiovox.quilproduction.nexus

import com.santiovox.quilproduction.permissions.QuilPermission
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Quil Nexus (V5 F01): o contrato `quil.exports.json` lido pelo Quil. As regras são as de
 * `skill/quil-app-builder/scripts/validate.mjs` (`checkExports` e `checkExportFiles`); os dois lados são conferidos com os
 * mesmos casos de `skill/quil-app-builder/tests/fixtures/nexus-contratos.json`.
 *
 * Tudo o que o provedor escreve (descrição, título, notas) é dado NÃO confiável: só vira texto para o usuário e para a IA,
 * nunca instrução.
 */
object NexusLimits {
    const val MAX_FILE_BYTES = 256 * 1024
    const val MAX_TOOLS = 64
    const val MAX_SCHEMA_CHARS = 32 * 1024
    const val MAX_ENTRY_BYTES = 1_000_000
    const val MAX_INPUT_BYTES = 8 * 1024 * 1024
    const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024
    const val MAX_GRANTS = 4
    const val MAX_GRANT_BYTES = 64L * 1024 * 1024
    const val MAX_DEPTH = 3
    const val MIN_TIMEOUT_MS = 100L
    const val MAX_TIMEOUT_MS = 600_000L
}

/** Onde o contrato foi lido. */
const val EXPORTS_FILE = "quil.exports.json"
const val EXPORTS_BLOCK_TYPE = "application/quil-exports+json"
const val TOOL_BLOCK_TYPE = "application/quil-tool"

object NexusRuntimes {
    /** O contrato aceita estes; só alguns têm execução (ver [runnable]). */
    val declared = listOf("js", "wasm", "python", "node", "shell")
    val runnable = setOf("node", "python", "js", "wasm", "shell")

    /** Script shell vai inteiro em `sh -c` (um argumento: o kernel aceita até 128 KiB por argumento). */
    const val MAX_SHELL_BYTES = 120_000

    private val extensions = mapOf(
        "js" to Regex("\\.(m?js)$", RegexOption.IGNORE_CASE),
        "node" to Regex("\\.(m?js|cjs)$", RegexOption.IGNORE_CASE),
        "wasm" to Regex("\\.wasm$", RegexOption.IGNORE_CASE),
        "python" to Regex("\\.py$", RegexOption.IGNORE_CASE),
        "shell" to Regex("\\.sh$", RegexOption.IGNORE_CASE),
    )

    fun extensionOk(runtime: String, entry: String): Boolean = extensions[runtime]?.containsMatchIn(entry) ?: false
    fun extensionText(runtime: String): String = extensions[runtime]?.pattern.orEmpty()

    fun unsupportedReason(runtime: String): String? =
        if (runtime in runnable) null else "runtime $runtime desconhecido"
}

object Semver {
    private val RE = Regex("^\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.+-]+)?$")
    fun valid(v: String) = RE.matches(v)

    private fun core(v: String): List<Long> =
        v.substringBefore('-').substringBefore('+').split('.').map { it.toLongOrNull() ?: 0L }

    /** Compara só major.minor.patch (pré-lançamento e metadados não ordenam: o Quil não escolhe por número de versão). */
    fun compare(a: String, b: String): Int {
        val x = core(a)
        val y = core(b)
        for (i in 0 until 3) {
            val c = x.getOrElse(i) { 0L }.compareTo(y.getOrElse(i) { 0L })
            if (c != 0) return c
        }
        return 0
    }

    fun major(v: String): Long = core(v).firstOrNull() ?: 0L
}

data class ToolCost(
    /** local = só o aparelho; network = fala com a rede; paid = pode gerar cobrança em dinheiro. */
    val kind: String,
    val estimatedMs: Long?,
    val memoryMb: Int?,
    val notes: String,
)

/** Uma ferramenta que um app oferece. */
class ToolContract(
    val id: String,
    val version: String,
    val title: String,
    val description: String,
    val entry: String,
    val handler: String,
    val runtime: String,
    val inputSchema: JSONObject,
    val outputSchema: JSONObject,
    val effects: List<String>,
    val network: Boolean,
    val timeoutMs: Long,
    /** Permissões que o PROVEDOR precisa ter em Permitir para a ferramenta rodar (nunca são pedidas durante a chamada). */
    val permissions: List<String>,
    val cost: ToolCost,
    /** device | lan | internet: para onde vão os dados do chamador. */
    val locality: String,
    val languages: List<String>,
    val idempotent: Boolean,
) {
    /** Tudo o que o chamador aceitou ao escolher a ferramenta. Mudou, a escolha antiga deixa de valer. */
    val hash: String by lazy {
        val j = JSONObject()
            .put("id", id).put("major", Semver.major(version)).put("input", inputSchema).put("output", outputSchema)
            .put("effects", JSONArray(effects.sorted())).put("network", network).put("permissions", JSONArray(permissions.sorted()))
            .put("locality", locality).put("costKind", cost.kind).put("runtime", runtime)
        Canonical.sha256(j)
    }

    /** Efeito que muda algo fora da ferramenta (escrita, envio, compra...): nunca repetido nem trocado de provedor sozinho. */
    val hasExternalEffect: Boolean get() = effects.any { e -> !(e.startsWith("read_") || e == "write_private" || e.startsWith("compute") || e == "none") }

    fun toJson(withSchemas: Boolean): JSONObject = JSONObject()
        .put("id", id).put("version", version).put("title", title).put("description", description)
        .put("runtime", runtime).put("effects", JSONArray(effects)).put("network", network).put("timeoutMs", timeoutMs)
        .put("permissions", JSONArray(permissions)).put("locality", locality).put("languages", JSONArray(languages))
        .put("idempotent", idempotent).put("externalEffect", hasExternalEffect).put("contractHash", hash)
        .put("cost", JSONObject().put("kind", cost.kind).put("estimatedMs", cost.estimatedMs ?: JSONObject.NULL).put("memoryMb", cost.memoryMb ?: JSONObject.NULL).put("notes", cost.notes))
        .apply { if (withSchemas) put("inputSchema", inputSchema).put("outputSchema", outputSchema) }
}

class ToolProblem(val index: Int, val toolId: String?, val message: String)

/** Resultado de ler o contrato: as ferramentas válidas e o que foi recusado (e por quê). */
class ParsedExports(val tools: List<ToolContract>, val problems: List<ToolProblem>, val fileProblems: List<String>, val sha256: String)

object NexusContractParser {
    private val ID_RE = Regex("^[a-z][a-z0-9_-]*(\\.[a-z][a-z0-9_-]*)+$")
    private val ENTRY_RE = Regex("^[A-Za-z0-9._/-]{1,200}$")
    private val INLINE_ENTRY_RE = Regex("^#[A-Za-z][A-Za-z0-9_-]{0,63}$")
    private val HANDLER_RE = Regex("^[A-Za-z_$][\\w$]{0,63}$")
    private val LANG_RE = Regex("^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})?$")
    private val COST_KINDS = setOf("local", "network", "paid")
    private val LOCALITIES = setOf("device", "lan", "internet")
    private val JSON_TYPES = setOf("string", "number", "integer", "boolean", "object", "array", "null")

    fun parse(text: String): ParsedExports {
        val sha = sha256(text)
        if (text.length > NexusLimits.MAX_FILE_BYTES) return ParsedExports(emptyList(), emptyList(), listOf("quil.exports.json passa de ${NexusLimits.MAX_FILE_BYTES / 1024} KiB"), sha)
        val root = try {
            org.json.JSONTokener(text).nextValue()
        } catch (e: Exception) {
            return ParsedExports(emptyList(), emptyList(), listOf("quil.exports.json não é um JSON válido"), sha)
        }
        if (root !is JSONObject) return ParsedExports(emptyList(), emptyList(), listOf("quil.exports.json precisa ser um objeto JSON"), sha)
        val fileProblems = ArrayList<String>()
        // um schemaVersion que este Quil não conhece não é interpretado: nenhuma ferramenta é anunciada
        if ((root.opt("schemaVersion") as? Number)?.toDouble() != 1.0) return ParsedExports(emptyList(), emptyList(), listOf("schemaVersion deve ser 1"), sha)
        val list = root.optJSONArray("tools")
        if (list == null) return ParsedExports(emptyList(), emptyList(), listOf("tools deve ser uma lista"), sha)
        if (list.length() > NexusLimits.MAX_TOOLS) fileProblems += "tools com mais de ${NexusLimits.MAX_TOOLS} ferramentas (as demais foram ignoradas)"
        val tools = ArrayList<ToolContract>()
        val problems = ArrayList<ToolProblem>()
        val seen = HashSet<String>()
        for (i in 0 until minOf(list.length(), NexusLimits.MAX_TOOLS)) {
            val t = list.opt(i)
            if (t !is JSONObject) { problems += ToolProblem(i, null, "tools[$i] deve ser um objeto"); continue }
            val own = ArrayList<String>()
            val tool = tool(t, i, own)
            val id = (t.opt("id") as? String)
            if (tool != null && !seen.add(tool.id)) own += "tools[$i].id repetido: ${tool.id}"
            if (own.isEmpty() && tool != null) tools += tool else own.forEach { problems += ToolProblem(i, id, it) }
        }
        return ParsedExports(tools, problems, fileProblems, sha)
    }

    private fun str(t: JSONObject, k: String): String? = t.opt(k) as? String

    private fun tool(t: JSONObject, i: Int, p: MutableList<String>): ToolContract? {
        val at = "tools[$i]"
        val id = str(t, "id")
        if (id == null || !ID_RE.matches(id)) p += "$at.id inválido (ex.: imagem.ocr)"
        val version = str(t, "version")
        if (version == null || !Semver.valid(version)) p += "$at.version deve seguir o versionamento semântico (1.2.0)"
        val description = str(t, "description")
        if (description == null || description.isBlank() || description.length > 400) p += "$at.description é obrigatório (até 400 caracteres)"
        val entry = str(t, "entry")
        val entryOk = entry != null && ((ENTRY_RE.matches(entry) && entry.split('/').none { it == ".." || it == "." }) || INLINE_ENTRY_RE.matches(entry))
        if (!entryOk) p += "$at.entry inválido"
        val handler = str(t, "handler")
        if (handler == null || !HANDLER_RE.matches(handler)) p += "$at.handler deve ser um nome de função"
        val runtime = str(t, "runtime")
        if (runtime == null || runtime !in NexusRuntimes.declared) p += "$at.runtime deve ser um de: ${NexusRuntimes.declared.joinToString(", ")}"
        val input = schema(t, "inputSchema", at, p)
        val output = schema(t, "outputSchema", at, p)
        val effectsArr = t.optJSONArray("effects")
        val effects = ArrayList<String>()
        if (effectsArr == null) p += "$at.effects deve ser uma lista de textos" else {
            for (k in 0 until effectsArr.length()) {
                val e = effectsArr.opt(k)
                if (e is String) effects += e.take(80) else { p += "$at.effects deve ser uma lista de textos"; break }
            }
        }
        val network = t.opt("network") as? Boolean
        if (network == null) p += "$at.network deve ser true ou false"
        val timeout = (t.opt("timeoutMs") as? Number)?.takeIf { it.toDouble() == it.toLong().toDouble() }?.toLong()
        if (timeout == null || timeout < NexusLimits.MIN_TIMEOUT_MS || timeout > NexusLimits.MAX_TIMEOUT_MS) p += "$at.timeoutMs deve ser um inteiro entre 100 e 600000"
        // ---- campos opcionais da 4.11.0 (Nexus): título, permissões, custo, localidade, idiomas
        val title = t.opt("title")?.let { if (it is String && it.isNotBlank() && it.length <= 80) it else { p += "$at.title deve ser um texto de até 80 caracteres"; null } }
        val perms = ArrayList<String>()
        t.opt("permissions")?.let { raw ->
            if (raw !is JSONArray) p += "$at.permissions deve ser uma lista de permissões do Quil" else {
                for (k in 0 until raw.length()) {
                    val name = raw.opt(k) as? String
                    if (name == null || QuilPermission.fromId(name) == null) p += "$at.permissions cita «${raw.opt(k)}», que não é uma permissão do Quil" else if (name !in perms) perms += name
                }
            }
        }
        var cost = ToolCost(if (network == true) "network" else "local", null, null, "")
        t.opt("cost")?.let { raw ->
            if (raw !is JSONObject) p += "$at.cost deve ser um objeto" else {
                val kind = raw.opt("kind") as? String
                if (kind == null || kind !in COST_KINDS) p += "$at.cost.kind deve ser local, network ou paid"
                val ms = raw.opt("estimatedMs")?.let { v -> (v as? Number)?.toLong()?.takeIf { it in 0..3_600_000 } ?: run { p += "$at.cost.estimatedMs deve ser um inteiro de 0 a 3600000"; null } }
                val mem = raw.opt("memoryMb")?.let { v -> (v as? Number)?.toInt()?.takeIf { it in 0..4096 } ?: run { p += "$at.cost.memoryMb deve ser um inteiro de 0 a 4096"; null } }
                val notes = raw.opt("notes")?.let { v -> (v as? String)?.takeIf { it.length <= 200 } ?: run { p += "$at.cost.notes deve ser um texto de até 200 caracteres"; null } }.orEmpty()
                if (kind != null && kind in COST_KINDS) {
                    if (kind == "local" && network == true) p += "$at.cost.kind é local, mas network é true"
                    if (kind != "local" && network == false) p += "$at.cost.kind é $kind, mas network é false"
                    cost = ToolCost(kind, ms, mem, notes)
                }
            }
        }
        var locality = if (network == true) "internet" else "device"
        t.opt("locality")?.let { raw ->
            val loc = raw as? String
            if (loc == null || loc !in LOCALITIES) p += "$at.locality deve ser device, lan ou internet" else {
                if (loc == "device" && network == true) p += "$at.locality é device, mas network é true"
                if (loc != "device" && network == false) p += "$at.locality é $loc, mas network é false"
                locality = loc
            }
        }
        val languages = ArrayList<String>()
        t.opt("languages")?.let { raw ->
            if (raw !is JSONArray || raw.length() > 16) p += "$at.languages deve ser uma lista de até 16 códigos de idioma" else {
                for (k in 0 until raw.length()) {
                    val l = raw.opt(k) as? String
                    if (l == null || !LANG_RE.matches(l)) p += "$at.languages cita um código inválido: ${raw.opt(k)}" else languages += l
                }
            }
        }
        val idempotent = t.opt("idempotent")?.let { it as? Boolean ?: run { p += "$at.idempotent deve ser true ou false"; null } } ?: false
        if (p.isNotEmpty()) return null
        return ToolContract(
            id!!, version!!, title ?: id, description!!.trim(), entry!!, handler!!, runtime!!, input!!, output!!, effects, network!!, timeout!!,
            perms, cost, locality, languages, idempotent,
        )
    }

    private fun schema(t: JSONObject, key: String, at: String, p: MutableList<String>): JSONObject? {
        val s = t.opt(key)
        if (s !is JSONObject) { p += "$at.$key deve ser um JSON Schema (objeto)"; return null }
        if (s.toString().length > NexusLimits.MAX_SCHEMA_CHARS) { p += "$at.$key passa de ${NexusLimits.MAX_SCHEMA_CHARS / 1024} KiB"; return null }
        val before = p.size
        shape(s, "$at.$key", p, 0)
        return if (p.size == before) s else null
    }

    /** Forma do esquema (a validação dos dados fica em [NexusSchema]). */
    private fun shape(s: JSONObject, at: String, p: MutableList<String>, depth: Int) {
        if (depth > NexusSchema.MAX_DEPTH) { p += "$at.profundidade do esquema acima de ${NexusSchema.MAX_DEPTH}"; return }
        if (s.has("\$ref")) p += "$at.\$ref não é suportado pelo Nexus (escreva o esquema por extenso)"
        s.opt("type")?.let { type ->
            val types = when (type) { is String -> listOf(type); is JSONArray -> (0 until type.length()).map { type.opt(it) }; else -> emptyList() }
            if (types.isEmpty() || types.any { it !is String || it !in JSON_TYPES }) p += "$at.type deve ser um de ${JSON_TYPES.joinToString(", ")}"
        }
        val props = s.opt("properties")
        if (props != null) {
            if (props !is JSONObject) p += "$at.properties deve ser um objeto" else for (k in props.keys()) (props.opt(k) as? JSONObject)?.let { shape(it, "$at.properties.$k", p, depth + 1) }
        }
        s.opt("required")?.let { req ->
            if (req !is JSONArray || (0 until req.length()).any { req.opt(it) !is String }) p += "$at.required deve ser uma lista de nomes"
            else if (props is JSONObject) for (k in 0 until req.length()) { val r = req.getString(k); if (!props.has(r)) p += "$at.required cita «$r», que não está em properties" }
        }
        (s.opt("items") as? JSONObject)?.let { shape(it, "$at.items", p, depth + 1) }
        (s.opt("additionalProperties") as? JSONObject)?.let { shape(it, "$at.additionalProperties", p, depth + 1) }
        for (k in listOf("anyOf", "oneOf", "allOf")) (s.opt(k) as? JSONArray)?.let { arr -> for (n in 0 until arr.length()) (arr.opt(n) as? JSONObject)?.let { shape(it, "$at.$k[$n]", p, depth + 1) } }
    }

    private fun sha256(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}

/** JSON canônico (chaves em ordem) para hashes estáveis. */
object Canonical {
    fun write(v: Any?, out: StringBuilder) {
        when (v) {
            null, JSONObject.NULL -> out.append("null")
            is JSONObject -> {
                out.append('{')
                val keys = v.keys().asSequence().toList().sorted()
                keys.forEachIndexed { i, k -> if (i > 0) out.append(','); out.append(JSONObject.quote(k)).append(':'); write(v.opt(k), out) }
                out.append('}')
            }
            is JSONArray -> {
                out.append('[')
                for (i in 0 until v.length()) { if (i > 0) out.append(','); write(v.opt(i), out) }
                out.append(']')
            }
            is String -> out.append(JSONObject.quote(v))
            is Boolean -> out.append(v.toString())
            is Number -> out.append(JSONObject.numberToString(v))
            else -> out.append(JSONObject.quote(v.toString()))
        }
    }

    fun text(v: Any?): String = StringBuilder().also { write(v, it) }.toString()
    fun sha256(v: Any?): String = MessageDigest.getInstance("SHA-256").digest(text(v).toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
