package com.santiovox.quilproduction

import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.accounts.LoginAnswer
import com.santiovox.quilproduction.accounts.NewProfile
import com.santiovox.quilproduction.accounts.QuilProfiles
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.SafeRestore
import com.santiovox.quilproduction.runtime.WebData
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** AD-03: o que o navegador guarda e o trabalho de cada pessoa mudam de aparelho inteiros, ou não mudam. */
@RunWith(AndroidJUnit4::class)
class WebDataFlowTest {
    private val quil = QuilHarness()
    private val c get() = quil.context
    private val repo get() = quil.container.repository
    private val dir by lazy { File(c.cacheDir, "web-${System.nanoTime()}").apply { mkdirs() } }
    private val before = runCatching { QuilProfiles.list(QuilHarness().context).map { it.id } }.getOrDefault(emptyList())

    @After
    fun after() { dir.wipe(); quil.cleanUp(); QuilProfiles.list(c).filter { it.id !in before }.forEach { QuilProfiles.remove(c, it.id) } }

    private fun pack(a: AppEntity): Pair<File, Continuity.Packed> = runBlocking { Continuity.quiesce(c, a.id); val p = Continuity.pack(c, quil.app(a.id)); File(dir, "p-${System.nanoTime()}.quilcont").also { p.file.copyTo(it); p.file.delete() } to p }
    private fun install(f: File, over: AppEntity? = null): AppEntity = runBlocking {
        val s = quil.container.stager.stageOwnFile(f, "recebido.quilcont"); val i = s.incoming!!
        over?.let { Continuity.quiesce(c, it.id) }
        val r = if (over == null && i.local != null) Continuity.renamed(s.request, i) else s.request
        val e = repo.install(r, if (over == null) InstallMode.New else InstallMode.Update(over.id), emptySet()); quil.installedIds().add(e.id)
        Continuity.apply(c, e, i); quil.app(e.id)
    }

    /** Um pouco de cada coisa que cabe no navegador, com os casos que costumam se perder. */
    private val fill = """
        localStorage.setItem('tema', 'escuro'); localStorage.setItem('acentos ção\n"', '\u0000\ud83d\ude00'); document.cookie = 'visto=sim; path=/; max-age=9999999';
        const open = (n, v, up) => new Promise((ok, no) => { const r = indexedDB.open(n, v); r.onupgradeneeded = () => up(r.result); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
        const done = t => new Promise((ok, no) => { t.oncomplete = ok; t.onerror = t.onabort = () => no(t.error); });
        const db = await open('jogo', 7, d => { const s = d.createObjectStore('fases', { keyPath: 'id', autoIncrement: true }); s.createIndex('por_nome', 'nome', { unique: true }); s.createIndex('tags', 'tags', { multiEntry: true }); d.createObjectStore('soltos'); d.createObjectStore('vazio'); });
        const big = new Uint8Array(1500000); for (let i = 0; i < big.length; i++) big[i] = i * 31 >> 3;
        const loop = { nome: 'ciclo', eu: null, mapa: new Map([['a', new Set([1, 2n, 'três'])]]), dia: new Date(86400000), re: /x+/gi, nada: undefined, nan: NaN, menosZero: -0, inf: -Infinity, buraco: [1, , 3] }; loop.eu = loop; loop.mesmo = loop.mapa;
        let t = db.transaction(['fases', 'soltos'], 'readwrite');
        t.objectStore('fases').add({ nome: 'um', tags: ['x', 'y'], foto: new Blob([big], { type: 'image/png' }), pequeno: new File(['oi'], 'oi.txt', { type: 'text/plain', lastModified: 5 }) });
        t.objectStore('fases').add({ nome: 'dois', tags: ['y'], dados: new Float64Array([1.5, NaN]), cru: big.buffer });
        t.objectStore('soltos').put(loop, 'texto'); t.objectStore('soltos').put('chave composta', [1, new Date(5), 'z']); for (let i = 0; i < 900; i++) t.objectStore('soltos').put({ i, x: 'y'.repeat(i % 90) }, i);
        await done(t); db.close();
        const root = await navigator.storage.getDirectory(), pasta = await root.getDirectoryHandle('salvos', { create: true }); await root.getDirectoryHandle('vazia', { create: true });
        const h = await pasta.getFileHandle('fase 1.bin', { create: true }), w = await h.createWritable(); await w.write(big); await w.close();
        const k = await caches.open('v1'); await k.put('/imagens/a.txt', new Response('do cache', { headers: { 'content-type': 'text/plain', 'x-meu': '1' } }));
        return 1"""

