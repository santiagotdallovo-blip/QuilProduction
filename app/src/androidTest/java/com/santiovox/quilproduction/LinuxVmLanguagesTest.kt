package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Linguagens e gerenciador de dependências na MÁQUINA VIRTUAL (Alpine x86 sobre v86, permissão linux): o mesmo contrato do
 * Linux nativo, com apk no lugar do pkg. Lento de propósito (emulação de CPU): poucos programas, curtos.
 */
@RunWith(AndroidJUnit4::class)
class LinuxVmLanguagesTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun lit(s: String) = JSONObject.quote(s)

    @Test
    fun luaAndPerlRunInTheVirtualMachineAndApkPackagesRoundTrip() {
        val app = quil.install("MaquinaVirtual", listOf("linux", "network.internet"))
        val s = quil.open(app)
        val luaProgram = "local d = io.read('a'); io.write('args=' .. table.concat(arg, ',') .. ';stdin=' .. d:upper() .. '\\n'); io.stderr:write('erro-lua\\n'); os.exit(3)"
        val r = s.jsConfirming(
            "vm",
            "const out = {};" +
                "out.engine = await Quil.linux.engine();" +
                "const before = (await Quil.languages.list()).filter((l) => ['lua', 'perl', 'ruby', 'php', 'r', 'bash', 'python'].includes(l.id)).map((l) => l.id + ':' + l.supported + ':' + l.installed);" +
                "out.before = before;" +
                "let t = Date.now();" +
                "const a = await Quil.languages.run('lua', " + lit(luaProgram) + ", { args: ['um', 'dois'], stdin: 'hello', timeout: 600000 });" +
                "out.lua = { ok: a.ok, exitCode: a.exitCode, stdout: a.stdout, stderr: a.stderr.trim(), engine: a.engine, command: a.command, version: a.version, ms: Date.now() - t };" +
                "t = Date.now();" +
                "const p = await Quil.languages.run('perl', 'print \"perl-ok\\\\n\"; exit 2;', { timeout: 600000 });" +
                "out.perl = { ok: p.ok, exitCode: p.exitCode, stdout: p.stdout.trim(), version: p.version, ms: Date.now() - t };" +
                // limite de tempo e cancelamento na máquina virtual
                "const slow = await Quil.languages.run('lua', 'while true do end', { timeout: 4000 });" +
                "out.timeout = { timedOut: slow.timedOut, ok: slow.ok };" +
                "const ac = new AbortController(); setTimeout(() => ac.abort(), 2000);" +
                "const cut = await Quil.languages.run('lua', 'os.execute(\"sleep 60\")', { signal: ac.signal, timeout: 120000 });" +
                "out.cancel = { cancelled: cut.cancelled, ok: cut.ok };" +
                // dependências: inventário, lock, remoção e restauração do pacote apk
                "const inv = await Quil.packages.inventory({ managers: ['apk'] });" +
                "const lua54 = inv.entries.find((e) => e.name === 'lua5.4');" +
                "out.inv = { total: inv.totals, lua: lua54 && { version: lua54.version, layer: lua54.layer, license: lua54.license, direct: lua54.direct }, base: inv.entries.filter((e) => e.layer === 'base').length };" +
                "const lock = await Quil.packages.lock({ managers: ['apk'] });" +
                "out.lock = { format: lock.format, kind: lock.engine.kind, names: lock.entries.map((e) => e.name + '=' + e.version), warnings: lock.warnings };" +
                "out.verifyOk = (await Quil.packages.verify(lock)).ok;" +
                "await Quil.packages.remove(['lua5.4']);" +
                "const gone = await Quil.packages.verify(lock);" +
                "out.afterRemove = gone.problems.map((x) => x.code + ':' + x.name);" +
                "const res = await Quil.packages.restore(lock, { offline: false });" +
                "out.restore = { ok: res.ok, applied: res.applied };" +
                "out.verifyAfter = (await Quil.packages.verify(lock)).ok;" +
                "const again = await Quil.languages.run('lua', 'print(_VERSION)', {});" +
                "out.again = again.stdout.trim();" +
                "out.sig = await Quil.packages.signatures();" +
                "out.conflicts = (await Quil.packages.conflicts()).ok;" +
                "return out;",
            timeoutMs = 40 * 60_000L,
        )
        assertEquals("quil", r.getString("engine"))
        val lua = r.getJSONObject("lua")
        assertEquals(lua.toString(), "args=um,dois;stdin=HELLO\n", lua.getString("stdout"))
        assertEquals("erro-lua", lua.getString("stderr"))
        assertEquals(3, lua.getInt("exitCode"))
        assertEquals("quil", lua.getString("engine"))
        val perl = r.getJSONObject("perl")
        assertEquals(perl.toString(), "perl-ok", perl.getString("stdout"))
        assertEquals(2, perl.getInt("exitCode"))
        assertTrue(r.getJSONObject("timeout").getBoolean("timedOut"))
        assertTrue(r.getJSONObject("cancel").getBoolean("cancelled"))
        val inv = r.getJSONObject("inv")
        assertEquals(inv.toString(), "app", inv.getJSONObject("lua").getString("layer"))
        assertTrue("o inventário separa a imagem base do que o app instalou: $inv", inv.getInt("base") > 20)
        val lock = r.getJSONObject("lock")
        // o lock só leva o que o app instalou depois da imagem base (inclusive o que o apk puxa sozinho por install_if, como git-perl)
        val names = lock.getJSONArray("names").toString()
        assertTrue("o lock não leva a imagem base: $names", lock.getJSONArray("names").length() < inv.getJSONObject("total").getInt("apk") / 2)
        assertEquals("quil-lock/2", lock.getString("format"))
        assertEquals("quil", lock.getString("kind"))
        assertTrue(lock.toString(), lock.getJSONArray("names").toString().contains("lua5.4="))
        assertTrue(r.getBoolean("verifyOk"))
        assertTrue("remover o pacote aparece como ausente: ${r.getJSONArray("afterRemove")}", r.getJSONArray("afterRemove").toString().contains("missing:lua5.4"))
        assertTrue(r.getJSONObject("restore").toString(), r.getJSONObject("restore").getBoolean("ok"))
        assertTrue(r.getBoolean("verifyAfter"))
        assertTrue(r.getString("again").startsWith("Lua "))
        assertFalse(r.getJSONObject("sig").toString().isEmpty())
    }
}
