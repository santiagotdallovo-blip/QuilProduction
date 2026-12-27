package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.TermuxInternal
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * V5 §07 — Quil.languages no Linux NATIVO (Termux interno): lua, perl, ruby, php, TypeScript, bash, C/C++, Go e Java com o
 * mesmo contrato (entrada, saída, stderr, código de saída, fluxo, cancelamento, tempo limite, limites, processos filhos,
 * pasta de trabalho). Programas e pacotes são de verdade: precisa de internet na primeira instalação de cada linguagem.
 */
@RunWith(AndroidJUnit4::class)
class LanguagesTest {
    private val quil = QuilHarness()

    @Before
    fun setUp() {
        quil.trusted(true)
        // restos da remoção do teste anterior ocupam o disco do emulador: espera a lixeira esvaziar
        val trash = File(quil.context.filesDir, "termux/lixo")
        val end = System.currentTimeMillis() + 90_000
        while ((trash.listFiles()?.size ?: 0) > 0 && System.currentTimeMillis() < end) Thread.sleep(1000)
    }

    @After
    fun tearDown() = quil.cleanUp()

    private fun lit(s: String) = JSONObject.quote(s)

    private fun js(s: QuilHarness.Session, tag: String, body: String, timeoutMs: Long = 25 * 60_000L): JSONObject =
        s.jsConfirming(tag, PRELUDE + body, timeoutMs)

    /** "¤" vira "$" (o Kotlin não deixa escrever "$" à vontade em texto cru). */
    private fun prog(s: String) = s.trimIndent().replace('¤', '$')

    // programas de teste: leem a entrada, mostram os argumentos, escrevem no stderr e saem com 3
    private val lua = prog("""
        local data = io.read("a")
        io.stdout:write("args=" .. table.concat(arg, ",") .. ";stdin=" .. data:upper() .. "\n")
        io.stderr:write("erro-lua\n")
        os.exit(3)
    """)
    private val perl = prog("""
        local ¤/; my ¤d = <STDIN>;
        print "args=" . join(",", @ARGV) . ";stdin=" . uc(¤d) . "\n";
        print STDERR "erro-perl\n";
        exit 3;
    """)
    private val ruby = prog("""
        d = ¤stdin.read
        puts "args=#{ARGV.join(',')};stdin=#{d.upcase}"
        ¤stderr.puts "erro-ruby"
        exit 3
    """)
    private val php = prog("""
        <?php
        ¤d = stream_get_contents(STDIN);
        echo "args=" . implode(",", array_slice(¤argv, 1)) . ";stdin=" . strtoupper(¤d) . "\n";
        fwrite(STDERR, "erro-php\n");
        exit(3);
    """)

