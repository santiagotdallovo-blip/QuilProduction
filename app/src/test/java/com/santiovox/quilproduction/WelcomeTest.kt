package com.santiovox.quilproduction

import com.santiovox.quilproduction.ui.WelcomeContent
import com.santiovox.quilproduction.ui.WelcomePolicy
import com.santiovox.quilproduction.ui.WelcomePolicy.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** V5 M-23: quando o card de boas-vindas aparece e se o que ele diz tem lastro no CHANGELOG. */
class WelcomeTest {
    @Test
    fun cardShowsOncePerVersionAndNeverReturnsAfterDismissal() {
        // instalação nova: boas-vindas; fechar vale para esta versão
        assertEquals(Kind.FIRST_RUN, WelcomePolicy.decide(59, -1, freshInstall = true))
        assertEquals(Kind.NONE, WelcomePolicy.decide(59, 59, freshInstall = true))
        // atualização de um Quil que ainda não tinha o card: novidades (não "bem-vindo")
        assertEquals(Kind.WHATS_NEW, WelcomePolicy.decide(59, -1, freshInstall = false))
        // fechou a 58 e atualizou para a 59: novidades de novo, uma vez
        assertEquals(Kind.WHATS_NEW, WelcomePolicy.decide(59, 58, freshInstall = false))
        assertEquals(Kind.WHATS_NEW, WelcomePolicy.decide(59, 58, freshInstall = true))
        // voltar para uma versão mais antiga não reabre o que já foi fechado numa mais nova
        assertEquals(Kind.NONE, WelcomePolicy.decide(58, 59, freshInstall = false))
    }

    @Test
    fun decisionIsAPureFunctionOfPersistedStateSoRotationAndRestartKeepIt() {
        // o mesmo estado persistido dá sempre a mesma decisão: não há estado só de memória que a rotação possa perder
        repeat(3) { assertEquals(Kind.FIRST_RUN, WelcomePolicy.decide(59, -1, true)) }
        repeat(3) { assertEquals(Kind.NONE, WelcomePolicy.decide(59, 59, true)) }
    }

    private val gradle = File("build.gradle.kts").readText(Charsets.UTF_8)
    private val changelog = File("../docs/CHANGELOG.md").readText(Charsets.UTF_8)
    private val content = WelcomeContent.parse(File("src/main/assets/novidades.json").readText(Charsets.UTF_8))

    @Test
    fun contentMatchesTheBuildAndEveryNewsItemPointsAtAChangelogSection() {
        val versionName = Regex("versionName = \"([^\"]+)\"").find(gradle)!!.groupValues[1]
        val versionCode = Regex("versionCode = (\\d+)").find(gradle)!!.groupValues[1].toInt()
        assertEquals("novidades.json fala de outra versão que o build", versionName, content.versionName)
        assertEquals(versionCode, content.versionCode)
        assertTrue("o CHANGELOG não tem a seção da versão", changelog.contains("## $versionName (versionCode $versionCode)"))

        val raw = org.json.JSONObject(File("src/main/assets/novidades.json").readText(Charsets.UTF_8)).getJSONArray("novidades")
        val section = changelog.substringAfter("## $versionName (versionCode $versionCode)").substringBefore("\n## ")
        assertEquals(content.news.size, raw.length())
        for (i in 0 until raw.length()) {
            val item = raw.getJSONObject(i)
            val text = item.getString("texto")
            val source = item.getString("fonte")
            assertTrue("novidade sem fonte: $text", source.startsWith("CHANGELOG $versionName — "))
            // a seção citada existe no CHANGELOG daquela versão (negrito com o nome, ou título "### ...")
            val topic = source.substringAfter(" — ")
            assertTrue("o CHANGELOG $versionName não tem «$topic»", section.contains("**$topic") || section.contains("### $topic"))
            assertTrue("novidade longa demais para um card: $text", text.length <= 190)
        }
        assertTrue(content.news.size in 3..8)
        assertTrue(content.features.size in 2..5)
        // nada de promessa que o lastro não sustenta
        val all = (content.news + content.features.map { it.second } + content.intro).joinToString(" ").lowercase()
        for (banned in listOf("grátis", "100%", "sem limites", "seguro contra")) assertTrue("promessa: $banned", banned !in all)
    }
}
