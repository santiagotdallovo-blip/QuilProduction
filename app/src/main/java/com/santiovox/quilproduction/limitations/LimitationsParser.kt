package com.santiovox.quilproduction.limitations

import com.santiovox.quilproduction.runtime.Redactor
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

/**
 * Registro de limitações percebidas pelas IAs (V5 item 16): o metadado que um app traz sobre o que a IA que o gerou não
 * conseguiu fazer no Quil. Este arquivo só LÊ e VALIDA: o resultado é dado inerte (texto limpo), que nunca vira código,
 * permissão, URL clicável nem instrução para outra IA. Quem grava e mostra é o [LimitationsStore].
 */
object LimitationLimits {
    /** Limites iniciais do contrato (ajustáveis depois de medidos). Passar do limite avisa; o arquivo original nunca é alterado. */
    const val MAX_REPORT_BYTES = 256 * 1024
    const val MAX_ITEMS = 100
    const val MAX_SUMMARY = 200
    const val MAX_DETAIL = 2_000
    const val MAX_ID = 64
    const val MAX_FEATURE = 80
}

/** Classes aceitas, na ordem do contrato. `app_defect` não é limitação da plataforma: fica à parte até o usuário reclassificar. */
object LimitationKinds {
    val ALL = listOf(
        "sdk_gap", "documentation_gap", "runtime_gap", "android_restriction", "hardware_gap", "account_gap",
        "permission_gap", "configuration", "app_defect", "unknown",
    )
    val LABELS = mapOf(
        "sdk_gap" to "SDK", "documentation_gap" to "Documentação", "runtime_gap" to "Runtime", "android_restriction" to "Android",
        "hardware_gap" to "Hardware", "account_gap" to "Conta", "permission_gap" to "Permissão", "configuration" to "Configuração",
        "app_defect" to "Defeito do app", "unknown" to "Desconhecido",
    )
    private val ALIASES = mapOf(
        "sdk" to "sdk_gap", "api" to "sdk_gap", "docs" to "documentation_gap", "doc" to "documentation_gap", "doc_gap" to "documentation_gap",
        "documentation" to "documentation_gap", "runtime" to "runtime_gap", "android" to "android_restriction",
        "platform" to "android_restriction", "hardware" to "hardware_gap", "account" to "account_gap", "permission" to "permission_gap",
        "config" to "configuration", "app" to "app_defect", "bug" to "app_defect", "app_bug" to "app_defect",
    )

    /** Classe canônica e se o texto declarado foi reconhecido (senão `unknown`). */
    fun normalize(raw: String?): Pair<String, Boolean> {
        val k = raw.orEmpty().trim().lowercase(Locale.ROOT).replace('-', '_').replace(' ', '_')
        if (k in ALL) return k to true
        ALIASES[k]?.let { return it to true }
        return "unknown" to false
    }

    /** Defeito do próprio app: não entra na lista de limitações do Quil até alguém reclassificar. */
    fun isPlatform(kind: String) = kind != "app_defect"
}

/** Quanto a IA diz saber. A confiança declarada NUNCA muda o estado sozinha: só o usuário confirma. */
object LimitationConfidence {
    val ALL = listOf("hypothesis", "reported", "reproduced")
    val LABELS = mapOf("hypothesis" to "hipótese", "reported" to "relatada", "reproduced" to "reproduzida pela IA")
}

object LimitationStates {
    val ALL = listOf("reported", "reproduced", "confirmed", "mitigated", "fixed", "regression", "discarded")
    val LABELS = mapOf(
        "reported" to "Relatada", "reproduced" to "Reproduzida", "confirmed" to "Confirmada", "mitigated" to "Mitigada",
        "fixed" to "Corrigida", "regression" to "Regressão", "discarded" to "Descartada",
    )
}

object LimitationEvents {
    val LABELS = mapOf(
        "reported" to "relato", "stale" to "relato antigo", "to_check" to "conferir de novo", "checked" to "conferida", "merged" to "unida", "split" to "separada",
        "test" to "teste", "queued" to "na fila da IA", "unqueued" to "fora da fila",
    )
}

class LimitationItem(
    val id: String,
    /** Recurso do Quil em minúsculas, como no catálogo (`ar.anchors`, `linux.exec`). */
    val feature: String,
    val summary: String,
    val impact: String,
    val evidence: String,
    val kind: String,
    val confidence: String,
    val workaround: String,
    val requestedChange: String,
) {
    /** Mesmo recurso + mesma causa (resumo normalizado) = mesma limitação, qualquer que seja o app ou a versão. */
    val key: String get() = LimitationKey.of(feature, summary)

    /** Para comparar itens com o mesmo id: iguais em tudo = repetição inofensiva; diferentes = ambíguo. */
    internal fun signature(): String = listOf(id, feature, summary, impact, evidence, kind, confidence, workaround, requestedChange).joinToString("\u0001")
}

