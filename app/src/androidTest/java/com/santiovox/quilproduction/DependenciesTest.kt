package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.TermuxInternal
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * V5 H05 — gerenciador universal de dependências (Quil.packages.inventory/lock/verify/restore/conflicts/licenses/cache),
 * com Python, Node e pacotes de verdade no Linux nativo (precisa de internet para a primeira instalação; o resto da
 * restauração é offline). O critério de aceite da matriz:
 *   dois apps instalam versões diferentes do mesmo pacote; remove um; restaura o outro offline; recusa hash errado e
 *   ABI errada; a falha volta à versão anterior; nada é instalado escondido.
 */
@RunWith(AndroidJUnit4::class)
class DependenciesTest {
    private val quil = QuilHarness()

    @Before
    fun setUp() = quil.trusted(true)

    @After
    fun tearDown() = quil.cleanUp()

    /** Roda o corpo JS (com os ajudantes do PRELUDE) respondendo "sim" às confirmações do Quil. */
    private fun QuilHarness.Session.go(key: String, body: String, timeoutMs: Long = 25 * 60_000L): JSONObject =
        jsConfirming(key, PRELUDE + body, timeoutMs)

    private fun strings(a: JSONArray?): List<String> = (0 until (a?.length() ?: 0)).map { a!!.getString(it) }

    private fun literal(s: String): String = JSONObject.quote(s)

    /** Só o necessário para o teste, pelos nomes que os apps do Termux usam. */
    private fun lean(s: QuilHarness.Session, key: String, packages: String = "python nodejs-lts npm") {
        val script = "out=\$(pkg install -y $packages 2>&1); rc=\$?; printf '%s\\n' \"\$out\" | tail -n 4; node -v; exit \$rc"
        val r = s.go(
            key,
            "const r = await Quil.termux.run('bash', ['-c', " + literal(script) + "], { network: true, timeout: 1500000 });" +
                "return { code: r.exitCode, out: (r.stdout || '').slice(-400), err: (r.stderr || '').slice(-300) };",
        )
        assertEquals(r.toString(), 0, r.getInt("code"))
    }

