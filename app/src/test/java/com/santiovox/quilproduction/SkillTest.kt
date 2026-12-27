package com.santiovox.quilproduction

import com.santiovox.quilproduction.manifest.Compatibility
import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeMethods
import com.santiovox.quilproduction.runtime.ModuleCatalog
import com.santiovox.quilproduction.runtime.SdkAssembler
import com.santiovox.quilproduction.runtime.SensorsModule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

/** Garante que a skill dada aos agentes não mente sobre o que o app realmente aceita. */
class SkillTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val assets = File("src/main/assets")
    private val skillDir = File("../skill/quil-app-builder")
    private fun read(path: String) = File(skillDir, path).readText(Charsets.UTF_8)

    private val sdk: String by lazy {
        val modules = File(assets, "sdk").listFiles()!!.filter { it.name.endsWith(".js") }.sortedBy { it.name }.map { it.readText(Charsets.UTF_8) }
        SdkAssembler.assemble(File(assets, "quil-sdk.js").readText(Charsets.UTF_8), modules)
    }
    private val methods: Set<String> by lazy { BridgeMethods.build().keys }
    private val dts: String by lazy { read("references/api/quil.d.ts") }
    private val essential: String by lazy { File(assets, "skill/essencial.md").readText(Charsets.UTF_8) }
    private val api: JSONObject by lazy { JSONObject(read("scripts/api.json")) }

    private fun strings(key: String): List<String> = api.getJSONArray(key).let { a -> (0 until a.length()).map { a.getString(it) } }

    @Test
    fun everyPermissionIsDocumented() {
        val doc = read("references/permissions.md")
        for (p in QuilPermission.entries) {
            assertTrue("permissions.md não cita ${p.id}", "`${p.id}`" in doc)
            assertTrue("a skill essencial não cita ${p.id}", "`${p.id}`" in essential)
        }
        assertEquals(QuilPermission.entries.map { it.id }, strings("permissions"))
    }

    @Test
    fun everySdkCallExistsInTheKotlinBridge() {
        val calls = Regex("\\b(?:call|subscribe)\\('([a-zA-Z]+\\.[a-zA-Z]+)'").findAll(sdk).map { it.groupValues[1] }.toSet()
        assertTrue("poucas chamadas lidas: ${calls.size}", calls.size > 140)
        for (c in calls) assertTrue("o SDK chama $c, que o Kotlin não implementa", c in methods)
    }

    @Test
    fun everyKotlinBridgeMethodIsUsedBySdkAndListed() {
        val list = read("references/api/methods.md")
        for (m in methods) {
            assertTrue("o método $m existe no Kotlin mas nenhuma função do SDK o usa", "'$m'" in sdk || m.startsWith("packages."))
            assertTrue("methods.md não lista $m", "`$m`" in list)
        }
        assertEquals(methods.sorted(), strings("methods"))
    }

    @Test
    fun catalogAndSdkAgreeOnNamespaces() {
        val sdkNamespaces = strings("namespaces").toSet() - setOf("call", "capabilities", "stream")
        val catalog = ModuleCatalog.modules.map { it.namespace }.toSet()
        for (ns in sdkNamespaces) assertTrue("Quil.$ns sem entrada no catálogo de capacidades", ns in catalog)
        for (ns in catalog - setOf("capabilities")) assertTrue("o catálogo anuncia Quil.$ns, que o SDK não tem", ns in sdkNamespaces)
        for (m in ModuleCatalog.modules) m.permissions.forEach { assertTrue("catálogo cita permissão inexistente $it", QuilPermission.fromId(it) != null) }
    }

    @Test
    fun everyNamespaceHasTypesAndAGuide() {
        val guides = skillDir.walkTopDown().filter { it.isFile && it.extension == "md" }.joinToString("\n") { it.readText(Charsets.UTF_8) }
        for (ns in strings("namespaces") - setOf("call")) {
            assertTrue("quil.d.ts não declara $ns", Regex("\\b$ns[?]?\\s*[:(<]").containsMatchIn(dts))
            if (ns !in setOf("app", "capabilities", "stream")) assertTrue("nenhum guia mostra Quil.$ns", "Quil.$ns" in guides)
        }
    }

    @Test
    fun everyFunctionTheGuidesShowExists() {
        val functions = strings("functions").toSet()
        val files = skillDir.walkTopDown().filter { it.isFile && it.extension in setOf("md", "html", "js") && it.name !in setOf("mock-quil.js", "validate.mjs") }
        val re = Regex("\\bQuil\\.([a-z][A-Za-z]*(?:\\.[a-zA-Z0-9]+){0,2})\\(")
        for (f in files) {
            for (m in re.findAll(f.readText(Charsets.UTF_8))) {
                val parts = m.groupValues[1].split('.')
                val known = (parts.size downTo 1).any { parts.take(it).joinToString(".") in functions }
                assertTrue("${f.name} mostra Quil.${m.groupValues[1]}(), que não existe", known)
            }
        }
    }

    /** O guia já prometeu formatos que o leitor recusava: a lista dele e a do código têm de ser a mesma. */
    @Test
    fun theArchiveGuideListsExactlyWhatTheReaderKnows() {
        fun words(s: String) = s.split(',').map { it.trim().removePrefix("tar.") }.filter { it.isNotEmpty() }.toSortedSet()
        val guide = Regex("""`Quil\.archive` \(lê ([^;]+);""").find(read("references/modules/archive-backup.md"))!!.groupValues[1]
        val junk = File.createTempFile("quil", ".bin").apply { writeText("não é um compactado"); deleteOnExit() }
        val said = try { com.santiovox.quilproduction.runtime.Archives.detect(junk).name } catch (e: com.santiovox.quilproduction.runtime.BridgeException) { e.message!! }
        assertEquals(words(Regex("""lidos: ([^)]+)""").find(said)!!.groupValues[1]), words(guide))
    }

    @Test
    fun everyErrorCodeIsExplained() {
        val doc = read("references/errors.md")
        val sources = File("src/main/java/com/santiovox/quilproduction").walkTopDown().filter { it.extension == "kt" }
        val codes = sources.flatMap { Regex("(?:BridgeException|NetException)\\(\"([a-z_]+)\"").findAll(it.readText()).map { m -> m.groupValues[1] } }.toSet()
        assertTrue(codes.size > 60)
        for (c in codes) assertTrue("errors.md não explica $c", "`$c`" in doc)
    }

    @Test
    fun everySensorTypeIsListed() {
        val doc = read("references/hardware/sensors.md")
        for (t in SensorsModule.knownTypes()) assertTrue("sensors.md não lista $t", t in doc && "'$t'" in dts)
    }

    @Test
    fun versionsMatchEverywhere() {
        val v = Regex("var VERSION = '([^']+)'").find(sdk)!!.groupValues[1]
        assertEquals("SDK (JS) e Kotlin precisam ter a mesma versão", BridgeMethods.SDK_VERSION, v)
        assertEquals(v, api.getString("version"))
        assertTrue("SKILL.md não cita a versão $v", "window.Quil $v" in read("SKILL.md"))
    }

    /** Ordem V5 02-A: a edição (SDK + APK) é a mesma em todo lugar em que aparece, e vem do build, não de texto digitado. */
    @Test
    fun editionIsIdenticalInEveryRepresentation() {
        val gradle = File("build.gradle.kts").readText(Charsets.UTF_8)
        val name = Regex("versionName = \"([^\"]+)\"").find(gradle)!!.groupValues[1]
        val code = Regex("versionCode = (\\d+)").find(gradle)!!.groupValues[1].toInt()
        val sdkVersion = BridgeMethods.SDK_VERSION
        val edition = JSONObject(read("scripts/edition.json"))
        assertEquals(sdkVersion, edition.getString("sdk"))
        assertEquals(name, edition.getJSONObject("apk").getString("versionName"))
        assertEquals(code, edition.getJSONObject("apk").getInt("versionCode"))
        // o que o APK leva dentro (skill.json) é a mesma edição
        val packed = JSONObject(File(assets, "skill/skill.json").readText(Charsets.UTF_8))
        assertEquals(sdkVersion, packed.getString("version"))
        assertEquals(name, packed.getJSONObject("apk").getString("versionName"))
        assertEquals(code, packed.getJSONObject("apk").getInt("versionCode"))
        assertEquals(edition.getString("apiSha256"), packed.getString("apiSha256"))
        // a versão do SDK aparece nos guias que a citam, e em nenhum aparece uma diferente
        assertTrue("compatibility.md", "| SDK | $sdkVersion (" in read("references/compatibility.md"))
        assertTrue("SKILL.md", "**$name ($code)**" in read("SKILL.md"))
        val stale = File(skillDir, "references").walkTopDown().filter { it.isFile && (it.extension == "md" || it.name.endsWith(".d.ts")) }
            .flatMap { f -> Regex("(?:SDK|window\\.Quil)\\s+`?(\\d+\\.\\d+\\.\\d+)`?").findAll(f.readText(Charsets.UTF_8)).filter { it.groupValues[1] != sdkVersion }.map { "${f.name}: ${it.value}" } }.toList()
        assertTrue("guias citam outro SDK como atual: $stale", stale.isEmpty())
        // o cabeçalho do SDK não repete número de versão (era "v4.5.0" com VERSION 4.7.0)
        val header = File(assets, "quil-sdk.js").readText(Charsets.UTF_8).lineSequence().take(6).joinToString("\n")
        assertTrue("cabeçalho do SDK fixa uma versão", !Regex("\\(v\\d+\\.\\d+\\.\\d+\\)").containsMatchIn(header))
        // o agente interno recebe a MESMA instrução obrigatória da skill (fonte única: tools/fragmentos)
        val fragment = File("../tools/fragmentos/instrucao-criacao.md").readText(Charsets.UTF_8).trimEnd()
        assertTrue("SKILL.md sem a instrução obrigatória", fragment in read("SKILL.md"))
        assertTrue("agente sem a instrução obrigatória", fragment in File(assets, "agent/instrucao.md").readText(Charsets.UTF_8))
    }

    @Test
    fun manifestSchemaMatchesTheScanner() {
        val schema = JSONObject(read("schemas/quil.schema.json"))
        val features = schema.getJSONObject("\$defs").getJSONObject("feature").getJSONArray("enum").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(Compatibility.FEATURES.keys.toList().sorted(), features.sorted())
    }

    @Test
    fun manifestExamplesAreValid() {
        val html = listOf("SKILL.md", "templates/single.html") + File(skillDir, "examples").listFiles()!!.map { "examples/${it.name}" }
        for (path in html) {
            val blocks = Regex("<script type=\"quil\\+json\">[\\s\\S]*?</script>").findAll(read(path)).map { it.value }.toList()
            assertTrue("$path sem manifesto", blocks.isNotEmpty())
            val r = ManifestScanner.scanText("<html><head>${blocks.first()}</head></html>", tmp.newFile())
            assertTrue("$path: $r", r is ManifestScan.Found)
            assertTrue("$path declara permissão desconhecida", (r as ManifestScan.Found).manifest.unknownPermissions.isEmpty())
        }
        val jsons = Regex("quil\\.json:\\s*```json\\s*([\\s\\S]*?)```").findAll(read("references/manifest.md")).map { it.groupValues[1] }.toList() +
            read("templates/bundle/quil.json")
        assertTrue(jsons.size >= 2)
        for (json in jsons) {
            val r = ManifestScanner.parse(json)
            assertTrue("quil.json de exemplo inválido: $r", r is ManifestScan.Found)
            assertTrue((r as ManifestScan.Found).manifest.unknownPermissions.isEmpty())
        }
    }

    @Test
    fun assetsInTheApkMatchTheSkillFolder() {
        assertTrue(essential.startsWith("<!-- ===== arquivo: quil-app-builder/SKILL.md"))
        assertTrue("essencial.md desatualizada: rode python tools/build-skill.py", read("SKILL.md") in essential && dts in essential)
        ZipFile(File(assets, "skill/quil-app-builder.zip")).use { zip ->
            val files = skillDir.walkTopDown().filter { it.isFile && "__pycache__" !in it.path }.associateBy { "quil-app-builder/" + it.relativeTo(skillDir).invariantSeparatorsPath }
            assertEquals("zip da skill desatualizado: rode python tools/build-skill.py", files.keys.sorted(), zip.entries().asSequence().map { it.name }.toList().sorted())
            for ((name, f) in files) {
                assertTrue("desatualizado no zip: $name", zip.getInputStream(zip.getEntry(name)).readBytes().contentEquals(f.readBytes()))
            }
        }
    }
}
