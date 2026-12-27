package com.santiovox.quilproduction

import com.santiovox.quilproduction.manifest.Compatibility
import com.santiovox.quilproduction.manifest.DeviceEnv
import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import com.santiovox.quilproduction.manifest.PackageSignature
import com.santiovox.quilproduction.manifest.SignatureResult
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AuditLog
import com.santiovox.quilproduction.runtime.HttpRequestSpec
import com.santiovox.quilproduction.runtime.NativeHttp
import com.santiovox.quilproduction.runtime.NetAccess
import com.santiovox.quilproduction.runtime.NetException
import com.santiovox.quilproduction.runtime.NetPolicy
import com.santiovox.quilproduction.runtime.StreamHub
import com.santiovox.quilproduction.runtime.UsbSerialDrivers
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.Closeable
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

class V3FoundationTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ canais e revogação

    /** Bytes grandes atravessam sem base64 quando a página troca ArrayBuffer; os pequenos, e todos numa página que não troca, em base64: o conteúdo é o mesmo. */
    @Test
    fun streamBytesSkipBase64OnlyWhenThePageCanTakeThem() {
        val big = ByteArray(5000) { it.toByte() }; val texts = mutableListOf<org.json.JSONObject>(); val frames = mutableListOf<Pair<org.json.JSONObject, ByteArray>>()
        var takes = true; val hub = StreamHub(texts::add, binarySink = { e, b, _ -> if (takes) frames += e to b; takes })
        hub.emitBytes("x_1", "tcp.data", org.json.JSONObject(), big, 4000)
        assertEquals(1, frames.size); assertEquals(4000, frames[0].second.size); assertEquals(0, frames[0].first.getJSONObject("d").getJSONObject("b64").getInt("\$bin")); assertTrue(texts.isEmpty())
        hub.emitBytes("x_1", "tcp.data", org.json.JSONObject(), big, 10); takes = false; hub.emitBytes("x_1", "tcp.data", org.json.JSONObject().put("stream", 2), big)
        assertEquals(1, frames.size); assertEquals(2, texts.size)
        fun back(o: org.json.JSONObject) = java.util.Base64.getDecoder().decode(o.getJSONObject("d").getString("b64"))
        assertArrayEquals(big.copyOf(10), back(texts[0])); assertArrayEquals(big, back(texts[1])); assertEquals(2, texts[1].getJSONObject("d").getInt("stream"))
    }

    @Test
    fun revokingAPermissionClosesOnlyItsStreams() {
        val events = mutableListOf<JSONObject>()
        val hub = StreamHub(events::add)
        var closed = mutableListOf<String>()
        fun c(name: String) = Closeable { closed.add(name) }
        hub.register("a_1", c("internet"), QuilPermission.NETWORK_INTERNET)
        hub.register("b_1", c("shell"), QuilPermission.SHELL)
        hub.register("c_1", c("livre"))
        assertEquals(1, hub.closeByPermission(QuilPermission.SHELL))
        assertEquals(listOf("shell"), closed)
        assertEquals("stream.revoked", events.single().getString("ev"))
        assertTrue(hub.has("a_1") && hub.has("c_1") && !hub.has("b_1"))
        hub.closeAll()
        assertEquals(3, closed.size)
    }

    @Test
    fun streamLimitClosesWhatDoesNotFit() {
        val hub = StreamHub({}, max = 1)
        hub.register("a", Closeable { })
        var closed = false
        try {
            hub.registerOrClose("b", Closeable { closed = true })
            throw AssertionError("deveria falhar")
        } catch (e: com.santiovox.quilproduction.runtime.BridgeException) {
            assertEquals("limit_reached", e.code)
        }
        assertTrue(closed)
    }

    // ------------------------------------------------------------------ registro de atividade

    @Test
    fun auditRedactsSecretsAndRotates() {
        val dir = tmp.newFolder("app")
        val log = AuditLog({ dir }, maxBytes = 2_000)
        log.log("x", "net", "Authorization: Bearer abc123 senha=segredo token: t0k https://u:p@host/x sk-abcdefghijklmnopqrstuvwx")
        val first = log.read("x").single().getString("detail")
        for (secret in listOf("abc123", "segredo", "t0k", "u:p@", "sk-abcdefghijklmnop")) assertFalse(secret, first.contains(secret))
        repeat(200) { log.log("x", "n", "linha $it") }
        assertTrue(File(dir, AuditLog.FILE).length() < 5_000)
        assertEquals("linha 199", log.read("x", 1).single().getString("detail"))
        log.clear("x")
        assertTrue(log.read("x").isEmpty())
    }

    // ------------------------------------------------------------------ próprio aparelho

    @Test
    fun loopbackIsOnlyWhatTheAppWroteAsLoopback() {
        for (h in listOf("localhost", "127.0.0.1", "127.8.9.1", "[::1]", "::1", "2130706433")) assertTrue(h, NetAccess.isLoopbackHost(h))
        for (h in listOf("0.0.0.0", "192.168.0.1", "example.com", "app.localhost", "localhost.evil.com")) assertFalse(h, NetAccess.isLoopbackHost(h))
    }

    @Test
    fun plainHttpToSelfNeedsTheLoopbackPolicy() {
        val server = MockWebServer().apply { enqueue(MockResponse().setBody("eu")); start() }
        try {
            val url = "http://127.0.0.1:${server.port}/"
            val http = NativeHttp()
            val allowed = http.fetch(HttpRequestSpec(url), NetPolicy(allowPublic = false, allowLan = false, allowLoopback = true))
            assertEquals("eu", String(allowed.body))
            for (policy in listOf(NetPolicy(true, true), NetPolicy(false, false))) {
                try {
                    http.fetch(HttpRequestSpec(url), policy)
                    throw AssertionError("deveria bloquear")
                } catch (e: NetException) {
                    assertTrue(e.code, e.code == "network_blocked" || e.code == "cleartext_blocked")
                }
            }
        } finally {
            server.shutdown()
        }
    }

    // ------------------------------------------------------------------ manifesto v3

    private fun manifest(extra: String) = ManifestScanner.parse("""{"id":"com.t.app","name":"T","version":"1.0"$extra}""")

    @Test
    fun manifestV3FieldsAreReadAndValidated() {
        val ok = manifest(""","minQuil":"3.0.0","requires":{"android":30,"abis":["arm64-v8a"],"features":["nfc"],"memoryMb":2048},"optional":["midi"],"developer":{"name":"A","url":"u"},"runtimes":["python"]""")
        val m = (ok as ManifestScan.Found).manifest
        assertEquals("3.0.0", m.minQuil)
        assertEquals(listOf("nfc"), m.requires.features)
        assertEquals("A · u", m.developer)
        for (bad in listOf(""","minQuil":"três"""", ""","requires":{"features":["teletransporte"]}""", ""","requires":{"android":"30"}""", ""","optional":[1]""", ""","requires":[]""")) {
            assertTrue(bad, manifest(bad) is ManifestScan.Invalid)
        }
        assertTrue("manifesto antigo continua válido", manifest("") is ManifestScan.Found)
    }

    @Test
    fun compatibilityBlocksWhatIsRequiredAndWarnsAboutTheRest() {
        val m = (manifest(""","minQuil":"3.1","requires":{"android":31,"abis":["arm64-v8a"],"features":["nfc","termux"],"memoryMb":8000},"optional":["midi"]""") as ManifestScan.Found).manifest
        val r = Compatibility.check(m, DeviceEnv("3.0.0", 29, listOf("x86_64"), emptySet(), 4000, 100))
        assertEquals(4, r.blockers.size) // versão do Quil, Android, ABI e NFC
        assertTrue(r.warnings.any { "Linux nativo" in it } && r.warnings.any { "memória" in it } && r.warnings.any { "MIDI" in it })
        val fine = Compatibility.check(m, DeviceEnv("3.1.0", 34, listOf("arm64-v8a"), setOf("nfc", "midi", "termux"), 12000, 100))
        assertTrue(fine.blockers.isEmpty() && fine.warnings.isEmpty())
        assertTrue(Compatibility.compareVersions("3.0", "3.0.0") == 0 && Compatibility.compareVersions("3.10", "3.9") > 0)
    }

    // ------------------------------------------------------------------ assinatura de pacote

    private fun sha(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    private fun signed(id: String = "com.t.app", version: String = "1.0"): File {
        val dir = tmp.newFolder()
        File(dir, "index.html").writeText("<html></html>")
        File(dir, "js").mkdirs()
        File(dir, "js/a.js").writeText("1")
        val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val files = listOf("index.html", "js/a.js").associateWith { sha(File(dir, it)) }
        val sig = Signature.getInstance("SHA256withECDSA").apply { initSign(pair.private); update(PackageSignature.payload(id, version, files)) }.sign()
        val enc = Base64.getEncoder()
        File(dir, PackageSignature.FILE).writeText(
            JSONObject().put("format", "quil-sig-v1").put("publicKey", enc.encodeToString(pair.public.encoded))
                .put("files", JSONObject(files)).put("signature", enc.encodeToString(sig)).toString(),
        )
        return dir
    }

    @Test
    fun signatureIsVerified() {
        assertTrue(PackageSignature.verify(signed(), "com.t.app", "1.0") is SignatureResult.Valid)
        assertEquals(SignatureResult.Unsigned, PackageSignature.verify(tmp.newFolder(), "x", "1"))
    }

    @Test
    fun anyChangeBreaksTheSignature() {
        val cases = listOf<(File) -> Unit>(
            { File(it, "index.html").appendText("x") },
            { File(it, "extra.js").writeText("mal") },
            { File(it, "js/a.js").delete() },
            { File(it, PackageSignature.FILE).writeText("{") },
        )
        for (change in cases) {
            val d = signed()
            change(d)
            assertTrue(PackageSignature.verify(d, "com.t.app", "1.0") is SignatureResult.Invalid)
        }
        assertTrue(PackageSignature.verify(signed(), "com.outro.app", "1.0") is SignatureResult.Invalid)
        assertTrue(PackageSignature.verify(signed(), "com.t.app", "2.0") is SignatureResult.Invalid)
    }

    // ------------------------------------------------------------------ adaptadores seriais

    @Test
    fun serialControlBytes() {
        val line = UsbSerialDrivers.Line(115200, 8, "1", "none", dtr = true, rts = false)
        val cdc = UsbSerialDrivers.configure(UsbSerialDrivers.Kind.CDC, 0, line)
        assertArrayEquals(byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00, 0, 0, 8), cdc[0].data)
        assertEquals(0x20, cdc[0].request)
        assertEquals(1, cdc[1].value)
        assertEquals(0x001A to 0, UsbSerialDrivers.ftdiDivisor(115200))
        assertEquals(0x4138 to 0, UsbSerialDrivers.ftdiDivisor(9600))
        assertEquals(0 to 0, UsbSerialDrivers.ftdiDivisor(3_000_000))
        assertEquals(1 to 0, UsbSerialDrivers.ftdiDivisor(2_000_000))
        val cp = UsbSerialDrivers.configure(UsbSerialDrivers.Kind.CP210X, 0, line)
        assertArrayEquals(byteArrayOf(0x00, 0xC2.toByte(), 0x01, 0x00), cp[1].data)
        assertEquals(0x0800, cp[2].value)
        assertEquals(UsbSerialDrivers.Kind.CH34X, UsbSerialDrivers.detect(0x1A86, 0x7523, listOf(255)))
        assertEquals(UsbSerialDrivers.Kind.CDC, UsbSerialDrivers.detect(0x2341, 0x0043, listOf(2, 10)))
        assertEquals(null, UsbSerialDrivers.detect(0x1234, 0x1, listOf(3)))
        val data = byteArrayOf(1, 2, 10, 11, 1, 2, 12)
        assertArrayEquals(byteArrayOf(10, 11, 12), UsbSerialDrivers.stripFtdiStatus(data, 7, 4))
    }
}
