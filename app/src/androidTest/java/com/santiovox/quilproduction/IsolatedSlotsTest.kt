package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.IsolatedBinding
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Processos isolados do shell: o caminho do Android 8 e 9 (vagas numeradas), forçado num Android novo, e o que o
 * comando de um app consegue ler do comando de outro, nos dois caminhos.
 * (Não substitui um teste num Android 8 de verdade.)
 */
@RunWith(AndroidJUnit4::class)
class IsolatedSlotsTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() {
        quil.cleanUp()
        IsolatedBinding.forceSlotsForTesting = false
    }

    /** Cada comando ganha um processo isolado próprio; sem vaga o Quil recusa; a vaga volta num processo novo. */
    @Test
    fun concurrentSessionsNeverShareAProcessAndSlotsAreReused() {
        IsolatedBinding.forceSlotsForTesting = true
        val a = quil.install("VagasA", listOf("shell.sandbox"))
        val b = quil.install("VagasB", listOf("shell.sandbox"))
        val first = quil.open(a)
        // três comandos de A ocupam três vagas; cada um informa o UID do seu processo isolado
        val uidsA = first.obj(
            "window.procs = []; const ids = []; for (let i = 0; i < 3; i++) { " +
                "const p = await Quil.shell.spawn('id -u; sleep 30'); window.procs.push(p); " +
                "ids.push(await new Promise(r => p.on('stdout', d => r(d.trim())))); } return { ids: ids.join(',') };",
            60_000,
        ).getString("ids").split(",")
        assertEquals(3, uidsA.toSet().size)

        val second = quil.open(b)
        val fourth = second.obj(
            "window.p = await Quil.shell.spawn('id -u; sleep 30'); " +
                "const uid = await new Promise(r => window.p.on('stdout', d => r(d.trim()))); " +
                "let fifth = 'ok'; try { await Quil.shell.exec('true'); } catch (e) { fifth = e.code; } " +
                "return { uid, fifth };",
            60_000,
        )
        val uidB = fourth.getString("uid")
        assertTrue("UIDs repetidos: $uidsA e $uidB", uidB !in uidsA)
        assertEquals("busy", fourth.getString("fifth"))

        // libera uma vaga: o processo morre e a vaga volta, num processo NOVO
        first.js("await window.procs[0].kill(); return 1;")
        var fresh = ""
        val end = SystemClock.elapsedRealtime() + 20_000
        while (fresh.isEmpty() && SystemClock.elapsedRealtime() < end) {
            fresh = second.js("try { return (await Quil.shell.exec('id -u')).stdout.trim(); } catch (e) { return ''; }") as String
            if (fresh.isEmpty()) SystemClock.sleep(500)
        }
        assertTrue("a vaga não voltou", fresh.isNotEmpty())
        assertTrue("processo reaproveitado: $fresh", fresh !in uidsA && fresh != uidB)
    }

    /** O processo pode morrer antes de unbindService voltar: a vaga tem de voltar na hora, e não depois do prazo de quem nunca conectou. */
    @Test
    fun aProcessThatDiesWhileLeavingFreesItsSlotAtOnce() {
        IsolatedBinding.forceSlotsForTesting = true
        var death: android.os.IBinder.DeathRecipient? = null; var alive = true
        val binder = object : android.os.Binder() {
            override fun linkToDeath(recipient: android.os.IBinder.DeathRecipient, flags: Int) { death = recipient }
            override fun isBinderAlive() = alive
        }
        val fake = object : android.content.ContextWrapper(quil.context) {
            override fun bindService(service: android.content.Intent, conn: android.content.ServiceConnection, flags: Int): Boolean { alive = true; conn.onServiceConnected(service.component, binder); return true }
            override fun unbindService(conn: android.content.ServiceConnection) { alive = false; death!!.binderDied() }
        }
        val quiet = object : android.content.ServiceConnection {
            override fun onServiceConnected(name: android.content.ComponentName?, service: android.os.IBinder?) = Unit
            override fun onServiceDisconnected(name: android.content.ComponentName?) = Unit
        }
        class Nobody : android.app.Service() { override fun onBind(intent: android.content.Intent?) = null }
        quil.instrumentation.runOnMainSync { repeat(5) { n ->
            val got = runCatching { IsolatedBinding.bind(fake, listOf(Nobody::class.java), "corrida$n", quiet)!! }
            assertTrue("a vaga $n não voltou: ${got.exceptionOrNull()}", got.isSuccess); got.getOrThrow().unbind()
        } }
    }

    /** Quem pede com as vagas ocupadas por quem está saindo espera fora da tela; e quem desiste no meio não deixa nada aberto. */
    @Test
    fun openingWaitsForTheSlotAndGivingUpClosesTheSession(): Unit = kotlinx.coroutines.runBlocking {
        var tries = 0; val made = object : java.io.Closeable { var closed = false; override fun close() { closed = true } }
        assertEquals(made, IsolatedBinding.open { if (++tries < 4) throw com.santiovox.quilproduction.runtime.BridgeException("busy", "ainda") else made }); assertEquals(4, tries)
        val other = runCatching { IsolatedBinding.open<java.io.Closeable> { tries++; throw com.santiovox.quilproduction.runtime.BridgeException("unavailable", "não") } }
        assertTrue(other.isFailure); assertEquals("outro erro não é repetido", 5, tries)
        lateinit var job: kotlinx.coroutines.Job
        job = launch(kotlinx.coroutines.Dispatchers.Default) { IsolatedBinding.open { job.cancel(); made } }; job.join()
        quil.waitFor(3_000, "a sessão de quem desistiu fecha") { made.closed }
    }

    /** Comandos e programas curtos em sequência: a vaga do que acabou de sair volta a tempo, e nenhum é recusado por «ocupado». */
    @Test
    fun shortRunsInARowAreNeverRefused() {
        val s = quil.open(quil.install("Seguidos", listOf("shell.sandbox")))
        for (slots in listOf(false, true)) {
            IsolatedBinding.forceSlotsForTesting = slots
            val r = s.obj(
                "const bad = []; let ok = 0; const t = performance.now(); " +
                    "for (let i = 0; i < 12; i++) try { const x = await Quil.shell.exec('echo ' + i); if (x.stdout.trim() === String(i)) ok++; else bad.push(x.stdout); } catch (e) { bad.push('shell ' + e.code + ' ' + e.message); } " +
                    "for (let i = 0; i < 12; i++) try { if ((await Quil.wasm.script('return ' + i, null)).result === i) ok++; else bad.push('wasm ' + i); } catch (e) { bad.push('wasm ' + e.code + ' ' + e.message); } " +
                    "return { ok, bad: bad.join('; '), ms: Math.round(performance.now() - t) };",
                120_000,
            )
            android.util.Log.i("QuilTeste", "[vagas] numeradas=$slots: $r")
            assertEquals("vagas numeradas=$slots: ${r.getString("bad")}", 24, r.getInt("ok"))
        }
    }

    /** Os comandos do Android no shell, no Node e no Python isolados. O Android 14 nega o shell e o toybox dele a esses processos; ali valem os do Quil. */
    @Test
    fun theCommandsOfAndroidWorkIsolatedInTheShellInNodeAndInPython() {
        val s = quil.open(quil.install("Comandos", listOf("shell.sandbox")))
        val want = "3,1|n=1 n=2|A B|edeaaff3f177|7|2|x|124|127"
        val script = "a=\$(printf '1\\n3\\n3\\n' | sort -ru | paste -sd, -); b=\$(printf '1\\n2\\n' | xargs -n1 sh -c 'echo n=\$0' | tr '\\n' ' ' | sed 's/ \$//'); " +
            "c=\$(echo a b | tr a-z A-Z); d=\$(echo abc | sha256sum | cut -c1-12); e=\$(awk 'BEGIN{print 7}'); f=\$(printf 'x\\ny\\nx\\n' | grep -c x); g=\$(env -i V=x sh -c 'echo \$V'); " +
            "timeout 1 sleep 9; h=\$?; nao-existe-mesmo 2>/dev/null; echo \"\$a|\$b|\$c|\$d|\$e|\$f|\$g|\$h|\$?\"; id -u; ls /data/data/${quil.context.packageName} >/dev/null 2>&1; echo \$?"
        fun lit(x: String) = org.json.JSONObject.quote(x).replace("\\/", "/")
        val node = "const cp = require('child_process'); process.stdout.write(cp.execFileSync('sh', ['-c', ${lit(script)}]).toString()); " +
            "console.log(cp.execFileSync('ls', ['-d', '/system']).toString().trim() + ' ' + cp.execSync('echo a | tr a b').toString().trim() + ' ' + (cp.spawnSync('nao-existe-mesmo').error || {}).code);"
        val python = "import subprocess as s\nprint(s.run(['sh', '-c', ${lit(script)}], capture_output=True, text=True).stdout, end='')\n" +
            "try:\n    s.run(['nao-existe-mesmo']); falta = 'abriu'\nexcept FileNotFoundError:\n    falta = 'ENOENT'\n" +
            "print(s.check_output(['ls', '-d', '/system'], text=True).strip(), s.check_output('echo a | tr a b', shell=True, text=True).strip(), falta)"
        val r = s.obj(
            "const out = {}; out.shell = (await Quil.shell.exec(${lit(script)}, { timeout: 30000 })).stdout; out.node = (await Quil.node.run(${lit(node)})); out.python = (await Quil.python.run(${lit(python)}));" +
                "return { shell: out.shell, node: out.node.stdout, python: out.python.stdout, err: out.node.stderr + out.python.stderr };",
            120_000,
        )
        android.util.Log.i("QuilTeste", "[comandos isolados] sistema nega=${com.santiovox.quilproduction.runtime.OwnShell.denied()} (no app) $r")
        for (who in listOf("shell", "node", "python")) {
            val l = r.getString(who).trim().lines()
            assertEquals("$who: $r", want, l[0]); assertTrue("$who, isolado: $r", l[1].toInt() in 99000..99999); assertTrue("$who não vê os dados do Quil: $r", l[2] != "0")
            if (who != "shell") assertEquals("$who: $r", "/system b ENOENT", l[3])
        }
    }

    @Test
    fun anotherAppCannotReadTheCommandText() = commandTextStaysPrivate(slots = false)

    @Test
    fun anotherAppCannotReadTheCommandTextOnAndroid8Path() = commandTextStaysPrivate(slots = true)

    private fun commandTextStaysPrivate(slots: Boolean) {
        IsolatedBinding.forceSlotsForTesting = slots
        val a = quil.install("TextoA", listOf("shell.sandbox"))
        val b = quil.install("TextoB", listOf("shell.sandbox"))
        // o segredo está no texto do comando de A (só em comandos internos do shell)
        val first = quil.open(a)
        first.js(
            "window.p = await Quil.shell.spawn(': SEGREDO_DE_A_7788; echo pronto; sleep 30; : fim');" +
                "await new Promise(r => window.p.on('stdout', r)); return 1;",
        )
        // B procura o segredo na linha de comando e no ambiente de todo processo que enxergar (sem achar a si mesmo)
        val seen = quil.open(b).obj(
            // as duas marcas são montadas em pedaços para o texto deste comando não casar com ele mesmo
            "return await Quil.shell.exec('m=SEGREDO_DE_; m=\${m}A_; sleep 31 >/dev/null 2>&1 & p=\$!; s=\"sleep \"; s=\${s}3; n=0; for d in /proc/[0-9]*; do " +
                "c=\$(cat \$d/cmdline \$d/environ 2>/dev/null | tr \"\\\\0\" \" \"); " +
                "case \"\$c\" in *\"\$m\"*) echo VAZOU \$d;; *\"\$s\"*) n=\$((n+1));; esac; done; echo vistos=\$n; kill \$p')",
        ).getString("stdout")
        assertTrue("B leu o texto do comando de A: $seen", "VAZOU" !in seen)
        // a varredura enxerga linhas de comando (a do próprio «sleep»; a de A também, onde o Android não esconde os processos alheios): senão o teste não provaria nada
        assertTrue("a varredura não viu nada: $seen", Regex("vistos=([1-9]\\d*)").containsMatchIn(seen))

        // o shell continua se comportando como antes
        val shell = first.obj(
            "const ex = await Quil.shell.exec('echo antes; exit 3'); " +
                "const entrada = await Quil.shell.exec('read x; echo \"li \$x\"; echo \$((6*7))', { stdin: 'abc\\n' }); " +
                "const variavel = await Quil.shell.exec('env | grep -c QUIL_CMD; echo \"[\$QUIL_CMD]\"'); " +
                "const erro = await Quil.shell.exec('echo ('); " +
                "const parada = await Quil.shell.exec('set -e; false; echo nao'); " +
                "const traco = await Quil.shell.exec('-x 2>/dev/null; echo depois'); " +
                "return { code: ex.exitCode, antes: ex.stdout.trim(), entrada: entrada.stdout.trim(), variavel: variavel.stdout.trim(), " +
                "erro: erro.exitCode, mensagem: erro.stderr.length, parada: parada.exitCode + ':' + parada.stdout, traco: traco.stdout.trim() };",
        )
        assertEquals(3, shell.getInt("code"))
        assertEquals("antes", shell.getString("antes"))
        assertEquals("li abc\n42", shell.getString("entrada"))
        assertEquals("0\n[]", shell.getString("variavel"))
        assertTrue(shell.toString(), shell.getInt("erro") != 0 && shell.getInt("mensagem") > 0)
        assertEquals("1:", shell.getString("parada"))
        assertEquals("depois", shell.getString("traco"))
    }
}
