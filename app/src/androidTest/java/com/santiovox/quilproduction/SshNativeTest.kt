package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.URL

/**
 * SSH, SFTP e link público nativos (JSch), sem Termux. O servidor de verdade é o OpenSSH do Linux interno do Quil
 * (Quil.ssh.serverStart), com a chave criada no cofre; o link público usa o localhost.run pela internet.
 */
@RunWith(AndroidJUnit4::class)
class SshNativeTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun execSftpKeysAndHostKeyPinningAgainstARealOpenSshServer() {
        // network.internet: o Linux interno baixa o openssh-server pelo apk
        val s = quil.open(quil.install("SshNativo", listOf("linux", "network.server", "network.loopback", "network.internet")))
        val r = s.obj(
            "const k = await Quil.ssh.keygen('teste', { engine: 'native' }); " +
                "const srv = await Quil.ssh.serverStart({ authorizedKeys: [k.publicKey], port: 0 }); " +
                "const c = { host: '127.0.0.1', port: srv.port, user: 'root', identity: 'teste', engine: 'native' }; " +
                "const r = await Quil.ssh.exec(c, 'echo \$((6*7)); uname -s; cat', { stdin: 'entrada' }); " +
                "const fixa = await Quil.ssh.exec(Object.assign({}, c, { hostKey: srv.fingerprint }), 'echo fixa'); " +
                // comando calado por mais tempo que o prazo de leitura (15 s): a sessão não pode cair
                "const calado = await Quil.ssh.exec(c, 'sleep 40; echo acordou', { timeout: 90000 }); " +
                "let trocada = ''; try { await Quil.ssh.exec(Object.assign({}, c, { hostKey: 'SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA' }), 'true'); } catch (e) { trocada = e.code; } " +
                "await Quil.fs.writeText('envio.txt', 'conteúdo do app'); " +
                "await Quil.ssh.upload(c, 'envio.txt', '/root/recebido.txt'); " +
                "const lista = (await Quil.ssh.list(c, '/root')).map(e => e.name); " +
                "await Quil.ssh.download(c, '/root/recebido.txt', 'volta.txt'); " +
                "const volta = await Quil.fs.readText('volta.txt'); " +
                "const st = await Quil.ssh.stat(c, '/root/nao-existe'); " +
                "let senha = ''; try { await Quil.ssh.exec({ host: '127.0.0.1', port: srv.port, user: 'root', password: 'errada', engine: 'native' }, 'true'); } catch (e) { senha = e.code; } " +
                "let privada = ''; try { await Quil.secrets.get('quil.ssh.key.teste'); } catch (e) { privada = e.code; } " +
                "const chaves = await Quil.ssh.keys(); " +
                "await srv.close(); " +
                "return { out: r.stdout, ok: r.ok, hk: r.hostKey, fp: srv.fingerprint, fixa: fixa.stdout.trim(), calado: calado.stdout.trim(), trocada, lista: lista.join(','), volta, existe: st.exists, senha, privada, chaves: chaves.join(','), pub: k.publicKey };",
            900_000,
        )
        assertEquals(r.toString(), "42\nLinux\nentrada", r.getString("out").trim())
        assertTrue(r.getBoolean("ok"))
        assertEquals("a impressão digital vista pelo JSch difere da do ssh-keygen", r.getString("fp"), r.getString("hk"))
        assertEquals("fixa", r.getString("fixa"))
        assertEquals("acordou", r.getString("calado"))
        assertEquals("host_key_changed", r.getString("trocada"))
        assertTrue(r.getString("lista"), "recebido.txt" in r.getString("lista").split(','))
        assertEquals("conteúdo do app", r.getString("volta"))
        assertEquals(false, r.getBoolean("existe"))
        assertEquals("auth_failed", r.getString("senha"))
        assertEquals("secret_not_exportable", r.getString("privada"))
        assertEquals("teste", r.getString("chaves"))
        assertTrue(r.getString("pub"), r.getString("pub").startsWith("ecdsa-sha2-nistp256 "))
    }

    @Test
    fun publicLinkOnlyForTheAppsOwnPortAndOnlyAfterTheUserConfirms() {
        val s = quil.open(quil.install("TunelNativo", listOf("network.server", "network.internet")))
        val r = s.obj(
            "window.srv = await Quil.server.start({ onrequest: (req, res) => res.send('olá do quil ' + req.path) }); " +
                "let alheia = ''; try { await Quil.tunnel.start(5555); } catch (e) { alheia = e.code; } " +
                "return { port: window.srv.port, alheia };",
        )
        assertEquals("not_owner", r.getString("alheia"))
        val port = r.getInt("port")

        // o usuário recusa
        s.start("recusa", "try { await Quil.tunnel.start($port); return 'abriu'; } catch (e) { return e.code; }")
        val shown = s.answerConfirm(false)
        assertTrue(shown, "PÚBLICO" in shown && "localhost.run" in shown)
        assertEquals("cancelled", s.result("recusa"))

        // o usuário aceita: o endereço público chega ao servidor do app
        s.start("aceita", "window.t = await Quil.tunnel.start($port); return { url: window.t.url, provider: window.t.provider };")
        s.answerConfirm(true)
        val t = s.result("aceita", 60_000) as org.json.JSONObject
        val url = t.getString("url")
        assertTrue(url, Regex("https://[a-z0-9-]+(\\.[a-z0-9-]+)*\\.lhr\\.(life|pro)").matches(url))
        var body = ""
        var ultimo = "nenhuma tentativa terminou"
        var dnsUltimo = ""
        val t0 = System.currentTimeMillis()
        android.util.Log.i("QuilTeste", "tunel-url: $url")
        try {
            // o nome público só existe enquanto o túnel está de pé e o DNS do serviço pode demorar: espera até 90 s e registra quando o nome passou a resolver
            quil.waitFor(90_000, "resposta pelo link público $url") {
                val dns = try {
                    "resolveu " + java.net.InetAddress.getAllByName(URL(url).host).joinToString { it.hostAddress ?: "?" }
                } catch (e: Exception) { "não resolveu (${e.javaClass.simpleName})" }
                if (dns != dnsUltimo) { dnsUltimo = dns; android.util.Log.i("QuilTeste", "dns do link público aos ${(System.currentTimeMillis() - t0) / 1000} s: $dns") }
                if (!dns.startsWith("resolveu")) {
                    ultimo = dns
                    android.os.SystemClock.sleep(1_000) // sem o nome não há o que pedir; não martela o resolvedor
                    return@waitFor false
                }
                body = try {
                    val c = URL("$url/teste").openConnection() as HttpURLConnection
                    c.connectTimeout = 10_000; c.readTimeout = 10_000
                    val code = c.responseCode
                    val txt = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
                    c.disconnect()
                    val novo = "HTTP $code: ${txt.take(200).replace('\n', ' ')}"
                    if (novo != ultimo) { ultimo = novo; android.util.Log.i("QuilTeste", "link público: $novo") }
                    if (code in 200..299) txt else ""
                } catch (e: Exception) {
                    val novo = "${e.javaClass.simpleName}: ${e.message}"
                    if (novo != ultimo) { ultimo = novo; android.util.Log.i("QuilTeste", "link público: $novo") }
                    ""
                }
                body.isNotEmpty()
            }
        } catch (e: AssertionError) {
            throw AssertionError("${e.message} (última resposta: $ultimo)", e)
        }
        assertEquals("olá do quil /teste", body)
        s.js("await window.t.close(); return 1;")
    }
}
