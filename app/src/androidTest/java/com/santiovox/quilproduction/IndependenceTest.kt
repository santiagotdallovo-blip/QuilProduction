package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket

/**
 * Fim da dependência do Termux, no aparelho: app antigo roda no Linux interno, a máquina continua com o app fechado,
 * um serviço dela é alcançado por uma porta do aparelho, e parar/revogar/atualizar encerra tudo.
 */
@RunWith(AndroidJUnit4::class)
class IndependenceTest {
    @get:Rule
    val notifications: GrantPermissionRule = if (android.os.Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant("android.permission.POST_NOTIFICATIONS") else GrantPermissionRule.grant()

    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun detached(id: String): Boolean {
        var value = false
        quil.instrumentation.runOnMainSync { value = quil.container.retained.isDetached(id) }
        return value
    }

    /** Pedido HTTP feito de fora da página, direto na porta que o aparelho abriu. */
    private fun get(port: Int, path: String): String = Socket("127.0.0.1", port).use { socket ->
        socket.soTimeout = 60_000
        socket.getOutputStream().write("GET $path HTTP/1.0\r\nHost: quil\r\n\r\n".toByteArray())
        socket.getOutputStream().flush()
        String(socket.getInputStream().readBytes())
    }

    /**
     * V5: o app Termux nunca é usado. Com o modo de código confiável DESLIGADO (padrão), um app antigo que só declara
     * termux roda na máquina virtual isolada, com os caminhos do Termux; o Linux nativo recusa com trusted_mode_off.
     */
    @Test
    fun oldTermuxAppRunsOnTheInternalLinuxWhenAsked() {
        val app = quil.install("Antigo", listOf("termux"))
        quil.set(app, QuilPermission.LINUX, PermState.ALLOW) // o app não declara linux: o usuário decide na hora de usar
        val s = quil.open(app)
        val r = s.obj(
            "const status = await Quil.termux.status(); const info = await Quil.linux.status(); const check = await Quil.termux.check({ backend: 'linux' }); " +
                "const run = await Quil.termux.run('/data/data/com.termux/files/usr/bin/bash', ['-c', " +
                "'cd /data/data/com.termux/files/home && pwd -P; command -v pkg; echo \$PREFIX; echo oi > ~/a.txt; cat \$PREFIX/../home/a.txt 2>/dev/null; cat a.txt'], { backend: 'linux' }); " +
                "const exec = await Quil.termux.run('uname', ['-m'], { backend: 'linux' }); const setup = await Quil.termux.setup(); " +
                "const escolha = await Quil.termux.backend(); " +
                "let nativo = 'sem erro'; try { await Quil.termux.run('true', [], { backend: 'internal' }); } catch (e) { nativo = e.code; } " +
                "return { installed: status.installed, fallback: status.fallback, backend: info.backend, compat: info.termuxCompat, escolha, " +
                "ready: check.ready, engine: check.backend, saida: run.stdout, erro: run.stderr, arch: exec.stdout.trim(), passos: setup.steps.length, " +
                "externo: status.externalApp, confiavel: status.trustedMode, nativo };",
            240_000,
        )
        assertFalse(r.getBoolean("installed"))
        assertEquals("not_used", r.getString("externo"))
        assertFalse(r.getBoolean("confiavel"))
        assertEquals("quil", r.getString("fallback"))
        assertEquals("quil", r.getString("backend"))
        assertEquals("linux", r.getString("escolha"))
        assertTrue(r.getBoolean("compat"))
        assertEquals(r.toString(), "trusted_mode_off", r.getString("nativo"))
        assertTrue(r.toString(), r.getBoolean("ready"))
        assertEquals("quil", r.getString("engine"))
        val lines = r.getString("saida").trim().lines()
        assertEquals(r.toString(), "/root", lines[0])
        assertEquals("/usr/local/bin/pkg", lines[1])
        assertEquals("/usr", lines[2])
        assertEquals("oi", lines.last())
        assertEquals("i686", r.getString("arch"))
        // V5: modo de código confiável desligado -> 2 passos (usa a máquina virtual; como ligar o Linux nativo)
        assertEquals(2, r.getInt("passos"))
    }

    @Test
    fun theMachineKeepsServingAfterTheAppIsClosedUntilStopped() {
        val app = quil.install("Servidor", listOf("linux", "background", "network.server"))
        val first = quil.open(app)
        val port = first.obj(
            "await Quil.linux.exec('echo pagina-viva > /tmp/index.html'); " +
                "await Quil.linux.services.start('web', 'cd /tmp && exec python3 -m http.server 8000 --bind 127.0.0.1'); " +
                "for (let i = 0; i < 60; i++) { try { await Quil.linux.http(8000, { path: '/index.html' }); break; } catch (e) { await new Promise(r => setTimeout(r, 500)); } } " +
                "const x = await Quil.linux.expose(8000); await Quil.background.keepAlive(true); " +
                "window.marca = 'mesma-pagina'; window.tiques = 0; setInterval(() => window.tiques++, 200); return { porta: x.port };",
            240_000,
        ).getInt("porta")
        val open = get(port, "/index.html")
        assertTrue(open, "200" in open.lineSequence().first() && "pagina-viva" in open)

        // o usuário confirma o diálogo "continuar depois de fechado" (aqui ligado direto, sem a tela)
        quil.container.keeper.setRetaining(app.id, true)
        first.close()
        assertTrue("a sessão não foi guardada", detached(app.id))
        SystemClock.sleep(20_000)
        // sem isto o Chromium congela a página uns 5 minutos depois (medido): ela precisa seguir "visível"
        assertEquals("\"visible\"", first.raw("document.visibilityState"))
        val before = first.raw("window.tiques").toInt()
        val closed = get(port, "/index.html")
        assertTrue(closed, "pagina-viva" in closed)
        SystemClock.sleep(3_000)
        assertTrue("os temporizadores da página pararam", first.raw("window.tiques").toInt() > before)
        val inside = first.obj("const r = await Quil.linux.exec('echo vivo'); return { saida: r.stdout.trim() };", 60_000)
        assertEquals("vivo", inside.getString("saida"))

        // reabrir devolve a mesma sessão
        val again = quil.open(app)
        assertFalse(detached(app.id))
        assertTrue("é outra página", again.page.view === first.page.view)
        assertEquals("\"mesma-pagina\"", again.raw("window.marca"))
        again.close()
        assertTrue(detached(app.id))

        // Parar (botão da notificação): encerra a sessão guardada e fecha a porta
        quil.instrumentation.runOnMainSync { quil.container.keeper.releaseAll() }
        quil.waitFor(15_000, "sessão encerrada") { !detached(app.id) }
        quil.waitFor(15_000, "porta fechada") { runCatching { Socket("127.0.0.1", port).use { } }.isFailure }
    }

    /** Baixa o openssh-server do Alpine na primeira vez: precisa de internet no aparelho. */
    @Test
    fun sshServerAcceptsOnlyKeysOpensThePortAndStops() {
        val app = quil.install("Ssh", listOf("linux", "network.internet", "network.server"))
        val s = quil.open(app)
        val r = s.obj(
            "const codigos = []; for (const k of [[], ['senha123'], ['ssh-ed25519 curta'], ['command=\"x\" ssh-ed25519 ' + 'A'.repeat(40)]]) " +
                "{ try { await Quil.ssh.serverStart({ authorizedKeys: k }); codigos.push('aceitou'); } catch (e) { codigos.push(e.code); } } " +
                "const par = await Quil.ssh.keygen('teste'); const srv = await Quil.ssh.serverStart({ authorizedKeys: [par.publicKey], port: 0 }); " +
                "return { codigos: codigos.join(), porta: srv.port, digital: srv.fingerprint, usuario: srv.user };",
            600_000,
        )
        assertEquals("bad_args,bad_args,bad_args,bad_args", r.getString("codigos"))
        assertTrue(r.toString(), r.getString("digital").startsWith("SHA256:"))
        assertEquals("root", r.getString("usuario"))
        val port = r.getInt("porta")
        val banner = Socket("127.0.0.1", port).use { it.soTimeout = 60_000; it.getInputStream().bufferedReader().readLine() }
        assertTrue(banner, banner.startsWith("SSH-2.0-OpenSSH"))
        s.js("await Quil.ssh.serverStop(); return 1;", 60_000)
        quil.waitFor(15_000, "porta SSH fechada") { runCatching { Socket("127.0.0.1", port).use { } }.isFailure }
        assertEquals("false", s.js("return String((await Quil.linux.services.status('quil-sshd')).running);", 60_000))
    }

    @Test
    fun revokingBackgroundOrUpdatingTheAppEndsTheHiddenSession() {
        val app = quil.install("Escondido", listOf("background"))
        fun hide() {
            val s = quil.open(app)
            s.js("await Quil.background.keepAlive(true); return 1;")
            quil.container.keeper.setRetaining(app.id, true)
            s.close()
            assertTrue(detached(app.id))
        }
        hide()
        quil.set(app, QuilPermission.BACKGROUND, PermState.DENY)
        quil.waitFor(15_000, "fim ao revogar") { !detached(app.id) }

        quil.set(app, QuilPermission.BACKGROUND, PermState.ALLOW)
        hide()
        quil.update(app, listOf("background"))
        quil.waitFor(15_000, "fim ao atualizar") { !detached(app.id) }
    }

    @Test
    fun closingWithAPermissionDialogOpenDoesNotStallTheHiddenApp() {
        val app = quil.install("Dialogo", listOf("background", "clipboard"), granted = listOf("background"))
        val s = quil.open(app)
        s.js("await Quil.background.keepAlive(true); return 1;")
        quil.container.keeper.setRetaining(app.id, true)
        s.start("aberto", "try { await Quil.clipboard.read(); return 'leu'; } catch (e) { return e.code; }")
        SystemClock.sleep(1_500) // o diálogo está na tela
        s.close()
        assertTrue(detached(app.id))
        assertEquals("permission_denied", s.result("aberto", 15_000))
        // sem tela, um novo pedido falha na hora (não fica na fila) e nada é gravado: ao reabrir, o usuário decide
        assertEquals("permission_denied", s.js("try { await Quil.clipboard.read(); return 'leu'; } catch (e) { return e.code; }", 15_000))
        assertEquals(PermState.ASK, quil.app(app.id).stateOf(QuilPermission.CLIPBOARD))
    }

    @Test
    fun withoutAfterCloseClosingStillEndsTheApp() {
        val app = quil.install("Comum", listOf("background"))
        val s = quil.open(app)
        s.js("await Quil.background.keepAlive(true); return 1;")
        s.close()
        assertFalse(detached(app.id))
    }
}
