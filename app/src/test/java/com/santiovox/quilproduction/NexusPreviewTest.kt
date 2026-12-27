package com.santiovox.quilproduction

import com.santiovox.quilproduction.nexus.NexusPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** O aviso da tela de aprovação: lê só o contrato, mostra o que o app oferece e nunca executa nada. */
class NexusPreviewTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun tool(id: String = "imagem.ocr", network: Boolean = false, extra: String = "") = NexusTestKit.toolJson(id = id, network = network, entry = "#ferramenta", extra = extra)
    private fun doc(vararg tools: String) = """{"schemaVersion":1,"tools":[${tools.joinToString(",")}]}"""
    private fun html(contract: String) = tmp.newFile().also {
        it.writeText("<!doctype html><title>x</title><script type=\"application/quil-exports+json\">$contract</script><script type=\"application/quil-tool\" id=\"ferramenta\">export function extract(){}</script>")
    }
    private fun json(contract: String) = java.io.File(tmp.newFolder(), "quil.exports.json").also { it.writeText(contract) }

    @Test
    fun anAppWithoutToolsGetsNoNotice() {
        assertEquals(emptyList<String>(), NexusPreview.notice(tmp.newFile().also { it.writeText("<!doctype html><title>x</title>") }, null))
        assertEquals(emptyList<String>(), NexusPreview.notice(null, null))
    }

    @Test
    fun theNoticeNamesTheToolsAndSaysTheUserDecidesAndWhereToTurnThemOff() {
        val n = NexusPreview.notice(html(doc(tool(), tool("texto.traduzir"))), null)
        assertEquals(1, n.size)
        assertTrue(n.single(), "oferece 2 ferramenta(s) a outros apps do Quil: imagem.ocr, texto.traduzir" in n.single())
        assertTrue("VOCÊ escolher" in n.single() && "Ferramentas dos apps" in n.single())
    }

    @Test
    fun aNetworkToolGetsASecondLineAboutDataLeavingTheDevice() {
        val n = NexusPreview.notice(null, json(doc(tool(network = true, extra = ""","locality":"internet","cost":{"kind":"network"}"""))))
        assertEquals(2, n.size)
        assertTrue(n[1], "usam a rede (imagem.ocr)" in n[1] && "sair do aparelho" in n[1])
    }

    @Test
    fun brokenToolsAreCountedAndAnInvalidFileOffersNothing() {
        val bad = tool("Imagem.OCR")
        val n = NexusPreview.notice(html(doc(tool(), bad)), null)
        assertTrue(n.single(), "1 com problema no contrato" in n.single())
        val invalid = NexusPreview.notice(html("{ não é json"), null)
        assertTrue(invalid.single(), "nenhuma será oferecida" in invalid.single())
        val wrongVersion = NexusPreview.notice(html("""{"schemaVersion":2,"tools":[]}"""), null)
        assertTrue(wrongVersion.single(), "nenhuma será oferecida" in wrongVersion.single())
    }

    @Test
    fun theFileAndTheBlockMustSayTheSameThing() {
        val same = NexusPreview.notice(html(doc(tool())), json(doc(tool())))
        assertTrue(same.single(), "oferece 1 ferramenta(s)" in same.single())
        val different = NexusPreview.notice(html(doc(tool())), json(doc(tool("texto.traduzir"))))
        assertTrue(different.single(), "duplicidade ambígua" in different.single())
    }
}
