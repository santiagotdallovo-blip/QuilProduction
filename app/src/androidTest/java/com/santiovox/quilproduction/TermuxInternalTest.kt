package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.ProcessRegistry
import com.santiovox.quilproduction.runtime.TermuxInternal
import com.santiovox.quilproduction.runtime.wipe
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * O Linux do Quil sem o app Termux e sem baixar nada: a base instalada por app, proot, bash e os programas de início, os
 * comandos e caminhos do Termux, um pacote do repositório que vem no Quil, fluxo, terminal real, serviços, arquivos,
 * isolamento entre apps, rede cortada pelo sistema, revogação e remoção sem seguir links.
 */
@RunWith(AndroidJUnit4::class)
class TermuxInternalTest {
    private val quil = QuilHarness()

    @org.junit.Before
    fun setUp() = quil.trusted(true) // V5: o Linux nativo exige o modo de código confiável

    @After
    fun tearDown() = quil.cleanUp()

    private fun lines(r: org.json.JSONObject, key: String = "stdout") = r.getString(key).trim().lines()

    /** Primeiro uso: a confirmação do risco aparece uma vez; depois o bootstrap é instalado. */
    private fun firstRun(s: QuilHarness.Session, key: String, body: String): org.json.JSONObject {
        s.start(key, body)
        val text = s.answerConfirm(true, 60_000)
        // a confirmação só promete a barreira onde o kernel a tem; nos outros aparelhos avisa que ela não existe
        if (com.santiovox.quilproduction.runtime.NativeSpawn.walled) assertTrue(text, "bloqueados pelo próprio sistema" in text && "não é uma proteção" !in text)
        else assertTrue(text, "identidade do próprio Quil" in text && "não é uma proteção de segurança" in text)
        return org.json.JSONObject((s.result(key, 15 * 60_000) as org.json.JSONObject).toString())
    }

