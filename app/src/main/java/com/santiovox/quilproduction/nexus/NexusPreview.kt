package com.santiovox.quilproduction.nexus

import java.io.File

/**
 * O que a tela de aprovação da importação diz sobre as ferramentas que o pacote oferece a outros apps. Lê só o contrato
 * (`quil.exports.json` e/ou o bloco inerte `application/quil-exports+json` do HTML de entrada): nada é executado e nada é instalado.
 */
object NexusPreview {
    const val BLOCK_TYPE = "application/quil-exports+json"

    fun notice(entryHtml: File?, exportsFile: File?): List<String> {
        val texts = ArrayList<String>()
        exportsFile?.takeIf { it.isFile && it.length() <= NexusLimits.MAX_FILE_BYTES }?.let { texts += it.readText(Charsets.UTF_8) }
        entryHtml?.takeIf { it.isFile }?.let { f ->
            runCatching { InertBlocks.find(f, BLOCK_TYPE) }.getOrNull()?.forEach { texts += it.text }
        }
        if (texts.isEmpty()) return emptyList()
        val parsed = texts.map { NexusContractParser.parse(it) }
        val first = parsed.first()
        if (parsed.any { p -> p.tools.map { it.hash } != first.tools.map { it.hash } || p.fileProblems != first.fileProblems }) {
            return listOf("ferramentas para outros apps: o pacote declara o contrato mais de uma vez com conteúdo diferente; o Quil não aceita nenhum (duplicidade ambígua)")
        }
        if (first.fileProblems.isNotEmpty()) return listOf("ferramentas para outros apps: o contrato é inválido (${first.fileProblems.first()}); nenhuma será oferecida")
        if (first.tools.isEmpty() && first.problems.isEmpty()) return emptyList()
        val bad = if (first.problems.isEmpty()) "" else "; ${first.problems.size} com problema no contrato (ficam inválidas)"
        val ids = first.tools.joinToString(", ") { it.id }.take(200)
        val network = first.tools.filter { it.network }.joinToString(", ") { it.id }
        return buildList {
            add(
                "oferece ${first.tools.size} ferramenta(s) a outros apps do Quil" + (if (ids.isNotEmpty()) ": $ids" else "") + bad +
                    ". Elas só rodam quando um app pedir e VOCÊ escolher este app; em Ferramentas dos apps você vê e desliga cada uma",
            )
            if (network.isNotEmpty()) add("ferramenta(s) que usam a rede ($network): os dados que outro app enviar podem sair do aparelho por este app")
        }
    }
}
