package com.santiovox.quilproduction

import android.content.Intent
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.Isolation
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * V5 §54 — app real em modo offline estrito, aberto pelo caminho normal do Quil ([RunnerActivity.intent]): roda no
 * processo `:selado`, a ponte funciona (Quil.app.info, Quil.fs), a rede pelo Quil é negada sem perguntar e nada sai da
 * página (WebRTC, WebSocket, fetch) — o servidor do teste conta zero.
 */
@RunWith(AndroidJUnit4::class)
class StrictOfflineTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun deviceIp(): String = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }.flatMap { it.inetAddresses.toList() }.first { it is Inet4Address }.hostAddress!!

    @Test
    fun strictAppRunsSealedAndNothingLeaves() {
        org.junit.Assume.assumeTrue("o processo sem rede precisa de um WebView atual", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val ip = deviceIp()
        val udp = DatagramSocket(0)
        val tcp = ServerSocket(0)
        val udpCount = AtomicInteger()
        val tcpCount = AtomicInteger()
        val running = AtomicBoolean(true)
        thread(isDaemon = true) { val b = ByteArray(2048); while (running.get()) runCatching { udp.receive(DatagramPacket(b, b.size)); udpCount.incrementAndGet() } }
        thread(isDaemon = true) { while (running.get()) runCatching { tcp.accept().use { tcpCount.incrementAndGet() } } }
        try {
            val html = """
                <!doctype html><meta charset="utf-8"><title>Estrito</title><body>estrito<script>
                (async function () {
                  const out = {};
                  try { const i = await Quil.app.info(); out.isolation = i.isolation; } catch (e) { out.info = 'erro ' + e.code; }
                  try { const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:$ip:${udp.localPort}' }] }); pc.createDataChannel('x');
                        await pc.setLocalDescription(await pc.createOffer()); await new Promise(r => setTimeout(r, 5000));
                        out.candidates = (pc.localDescription.sdp.match(/a=candidate/g) || []).length; pc.close(); } catch (e) { out.webrtc = 'erro ' + e; }
                  out.ws = await new Promise(res => { try { const w = new WebSocket('wss://$ip:${tcp.localPort}/'); w.onopen = () => res('aberto'); w.onerror = () => res('erro'); } catch (e) { res('exceção'); } setTimeout(() => res('tempo'), 5000); });
                  try { await fetch('https://$ip:${tcp.localPort}/x', { mode: 'no-cors' }); out.fetch = 'ok'; } catch (e) { out.fetch = 'erro'; }
                  try { await Quil.http.stream('https://$ip:${tcp.localPort}/'); out.http = 'ok'; } catch (e) { out.http = e.code; }
                  await Quil.fs.writeText('resultado.json', JSON.stringify(out));
                })();
                </script>
            """.trimIndent()
            val app = quil.installHtml(html, emptySet())
            assertTrue("app sem rede deveria poder ser estrito: ${Isolation.blockedBy(app)}", Isolation.defaultForNewApp(app))
            Isolation.setStrict(quil.context, app.id, true)
            val intent = RunnerActivity.intent(quil.context, app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            assertEquals(RunnerActivitySealed::class.java.name, intent.component!!.className)
            quil.context.startActivity(intent)

            val dir = quil.container.repository.dataDir(app.id)
            val end = System.currentTimeMillis() + 90_000
            var file: File? = null
            while (System.currentTimeMillis() < end) {
                file = dir.walkTopDown().firstOrNull { it.name == "resultado.json" && it.length() > 0 }
                if (file != null) break
                Thread.sleep(300)
            }
            assertTrue("o app estrito não gravou o resultado (a ponte não funcionou no processo selado?)", file != null)
            Thread.sleep(1_500)
            val r = JSONObject(file!!.readText())
            Log.i("StrictOfflineTest", "udp=${udpCount.get()} tcp=${tcpCount.get()} $r")
            val iso = r.getJSONObject("isolation")
            assertTrue(r.toString(), iso.getBoolean("strictOffline"))
            assertTrue(r.toString(), iso.getBoolean("sealedProcess"))
            assertEquals(r.toString(), "kernel", iso.getString("networkGuarantee"))
            assertEquals("WebRTC saiu do app estrito: $r", 0, udpCount.get())
            assertEquals("TCP saiu do app estrito: $r", 0, tcpCount.get())
            assertEquals(r.toString(), 0, r.getInt("candidates"))
            assertEquals("a rede pelo Quil deveria ser negada sem perguntar: $r", "permission_denied", r.getString("http"))
            assertFalse(r.toString(), r.getString("ws") == "aberto")
        } finally {
            running.set(false)
            udp.close()
            tcp.close()
            // encerra o processo selado (o app aberto lá não é uma Session do harness)
            val am = quil.context.getSystemService(android.app.ActivityManager::class.java)
            am.runningAppProcesses?.filter { it.processName.endsWith(":selado") }?.forEach { android.os.Process.killProcess(it.pid) }
        }
    }
}
