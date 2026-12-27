package com.santiovox.quilproduction.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Validador de dados contra o subconjunto de JSON Schema que o Nexus garante: type, properties, required,
 * additionalProperties, items, enum, const, minimum, maximum, minLength, maxLength, minItems, maxItems e anyOf/oneOf/allOf.
 *
 * Não existe `pattern` nem `format`: expressão regular escrita por um provedor, rodando no processo do Quil, é um risco de
 * travamento (backtracking) sem ganho para o contrato; o texto da ferramenta pode checar o formato por conta própria.
 * `$ref` é recusado ao ler o contrato ([NexusContractParser]).
 */
object NexusSchema {
    const val MAX_DEPTH = 16
    private const val MAX_ERRORS = 8

    /** Mensagens (em português, com o caminho) dos desvios de [data] em relação a [schema]; lista vazia = válido. */
    fun validate(schema: JSONObject, data: Any?): List<String> {
        val errors = ArrayList<String>()
        check(schema, data, "\$", 0, errors)
        return errors
    }

    private fun typeOf(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is Boolean -> "boolean"
        is String -> "string"
        is JSONObject -> "object"
        is JSONArray -> "array"
        is Number -> if (isInteger(v)) "integer" else "number"
        else -> "desconhecido"
    }

    private fun isInteger(n: Number): Boolean = when (n) {
        is Int, is Long, is Short, is Byte -> true
        else -> { val d = n.toDouble(); !d.isNaN() && !d.isInfinite() && d == Math.floor(d) && Math.abs(d) < 9.0e15 }
    }

    private fun matchesType(type: String, v: Any?): Boolean = when (type) {
        "number" -> v is Number
        "integer" -> v is Number && isInteger(v)
        else -> typeOf(v) == type
    }

    private fun same(a: Any?, b: Any?): Boolean = Canonical.text(a) == Canonical.text(b)

    private fun add(errors: MutableList<String>, msg: String) {
        if (errors.size < MAX_ERRORS) errors += msg
    }

    private fun check(s: JSONObject, v: Any?, at: String, depth: Int, errors: MutableList<String>) {
        if (errors.size >= MAX_ERRORS) return
        if (depth > MAX_DEPTH) { add(errors, "$at: dados aninhados demais"); return }
        s.opt("type")?.let { t ->
            val types = if (t is JSONArray) (0 until t.length()).mapNotNull { t.opt(it) as? String } else listOfNotNull(t as? String)
            if (types.isNotEmpty() && types.none { matchesType(it, v) }) {
                add(errors, "$at: esperado ${types.joinToString(" ou ")}, veio ${typeOf(v)}")
                return
            }
        }
        (s.opt("enum") as? JSONArray)?.let { e ->
            if ((0 until e.length()).none { same(e.opt(it), v) }) add(errors, "$at: valor fora da lista permitida")
        }
        if (s.has("const") && !same(s.opt("const"), v)) add(errors, "$at: valor diferente do fixo")
        for (key in listOf("allOf", "anyOf", "oneOf")) {
            val arr = s.opt(key) as? JSONArray ?: continue
            val results = (0 until arr.length()).mapNotNull { arr.opt(it) as? JSONObject }.map { validate(it, v) }
            val okCount = results.count { it.isEmpty() }
            when (key) {
                "allOf" -> results.firstOrNull { it.isNotEmpty() }?.forEach { add(errors, it.replaceFirst("\$", at)) }
                "anyOf" -> if (results.isNotEmpty() && okCount == 0) add(errors, "$at: não confere com nenhuma das alternativas")
                "oneOf" -> if (okCount != 1) add(errors, "$at: precisa conferir com exatamente uma alternativa (conferiu com $okCount)")
            }
        }
        when (v) {
            is String -> {
                (s.opt("minLength") as? Number)?.let { if (v.length < it.toInt()) add(errors, "$at: texto menor que ${it.toInt()} caracteres") }
                (s.opt("maxLength") as? Number)?.let { if (v.length > it.toInt()) add(errors, "$at: texto maior que ${it.toInt()} caracteres") }
            }
            is Number -> {
                val d = v.toDouble()
                (s.opt("minimum") as? Number)?.let { if (d < it.toDouble()) add(errors, "$at: menor que ${it}") }
                (s.opt("maximum") as? Number)?.let { if (d > it.toDouble()) add(errors, "$at: maior que ${it}") }
                (s.opt("exclusiveMinimum") as? Number)?.let { if (d <= it.toDouble()) add(errors, "$at: precisa ser maior que ${it}") }
                (s.opt("exclusiveMaximum") as? Number)?.let { if (d >= it.toDouble()) add(errors, "$at: precisa ser menor que ${it}") }
            }
            is JSONArray -> {
                (s.opt("minItems") as? Number)?.let { if (v.length() < it.toInt()) add(errors, "$at: menos de ${it.toInt()} itens") }
                (s.opt("maxItems") as? Number)?.let { if (v.length() > it.toInt()) add(errors, "$at: mais de ${it.toInt()} itens") }
                (s.opt("items") as? JSONObject)?.let { item -> for (i in 0 until minOf(v.length(), 1000)) check(item, v.opt(i), "$at[$i]", depth + 1, errors) }
            }
            is JSONObject -> {
                val props = s.opt("properties") as? JSONObject
                (s.opt("required") as? JSONArray)?.let { req ->
                    for (i in 0 until req.length()) { val k = req.optString(i); if (!v.has(k)) add(errors, "$at: falta o campo «$k»") }
                }
                val extra = s.opt("additionalProperties")
                for (k in v.keys()) {
                    val sub = props?.opt(k) as? JSONObject
                    when {
                        sub != null -> check(sub, v.opt(k), "$at.$k", depth + 1, errors)
                        extra == false -> add(errors, "$at: campo não previsto «$k»")
                        extra is JSONObject -> check(extra, v.opt(k), "$at.$k", depth + 1, errors)
                    }
                }
            }
        }
    }
}
