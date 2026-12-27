package com.santiovox.quilproduction.desk

import java.util.Locale

/**
 * Em que idioma está o texto, para a leitura começar com a voz certa. Alfabetos próprios decidem sozinhos; nos idiomas de letras latinas, contam as
 * palavras miúdas mais comuns. Sem certeza, devolve null e vale a voz do aparelho: melhor não adivinhar do que ler português com sotaque romeno.
 */
object Tongue {
    private val SMALL = mapOf(
        "pt-BR" to "a o e se às à de que não uma um para com os as do da dos das em no na por mais como mas foi ao ele ela seu sua ou quando muito nos já está também só pelo pela até isso você são tem ser há era",
        "en" to "a the of and to in is that it was for on are with as his they be at one have this from or had by but not what all were we when your can said there an which their if will how",
        "es" to "a o de que el la en y los del las un por con una para es lo como más pero sus le ya o fue este ha sí porque esta son entre está cuando muy sin sobre también me hasta hay donde quien",
        "fr" to "de la le et les des en un du une que est pour qui dans a par plus pas au sur ne se ce il sont avec être cette ou mais comme on son nous vous leur aux elle été",
        "it" to "di che è e la il un a per in una sono mi non ho si lo ha le ma ti con da cosa ci come questo hai se qui del sei della bene più al gli nel anche",
        "de" to "der die und in den von zu das mit sich des auf für ist im dem nicht ein eine als auch es an werden aus er hat dass sie nach wird bei einer um am sind noch wie",
    ).mapValues { it.value.split(' ').toSet() }

    /** Letras que quase só um destes idiomas usa: valem mais que uma palavra miúda, que vários dividem. */
    private val LETTERS = mapOf("pt-BR" to "ãõ", "es" to "ñ¿¡", "fr" to "œùëîûè", "it" to "òì", "de" to "äöüß")

    fun guess(text: String): String? {
        val s = text.take(20_000); val letters = s.count { it.isLetter() }; if (letters < 3) return null
        val own = HashMap<String, Int>()
        for (ch in s) when (Character.UnicodeScript.of(ch.code)) {
            Character.UnicodeScript.CYRILLIC -> "ru"; Character.UnicodeScript.GREEK -> "el"; Character.UnicodeScript.ARABIC -> "ar"; Character.UnicodeScript.HEBREW -> "he"; Character.UnicodeScript.HAN -> "zh"
            Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "ja"; Character.UnicodeScript.HANGUL -> "ko"; Character.UnicodeScript.DEVANAGARI -> "hi"; else -> null
        }?.let { own.merge(it, 1, Int::plus) }
        // o japonês mistura kana e ideogramas: qualquer quantidade razoável de kana decide
        if ((own["ja"] ?: 0) * 10 > letters) return "ja"
        own.maxByOrNull { it.value }?.let { if (it.value * 2 > letters) return it.key }
        val words = Regex("\\p{L}+").findAll(s.lowercase(Locale.ROOT)).map { it.value }.toList(); if (words.size < 4) return null
        val marks = s.lowercase(Locale.ROOT)
        val hits = SMALL.mapValues { (k, w) -> words.count { it in w } + 3 * marks.count { it in LETTERS[k].orEmpty() }.coerceAtMost(words.size) }.toList().sortedByDescending { it.second }
        val (best, second) = hits[0] to hits[1]
        // empate ou quase empate num texto curto não prova nada
        return best.first.takeIf { best.second >= 2 && best.second * 12 >= words.size && best.second > second.second && (best.second - second.second >= 2 || best.second >= 12) }
    }
}
