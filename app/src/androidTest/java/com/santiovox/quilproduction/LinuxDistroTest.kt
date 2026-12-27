package com.santiovox.quilproduction

import android.system.Os
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.wipe
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.GZIPOutputStream

/** Distribuições Linux completas dentro do Quil (M-07). Precisa de internet: baixa as imagens oficiais. */
@RunWith(AndroidJUnit4::class)
class LinuxDistroTest {
    private val quil = QuilHarness()

    @After fun clean() = quil.cleanUp()

    private fun app(name: String): QuilHarness.Session { quil.trusted(true); return quil.open(quil.install(name, listOf("termux", "network.internet"))) }

    @Test
    fun anImageIsExtractedWithoutLeavingItsFolder() {
        val dir = File(quil.context.cacheDir, "distro-teste").apply { wipe(); mkdirs() }; val mine = File(quil.context.filesDir, "nota-de-prova.txt").apply { writeText("minha") }
        try {
            fun image(name: String, build: (TarArchiveOutputStream) -> Unit) = File(dir, name).also { f -> TarArchiveOutputStream(GZIPOutputStream(f.outputStream())).use(build) }
            fun TarArchiveOutputStream.file(n: String, text: String, mode: Int = 420) { putArchiveEntry(TarArchiveEntry(n).apply { size = text.length.toLong(); this.mode = mode }); write(text.toByteArray()); closeArchiveEntry() }
            fun TarArchiveOutputStream.link(n: String, to: String, type: Byte = TarConstants.LF_SYMLINK) { putArchiveEntry(TarArchiveEntry(n, type).apply { linkName = to }); closeArchiveEntry() }
            val good = image("boa.tgz") { t ->
                t.putArchiveEntry(TarArchiveEntry("./usr/bin/")); t.closeArchiveEntry()
                t.link("./bin", "usr/bin"); t.file("./bin/ola", "#!/bin/sh\n", 493); t.link("./usr/bin/oi", "bin/ola", TarConstants.LF_LINK); t.file("./bin/grande", "x".repeat(70_000), 493); t.link("./usr/lib/outro", "bin/grande", TarConstants.LF_LINK)
                t.link("./fora", "/data/data/${quil.context.packageName}/files"); t.file("./fora/x.txt", "preso"); t.link("./etc/a", "../../../../fuga")
            }
            val root = File(dir, "raiz").apply { mkdirs() }
            LinuxDistro.extract(good, root, { false }, {})
            assertEquals("usr/bin", Os.readlink(File(root, "bin").path))
            assertEquals("#!/bin/sh\n", File(root, "usr/bin/ola").readText()); assertEquals("#!/bin/sh\n", File(root, "usr/bin/oi").readText()); assertTrue(File(root, "usr/bin/ola").canExecute())
            assertEquals("../../usr/bin/grande", Os.readlink(File(root, "usr/lib/outro").path)); assertEquals(70_000L, File(root, "usr/lib/outro").length())
            assertFalse("gravou fora da raiz por um link", File(quil.context.filesDir, "x.txt").exists())
            assertEquals("preso", File(root, "data/data/${quil.context.packageName}/files/x.txt").readText())
            val bad = image("ma.tgz") { t -> t.file("../fuga.txt", "x") }
            assertTrue(runCatching { LinuxDistro.extract(bad, File(dir, "r2").apply { mkdirs() }, { false }, {}) }.isFailure); assertFalse(File(dir, "fuga.txt").exists())
        } finally { dir.wipe() }
        assertEquals("limpar a imagem não passa pelo link que ela trouxe", "minha", mine.readText()); mine.delete()
    }

