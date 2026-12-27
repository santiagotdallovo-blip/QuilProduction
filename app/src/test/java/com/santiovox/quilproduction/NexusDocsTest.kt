package com.santiovox.quilproduction

import com.santiovox.quilproduction.nexus.NexusDocs
import com.santiovox.quilproduction.nexus.ToolStatus
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** O catálogo vivo que vai (só com o aceite do usuário) na skill exportada: conteúdo, revisão e a fusão com o pacote. */
class NexusDocsTest {
    private val ocr = NexusTestKit.contract()
    private val snap = NexusTestKit.snapshot(
        NexusTestKit.provider("a", ocr, "Leitor A | rápido"),
        NexusTestKit.provider("b", ocr, "Leitor B", status = ToolStatus.BLOCKED, reason = "o app «Leitor B» não tem em Permitir: storage.files"),
    )

    @Test
    fun theMarkdownListsEveryProviderWithItsStateAndEscapesTables() {
        val doc = NexusDocs.build(snap)
        assertTrue(doc.markdown, "## `imagem.ocr`" in doc.markdown)
        assertTrue("Leitor A \\| rápido" in doc.markdown)
        assertTrue("ativa" in doc.markdown && "bloqueada: o app «Leitor B» não tem em Permitir: storage.files" in doc.markdown)
        assertTrue(doc.markdown.contains("`${snap.revision}`"))
        assertTrue("diz que quem escolhe é o usuário", "Quem decide qual app atende" in doc.markdown)
        assertEquals(snap.revision, doc.revision)
    }

    @Test
    fun theJsonCarriesTheSchemasAndNeverTheToolCode() {
        val doc = NexusDocs.build(snap)
        val o = JSONObject(doc.json)
        assertEquals(NexusDocs.FORMAT, o.getString("format"))
        assertEquals(snap.revision, o.getString("revision"))
        val tools = o.getJSONArray("tools")
        assertEquals(2, tools.length())
        assertTrue(tools.getJSONObject(0).has("inputSchema") && tools.getJSONObject(0).has("outputSchema"))
        assertFalse("o código da ferramenta nunca sai do aparelho", doc.json.contains("export function") || doc.json.contains("\"source\""))
        assertFalse("as escolhas do usuário não fazem parte do catálogo", doc.json.contains("binding") && doc.json.contains("providerName"))
    }

    @Test
    fun anEmptyCatalogSaysSoAndTheRevisionChangesWhenTheCatalogDoes() {
        val empty = NexusDocs.build(NexusTestKit.snapshot())
        assertTrue("Nenhum app instalado oferece ferramentas agora." in empty.markdown)
        assertTrue(empty.revision != NexusDocs.build(snap).revision)
        val onlyA = NexusDocs.build(NexusTestKit.snapshot(NexusTestKit.provider("a", ocr, "Leitor A")))
        assertTrue(onlyA.revision != NexusDocs.build(snap).revision)
        // a hora não entra na revisão: o mesmo conteúdo, gerado de novo, tem a mesma
        assertEquals(NexusDocs.build(snap).revision, NexusDocs.build(com.santiovox.quilproduction.nexus.CatalogSnapshot(99999, snap.providers)).revision)
    }

    private fun zip(vararg files: Pair<String, String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { z -> for ((name, text) in files) { z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
        return bytes.toByteArray()
    }

    private fun entries(bytes: ByteArray): Map<String, String> = LinkedHashMap<String, String>().also { m ->
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            var e = z.nextEntry
            while (e != null) { m[e.name] = String(z.readBytes()); e = z.nextEntry }
        }
    }

    @Test
    fun mergingKeepsEveryOriginalFileAndAddsTheCatalogUnderTheTopFolder() {
        val doc = NexusDocs.build(snap)
        val out = ByteArrayOutputStream()
        NexusDocs.merge(ByteArrayInputStream(zip("quil-app-builder/SKILL.md" to "skill", "quil-app-builder/references/api/quil.d.ts" to "tipos")), out, doc)
        val e = entries(out.toByteArray())
        assertEquals("skill", e["quil-app-builder/SKILL.md"])
        assertEquals("tipos", e["quil-app-builder/references/api/quil.d.ts"])
        assertEquals(doc.markdown, e["quil-app-builder/${NexusDocs.MD_PATH}"])
        assertEquals(doc.json, e["quil-app-builder/${NexusDocs.JSON_PATH}"])
        assertEquals(4, e.size)
    }

    @Test
    fun mergingTwiceReplacesTheOldCatalogInsteadOfDuplicatingIt() {
        val first = ByteArrayOutputStream()
        NexusDocs.merge(ByteArrayInputStream(zip("quil-app-builder/SKILL.md" to "skill")), first, NexusDocs.build(NexusTestKit.snapshot()))
        val second = ByteArrayOutputStream()
        val doc = NexusDocs.build(snap)
        NexusDocs.merge(ByteArrayInputStream(first.toByteArray()), second, doc)
        val e = entries(second.toByteArray())
        assertEquals(3, e.size)
        assertEquals(doc.markdown, e["quil-app-builder/${NexusDocs.MD_PATH}"])
        // pacote sem pasta de topo: o catálogo vai na raiz
        val flat = ByteArrayOutputStream()
        NexusDocs.merge(ByteArrayInputStream(zip("SKILL.md" to "skill")), flat, doc)
        assertTrue(entries(flat.toByteArray()).containsKey(NexusDocs.MD_PATH))
    }
}
