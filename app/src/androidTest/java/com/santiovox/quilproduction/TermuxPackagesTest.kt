package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.TermuxInternal
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Pacotes de verdade no Termux interno (precisa de internet; baixa do repositório oficial do Termux): pkg (python,
 * git, nodejs, clang), pip (venv do app) e npm (pasta do app), e cada programa funcionando depois.
 */
@RunWith(AndroidJUnit4::class)
class TermuxPackagesTest {
    private val quil = QuilHarness()

    @org.junit.Before
    fun setUp() = quil.trusted(true) // V5: o Linux nativo exige o modo de código confiável

    @After
    fun tearDown() = quil.cleanUp()

    /** Roda [body] respondendo "sim" a [confirms] confirmações do Quil pelo caminho. */
    private fun withConfirms(s: QuilHarness.Session, key: String, body: String, confirms: Int, timeoutMs: Long): JSONObject {
        s.start(key, body)
        repeat(confirms) { s.answerConfirm(true, 180_000) }
        return s.result(key, timeoutMs) as JSONObject
    }

    private fun step(name: String, t0: Long, r: JSONObject) {
        Log.i("TermuxPackagesTest", "$name: ${(System.currentTimeMillis() - t0) / 1000} s — ${r.toString().take(600)}")
    }

    @Test
    fun pkgPipNpmGitAndClangWorkWithoutTheTermuxApp() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Pacotes", listOf("termux", "network.internet"))
        val s = quil.open(app)

        // 1) python: confirmação do risco (primeira vez) + confirmação do pacote
        var t = System.currentTimeMillis()
        val py = withConfirms(
            s, "py",
            "const i = await Quil.packages.install(['python'], { timeout: 1200000 }); " +
                "const r = await Quil.termux.run('python', ['-c', 'import sys, ssl, sqlite3, json; print(sys.version.split()[0], ssl.OPENSSL_VERSION.split()[1], sqlite3.sqlite_version)']); " +
                "return { ok: i.ok, err: (i.stderr || '').slice(-800), saida: r.stdout.trim(), code: r.exitCode };",
            confirms = 2, timeoutMs = 25 * 60_000L,
        )
        step("python", t, py)
        assertTrue(py.toString(), py.getBoolean("ok") && py.getInt("code") == 0)
        // Python 3.x com ssl e sqlite3 carregados; a versão do OpenSSL NÃO é exigida (o repositório do Termux passou do 3.x para o 4.x em 2026: saída medida "3.14.10 4.1.1 3.55.0")
        assertTrue(py.getString("saida"), Regex("^3\\.\\d+\\.\\d+ \\d+\\.\\d+").containsMatchIn(py.getString("saida")))

        // 2) pip: ambiente só do app (~/quil/<id>/venv)
        t = System.currentTimeMillis()
        val pip = withConfirms(
            s, "pip",
            "const i = await Quil.packages.install(['six'], { manager: 'pip', timeout: 1200000 }); " +
                "const id = (await Quil.app.info()).id; " +
                "const r = await Quil.linux.exec('\"\$HOME/quil/\$1/venv/bin/python\" -c \"import six; print(six.__version__)\"', { args: [id] }); " +
                "return { ok: i.ok, err: ((i.stdout || '') + (i.stderr || '')).slice(-800), saida: r.stdout.trim(), code: r.exitCode };",
            confirms = 1, timeoutMs = 20 * 60_000L,
        )
        step("pip six", t, pip)
        assertTrue(pip.toString(), pip.getBoolean("ok") && pip.getInt("code") == 0 && pip.getString("saida").startsWith("1."))

        // 3) git: clona um repositório pequeno pela internet
        t = System.currentTimeMillis()
        val git = withConfirms(
            s, "git",
            "const i = await Quil.packages.install(['git'], { timeout: 1200000 }); " +
                "const r = await Quil.linux.exec('rm -rf ~/hw && git clone --depth 1 https://github.com/octocat/Hello-World ~/hw 2>&1 | tail -n 2; cat ~/hw/README', { timeout: 300000 }); " +
                "return { ok: i.ok, err: (i.stderr || '').slice(-800), saida: r.stdout, code: r.exitCode };",
            confirms = 1, timeoutMs = 20 * 60_000L,
        )
        step("git", t, git)
        assertTrue(git.toString(), git.getBoolean("ok") && git.getInt("code") == 0 && "Hello World" in git.getString("saida"))

        // 4) nodejs + npm (pasta só do app: ~/quil/<id>/node)
        t = System.currentTimeMillis()
        val node = withConfirms(
            s, "node",
            "const i = await Quil.packages.install(['nodejs'], { timeout: 1200000 }); " +
                "const n = await Quil.packages.install(['is-number'], { manager: 'npm', timeout: 1200000 }); " +
                "const id = (await Quil.app.info()).id; " +
                "const r = await Quil.linux.exec('cd \"\$HOME/quil/\$1/node\" && node -e \"console.log(process.version, require(\\'is-number\\')(5))\"', { args: [id] }); " +
                "return { ok: i.ok && n.ok, err: ((n.stdout || '') + (n.stderr || '') + (i.stderr || '')).slice(-800), saida: r.stdout.trim(), code: r.exitCode, erro: r.stderr };",
            confirms = 2, timeoutMs = 30 * 60_000L,
        )
        step("nodejs + npm", t, node)
        assertTrue(node.toString(), node.getBoolean("ok") && node.getInt("code") == 0)
        assertTrue(node.getString("saida"), Regex("^v\\d+\\.\\d+\\.\\d+ true$").matches(node.getString("saida")))

        // 5) clang: compila e roda C (nativo, dentro do proot)
        t = System.currentTimeMillis()
        val cc = withConfirms(
            s, "cc",
            "const i = await Quil.packages.install(['clang'], { timeout: 1800000 }); " +
                "await Quil.linux.writeFile('ola.c', '#include <stdio.h>\\nint main(void){ long s = 0; for (long k = 1; k <= 1000000; k++) s += k; printf(\"soma %ld\\\\n\", s); return 0; }\\n'); " +
                "const r = await Quil.linux.exec('clang -O2 -o ola ola.c && ./ola', { timeout: 600000 }); " +
                "return { ok: i.ok, err: (i.stderr || '').slice(-800), saida: r.stdout.trim(), code: r.exitCode, erro: r.stderr.slice(-800) };",
            confirms = 1, timeoutMs = 40 * 60_000L,
        )
        step("clang", t, cc)
        assertTrue(cc.toString(), cc.getBoolean("ok") && cc.getInt("code") == 0)
        assertEquals("soma 500000500000", cc.getString("saida"))

        val usage = s.obj("return await Quil.termux.internal.usage();", 120_000)
        Log.i("TermuxPackagesTest", "espaço: $usage")
    }
}
