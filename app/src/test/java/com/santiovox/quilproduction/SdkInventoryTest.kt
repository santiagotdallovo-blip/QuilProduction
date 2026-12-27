package com.santiovox.quilproduction

import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import com.santiovox.quilproduction.manifest.QuilManifest
import com.santiovox.quilproduction.manifest.SdkCatalog
import com.santiovox.quilproduction.manifest.SdkFinding
import com.santiovox.quilproduction.manifest.SdkInventory
import com.santiovox.quilproduction.manifest.SdkMigration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** V5 M-21: o inventário compara o declarado com o que o código chama, com o catálogo REAL gerado do SDK. */
class SdkInventoryTest {
    private val catalog = SdkCatalog.parse(File("src/main/assets/sdk-catalog.json").readText(Charsets.UTF_8))

    private fun manifest(json: String): QuilManifest = (ManifestScanner.parse(json) as ManifestScan.Found).manifest

    private fun report(manifestJson: String?, vararg src: Pair<String, String>, host: String = "4.9.0") =
        SdkInventory.analyze(manifestJson?.let { manifest(it) }, "", mapOf(*src), catalog, host)

    @Test
    fun catalogMatchesTheSdkAndRecordsOnlyWhatItKnows() {
        assertEquals(com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION, catalog.sdk)
        assertTrue("access.open" in catalog.functions)
        // V5 R6: a versão é EXATA, 4.0.0 não é mais um "piso" que esconde as 4.x seguintes
        assertTrue(catalog.sinceExact)
        assertTrue(catalog.since.values.toSet().containsAll(setOf("2.0.0", "3.0.0", "3.5.0", "4.0.0", "4.5.0", "4.8.0", "4.9.0")))
        assertTrue("só os métodos que de fato entraram na 4.0.0", catalog.since.values.count { it == "4.0.0" } < 30)
        assertEquals("4.8.0", catalog.since["packages.confirm"])
        assertEquals("4.9.0", catalog.optionsSince["models.load#accelerator"])
        // uma função que não tem método de mesmo nome tem a própria versão; a tabela de funções nunca contradiz a de métodos
        assertEquals("4.8.0", catalog.versionOf("packages.verify"))
        for ((fn, v) in catalog.functionsSince) { assertTrue("$fn não é função do SDK", fn in catalog.functions); catalog.since[fn]?.let { assertEquals(fn, it, v) } }
    }

    @Test
    fun catalogWithoutExactVersionsKeepsTheOldLowerBoundMeaning() {
        val old = SdkCatalog("4.9.0", setOf("a.b"), mapOf("a.b" to "4.0.0"))
        assertFalse(old.sinceExact)
        val r = SdkInventory.analyze(null, "", mapOf("i.js" to "Quil.a.b()"), old, "4.9.0")
        assertEquals("4.0.0", r.inferredMinQuil)
        assertTrue(r.floorIsLowerBound)
        assertTrue(r.notAnalyzed.any { "4.x" in it })
    }

    @Test
    fun optionAddedLaterRaisesTheFloorOnlyWhenTheCodePassesIt() {
        assertTrue("models.load" in catalog.functions)
        val manifest = """{"id":"com.x.f","name":"F","version":"1.0.0","minQuil":"4.8.0"}"""
        val withOption = report(manifest, "i.js" to "const m = await Quil.models.load('m(1).onnx', { accelerator: 'xnnpack', timeout: 5000 });", host = catalog.sdk)
        assertEquals("4.9.0", withOption.inferredMinQuil)
        assertFalse(withOption.floorIsLowerBound)
        assertEquals("min_quil_too_low", withOption.findings.first { it.level == SdkFinding.Level.ERROR }.code)
        assertTrue(withOption.findings.first { it.code == "min_quil_too_low" }.message.contains("Quil.models.load({accelerator})"))
        assertEquals("4.9.0", withOption.changes.single().to)
        // sem a opção, ou só mencionada num texto/comentário/outra chamada: nada muda
        val plain = report(manifest, "i.js" to "Quil.models.load('m.onnx', { timeout: 5 }); // { accelerator: 'nnapi' }\nQuil.fs.list({ accelerator: 1 });", host = catalog.sdk)
        assertTrue(plain.used.none { '#' in it.name })
        assertTrue(plain.findings.none { it.code == "min_quil_too_low" })
        // declarar 4.9.0 resolve
        val ok = report("""{"id":"com.x.g","name":"G","version":"1.0.0","minQuil":"4.9.0"}""", "i.js" to "Quil.models.load('m.onnx', {accelerator:'cpu'})", host = catalog.sdk)
        assertTrue(ok.findings.none { it.code == "min_quil_too_low" })
        assertEquals("models.load#accelerator", ok.used.single { '#' in it.name }.name)
    }

