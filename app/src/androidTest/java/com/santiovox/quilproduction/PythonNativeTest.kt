package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.IsolatedBinding
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import kotlin.concurrent.thread

/** CPython nativo (Quil.python com engine native): processo isolado, ponte de arquivos e rede, limites. */
@RunWith(AndroidJUnit4::class)
class PythonNativeTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() {
        quil.cleanUp()
        IsolatedBinding.forceSlotsForTesting = false
    }

    @Test
    fun runsTheStandardLibraryWithExitCodesStdinAndTracebacks() {
        val s = quil.open(quil.install("PyBasico"))
        val r = s.obj(
            "const info = await Quil.python.engines(); " +
                "const ok = await Quil.python.run('import sys, json, sqlite3, hashlib, zlib, decimal, ssl, ctypes, datetime, re, statistics, csv\\n" +
                "c = sqlite3.connect(\":memory:\"); c.execute(\"create table t(x)\"); c.executemany(\"insert into t values (?)\", [(i,) for i in range(1000)])\\n" +
                "print(sys.version.split()[0], c.execute(\"select sum(x) from t\").fetchone()[0], hashlib.sha256(b\"quil\").hexdigest()[:8], sys.argv[1:], input())', " +
                "{ args: ['a', 'b c'], stdin: 'linha de entrada\\n' }); " +
                "const erro = await Quil.python.run('x = 1\\nraise ValueError(\"ruim\")'); " +
                "const saida = await Quil.python.run('import sys; print(\"antes\"); sys.exit(7)'); " +
                "const sintaxe = await Quil.python.run('def ('); " +
                "const json = await Quil.python.call('print(json.dumps({\"dobro\": INPUT[\"n\"] * 2}))', { n: 21 }); " +
                "return { info, ok, erro, saida, sintaxe, json };",
            120_000,
        )
        val info = r.getJSONObject("info")
        assertTrue(info.toString(), info.getBoolean("available") && info.getString("version") == "3.14.10")
        assertEquals("native", info.getString("defaultEngine"))
        val ok = r.getJSONObject("ok")
        assertEquals(ok.toString(), "3.14.10 499500 b7e81c21 ['a', 'b c'] linha de entrada", ok.getString("stdout").trim())
        assertTrue(ok.getBoolean("ok") && ok.getString("engine") == "native")
        val erro = r.getJSONObject("erro")
        assertEquals(1, erro.getInt("exitCode"))
        assertTrue(erro.getString("stderr"), "File \"<quil>\", line 2" in erro.getString("stderr") && "ValueError: ruim" in erro.getString("stderr"))
        assertFalse("o traceback mostra o inicializador", "_quilboot" in erro.getString("stderr"))
        val saida = r.getJSONObject("saida")
        assertEquals(7, saida.getInt("exitCode"))
        assertEquals("antes", saida.getString("stdout").trim())
        assertTrue(r.getJSONObject("sintaxe").getString("stderr").contains("SyntaxError"))
        assertEquals(42, r.getJSONObject("json").getInt("dobro"))
    }

    @Test
    fun filesGoThroughTheBridgeIntoTheAppsPrivateFolder() {
        val app = quil.install("PyArquivos")
        val s = quil.open(app)
        val r = s.obj(
            "const py = await Quil.python.run('import quil\\n" +
                "quil.write_text(\"dados/a.txt\", \"olá\")\\nquil.append_text(\"dados/a.txt\", \" mundo\")\\n" +
                "quil.write_bytes(\"dados/b.bin\", bytes(range(256)) * 4096)\\n" +
                "print(quil.read_text(\"dados/a.txt\"), len(quil.read_bytes(\"dados/b.bin\")), sorted(e[\"name\"] for e in quil.listdir(\"dados\")), quil.exists(\"nada\"))\\n" +
                "try:\\n    quil.read_text(\"../../fora\")\\nexcept quil.QuilError as e:\\n    print(e.code)\\n" +
                "try:\\n    quil.read_text(\"nao-existe.txt\")\\nexcept quil.QuilError as e:\\n    print(e.code)'); " +
                "const doJs = await Quil.fs.readText('dados/a.txt'); " +
                "return { out: py.stdout.trim(), err: py.stderr, doJs };",
            120_000,
        )
        val lines = r.getString("out").lines()
        assertEquals(r.toString(), "olá mundo 1048576 ['a.txt', 'b.bin'] False", lines[0])
        assertEquals("bad_path", lines[1])
        assertEquals("not_found", lines[2])
        // o que o Python gravou é o mesmo arquivo do Quil.fs do app
        assertEquals("olá mundo", r.getString("doJs"))
        assertTrue(File(quil.container.repository.dataDir(app.id), "dados/b.bin").length() == 1_048_576L)
    }

    @Test
    fun networkFollowsTheAppsPermissions() {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (!server.isClosed) {
                try {
                    server.accept().use { c ->
                        val inp = c.getInputStream().bufferedReader()
                        while (inp.readLine()?.isNotEmpty() == true) { /* cabeçalhos */ }
                        c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\nConnection: close\r\n\r\n{\"ok\":true}".toByteArray())
                    }
                } catch (_: Exception) {
                }
            }
        }
        try {
            val host = NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<Inet4Address>().first().hostAddress
            val code = "import quil, socket\\n" +
                "try:\\n    r = quil.fetch(\"http://$host:${server.localPort}/x\")\\n    print(\"status\", r.status, r.json())\\n" +
                "except quil.QuilError as e:\\n    print(\"recusado\", e.code)\\n" +
                "try:\\n    socket.create_connection((\"$host\", ${server.localPort}), timeout=3)\\n    print(\"socket direto: ABRIU\")\\n" +
                "except OSError as e:\\n    print(\"socket direto: bloqueado\")"
            val run = "const r = await Quil.python.run('$code'); return { out: r.stdout.trim(), err: r.stderr, code: r.exitCode };"
            // negada (sem decisão, o Quil perguntaria ao usuário e o Python esperaria a resposta)
            val negado = quil.install("PySemRede", listOf("network.local"), granted = emptyList())
            quil.set(negado, QuilPermission.NETWORK_LOCAL, PermState.DENY)
            val semRede = quil.open(negado).obj(run, 60_000)
            assertEquals(semRede.toString(), "recusado permission_denied\nsocket direto: bloqueado", semRede.getString("out"))
            val comRede = quil.open(quil.install("PyComRede", listOf("network.local"))).obj(run, 60_000)
            assertEquals(comRede.toString(), "status 200 {'ok': True}\nsocket direto: bloqueado", comRede.getString("out"))
        } finally {
            server.close()
        }
    }

    @Test
    fun theProcessIsIsolatedFromTheQuilAndOtherApps() {
        val dataDir = quil.context.applicationInfo.dataDir
        val s = quil.open(quil.install("PyIsolado"))
        val r = s.obj(
            "return { out: (await Quil.python.run('import os\\nprint(os.getuid() >= 90000)\\n" +
                "for p in [\"$dataDir\", \"$dataDir/databases\", \"/sdcard\", \"/data/local/tmp\"]:\\n" +
                "    try:\\n        os.listdir(p)\\n        print(\"LEU\", p)\\n    except OSError:\\n        print(\"negado\")\\n" +
                "for p in [\"/x.txt\", \"/data/local/tmp/x.txt\"]:\\n    try:\\n        open(p, \"w\").write(\"x\")\\n        print(\"GRAVOU\", p)\\n" +
                "    except OSError:\\n        print(\"negado\")')).stdout.trim() };",
            60_000,
        )
        assertEquals(r.toString(), listOf("True", "negado", "negado", "negado", "negado", "negado", "negado").joinToString("\n"), r.getString("out"))
    }

    @Test
    fun timeoutStreamingAndKill() {
        val s = quil.open(quil.install("PyFluxo"))
        val r = s.obj(
            "const t = await Quil.python.run('while True: pass', { timeout: 2000 }); " +
                "const p = await Quil.python.spawn('import sys\\nfor linha in sys.stdin:\\n    print(linha.strip().upper(), flush=True)\\nprint(\"fim\")'); " +
                "let out = ''; p.on('stdout', d => out += d); " +
                "await p.write('abc\\n'); await p.write('quil\\n'); await p.end(); const fim = await p.done; " +
                "const longo = await Quil.python.spawn('import time\\nprint(\"rodando\", flush=True)\\ntime.sleep(60)'); " +
                "await new Promise(r => longo.on('stdout', r)); await longo.kill(); const morto = await longo.done; " +
                "return { t, out, fim, morto };",
            120_000,
        )
        val t = r.getJSONObject("t")
        assertTrue(t.toString(), t.getBoolean("timedOut") && !t.getBoolean("ok"))
        assertEquals("ABC\nQUIL\nfim", r.getString("out").trim())
        assertEquals(0, r.getJSONObject("fim").getInt("exitCode"))
        assertTrue(r.getJSONObject("morto").toString(), r.getJSONObject("morto").getBoolean("killed"))
    }

    @Test
    fun theCodeTextIsNotVisibleToOtherIsolatedProcessesAndAndroid8PathWorks() {
        IsolatedBinding.forceSlotsForTesting = true
        val a = quil.open(quil.install("PyTextoA"))
        a.js("window.p = await Quil.python.spawn('import time\\nSEGREDO = \"PY_SEGREDO_\" + \"4455\"\\nprint(\"pronto\", flush=True)\\ntime.sleep(30)'); " +
            "await new Promise(r => window.p.on('stdout', r)); return 1;", 60_000)
        val seen = quil.open(quil.install("PyTextoB", listOf("shell.sandbox"))).obj(
            "return await Quil.shell.exec('m=PY_SEGREDO_; m=\${m}4455; sleep 31 >/dev/null 2>&1 & p=\$!; s=\"sleep \"; s=\${s}3; n=0; for d in /proc/[0-9]*; do c=\$(cat \$d/cmdline 2>/dev/null | tr \"\\\\0\" \" \"); " +
                "case \"\$c\" in *\"\$m\"*) echo VAZOU;; *_quilboot*|*\"\$s\"*) n=\$((n+1));; esac; done; echo vistos=\$n; kill \$p')",
            60_000,
        ).getString("stdout")
        assertFalse("o texto do código vazou: $seen", "VAZOU" in seen)
        assertTrue("a varredura não lê linhas de comando (onde o Android esconde os processos alheios, vale a do próprio sleep): $seen", Regex("vistos=[1-9]").containsMatchIn(seen))
        a.js("await window.p.kill(); return 1;")
    }

    @Test
    fun appsThatDeclareLinuxKeepTheLinuxEngineByDefault() {
        val r = quil.open(quil.install("PyLinux", listOf("linux"))).obj(
            "const e = await Quil.python.engines(); " +
                "const nativo = await Quil.python.run('print(2 ** 10)', { engine: 'native' }); " +
                "let pip = ''; try { await Quil.python.install('requests', { engine: 'native' }); } catch (err) { pip = err.code; } " +
                "return { padrao: e.defaultEngine, nativo: nativo.stdout.trim(), motor: nativo.engine, pip };",
            60_000,
        )
        assertEquals(JSONObject().put("padrao", "linux").put("nativo", "1024").put("motor", "native").put("pip", "unsupported").toString(), r.toString())
    }
}
