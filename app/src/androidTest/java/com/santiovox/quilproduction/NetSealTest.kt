package com.santiovox.quilproduction

import android.content.ComponentName
import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * V5 §54 — a quinta barreira contra o WebRTC (as quatro de 4.2/4.3 falharam, ver docs/V45-LIMITES-MEDIDOS.md):
 * processo separado selado pelo kernel (seccomp com TSYNC). Mesma sonda em dois processos; o servidor do teste conta o
 * que chega. O controle PRECISA receber pacotes, senão a medição não vale.
 */
@RunWith(AndroidJUnit4::class)
class NetSealTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun deviceIp(): String = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .first { it is Inet4Address }.hostAddress!!

    private class Server {
        val udp = DatagramSocket(0)
        val tcp = ServerSocket(0)
        val udpCount = AtomicInteger()
        val tcpCount = AtomicInteger()
        private val running = java.util.concurrent.atomic.AtomicBoolean(true)
        init {
            thread(isDaemon = true) {
                val buf = ByteArray(2048)
                while (running.get()) runCatching { udp.receive(DatagramPacket(buf, buf.size)); udpCount.incrementAndGet() }
            }
            thread(isDaemon = true) {
                while (running.get()) runCatching { tcp.accept().use { tcpCount.incrementAndGet(); Thread.sleep(200) } }
            }
        }
        fun take() = udpCount.getAndSet(0) to tcpCount.getAndSet(0)
        fun close() { running.set(false); udp.close(); tcp.close() }
    }

    private fun probe(activity: String, process: String, ip: String, page: Server, java: Server): JSONObject {
        val file = File(ctx.filesDir, "netseal-$process.json").apply { delete() }
        ctx.startActivity(
            Intent().setComponent(ComponentName(ctx.packageName, "com.santiovox.quilproduction.debug.$activity"))
                .putExtra("ip", ip).putExtra("udp", page.udp.localPort).putExtra("tcp", page.tcp.localPort)
                .putExtra("udpJava", java.udp.localPort).putExtra("tcpJava", java.tcp.localPort)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
        )
        val end = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < end && !(file.isFile && file.length() > 0)) Thread.sleep(250)
        assertTrue("a sonda $activity não respondeu", file.isFile)
        Thread.sleep(1_500) // pacotes atrasados ainda contam
        return JSONObject(file.readText())
    }

    @Test
    fun sealedProcessCannotSendAnythingOut() {
        org.junit.Assume.assumeTrue("o processo sem rede precisa de um WebView atual", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val ip = deviceIp()
        // portas separadas: o que a PÁGINA manda (WebRTC por UDP; WebSocket e fetch por TCP) e o que o código Java manda
        val page = Server()
        val java = Server()
        try {
            val control = probe("NetSealControlActivity", "controle", ip, page, java)
            val (cPageUdp, cPageTcp) = page.take()
            val (cJavaUdp, cJavaTcp) = java.take()
            Log.i("NetSealTest", "controle: página udp=$cPageUdp tcp=$cPageTcp; java udp=$cJavaUdp tcp=$cJavaTcp; $control")
            assertTrue("o WebRTC do controle não mandou nada (medição inválida): $control", cPageUdp > 0)
            assertTrue("WebSocket/fetch do controle não conectaram (medição inválida): $control", cPageTcp > 0)
            assertTrue("o Java do controle não mandou nada (medição inválida): $control", cJavaUdp > 0 && cJavaTcp > 0)

            val sealed = probe("NetSealProbeActivity", "selado", ip, page, java)
            val (sPageUdp, sPageTcp) = page.take()
            val (sJavaUdp, sJavaTcp) = java.take()
            Log.i("NetSealTest", "selado: página udp=$sPageUdp tcp=$sPageTcp; java udp=$sJavaUdp tcp=$sJavaTcp; $sealed")
            assertTrue("o processo não foi selado: $sealed", sealed.getBoolean("sealed"))
            assertEquals("WebRTC saiu do processo selado: $sealed", 0, sPageUdp)
            assertEquals("WebSocket/fetch saíram do processo selado: $sealed", 0, sPageTcp)
            assertEquals("UDP do Java saiu do processo selado: $sealed", 0, sJavaUdp)
            assertEquals("TCP do Java saiu do processo selado: $sealed", 0, sJavaTcp)
            assertTrue(sealed.toString(), sealed.getString("javaTcp").startsWith("erro"))
            assertTrue(sealed.toString(), sealed.getString("javaUdp").startsWith("erro"))
            assertTrue(sealed.toString(), sealed.getString("dns").startsWith("erro"))
        } finally {
            page.close()
            java.close()
        }
    }
}
