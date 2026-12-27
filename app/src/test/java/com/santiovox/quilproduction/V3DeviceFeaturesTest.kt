package com.santiovox.quilproduction

import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.santiovox.quilproduction.runtime.Barcodes
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.LaunchActions
import com.santiovox.quilproduction.runtime.WireGuardConfig
import org.json.JSONArray
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class V3DeviceFeaturesTest {
    // ---------------------------------------------------------------- manifesto final: nada liga sozinho

    /**
     * Provedores rodam em todo início do app, antes de qualquer escolha do usuário. Uma biblioteca nova que traga um
     * (como a telemetria do ONNX Runtime) tem de ser avaliada e entrar nesta lista de propósito.
     */
    @Test
    fun noLibraryAddsAutoStartingProviders() {
        val merged = java.io.File("build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml")
        assertTrue("manifesto final não encontrado: rode o build antes", merged.isFile)
        val doc = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(merged)
        val nodes = doc.getElementsByTagName("provider")
        val names = (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttributeNS("http://schemas.android.com/apk/res/android", "name") }
        assertEquals(setOf("androidx.core.content.FileProvider", "androidx.startup.InitializationProvider"), names.toSet())
    }

    // ---------------------------------------------------------------- códigos de barras

    /** Desenha o código com o ZXing num quadro maior, em tons de cinza (como o plano Y da câmera). */
    private fun draw(text: String, format: BarcodeFormat, w: Int, h: Int): ByteArray {
        val matrix = MultiFormatWriter().encode(text, format, w - 80, h - 80)
        val luma = ByteArray(w * h) { 0xFF.toByte() }
        for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix.get(x, y)) luma[(y + 40) * w + x + 40] = 0
        return luma
    }

    @Test
    fun readsQrFromCameraLumaAndFromArgbIncludingInverted() {
        val luma = draw("https://exemplo.teste/quil?á=1", BarcodeFormat.QR_CODE, 400, 400)
        val found = Barcodes.decodeLuma(luma, 400, 400, Barcodes.formats(null))
        assertEquals("qr", Barcodes.name(found!!.second))
        val argb = IntArray(luma.size) { if (luma[it].toInt() == 0) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
        assertEquals(found.first, Barcodes.decodeArgb(argb, 400, 400, Barcodes.formats(JSONArray().put("qr")))!!.first)
        val inverted = IntArray(argb.size) { argb[it] xor 0x00FFFFFF }
        assertEquals(found.first, Barcodes.decodeArgb(inverted, 400, 400, Barcodes.formats(null))!!.first)
    }

    @Test
    fun rotatedOneDimensionalCodeIsReadAfterRotating() {
        val upright = draw("7891000315507", BarcodeFormat.EAN_13, 480, 200)
        // Quadro "deitado" (como a câmera entrega em retrato): gira 3 vezes e confere que uma rotação o endireita.
        var sideways = upright
        var w = 480
        var h = 200
        repeat(3) { sideways = Barcodes.rotate90(sideways, w, h); w = h.also { h = w } }
        val formats = Barcodes.formats(JSONArray().put("ean13"))
        val back = Barcodes.rotate90(sideways, w, h)
        assertEquals("7891000315507", Barcodes.decodeLuma(back, h, w, formats)!!.first)
    }

    @Test
    fun cameraFrameWithRowPaddingAndSidewaysCodeIsRead() {
        val upright = draw("7891000315507", BarcodeFormat.EAN_13, 480, 200)
        // Deita o quadro e acrescenta 32 bytes de sobra em cada linha, como fazem vários sensores.
        var sideways = upright
        var w = 480
        var h = 200
        repeat(3) { sideways = Barcodes.rotate90(sideways, w, h); w = h.also { h = w } }
        val stride = w + 32
        val buffer = java.nio.ByteBuffer.allocateDirect(stride * (h - 1) + w) // a última linha vem sem a sobra
        for (row in 0 until h) {
            buffer.position(row * stride)
            buffer.put(sideways, row * w, w)
        }
        val formats = Barcodes.formats(JSONArray().put("ean13"))
        assertEquals("7891000315507", Barcodes.decodeFrame(buffer, stride, w, h, 90, formats)!!.first)
        assertNull(Barcodes.decodeFrame(buffer, stride, w, h, 0, Barcodes.formats(JSONArray().put("qr"))))
    }

    @Test
    fun fourRotationsRestoreTheImage() {
        val image = ByteArray(12) { it.toByte() }
        var out = image
        var w = 4
        var h = 3
        repeat(4) { out = Barcodes.rotate90(out, w, h); w = h.also { h = w } }
        assertArrayEquals(image, out)
        assertArrayEquals(byteArrayOf(8, 4, 0, 9, 5, 1, 10, 6, 2, 11, 7, 3), Barcodes.rotate90(image, 4, 3))
    }

    @Test
    fun noCodeAndUnknownFormat() {
        assertNull(Barcodes.decodeLuma(ByteArray(100 * 100) { 127 }, 100, 100, Barcodes.formats(null)))
        assertThrows(BridgeException::class.java) { Barcodes.formats(JSONArray().put("inventado")) }
    }

    // ---------------------------------------------------------------- VPN: o Quil decide quais apps usam o túnel

    private val config = """
        [Interface]
        PrivateKey = abc
        Address = 10.0.0.2/32
          includedapplications = com.banco.app
        ExcludedApplications=com.outro
        [Peer]
        PublicKey = def
        AllowedIPs = 0.0.0.0/0
    """.trimIndent()

    @Test
    fun vpnConfigIsRestrictedToQuilByDefault() {
        val out = WireGuardConfig.scoped(config, "pkg.quil", allApps = false)
        assertFalse(out.contains("com.banco.app"))
        assertFalse(out.contains("com.outro"))
        val lines = out.lines().map { it.trim() }
        assertEquals("IncludedApplications = pkg.quil", lines[lines.indexOf("[Interface]") + 1])
        assertEquals(1, lines.count { it.startsWith("IncludedApplications") })
    }

    @Test
    fun vpnAllAppsStillDropsAppListsFromTheText() {
        val out = WireGuardConfig.scoped(config, "pkg.quil", allApps = true)
        assertFalse(out.contains("Applications", ignoreCase = true))
        assertTrue(out.contains("[Peer]"))
    }

    @Test
    fun vpnConfigWithoutInterfaceIsRejected() {
        assertThrows(BridgeException::class.java) { WireGuardConfig.scoped("[Peer]\nPublicKey = x", "pkg", false) }
        assertThrows(BridgeException::class.java) { WireGuardConfig.scoped("[Interface]\n" + "#".repeat(9000), "pkg", false) }
    }

    // ---------------------------------------------------------------- ações de widget

    @Test
    fun launchActionWaitsUntilTheAppAsksAndIsDeliveredOnce() {
        LaunchActions.deliver("app-a", "Somar")
        assertNull(LaunchActions.take("app-b"))
        assertEquals("Somar", LaunchActions.take("app-a"))
        assertNull(LaunchActions.take("app-a"))
        val seen = ArrayList<String>()
        val registration = LaunchActions.listen("app-a") { seen.add(it) }
        LaunchActions.deliver("app-a", "widget")
        assertEquals(listOf("widget"), seen)
        assertNull(LaunchActions.take("app-a"))
        registration.close()
        LaunchActions.deliver("app-a", "depois")
        assertEquals("depois", LaunchActions.take("app-a"))
        LaunchActions.forget("app-a")
    }
}
