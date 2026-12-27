package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.perf.PerfChoices
import com.santiovox.quilproduction.perf.PerfMode
import com.santiovox.quilproduction.perf.PerfProfiles
import com.santiovox.quilproduction.runtime.VoiceQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AD-25: os três apps do aceite (biblioteca, painel por app e voz), escritos só com o que a skill documenta e usados pela própria tela. */
@RunWith(AndroidJUnit4::class)
class SkillOnlyAppsTest {
    private val quil = QuilHarness()
    @After fun after() = quil.cleanUp()
    private fun app(name: String) = quil.installHtml(quil.instrumentation.context.assets.open("$name.html").bufferedReader().use { it.readText() }, emptySet())
    private fun QuilHarness.Session.text() = raw("document.querySelector('main').innerText")

    @Test
    fun theLibraryKeepsSearchesEditsAndRemovesItems() {
        val a = app("estante"); var s = quil.open(a); quil.waitFor(15_000, "estante vazia") { s.text().contains("vazia") }
        fun add(name: String, platform: String, fav: Boolean) {
            s.raw("document.getElementById('novo').click(); (() => { const f = document.getElementById('form'); f.nome.value = '$name'; f.plataforma.value = '$platform'; f.fav.checked = $fav; })(); document.getElementById('guardar').click(); 1")
            quil.waitFor(10_000, "$name guardado") { s.text().contains(name) }
        }
        add("Ação no Lago", "MS-DOS", false); add("Xadrez", "Windows", true)
        assertTrue("favorito primeiro", s.raw("document.querySelector('#lista b').textContent").contains("Xadrez"))
        s.raw("document.getElementById('busca').value = 'acao'; document.getElementById('busca').dispatchEvent(new Event('input')); 1"); assertEquals("1", s.raw("document.querySelectorAll('#lista li').length"))
        s.close(); s = quil.open(a); quil.waitFor(15_000, "os dois itens de volta") { s.text().contains("2 itens") }
    }

    @Test
    fun thePanelFollowsTheProfileThePersonChose() {
        val a = app("painel-de-desempenho"); val s = quil.open(a); quil.waitFor(15_000, "perfil") { s.text().contains("Automático") }
        assertTrue(s.text(), s.text().contains("sem medição"))
        PerfProfiles.choose(quil.context, a.id, PerfChoices(PerfMode.ECO))
        quil.waitFor(10_000, "economia no painel") { s.text().let { it.contains("Economia") && it.contains("30 por segundo") } }
    }

    @Test
    fun theReaderSpeaksOfflineMarksTheWordPausesAndRecords() {
        val a = app("leitor-em-voz"); val s = quil.open(a); SystemClock.sleep(800)
        try {
            s.raw("document.getElementById('editar').value = 'O leitor funciona sem internet. ' + 'Cada palavra aparece marcada enquanto a voz fala. '.repeat(4); document.getElementById('ler').click(); 1")
            quil.waitFor(20_000, "uma palavra marcada") { s.raw("!!document.querySelector('mark')") == "true" }
            quil.waitFor(10_000, "botão de pausa") { s.raw("document.getElementById('ler').textContent").contains("Pausar") && s.raw("document.getElementById('ler').disabled") == "false" }
            s.raw("document.getElementById('ler').click(); 1"); quil.waitFor(10_000, "pausado") { s.raw("document.getElementById('ler').textContent").contains("Continuar") }
            SystemClock.sleep(700); val held = s.raw("document.querySelector('#lendo').innerHTML"); SystemClock.sleep(1500); assertEquals("parado na mesma palavra", held, s.raw("document.querySelector('#lendo').innerHTML"))
            s.raw("document.getElementById('ler').click(); 1"); quil.waitFor(10_000, "segue lendo") { s.raw("document.querySelector('#lendo').innerHTML") != held }
            s.raw("document.getElementById('parar').click(); 1"); quil.waitFor(10_000, "leitura parada") { s.text().contains("Leitura parada") }
        } finally { VoiceQueue.stop(a.id) }
    }
}
