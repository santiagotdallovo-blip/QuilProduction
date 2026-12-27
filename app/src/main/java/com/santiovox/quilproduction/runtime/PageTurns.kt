package com.santiovox.quilproduction.runtime

/**
 * Quando a página muda, o que a anterior deixou aberto (bancos, soquetes, sensores) tem de fechar. Dois avisos dizem isso, e a ordem entre
 * eles não é garantida: o do motor ("começou uma página") e a primeira chamada da página nova. Num aparelho ocupado a página fala primeiro;
 * fechar tudo no aviso atrasado do motor levava junto o que ela acabara de abrir (medido: 19 de 24 recargas no Android 14). Aqui cada
 * página tem o seu número, criado pelo SDK, e só se fecha o que é da anterior. Usado só na thread principal.
 */
class PageTurns {
    private val seen = ArrayDeque<String>() // as últimas páginas, a atual no fim
    private var expected = false // o motor avisou, e a página ainda não falou
    private var ahead = false // a página falou, e o motor ainda não avisou

    /** O motor avisou que uma página começou. Verdadeiro: o que está aberto é da anterior, feche. */
    fun started(): Boolean {
        if (ahead) { ahead = false; return false }
        expected = true
        return true
    }

    /** Chegou uma chamada da página [id]. Verdadeiro: é a primeira dela, nada aberto lhe pertence, feche antes de atender. A de uma que já saiu não conta. */
    fun spoke(id: String): Boolean {
        if (id.isEmpty() || id in seen) return false
        seen.addLast(id)
        if (seen.size > 8) seen.removeFirst()
        ahead = !expected
        expected = false
        return true
    }
}
