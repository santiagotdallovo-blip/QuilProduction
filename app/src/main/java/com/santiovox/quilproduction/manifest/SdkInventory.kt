package com.santiovox.quilproduction.manifest

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.santiovox.quilproduction.runtime.files

/**
 * V5 M-21: o que um app declara do SDK e o que o código dele realmente chama, lado a lado, sem inventar certeza.
 *
 * Catálogo do SDK (gerado por tools/build-skill.py, `assets/sdk-catalog.json`): `functions` são os nomes de `Quil.<espaço>.<função>`;
 * `methods` dizem desde qual versão cada método nativo existe. A partir da 4.10.0 (V5 R6) a versão é EXATA para todos
 * (`sinceExact`): vem do fonte de cada versão 4.x, e `functionsSince` traz a das funções públicas posteriores à 3.5.0 e `optionsSince`,
 * a das opções (`models.load#accelerator`) e campos do manifesto (`manifest#display`). Num catálogo antigo (sem `sinceExact`)
 * "4.0.0" significava "4.0.0 ou mais novo" e o piso inferido não podia afirmar uma versão exata.
 * Funções de 3.5.0 ou antes sem método de mesmo nome continuam sem versão registrada, então a versão mínima inferida é um PISO
 * (o app precisa de pelo menos isto), nunca "a versão com que o app foi gerado".
 */
class SdkCatalog(
    val sdk: String, val functions: Set<String>, val since: Map<String, String>,
    val functionsSince: Map<String, String> = emptyMap(), val optionsSince: Map<String, String> = emptyMap(), val sinceExact: Boolean = false,
) {
    val namespaces: Set<String> = functions.map { it.substringBefore('.') }.toSet()

    /**
     * Versão de entrada de uma função do SDK (a da própria função; senão a do método nativo de mesmo nome) ou de uma opção
     * (`models.load#accelerator`); null se o catálogo não a registra.
     */
    fun versionOf(name: String): String? = functionsSince[name] ?: since[name] ?: optionsSince[name]

    companion object {
        private fun strings(o: JSONObject?): Map<String, String> = o?.let { m -> m.keys().asSequence().associateWith { m.getString(it) } }.orEmpty()

        fun parse(json: String): SdkCatalog {
            val o = JSONObject(json)
            require(o.optString("format") == "quil-sdk-catalog/1") { "catálogo do SDK em formato desconhecido" }
            val f = o.getJSONArray("functions")
            return SdkCatalog(o.getString("sdk"), HashSet<String>(f.length()).also { s -> for (i in 0 until f.length()) s.add(f.getString(i)) },
                strings(o.getJSONObject("methods")), strings(o.optJSONObject("functionsSince")), strings(o.optJSONObject("optionsSince")), o.optBoolean("sinceExact", false))
        }

        fun load(context: Context): SdkCatalog = parse(context.assets.open("sdk-catalog.json").bufferedReader().use { it.readText() })
    }
}

/**
 * Uma função do SDK usada pelo app. [since] é null quando o catálogo não registra a versão dela. [guarded]: o código testa se o módulo
 * existe (`if (Quil.feedback)`, `Quil.errors &&`, `typeof Quil.x`) e só chama a função daquele jeito (nunca por `Quil.call`); num Quil mais
 * antigo ela some em vez de quebrar o app, então não sobe o piso de versão. É uma leitura de texto: não prova que o teste vem antes de cada chamada.
 */
class SdkUse(val name: String, val count: Int, val files: Set<String>, val since: String?, val guarded: Boolean = false)

class SdkFinding(val level: Level, val code: String, val message: String) {
    enum class Level { ERROR, WARN, INFO }
}

/** Uma mudança PROPOSTA no manifesto. Nunca é aplicada sem o usuário (ver [SdkMigration]). */
class ManifestChange(val field: String, val from: String, val to: String, val reason: String)