class LimitationReport(
    /** De onde veio: `quil.limitations.json` ou o bloco do HTML. */
    val source: String,
    val schemaVersion: Int,
    /** Versão que o relatório diz descrever. Informativa: quem manda é a versão instalada, atribuída pelo importador. */
    val declaredAppVersion: String,
    val targetSdkQuil: String,
    val items: List<LimitationItem>,
    /** Itens recusados por inválidos ou ambíguos. */
    val rejected: Int,
    val warnings: List<String>,
    val bytes: Int,
    /** SHA-256 do texto do relatório: a mesma importação repetida não duplica nada. */
    val sha256: String,
)

sealed interface LimitationsScan {
    /** O pacote não traz relatório (diferente de um relatório com lista vazia, que é válido). */
    data object Absent : LimitationsScan
    data class Found(val report: LimitationReport) : LimitationsScan
    data class Invalid(val source: String, val reason: String) : LimitationsScan
}

object LimitationKey {
    fun normalizeText(s: String): String {
        val plain = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
        return plain.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
    }

    fun of(feature: String, summary: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(normalizeText(summary).toByteArray(Charsets.UTF_8))
        return feature.lowercase(Locale.ROOT) + "#" + digest.joinToString("") { "%02x".format(it) }.take(20)
    }
}

/** Limpeza de texto: o que vem do relatório é só texto, sem controle, sem inversão de direção e sem marcação ativa. */
object LimitationText {
    class Cleaned(val text: String, val truncated: Boolean, val active: Boolean)

    private val INVISIBLE = Regex("[\\u00AD\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF]")
    private val ACTIVE = Regex(
        "(?i)<\\s*/?\\s*(script|iframe|object|embed|svg|img|link|meta|style|form|base|video|audio)\\b|javascript\\s*:|vbscript\\s*:|" +
            "data\\s*:\\s*text/html|\\bon[a-z]{3,20}\\s*=",
    )

    fun clean(raw: String, max: Int, multiline: Boolean = false): Cleaned {
        val active = ACTIVE.containsMatchIn(raw)
        var s = INVISIBLE.replace(raw.replace("\r\n", "\n").replace('\r', '\n'), "")
        s = if (multiline) {
            s.replace('\t', ' ').filter { it == '\n' || !it.isISOControl() }.replace(Regex("\n{3,}"), "\n\n").replace(Regex("[ ]{2,}"), " ")
        } else {
            s.filter { !it.isISOControl() || it == '\n' || it == '\t' }.replace(Regex("\\s+"), " ")
        }
        // segredos colados de um log (token, chave, senha) são mascarados já na entrada: o índice local nunca os guarda.
        // Depois de tirar os caracteres invisíveis, para que um zero-width no meio de "Bearer" não escape da máscara.
        s = Redactor.clean(s) ?: s
        // "<" e ">" viram aspas angulares simples: o texto não pode ser relido como marcação por quem o receber depois
        s = s.replace('<', '‹').replace('>', '›').trim()
        if (s.length <= max) return Cleaned(s, false, active)
        var cut = s.take(max - 1)
        if (cut.isNotEmpty() && Character.isHighSurrogate(cut.last())) cut = cut.dropLast(1)
        return Cleaned(cut.trimEnd() + "…", true, active)
    }
}

object LimitationsParser {
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val FEATURE = Regex("^[a-z0-9][a-z0-9._-]{0,79}$")
    private val APP_VERSION = Regex("^[0-9A-Za-z][0-9A-Za-z._+\\-]{0,23}$")
    private val SDK_VERSION = Regex("^\\d{1,3}(\\.\\d{1,4}){0,2}$")
    private val KNOWN_ITEM_FIELDS = setOf("id", "feature", "summary", "impact", "evidence", "kind", "confidence", "workaround", "requestedChange")

    fun parse(text: String, source: String): LimitationsScan {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size > LimitationLimits.MAX_REPORT_BYTES) {
            return LimitationsScan.Invalid(
                source,
                "o relatório tem ${bytes.size / 1024} KiB (o limite é ${LimitationLimits.MAX_REPORT_BYTES / 1024} KiB); não foi lido, e o arquivo original continua intacto",
            )
        }
        val root = try {
            JSONObject(text.trim().trimStart('\uFEFF'))
        } catch (e: JSONException) {
            return LimitationsScan.Invalid(source, "JSON inválido (${(e.message ?: "").take(120)})")
        }
        val warnings = mutableListOf<String>()
        val schema = when (val v = root.opt("schemaVersion")) {
            null, JSONObject.NULL -> { warnings += "schemaVersion ausente; lido como 1"; 1 }
            is Int -> v
            is Long -> v.toInt()
            else -> return LimitationsScan.Invalid(source, "schemaVersion deve ser um número inteiro")
        }
        if (schema != 1) return LimitationsScan.Invalid(source, "schemaVersion $schema não é suportado por esta versão do Quil (aceita 1)")

        val declared = (root.opt("appVersion") as? String).orEmpty().trim()
        val appVersion = if (declared.isEmpty() || APP_VERSION.matches(declared)) declared else { warnings += "appVersion inválida ignorada"; "" }
        val sdkDeclared = (root.opt("targetSdkQuil") as? String).orEmpty().trim()
        val targetSdk = if (sdkDeclared.isEmpty() || SDK_VERSION.matches(sdkDeclared)) sdkDeclared else { warnings += "targetSdkQuil inválida ignorada"; "" }