    @Test
    fun functionsUsedOnlyAfterAnExistenceTestDoNotRaiseTheFloorButUnprotectedOnesDo() {
        val manifest = """{"id":"com.x.i","name":"I","version":"1.0.0","minQuil":"3.0.0"}"""
        assertEquals("4.4.0", catalog.versionOf("feedback.open"))
        // sem teste de existência: o app quebra num Quil antigo, e o inventário diz
        val bare = report(manifest, "i.js" to "Quil.feedback.open({});", host = catalog.sdk)
        assertEquals("4.4.0", bare.inferredMinQuil)
        assertTrue(bare.hasErrors)
        assertFalse(bare.used.single().guarded)
        // o modelo oficial protege assim: o piso não sobe, não há erro nem proposta de mudança
        for (guard in listOf("if (Quil.feedback) {}", "if (!Quil.feedback) hide();", "const ok = typeof Quil.feedback !== 'undefined';", "Quil.feedback && 1", "window.Quil && Quil.feedback")) {
            val r = report(manifest, "i.js" to "$guard\nQuil.feedback.open({});", host = catalog.sdk)
            assertNull(guard, r.inferredMinQuil)
            assertFalse(guard, r.hasErrors)
            assertTrue(guard, r.used.single { it.name == "feedback.open" }.guarded)
            assertTrue(guard, r.findings.any { it.code == "guarded_use" })
            assertTrue(guard, r.changes.isEmpty())
        }
        // comentário não é teste de existência
        assertTrue(report(manifest, "i.js" to "// if (Quil.feedback) {}\nQuil.feedback.open({});", host = catalog.sdk).hasErrors)
        // uma função protegida convive com outra desprotegida: só a desprotegida define o piso
        val mixed = report(manifest, "i.js" to "if (Quil.feedback) {}\nQuil.feedback.open({}); Quil.packages.verify({});", host = catalog.sdk)
        assertEquals("4.8.0", mixed.inferredMinQuil)
        assertTrue(mixed.changes.single().reason.let { "packages.verify" in it && "feedback" !in it })
        // Quil.call('método') nunca é protegido por Quil.<módulo>
        val viaCall = report("""{"id":"com.x.j","name":"J","version":"1.0.0","minQuil":"4.8.0"}""", "i.js" to "if (Quil.models) {}\nQuil.call('models.report', {});", host = catalog.sdk)
        assertEquals("4.9.0", viaCall.inferredMinQuil)
        assertFalse(viaCall.used.single { it.name == "models.report" }.guarded)
    }

    @Test
    fun aFunctionThatAlsoHasFunctionsInsideIsRecognizedInBothForms() {
        val manifest = """{"id":"com.x.l","name":"L","version":"1.0.0","minQuil":"4.11.0"}"""
        val r = report(manifest, "i.js" to "const u = await Quil.login(); Quil.login.on('change', f); await Quil.login.current(); await Quil.linux.distro('ubuntu'); await Quil.linux.distro.list();", host = catalog.sdk)
        assertEquals(setOf("login", "login.on", "login.current", "linux.distro", "linux.distro.list"), r.used.map { it.name }.toSet())
        assertTrue(r.unknown.toString(), r.unknown.isEmpty())
        assertEquals("4.12.0", r.inferredMinQuil)
        assertTrue(r.hasErrors)
        assertEquals(listOf("login.sumiu"), report(manifest, "i.js" to "Quil.login.sumiu()", host = catalog.sdk).unknown.map { it.name })
        val guarded = report(manifest, "i.js" to "if (Quil.login) { await Quil.login(); }", host = catalog.sdk)
        assertNull("depois de testar que existe, não sobe o piso", guarded.inferredMinQuil)
        assertTrue("Quil.version, Quil.on e o teste de um módulo não são funções", report(manifest, "i.js" to "if (Quil.feedback) Quil.on('x', f); Quil.version", host = catalog.sdk).run { used.isEmpty() && unknown.isEmpty() })
    }

