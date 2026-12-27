package com.santiovox.quilproduction

import com.santiovox.quilproduction.nexus.Canonical
import com.santiovox.quilproduction.nexus.NexusContractParser
import com.santiovox.quilproduction.nexus.NexusSchema
import com.santiovox.quilproduction.nexus.Semver
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NexusContractTest {
    private fun fixtures(): JSONArray {
        // o diretório de trabalho dos testes é o do módulo (app/)
        val f = listOf("../skill/quil-app-builder/tests/fixtures/nexus-contratos.json", "skill/quil-app-builder/tests/fixtures/nexus-contratos.json")
            .map { File(it) }.first { it.isFile }
        return JSONObject(f.readText(Charsets.UTF_8)).getJSONArray("cases")
    }

    /** Os mesmos casos que o validador JS lê (skill/tests/nexus.test.mjs): os dois lados concordam. */
    @Test
    fun sharedCasesAgreeWithTheJavaScriptValidator() {
        val cases = fixtures()
        assertTrue(cases.length() > 30)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val parsed = NexusContractParser.parse(c.get("doc").toString())
            val expected = (0 until c.getJSONArray("validTools").length()).map { c.getJSONArray("validTools").getString(it) }
            assertEquals(c.getString("name"), expected, parsed.tools.map { it.id })
            assertEquals(c.getString("name") + " (arquivo aceito)", c.getBoolean("fileOk"), parsed.fileProblems.isEmpty())
            val bad = (0 until c.getJSONArray("badIndexes").length()).map { c.getJSONArray("badIndexes").getInt(it) }
            assertEquals(c.getString("name") + " (itens recusados)", bad, parsed.problems.map { it.index })
        }
    }

    /**
     * V5 N4: os limites que a skill empacota (tests/fixtures/nexus-limites.json, gerado por tools/build-skill.py) são os do Kotlin.
     * O teste JS da skill compara o validador com esse arquivo dentro e fora do repositório; este fecha o elo com o código do Quil.
     */
    @Test
    fun theLimitsPackedInTheSkillAreTheKotlinOnes() {
        val f = listOf("../skill/quil-app-builder/tests/fixtures/nexus-limites.json", "skill/quil-app-builder/tests/fixtures/nexus-limites.json")
            .map { File(it) }.first { it.isFile }
        val l = JSONObject(f.readText(Charsets.UTF_8)).getJSONObject("limits")
        assertEquals(5, l.length())
        assertEquals(com.santiovox.quilproduction.nexus.NexusLimits.MAX_FILE_BYTES, l.getInt("fileBytes"))
        assertEquals(com.santiovox.quilproduction.nexus.NexusLimits.MAX_TOOLS, l.getInt("tools"))
        assertEquals(com.santiovox.quilproduction.nexus.NexusLimits.MAX_SCHEMA_CHARS, l.getInt("schemaChars"))
        assertEquals(com.santiovox.quilproduction.nexus.NexusLimits.MAX_ENTRY_BYTES, l.getInt("entryBytes"))
        assertEquals(NexusSchema.MAX_DEPTH, l.getInt("schemaDepth"))
    }

    private val minimal = """{"schemaVersion":1,"tools":[{"id":"imagem.ocr","version":"1.2.0","description":"Extrai texto de uma imagem.","entry":"tools/ocr.mjs","handler":"extract","runtime":"node",
        "inputSchema":{"type":"object","required":["imageHandle"],"properties":{"imageHandle":{"type":"string"}},"additionalProperties":false},
        "outputSchema":{"type":"object","required":["text"],"properties":{"text":{"type":"string"}},"additionalProperties":false},
        "effects":["read_granted_image"],"network":false,"timeoutMs":15000}]}"""

    @Test
    fun defaultsAreDerivedNotInvented() {
        val t = NexusContractParser.parse(minimal).tools.single()
        assertEquals("imagem.ocr", t.title) // sem título, o id
        assertEquals("device", t.locality)
        assertEquals("local", t.cost.kind)
        assertFalse(t.hasExternalEffect)
        assertTrue(t.permissions.isEmpty())
        assertFalse(t.idempotent)
    }

    @Test
    fun contractHashIgnoresImplementationButNotWhatTheCallerAccepted() {
        val a = NexusContractParser.parse(minimal).tools.single()
        // nova implementação, descrição e versão menor: a escolha do usuário continua valendo
        val b = NexusContractParser.parse(minimal.replace("1.2.0", "1.3.0").replace("Extrai texto de uma imagem.", "Outro texto.").replace("tools/ocr.mjs", "tools/novo.mjs").replace("15000", "9000")).tools.single()
        assertEquals(a.hash, b.hash)
        // versão maior (quebra de contrato), esquema, efeitos ou rede mudam o que foi aceito
        assertNotEquals(a.hash, NexusContractParser.parse(minimal.replace("1.2.0", "2.0.0")).tools.single().hash)
        assertNotEquals(a.hash, NexusContractParser.parse(minimal.replace("\"imageHandle\":{\"type\":\"string\"}", "\"imageHandle\":{\"type\":\"string\"},\"x\":{\"type\":\"number\"}")).tools.single().hash)
        assertNotEquals(a.hash, NexusContractParser.parse(minimal.replace("read_granted_image", "send_email")).tools.single().hash)
        assertNotEquals(a.hash, NexusContractParser.parse(minimal.replace("\"network\":false", "\"network\":true")).tools.single().hash)
    }

    @Test
    fun externalEffectsAreAnyWriteSendOrUnknown() {
        fun withEffects(vararg e: String) = NexusContractParser.parse(minimal.replace("[\"read_granted_image\"]", e.joinToString(",", "[", "]") { "\"$it\"" })).tools.single()
        assertFalse(withEffects("read_granted_image", "write_private", "compute").hasExternalEffect)
        assertTrue(withEffects("read_granted_image", "send_email").hasExternalEffect)
        assertTrue(withEffects("coisa_desconhecida").hasExternalEffect)
    }

    @Test
    fun oversizedAndMalformedFilesAreRefusedWithoutThrowing() {
        assertTrue(NexusContractParser.parse("{").fileProblems.isNotEmpty())
        assertTrue(NexusContractParser.parse("x".repeat(300_000)).fileProblems.isNotEmpty())
        assertTrue(NexusContractParser.parse("[]").tools.isEmpty())
        val p = NexusContractParser.parse(minimal)
        assertEquals(64, p.sha256.length)
    }

    @Test
    fun semverComparesNumbersAndNeverPrefersByVersionText() {
        assertTrue(Semver.compare("1.10.0", "1.9.9") > 0)
        assertEquals(0, Semver.compare("1.2.0-beta", "1.2.0+x"))
        assertTrue(Semver.valid("1.2.3-rc.1"))
        assertFalse(Semver.valid("1.2"))
        assertEquals(2L, Semver.major("2.9.1"))
    }

    @Test
    fun canonicalJsonIsIndependentOfKeyOrder() {
        val a = JSONObject("""{"b":1,"a":{"y":[1,2],"x":"t"}}""")
        val b = JSONObject("""{"a":{"x":"t","y":[1,2]},"b":1}""")
        assertEquals(Canonical.sha256(a), Canonical.sha256(b))
        assertNotEquals(Canonical.sha256(a), Canonical.sha256(JSONObject("""{"a":{"x":"t","y":[2,1]},"b":1}""")))
    }

    // ---------------------------------------------------------------- dados contra o esquema

    private fun schema(s: String) = JSONObject(s)

    @Test
    fun schemaAcceptsTheContractExampleAndRejectsExtras() {
        val s = schema("""{"type":"object","required":["imageHandle"],"properties":{"imageHandle":{"type":"string"}},"additionalProperties":false}""")
        assertTrue(NexusSchema.validate(s, JSONObject("""{"imageHandle":"h"}""")).isEmpty())
        assertTrue(NexusSchema.validate(s, JSONObject("""{}""")).single().contains("imageHandle"))
        assertTrue(NexusSchema.validate(s, JSONObject("""{"imageHandle":"h","y":1}""")).single().contains("«y»"))
        assertTrue(NexusSchema.validate(s, JSONObject("""{"imageHandle":3}""")).single().contains("esperado string"))
    }

    @Test
    fun schemaChecksTypesRangesEnumsAndItems() {
        val s = schema("""{"type":"object","properties":{"n":{"type":"integer","minimum":1,"maximum":5},"k":{"enum":["a","b"]},"l":{"type":"array","items":{"type":"string","maxLength":3},"maxItems":2},"u":{"type":["string","null"]}}}""")
        assertTrue(NexusSchema.validate(s, JSONObject("""{"n":3,"k":"a","l":["ab"],"u":null}""")).isEmpty())
        assertEquals(1, NexusSchema.validate(s, JSONObject("""{"n":1.5}""")).size)
        assertEquals(1, NexusSchema.validate(s, JSONObject("""{"n":6}""")).size)
        assertEquals(1, NexusSchema.validate(s, JSONObject("""{"k":"c"}""")).size)
        assertEquals(1, NexusSchema.validate(s, JSONObject("""{"l":["abcd"]}""")).size)
        assertEquals(1, NexusSchema.validate(s, JSONObject("""{"l":["a","b","c"]}""")).size)
        assertTrue(NexusSchema.validate(s, JSONObject("""{"n":2.0}""")).isEmpty()) // 2.0 é inteiro em JSON
    }

    @Test
    fun schemaCombinatorsAndErrorLimit() {
        val any = schema("""{"anyOf":[{"type":"string"},{"type":"number"}]}""")
        assertTrue(NexusSchema.validate(any, "x").isEmpty())
        assertFalse(NexusSchema.validate(any, true).isEmpty())
        val one = schema("""{"oneOf":[{"type":"integer"},{"type":"number"}]}""")
        assertFalse(NexusSchema.validate(one, 3).isEmpty()) // confere com as duas
        val many = schema("""{"type":"object","properties":{"a":{"type":"string"}},"additionalProperties":false}""")
        val big = JSONObject().also { o -> repeat(40) { o.put("c$it", it) } }
        assertTrue(NexusSchema.validate(many, big).size <= 8)
    }

    @Test
    fun noRegexPatternIsEverEvaluated() {
        // um `pattern` malicioso (backtracking) é ignorado: o contrato do Nexus não o verifica
        val s = schema("""{"type":"string","pattern":"^(a+)+$"}""")
        assertTrue(NexusSchema.validate(s, "a".repeat(50) + "!").isEmpty())
    }
}
