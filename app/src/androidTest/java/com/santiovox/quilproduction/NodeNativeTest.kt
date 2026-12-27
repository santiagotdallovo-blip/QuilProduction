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

/** Node.js 26 nativo (Quil.node com engine native): processo isolado, módulos, TypeScript, ponte de arquivos e rede. */
@RunWith(AndroidJUnit4::class)
class NodeNativeTest {
    private val quil = QuilHarness()

    private fun q(code: String) = JSONObject.quote(code)

    /** x86_64 com páginas de 16 KB: o Node da Alpine não abre ali. O app recebe o motivo de verdade, e as provas dele não têm o que medir. */
    @org.junit.Before
    fun needsNode() {
        val why = com.santiovox.quilproduction.runtime.NativeRuntimeModule.NODE.missing(quil.context) ?: return
        val r = quil.open(quil.install("NodeAusente")).obj("const i = (await Quil.node.engines()); let erro = ''; try { await Quil.node.run('1'); } catch (e) { erro = e.code + ' ' + e.message; } return { info: JSON.stringify(i), erro };")
        assertTrue("$why x $r", why in r.getString("erro") && r.getString("erro").startsWith("unsupported") && why in r.getString("info"))
        org.junit.Assume.assumeTrue("NÃO EXECUTADO: $why", false)
    }

    @After
    fun tearDown() {
        quil.cleanUp()
        IsolatedBinding.forceSlotsForTesting = false
    }

    @Test
    fun runsCommonJsModulesTypeScriptStdinAndErrors() {
        val s = quil.open(quil.install("NodeBasico"))
        val cjs = """
            const crypto = require('crypto'), zlib = require('zlib'), os = require('os');
            const dados = require('fs').readFileSync(0, 'utf8').trim();
            const z = zlib.gunzipSync(zlib.gzipSync(Buffer.alloc(100000, 7))).length;
            console.log(process.version, crypto.createHash('sha256').update('quil').digest('hex').slice(0, 8), z,
              JSON.stringify(process.argv.slice(2)), dados, typeof os.cpus().length, new Intl.NumberFormat('pt-BR').format(1234.5));
        """.trimIndent()
        val esm = "import { createHash } from 'node:crypto';\nconst v = await Promise.resolve(41);\nconsole.log(v + 1, createHash('md5').update('a').digest('hex').length);"
        val ts = "interface P { n: number }\nconst dobro = (p: P): number => p.n * 2;\nconsole.log(dobro({ n: 21 }));"
        val r = s.obj(
            "const info = await Quil.node.engines(); " +
                "const ok = await Quil.node.run(${q(cjs)}, { args: ['a', 'b c'], stdin: 'linha de entrada\\n' }); " +
                "const mod = await Quil.node.run(${q(esm)}, { module: true }); " +
                "const tipo = await Quil.node.runTypeScript(${q(ts)}); " +
                "const erro = await Quil.node.run(${q("const x = 1;\nthrow new TypeError('ruim');")}); " +
                "const saida = await Quil.node.run(${q("console.log('antes'); process.exit(7);")}); " +
                "const sintaxe = await Quil.node.run('function ('); " +
                "const json = await Quil.node.call('console.log(JSON.stringify({ dobro: INPUT.n * 2 }))', { n: 21 }); " +
                "const versao = await Quil.node.version(); " +
                "return { info, ok, mod, tipo, erro, saida, sintaxe, json, versao };",
            120_000,
        )
        val info = r.getJSONObject("info")
        assertTrue(info.toString(), info.getBoolean("available") && info.getString("version") == "26.15.1")
        assertEquals("native", info.getString("defaultEngine"))
        val ok = r.getJSONObject("ok")
        assertEquals(ok.toString(), "v26.15.1 b7e81c21 100000 [\"a\",\"b c\"] linha de entrada number 1.234,5", ok.getString("stdout").trim())
        assertTrue(ok.getBoolean("ok") && ok.getString("engine") == "native")
        assertEquals(r.getJSONObject("mod").toString(), "42 32", r.getJSONObject("mod").getString("stdout").trim())
        assertEquals(r.getJSONObject("tipo").toString(), "42", r.getJSONObject("tipo").getString("stdout").trim())
        assertEquals("", r.getJSONObject("tipo").getString("stderr").trim())
        val erro = r.getJSONObject("erro")
        assertEquals(1, erro.getInt("exitCode"))
        assertTrue(erro.getString("stderr"), "/quil/main.js:2" in erro.getString("stderr") && "TypeError: ruim" in erro.getString("stderr"))
        val saida = r.getJSONObject("saida")
        assertEquals(7, saida.getInt("exitCode"))
        assertEquals("antes", saida.getString("stdout").trim())
        assertTrue(r.getJSONObject("sintaxe").getString("stderr").contains("SyntaxError"))
        assertEquals(42, r.getJSONObject("json").getInt("dobro"))
        assertEquals("v26.15.1", r.getString("versao"))
    }