    private val check = """
        const open = n => new Promise((ok, no) => { const r = indexedDB.open(n); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); }), get = r => new Promise((ok, no) => { r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
        const same = (u) => { u = new Uint8Array(u); if (u.length !== 1500000) return false; for (let i = 0; i < u.length; i++) if (u[i] !== (i * 31 >> 3 & 255)) return false; return true; };
        const o = {}, db = await open('jogo'); o.versao = db.version; o.lojas = Array.from(db.objectStoreNames).join();
        const f = db.transaction('fases').objectStore('fases'), um = await get(f.index('por_nome').get('um')), dois = await get(db.transaction('fases').objectStore('fases').get(2));
        o.tags = await get(db.transaction('fases').objectStore('fases').index('tags').count('y')); o.foto = um.foto.type === 'image/png' && same(await um.foto.arrayBuffer()); o.arquivo = um.pequeno.name + um.pequeno.lastModified + await um.pequeno.text();
        o.cru = same(dois.cru); o.dados = dois.dados instanceof Float64Array && dois.dados[0] === 1.5 && Number.isNaN(dois.dados[1]);
        const s = db.transaction('soltos').objectStore('soltos'), x = await get(s.get('texto')); o.composta = await get(db.transaction('soltos').objectStore('soltos').get([1, new Date(5), 'z'])); o.quantos = await get(db.transaction('soltos').objectStore('soltos').count());
        o.ciclo = x.eu === x && x.mesmo === x.mapa && x.mapa.get('a').has(2n) && x.mapa.get('a').has('três') && x.dia.getTime() === 86400000 && x.re.source === 'x+' && x.re.flags === 'gi' && 'nada' in x && x.nada === undefined && Number.isNaN(x.nan) && Object.is(x.menosZero, -0) && x.inf === -Infinity && !(1 in x.buraco) && x.buraco.length === 3;
        const novo = await get(db.transaction('fases', 'readwrite').objectStore('fases').add({ nome: 'tres', tags: [] })); o.proximo = novo; db.close();
        o.tema = localStorage.getItem('tema'); o.estranho = localStorage.getItem('acentos ção\n"') === '\u0000\ud83d\ude00'; o.chaves = localStorage.length; o.cookie = document.cookie;
        const root = await navigator.storage.getDirectory(); o.opfs = same(await (await (await (await root.getDirectoryHandle('salvos')).getFileHandle('fase 1.bin')).getFile()).arrayBuffer()); o.vazia = (await root.getDirectoryHandle('vazia')).kind;
        const r = await (await caches.open('v1')).match('/imagens/a.txt'); o.cache = r && await r.text() + r.headers.get('x-meu'); return o"""

    private fun assertAll(s: QuilHarness.Session) {
        val o = s.obj(check)
        val want = JSONObject().put("versao", 7).put("lojas", "fases,soltos,vazio").put("tags", 2).put("foto", true).put("arquivo", "oi.txt5oi").put("cru", true).put("dados", true).put("composta", "chave composta").put("quantos", 902).put("ciclo", true)
            .put("proximo", 3).put("tema", "escuro").put("estranho", true).put("cookie", "visto=sim").put("opfs", true).put("vazia", "directory").put("cache", "do cache1")
        for (k in want.keys()) assertEquals("$k em $o", want.get(k).toString(), o.opt(k)?.toString())
    }

    @Test
    fun everythingTheBrowserKeepsTravelsAndMatches() {
        val a = quil.install("Navegador"); quil.open(a).js(fill)
        val (f, p) = pack(a); assertEquals("nada ficou para trás: ${p.left}", 0, p.left.size)
        Continuity.forget(c, a.id); val b = install(f); assertNotEquals(a.id, b.id)
        val s = quil.open(b); assertAll(s)
        android.os.SystemClock.sleep(7_000); assertFalse("a cópia sai depois de gravada", WebData.pending(c, b.id)); assertEquals("a marca da chegada não fica para o app ver", "2", s.obj(check.replace("add({ nome: 'tres', tags: [] })", "count()")).getString("chaves"))
    }