class SdkReport(
    val appVersion: String,
    val declaredMinQuil: String,
    val declaredTarget: String,
    val declaredPermissions: List<String>,
    val declaredRuntimes: List<String>,
    val dependencies: List<String>,
    val hostSdk: String,
    val used: List<SdkUse>,
    val unknown: List<SdkUse>,
    val dynamicUses: List<String>,
    /** Piso inferido (null = nenhuma função com versão registrada). [floorIsLowerBound]: só num catálogo antigo, "4.0.0" quer dizer "4.0.0 ou mais novo". */
    val inferredMinQuil: String?,
    val floorIsLowerBound: Boolean,
    val functionsWithVersion: Int,
    val findings: List<SdkFinding>,
    val changes: List<ManifestChange>,
    val notAnalyzed: List<String>,
    val filesScanned: Int,
) {
    val hasErrors get() = findings.any { it.level == SdkFinding.Level.ERROR }

    fun toJson(): JSONObject = JSONObject()
        .put("appVersion", appVersion).put("declaredMinQuil", declaredMinQuil).put("declaredTarget", declaredTarget)
        .put("declaredPermissions", JSONArray(declaredPermissions)).put("runtimes", JSONArray(declaredRuntimes))
        .put("dependencies", JSONArray(dependencies)).put("hostSdk", hostSdk)
        .put("used", JSONArray(used.map { JSONObject().put("name", it.name).put("count", it.count).put("since", it.since ?: JSONObject.NULL).put("guarded", it.guarded).put("files", JSONArray(it.files.sorted())) }))
        .put("unknown", JSONArray(unknown.map { JSONObject().put("name", it.name).put("count", it.count).put("files", JSONArray(it.files.sorted())) }))
        .put("dynamicUses", JSONArray(dynamicUses))
        .put("inferredMinQuil", inferredMinQuil ?: JSONObject.NULL).put("floorIsLowerBound", floorIsLowerBound)
        .put("functionsWithVersion", functionsWithVersion).put("filesScanned", filesScanned)
        .put("findings", JSONArray(findings.map { JSONObject().put("level", it.level.name.lowercase()).put("code", it.code).put("message", it.message) }))
        .put("changes", JSONArray(changes.map { JSONObject().put("field", it.field).put("from", it.from).put("to", it.to).put("reason", it.reason) }))
        .put("notAnalyzed", JSONArray(notAnalyzed))
}

object SdkInventory {
    /** Texto de código com os comentários tirados (sem tocar em `http://`): uma menção em comentário não é uma chamada. */
    internal fun stripComments(src: String): String {
        val noBlock = src.replace(Regex("/\\*[\\s\\S]*?\\*/"), " ")
        return noBlock.replace(Regex("(?<![:\\\\'\"`])//[^\\n]*"), " ")
    }

    private val CHAIN = Regex("""\bQuil((?:\s*\.\s*[A-Za-z_$][\w$]*)+)""")
    private val FUNCTION_MEMBERS = setOf("bind", "call", "apply")
    private val CALL_LITERAL = Regex("""\bQuil\s*\.\s*call\s*\(\s*(['"`])([A-Za-z0-9_.]+)\1""")
    private val CALL_ANY = Regex("""\bQuil\s*\.\s*call\s*\(""")
    private val BRACKET = Regex("""\bQuil\s*\[""")
    private val TEXT_FILE = Regex("""(?i).*\.(html?|js|mjs|cjs|jsx|ts|tsx)$""")
    private const val MAX_FILE = 4L * 1024 * 1024

    /** Versões como "3.5.0": maior de duas. */
    private fun max(a: String, b: String) = if (Compatibility.compareVersions(a, b) >= 0) a else b

    /** Os argumentos de uma chamada: do texto logo depois do "(" até o ")" que o fecha (aspas e crases respeitadas; no máximo 4 KB). */
    internal fun argsOf(text: String, from: Int): String {
        var depth = 1
        var quote = 0.toChar()
        var i = from
        val end = minOf(text.length, from + 4096)
        while (i < end) {
            val c = text[i]
            if (quote != 0.toChar()) {
                if (c == '\\') i++ else if (c == quote) quote = 0.toChar()
            } else when (c) {
                '"', '\'', '`' -> quote = c
                '(' -> depth++
                ')' -> if (--depth == 0) return text.substring(from, i)
            }
            i++
        }
        return text.substring(from, end)
    }