    @Test
    fun filesGoThroughTheBridgeIntoTheAppsPrivateFolder() {
        val app = quil.install("NodeArquivos")
        val code = """
            const quil = require('quil');
            quil.writeText('dados/a.txt', 'olá'); quil.appendText('dados/a.txt', ' mundo');
            quil.writeBytes('dados/b.bin', Buffer.alloc(1048576, 9));
            console.log(quil.readText('dados/a.txt'), quil.readBytes('dados/b.bin').length, JSON.stringify(quil.list('dados').map(e => e.name).sort()), quil.exists('nada'));
            for (const p of ['../../fora', 'nao-existe.txt']) { try { quil.readText(p); } catch (e) { console.log(e.code); } }
        """.trimIndent()
        val r = quil.open(app).obj(
            "const n = await Quil.node.run(${q(code)}); const doJs = await Quil.fs.readText('dados/a.txt'); return { out: n.stdout.trim(), err: n.stderr, doJs };",
            120_000,
        )
        val lines = r.getString("out").lines()
        assertEquals(r.toString(), "olá mundo 1048576 [\"a.txt\",\"b.bin\"] false", lines[0])
        assertEquals("bad_path", lines[1])
        assertEquals("not_found", lines[2])
        assertEquals("olá mundo", r.getString("doJs"))
        assertTrue(File(quil.container.repository.dataDir(app.id), "dados/b.bin").length() == 1_048_576L)
    }