    @Test
    fun runsTermuxProgramsWithoutTheTermuxApp() {
        assumeTrue("Termux interno não veio para esta arquitetura", TermuxInternal.available(quil.context))
        val app = quil.install("Termux interno", listOf("termux"))
        val s = quil.open(app)
        val t0 = System.currentTimeMillis()
        val r = firstRun(
            s, "primeiro",
            "const st = await Quil.termux.status(); const info = await Quil.linux.status(); " +
                "const r = await Quil.termux.run('bash', ['-c', 'echo \$PREFIX; echo \$HOME; uname -m; echo \$QUIL_TERMUX; " +
                "command -v apt dpkg pkg; ls /data/data/com.santiovox.quilproduction 2>&1 | head -n 1; ls /data/user/0 2>&1 | head -n 1; " +
                "echo ola > ~/a.txt; cat /data/data/com.termux/files/home/a.txt']); " +
                "return { st, backend: info.backend, r };",
        )
        Log.i("TermuxInternalTest", "primeira execução (instalação incluída): ${System.currentTimeMillis() - t0} ms")
        assertFalse(r.getJSONObject("st").getBoolean("installed"))
        assertEquals("internal", r.getJSONObject("st").getString("fallback"))
        assertEquals("termux-internal", r.getString("backend"))
        val run = r.getJSONObject("r")
        assertTrue(run.toString(), run.getBoolean("ok"))
        assertEquals("internal", run.getString("backend"))
        val out = lines(run)
        assertEquals(run.toString(), "/usr", out[0])
        assertEquals("/root", out[1])
        assertTrue(out[2], out[2] in setOf("x86_64", "aarch64", "i686", "armv7l", "armv8l"))
        assertEquals("internal", out[3])
        assertEquals("/usr/bin/apt", out[4])
        assertEquals("/opt/quil/bin/dpkg", out[5])
        assertEquals("/usr/bin/pkg", out[6])
        assertTrue("o Quil apareceu para o programa: ${out[7]}", "No such file" in out[7])
        assertTrue("/data/user/0 apareceu: ${out[8]}", "No such file" in out[8])
        assertEquals("ola", out.last())

        // a confirmação ficou registrada: a segunda chamada não pergunta
        val again = s.obj(
            "const a = await Quil.linux.exec('echo \"\$1-\$2\"', { args: ['x', 'y'] }); " +
                "await Quil.linux.writeFile('dados/bin.dat', new Uint8Array([0, 1, 2, 255, 10, 13])); " +
                "const b = await Quil.linux.readFile('dados/bin.dat'); " +
                "const grande = 'z'.repeat(200000); const g = await Quil.termux.run('wc', ['-c'], { stdin: grande }); " +
                "const st = await Quil.termux.internal.status(); " +
                "return { a: a.stdout.trim(), b: Array.from(b).join(','), g: g.stdout.trim(), consent: st.consent, installed: st.installed };",
            120_000,
        )
        assertEquals("x-y", again.getString("a"))
        assertEquals("0,1,2,255,10,13", again.getString("b"))
        assertEquals("200000", again.getString("g"))
        assertTrue(again.getBoolean("consent"))
        assertTrue(again.getBoolean("installed"))

        // Regressão (4.5.1): programa fora de bin/ acha as bibliotecas (o git-remote-https não achava), $PREFIX,
        // /bin e /tmp são os mesmos lugares de sempre, e nenhuma variável do proot chega ao programa.
        val paths = s.obj(
            "const r = await Quil.linux.exec('cp \$PREFIX/bin/bash ~/bash-fora && ~/bash-fora -c \"echo fora-de-bin\"; rm -f ~/bash-fora; " +
                "/usr/bin/env bash -c \"echo atalho-usr\"; /bin/sh -c \"echo atalho-bin\"; echo t > /tmp/q.txt; cat \$PREFIX/tmp/q.txt; " +
                "env | grep -c -E \"^(LD_LIBRARY_PATH|PROOT_)\" || true'); return r;",
            120_000,
        )
        assertTrue(paths.toString(), paths.getBoolean("ok"))
        assertEquals(paths.toString(), listOf("fora-de-bin", "atalho-usr", "atalho-bin", "t", "0"), lines(paths))

        // um pacote do repositório que vem no Quil, instalado sem internet pelos nomes que os apps do Termux usam, e o banco consultado pelo dpkg
        val pkg = s.obj(
            "const r = await Quil.linux.exec('pkg install -y tree >/dev/null; tree --version | head -c 4; echo; dpkg -s tree | grep Status; " +
                "\$PREFIX/bin/bash -c \"echo prefixo\"; /data/data/com.termux/files/usr/bin/env echo caminho-antigo; " +
                "apt-get install -y x11-repo termux-api 2>/dev/null; echo \$?', { timeout: 180000 }); return r;",
            240_000,
        )
        assertTrue(pkg.toString(), pkg.getBoolean("ok"))
        assertEquals(pkg.toString(), listOf("tree", "Status: install ok installed", "prefixo", "caminho-antigo", "0"), lines(pkg))

        // fluxo com entrada e terminal real
        val stream = s.obj(
            "const p = await Quil.linux.spawn('cat', [], {}); let out = ''; p.on('stdout', d => out += new TextDecoder().decode(d)); " +
                "await p.write('linha1\\n'); await p.end(); const fim = await p.done; " +
                "const t = await Quil.terminal.open({ cols: 100, rows: 30 }); let tela = ''; t.on('data', d => tela += new TextDecoder().decode(d)); " +
                "await t.write('tty; stty size; echo \$((6*7))\\n'); for (let i = 0; i < 100 && tela.indexOf('42') < 0; i++) await new Promise(r => setTimeout(r, 100)); " +
                "await t.resize(120, 40); await t.write('stty size\\n'); for (let i = 0; i < 100 && tela.indexOf('40 120') < 0; i++) await new Promise(r => setTimeout(r, 100)); " +
                "await t.write('exit\\n'); await new Promise(r => t.on('exit', r)); " +
                "return { out, code: fim.exitCode, tela };",
            120_000,
        )
        assertEquals("linha1\n", stream.getString("out"))
        assertEquals(0, stream.getInt("code"))
        val tela = stream.getString("tela")
        assertTrue(tela, "/dev/pts/" in tela && "30 100" in tela && "42" in tela && "40 120" in tela)

        // sem network.internet: o sistema recusa o socket e não há DNS
        val net = s.obj(
            "const r = await Quil.linux.exec('(exec 3<>/dev/tcp/1.1.1.1/80) 2>&1 && echo conectou || echo bloqueado; " +
                "curl -sS -m 10 https://example.com 2>&1 | head -n 1'); return { o: r.stdout, net: r.network };",
            60_000,
        )
        assertFalse(net.getBoolean("net"))
        val o = net.getString("o")
        assertTrue(o, "Permission denied" in o && "bloqueado" in o && "conectou" !in o)
        Log.i("TermuxInternalTest", "rede cortada: $o")

        // tentativas de sair da raiz falsa: medidas e registradas (o proot não é fronteira de segurança)
        val escape = s.obj(
            "const r = await Quil.linux.exec('ls /proc/self/root/data/user/0 2>&1 | head -n 3; ls /proc/1/root 2>&1 | head -n 2; " +
                "ls /dev/binder 2>&1; ls /dev/socket 2>&1 | head -n 3'); return { o: r.stdout };",
        )
        Log.i("TermuxInternalTest", "fuga medida: ${escape.getString("o")}")
        assertTrue(escape.toString(), "/dev/binder" in escape.getString("o") && "No such file" in escape.getString("o"))
    }

