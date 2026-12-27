package com.santiovox.quilproduction

import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class ManifestScannerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun scan(html: String): ManifestScan = ManifestScanner.scanText(html, tmp.newFile())

    private fun found(html: String) = (scan(html) as ManifestScan.Found).manifest

    private val validJson = """{"id":"com.exemplo.notas","name":"Notas","version":"1.2.0","permissions":["storage.files","camera"]}"""

    @Test
    fun readsEmbeddedManifest() {
        val m = found("<html><head><script type=\"quil+json\">$validJson</script></head><body>oi</body></html>")
        assertEquals("com.exemplo.notas", m.id)
        assertEquals("Notas", m.name)
        assertEquals("1.2.0", m.version)
        assertEquals(listOf("storage.files", "camera"), m.permissions)
        assertTrue(m.unknownPermissions.isEmpty())
    }

    @Test
    fun noManifestIsAbsent() {
        assertEquals(ManifestScan.Absent, scan("<html><body>sem manifesto</body></html>"))
    }

    @Test
    fun typeAttributeIsCaseInsensitiveAndAcceptsSingleQuotes() {
        val m = found("<SCRIPT TYPE='Quil+JSON' data-x=1>$validJson</SCRIPT>")
        assertEquals("Notas", m.name)
    }

    @Test
    fun mentionOfTypeOutsideAScriptTagIsIgnored() {
        // O texto "quil+json" aparece, mas não é um <script type="quil+json">.
        val html = "<html><body><p>use type=\"quil+json\" para declarar</p><script>var x='quil+json';</script></body></html>"
        assertEquals(ManifestScan.Absent, scan(html))
    }

    @Test
    fun skipsFalseMentionAndFindsRealManifestLater() {
        val html = "<p>quil+json</p><script type=\"quil+json\">$validJson</script>"
        assertEquals("Notas", found(html).name)
    }

    @Test
    fun unknownPermissionsAreSeparatedAndNeverKnown() {
        val m = found("""<script type="quil+json">{"id":"app.teste","name":"T","version":"1","permissions":["camera","root.access","camera"]}</script>""")
        assertEquals(listOf("camera"), m.permissions)
        assertEquals(listOf("root.access"), m.unknownPermissions)
    }

    @Test
    fun invalidJsonIsInvalid() {
        assertTrue(scan("<script type=\"quil+json\">{id:}</script>") is ManifestScan.Invalid)
    }

    @Test
    fun unterminatedBlockIsInvalid() {
        assertTrue(scan("<script type=\"quil+json\">{\"id\":\"ab\"") is ManifestScan.Invalid)
    }

    @Test
    fun rejectsBadIds() {
        for (bad in listOf("A", "Maiuscula", "-comeca-com-hifen", "tem espaco", "a/b", "../x", "x".repeat(65))) {
            val r = scan("""<script type="quil+json">{"id":"$bad","name":"N","version":"1"}</script>""")
            assertTrue("id '$bad' deveria ser rejeitado", r is ManifestScan.Invalid)
        }
    }

    @Test
    fun requiresIdNameVersion() {
        for (json in listOf("""{"name":"N","version":"1"}""", """{"id":"ab","version":"1"}""", """{"id":"ab","name":"N"}""")) {
            assertTrue(scan("<script type=\"quil+json\">$json</script>") is ManifestScan.Invalid)
        }
    }

    @Test
    fun rejectsWrongTypes() {
        assertTrue(scan("""<script type="quil+json">{"id":"ab","name":"N","version":"1","permissions":"camera"}</script>""") is ManifestScan.Invalid)
        assertTrue(scan("""<script type="quil+json">{"id":"ab","name":"N","version":"1","permissions":[1]}</script>""") is ManifestScan.Invalid)
        assertTrue(scan("""<script type="quil+json">{"id":"ab","name":123,"version":"1"}</script>""") is ManifestScan.Invalid)
    }

    @Test
    fun rejectsTooManyPermissions() {
        val perms = (1..65).joinToString(",") { "\"p$it\"" } // limite da V3: 64 (o catálogo cresceu)
        assertTrue(scan("""<script type="quil+json">{"id":"ab","name":"N","version":"1","permissions":[$perms]}</script>""") is ManifestScan.Invalid)
    }

    @Test
    fun acceptsUtf8NameAndDescription() {
        val m = found("""<script type="quil+json">{"id":"ab","name":"Ação Rápida","version":"1","description":"Olá, mundo – ✓"}</script>""")
        assertEquals("Ação Rápida", m.name)
        assertEquals("Olá, mundo – ✓", m.description)
    }

    @Test
    fun invalidIconBecomesWarningNotError() {
        val m = found("""<script type="quil+json">{"id":"ab","name":"N","version":"1","icon":"naoebase64!!"}</script>""")
        assertNull(m.iconBytes)
        assertTrue(m.warnings.isNotEmpty())
    }

    @Test
    fun acceptsPngIconAsDataUri() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0, 1, 2, 3)
        val b64 = Base64.getEncoder().encodeToString(png)
        val m = found("""<script type="quil+json">{"id":"ab","name":"N","version":"1","icon":"data:image/png;base64,$b64"}</script>""")
        assertTrue(m.iconBytes != null && m.iconBytes!!.size == png.size)
    }

    @Test
    fun findsManifestAfterHugeBase64Blob() {
        // ~6 MB de "imagem" antes do manifesto: a busca por bytes não pode carregar tudo nem perder o bloco.
        val blob = "A".repeat(6 * 1024 * 1024)
        val f: File = tmp.newFile()
        f.writeText("<html><body><img src=\"data:image/png;base64,$blob\"><script type=\"quil+json\">$validJson</script></body></html>")
        assertEquals("Notas", (ManifestScanner.scan(f) as ManifestScan.Found).manifest.name)
    }

    @Test
    fun findsNeedleCrossingChunkBoundary() {
        // O trecho "quil+json" precisa atravessar o limite do bloco de 256 KB.
        for (offset in 0..12) {
            val padding = "x".repeat(256 * 1024 - 400 + offset)
            val m = found("<!--$padding--><script type=\"quil+json\">$validJson</script>")
            assertEquals("Notas", m.name)
        }
    }

    // ------------------------------------------------------------------ V2: pacotes

    @Test
    fun readsEntryForBundles() {
        val m = ManifestScanner.parse("""{"id":"com.exemplo.jogo","name":"Jogo","version":"1.0","entry":"app/main.html","permissions":["sensors","network.server"]}""")
        val f = (m as ManifestScan.Found).manifest
        assertEquals("app/main.html", f.entry)
        assertEquals(listOf("sensors", "network.server"), f.permissions)
    }

    @Test
    fun entryDefaultsToSingleFileBehaviour() {
        val f = (ManifestScanner.parse(validJson) as ManifestScan.Found).manifest
        assertNull(f.entry)
    }

    @Test
    fun invalidEntryIsRejected() {
        fun bad(extra: String) = ManifestScanner.parse("""{"id":"com.exemplo.x","name":"X","version":"1",$extra}""") is ManifestScan.Invalid
        assertTrue(bad("\"entry\":\"../fora.html\""))
        assertTrue(bad("\"entry\":\"/abs.html\""))
        assertTrue(bad("\"entry\":\"a/./b.html\""))
        assertTrue(bad("\"entry\":\"app.js\""))
        assertTrue(bad("\"entry\":5"))
        assertTrue(bad("\"entry\":\"a b.html\""))
    }

    @Test
    fun unknownManifestFieldsAreIgnored() {
        val f = (ManifestScanner.parse("""{"id":"com.exemplo.x","name":"X","version":"1","isolation":true,"qualquer":5}""") as ManifestScan.Found).manifest
        assertEquals("X", f.name)
    }

    @Test
    fun everyCatalogPermissionIsKnownToTheManifest() {
        val all = com.santiovox.quilproduction.permissions.QuilPermission.entries.map { it.id }
        val json = org.json.JSONArray(all).toString()
        val f = (ManifestScanner.parse("""{"id":"com.exemplo.x","name":"X","version":"1","permissions":$json}""") as ManifestScan.Found).manifest
        assertEquals(all, f.permissions)
        assertTrue(f.unknownPermissions.isEmpty())
    }

    @Test
    fun displayAndZoomAreOptionalAndTheUnknownIsIgnoredWithAWarning() {
        fun m(extra: String) = (ManifestScanner.parse("""{"id":"com.exemplo.x","name":"X","version":"1"$extra}""") as ManifestScan.Found).manifest
        val none = m("")
        assertEquals("", none.display)
        assertEquals("", none.zoom)
        assertTrue(none.warnings.none { it.startsWith("display") || it.startsWith("zoom") })

        val ok = m(""","display":"immersive","zoom":"page"""")
        assertEquals("immersive", ok.display)
        assertEquals("page", ok.zoom)
        assertEquals("maiúsculas e espaços não importam", "standard", m(""","display":" Standard """").display)

        for (bad in listOf("\"fullscreen\"", "true", "3", "\"\"", "{}")) {
            val r = m(",\"display\":$bad")
            assertEquals("valor desconhecido nunca recusa o app e volta ao padrão: $bad", "", r.display)
            assertTrue("avisa: $bad", r.warnings.any { it.startsWith("display ignorado") })
        }
        val z = m(""","zoom":"livre"""")
        assertEquals("", z.zoom)
        assertTrue(z.warnings.any { it.startsWith("zoom ignorado") })
        // null explícito = não declarado, sem aviso
        assertTrue(m(""","display":null""").warnings.none { it.startsWith("display") })
    }
}