    @Test
    fun alpineInstallsRunsServesAndLeaves() {
        val s = app("Distro Alpine")
        val r = s.jsConfirming("alpine", """
            const phases = new Set(), t0 = Date.now();
            const a = await Quil.linux.distro('alpine', {onprogress: p => phases.add(p.phase)}), ready = Date.now() - t0;
            const os = (await a.sh('. /etc/os-release; echo "${'$'}ID"; id -u; pwd; cat /proc/loadavg | wc -l')).stdout.trim().split('\n');
            const out = [], pk = await a.install(['lua5.4'], {onoutput: t => out.push(t)});
            const lua = await a.run('lua5.4', ['-e', 'print(6*7)']);
            const missing = await a.run('nao-existe');
            await a.writeFile('~/x/y.txt', 'olá'); const back = new TextDecoder().decode(await a.readFile('/root/x/y.txt'));
            const off = await a.sh('wget -q -T 5 -O- http://example.com >/dev/null && echo saiu || echo preso', {offline: true});
            await a.services.start('web', 'while true; do echo vivo; sleep 1; done'); await new Promise(r => setTimeout(r, 1500));
            const log = await a.services.logs('web'), st = await a.services.status('web'); await a.services.stop('web');
            const term = await a.terminal(); let shown = ''; term.on('data', b => shown += new TextDecoder().decode(b)); await term.write('echo soma-$((20+22))\n');
            await new Promise(r => setTimeout(r, 2500)); await term.kill();
            const again = await Quil.linux.distro('alpine'), list = await Quil.linux.distro.list();
            const bytes = await a.usage(); await a.remove();
            return {ready, phases: [...phases], os, manager: a.manager, pk: pk.ok && out.length > 0, lua: lua.stdout.trim(), code: missing.exitCode, back, off: off.stdout.trim(), log: log.includes('vivo'), st: st.running,
              term: shown.includes('soma-42'), again: again.name, list: list.length, bytes, left: (await Quil.linux.distro.list()).length};
        """, 6 * 60_000)
        assertEquals(listOf("alpine", "0", "/root", "1"), r.getJSONArray("os").let { a -> List(a.length()) { a.getString(it) } }); assertEquals("apk", r.getString("manager")); assertTrue(r.getBoolean("pk")); assertEquals("42", r.getString("lua"))
        assertEquals(127, r.getInt("code")); assertEquals("olá", r.getString("back")); assertEquals("preso", r.getString("off")); assertTrue(r.getBoolean("log")); assertTrue(r.getBoolean("st"))
        assertTrue("terminal", r.getBoolean("term")); assertEquals(1, r.getInt("list")); assertEquals(0, r.getInt("left")); assertTrue(r.getLong("bytes") > 5_000_000)
        assertTrue(r.getJSONArray("phases").toString(), r.getJSONArray("phases").toString().let { "download" in it && "verify" in it })
    }

    /** O que o ambiente do Termux não faz: rodas glibc prontas do PyPI (numpy, onnxruntime) e apt de verdade. */
    @Test
    fun ubuntuRunsAptAndManylinuxWheels() {
        val s = app("Distro Ubuntu")
        val r = s.jsConfirming("ubuntu", """
            const t0 = Date.now(), u = await Quil.linux.distro('ubuntu'), ready = Date.now() - t0, clean = await u.usage();
            const os = (await u.sh('. /etc/os-release; echo "${'$'}VERSION_ID"; ldd --version | head -n 1')).stdout.trim().split('\n');
            const t1 = Date.now(); await u.install(['python3', 'python3-pip', 'python3-venv']); const apt = Date.now() - t1;
            const t2 = Date.now(), pip = await u.sh('python3 -m venv ~/v && ~/v/bin/pip install --no-input -q numpy onnxruntime 2>&1 | tail -n 5', {network: true, timeout: 900000}), pipMs = Date.now() - t2;
            const py = await u.run('/root/v/bin/python', ['-c', 'import numpy, onnxruntime; print(int(numpy.arange(10).dot(numpy.arange(10))), onnxruntime.__version__, onnxruntime.get_available_providers())'], {timeout: 120000});
            return {ready, clean, os, apt, pipMs, pip: pip.stdout.trim().slice(-600), py: py.stdout.trim(), err: py.stderr.slice(-800), bytes: await u.usage()};
        """, 20 * 60_000)
        assertEquals(r.toString(), "26.04", r.getJSONArray("os").getString(0)); assertTrue(r.toString(), r.getString("py").startsWith("285 "))
        assertTrue("a base do Ubuntu ocupa ${r.getLong("clean") / 1_000_000} MB", r.getLong("clean") < 300_000_000)
    }

    @Test
    fun withoutTrustedModeOrWithAWrongHashNothingIsInstalled() {
        val s = app("Distro recusas")
        quil.trusted(false)
        assertEquals("trusted_mode_off", s.js("return await Quil.linux.distro('alpine').then(() => 'ok', e => e.code)"))
        quil.trusted(true)
        assertEquals("bad_args", s.jsConfirming("sem hash", "return {c: await Quil.linux.distro('minha', {url: 'https://dl-cdn.alpinelinux.org/x.tar.gz'}).then(() => 'ok', e => e.code)}").getString("c"))
        val r = s.jsConfirming("hash errado", """
            const url = 'https://dl-cdn.alpinelinux.org/alpine/v3.25/releases/x86_64/alpine-minirootfs-3.25.1-x86_64.tar.gz';
            const c = await Quil.linux.distro('minha', {url, sha256: '0'.repeat(64)}).then(() => 'ok', e => e.code);
            const own = await Quil.linux.distro('minha', {url, sha256: 'b1382140c8e6c1b83d2aa7a1e2f1ea96d049110e9e75f79ea64af63ec0fa5a53'}).then(h => h.manager, e => e.code + ' ' + e.message);
            return {c, own, n: (await Quil.linux.distro.list()).length, av: (await Quil.linux.distro.available()).length};
        """, 5 * 60_000)
        assertEquals("checksum_mismatch", r.getString("c")); assertEquals("apk", r.getString("own")); assertEquals(1, r.getInt("n")); assertTrue(r.getInt("av") > 20)
    }
}
