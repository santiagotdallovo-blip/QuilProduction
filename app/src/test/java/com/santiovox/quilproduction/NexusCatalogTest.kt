package com.santiovox.quilproduction

import com.santiovox.quilproduction.NexusTestKit.app
import com.santiovox.quilproduction.NexusTestKit.toolJson
import com.santiovox.quilproduction.nexus.Binding
import com.santiovox.quilproduction.nexus.HistoryEntry
import com.santiovox.quilproduction.nexus.NexusCatalogBuilder
import com.santiovox.quilproduction.nexus.NexusLoader
import com.santiovox.quilproduction.nexus.NexusState
import com.santiovox.quilproduction.nexus.NexusStore
import com.santiovox.quilproduction.nexus.ToolCode
import com.santiovox.quilproduction.nexus.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NexusCatalogTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val root by lazy { tmp.newFolder("apps") }
    private val loader by lazy { NexusLoader { id -> File(root, "$id/www") } }

    private val goodModule = "export async function extract(input, ctx) { return { text: 'ok' }; }\n"

    private fun bundle(id: String, exportsJson: String?, files: Map<String, String> = mapOf("tools/ocr.mjs" to goodModule), html: String? = null) {
        val www = File(root, "$id/www").apply { mkdirs() }
        File(www, "index.html").writeText(html ?: "<html><body>$id</body></html>")
        exportsJson?.let { File(www, "quil.exports.json").writeText(it) }
        for ((p, c) in files) File(www, p).apply { parentFile!!.mkdirs() }.writeText(c)
    }

    private fun doc(vararg tools: String) = """{"schemaVersion":1,"tools":[${tools.joinToString(",")}]}"""

    private fun build(vararg apps: com.santiovox.quilproduction.data.AppEntity, state: NexusState = NexusState.EMPTY) =
        NexusCatalogBuilder.build(apps.toList(), loader, state, 5000)

    @Test
    fun aBundleThatKeepsItsPromisesIsAnnounced() {
        bundle("a1", doc(toolJson()))
        val s = build(app("a1", "OCR A"))
        val t = s.tools.single()
        assertEquals(ToolStatus.ACTIVE, t.status)
        assertEquals("imagem.ocr", t.contract.id)
        assertEquals("OCR A", t.app.name)
    }

    @Test
    fun appsWithoutExportsAreNotInTheCatalog() {
        bundle("plain", null)
        assertTrue(build(app("plain")).providers.isEmpty())
    }

    @Test
    fun theToolIsOnlyAnnouncedAfterItsFilesExist() {
        bundle("m1", doc(toolJson()), files = emptyMap())
        val t = build(app("m1")).tools.single()
        assertEquals(ToolStatus.INVALID, t.status)
        assertTrue(t.reason!!, t.reason!!.contains("não existe"))
        bundle("m2", doc(toolJson()), files = mapOf("tools/ocr.mjs" to "export function outra() {}"))
        assertTrue(build(app("m2")).tools.single().reason!!.contains("handler"))
        bundle("m3", doc(toolJson(runtime = "node", entry = "tools/ocr.py")), files = mapOf("tools/ocr.py" to "def extract(i, c): pass"))
        assertTrue(build(app("m3")).tools.single().reason!!.contains("não combina"))
        bundle("m4", doc(toolJson(runtime = "wasm", entry = "tools/o.wasm")), files = mapOf("tools/o.wasm" to "x"))
        // wasm (4.12.0, ABI quil-wasm/1): um arquivo que não é módulo wasm continua inválido, com o motivo
        assertEquals(ToolStatus.INVALID, build(app("m4")).tools.single().status)
        assertTrue(build(app("m4")).tools.single().reason!!.contains("WebAssembly"))
    }

    /** Módulo wasm mínimo só com a seção de exports (nome -> tipo); basta para o leitor de exports. */
    private fun wasm(vararg exports: Pair<String, Int>): ByteArray {
        val body = java.io.ByteArrayOutputStream()
        body.write(exports.size)
        for ((name, kind) in exports) { val n = name.toByteArray(); body.write(n.size); body.write(n); body.write(kind); body.write(0) }
        val sec = body.toByteArray()
        return byteArrayOf(0, 0x61, 0x73, 0x6d, 1, 0, 0, 0, 7, sec.size.toByte()) + sec
    }

    @Test
    fun aWasmToolIsAnnouncedOnlyWhenTheModuleExportsWhatTheAbiNeeds() {
        assertEquals(mapOf("memory" to 2, "contar" to 0), com.santiovox.quilproduction.nexus.ToolCode.wasmExports(wasm("memory" to 2, "contar" to 0)))
        assertEquals(null, com.santiovox.quilproduction.nexus.ToolCode.wasmExports("texto".toByteArray()))
        fun put(id: String, handler: String, bytes: ByteArray) {
            bundle(id, doc(toolJson(runtime = "wasm", entry = "tools/o.wasm").replace("\"handler\":\"extract\"", "\"handler\":\"$handler\"")), files = emptyMap())
            File(root, "$id/www/tools/o.wasm").apply { parentFile!!.mkdirs() }.writeBytes(bytes)
        }
        put("w1", "contar", wasm("memory" to 2, "quil_alloc" to 0, "contar" to 0))
        assertEquals(build(app("w1")).tools.single().reason, ToolStatus.ACTIVE, build(app("w1")).tools.single().status)
        put("w2", "contar", wasm("memory" to 2, "contar" to 0))
        assertTrue(build(app("w2")).tools.single().reason!!.contains("quil_alloc"))
        put("w3", "contar", wasm("memory" to 2, "quil_alloc" to 0))
        assertTrue(build(app("w3")).tools.single().reason!!.contains("handler"))
        put("w4", "_start", wasm("memory" to 2, "_start" to 0))
        assertEquals(ToolStatus.ACTIVE, build(app("w4")).tools.single().status)
        put("w5", "_start", wasm("_start" to 0))
        assertTrue(build(app("w5")).tools.single().reason!!.contains("memory"))
    }

    @Test
    fun aShellToolNeedsAFileHasNoNetworkAndFitsInOneArgument() {
        bundle("s1", doc(toolJson(runtime = "shell", entry = "tools/t.sh")), files = mapOf("tools/t.sh" to "cat\n"))
        assertEquals(build(app("s1")).tools.single().reason, ToolStatus.ACTIVE, build(app("s1")).tools.single().status)
        bundle("s2", doc(toolJson(runtime = "shell", entry = "tools/t.sh", network = true)), files = mapOf("tools/t.sh" to "cat\n"))
        assertTrue(build(app("s2")).tools.single().reason!!.contains("sem rede"))
        bundle("s3", doc(toolJson(runtime = "shell", entry = "tools/t.sh")), files = mapOf("tools/t.sh" to "#" + "x".repeat(120_001)))
        assertTrue(build(app("s3")).tools.single().reason!!.contains("120 mil bytes"))
    }

    @Test
    fun entryThatEscapesThePackageIsNeverRead() {
        bundle("esc", doc(toolJson(entry = "tools/../../../fora.mjs")), files = emptyMap())
        File(root, "fora.mjs").writeText(goodModule)
        val s = build(app("esc"))
        assertTrue(s.tools.isEmpty() && s.providers.single().problems.isNotEmpty())
    }

    @Test
    fun pythonHandlersAreChecked() {
        bundle("py", doc(toolJson(runtime = "python", entry = "tools/o.py")), files = mapOf("tools/o.py" to "def extract(input, ctx):\n    return {'text': 'x'}\n"))
        assertEquals(ToolStatus.ACTIVE, build(app("py")).tools.single().status)
        bundle("py2", doc(toolJson(runtime = "python", entry = "tools/o.py")), files = mapOf("tools/o.py" to "def outra(): pass"))
        assertEquals(ToolStatus.INVALID, build(app("py2")).tools.single().status)
    }

    @Test
    fun permissionsTheProviderLacksBlockTheToolWithAClearReason() {
        bundle("p1", doc(toolJson(extra = ""","permissions":["storage.files"]""")))
        val blocked = build(app("p1", "OCR P")).tools.single()
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        assertTrue(blocked.reason!!.contains("storage.files"))
        assertEquals(ToolStatus.ACTIVE, build(app("p1", "OCR P", granted = setOf("storage.files"))).tools.single().status)
        // "perguntar" e "negada" também bloqueiam: o Quil não pergunta no meio da chamada
        assertEquals(ToolStatus.BLOCKED, build(app("p1", "OCR P", denied = setOf("storage.files"))).tools.single().status)
    }

    @Test
    fun aNetworkToolNeedsTheProvidersNetworkPermission() {
        bundle("n1", doc(toolJson(network = true, extra = ""","locality":"internet","cost":{"kind":"network"}""")))
        val t = build(app("n1")).tools.single()
        assertEquals(ToolStatus.BLOCKED, t.status)
        assertTrue(t.reason!!.contains("network.internet"))
        assertEquals(ToolStatus.ACTIVE, build(app("n1", granted = setOf("network.internet"))).tools.single().status)
    }

    @Test
    fun theUsersSwitchesDisableAppsAndTools() {
        bundle("d1", doc(toolJson(), toolJson(id = "texto.resumo")), files = mapOf("tools/ocr.mjs" to goodModule))
        val a = app("d1")
        assertEquals(setOf(ToolStatus.ACTIVE), build(a).tools.map { it.status }.toSet())
        val store = NexusStore(tmp.newFolder("st"))
        store.update { it.setToolEnabled("d1", "texto.resumo", false) }
        val s1 = build(a, state = store.state())
        assertEquals(ToolStatus.DISABLED, s1.entry("d1", "texto.resumo")!!.status)
        assertEquals(ToolStatus.ACTIVE, s1.entry("d1", "imagem.ocr")!!.status)
        store.update { it.setAppEnabled("d1", false) }
        assertEquals(setOf(ToolStatus.DISABLED), build(a, state = store.state()).tools.map { it.status }.toSet())
    }

    @Test
    fun singleHtmlAppsDeclareToolsWithInertBlocks() {
        val html = """<!doctype html><html><head><script type="quil+json">{"id":"x","name":"X","version":"1.0.0"}</script>
            <script type="application/quil-exports+json">${doc(toolJson(entry = "#ocr", runtime = "js"))}</script>
            <script type="application/quil-tool" id="ocr">export function extract(input) { return { text: "ok" }; }</script></head><body>oi</body></html>"""
        bundle("h1", null, files = emptyMap(), html = html)
        val a = app("h1", bundle = false)
        val t = build(a).tools.single()
        assertEquals(t.reason, ToolStatus.ACTIVE, t.status)
        assertTrue(loader.source(a, t.contract).text.contains("export function extract"))
        // o bloco da ferramenta que não existe
        bundle("h2", null, files = emptyMap(), html = html.replace("id=\"ocr\"", "id=\"outro\""))
        assertTrue(build(app("h2", bundle = false)).tools.single().reason!!.contains("não existe no HTML"))
    }

    @Test
    fun twoDifferentExportsSourcesAreAmbiguousAndNothingIsAnnounced() {
        val html = """<html><script type="application/quil-exports+json">${doc(toolJson(id = "outra.coisa"))}</script></html>"""
        bundle("amb", doc(toolJson()), html = html)
        val s = build(app("amb"))
        assertTrue(s.tools.isEmpty())
        assertTrue(s.providers.single().problems.single().contains("ambígua"))
    }

    @Test
    fun theCatalogHashIgnoresTimeAndTracksContent() {
        bundle("c1", doc(toolJson()))
        val a = app("c1")
        val s1 = NexusCatalogBuilder.build(listOf(a), loader, NexusState.EMPTY, 1)
        val s2 = NexusCatalogBuilder.build(listOf(a), loader, NexusState.EMPTY, 99999)
        assertEquals(s1.hash, s2.hash)
        assertEquals(12, s1.revision.length)
        bundle("c1", doc(toolJson(version = "1.1.0")))
        val s3 = NexusCatalogBuilder.build(listOf(app("c1", version = "1.1.0", sha = "novo", updatedAt = 2)), loader, NexusState.EMPTY, 1)
        assertNotEquals(s1.hash, s3.hash)
    }

    @Test
    fun theChangeLogNamesInstallUpdateRevokeDisableAndRemove() {
        bundle("w1", doc(toolJson(extra = ""","permissions":["storage.files"]""")))
        bundle("w2", doc(toolJson()))
        val granted = setOf("storage.files")
        val s0 = build(app("w1", "A", granted = granted))
        // instalação
        val s1 = build(app("w1", "A", granted = granted), app("w2", "B"))
        assertEquals(listOf("installed"), NexusCatalogBuilder.diff(s0, s1).map { it.kind })
        // atualização (versão nova do pacote)
        bundle("w2", doc(toolJson(version = "1.1.0")))
        val s2 = build(app("w1", "A", granted = granted), app("w2", "B", version = "2.0.0", sha = "novo", updatedAt = 2))
        val up = NexusCatalogBuilder.diff(s1, s2).single()
        assertEquals("updated", up.kind)
        assertTrue(up.detail, up.detail.contains("1.0.0 → 1.1.0"))
        // revogação de permissão do provedor
        val s3 = build(app("w1", "A"), app("w2", "B", version = "2.0.0", sha = "novo", updatedAt = 2))
        assertEquals(listOf("revoked"), NexusCatalogBuilder.diff(s2, s3).map { it.kind })
        // desativação pelo usuário
        val store = NexusStore(tmp.newFolder("st2"))
        store.update { it.setAppEnabled("w2", false) }
        val s4 = build(app("w1", "A"), app("w2", "B", version = "2.0.0", sha = "novo", updatedAt = 2), state = store.state())
        assertEquals(listOf("disabled"), NexusCatalogBuilder.diff(s3, s4).map { it.kind })
        // remoção
        val s5 = build(app("w1", "A"))
        assertEquals(listOf("removed"), NexusCatalogBuilder.diff(s4, s5).map { it.kind })
        assertTrue(NexusCatalogBuilder.diff(null, s5).isEmpty())
        assertTrue(NexusCatalogBuilder.diff(s5, s5).isEmpty())
    }

    @Test
    fun theLoaderCachesByPackageHash() {
        bundle("k1", doc(toolJson()))
        val a = app("k1")
        val first = loader.load(a)
        assertTrue(first === loader.load(a))
        bundle("k1", doc(toolJson(version = "1.5.0")))
        assertTrue("sem mudar o hash do pacote, continua o cache", first === loader.load(a))
        assertFalse(first === loader.load(app("k1", sha = "outro")))
    }

    // ---------------------------------------------------------------- leitura do código

    @Test
    fun exportDetectionMirrorsTheJavaScriptValidator() {
        for (code in listOf("export function extract(){}", "export async function extract(){}", "export const extract = () => 1", "export { extract }", "export { x as extract }", "exports.extract = function(){}", "module.exports = { extract }", "module.exports.extract = () => 1")) {
            assertTrue(code, ToolCode.exportsName(code, "extract"))
        }
        for (code in listOf("function extract(){}", "// export function extract(){}", "export function extractor(){}", "const f=1; export { extract as outra }", "import { extract } from './x.mjs'", "export default function extract(){}")) {
            assertFalse(code, ToolCode.exportsName(code, "extract"))
        }
        assertTrue(ToolCode.isEsModule("export function a(){}"))
        assertTrue(ToolCode.isEsModule("import fs from 'fs';\nexport const a = 1"))
        assertFalse(ToolCode.isEsModule("module.exports = { a(){} }"))
    }

    // ---------------------------------------------------------------- store

    @Test
    fun storeSharesStateBetweenProcessesAndKeepsHistory() {
        val dir = tmp.newFolder("shared")
        val p1 = NexusStore(dir)
        val p2 = NexusStore(dir) // o outro processo do Quil
        p1.update { it.setBinding(Binding("c", "Consumidor", "imagem.ocr", "p", "Provedor", "h", "1.0.0", false, 5)) }
        assertEquals("p", p2.state().binding("c", "imagem.ocr")!!.provider)
        p2.update { it.removeBinding("c", "imagem.ocr") }
        assertNull(p1.state().binding("c", "imagem.ocr"))
        fun h(id: String, ms: Long, ok: Boolean = true, consumer: String = "c") = HistoryEntry(id, 1, consumer, "C", "p", "P", "imagem.ocr", "1.0.0", ok, if (ok) "ok" else "timeout", ms, 10, 20)
        listOf(h("1", 100), h("2", 300), h("3", 200), h("4", 0, ok = false), h("5", 50, consumer = "outro")).forEach { p1.addHistory(it) }
        assertEquals(listOf("5", "4", "3", "2", "1"), p2.history().map { it.id })
        assertEquals(listOf("4", "3", "2", "1"), p2.history("c").map { it.id })
        val m = p2.measured("p", "imagem.ocr")
        assertEquals(5, m.calls)
        assertEquals(4, m.ok)
        assertEquals(100L, m.p50Ms)
        assertEquals(300L, m.p95Ms)
    }

    @Test
    fun forgettingAnAppDropsItsChoicesAndItsOwnCalls() {
        val store = NexusStore(tmp.newFolder("forget"))
        store.update {
            it.setBinding(Binding("c", "C", "imagem.ocr", "p", "P", "h", "1", false, 1))
            it.setBinding(Binding("x", "X", "imagem.ocr", "p", "P", "h", "1", false, 1))
            it.setAppEnabled("p", false)
        }
        store.addHistory(HistoryEntry("1", 1, "c", "C", "p", "P", "imagem.ocr", "1", true, "ok", 1, 1, 1))
        store.addHistory(HistoryEntry("2", 2, "x", "X", "p", "P", "imagem.ocr", "1", true, "ok", 1, 1, 1))
        store.forgetApp("c")
        assertNull(store.state().binding("c", "imagem.ocr"))
        assertEquals("p", store.state().binding("x", "imagem.ocr")!!.provider)
        assertEquals(listOf("2"), store.history().map { it.id })
        store.forgetApp("p") // o provedor sai: as escolhas que apontavam para ele somem; o histórico dos chamadores fica
        assertNull(store.state().binding("x", "imagem.ocr"))
        assertFalse("p" in store.state().disabledApps)
        assertEquals(listOf("2"), store.history().map { it.id })
    }

    @Test
    fun aCorruptStateFileGrantsNothing() {
        val dir = tmp.newFolder("corrupt")
        File(dir, "state.json").writeText("{ isto não é json")
        assertTrue(NexusStore(dir).state().bindings.isEmpty())
    }

    @Test
    fun historyIsTrimmedWithoutLosingTheNewest() {
        val store = NexusStore(tmp.newFolder("trim"))
        val pad = "x".repeat(900)
        repeat(2000) { i -> store.addHistory(HistoryEntry("id$i", i.toLong(), "c", "C" + pad, "p", "P", "imagem.ocr", "1", true, "ok", 1, 1, 1)) }
        val all = store.history(limit = 100_000)
        assertTrue(all.size in 1..2000)
        assertEquals("id1999", all.first().id)
    }
}
