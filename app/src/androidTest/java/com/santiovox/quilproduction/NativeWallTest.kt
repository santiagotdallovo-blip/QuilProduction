package com.santiovox.quilproduction

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.EmergencyStop
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.LinuxGpu
import com.santiovox.quilproduction.runtime.NativeSpawn
import com.santiovox.quilproduction.runtime.NativeWall
import com.santiovox.quilproduction.runtime.ProcessRegistry
import com.santiovox.quilproduction.runtime.TermuxInternal
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.concurrent.thread

/** V5 AD-24: o que um programa nativo de um app alcança, e se parar para mesmo. */
@RunWith(AndroidJUnit4::class)
class NativeWallTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val quil = QuilHarness()
    private val id by lazy { quil.install("Programa").id }
    private val other by lazy { quil.install("Outro app").id }
    private val theirs by lazy { File(quil.container.repository.appDir(other), "data/segredo.txt") }

    @Before fun ready() { assumeTrue("NÃO EXECUTADO: ${LinuxBase.missing(c)}", TermuxInternal.available(c)); runBlocking { TermuxInternal.ensureInstalled(c, id) } }
    @After fun clean() { TermuxInternal.stopApp(id); quil.cleanUp(); TermuxInternal.deleteTree(TermuxInternal.paths(c, id).base) }

    private fun linux(script: String, timeout: Long = 90_000) = runBlocking { TermuxInternal.runCapture(c, id, listOf("/bin/bash", "-c", script), LinuxDistro.HOME, emptyMap(), false, null, timeout, "teste", distro = LinuxBase.NAME) }

    /** Um programa que já contornou o proot: fala direto com o kernel, com as mesmas regras (ou nenhuma) que o Quil dá aos programas deste app. */
    private fun escaped(script: String, walled: Boolean, p: TermuxInternal.Paths = TermuxInternal.current(c, id)): String {
        val cmd = TermuxInternal.command(c, p, listOf("/bin/true"), LinuxDistro.HOME, emptyMap(), false, false)
        val o = ParcelFileDescriptor.createPipe(); val nul = ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_WRITE)
        val pid = TermuxInternal.Cmd("/system/bin/sh", arrayOf("sh", "-c", script), arrayOf("PATH=/system/bin"), p.base.path, cmd.flags, if (walled) cmd.dirs else null, File(c.applicationInfo.nativeLibraryDir, NativeWall.PROGRAM).path).start(intArrayOf(nul.fd, o[1].fd, o[1].fd))
        o[1].close(); nul.close(); assertTrue("início: $pid", pid > 0)
        return ParcelFileDescriptor.AutoCloseInputStream(o[0]).use { String(it.readBytes()) }.also { NativeWall.waitFor(pid) }
    }

    @Test
    fun aProgramThatEscapesTheTranslatorStillCannotReadAnotherApp() {
        Log.i("QuilTeste", "barreira do kernel: versão ${NativeSpawn.barrier}, Linux ${System.getProperty("os.version")}")
        assumeTrue("este kernel não tem a barreira (versão ${NativeSpawn.barrier})", NativeSpawn.walled)
        theirs.parentFile!!.mkdirs(); theirs.writeText("DADO-DO-OUTRO"); val me = android.os.Process.myPid(); val mine = TermuxInternal.paths(c, id).base
        val script = "cat ${theirs.path}; echo x > ${theirs.path}; ls ${c.dataDir}/databases; ls ${c.filesDir}/apps; cat ${c.dataDir}/shared_prefs/*; (cat < /proc/$me/environ > /dev/null) && echo AMBIENTE; ls /proc/$me/fd | head -n 2; " +
            "(exec 3< /dev/binder) && echo BINDER; echo meu > ${mine.path}/meu.txt && mv ${mine.path}/meu.txt ${mine.path}/home/meu2.txt && cat ${mine.path}/home/meu2.txt; ls /system/bin/sh"
        val open = escaped(script, walled = false); Log.i("QuilTeste", "sem a barreira: ${open.take(300)}"); assertTrue("sem a barreira o programa lê (senão o teste não prova nada): $open", "DADO-DO-OUTRO" in open && "quil.db" in open)
        theirs.writeText("DADO-DO-OUTRO"); val shut = escaped(script, walled = true); Log.i("QuilTeste", "com a barreira: ${shut.take(1500)}")
        for (s in listOf("DADO-DO-OUTRO", "AMBIENTE", "BINDER", "<map>", other)) assertFalse("$s em: $shut", shut.lines().any { s in it && "ermission denied" !in it && "can't" !in it })
        assertEquals("nem escreve", "DADO-DO-OUTRO", theirs.readText()); assertTrue("o que é dele funciona, inclusive mover entre pastas: $shut", shut.lines().any { it == "meu" }); assertTrue(shut, "/system/bin/sh" in shut)
        // o caminho normal, com o proot no meio, dentro da mesma barreira
        val r = linux("cat ${theirs.path} 2>&1; mkdir -p a b && echo certo > a/x && mv a/x b/y && ln b/y b/z; cat b/z; ls /dev/binder 2>&1 | head -n 1"); val out = String(r.stdout)
        assertTrue("$out ${String(r.stderr)}", "certo" in out && "DADO-DO-OUTRO" !in out); assertEquals("kernel", TermuxInternal.status(c, id).getString("barrier"))
    }

    @Test
    fun theEmergencyStopReachesAProgramThatLeftTheGroup() {
        val f = File(TermuxInternal.current(c, id).home, "vivo.txt") // o que os programas veem como /quil/vivo.txt
        val t = thread { runCatching { linux("(setsid setsid bash -c 'while :; do date +%s%N > /quil/vivo.txt; sleep 0.1; done' </dev/null >/dev/null 2>&1 &); sleep 100") } }
        val end = SystemClock.elapsedRealtime() + 30_000; while (f.length() == 0L) { assertTrue("o programa não começou", SystemClock.elapsedRealtime() < end); Thread.sleep(100) }
        val a = f.readText(); Thread.sleep(600); assertNotEquals("está vivo", a, f.readText())
        val n = runBlocking { EmergencyStop.stop(c, id) }; assertTrue("programas parados: $n", n >= 1); Thread.sleep(700); val b = f.readText(); Thread.sleep(1_200); assertEquals("continuou gravando depois da parada", b, f.readText())
        t.join(10_000); assertTrue(ProcessRegistry.list(id).isEmpty())
    }

    @Test
    fun whatEveryAppSharesIsReadOnlyToTheProgramsOfAnyApp() {
        assumeTrue(NativeSpawn.walled); val tool = File(LinuxBase.tools(c), "bin/pkg"); val before = tool.readBytes()
        val out = escaped("head -c 2 ${tool.path}; echo; echo rm > ${tool.path}; rm ${tool.path}; echo FIM", walled = true); assertTrue("ler funciona, trocar não: $out", out.startsWith("#!") && "FIM" in out && "ermission denied" in out); assertTrue("a ferramenta comum ficou igual", before.contentEquals(tool.readBytes()))
        // o Wine é um Linux comum a todos os apps: só o roteiro do próprio Quil grava nele
        val e = TermuxInternal.paths(c, id, "quil-windows"); val root = e.distro!!.root; val mine = !root.isDirectory
        try {
            File(root, "opt/quil").mkdirs(); val mark = File(root, "opt/quil/teste-${id}"); mark.writeText("ORIGINAL"); val script = "cat ${mark.path}; echo; echo TROCADO > ${mark.path}; ls ${root.path} > /dev/null && echo LISTA"
            val shut = escaped(script, true, e); Log.i("QuilTeste", "motor comum: $shut"); assertTrue(shut, "ORIGINAL" in shut && "LISTA" in shut); assertEquals("ORIGINAL", mark.readText())
            e.maintain = true; escaped(script, true, e); assertEquals("o próprio Quil, ao preparar o motor", "TROCADO", mark.readText().trim()); mark.delete()
        } finally { if (mine) TermuxInternal.deleteTree(e.distro!!.dir) }
    }

    @Test
    fun programsOfTheSameAppStillWorkTogetherAndTheBarrierEndsWithThem() {
        assumeTrue(NativeSpawn.walled); val t = thread { runCatching { linux("python3 -V >/dev/null 2>&1; sleep 77 & echo \$! > /quil/pid.txt; exec 3<>/dev/null; while [ -e /quil/pid.txt ]; do sleep 0.1; done") } }
        val f = File(TermuxInternal.current(c, id).home, "pid.txt"); val end = SystemClock.elapsedRealtime() + 30_000; while (f.length() == 0L && SystemClock.elapsedRealtime() < end) Thread.sleep(100)
        assertTrue("a barreira está aberta", NativeWall.count >= 1); val me = android.os.Process.myPid()
        val r = String(linux("p=\$(cat /quil/pid.txt); tr '\\0' ' ' < /proc/\$p/cmdline; readlink /proc/\$p/cwd >/dev/null && echo VE; kill \$p && echo MATOU; kill -0 $me 2>/dev/null && echo ALCANCA-O-QUIL; ls /proc/$me/cmdline 2>/dev/null; rm /quil/pid.txt").stdout)
        Log.i("QuilTeste", "dois programas do mesmo app: $r"); assertTrue("outro programa do mesmo app: $r", "sleep 77" in r && "VE" in r && "MATOU" in r); assertFalse("o Quil fica fora do alcance: $r", "ALCANCA" in r || "/proc/$me" in r)
        t.join(20_000); val stop = SystemClock.elapsedRealtime() + 5_000; while (NativeWall.count > 0 && SystemClock.elapsedRealtime() < stop) Thread.sleep(50); assertEquals("a barreira fecha com o último programa", 0, NativeWall.count)
        val ms = (1..5).map { linux("true").ms }.sorted()[2]; Log.i("QuilTeste", "comando vazio com a barreira: mediana $ms ms")
    }

    @Test
    fun aProgramThatMultipliesIsStoppedAndTheQuilGoesOn() {
        val t0 = SystemClock.elapsedRealtime(); val r = linux("for i in \$(seq 1 3000); do sleep 100 & done 2>/dev/null; echo PASSOU"); val err = String(r.stderr)
        Log.i("QuilTeste", "multiplicação: código ${r.code} em ${SystemClock.elapsedRealtime() - t0} ms; $err"); assertEquals("código de quem foi encerrado", 137, r.code); assertFalse("PASSOU" in String(r.stdout)); assertTrue(err, "passou de 1000 processos" in err)
        Thread.sleep(500); val left = File("/proc").listFiles().orEmpty().count { d -> d.name.all(Char::isDigit) && runCatching { File(d, "cmdline").readText().startsWith("sleep") }.getOrDefault(false) }; assertEquals("nenhum ficou para trás", 0, left)
        assertEquals("o app continua podendo usar o Linux", "ok", String(linux("echo ok").stdout).trim())
    }

    /** AD-12: o servidor gráfico alcança a GPU de dentro da barreira dele, e termina com o último programa que o usa. */
    @Test
    fun theGpuServerDrawsInsideItsOwnBarrier() {
        val p = TermuxInternal.current(c, id); assumeTrue(LinuxGpu.available(c) && p.distro != null)
        var why = ""; val a = LinuxGpu.lease(c, p) { why = it }
        if (a == null) { // driver sem o que o servidor pede (Android 9 do emulador): recusa com o motivo e nada fica ligado, e o programa desenha pelo processador
            Log.i("QuilTeste", "sem GPU no Linux: $why"); assertTrue(why, "EGL_KHR_create_context" in LinuxGpu.log(p) && "driver de vídeo" in why); assertEquals(0, LinuxGpu.count); return
        }
        val b = LinuxGpu.lease(c, p) { why = it }!!; assertEquals(1, LinuxGpu.count)
        val s = android.net.LocalSocket(); s.connect(android.net.LocalSocketAddress(File(p.short, "run/gpu/s").path, android.net.LocalSocketAddress.Namespace.FILESYSTEM)); s.soTimeout = 20_000
        fun send(cmd: Int, data: ByteArray, size: Int) { val o = java.nio.ByteBuffer.allocate(8 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(size).putInt(cmd).put(data); s.outputStream.write(o.array()) }
        val name = "teste\u0000".toByteArray(); send(8, name, name.size); send(1, ByteArray(0), 0) // cria o contexto na GPU e pede as capacidades dela
        val head = ByteArray(8); val n = runCatching { java.io.DataInputStream(s.inputStream).readFully(head); 8 }.getOrDefault(0); s.close()
        assertEquals("a GPU respondeu: ${LinuxGpu.log(p)}", 8, n); assertTrue(head.any { it.toInt() != 0 })
        a.close(); assertEquals(1, LinuxGpu.count); b.close(); assertEquals(0, LinuxGpu.count)
    }

    @Test
    fun choosingAFileNeverRunsIt() {
        val dir = File(c.cacheDir, "escolha").apply { mkdirs() }; val mark = File(dir, "rodou.txt")
        try {
            val files = mapOf("instalar.sh" to "echo sim > ${mark.path}\n", "tarefa.bat" to "echo sim > rodou.txt\r\n", "programa.py" to "open('${mark.path}','w').write('sim')\n", "pagina.html" to "<!doctype html><title>x</title><script>document.title='rodou';fetch('http://127.0.0.1:1')</script>")
                .map { (n, t) -> File(dir, n).apply { writeText(t) } } + File(dir, "janela.exe").apply { InstrumentationRegistry.getInstrumentation().context.assets.open("programas/" + InstrumentationRegistry.getInstrumentation().context.assets.list("programas")!!.first { it.endsWith(".exe") }).use { i -> outputStream().use(i::copyTo) } }
            val apps = File(c.filesDir, "apps").list().orEmpty().size
            for (f in files) { val s = runBlocking { quil.container.stager.stageOwnFile(f, f.name) }; assertTrue("${f.name}: a pessoa ainda decide", s.request.toString().isNotBlank()) }
            Thread.sleep(1_500); assertFalse("algo rodou ao escolher", mark.exists()); assertTrue(ProcessRegistry.list().none { it.kind != "nexus-tool" && it.startedAt > System.currentTimeMillis() - 60_000 }); assertEquals(apps, File(c.filesDir, "apps").list().orEmpty().size)
        } finally { dir.wipe() }
    }
}