    @Test
    fun luaPerlRubyAndPhpShareOneRunContract() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Linguagens", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val programs = JSONObject().put("lua", lua).put("perl", perl).put("ruby", ruby).put("php", php)
        val r = js(
            s, "contrato",
            "const progs = " + programs + "; const out = {};" +
                "const before = await Quil.languages.list();" +
                "out.before = Object.fromEntries(before.filter((l) => ['lua','perl','ruby','php','bash'].includes(l.id)).map((l) => [l.id, { supported: l.supported, installed: l.installed }]));" +
                "for (const id of ['lua', 'perl', 'ruby', 'php']) {" +
                "  const t = Date.now();" +
                "  const x = await Quil.languages.run(id, progs[id], { args: ['um', 'dois tres'], stdin: 'hello', timeout: 600000 });" +
                "  out[id] = { ok: x.ok, exitCode: x.exitCode, stdout: x.stdout, stderr: x.stderr.trim(), timedOut: x.timedOut, engine: x.engine, command: x.command, version: x.version, language: x.language, ms: Date.now() - t };" +
                "  const again = Date.now();" +
                "  const y = await Quil.languages.run(id, progs[id], { args: ['a'], stdin: 'x' });" +
                "  out[id].secondRunMs = Date.now() - again; out[id].secondStdout = y.stdout;" +
                "}" +
                // erro de sintaxe: mesmo formato (stderr + código diferente de zero), sem exceção
                "const bad = await Quil.languages.run('lua', 'x = = 1');" +
                "out.syntax = { ok: bad.ok, exitCode: bad.exitCode, stderr: bad.stderr.slice(0, 200), timedOut: bad.timedOut };" +
                "const bash = await Quil.languages.run('bash', 'echo oi-\$1; echo err >&2; exit 4', { args: ['x'] });" +
                "out.bash = { ok: bash.ok, exitCode: bash.exitCode, stdout: bash.stdout.trim(), stderr: bash.stderr.trim() };" +
                "out.after = (await Quil.languages.list()).filter((l) => ['lua','perl','ruby','php'].includes(l.id)).map((l) => l.id + ':' + l.installed + ':' + l.verified);" +
                "out.pkgBytes = (await Quil.termux.internal.usage()).usrBytes;" +
                "return out;",
        )
        val before = r.getJSONObject("before")
        for (id in listOf("lua", "perl", "ruby", "php")) {
            assertTrue("$id tem receita para o Linux nativo", before.getJSONObject(id).getBoolean("supported"))
            assertFalse("$id ainda não estava instalada: $before", before.getJSONObject(id).getBoolean("installed"))
            val x = r.getJSONObject(id)
            assertEquals("$id: stdout ($x)", "args=um,dois tres;stdin=HELLO\n", x.getString("stdout"))
            assertEquals("$id: stderr", "erro-$id", x.getString("stderr"))
            assertEquals("$id: código de saída", 3, x.getInt("exitCode"))
            assertFalse("$id: ok é falso quando o código não é zero", x.getBoolean("ok"))
            assertFalse(x.getBoolean("timedOut"))
            assertEquals(id, x.getString("language"))
            assertEquals("termux-internal", x.getString("engine"))
            assertTrue("$id: versão informada", x.getString("version").isNotBlank())
            assertEquals("args=a;stdin=X\n", x.getString("secondStdout"))
        }
        val syntax = r.getJSONObject("syntax")
        assertTrue(syntax.toString(), !syntax.getBoolean("ok") && syntax.getInt("exitCode") != 0 && syntax.getString("stderr").isNotBlank())
        val bash = r.getJSONObject("bash")
        assertEquals(bash.toString(), 4, bash.getInt("exitCode"))
        assertEquals("oi-x", bash.getString("stdout"))
        assertEquals("err", bash.getString("stderr"))
        assertEquals(4, r.getJSONArray("after").length())
    }

    @Test
    fun timeoutCancelAndChildProcessesAreEnforced() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Controle", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val spinner = "os.execute('sleep 31701 &'); while true do end"
        val sleeper = "os.execute('sleep 31702')"
        val r = js(
            s, "controle",
            "const out = {};" +
                "const alive = async (n) => (await sh('c=0; for p in /proc/[0-9]*; do if tr \"\\\\0\" \" \" < \"@p/cmdline\" 2>/dev/null | grep -q \"sleep @1\"; then c=@((c+1)); fi; done; echo @c', [n])).o;" +
                "await Quil.languages.ensure('lua');" +
                // 1) tempo limite: laço infinito + um processo filho em segundo plano; os dois somem
                "let t = Date.now();" +
                "const a = await Quil.languages.run('lua', " + lit(spinner) + ", { timeout: 2500 });" +
                "out.timeout = { ok: a.ok, timedOut: a.timedOut, ms: Date.now() - t, exitCode: a.exitCode };" +
                "await new Promise((r) => setTimeout(r, 800));" +
                "out.childAfterTimeout = await alive('31701');" +
                // 2) cancelamento por AbortSignal enquanto o filho dorme (e, antes, a prova de que o verificador enxerga processos vivos)
                "const ac = new AbortController();" +
                "t = Date.now();" +
                "const pending = Quil.languages.run('lua', " + lit(sleeper) + ", { signal: ac.signal, timeout: 60000 });" +
                "await new Promise((r) => setTimeout(r, 3000));" +
                "out.aliveDuring = await alive('31702');" +
                "ac.abort();" +
                "const b = await pending;" +
                "out.cancel = { ok: b.ok, cancelled: b.cancelled, timedOut: b.timedOut, ms: Date.now() - t };" +
                "await new Promise((r) => setTimeout(r, 800));" +
                "out.childAfterCancel = await alive('31702');" +
                // 3) cancelado antes de começar
                "const pre = new AbortController(); pre.abort();" +
                "try { await Quil.languages.run('lua', 'print(1)', { signal: pre.signal }); out.pre = 'NAO FALHOU'; } catch (e) { out.pre = e.code; }" +
                // 4) argumentos inválidos e linguagem desconhecida
                "try { await Quil.languages.run('cobol', 'x'); out.unknown = 'NAO FALHOU'; } catch (e) { out.unknown = e.code; }" +
                "try { await Quil.languages.run('lua', 'print(1)', { timeout: -5 }); out.badTimeout = 'NAO FALHOU'; } catch (e) { out.badTimeout = e.code; }" +
                "try { await Quil.languages.run('lua', 'print(1)', { files: { '../x.lua': 'a' } }); out.badFile = 'NAO FALHOU'; } catch (e) { out.badFile = e.code; }" +
                "try { await Quil.languages.run('lua', 'print(1)', { limits: { memoryMb: -1 } }); out.badLimit = 'NAO FALHOU'; } catch (e) { out.badLimit = e.code; }" +
                "return out;",
        )
        val timeout = r.getJSONObject("timeout")
        assertTrue(timeout.toString(), timeout.getBoolean("timedOut") && !timeout.getBoolean("ok"))
        assertTrue("o tempo limite foi respeitado: $timeout", timeout.getLong("ms") in 2000..15_000)
        assertEquals("o processo filho morreu junto com o tempo limite", "0", r.getString("childAfterTimeout"))
        val cancel = r.getJSONObject("cancel")
        assertTrue(cancel.toString(), cancel.getBoolean("cancelled") && !cancel.getBoolean("ok") && !cancel.getBoolean("timedOut"))
        assertTrue("o verificador enxerga o processo vivo (senão o teste não prova nada): ${r.getString("aliveDuring")}", r.getString("aliveDuring").toInt() >= 1)
        assertTrue("cancelar é rápido: $cancel", cancel.getLong("ms") in 1000..15_000)
        assertEquals("o processo filho morreu junto com o cancelamento", "0", r.getString("childAfterCancel"))
        assertEquals("cancelled", r.getString("pre"))
        assertEquals("bad_args", r.getString("unknown"))
        assertEquals("bad_args", r.getString("badTimeout"))
        assertEquals("bad_args", r.getString("badFile"))
        assertEquals("bad_args", r.getString("badLimit"))
    }

    @Test
    fun limitsStreamingFilesAndTheRunFolder() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Limites", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val alloc = "local t = string.rep('x', 200 * 1024 * 1024); print(#t)"
        val spin = "local n = 0; while true do n = n + 1 end"
        val writer = "local f = assert(io.open('grande.bin', 'wb')); for i = 1, 5 do f:write(string.rep('x', 1024 * 1024)) end; f:close(); print('escreveu')"
        val ticker = "for i = 1, 3 do print('linha' .. i); io.stdout:flush(); os.execute('sleep 1') end"
        val reader = "local lib = dofile('lib.lua'); local f = assert(io.open('dados.txt')); print(lib.dobro(21) .. ':' .. f:read('a')); f:close()"
        val r = js(
            s, "limites",
            "const out = {}; await Quil.languages.ensure('lua');" +
                "const free = await Quil.languages.run('lua', " + lit(alloc) + ");" +
                "out.free = { ok: free.ok, stdout: free.stdout.trim() };" +
                "const mem = await Quil.languages.run('lua', " + lit(alloc) + ", { limits: { memoryMb: 96 } });" +
                "out.mem = { ok: mem.ok, exitCode: mem.exitCode, stderr: mem.stderr.slice(0, 200) };" +
                "const t0 = Date.now();" +
                "const cpu = await Quil.languages.run('lua', " + lit(spin) + ", { limits: { cpuSeconds: 1 }, timeout: 30000 });" +
                "out.cpu = { ok: cpu.ok, exitCode: cpu.exitCode, timedOut: cpu.timedOut, ms: Date.now() - t0 };" +
                "const big = await Quil.languages.run('lua', " + lit(writer) + ", { limits: { fileMb: 1 } });" +
                "out.file = { ok: big.ok, exitCode: big.exitCode, stdout: big.stdout.trim(), stderr: big.stderr.slice(0, 120) };" +
                "const ok = await Quil.languages.run('lua', " + lit(writer) + ");" +
                "out.fileFree = { ok: ok.ok, stdout: ok.stdout.trim() };" +
                // fluxo: as linhas chegam enquanto o programa roda, não só no fim
                "const seen = []; const s0 = Date.now();" +
                "const st = await Quil.languages.run('lua', " + lit(ticker) + ", { onStdout: (text) => seen.push([Date.now() - s0, text.trim()]) });" +
                "out.stream = { seen, ms: Date.now() - s0, stdout: st.stdout, ok: st.ok };" +
                // arquivos da execução + a pasta some depois
                "const f = await Quil.languages.run('lua', " + lit(reader) + ", { files: { 'lib.lua': 'return { dobro = function(n) return n * 2 end }', 'dados.txt': 'ola' } });" +
                "out.files = { ok: f.ok, stdout: f.stdout.trim(), stderr: f.stderr };" +
                "const id = (await Quil.app.info()).id;" +
                "const left = async () => (await sh('ls \"@HOME/quil/@1/run\" 2>/dev/null | wc -l', [id])).o;" +
                "out.runDirsAfter = await left();" +
                "const kept = await Quil.languages.run('lua', 'print(1)', { keep: true });" +
                "out.runDirsKept = await left();" +
                "await sh('rm -rf \"@HOME/quil/@1/run\"', [id]);" +
                // sem rede quando pedido (mesmo com a permissão): o canário é o próprio Lua abrindo um socket? usa o curl do Termux
                "const net = await Quil.termux.run('curl', ['-sS', '-m', '10', '-o', '/dev/null', '-w', '%{http_code}', 'https://example.com']);" +
                "const off = await Quil.languages.run('bash', 'curl -sS -m 8 -o /dev/null -w %{http_code} https://example.com', { offline: true });" +
                "out.net = { online: net.stdout, offlineOk: off.ok, offlineOut: off.stdout };" +
                "return out;",
        )
        assertTrue("sem limite o Lua aloca 200 MB: ${r.getJSONObject("free")}", r.getJSONObject("free").getBoolean("ok") && r.getJSONObject("free").getString("stdout") == "209715200")
        val mem = r.getJSONObject("mem")
        assertTrue("com 96 MB a alocação de 200 MB falha: $mem", !mem.getBoolean("ok") && mem.getInt("exitCode") != 0)
        val cpu = r.getJSONObject("cpu")
        assertTrue("o limite de CPU encerra o laço antes do tempo limite: $cpu", !cpu.getBoolean("ok") && !cpu.getBoolean("timedOut") && cpu.getLong("ms") < 15_000)
        val file = r.getJSONObject("file")
        assertTrue("o limite de arquivo impede gravar 5 MB: $file", !file.getBoolean("ok"))
        assertEquals("escreveu", r.getJSONObject("fileFree").getString("stdout"))
        val stream = r.getJSONObject("stream")
        val seen = stream.getJSONArray("seen")
        assertTrue("o fluxo chega em pedaços: $stream", seen.length() >= 2)
        assertTrue("a primeira linha chega muito antes do fim (${seen.getJSONArray(0).getLong(0)} de ${stream.getLong("ms")} ms)", seen.getJSONArray(0).getLong(0) < stream.getLong("ms") - 1500)
        assertEquals("linha1\nlinha2\nlinha3\n", stream.getString("stdout"))
        val files = r.getJSONObject("files")
        assertEquals(files.toString(), "42:ola", files.getString("stdout"))
        assertEquals("a pasta da execução some", "0", r.getString("runDirsAfter"))
        assertEquals("keep: true deixa a pasta", "1", r.getString("runDirsKept"))
        val net = r.getJSONObject("net")
        assertEquals("com a permissão, o curl chega à internet", "200", net.getString("online"))
        assertFalse("offline: true tira a rede do programa: $net", net.getBoolean("offlineOk"))
    }

    @Test
    fun typescriptRunsThroughTheEmbeddedCompiler() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Tipos", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val ts = """
            enum Cor { Vermelho = 1, Azul = 2 }
            interface Ponto { x: number; y: number }
            const p: Ponto = { x: 6, y: 7 };
            const nome: string = process.argv.slice(2).join('+');
            console.log(p.x * p.y, Cor.Azul, nome);
            process.stderr.write('aviso\n');
        """.trimIndent()
        val r = js(
            s, "typescript",
            "const out = {};" +
                "const a = await Quil.languages.run('typescript', " + lit(ts) + ", { args: ['a', 'b'] });" +
                "out.ok = { ok: a.ok, stdout: a.stdout.trim(), stderr: a.stderr.trim(), version: a.version };" +
                "const bad = await Quil.languages.run('typescript', 'const x: number = ;');" +
                "out.syntax = { ok: bad.ok, exitCode: bad.exitCode, stderr: bad.stderr.slice(0, 160) };" +
                "const mem = await Quil.languages.run('typescript', 'const a: number[] = []; for (;;) a.push(1);', { limits: { memoryMb: 64 }, timeout: 30000 });" +
                "out.mem = { ok: mem.ok, timedOut: mem.timedOut, stderr: mem.stderr.slice(0, 200) };" +
                "return out;",
        )
        val ok = r.getJSONObject("ok")
        assertEquals(ok.toString(), "42 2 a+b", ok.getString("stdout"))
        assertEquals("aviso", ok.getString("stderr"))
        val syntax = r.getJSONObject("syntax")
        assertTrue(syntax.toString(), !syntax.getBoolean("ok") && syntax.getInt("exitCode") != 0 && syntax.getString("stderr").contains("SyntaxError"))
        val mem = r.getJSONObject("mem")
        assertTrue("o limite de memória do Node derruba o laço que enche a pilha de dados: $mem", !mem.getBoolean("ok") && !mem.getBoolean("timedOut"))
    }

    @Test
    fun cAndCppCompileAndRunWithClang() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Compilados", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val c = """
            #include <stdio.h>
            #include <stdlib.h>
            int main(int argc, char **argv) {
              char buf[64] = {0};
              if (fgets(buf, sizeof buf, stdin)) printf("c:%s:%d:%d\n", argv[1], atoi(buf) * 2, argc);
              fprintf(stderr, "erro-c\n");
              return 5;
            }
        """.trimIndent()
        val cpp = """
            #include <iostream>
            #include <vector>
            #include <algorithm>
            int main(int argc, char** argv) {
              std::vector<int> v{5, 3, 9, 1};
              std::sort(v.begin(), v.end());
              for (int n : v) std::cout << n << ' ';
              std::cout << argv[1] << std::endl;
              return 0;
            }
        """.trimIndent()
        val r = js(
            s, "compilados",
            "const out = {};" +
                "const a = await Quil.languages.run('c', " + lit(c) + ", { args: ['x'], stdin: '21\\n', timeout: 600000 });" +
                "out.c = { ok: a.ok, exitCode: a.exitCode, stdout: a.stdout.trim(), stderr: a.stderr.trim(), cmd: a.command, version: a.version };" +
                "const b = await Quil.languages.run('cpp', " + lit(cpp) + ", { args: ['fim'], timeout: 600000 });" +
                "out.cpp = { ok: b.ok, stdout: b.stdout.trim(), stderr: b.stderr.slice(0, 200) };" +
                "const bad = await Quil.languages.run('c', 'int main( { return 0; }');" +
                "out.compileError = { ok: bad.ok, exitCode: bad.exitCode, stderr: bad.stderr.slice(0, 160) };" +
                "const loop = await Quil.languages.run('c', 'int main(void){for(;;){}}', { timeout: 3000 });" +
                "out.loop = { timedOut: loop.timedOut, ok: loop.ok };" +
                "out.size = (await Quil.termux.internal.usage()).usrBytes;" +
                "return out;",
        )
        val c1 = r.getJSONObject("c")
        assertEquals(c1.toString(), "c:x:42:2", c1.getString("stdout"))
        assertEquals("erro-c", c1.getString("stderr"))
        assertEquals(5, c1.getInt("exitCode"))
        val cpp1 = r.getJSONObject("cpp")
        assertEquals(cpp1.toString(), "1 3 5 9 fim", cpp1.getString("stdout"))
        val ce = r.getJSONObject("compileError")
        assertTrue("erro de compilação: stderr com o diagnóstico e código diferente de zero: $ce", !ce.getBoolean("ok") && ce.getInt("exitCode") != 0 && ce.getString("stderr").contains("error"))
        assertTrue(r.getJSONObject("loop").getBoolean("timedOut"))
    }

    @Test
    fun goAndJavaRunSingleFilePrograms() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Maquinas", listOf("termux", "network.internet"))
        val s = quil.open(app)
        val go = """
            package main

            import (
                "bufio"
                "fmt"
                "os"
                "strings"
            )

            func main() {
                in := bufio.NewReader(os.Stdin)
                line, _ := in.ReadString('\n')
                fmt.Printf("go:%s:%s\n", os.Args[1], strings.ToUpper(strings.TrimSpace(line)))
                fmt.Fprintln(os.Stderr, "erro-go")
                os.Exit(6)
            }
        """.trimIndent()
        val java = """
            import java.util.Scanner;
            public class Main {
              public static void main(String[] args) {
                Scanner in = new Scanner(System.in);
                String line = in.hasNextLine() ? in.nextLine() : "";
                System.out.println("java:" + args[0] + ":" + line.toUpperCase());
                System.err.println("erro-java");
                System.exit(7);
              }
            }
        """.trimIndent()
        val r = js(
            s, "go-java",
            "const out = {};" +
                "const g = await Quil.languages.run('go', " + lit(go) + ", { args: ['x'], stdin: 'oi\\n', timeout: 900000 });" +
                "out.go = { ok: g.ok, exitCode: g.exitCode, stdout: g.stdout.trim(), stderr: g.stderr.trim(), version: g.version };" +
                "const j = await Quil.languages.run('java', " + lit(java) + ", { args: ['y'], stdin: 'ola\\n', timeout: 900000 });" +
                "out.java = { ok: j.ok, exitCode: j.exitCode, stdout: j.stdout.trim(), stderr: j.stderr.trim(), version: j.version };" +
                "out.size = (await Quil.termux.internal.usage()).usrBytes;" +
                "return out;",
        )
        val go1 = r.getJSONObject("go")
        assertEquals(go1.toString(), "go:x:OI", go1.getString("stdout"))
        assertEquals(6, go1.getInt("exitCode"))
        val java1 = r.getJSONObject("java")
        assertEquals(java1.toString(), "java:y:OLA", java1.getString("stdout"))
        assertEquals(7, java1.getInt("exitCode"))
    }

    companion object {
        private val PRELUDE = """
            const S = (s) => s.split('@').join(String.fromCharCode(36));
            const sh = async (s, a, o) => { const x = await Quil.linux.exec(S(s), Object.assign({ timeout: 600000, args: a || [] }, o)); return { c: x.exitCode, o: ((x.stdout || '') + (x.stderr || '')).trim().slice(-1500) }; };
        """.trimIndent() + "\n"
    }
}
