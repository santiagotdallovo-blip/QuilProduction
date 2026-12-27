package com.santiovox.quilproduction

import com.google.zxing.BarcodeFormat
import com.santiovox.quilproduction.runtime.Barcodes
import com.santiovox.quilproduction.runtime.Mdns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class LocalAddressesTest {
    private val ip = InetAddress.getByName("192.168.0.7") as Inet4Address

    @Test
    fun aNameIsAskedAndAnswered() {
        val q = Mdns.parse(Mdns.query("loja.local"))!!
        assertTrue(Mdns.asks(q, "loja.local"))
        assertFalse(Mdns.asks(q, "loja2.local"))
        val a = Mdns.parse(Mdns.answer("loja.local", listOf(ip)))!!
        assertTrue(a.response)
        assertEquals(listOf("192.168.0.7"), a.answers["loja.local"])
        assertFalse("uma resposta não é pergunta", Mdns.asks(a, "loja.local"))
        val direct = Mdns.parse(Mdns.answer("loja.local", listOf(ip), id = 77))!!
        assertEquals(77, direct.id)
        assertEquals(listOf("192.168.0.7"), direct.answers["loja.local"])
    }

    @Test
    fun brokenPacketsFromTheNetworkAreIgnored() {
        assertNull(Mdns.parse(ByteArray(3)))
        assertNull(Mdns.parse(Mdns.query("loja.local").copyOf(18)))
        // compressão que aponta para si mesma não pode travar
        assertNull(Mdns.parse(byteArrayOf(0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0xC0.toByte(), 12, 0, 1, 0, 1)))
        val r = java.util.Random(1)
        repeat(20_000) { Mdns.parse(ByteArray(r.nextInt(80)).also { b -> r.nextBytes(b) }) }
    }

    @Test
    fun labelsFollowDnsRules() {
        for (ok in listOf("loja", "a", "minha-loja-2")) assertTrue(ok, Mdns.validLabel(ok))
        for (bad in listOf("", "-a", "a-", "Loja", "ação", "a.b", "a".repeat(64))) assertFalse(bad, Mdns.validLabel(bad))
    }

    @Test
    fun theGeneratedCodeIsReadBack() {
        for ((f, text) in listOf(BarcodeFormat.QR_CODE to "http://loja.local:8080/?token=ação", BarcodeFormat.CODE_128 to "ABC-123")) {
            val rows = Barcodes.encode(text, f, if (f == BarcodeFormat.QR_CODE) 4 else 10)
            val k = 4
            val h = if (rows.size == 1) 60 else rows.size
            val w = rows[0].length
            val px = IntArray(w * k * h * k) { i -> val x = i % (w * k) / k; val y = i / (w * k) / k; if (rows[if (rows.size == 1) 0 else y][x] == '1') 0xFF000000.toInt() else -1 }
            val r = Barcodes.decodeArgb(px, w * k, h * k, listOf(f))
            assertNotNull(f.name, r)
            assertEquals(text, r!!.first)
        }
    }
}