    @Test
    fun argsOfStopsAtTheMatchingParenthesisAndRespectsQuotes() {
        val t = "Quil.x.load('a)b', { f: (1 + 2) }, `c(`) + other(1)"
        assertEquals("'a)b', { f: (1 + 2) }, `c(`", SdkInventory.argsOf(t, t.indexOf('(') + 1))
        assertEquals("sem fechar devolve o que há, no máximo 4 KB", 4096, SdkInventory.argsOf("(" + "x".repeat(10000), 1).length)
    }

    @Test
    fun oldAppWithLowMinQuilGetsAnErrorAndAConcreteProposal() {
        val old = catalog.since.entries.first { it.value == "3.5.0" && it.key in catalog.functions }.key
        val r = report(
            """{"id":"com.x.a","name":"A","version":"1.0.0","minQuil":"3.0.0"}""",
            "index.html" to "<script>await Quil.$old({});</script>",
        )
        assertEquals("3.5.0", r.inferredMinQuil)
        assertFalse(r.floorIsLowerBound)
        assertTrue(r.hasErrors)
        assertEquals("min_quil_too_low", r.findings.first { it.level == SdkFinding.Level.ERROR }.code)
        val c = r.changes.single()
        assertEquals("minQuil", c.field); assertEquals("3.0.0", c.from); assertEquals("3.5.0", c.to)
        assertTrue(r.used.single().name == old)
    }

    @Test
    fun appWithoutManifestIsReportedNotInvented() {
        val v2 = catalog.since.entries.first { it.value == "2.0.0" && it.key in catalog.functions }.key
        val r = report(null, "index.html" to "Quil.$v2()")
        assertEquals("2.0.0", r.inferredMinQuil)
        assertTrue(r.findings.any { it.code == "no_manifest" })
        assertTrue("sem manifesto não há o que editar", r.changes.isEmpty())
        assertEquals("", r.declaredMinQuil)
    }

    @Test
    fun commentsAreNotCallsAndUrlsInsideCodeSurvive() {
        val fn = catalog.since.entries.first { it.value == "4.0.0" && it.key in catalog.functions }.key
        val r = report(null, "a.js" to "// Quil.$fn() só em comentário\n/* Quil.$fn() */ fetch('http://x.y/z'); Quil.$fn();")
        assertEquals(1, r.used.single { it.name == fn }.count)
    }

    @Test
    fun afterV5R6AFourPointXFunctionHasItsExactVersionNotALowerBound() {
        val fn = catalog.since.entries.first { it.value == "4.0.0" && it.key in catalog.functions }.key
        val r = report("""{"id":"com.x.b","name":"B","version":"1.0.0","minQuil":"4.7.0"}""", "i.html" to "Quil.$fn()")
        assertEquals("4.0.0", r.inferredMinQuil)
        assertFalse("o catálogo é exato: 4.0.0 é a versão em que ela entrou", r.floorIsLowerBound)
        // a função entrou na 4.0.0 e o app declara 4.7.0 (acima): isto pode ser informado, e não há erro
        assertTrue(r.findings.any { it.code == "min_quil_higher_than_used" })
        assertTrue(r.findings.none { it.code == "min_quil_too_low" })
        assertFalse(r.notAnalyzed.any { "4.0.0 ou mais nova" in it })
        // uma função da 4.8.0 sozinha dá piso 4.8.0, nunca "4.0.0"
        val late = report("""{"id":"com.x.h","name":"H","version":"1.0.0","minQuil":"4.0.0"}""", "i.js" to "Quil.packages.verify({})", host = catalog.sdk)
        assertEquals("4.8.0", late.inferredMinQuil)
        assertEquals("min_quil_too_low", late.findings.first { it.level == SdkFinding.Level.ERROR }.code)
    }

