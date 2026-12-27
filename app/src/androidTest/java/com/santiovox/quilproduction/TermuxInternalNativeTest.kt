package com.santiovox.quilproduction

import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.NativeWall
import com.santiovox.quilproduction.runtime.TermuxInternal
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * O Linux nativo sem a página (sem WebView): a base do Quil, proot, filtro de rede e terminal direto pelo Kotlin. Serve
 * para aparelhos cujo WebView é antigo demais para a ponte do Quil (o emulador Android 8 traz o Chrome 69) e mede o
 * caminho de 32 bits.
 */
@RunWith(AndroidJUnit4::class)
class TermuxInternalNativeTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "t" + (1..15).map { "abcdefghijklmnopqrstuvwxyz234567".random() }.joinToString("")
    private val bash = "/bin/bash"

    @After
    fun tearDown() {
        TermuxInternal.stopApp(id)
        TermuxInternal.deleteTree(TermuxInternal.paths(ctx, id).base)
    }

    private fun run(script: String, network: Boolean = false) = runBlocking {
        TermuxInternal.runCapture(ctx, id, listOf(bash, "-c", script), LinuxDistro.HOME, emptyMap(), network, null, 180_000, "teste", distro = LinuxBase.NAME)
    }

    @Test
    fun baseProotFilterAndTerminalWithoutTheWebView() {
        assumeTrue("O Linux do Quil não veio para ${Build.SUPPORTED_ABIS.first()}", TermuxInternal.available(ctx))
        val t0 = System.currentTimeMillis()
        runBlocking { TermuxInternal.ensureInstalled(ctx, id) }
        val installMs = System.currentTimeMillis() - t0
        Log.i("TermuxInternalNativeTest", "Android ${Build.VERSION.RELEASE} ${Build.SUPPORTED_ABIS.first()}: instalação $installMs ms")

        val r = run(
            "uname -m; echo \$PREFIX; ls /data/data/${ctx.packageName} 2>&1 | head -n 1; (exec 3<>/dev/tcp/1.1.1.1/80) 2>&1 | head -n 1; " +
                "dpkg -s bash | grep Status; sed -n 's/^ID=//p' /etc/os-release; umask",
        )
        val out = String(r.stdout).trim().lines()
        Log.i("TermuxInternalNativeTest", "saída: $out / erro: ${String(r.stderr).take(400)}")
        assertEquals(String(r.stderr), 0, r.code)
        assertTrue(out[0], out[0] in setOf("x86_64", "aarch64", "i686", "armv7l", "armv8l"))
        assertEquals("/usr", out[1])
        assertTrue(out[2], "No such file" in out[2])
        assertTrue("sem rede o socket deveria ser recusado: ${out[3]}", "Permission denied" in out[3])
        assertEquals("Status: install ok installed", out[4])
        assertEquals("alpine", out[5])
        assertEquals("0077", out[6])

        // 4.5.1: nenhuma variável do proot chega ao programa, e um programa fora de bin/ acha as bibliotecas dele
        val env = run("env | grep -c -E '^(LD_LIBRARY_PATH|PROOT_)' || true; cp \$PREFIX/bin/bash ~/b2 && ~/b2 -c 'echo fora'; rm -f ~/b2")
        assertEquals(String(env.stderr), listOf("0", "fora"), String(env.stdout).trim().lines())

        // com rede: o socket é criado (a porta 9 do próprio aparelho recusa a conexão — não é o filtro)
        val net = run("(exec 3<>/dev/tcp/127.0.0.1/9) 2>&1 | head -n 1", network = true)
        val netOut = String(net.stdout).trim()
        assertTrue(netOut, "Connection refused" in netOut)

        // terminal real pelo PTY
        val p = TermuxInternal.current(ctx, id)
        val cmd = TermuxInternal.command(ctx, p, listOf(bash, "-c", "tty; stty size; exit 3"), LinuxDistro.HOME, emptyMap(), false, tty = true)
        val m = IntArray(1)
        val pid = cmd.startPty(33, 111, m)
        assertTrue("spawnPty: $pid", pid > 0)
        val master = ParcelFileDescriptor.adoptFd(m[0])
        val text = StringBuilder()
        val reader = Thread {
            TermuxInternal.pump(listOf(master), { _, b, n -> synchronized(text) { text.append(String(b, 0, n)) } }) { false }
        }.apply { start() }
        val code = NativeWall.waitFor(pid)
        reader.join(5_000)
        master.close()
        val tela = synchronized(text) { text.toString() }
        assertEquals(tela, 3, code)
        assertTrue(tela, "/dev/pts/" in tela && "33 111" in tela)

        // limpeza na abertura: árvore de app que não existe mais some; a de quem existe fica
        val orphan = java.io.File(ctx.filesDir, "termux/apps/zorfaoaaaaaaaaaa/usr").apply { mkdirs() }
        java.io.File(orphan, "x").writeText("x")
        // um app instalado DURANTE a limpeza também fica com a sua (E75: a lista de apps era tirada antes de esvaziar a lixeira)
        val fresh = java.io.File(ctx.filesDir, "termux/apps/znovoaaaaaaaaaaa/distros/x").apply { mkdirs() }
        val installed = mutableSetOf(id)
        kotlinx.coroutines.runBlocking { TermuxInternal.purge(ctx) { installed += "znovoaaaaaaaaaaa"; it in installed } }
        assertTrue("órfã ficou", !orphan.parentFile!!.exists())
        assertTrue("a pasta do app instalado durante a limpeza sumiu", fresh.isDirectory)
        assertTrue("a lixeira não foi esvaziada", java.io.File(ctx.filesDir, "termux/lixo").list().isNullOrEmpty())
        fresh.parentFile!!.parentFile!!.wipe()
        assertTrue("a árvore do app existente sumiu", TermuxInternal.installed(ctx, id))
    }
}
