package com.santiovox.quilproduction

import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.PathResolver
import com.santiovox.quilproduction.runtime.SecurityHeaders
import com.santiovox.quilproduction.runtime.VirtualHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SecurityRulesTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ PathResolver

    private fun site(): File {
        val www = tmp.newFolder("www")
        File(www, "index.html").writeText("ok")
        File(www, "sub").mkdirs()
        File(www, "sub/a.js").writeText("x")
        File(tmp.root, "segredo.txt").writeText("não pode vazar")
        return www
    }

    @Test
    fun resolvesNormalFiles() {
        val www = site()
        assertNotNull(PathResolver.resolve(www, "/index.html"))
        assertNotNull(PathResolver.resolve(www, "/sub/a.js"))
        assertNotNull(PathResolver.resolve(www, "sub//a.js"))
    }

    @Test
    fun blocksTraversal() {
        val www = site()
        for (p in listOf("/../segredo.txt", "/sub/../../segredo.txt", "/..", "/./index.html", "/sub/%2e%2e/x", "\\..\\segredo.txt", "/index.html\u0000.png")) {
            assertNull("'$p' deveria ser recusado", PathResolver.resolve(www, p))
        }
    }

    @Test
    fun blocksDirectoriesAndMissingFiles() {
        val www = site()
        assertNull(PathResolver.resolve(www, "/sub"))
        assertNull(PathResolver.resolve(www, "/nao-existe.html"))
    }

    @Test
    fun blocksSymlinkEscape() {
        val www = site()
        val link = File(www, "fuga.txt")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), File(tmp.root, "segredo.txt").toPath())
        } catch (_: Exception) {
            return // sistema sem permissão para criar link simbólico (Windows comum): o resto do teste não se aplica
        }
        assertNull(PathResolver.resolve(www, "/fuga.txt"))
    }

    @Test
    fun routesAreExtensionless() {
        assertTrue(PathResolver.looksLikeRoute("/dashboard"))
        assertTrue(PathResolver.looksLikeRoute("/a/b/c"))
        assertFalse(PathResolver.looksLikeRoute("/app.js"))
    }

    // ------------------------------------------------------------------ SecurityHeaders

    private fun policy(h: Map<String, String>) = h["Permissions-Policy"]!!.split(", ").associate { it.substringBefore('=') to it.substringAfter('=') }

    @Test
    fun withoutInternetThereIsCspAndFeaturesAreOff() {
        val h = SecurityHeaders.build(emptySet())
        val csp = h["Content-Security-Policy"]!!
        assertTrue(csp.contains("connect-src 'self' data: blob:"))
        assertFalse("não pode liberar hosts externos", csp.contains("https:") || csp.contains("*"))
        val p = policy(h)
        for (f in listOf("camera", "microphone", "geolocation", "accelerometer", "gyroscope", "magnetometer", "clipboard-read")) {
            assertEquals("$f deveria estar desligado", "()", p[f])
        }
    }

    @Test
    fun withInternetThereIsNoCsp() {
        val h = SecurityHeaders.build(setOf("network.internet", "camera"))
        assertNull(h["Content-Security-Policy"])
        val p = policy(h)
        assertEquals("(self)", p["camera"])
        assertEquals("()", p["microphone"])
    }

    @Test
    fun grantingInternetDoesNotGrantOtherFeatures() {
        val p = policy(SecurityHeaders.build(setOf("network.internet")))
        for ((f, v) in p) assertEquals("$f não pode ser liberado só pela internet", "()", v)
    }

    @Test
    fun askStateAllowsOnlyHttpsThroughTheInterceptor() {
        val h = SecurityHeaders.build({ if (it == QuilPermission.NETWORK_INTERNET) PermState.ASK else PermState.DENY })
        val csp = h["Content-Security-Policy"]!!
        assertTrue(csp.contains("connect-src 'self' https: data: blob:"))
        // WebSocket (wss/ws), http puro e curingas ficam de fora: só o https passa por shouldInterceptRequest, onde o Quil pergunta.
        for (bad in listOf("wss:", "ws:", " http:", "*")) assertFalse("CSP 'perguntar' não pode conter $bad", csp.contains(bad))
    }

    @Test
    fun askStateKeepsDeviceFeaturesAvailableForThePrompt() {
        val p = policy(SecurityHeaders.build({ if (it == QuilPermission.CAMERA) PermState.ASK else PermState.DENY }))
        assertEquals("a página precisa poder pedir; o diálogo do Quil decide", "(self)", p["camera"])
        assertEquals("()", p["microphone"])
    }

    @Test
    fun noCrossOriginIsolationHeadersAreSent() {
        // O WebView do Android não implementa COOP/COEP (sem SharedArrayBuffer): mandar os cabeçalhos só atrapalharia o carregamento de recursos externos.
        val h = SecurityHeaders.build({ PermState.ALLOW })
        assertNull(h["Cross-Origin-Opener-Policy"]); assertNull(h["Cross-Origin-Embedder-Policy"])
    }

    // ------------------------------------------------------------------ VirtualHost

    @Test
    fun hostIsInvalidTldAndPerApp() {
        assertEquals("abcdefghijklmnop.invalid", VirtualHost.host("abcdefghijklmnop"))
        assertEquals("https://abcdefghijklmnop.invalid", VirtualHost.origin("abcdefghijklmnop"))
    }

    @Test
    fun idValidation() {
        assertTrue(VirtualHost.isValidId("abcdefghijklmnop"))
        assertTrue(VirtualHost.isValidId("a234567a234567ab"))
        for (bad in listOf("", "ABCDEFGHIJKLMNOP", "abc", "abcdefghijklmno1", "1bcdefghijklmnop", "../../etc/passwd", "abcdefghijklmnopq")) {
            assertFalse("'$bad' deveria ser inválido", VirtualHost.isValidId(bad))
        }
    }

    @Test
    fun appIdFromHostOnlyAcceptsOurDomain() {
        assertEquals("abcdefghijklmnop", VirtualHost.appIdFromHost("abcdefghijklmnop.invalid"))
        assertEquals("abcdefghijklmnop", VirtualHost.appIdFromHost("ABCDEFGHIJKLMNOP.INVALID"))
        assertNull(VirtualHost.appIdFromHost("abcdefghijklmnop.com"))
        assertNull(VirtualHost.appIdFromHost("evil.abcdefghijklmnop.invalid"))
        assertNull(VirtualHost.appIdFromHost(null))
    }

    // ------------------------------------------------------------------ Permissões

    @Test
    fun onlyAvailablePermissionsAreGrantable() {
        val g = QuilPermission.grantable(listOf("camera", "network.local", "notifications", "inexistente", "storage.files"))
        assertEquals(setOf("camera", "network.local", "notifications", "storage.files"), g)
    }

    @Test
    fun permissionIdsAreUnique() {
        val ids = QuilPermission.entries.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }
}
