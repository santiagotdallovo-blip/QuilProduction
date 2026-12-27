package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * `Quil.tcp.connect` pela ponte de verdade (4.8.0). O caminho foi refeito para tentar os outros endereços de um nome com vários registros A
 * (K40); aqui fica o que NÃO pode ter mudado: conectar, trocar bytes nos dois sentidos, fechar, e os erros de destino mapeados.
 * A queda de um endereço para o próximo é provada no teste de unidade `NetFailoverTest` (precisa de um nome com endereço morto).
 */
@RunWith(AndroidJUnit4::class)
class TcpConnectTest {
    private val quil = QuilHarness()
    private var server: ServerSocket? = null

    @After
    fun tearDown() {
        runCatching { server?.close() }
        quil.cleanUp()
    }

    @Test
    fun connectsToALoopbackServerAndExchangesBytesBothWays() {
        val srv = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).also { server = it }
        thread(isDaemon = true, name = "tcp-eco") {
            runCatching {
                srv.accept().use { c ->
                    val buf = ByteArray(64)
                    val n = c.getInputStream().read(buf)
                    c.getOutputStream().write("eco:".toByteArray() + buf.copyOf(n))
                    c.getOutputStream().flush()
                    Thread.sleep(300)
                }
            }
        }
        val s = quil.open(quil.install("TcpLoopback", listOf("network.loopback")))
        val r = s.obj(
            "const c = await Quil.tcp.connect('127.0.0.1', ${srv.localPort}, { timeout: 5000 });" +
                "const got = new Promise((ok, no) => { c.on('data', (d) => ok(new TextDecoder().decode(d))); c.on('close', () => no('fechou sem dados')); });" +
                "await c.send(new TextEncoder().encode('oi'));" +
                "const texto = await got; await c.close();" +
                "return { texto, remote: c.remote || null };",
        )
        assertEquals("eco:oi", r.getString("texto"))
        s.close()
    }

    @Test
    fun aPortNobodyListensOnIsAnErrorNotAHang() {
        val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val s = quil.open(quil.install("TcpRefused", listOf("network.loopback")))
        val t0 = System.currentTimeMillis()
        val code = s.js(
            "try { await Quil.tcp.connect('127.0.0.1', $closed, { timeout: 4000 }); return 'conectou'; } catch (e) { return e.code; }",
        ) as String
        assertTrue("o erro é de rede ou prazo, não 'conectou': $code", code == "network_error" || code == "timeout")
        assertTrue("falhou dentro do prazo", System.currentTimeMillis() - t0 < 12_000)
        s.close()
    }

    @Test
    fun theDeviceItselfStillNeedsTheLoopbackPermission() {
        val s = quil.open(quil.install("TcpNoLoopback", listOf("network.internet")))
        val code = s.js("try { await Quil.tcp.connect('127.0.0.1', 9, { timeout: 2000 }); return 'conectou'; } catch (e) { return e.code; }") as String
        assertEquals("network_blocked", code)
        s.close()
    }
}
