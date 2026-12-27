package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.HttpRequestSpec
import com.santiovox.quilproduction.runtime.NativeHttp
import com.santiovox.quilproduction.runtime.NetClass
import com.santiovox.quilproduction.runtime.NetException
import com.santiovox.quilproduction.runtime.NetGuard
import com.santiovox.quilproduction.runtime.NetPolicy
import com.santiovox.quilproduction.runtime.RateLimiter
import com.santiovox.quilproduction.runtime.SafeNames
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class NetworkTest {

    private fun cls(ip: String) = NetGuard.classify(InetAddress.getByName(ip))

    // ------------------------------------------------------------------ NetGuard.classify

    @Test
    fun lanAddressesAreLan() {
        for (ip in listOf("10.0.0.1", "172.16.5.5", "172.31.255.255", "192.168.1.1", "169.254.169.254", "100.64.0.1", "100.127.255.255", "fe80::1", "fc00::1", "fd12:3456::1", "::ffff:192.168.0.10")) {
            assertEquals("$ip deveria ser LAN", NetClass.LAN, cls(ip))
        }
    }

    @Test
    fun deviceItselfAndReservedAreNeverAllowed() {
        for (ip in listOf("127.0.0.1", "127.1.2.3", "::1", "::ffff:127.0.0.1", "0.0.0.0", "224.0.0.1", "ff02::1", "198.18.0.1", "240.0.0.1", "255.255.255.255", "192.0.0.1")) {
            assertEquals("$ip deveria ser NEVER", NetClass.NEVER, cls(ip))
        }
    }

    @Test
    fun publicAddressesArePublic() {
        for (ip in listOf("8.8.8.8", "1.1.1.1", "172.15.0.1", "172.32.0.1", "100.63.255.255", "100.128.0.1", "193.0.0.1", "2606:4700:4700::1111")) {
            assertEquals("$ip deveria ser PUBLIC", NetClass.PUBLIC, cls(ip))
        }
    }

    @Test
    fun literalFormsAreRecognisedWithoutDns() {
        assertEquals("127.0.0.1", NetGuard.literalAddress("2130706433")?.hostAddress)
        assertEquals("127.0.0.1", NetGuard.literalAddress("127.0.0.1")?.hostAddress)
        assertTrue(NetGuard.literalAddress("[::1]")!!.isLoopbackAddress)
        assertNull(NetGuard.literalAddress("example.com"))
        assertNull(NetGuard.literalAddress("localhost"))
    }

    // ------------------------------------------------------------------ NetPolicy

    @Test
    fun policyMatrix() {
        val internet = NetPolicy.INTERNET
        val lan = NetPolicy.LAN_ONLY
        val both = NetPolicy(allowPublic = true, allowLan = true)
        assertTrue(internet.allows(NetClass.PUBLIC, cleartext = false))
        assertFalse(internet.allows(NetClass.PUBLIC, cleartext = true))   // http público nunca
        assertFalse(internet.allows(NetClass.LAN, cleartext = false))
        assertTrue(lan.allows(NetClass.LAN, cleartext = true))            // http na rede local
        assertTrue(lan.allows(NetClass.LAN, cleartext = false))
        assertFalse(lan.allows(NetClass.PUBLIC, cleartext = false))
        assertTrue(both.allows(NetClass.PUBLIC, cleartext = false))
        assertFalse(both.allows(NetClass.PUBLIC, cleartext = true))
        for (p in listOf(internet, lan, both)) assertFalse(p.allows(NetClass.NEVER, false))
        assertFalse(both.allows(NetClass.NEVER, false, loopback = true))   // loopback só nos testes
        assertTrue(NetPolicy(true, true, allowLoopback = true).allows(NetClass.NEVER, false, loopback = true))
        assertFalse(NetPolicy.NONE.allows(NetClass.PUBLIC, false))
    }

    // ------------------------------------------------------------------ NativeHttp: regras de URL (nada disto conecta)

    private fun code(block: () -> Unit): String = try { block(); "ok" } catch (e: NetException) { e.code }

    @Test
    fun urlRulesWithInternetOnly() {
        val http = NativeHttp()
        fun fetch(url: String) = code { http.fetch(HttpRequestSpec(url), NetPolicy.INTERNET) }
        assertEquals("cleartext_blocked", fetch("http://example.com/"))
        assertEquals("cleartext_blocked", fetch("http://192.168.0.1/"))
        assertEquals("network_blocked", fetch("https://127.0.0.1/"))
        assertEquals("network_blocked", fetch("https://192.168.0.1/"))
        assertEquals("network_blocked", fetch("https://169.254.169.254/latest/meta-data"))
        assertEquals("network_blocked", fetch("https://[::1]/"))
        assertEquals("network_blocked", fetch("https://2130706433/"))
        assertEquals("network_blocked", fetch("https://localhost/"))
        assertEquals("network_blocked", fetch("https://app.localhost/"))
        assertEquals("bad_url", fetch("ftp://example.com/"))
        assertEquals("bad_url", fetch("não é url"))
    }

    @Test
    fun urlRulesWithLocalNetworkOnly() {
        val http = NativeHttp()
        fun fetch(url: String) = code { http.fetch(HttpRequestSpec(url, timeoutMs = 1000), NetPolicy.LAN_ONLY) }
        // o próprio aparelho continua proibido, mesmo com network.local
        assertEquals("network_blocked", fetch("http://127.0.0.1:8080/"))
        assertEquals("network_blocked", fetch("https://[::1]/"))
        assertEquals("network_blocked", fetch("http://localhost/"))
        assertEquals("network_blocked", fetch("http://0.0.0.0/"))
        // internet pública não, só com network.internet
        assertEquals("network_blocked", fetch("https://8.8.8.8/"))
        assertEquals("cleartext_blocked", fetch("http://8.8.8.8/"))
        // LAN passa pela validação e só falha na conexão (timeout/erro), nunca por política
        val lan = fetch("http://10.255.255.1:81/")
        assertTrue("LAN não pode ser barrada pela política (veio $lan)", lan == "timeout" || lan == "network_error")
    }

    @Test
    fun methodAndBodyRules() {
        val http = NativeHttp()
        val p = NetPolicy.INTERNET
        assertEquals("bad_method", code { http.fetch(HttpRequestSpec("https://example.com/", method = "CONNECT"), p) })
        assertEquals("bad_request", code { http.fetch(HttpRequestSpec("https://example.com/", method = "GET", body = ByteArray(1)), p) })
        assertEquals("body_too_large", code { http.fetch(HttpRequestSpec("https://example.com/", method = "POST", body = ByteArray(NativeHttp.MAX_REQUEST_BYTES + 1)), p) })
    }

    @Test
    fun forbiddenHeadersAreDropped() {
        val h = NativeHttp.sanitizeHeaders(
            mapOf("Host" to "x", "Content-Length" to "1", "Transfer-Encoding" to "chunked", "X-Ok" to "1", "Bad\nName" to "v", "X-Inj" to "a\r\nb", "Authorization" to "Bearer t"),
        )
        assertEquals(setOf("X-Ok", "Authorization"), h.keys)
    }

    // ------------------------------------------------------------------ NativeHttp com servidor falso (loopback liberado SÓ nestes testes)

    private val testPolicy = NetPolicy(allowPublic = true, allowLan = true, allowLoopback = true)

    /** Era "io_error", o código de arquivo: o app não sabia que podia tentar de novo. */
    @Test
    fun aConnectionLostInTheMiddleOfTheBodyIsANetworkFailure() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setBody("x".repeat(200_000)).setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY))
            s.enqueue(MockResponse().setBody("x".repeat(200_000)).throttleBody(1_000, 5, java.util.concurrent.TimeUnit.SECONDS))
            s.start()
            assertEquals("network_error", code { NativeHttp().fetch(HttpRequestSpec(s.url("/a").toString()), testPolicy) })
            assertEquals("timeout", code { NativeHttp().fetch(HttpRequestSpec(s.url("/b").toString(), timeoutMs = 1_000), testPolicy) })
        }
    }

    @Test
    fun followsRedirectsAndDowngradesPostTo303Get() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(303).setHeader("Location", "/final"))
            s.enqueue(MockResponse().setBody("olá"))
            s.start()
            val r = NativeHttp().fetch(HttpRequestSpec(s.url("/start").toString(), method = "POST", body = "x".toByteArray(), headers = mapOf("Content-Type" to "text/plain")), testPolicy)
            assertEquals(200, r.status)
            assertTrue(r.redirected)
            assertEquals("olá", String(r.body))
            assertEquals("POST", s.takeRequest().method)
            assertEquals("GET", s.takeRequest().method)
        }
    }

    @Test
    fun redirectToForbiddenTargetIsBlockedBeforeConnecting() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://0.0.0.0/latest"))
            s.start()
            assertEquals("network_blocked", code { NativeHttp().fetch(HttpRequestSpec(s.url("/").toString()), testPolicy) })
            assertEquals(1, s.requestCount) // só o primeiro salto saiu; o destino proibido nem foi tentado
        }
    }

    @Test
    fun redirectFromLanToCleartextPublicIsBlocked() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "http://8.8.8.8/"))
            s.start()
            assertEquals("cleartext_blocked", code { NativeHttp().fetch(HttpRequestSpec(s.url("/").toString()), testPolicy) })
        }
    }

    @Test
    fun manualRedirectIsReturnedAsIs() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/x"))
            s.start()
            val r = NativeHttp().fetch(HttpRequestSpec(s.url("/").toString(), redirect = "manual"), testPolicy)
            assertEquals(302, r.status)
            assertEquals("/x", r.headers["location"])
        }
    }

    @Test
    fun redirectErrorModeFails() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(301).setHeader("Location", "/x"))
            s.start()
            assertEquals("redirect_blocked", code { NativeHttp().fetch(HttpRequestSpec(s.url("/").toString(), redirect = "error"), testPolicy) })
        }
    }

    @Test
    fun responseLargerThanLimitIsRejected() {
        MockWebServer().use { s ->
            val big = okio.Buffer().write(ByteArray(NativeHttp.MAX_RESPONSE_BYTES + 1024))
            s.enqueue(MockResponse().setBody(big))
            s.start()
            assertEquals("response_too_large", code { NativeHttp().fetch(HttpRequestSpec(s.url("/").toString()), testPolicy) })
        }
    }

    @Test
    fun noCookiesAreStoredBetweenRequests() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setHeader("Set-Cookie", "a=1").setBody("1"))
            s.enqueue(MockResponse().setBody("2"))
            s.start()
            val http = NativeHttp()
            http.fetch(HttpRequestSpec(s.url("/").toString()), testPolicy)
            http.fetch(HttpRequestSpec(s.url("/").toString()), testPolicy)
            s.takeRequest()
            assertNull(s.takeRequest().getHeader("Cookie"))
        }
    }

    @Test
    fun credentialsAreNotSentToAnotherOriginAfterRedirect() {
        // Auditoria A3: antes só o Authorization era removido; Cookie e chaves de API customizadas vazavam.
        MockWebServer().use { a ->
            MockWebServer().use { b ->
                b.enqueue(MockResponse().setBody("fim"))
                b.start()
                a.enqueue(MockResponse().setResponseCode(302).setHeader("Location", b.url("/destino").toString()))
                a.start()
                val headers = mapOf("Authorization" to "Bearer s", "Cookie" to "sid=1", "X-Api-Key" to "k", "X-Auth-Token" to "t", "X-Client-Secret" to "z", "X-Outro" to "ok")
                NativeHttp().fetch(HttpRequestSpec(a.url("/").toString(), headers = headers), testPolicy)
                val first = a.takeRequest()
                assertEquals("Bearer s", first.getHeader("Authorization")) // na origem original continuam
                val second = b.takeRequest()
                for (h in listOf("Authorization", "Cookie", "X-Api-Key", "X-Auth-Token", "X-Client-Secret")) assertNull("$h vazou para outra origem", second.getHeader(h))
                assertEquals("ok", second.getHeader("X-Outro"))
            }
        }
    }

    @Test
    fun credentialsStayOnTheSameOriginRedirect() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/dois"))
            s.enqueue(MockResponse().setBody("fim"))
            s.start()
            NativeHttp().fetch(HttpRequestSpec(s.url("/um").toString(), headers = mapOf("Authorization" to "Bearer s")), testPolicy)
            s.takeRequest()
            assertEquals("Bearer s", s.takeRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun credentialHeaderClassification() {
        for (h in listOf("Authorization", "cookie", "Proxy-Authorization", "X-Api-Key", "x-apikey", "X-Auth-Token", "Private-Key", "Client-Secret", "X-Amz-Security-Token"))
            assertTrue("$h devia ser tratado como credencial", NativeHttp.isCredentialHeader(h))
        for (h in listOf("Content-Type", "Accept", "User-Agent", "X-Request-Id", "If-None-Match"))
            assertFalse("$h não é credencial", NativeHttp.isCredentialHeader(h))
    }

    @Test
    fun webDavMethodsAreAllowedAndBodylessProppatchDoesNotCrash() {
        MockWebServer().use { s ->
            s.enqueue(MockResponse().setResponseCode(207).setBody("<multistatus/>"))
            s.enqueue(MockResponse().setResponseCode(207))
            s.start()
            val http = NativeHttp()
            val r = http.fetch(HttpRequestSpec(s.url("/dav/").toString(), method = "PROPFIND", headers = mapOf("Depth" to "1"), body = "<propfind/>".toByteArray()), testPolicy)
            assertEquals(207, r.status)
            assertEquals("PROPFIND", s.takeRequest().method)
            // o OkHttp recusa PROPPATCH sem corpo (IllegalArgumentException): o Quil manda um corpo vazio
            assertEquals(207, http.fetch(HttpRequestSpec(s.url("/dav/").toString(), method = "PROPPATCH"), testPolicy).status)
            assertEquals("PROPPATCH", s.takeRequest().method)
        }
    }

    // ------------------------------------------------------------------ utilidades

    @Test
    fun rateLimiterAllowsBurstThenBlocksThenRecovers() {
        var now = 0L
        val rl = RateLimiter(3, 1000) { now }
        assertTrue(rl.tryAcquire()); assertTrue(rl.tryAcquire()); assertTrue(rl.tryAcquire())
        assertFalse(rl.tryAcquire())
        now = 1001
        assertTrue(rl.tryAcquire())
    }

    @Test
    fun fileNamesAreSanitised() {
        assertEquals("passwd", SafeNames.fileName("../../etc/passwd").substringAfterLast('_'))
        assertFalse(SafeNames.fileName("a/b\\c:d*e?.txt").any { it in "/\\:*?" })
        assertEquals("arquivo", SafeNames.fileName("   "))
        assertEquals("arquivo", SafeNames.fileName("..."))
        assertEquals("x", SafeNames.fileName(null, "x"))
        assertEquals(120, SafeNames.fileName("a".repeat(500)).length)
        assertFalse(SafeNames.fileName(".hidden").startsWith("."))
    }
}