    @Test
    fun twoAppsKeepTheirOwnVersionsAndTheSurvivorRestoresOffline() {
        assumeTrue(TermuxInternal.available(quil.context))
        val perms = listOf("termux", "network.internet")

        // ---- app A: six 1.16.0 (pip) e is-number 7.0.0 (npm)
        val a = quil.install("DepsA", perms)
        var s = quil.open(a)
        lean(s, "leanA")
        val ra = s.go(
            "a1",
            "await need(Quil.packages.install(['six==1.16.0'], { manager: 'pip', timeout: 1200000 }));" +
                "await need(Quil.packages.install(['is-number@7.0.0'], { manager: 'npm', timeout: 1200000 }));" +
                "const lock = await Quil.packages.lock();" +
                "const v = await Quil.packages.verify(lock);" +
                "return { six: (await py()).o, num: (await nd()).o, v: v.ok, lock: JSON.stringify(lock), keys: lock.entries.map((e) => e.manager + ':' + e.name + '@' + e.version), warnings: lock.warnings };",
        )
        assertEquals("1.16.0", ra.getString("six"))
        assertEquals("7.0.0", ra.getString("num"))
        assertTrue(ra.toString(), ra.getBoolean("v"))
        val keysA = strings(ra.getJSONArray("keys"))
        assertTrue(keysA.toString(), "pip:six@1.16.0" in keysA && "npm:is-number@7.0.0" in keysA)
        assertTrue("o python instalado pelo app entra no lock como pacote do app: $keysA", keysA.any { it.startsWith("apk:python3@") })
        assertFalse("o que veio de fábrica não entra no lock: $keysA", keysA.any { it.startsWith("apk:bash@") || it.startsWith("apk:musl@") })
        val lockA = ra.getString("lock")
        assertEquals(ra.toString(), 0, ra.getJSONArray("warnings").length())
        s.close()

        // ---- app B: OUTRAS versões dos mesmos pacotes (six 1.17.0, is-number 6.0.0)
        val b = quil.install("DepsB", perms)
        s = quil.open(b)
        lean(s, "leanB")
        val rb = s.go(
            "b1",
            "await need(Quil.packages.install(['six==1.17.0'], { manager: 'pip', timeout: 1200000 }));" +
                "await need(Quil.packages.install(['is-number@6.0.0'], { manager: 'npm', timeout: 1200000 }));" +
                "const lock = await Quil.packages.lock();" +
                "const inv = await Quil.packages.inventory();" +
                "const drift = await Quil.packages.verify(JSON.parse(" + literal(lockA) + "));" +
                "const by = (m, n) => inv.entries.find((e) => e.manager === m && e.name === n);" +
                "return { six: (await py()).o, num: (await nd()).o, lock: JSON.stringify(lock), totals: inv.totals, bashLayer: by('apk', 'bash') && by('apk', 'bash').layer, pythonLayer: by('apk', 'python3') && by('apk', 'python3').layer," +
                "  driftCodes: drift.problems.map((p) => p.code + ':' + p.name), sixLicense: by('pip', 'six').license, sixClass: by('pip', 'six').licenseClass };",
        )
        assertEquals("1.17.0", rb.getString("six"))
        assertEquals("6.0.0", rb.getString("num"))
        assertEquals("a base tem linha de base", "base", rb.getString("bashLayer"))
        assertEquals("python foi instalado depois", "app", rb.getString("pythonLayer"))
        assertEquals("MIT", rb.getString("sixLicense"))
        assertEquals("permissive", rb.getString("sixClass"))
        val drift = strings(rb.getJSONArray("driftCodes"))
        assertTrue("o lock do app A não vale para o B: $drift", "drift:six" in drift && "drift:is-number" in drift)
        val lockB = rb.getString("lock")
        assertNotEquals(lockA, lockB)
        s.close()

        // ---- remove o app A inteiro: o B não pode sentir (nada é compartilhado)
        val dirA = File(quil.context.filesDir, "termux/apps/${a.id}")
        val dirB = File(quil.context.filesDir, "termux/apps/${b.id}")
        assertTrue(dirA.exists() && dirB.exists())
        runBlocking {
            AppCleanup.onRemove(quil.context, a.id)
            quil.container.repository.remove(a.id)
        }
        quil.installedIds().remove(a.id)
        assertFalse("o Linux do app removido sumiu", dirA.exists())
        assertTrue("o Linux do outro app continua", dirB.exists())

        // ---- B perde o ambiente (apagado à mão) e restaura OFFLINE a partir do depósito do próprio app
        s = quil.open(quil.app(b.id))
        val rr = s.go(
            "b2",
            "const gone = await sh('rm -rf \"@HOME/quil/@1/venv\" \"@HOME/quil/@1/node/node_modules\"', [id]);" +
                "const lost = { six: (await py()).c, num: (await nd()).c };" +
                "const lock = JSON.parse(" + literal(lockB) + ");" +
                "const t = Date.now();" +
                "const res = await Quil.packages.restore(lock, { offline: true });" +
                // a internet fica realmente fora durante o modo offline, mesmo com a permissão de rede em Permitir
                "const off = await Quil.termux.run('curl', ['-sS', '-m', '8', '-o', '/dev/null', '-w', '%{http_code}', 'https://example.com'], { offline: true });" +
                "const on = await Quil.termux.run('curl', ['-sS', '-m', '20', '-o', '/dev/null', '-w', '%{http_code}', 'https://example.com'], { network: true });" +
                "return { lost, ok: res.ok, applied: res.applied, problems: res.problems, ms: Date.now() - t, six: (await py()).o, num: (await nd()).o, offCode: off.exitCode, offOut: off.stdout, onCode: on.exitCode, onOut: on.stdout };",
        )
        val lost = rr.getJSONObject("lost")
        assertNotEquals("o ambiente tinha sumido de verdade", 0, lost.getInt("six"))
        assertNotEquals(0, lost.getInt("num"))
        assertTrue(rr.toString(), rr.getBoolean("ok"))
        assertEquals("a versão do B volta, não a do A", "1.17.0", rr.getString("six"))
        assertEquals("6.0.0", rr.getString("num"))
        assertNotEquals("sem rede no modo offline (curl falha)", 0, rr.getInt("offCode"))
        assertEquals("com rede, o mesmo curl funciona", "200", rr.getString("onOut"))

        // ---- recusas: hash errado, ABI errada, política de licença, lock adulterado — e a falha volta à versão anterior
        val rj = s.go(
            "b3",
            "const lock = JSON.parse(" + literal(lockB) + ");" +
                "const out = {};" +
                "const clone = (o) => JSON.parse(JSON.stringify(o));" +
                "const tryRestore = async (name, l, o) => { try { await Quil.packages.restore(l, o); out[name] = 'NAO FALHOU'; } catch (e) { out[name] = slim(e); } };" +
                // lock com a roda errada mas digest coerente: só o depósito pode pegar
                "const bad = clone(lock); const bp = bad.entries.find((e) => e.manager === 'pip'); bp.artifact.sha256 = '0'.repeat(64); bad.digest = await digestOf(bad);" +
                "await tryRestore('hash', bad, { offline: true });" +
                "out.afterHash = (await py()).o;" +
                // digest adulterado
                "const tam = clone(lock); tam.entries.find((e) => e.manager === 'pip').version = '9.9.9';" +
                "await tryRestore('tampered', tam, { offline: true });" +
                // ABI: roda compilada para outro Python
                "const abi = clone(lock); const ap = abi.entries.find((e) => e.manager === 'pip'); ap.artifact.pure = false; abi.engine.pythonAbi = 'cp313'; abi.digest = await digestOf(abi);" +
                "await tryRestore('abi', abi, { offline: true });" +
                // política de licença
                "await tryRestore('license', lock, { offline: true, policy: { deny: ['permissive'] } });" +
                // falha no meio: roda com o hash certo e conteúdo corrompido
                "await sh('printf \"isto nao e um zip\" > \"@HOME/quil/@1/store/pip/fake-1.0-py3-none-any.whl\"', [id]);" +
                "const fsha = (await sh('sha256sum \"@HOME/quil/@1/store/pip/fake-1.0-py3-none-any.whl\" | cut -d\" \" -f1', [id])).o.trim();" +
                "const inj = clone(lock); inj.entries.push({ manager: 'pip', name: 'fake', version: '1.0', artifact: { file: 'fake-1.0-py3-none-any.whl', sha256: fsha, pure: true } }); inj.digest = await digestOf(inj);" +
                "await tryRestore('inject', inj, { offline: true });" +
                "out.afterInject = (await py()).o; out.numAfter = (await nd()).o;" +
                "out.leftovers = (await sh('ls \"@HOME/quil/@1\" | tr \"\\\\n\" \" \"', [id])).o;" +
                "await sh('rm -f \"@HOME/quil/@1/store/pip/fake-1.0-py3-none-any.whl\"', [id]);" +
                "return out;",
        )
        assertEquals("hash_mismatch", rj.getJSONObject("hash").getString("code"))
        assertTrue("a falha restaura o ambiente anterior", rj.getJSONObject("hash").getBoolean("rolledBack"))
        assertEquals("1.17.0", rj.getString("afterHash"))
        assertEquals("lock_tampered", rj.getJSONObject("tampered").getString("code"))
        assertEquals("abi_mismatch", rj.getJSONObject("abi").getString("code"))
        assertEquals("license_denied", rj.getJSONObject("license").getString("code"))
        assertEquals(rj.toString(), "restore_failed", rj.getJSONObject("inject").getString("code"))
        assertTrue(rj.getJSONObject("inject").getBoolean("rolledBack"))
        assertEquals("a versão anterior continua depois da falha", "1.17.0", rj.getString("afterInject"))
        assertEquals("6.0.0", rj.getString("numAfter"))
        val leftovers = rj.getString("leftovers")
        assertFalse("sem sobras de restauração: $leftovers", leftovers.contains("anterior") || leftovers.contains("pending") || leftovers.contains("restore."))

        // ---- depósito e cache: limpar, ver o modo offline recusar e o modo online baixar exigindo o hash do lock
        val rc = s.go(
            "b4",
            "const lock = JSON.parse(" + literal(lockB) + ");" +
                "const out = {};" +
                "out.usage = await Quil.packages.cache.usage();" +
                "out.cleaned = await Quil.packages.cache.clean({ store: true, pip: true, npm: true });" +
                "try { await Quil.packages.restore(lock, { offline: true }); out.off = 'NAO FALHOU'; } catch (e) { out.off = slim(e); }" +
                "out.stillSix = (await py()).o; out.stillNum = (await nd()).o;" +
                "const on = await Quil.packages.restore(lock, { offline: false });" +
                "out.on = { ok: on.ok, applied: on.applied }; out.sixOn = (await py()).o; out.numOn = (await nd()).o;" +
                "const conflicts = await Quil.packages.conflicts(); out.conflicts = conflicts.ok;" +
                "const lic = await Quil.packages.licenses(); out.lic = { total: lic.total, copyleft: lic.copyleft.length, unknown: lic.unknown.length };" +
                // a versão exata do sistema que o repositório não oferece mais
                "const sysBad = JSON.parse(JSON.stringify(lock)); const pk = sysBad.entries.find((e) => e.manager === 'apk' && e.name === 'python3'); pk.version = '0.0.1'; sysBad.digest = await digestOf(sysBad);" +
                "try { await Quil.packages.restore(sysBad, { offline: false }); out.sys = 'NAO FALHOU'; } catch (e) { out.sys = slim(e); }" +
                "return out;",
        )
        assertEquals("o modo offline recusa quando o cache foi limpo", "artifact_missing", rc.getJSONObject("off").getString("code"))
        assertEquals("1.17.0", rc.getString("stillSix"))
        assertEquals("6.0.0", rc.getString("stillNum"))
        assertTrue(rc.toString(), rc.getJSONObject("on").getBoolean("ok"))
        assertEquals("1.17.0", rc.getString("sixOn"))
        assertEquals("6.0.0", rc.getString("numOn"))
        assertTrue("sem conflitos no ambiente restaurado", rc.getBoolean("conflicts"))
        assertTrue(rc.getJSONObject("lic").toString(), rc.getJSONObject("lic").getInt("total") > 50)
        assertEquals(rc.toString(), "version_unavailable", rc.getJSONObject("sys").getString("code"))
        assertFalse(rc.getJSONObject("usage").getBoolean("shared"))
    }