    /**
     * [sources]: nome relativo → texto (só código; o chamador já tirou binários e bibliotecas incluídas).
     * [manifest]: o manifesto lido (null se o app não tem). [hostSdk]: versão do Quil que está rodando.
     */
    fun analyze(manifest: QuilManifest?, targetSdkQuil: String, sources: Map<String, String>, catalog: SdkCatalog, hostSdk: String): SdkReport {
        class Acc(var count: Int = 0, val files: MutableSet<String> = sortedSetOf(), var viaCall: Boolean = false)
        val known = sortedMapOf<String, Acc>()
        val allText = StringBuilder()                                          // todo o código sem comentários: onde se procura o teste de existência
        val unknown = sortedMapOf<String, Acc>()
        val dynamic = mutableListOf<String>()
        // opções de uma função que entraram depois dela (models.load#accelerator, 4.9.0): o piso de versão também depende delas
        val optionProbes = catalog.optionsSince.keys.mapNotNull { key ->
            val fn = key.substringBefore('#', ""); val opt = key.substringAfter('#', "")
            if (fn.isEmpty() || opt.isEmpty() || fn !in catalog.functions) null
            else Triple(key, Regex("""\bQuil\s*\.\s*${fn.split('.').joinToString("""\s*\.\s*""") { Regex.escape(it) }}\s*\("""), Regex("""\b${Regex.escape(opt)}\b\s*(?=[:,}])"""))
        }
        for ((file, raw) in sources) {
            val text = stripComments(raw)
            allText.append(text).append('\n')
            for ((key, call, option) in optionProbes) {
                if (call.findAll(text).any { option.containsMatchIn(argsOf(text, it.range.last + 1)) }) known.getOrPut(key) { Acc() }.also { it.count++; it.files.add(file) }
            }
            for (m in CHAIN.findAll(text)) {
                val parts = m.groupValues[1].split('.').map { it.trim() }.filter { it.isNotEmpty() }
                if (parts[0] == "call" || parts[0] !in catalog.namespaces) continue // outro objeto chamado Quil.x ou namespace que o catálogo não conhece: ignora
                if (parts.size < 2 || (parts.size == 2 && parts[1] in FUNCTION_MEMBERS)) {
                    // Quil.login(): função direta. Quil.on, Quil.version e `if (Quil.feedback)`: núcleo ou teste de existência, não contam
                    if (parts[0] in catalog.functions) known.getOrPut(parts[0]) { Acc() }.also { it.count++; it.files.add(file) }
                    continue
                }
                // o maior prefixo que é uma função do catálogo (Quil.termux.internal.run → termux.internal.run)
                val hit = (parts.size downTo 2).map { parts.subList(0, it).joinToString(".") }.firstOrNull { it in catalog.functions }
                val (map, name) = if (hit != null) known to hit else unknown to parts.take(2).joinToString(".")
                map.getOrPut(name) { Acc() }.also { it.count++; it.files.add(file) }
            }
            for (m in CALL_LITERAL.findAll(text)) {
                val method = m.groupValues[2]
                val (map, name) = if (method in catalog.since || method in catalog.functions) known to method else unknown to "call:$method"
                map.getOrPut(name) { Acc() }.also { it.count++; it.files.add(file); it.viaCall = true }
            }
            val callAll = CALL_ANY.findAll(text).count()
            val literal = CALL_LITERAL.findAll(text).count()
            if (callAll > literal) dynamic += "$file: ${callAll - literal} chamada(s) de Quil.call com nome calculado"
            val br = BRACKET.findAll(text).count()
            if (br > 0) dynamic += "$file: $br acesso(s) Quil[...] com nome calculado"
        }

        // o módulo (Quil.feedback) aparece sozinho em algum lugar, fora de uma chamada Quil.feedback.x(): é o teste de existência
        val code = allText.toString()
        fun guardedByExistenceTest(fn: String, a: Acc): Boolean {
            if (a.viaCall || '#' in fn) return false                     // Quil.call('x') não é protegido por Quil.<módulo>; opção também não
            val parts = fn.split('.')
            if (parts.size == 1) return Regex("""\bQuil\s*\.\s*${Regex.escape(fn)}\b(?!\s*[.(])""").containsMatchIn(code) // if (Quil.login) …
            return (1 until parts.size).any { n ->
                Regex("""\bQuil\s*\.\s*${parts.subList(0, n).joinToString("""\s*\.\s*""") { Regex.escape(it) }}\b(?!\s*\.\s*[A-Za-z_$])""").containsMatchIn(code)
            }
        }
        val used = known.map { (n, a) -> SdkUse(n, a.count, a.files, catalog.versionOf(n), guardedByExistenceTest(n, a)) }
        val unknownUses = unknown.map { (n, a) -> SdkUse(n, a.count, a.files, null) }
        val versioned = used.filter { it.since != null }
        val required = versioned.filter { !it.guarded }                   // protegida por teste de existência não sobe o piso
        val floor = required.map { it.since!! }.reduceOrNull(::max)
        // catálogo antigo: "4.0.0" era "4.0.0 ou mais nova". Com versão exata (V5 R6) o piso é a versão em que a função de fato entrou.
        val floorIsLowerBound = floor == "4.0.0" && !catalog.sinceExact
        fun label(name: String) = if ('#' in name) "Quil.${name.substringBefore('#')}({${name.substringAfter('#')}})" else "Quil.$name"

        val declaredMin = manifest?.minQuil.orEmpty()
        val findings = mutableListOf<SdkFinding>()
        val changes = mutableListOf<ManifestChange>()

        if (manifest == null) findings += SdkFinding(SdkFinding.Level.INFO, "no_manifest", "O app não tem manifesto quil+json: não declara versão mínima nem permissões; só o código foi analisado.")
        if (floor != null && Compatibility.compareVersions(floor, hostSdk) > 0) {
            findings += SdkFinding(SdkFinding.Level.ERROR, "host_too_old", "O código usa funções que só existem no Quil $floor${if (floorIsLowerBound) " ou mais novo" else ""}; este Quil é o $hostSdk.")
        }
        if (floor != null && (declaredMin.isEmpty() || Compatibility.compareVersions(declaredMin, floor) < 0)) {
            val v = required.filter { it.since == floor }.take(3).joinToString(", ") { label(it.name) }
            findings += SdkFinding(
                if (declaredMin.isEmpty()) SdkFinding.Level.WARN else SdkFinding.Level.ERROR, "min_quil_too_low",
                (if (declaredMin.isEmpty()) "O manifesto não declara minQuil" else "O manifesto declara minQuil $declaredMin") +
                    ", mas o código chama $v (existe desde a $floor${if (floorIsLowerBound) ", ou depois" else ""}): num Quil mais antigo o app quebra sem aviso na importação.",
            )
            if (manifest != null) changes += ManifestChange("minQuil", declaredMin.ifEmpty { "(ausente)" }, floor, "o código usa $v")
        }
        if (floor != null && !floorIsLowerBound && declaredMin.isNotEmpty() && Compatibility.compareVersions(declaredMin, floor) > 0) {
            findings += SdkFinding(SdkFinding.Level.INFO, "min_quil_higher_than_used",
                "O manifesto exige o Quil $declaredMin, mas as funções com versão registrada existem desde a $floor. Pode haver uso que a análise não vê; confira antes de baixar.")
        }
        val ns = unknownUses.filter { !it.name.startsWith("call:") }
        if (ns.isNotEmpty()) findings += SdkFinding(SdkFinding.Level.WARN, "unknown_function",
            "Chama função que o catálogo do Quil ${catalog.sdk} não tem: " + ns.take(6).joinToString(", ") { "Quil.${it.name}" } + " (removida, renomeada ou erro de digitação).")
        val um = unknownUses.filter { it.name.startsWith("call:") }
        if (um.isNotEmpty()) findings += SdkFinding(SdkFinding.Level.WARN, "unknown_method",
            "Quil.call com método que o Quil ${catalog.sdk} não tem: " + um.take(6).joinToString(", ") { it.name.removePrefix("call:") } + ".")
        if (dynamic.isNotEmpty()) findings += SdkFinding(SdkFinding.Level.INFO, "dynamic_use",
            "${dynamic.size} arquivo(s) com chamadas de nome calculado, que a leitura do texto não resolve; o piso de versão pode estar baixo.")
        manifest?.unknownPermissions?.takeIf { it.isNotEmpty() }?.let {
            findings += SdkFinding(SdkFinding.Level.WARN, "unknown_permission", "Permissão que o Quil não conhece: ${it.joinToString(", ")} (nunca é concedida).")
        }
        val guardedVersioned = versioned.filter { it.guarded }
        if (guardedVersioned.isNotEmpty()) findings += SdkFinding(SdkFinding.Level.INFO, "guarded_use",
            "${guardedVersioned.size} função(ões) são usadas só depois de testar se existem (${guardedVersioned.take(3).joinToString(", ") { "Quil.${it.name}" }}" +
                "${if (guardedVersioned.size > 3) ", …" else ""}): num Quil mais antigo elas somem em vez de quebrar o app, então não sobem o piso de versão.")
        val withoutVersion = used.size - versioned.size
        if (withoutVersion > 0) findings += SdkFinding(SdkFinding.Level.INFO, "version_not_recorded",
            "$withoutVersion de ${used.size} funções usadas não têm versão registrada no catálogo; elas não entram no piso.")

        return SdkReport(
            appVersion = manifest?.version.orEmpty(), declaredMinQuil = declaredMin, declaredTarget = targetSdkQuil,
            declaredPermissions = manifest?.permissions.orEmpty(), declaredRuntimes = manifest?.runtimes.orEmpty(),
            dependencies = manifest?.dependencies?.map { "${it.name} ${it.version}".trim() }.orEmpty(), hostSdk = hostSdk,
            used = used, unknown = unknownUses, dynamicUses = dynamic, inferredMinQuil = floor, floorIsLowerBound = floorIsLowerBound,
            functionsWithVersion = versioned.size, findings = findings, changes = changes,
            notAnalyzed = listOf(
                "Permissões realmente usadas: o catálogo não liga função a permissão, então só as declaradas são listadas.",
                "Fluxo do código: a leitura é do texto (comentários ignorados); nomes montados em tempo de execução não são vistos. " +
                    "Teste de existência (if (Quil.x)): basta aparecer em algum lugar; a leitura não prova que vem antes de cada chamada.",
                if (catalog.sinceExact) "Funções de 3.5.0 ou antes sem método de mesmo nome e opções que o catálogo não registra: não entram no piso de versão."
                else "Versão exata de cada função 4.x: o catálogo só sabe que é 4.0.0 ou mais nova.",
                "Dados, preferências e identidade ficam como estão: nada disto os altera.",
            ),
            filesScanned = sources.size,
        )
    }

