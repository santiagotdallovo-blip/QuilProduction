package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.Mdns
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket

/** M-09: os endereços que o app mostra abrem de verdade, dizem a verdade e continuam os mesmos amanhã. */
@RunWith(AndroidJUnit4::class)
class LocalServerTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private val permissions = listOf("network.server", "network.loopback", "network.local")

    @Test
    fun everyAnnouncedAddressAnswersAndTheAppKeepsItsPort() {
        val app = quil.install("Loja", permissions)
        var s = quil.open(app)
        val r = s.obj(
            "window.srv = await Quil.server.start({ name: 'loja', hostname: 'quilteste', onrequest: (q, r) => r.send('oi') }); " +
                "return { porta: srv.port, urls: srv.urls, nome: srv.hostname, prova: await srv.check(), info: (await srv.info()).urls, qr: await srv.qr({ path: '/a' }) };",
        )
        val port = r.getInt("porta")
        val urls = r.getJSONArray("urls").let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals("http://127.0.0.1:$port", urls.last())
        assertTrue("sem endereço da rede: $urls", urls.any { Regex("http://(10|192|172)\\.").containsMatchIn(it) })
        assertEquals("quilteste.local", r.getString("nome")); assertEquals("http://quilteste.local:$port", urls.first())
        assertEquals(r.getJSONArray("urls").toString(), r.getJSONArray("info").toString())
        val checks = r.getJSONArray("prova")
        for (i in 0 until checks.length()) checks.getJSONObject(i).let { c -> if (!c.getString("url").contains(".local")) assertTrue(c.toString(), c.getBoolean("ok")) }
        assertTrue(r.getJSONObject("qr").getString("svg").startsWith("<svg")); assertEquals(urls.first() + "/a", r.getJSONObject("qr").getString("url"))
        // outro aparelho perguntando pelo nome na rede recebe o IP deste
        val ip = Regex("http://([\\d.]+):").find(urls.first { !it.contains(".local") })!!.groupValues[1]
        assertEquals(ip, askMdns("quilteste.local"))
        s.close()

        // o app volta com a mesma porta, mesmo com outro servidor (outro nome) no meio
        s = quil.open(app)
        val again = s.obj("const b = await Quil.server.start({ name: 'outro', onrequest: (q, r) => r.send('b') }); const a = await Quil.server.start({ name: 'loja', onrequest: (q, r) => r.send('a') }); return { a: a.port, b: b.port };")
        assertEquals("a porta de ontem continua valendo", port, again.getInt("a")); assertNotEquals(port, again.getInt("b"))
    }

    @Test
    fun anImpostorOnTheAddressIsNotTakenForTheServerAndHttpsChecksItsOwnCertificate() {
        val s = quil.open(quil.install("Prova", permissions))
        val r = s.obj(
            "const a = await Quil.server.start({ tls: true, onrequest: (q, r) => r.send('oi') }); const b = await a.check(); " +
                "const normal = await Quil.server.start({ onrequest: (q, r) => r.send('path ' + q.path) }); " +
                "const fora = await (await Quil.http.fetch('http://127.0.0.1:' + normal.port + '/.well-known/quil-check')).text(); " +
                "let nome = ''; try { await Quil.server.start({ hostname: 'Nome Inválido' }); } catch (e) { nome = e.code; } return { b, fora, nome };",
        )
        val https = r.getJSONArray("b").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue(https.toString(), https.isNotEmpty() && https.all { it.getBoolean("ok") && it.getString("url").startsWith("https://") })
        assertEquals("sem o segredo, o caminho de teste é um pedido comum do app", "path /.well-known/quil-check", r.getString("fora"))
        assertEquals("bad_args", r.getString("nome"))
    }

    @Test
    fun aGeneratedCodeIsReadBackFromAnImageOfTheApp() {
        val s = quil.open(quil.install("Codigo"))
        val r = s.obj(
            "const c = await Quil.camera.encode('https://exemplo.test/ação?1', { format: 'qr' }); const k = 8, cv = document.createElement('canvas'); cv.width = cv.height = c.width * k; const g = cv.getContext('2d'); " +
                "g.fillStyle = '#fff'; g.fillRect(0, 0, cv.width, cv.height); g.fillStyle = '#000'; c.rows.forEach((row, y) => [...row].forEach((b, x) => { if (b === '1') g.fillRect(x * k, y * k, k, k); })); " +
                "await Quil.fs.writeFile('q.png', await new Promise(f => cv.toBlob(f))); const lido = await Quil.camera.decode('q.png'); " +
                "let longo = ''; try { await Quil.camera.encode('abc', { format: 'ean13' }); } catch (e) { longo = e.code; } return { lido, longo };",
        )
        assertEquals("https://exemplo.test/ação?1", r.getJSONArray("lido").getJSONObject(0).getString("text"))
        assertEquals("bad_args", r.getString("longo")); assertFalse(r.isNull("lido"))
    }

    private fun askMdns(host: String): String? {
        MulticastSocket(0).use { sock ->
            sock.soTimeout = 1500
            val q = Mdns.query(host).also { it[1] = 9 } // id 9: pergunta direta, de fora da porta 5353
            repeat(4) {
                for (i in com.santiovox.quilproduction.runtime.NetModule.lanInterfaces()) runCatching { sock.networkInterface = i; sock.send(DatagramPacket(q, q.size, InetAddress.getByName("224.0.0.251"), Mdns.PORT)) }
                val p = DatagramPacket(ByteArray(1500), 1500)
                if (runCatching { sock.receive(p) }.isSuccess) return Mdns.parse(p.data, p.length)?.answers?.get(host)?.first()
            }
        }
        return null
    }
}