    @Test
    fun anUpdateAndGoingBackKeepTheBrowserDataAndNothingLeaksToAnotherApp() {
        val a = quil.install("Navegador"); quil.open(a).js(fill); val other = quil.install("Vizinho")
        runBlocking { Continuity.quiesce(c, a.id) }
        quil.update(a, emptyList()); val v = runBlocking { repo.versions.list(a.id) }.first(); assertTrue("a versão guardada tem o navegador", v.hasWeb)
        val s = quil.open(quil.app(a.id)); assertAll(s)
        s.js("localStorage.clear(); await new Promise(ok => { const r = indexedDB.deleteDatabase('jogo'); r.onsuccess = r.onblocked = ok; }); await (await navigator.storage.getDirectory()).removeEntry('salvos', { recursive: true }); return 1")
        runBlocking { Continuity.quiesce(c, a.id); repo.versions.restore(a.id, v.id, true) }
        assertAll(quil.open(quil.app(a.id)))
        assertEquals("0", quil.open(other).js("return String(localStorage.length + (await indexedDB.databases()).length)"))
    }

    /** AD-22: trocar o motor da página leva tudo, na ida e na volta, e a origem fica limpa. */
    @Test
    fun changingTheEngineTakesTheDataAlong() {
        org.junit.Assume.assumeTrue("o WebView deste aparelho é antigo demais: só há um motor", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val a = quil.install("Navegador"); quil.open(a).js(fill); val e = com.santiovox.quilproduction.runtime.WebEngine.entries; val engines = com.santiovox.quilproduction.runtime.WebEngines
        fun change(to: com.santiovox.quilproduction.runtime.WebEngine) = runBlocking { Continuity.quiesce(c, a.id); engines.choose(c, a.id, to) }
        val t = System.currentTimeMillis(); change(e[1]); android.util.Log.i("QuilTeste", "mudança para o GeckoView: ${System.currentTimeMillis() - t} ms")
        val s = quil.open(a); assertEquals(e[1], s.page.engine); assertAll(s)
        s.js("const d = await new Promise(ok => { const r = indexedDB.open('jogo'); r.onsuccess = () => ok(r.result); }); await new Promise(ok => { const t = d.transaction('fases', 'readwrite'); t.objectStore('fases').delete(3); t.oncomplete = ok; }); d.close(); localStorage.setItem('tema', 'claro'); return 1"); s.close()
        change(e[0]); val b = quil.open(a); assertEquals(e[0], b.page.engine); assertEquals("claro", b.js("return localStorage.getItem('tema')")); b.close()
        quil.instrumentation.runOnMainSync { }; runBlocking { assertEquals("nada fica no motor antigo", "", WebData.sumOf(c, a.id, WebData.Place.GECKO)) }
    }

    /** O processo sem rede tem a própria pasta do navegador: ligar e desligar o modo estrito leva os dados junto. */
    @Test
    fun strictModeTakesTheDataAlong() {
        if (!com.santiovox.quilproduction.runtime.NetSeal.supported(c)) return
        org.junit.Assume.assumeTrue("o processo sem rede precisa de um WebView atual", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val a = quil.install("Navegador"); quil.open(a).js(fill); val iso = com.santiovox.quilproduction.runtime.Isolation
        runBlocking {
            Continuity.quiesce(c, a.id); val here = WebData.sumOf(c, a.id); assertTrue(here.isNotEmpty())
            WebData.move(c, a.id, true); iso.setStrict(c, a.id, true); assertEquals("no processo sem rede", here, WebData.sumOf(c, a.id))
            iso.setStrict(c, a.id, false); assertEquals("a origem ficou limpa", "", WebData.sumOf(c, a.id)); iso.setStrict(c, a.id, true)
            // e um app sem rede também sai deste aparelho com tudo
            val (f, _) = pack(a); WebData.move(c, a.id, false); iso.setStrict(c, a.id, false); assertEquals(here, WebData.sumOf(c, a.id)); Continuity.forget(c, a.id)
            assertAll(quil.open(install(f)))
        }
        assertAll(quil.open(quil.app(a.id)))
    }

    /** O Quil morreu no meio da chegada, em cada etapa: a próxima abertura termina. */
    @Test
    fun anArrivalCutInTheMiddleIsFinishedBeforeTheAppOpens() {
        val a = quil.install("Navegador"); quil.open(a).js("$fill".replace("return 1", "await Quil.fs.writeFile('n.txt', 'trabalho'); await Quil.session.save({ n: 5 }); return 1")); val (f, _) = pack(a); Continuity.forget(c, a.id)
        for (stage in 0..2) runBlocking {
            val s = quil.container.stager.stageOwnFile(f, "recebido.quilcont"); val i = s.incoming!!
            val e = repo.install(s.request, InstallMode.New, emptySet()); quil.installedIds().add(e.id); val base = repo.appDir(e.id)
            // o que Continuity.apply deixa no disco em cada ponto
            Continuity.prepareArrival(File(base, "chegada.restore-new"), JSONObject().put("project", i.head.getString("project")).put("session", i.head.getJSONObject("session")).put("arrived", JSONObject().put("from", i.from).put("here", i.here).put("missing", org.json.JSONArray()).put("at", 1)), File(i.rest, "web"))
            for (n in listOf("data", "db")) { File(i.rest, n).mkdirs(); SafeRestore.move(File(i.rest, n), File(base, "$n.restore-new")) }
            File(base, "restore-journal").writeText(listOf("data", "db", "chegada").joinToString("\n") { File(base, it).absolutePath })
            if (stage >= 1) { File(base, "data").renameTo(File(base, "data.restore-old")); File(base, "data.restore-new").renameTo(File(base, "data")) }
            if (stage >= 2) { SafeRestore.recover(File(base, "data")); val w = File(base, "chegada/web"); assertTrue(w.isDirectory); WebData.queue(c, e.id, w) } // e o registro ainda não
            val p = quil.open(quil.app(e.id)); assertAll(p); assertEquals("trabalho", p.js("return await Quil.fs.readText('n.txt')"))
            assertEquals("etapa $stage", 5, p.obj("return await new Promise(ok => Quil.session.onRestore((s, i) => ok({ n: s.n, moved: i.moved })))").getInt("n")); p.close()
        }
    }

    // ------------------------------------------------------------------ duas pessoas

    private fun enter(s: QuilHarness.Session, name: String, claim: Boolean? = null, other: Boolean = true): JSONObject {
        s.start("entrou", "const u = await Quil.login({ switchUser: $other }); return { id: u.id, name: u.name }")
        quil.waitFor(15_000, "tela de entrada") { s.activity.pendingLogin != null }
        val known = QuilProfiles.list(c).firstOrNull { it.name == name && it.id !in before }
        quil.instrumentation.runOnMainSync { s.activity.pendingLogin!!.answer.complete(LoginAnswer(known?.id, if (known == null) NewProfile(name, "🙂", "none", "") else null, "", true)) }
        if (claim != null) { quil.waitFor(15_000, "pergunta de quem é") { s.activity.pendingConfirm != null }; quil.instrumentation.runOnMainSync { s.activity.pendingConfirm!!.answer.complete(claim) } }
        return s.result("entrou") as JSONObject
    }

    private val shared = "<!doctype html><title>Turma</title><script type=\"quil+json\">{\"id\":\"com.quil.teste.turma\",\"name\":\"Turma\",\"version\":\"1.0.0\",\"permissions\":[]}</script><h1>Turma</h1>" +
        "<script>window.nota = null; window.vezes = []; Quil.session.onSave(() => ({ nota: window.nota })); Quil.session.onRestore((s, i) => { window.nota = s && s.nota; window.vezes.push({ nota: window.nota, moved: i.moved, switched: i.switched }); });</script>"

    @Test
    fun twoPeopleKeepTheirOwnWorkHereAndOnTheOtherDevice() {
        val a = quil.installHtml(shared, emptySet()); val s = quil.open(a)
        val ana = enter(s, "Ana de teste"); s.js("window.nota = 'da Ana'; const u = await Quil.login(); u.storage.set('cor', 'azul'); return 1")
        val beto = enter(s, "Beto de teste"); assertNotEquals(ana.getString("id"), beto.getString("id"))
        quil.waitFor(10_000, "Beto começa em branco") { s.raw("window.nota") == "null" }
        s.js("window.nota = 'do Beto'; const u = await Quil.login(); u.storage.set('cor', 'verde'); await Quil.session.save(); return 1")
        enter(s, "Ana de teste"); quil.waitFor(10_000, "a Ana volta ao dela") { s.raw("window.nota") == "\"da Ana\"" }
        val (f, p) = pack(a); assertTrue(p.hasSession)
        // o outro aparelho: outros perfis (outro segredo), mesmo nome para uma e nome diferente para o outro
        QuilProfiles.list(c).filter { it.id !in before }.forEach { q -> val keep = File(c.filesDir, "continuidade/${a.id}.json").readText(); QuilProfiles.remove(c, q.id); File(c.filesDir, "continuidade/${a.id}.json").writeText(keep) }
        Continuity.forget(c, a.id); val b = install(f); assertEquals(setOf("Ana de teste", "Beto de teste"), Continuity.people(c, b.id).values.toSet())
        val t = quil.open(b); android.os.SystemClock.sleep(1_000); assertEquals("ninguém entrou: nada de ninguém aparece", "null", t.raw("window.nota"))
        val again = enter(t, "Ana de teste", claim = true); assertEquals("continua sendo a mesma pessoa para o app", ana.getString("id"), again.getString("id"))
        quil.waitFor(10_000, "trabalho da Ana") { t.raw("window.nota") == "\"da Ana\"" }; assertTrue(t.raw("JSON.stringify(window.vezes)"), "moved\\\":true" in t.raw("JSON.stringify(window.vezes)"))
        assertEquals("azul", t.js("return (await Quil.login()).storage.get('cor')"))
        // só sobrou um: o Quil pergunta mesmo com outro nome; dizer não o deixa em branco e não entrega nada
        val stranger = enter(t, "Caio de teste", claim = false); assertNotEquals(beto.getString("id"), stranger.getString("id")); quil.waitFor(10_000, "em branco") { t.raw("window.nota") == "null" }
        assertEquals("null", t.js("return String((await Quil.login()).storage.get('cor'))"))
        // apagar o perfil apaga a sessão dele
        QuilProfiles.remove(c, QuilProfiles.list(c).first { it.name == "Ana de teste" && it.id !in before }.id); assertFalse(Continuity.people(c, b.id).containsKey(ana.getString("id")))
    }

    @Test
    fun aFailedSaveIsToldAndDoesNotEraseTheLastGoodOne() {
        val a = quil.install("Falha"); val s = quil.open(a)
        s.js("window.erros = []; Quil.session.onError(e => erros.push(e.code)); await Quil.session.save({ bom: 1 }); return 1")
        assertEquals("too_large", s.js("try { await Quil.session.save({ x: 'y'.repeat(2100000) }); } catch (e) { return e.code }"))
        assertEquals("sim", s.js("const o = {}; o.o = o; try { await Quil.session.save(o); } catch (e) { return 'sim' }")); assertEquals("2", s.js("return String(erros.length)"))
        assertEquals("a boa continua", 1, Continuity.record(c, a.id).getJSONObject("session").getJSONObject("state").getJSONObject("app").getInt("bom"))
        val (f, p) = pack(a); assertTrue("quem envia fica sabendo", p.warning!!.isNotEmpty())
        // o app recebe com erro: a chegada não é dada por entregue, e a próxima abertura a traz de novo
        Continuity.forget(c, a.id); val b = install(f); val t = quil.open(b)
        t.js("Quil.session.onSave(() => ({ vazio: 1 })); try { await Quil.session.onRestore(() => { throw new Error('quebrou') }); } catch (e) {} document.dispatchEvent(new Event('visibilitychange')); return 1")
        t.close(); runBlocking { Continuity.quiesce(c, b.id) }
        val u = quil.open(quil.app(b.id)); assertEquals("true1", u.js("return await new Promise(ok => Quil.session.onRestore((s, i) => ok(String(i.moved) + s.bom)))"))
        u.close() // aberta, ela ainda anota a entrega no registro
        // um registro estragado é posto de lado, não apagado
        File(c.filesDir, "continuidade/${b.id}.json").writeText("{ pela metade"); assertEquals(0, Continuity.record(c, b.id).length()); assertTrue(File(c.filesDir, "continuidade/${b.id}.json.ruim").readText().startsWith("{ pela"))
    }
}