    /** O filho nasce dentro do mesmo isolamento: sem os dados do Quil e sem rede, com entrada, saída, código e sinal de verdade. */
    @Test
    fun childProcessesStartInsideTheSameIsolation() {
        val s = quil.open(quil.install("NodeFilhos"))
        val code = """
            const cp = require('child_process');
            const eco = cp.spawnSync('/system/bin/sh', ['-c', 'read x; echo "[${'$'}x]"; echo aviso >&2; exit 7'], { input: 'olá\n' });
            const quem = cp.execFileSync('/system/bin/id', ['-u']).toString().trim();
            const dados = cp.spawnSync('/system/bin/ls', ['/data/data/${quil.context.packageName}']).status;
            const falta = cp.spawnSync('/system/bin/nao-existe').error?.code;
            const p = cp.spawn('/system/bin/sleep', ['60']);
            p.on('exit', (c, sinal) => console.log(JSON.stringify({ saida: String(eco.stdout).trim(), aviso: String(eco.stderr).trim(), codigo: eco.status, quem: +quem, dados, falta, c, sinal })));
            setTimeout(() => p.kill(), 200);
        """.trimIndent()
        val r = s.obj("return await Quil.node.run(${q(code)});", 60_000); val o = JSONObject(r.getString("stdout").trim())
        assertEquals("[olá]", o.getString("saida")); assertEquals("aviso", o.getString("aviso")); assertEquals(7, o.getInt("codigo"))
        assertTrue("fora do isolamento: $o", o.getInt("quem") in 99000..99999); assertTrue("viu os dados do Quil: $o", o.getInt("dados") != 0)
        assertEquals("ENOENT", o.getString("falta")); assertEquals("SIGTERM", o.getString("sinal"))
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
            val code = """
                (async () => {
                  try { const r = await fetch('http://$host:${server.localPort}/x'); console.log('status', r.status, JSON.stringify(await r.json())); }
                  catch (e) { console.log('recusado', e.code); }
                  await new Promise((fim) => {
                    const s = require('net').connect({ host: '$host', port: ${server.localPort} });
                    s.on('connect', () => { console.log('socket direto: ABRIU'); s.destroy(); fim(); });
                    s.on('error', () => { console.log('socket direto: bloqueado'); fim(); });
                  });
                })();
            """.trimIndent()
            val run = "const r = await Quil.node.run(${q(code)}); return { out: r.stdout.trim(), err: r.stderr, code: r.exitCode };"
            val negado = quil.install("NodeSemRede", listOf("network.local"), granted = emptyList())
            quil.set(negado, QuilPermission.NETWORK_LOCAL, PermState.DENY)
            val semRede = quil.open(negado).obj(run, 60_000)
            assertEquals(semRede.toString(), "recusado permission_denied\nsocket direto: bloqueado", semRede.getString("out"))
            val comRede = quil.open(quil.install("NodeComRede", listOf("network.local"))).obj(run, 60_000)
            assertEquals(comRede.toString(), "status 200 {\"ok\":true}\nsocket direto: bloqueado", comRede.getString("out"))
        } finally {
            server.close()
        }
    }

    @Test
    fun theProcessIsIsolatedFromTheQuilAndOtherApps() {
        val dataDir = quil.context.applicationInfo.dataDir
        val code = """
            const fs = require('fs');
            console.log(process.getuid() >= 90000);
            for (const p of ['$dataDir', '$dataDir/databases', '/sdcard', '/data/local/tmp']) { try { fs.readdirSync(p); console.log('LEU', p); } catch (e) { console.log('negado'); } }
            for (const p of ['/x.txt', '/data/local/tmp/x.txt']) { try { fs.writeFileSync(p, 'x'); console.log('GRAVOU', p); } catch (e) { console.log('negado'); } }
        """.trimIndent()
        val r = quil.open(quil.install("NodeIsolado")).obj("return { out: (await Quil.node.run(${q(code)})).stdout.trim() };", 60_000)
        assertEquals(r.toString(), listOf("true", "negado", "negado", "negado", "negado", "negado", "negado").joinToString("\n"), r.getString("out"))
    }

    @Test
    fun timeoutStreamingAndKill() {
        val eco = "process.stdin.setEncoding('utf8'); let b = ''; process.stdin.on('data', d => { b += d; let i; while ((i = b.indexOf('\\n')) >= 0) { console.log(b.slice(0, i).toUpperCase()); b = b.slice(i + 1); } }); process.stdin.on('end', () => console.log('fim'));"
        val r = quil.open(quil.install("NodeFluxo")).obj(
            "const t = await Quil.node.run('for (;;) {}', { timeout: 2000 }); " +
                "const p = await Quil.node.spawn(${q(eco)}); let out = ''; p.on('stdout', d => out += d); " +
                "await p.write('abc\\n'); await p.write('quil\\n'); await p.end(); const fim = await p.done; " +
                "const longo = await Quil.node.spawn(\"console.log('rodando'); setTimeout(() => {}, 60000);\"); " +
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
        val a = quil.open(quil.install("NodeTextoA"))
        a.js("window.p = await Quil.node.spawn(${q("const SEGREDO = 'NODE_SEGREDO_' + '7788'; console.log('pronto'); setTimeout(() => {}, 30000);")}); " +
            "await new Promise(r => window.p.on('stdout', r)); return 1;", 60_000)
        val seen = quil.open(quil.install("NodeTextoB", listOf("shell.sandbox"))).obj(
            "return await Quil.shell.exec('m=NODE_SEGREDO_; m=\${m}7788; sleep 31 >/dev/null 2>&1 & p=\$!; s=\"sleep \"; s=\${s}3; n=0; for d in /proc/[0-9]*; do c=\$(cat \$d/cmdline 2>/dev/null | tr \"\\\\0\" \" \"); " +
                "case \"\$c\" in *\"\$m\"*) echo VAZOU;; *libquilnodeboot*|*\"\$s\"*) n=\$((n+1));; esac; done; echo vistos=\$n; kill \$p')",
            60_000,
        ).getString("stdout")
        assertFalse("o texto do código vazou: $seen", "VAZOU" in seen)
        assertTrue("a varredura não lê linhas de comando (onde o Android esconde os processos alheios, vale a do próprio sleep): $seen", Regex("vistos=[1-9]").containsMatchIn(seen))
        a.js("await window.p.kill(); return 1;")
    }

    @Test
    fun appsThatDeclareLinuxKeepTheLinuxEngineByDefault() {
        val r = quil.open(quil.install("NodeLinux", listOf("linux"))).obj(
            "const e = await Quil.node.engines(); " +
                "const nativo = await Quil.node.run('console.log(2 ** 10)', { engine: 'native' }); " +
                "let npm = ''; try { await Quil.node.install('left-pad', { engine: 'native' }); } catch (err) { npm = err.code; } " +
                "return { padrao: e.defaultEngine, nativo: nativo.stdout.trim(), motor: nativo.engine, npm };",
            60_000,
        )
        assertEquals(JSONObject().put("padrao", "linux").put("nativo", "1024").put("motor", "native").put("npm", "unsupported").toString(), r.toString())
    }
}