    @Test
    fun signaturesAreCheckedWhereTheEcosystemOffersThem() {
        assumeTrue(TermuxInternal.available(quil.context))
        val app = quil.install("Assinaturas", listOf("termux", "network.internet"))
        val s = quil.open(app)
        lean(s, "leanS", "nodejs-lts npm")
        val r = s.go(
            "sig1",
            "await need(Quil.packages.install(['is-number@7.0.0'], { manager: 'npm', timeout: 1200000 }));" +
                "const out = {};" +
                "out.good = await Quil.packages.signatures();" +
                "const lock = await Quil.packages.lock();" +
                "out.cleanVerify = await Quil.packages.verify(lock);" +
                // a integridade registrada (lock do projeto e lock oculto de node_modules, que é o que o npm lê) não bate mais com a assinatura do registro
                "out.tamper = await sh('sed -i -E \\'s/(\"integrity\": \"sha512-).{8}/\\\\1AAAAAAAA/\\' \"@HOME/quil/@1/node/package-lock.json\" \"@HOME/quil/@1/node/node_modules/.package-lock.json\"; grep -c AAAAAAAA \"@HOME/quil/@1/node/package-lock.json\" \"@HOME/quil/@1/node/node_modules/.package-lock.json\"', [id]);" +
                "out.bad = await Quil.packages.signatures();" +
                "out.verify = await Quil.packages.verify(lock);" +
                "return out;",
        )
        val good = r.getJSONObject("good")
        assertEquals(good.toString(), "verified", good.getJSONObject("npm").getString("status"))
        assertTrue(good.toString(), good.getJSONObject("npm").getInt("verified") >= 1)
        assertEquals("signed-index", good.getJSONObject("apk").getString("status"))
        assertEquals("unavailable", good.getJSONObject("pip").getString("status"))
        assertTrue(good.getBoolean("ok"))
        // duas camadas, dois guardas: a assinatura do registro vale para nome@versão:integridade do REGISTRO (o npm não relê os bytes
        // locais), então quem pega a adulteração local é o hash do lock; a conferência do lock tem de acusar o pacote alterado
        assertTrue("antes de adulterar, o lock confere: " + r.getJSONObject("cleanVerify"), r.getJSONObject("cleanVerify").getBoolean("ok"))
        val verify = r.getJSONObject("verify")
        assertFalse("o lock acusa a integridade adulterada: $verify", verify.getBoolean("ok"))
        val problems = verify.getJSONArray("problems")
        val mismatch = (0 until problems.length()).map { problems.getJSONObject(it) }.any { it.getString("code") == "hash_mismatch" && it.getString("manager") == "npm" }
        assertTrue("hash_mismatch do npm em $verify", mismatch)
    }