        val rawItems = when (val v = root.opt("items")) {
            null, JSONObject.NULL -> { warnings += "o relatório não tem a lista items; lido como vazio"; JSONArray() }
            is JSONArray -> v
            else -> return LimitationsScan.Invalid(source, "items deve ser uma lista")
        }
        if (rawItems.length() > LimitationLimits.MAX_ITEMS) {
            warnings += "o relatório tem ${rawItems.length()} itens; só os primeiros ${LimitationLimits.MAX_ITEMS} entram (o original não foi alterado)"
        }

        var rejected = 0
        var truncatedFields = 0
        var activeFields = 0
        var unknownFields = 0
        val seenId = LinkedHashMap<String, LimitationItem>()
        val ambiguousIds = mutableSetOf<String>()
        val order = mutableListOf<String>()
        for (i in 0 until minOf(rawItems.length(), LimitationLimits.MAX_ITEMS)) {
            val obj = rawItems.optJSONObject(i)
            if (obj == null) { rejected++; warnings += "item ${i + 1}: não é um objeto"; continue }
            val keys = obj.keys().asSequence().toList()
            unknownFields += keys.count { it !in KNOWN_ITEM_FIELDS }

            fun field(name: String, max: Int, multiline: Boolean = false): String {
                val v = obj.opt(name)
                if (v == null || v == JSONObject.NULL) return ""
                if (v !is String) { warnings += "item ${i + 1}: $name deve ser texto; ignorado"; return "" }
                val c = LimitationText.clean(v, max, multiline)
                if (c.truncated) truncatedFields++
                if (c.active) activeFields++
                return c.text
            }

            val id = (obj.opt("id") as? String).orEmpty().trim()
            if (!ID.matches(id)) { rejected++; warnings += "item ${i + 1}: id inválido (use 1 a ${LimitationLimits.MAX_ID} caracteres [A-Za-z0-9._-])"; continue }
            val featureRaw = (obj.opt("feature") as? String).orEmpty().trim().lowercase(Locale.ROOT)
            if (!FEATURE.matches(featureRaw)) { rejected++; warnings += "item «$id»: feature inválida (use o nome do recurso, como ar.anchors)"; continue }
            val summary = field("summary", LimitationLimits.MAX_SUMMARY)
            if (summary.isEmpty()) { rejected++; warnings += "item «$id»: summary obrigatório"; continue }
            val impact = field("impact", LimitationLimits.MAX_DETAIL, true)
            val evidence = field("evidence", LimitationLimits.MAX_DETAIL, true)
            val workaround = field("workaround", LimitationLimits.MAX_DETAIL, true)
            val requested = field("requestedChange", LimitationLimits.MAX_DETAIL, true)
            val (kind, kindKnown) = LimitationKinds.normalize(obj.opt("kind") as? String)
            if (!kindKnown && obj.has("kind")) warnings += "item «$id»: kind não reconhecido; guardado como unknown"
            var confidence = (obj.opt("confidence") as? String).orEmpty().trim().lowercase(Locale.ROOT)
            if (confidence !in LimitationConfidence.ALL) confidence = "hypothesis"
            // sem evidência, a afirmação continua hipótese, seja qual for a confiança declarada
            if (evidence.isEmpty() && confidence != "hypothesis") { confidence = "hypothesis"; warnings += "item «$id»: sem evidência; guardado como hipótese" }

            val item = LimitationItem(id, featureRaw, summary, impact, evidence, kind, confidence, workaround, requested)
            val previous = seenId[id]
            when {
                id in ambiguousIds -> { rejected++ }
                previous == null -> { seenId[id] = item; order += id }
                previous.signature() == item.signature() -> warnings += "item «$id» repetido com o mesmo conteúdo; contado uma vez"
                else -> {
                    // mesmo id com conteúdos diferentes: não dá para saber qual vale, então nenhum entra
                    seenId.remove(id); order.remove(id); ambiguousIds += id
                    rejected += 2
                    warnings += "item «$id» aparece duas vezes com conteúdo diferente; os dois foram recusados"
                }
            }
        }
        // mesma limitação (recurso + causa) com ids diferentes no mesmo relatório: entra uma vez
        val byKey = LinkedHashMap<String, LimitationItem>()
        for (id in order) {
            val item = seenId.getValue(id)
            if (byKey.putIfAbsent(item.key, item) != null) warnings += "item «${item.id}» repete a limitação de outro item do relatório; contado uma vez"
        }
        if (truncatedFields > 0) warnings += "$truncatedFields campo(s) passaram do limite de tamanho e foram cortados no índice (o original não foi alterado)"
        if (activeFields > 0) warnings += "$activeFields campo(s) tinham marcação ativa (script, evento, javascript:...); só o texto foi guardado, sem executar nada"
        if (unknownFields > 0) warnings += "$unknownFields campo(s) desconhecidos foram ignorados"
        val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        return LimitationsScan.Found(LimitationReport(source, schema, appVersion, targetSdk, byKey.values.toList(), rejected, warnings, bytes.size, sha))
    }
}
