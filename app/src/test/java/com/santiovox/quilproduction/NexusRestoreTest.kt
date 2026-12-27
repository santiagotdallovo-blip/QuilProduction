package com.santiovox.quilproduction

import com.santiovox.quilproduction.nexus.NexusRestore
import com.santiovox.quilproduction.nexus.NexusState
import com.santiovox.quilproduction.nexus.NexusStore
import com.santiovox.quilproduction.nexus.Binding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** V5 §04 fluxo II: restaurar o backup traz as escolhas e o histórico do Nexus, sem devolver a saída de dados concedida. */
class NexusRestoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun choicesComeBackButNetworkAcceptanceAndTheExternalCatalogDoNot() {
        val dir = tmp.newFolder("nexus")
        val store = NexusStore(dir)
        store.update {
            it.setBinding(Binding("c1", "Consumidor", "imagem.ocr", "p1", "Leitor", "hash1", "1.0.0", networkAccepted = true, at = 1))
            it.setBinding(Binding("c1", "Consumidor", "texto.contar", "p2", "Contador", "hash2", "1.0.0", networkAccepted = false, at = 2))
            it.externalCatalog = true
        }
        val r = NexusRestore.sanitize(File(dir, "state.json"))
        assertEquals(1, r.networkReset)
        assertTrue(r.catalogReset)
        assertFalse(r.dropped)
        val s: NexusState = NexusStore(dir).state()
        assertEquals("as duas escolhas voltaram", 2, s.bindings.size)
        assertEquals("p1", s.binding("c1", "imagem.ocr")!!.provider)
        assertFalse("a aceitação de rede não volta concedida", s.binding("c1", "imagem.ocr")!!.networkAccepted)
        assertFalse("o opt-in do catálogo externo volta desligado", s.externalCatalog)
        // de novo: nada mais a mudar
        val again = NexusRestore.sanitize(File(dir, "state.json"))
        assertEquals(0, again.networkReset)
        assertFalse(again.catalogReset)
    }

    @Test
    fun anUnreadableStateIsRemovedSoNothingIsGrantedByMistake() {
        val dir = tmp.newFolder("nexus2")
        File(dir, "state.json").writeText("{ isto não é json")
        val r = NexusRestore.sanitize(File(dir, "state.json"))
        assertTrue(r.dropped)
        assertFalse(File(dir, "state.json").exists())
        assertEquals(0, NexusStore(dir).state().bindings.size)
        assertEquals(0, NexusRestore.sanitize(File(dir, "ausente.json")).networkReset)
    }
}