    companion object {
        /** Ajudantes do corpo JS. "@" vira "$" (o Kotlin não deixa escrever "$" à vontade em texto cru). */
        private val PRELUDE = """
            const S = (s) => s.split('@').join(String.fromCharCode(36));
            const sh = async (s, a, o) => { const x = await Quil.linux.exec(S(s), Object.assign({ timeout: 600000, args: a || [] }, o)); return { c: x.exitCode, o: ((x.stdout || '') + (x.stderr || '')).trim().slice(-1500) }; };
            const need = async (p) => { const r = await p; if (!r.ok) throw new Error('falhou: ' + JSON.stringify(r).slice(0, 700)); return r; };
            const id = (await Quil.app.info()).id;
            const slim = (e) => ({ code: e && e.code, message: String((e && e.message) || e).slice(0, 500), rolledBack: !!(e && e.rolledBack) });
            const py = () => sh('"@HOME/quil/@1/venv/bin/python" -c "import six; print(six.__version__)"', [id]);
            const nd = () => sh('node -p "require(\'@HOME/quil/@1/node/node_modules/is-number/package.json\').version"', [id]);
            const digestOf = async (l) => {
              const canon = (v) => Array.isArray(v) ? '[' + v.map(canon).join(',') + ']' : (v && typeof v === 'object') ? '{' + Object.keys(v).sort().filter((k) => v[k] !== undefined).map((k) => JSON.stringify(k) + ':' + canon(v[k])).join(',') + '}' : JSON.stringify(v === undefined ? null : v);
              const body = { format: l.format, engine: l.engine, entries: l.entries, npm: l.npm || null };
              const buf = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(canon(body)));
              return 'sha256:' + Array.from(new Uint8Array(buf)).map((b) => ('0' + b.toString(16)).slice(-2)).join('');
            };
        """.trimIndent() + "\n"
    }
}
