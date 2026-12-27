package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Linux interno no aparelho: permissão obrigatória, discos separados por app e revogação desligando a máquina. */
@RunWith(AndroidJUnit4::class)
class LinuxTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun withoutThePermissionNothingOfTheMachineIsServed() {
        val app = quil.install("SemLinux", listOf("linux"), granted = emptyList())
        quil.set(app, QuilPermission.LINUX, PermState.DENY)
        val s = quil.open(app)
        val r = s.obj(
            "const files = ['worker.js', 'base.pack', 'vmlinuz-virt', 'libv86.mjs']; const codes = []; " +
                "for (const f of files) codes.push((await fetch('/_quil/linux/' + f)).status); " +
                "let start = 'ok'; try { await Quil.linux.start(); } catch (e) { start = e.code; } " +
                "let exec = 'ok'; try { await Quil.linux.exec('true'); } catch (e) { exec = e.code; } " +
                "return { codes: codes.join(), start, exec, estado: (await Quil.linux.status()).state };",
        )
        assertEquals("403,403,403,403", r.getString("codes"))
        assertEquals("permission_denied", r.getString("start"))
        assertEquals("permission_denied", r.getString("exec"))
        assertEquals("stopped", r.getString("estado"))
    }

    @Test
    fun eachAppHasItsOwnDiskAndRevocationStopsTheMachine() {
        val a = quil.install("LinuxA", listOf("linux"))
        val first = quil.open(a)
        first.js(
            "await Quil.linux.exec('echo segredo-do-A > /root/segredo.txt; echo sistema > /etc/marca-A'); " +
                "await Quil.linux.stop(); return 1;",
            180_000,
        )
        first.close()

        val b = quil.install("LinuxB", listOf("linux"))
        val second = quil.open(b)
        val seen = second.obj(
            "const r = await Quil.linux.exec('cat /root/segredo.txt /etc/marca-A 2>&1; echo fim'); return { saida: r.stdout };",
            180_000,
        )
        assertTrue("o app B enxergou o disco do A: $seen", "segredo-do-A" !in seen.getString("saida") && "fim" in seen.getString("saida"))

        // revogar com a máquina ligada e um comando em andamento
        second.start(
            "longo",
            "try { await Quil.linux.exec('sleep 60'); return 'terminou'; } catch (e) { return e.code; }",
        )
        SystemClock.sleep(1500)
        quil.set(b, QuilPermission.LINUX, PermState.DENY)
        assertEquals("permission_denied", second.result("longo", 15_000))
        val after = second.obj(
            "let again = 'ok'; try { await Quil.linux.exec('true'); } catch (e) { again = e.code; } " +
                "return { estado: (await Quil.linux.status()).state, again, arquivo: (await fetch('/_quil/linux/worker.js')).status };",
        )
        assertEquals("stopped", after.getString("estado"))
        assertEquals("permission_denied", after.getString("again"))
        assertEquals(403, after.getInt("arquivo"))
        second.close()

        val third = quil.open(a)
        val back = third.obj("const r = await Quil.linux.exec('cat /root/segredo.txt'); return { saida: r.stdout.trim() };", 180_000)
        assertEquals("segredo-do-A", back.getString("saida"))
    }
}