    /** Lê o código de um app instalado (pasta www): só texto de código, sem binários, bibliotecas incluídas nem arquivos enormes. */
    fun readSources(www: File, manifest: QuilManifest?): Map<String, String> {
        if (!www.isDirectory) return emptyMap()
        val skip = manifest?.dependencies?.map { it.path.trimStart('/') }.orEmpty().toSet()
        val out = linkedMapOf<String, String>()
        www.files().filter { TEXT_FILE.matches(it.name) && it.length() <= MAX_FILE }.forEach { f ->
            val rel = f.relativeTo(www).invariantSeparatorsPath
            if (rel in skip || rel.contains("node_modules/") || rel.endsWith(".min.js")) return@forEach
            runCatching { out[rel] = f.readText(Charsets.UTF_8) }
        }
        return out
    }

    /** `targetSdkQuil` do relatório de limitações do app (quil.limitations.json), se houver: é o único campo "gerado com" que o app declara. */
    fun declaredTarget(www: File): String = runCatching {
        JSONObject(File(www, "quil.limitations.json").readText(Charsets.UTF_8)).optString("targetSdkQuil", "")
    }.getOrDefault("")

    /** O manifesto do app instalado: `quil.json` do pacote ou o bloco quil+json do HTML de entrada. */
    fun manifestOf(www: File, entry: String, bundle: Boolean): QuilManifest? {
        if (bundle) {
            val qj = File(www, "quil.json")
            if (qj.isFile) (runCatching { ManifestScanner.parse(qj.readText(Charsets.UTF_8)) }.getOrNull() as? ManifestScan.Found)?.let { return it.manifest }
        }
        val html = File(www, if (bundle) entry else "index.html")
        if (!html.isFile) return null
        return (runCatching { ManifestScanner.scan(html) }.getOrNull() as? ManifestScan.Found)?.manifest
    }

    /** Relatório de um app instalado (pasta www). Só lê: não muda nada. */
    fun inspect(context: Context, www: File, entry: String, bundle: Boolean): SdkReport {
        val manifest = manifestOf(www, entry, bundle)
        return analyze(manifest, declaredTarget(www), readSources(www, manifest), SdkCatalog.load(context), com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION)
    }
}