    @Test
    fun hostOlderThanTheCodeNeedsIsAnError() {
        val fn = catalog.since.entries.first { it.value == "4.0.0" && it.key in catalog.functions }.key
        val r = report(null, "i.html" to "Quil.$fn()", host = "3.9.0")
        assertEquals("host_too_old", r.findings.first { it.level == SdkFinding.Level.ERROR }.code)
    }

    @Test
    fun unknownFunctionsAndMethodsAreNamedAndDynamicUseIsFlaggedNotGuessed() {
        val ns = catalog.namespaces.first()
        val r = report(
            """{"id":"com.x.c","name":"C","version":"1.0.0"}""",
            "i.js" to "Quil.$ns.naoExisteEstaFuncao(); Quil.call('metodo.inexistente'); Quil.call(nome); Quil['fs'].read(); Quil.version;",
        )
        assertTrue(r.unknown.any { it.name == "$ns.naoExisteEstaFuncao" })
        assertTrue(r.unknown.any { it.name == "call:metodo.inexistente" })
        assertTrue(r.findings.any { it.code == "unknown_function" })
        assertTrue(r.findings.any { it.code == "unknown_method" })
        assertEquals("Quil.call(nome) e Quil[...] não são resolvidos: uma linha de cada tipo", 2, r.dynamicUses.size)
        assertTrue(r.findings.any { it.code == "dynamic_use" })
        // Quil.version e outros objetos chamados Quil.x (namespace desconhecido) não viram "desconhecidas"
        assertTrue(r.unknown.none { it.name.startsWith("version") })
    }

    @Test
    fun nestedNamespacesResolveToTheLongestKnownFunction() {
        val nested = catalog.functions.firstOrNull { it.count { c -> c == '.' } >= 2 } ?: return
        val r = report(null, "i.js" to "Quil.$nested(1)")
        assertEquals(nested, r.used.single().name)
    }

    @Test
    fun manifestPatchTouchesOnlyMinQuilAndKeepsEverythingElseByteForByte() {
        val html = "<!doctype html>\n<html><head><meta charset=\"utf-8\">\n<script type=\"quil+json\">\n{\n  \"id\": \"com.x.d\", \"name\": \"D ✓\", \"version\": \"1.0.0\", \"minQuil\": \"3.0.0\"\n}\n</script></head><body>olá 😀 <script>Quil.x()</script></body></html>"
        val out = SdkMigration.patchHtml(html, "3.5.0")!!
        assertEquals(html.replace("\"minQuil\": \"3.0.0\"", "\"minQuil\": \"3.5.0\""), out)
        // sem o campo: entra sem reformatar o resto
        val without = html.replace(", \"minQuil\": \"3.0.0\"", "")
        val inserted = SdkMigration.patchHtml(without, "3.5.0")!!
        assertTrue(inserted.contains("\"minQuil\": \"3.5.0\""))
        assertEquals("3.5.0", (ManifestScanner.parse(inserted.substringAfter("quil+json\">").substringBefore("</script>")) as ManifestScan.Found).manifest.minQuil)
        assertNull("sem bloco quil+json não há o que editar", SdkMigration.patchHtml("<html><script>1</script></html>", "3.5.0"))
        assertTrue("valor inválido é recusado", runCatching { SdkMigration.patchMinQuil("{}", "3.x; drop") }.isFailure)
        assertNotNull(SdkMigration.patchMinQuil("{}", "4.8.0"))
        assertEquals("{\"minQuil\": \"4.8.0\"}", SdkMigration.patchMinQuil("{}", "4.8.0"))
    }

    @Test
    fun aMethodWithAnExactEntryVersionGivesAnExactFloorNotALowerBound() {
        assertEquals("4.9.0", catalog.since["models.report"])
        // Quil.models.report não é uma função do SDK (é o método nativo, chamado por nome): o piso vem de Quil.call
        val viaCall = report("""{"id":"com.x.e","name":"E","version":"1.0.0","minQuil":"4.8.0"}""", "i.js" to "Quil.call('models.report', {})", host = catalog.sdk)
        assertEquals("4.9.0", viaCall.inferredMinQuil)
        assertFalse(viaCall.floorIsLowerBound)
        assertEquals("min_quil_too_low", viaCall.findings.first { it.level == SdkFinding.Level.ERROR }.code)
        assertEquals("4.9.0", viaCall.changes.single().to)
    }
}
