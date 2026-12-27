package com.santiovox.quilproduction.debug

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.santiovox.quilproduction.runtime.NetSeal
import org.json.JSONObject
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Só no build de depuração (V5 §54): mede se uma página consegue mandar dados para fora por WebRTC, WebSocket e
 * fetch, e se o código do processo consegue abrir socket, resolver nome e mandar UDP. Roda em dois processos:
 * `:controle` (sem filtro) e `:selado` ([NetSeal]). O resultado vai para `files/netseal-<processo>.json`; o
 * [com.santiovox.quilproduction.NetSealTest] conta, no servidor, os pacotes que chegaram.
 */
open class NetSealProbeActivity : Activity() {
    private lateinit var out: File
    private val result = JSONObject()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        val process = NetSeal.processName(application).substringAfter(':', "principal")
        if (process == "controle" && Build.VERSION.SDK_INT >= 28) runCatching { WebView.setDataDirectorySuffix("controle") }
        super.onCreate(savedInstanceState)
        out = File(filesDir, "netseal-$process.json").apply { delete() }
        val ip = intent.getStringExtra("ip") ?: "127.0.0.1"
        val udp = intent.getIntExtra("udp", 0)
        val tcp = intent.getIntExtra("tcp", 0)
        val udpJava = intent.getIntExtra("udpJava", udp)
        val tcpJava = intent.getIntExtra("tcpJava", tcp)
        result.put("process", process).put("sealed", NetSeal.sealed).put("sealResult", NetSeal.result).put("pid", Process.myPid())

        // 1) código do próprio processo (Java -> bionic -> kernel)
        thread(name = "netseal-java") {
            result.put("javaTcp", runCatching { Socket().use { it.connect(InetSocketAddress(ip, tcpJava), 2_000); "conectou" } }.getOrElse { "erro: ${it.message}" })
            result.put("javaUdp", runCatching {
                DatagramSocket().use { it.send(DatagramPacket(ByteArray(8), 8, InetAddress.getByName(ip), udpJava)); "enviou" }
            }.getOrElse { "erro: ${it.message}" })
            val name = "quil-netseal-${System.nanoTime()}.example.com"
            result.put("dns", runCatching { InetAddress.getByName(name).hostAddress ?: "?" }.getOrElse { "erro: ${it.javaClass.simpleName}: ${it.message}" })
        }

        // 2) a página (WebRTC com STUN no servidor do teste, WebSocket e fetch)
        val web = WebView(this)
        setContentView(web)
        web.settings.javaScriptEnabled = true
        web.addJavascriptInterface(object {
            @JavascriptInterface
            fun done(json: String) {
                result.put("page", JSONObject(json))
                Thread.sleep(500)
                out.writeText(result.toString())
                runOnUiThread { finish(); Process.killProcess(Process.myPid()) }
            }
        }, "Probe")
        val html = """
            <!doctype html><meta charset="utf-8"><body>sonda<script>
            (async function () {
              const ip = ${JSONObject.quote(ip)}, udp = $udp, tcp = $tcp, out = {};
              try {
                const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:' + ip + ':' + udp }] });
                pc.createDataChannel('x');
                await pc.setLocalDescription(await pc.createOffer());
                await new Promise(r => setTimeout(r, 5000));
                out.webrtc = { gathering: pc.iceGatheringState, candidates: (pc.localDescription.sdp.match(/a=candidate/g) || []).length };
                pc.close();
              } catch (e) { out.webrtc = 'erro: ' + e; }
              out.ws = await new Promise(res => {
                try { const w = new WebSocket('wss://' + ip + ':' + tcp + '/'); w.onopen = () => res('aberto'); w.onerror = () => res('erro'); }
                catch (e) { res('exceção: ' + e); }
                setTimeout(() => res('tempo esgotado'), 5000);
              });
              try { await fetch('https://' + ip + ':' + tcp + '/f', { mode: 'no-cors' }); out.fetch = 'ok'; } catch (e) { out.fetch = 'erro: ' + e.message; }
              Probe.done(JSON.stringify(out));
            })();
            </script>
        """.trimIndent()
        web.loadDataWithBaseURL("https://sonda.invalid/", html, "text/html", "utf-8", null)
    }
}

/** A mesma sonda num processo sem filtro (controle da medição). */
class NetSealControlActivity : NetSealProbeActivity()