    @Test
    fun appsDoNotShareTheTermuxTreeAndRemovalNeverFollowsLinks() {
        assumeTrue(TermuxInternal.available(quil.context))
        // isca fora da árvore do Termux: um app não pode fazer o Quil apagá-la ao ser removido
        val canary = File(quil.context.filesDir, "isca-termux/segredo.txt").apply { parentFile!!.mkdirs(); writeText("nao-apagar") }
        val a = quil.install("Termux A", listOf("termux"))
        val b = quil.install("Termux B", listOf("termux"))
        val sa = quil.open(a)
        firstRun(
            sa, "a",
            "await Quil.termux.run('bash', ['-c', 'echo de-A > ~/segredo-a.txt; ln -s ${canary.parentFile!!.absolutePath} ~/link-dir; " +
                "ln -s ${canary.absolutePath} ~/link-arq']); return { ok: true };",
        )
        sa.close()
        val sb = quil.open(b)
        val rb = firstRun(
            sb, "b",
            "const r = await Quil.termux.run('bash', ['-c', 'cat ~/segredo-a.txt 2>&1; ls /data/data/com.termux/files/home/']); return r;",
        )
        assertTrue(rb.toString(), "No such file" in rb.getString("stdout") && "segredo-a" !in rb.getString("stdout").substringAfter("\n"))

        // serviço e revogação: termux negada encerra os programas do app e esquece a confirmação
        val svc = sb.obj(
            "await Quil.linux.services.start('dorme', 'echo comecou; sleep 1000'); const st = await Quil.linux.services.status('dorme'); " +
                "const lista = await Quil.linux.services.list(); await new Promise(r => setTimeout(r, 500)); " +
                "const log = await Quil.linux.services.logs('dorme', 5); return { running: st.running, n: lista.length, log };",
            60_000,
        )
        assertTrue(svc.toString(), svc.getBoolean("running"))
        assertEquals(1, svc.getInt("n"))
        assertEquals("comecou", svc.getString("log").trim())
        assertTrue(ProcessRegistry.list(b.id).isNotEmpty())
        // Processos e Execução: consumo do grupo (proot + bash + sleep) lido de /proc
        val entry = ProcessRegistry.list(b.id).first { it.service == "dorme" }
        val usage = ProcessRegistry.groupUsage(entry.pid)
        assertTrue("sem consumo do grupo ${entry.pid}", usage != null && usage.processes >= 2 && usage.rssBytes > 0)
        quil.set(b, QuilPermission.TERMUX, PermState.DENY)
        quil.waitFor(15_000, "processos de B encerrados") { ProcessRegistry.list(b.id).isEmpty() }
        assertFalse(TermuxInternal.hasConsent(quil.context, b.id))
        sb.close()

        // remover A apaga a árvore dele sem tocar no destino dos links
        val tree = TermuxInternal.paths(quil.context, a.id).base
        assertTrue(tree.isDirectory)
        AppCleanup.onRemove(quil.context, a.id)
        quil.waitFor(60_000, "árvore de A fora do lugar") { !tree.exists() }
        val trash = File(quil.context.filesDir, "termux/lixo")
        quil.waitFor(60_000, "lixeira esvaziada") { trash.listFiles().isNullOrEmpty() }
        assertEquals("nao-apagar", canary.readText())
        canary.parentFile!!.wipe()
    }
}
