package com.santiovox.quilproduction

import android.content.Intent
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.gecko.GeckoEngine
import com.santiovox.quilproduction.runtime.VirtualHost
import com.santiovox.quilproduction.runtime.WebDataCleaner
import com.santiovox.quilproduction.runtime.WebEngine
import com.santiovox.quilproduction.runtime.WebEngines
import com.santiovox.quilproduction.runtime.WebViewFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Remover um app precisa apagar também o que os motores web guardaram por ele: disco do Linux, bancos, localStorage e cookies. */
@RunWith(AndroidJUnit4::class)
class RemovalTest {
    private val quil = QuilHarness()
    private val c = quil.context

    @After
    fun tearDown() = quil.cleanUp()

    private val screen = TestScreen()
    private val modern = WebViewFactory.unsupportedReason() == null
    private fun engines() = WebEngine.entries.filter { if (it == WebEngine.WEBVIEW) modern else GeckoEngine.unavailable(c) == null }
    private fun open(name: String, e: WebEngine): Pair<AppEntity, QuilHarness.Session> { val a = quil.install(name, listOf("linux")); runBlocking { WebEngines.choose(c, a.id, e) }; return a to quil.open(a).also { assertEquals(e, it.page.engine) } }
    private fun main(f: () -> Unit) = quil.instrumentation.runOnMainSync(f)
    private fun bytes(e: WebEngine): Long = (if (e == WebEngine.WEBVIEW) File(c.applicationInfo.dataDir, "app_webview") else File(c.filesDir, "mozilla")).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private val store = "localStorage.setItem('segredo', 'x9'); document.cookie = 'segredo=x9; max-age=999999'; " +
        "await new Promise((ok, no) => { const q = indexedDB.open('segredo', 1); q.onupgradeneeded = () => q.result.createObjectStore('t'); q.onsuccess = () => { q.result.close(); ok(); }; q.onerror = no; }); " +
        "const k = await caches.open('segredo'); await k.put('/segredo', new Response('x9')); return 1;"

    private var reader: WebView? = null // um WebView que ninguém segura é recolhido antes de responder

    /** O que a origem de um app ainda tem no WebView, lido por fora do Quil. */
    private fun leftInWebView(id: String): String {
        val end = CountDownLatch(1); var out = ""
        main {
            val w = WebView(c); reader = w; w.settings.javaScriptEnabled = true; w.settings.domStorageEnabled = true
            w.webViewClient = object : WebViewClient() {
                override fun onPageFinished(v: WebView, url: String?) = v.evaluateJavascript("window.r = ''; Promise.all([indexedDB.databases(), caches.keys()]).then(([d, k]) => { r = JSON.stringify([localStorage.length, document.cookie, d.length, k.length]); });1") {
                    android.os.Handler(v.webViewLooper).postDelayed({ v.evaluateJavascript("r") { s -> out = s; v.destroy(); end.countDown() } }, 1_500)
                }
            }
            w.loadDataWithBaseURL("${VirtualHost.origin(id)}/", "<!doctype html>", "text/html", "utf-8", null)
        }
        assertTrue("a página que confere respondeu", end.await(30, TimeUnit.SECONDS)); reader = null; return out.replace("\\", "").trim('"')
    }

    private fun waitClean(id: String) { quil.waitFor(30_000, "limpeza confirmada pelos motores") { id !in WebDataCleaner.unfinished(c) }; assertEquals("pastas no Gecko", emptyList<File>(), GeckoEngine.stored(c, id)) }

    @Test
    fun removingAnAppFreesItsLinuxDisk() {
        for (e in engines()) {
            val (app, s) = open("Pesado ${e.id}", e)
            val written = 40L * 1024 * 1024
            val before = bytes(e)
            s.js(
                "const root = await navigator.storage.getDirectory(); const dir = await root.getDirectoryHandle('quil-linux', { create: true }); " +
                    "const file = await dir.getFileHandle('dados', { create: true }); const w = await file.createWritable(); " +
                    "const chunk = new Uint8Array(1024 * 1024).map((_, i) => i * 31); for (let i = 0; i < 40; i++) await w.write(chunk); await w.close(); return 1;",
                120_000,
            )
            val full = bytes(e)
            assertTrue("${e.id}: o arquivo não foi gravado: ${(full - before) / 1048576} MB", full - before > written * 9 / 10)
            s.close()
            main { WebDataCleaner.clear(c, app.id) }; waitClean(app.id)
            val end = SystemClock.elapsedRealtime() + 20_000
            while (bytes(e) - before > written / 4 && SystemClock.elapsedRealtime() < end) SystemClock.sleep(500)
            val left = bytes(e) - before
            Log.i("QuilTeste", "[${e.id}] removido: sobraram ${left / 1024} KB de ${(full - before) / 1024} KB")
            assertTrue("${e.id}: sobraram ${left / 1048576} MB do app removido", left <= written / 4)
        }
    }

    @Test
    fun removingAnAppErasesEverythingItKeptInTheBrowser() {
        for (e in engines()) {
            val (app, s) = open("Guarda ${e.id}", e); s.js(store); SystemClock.sleep(1_500); s.close()
            if (e == WebEngine.WEBVIEW) assertEquals("antes", "[1,\"segredo=x9\",1,1]", leftInWebView(app.id)) else assertFalse("antes", GeckoEngine.stored(c, app.id).isEmpty())
            main { WebDataCleaner.clear(c, app.id) }; waitClean(app.id)
            if (e == WebEngine.WEBVIEW) assertEquals("depois", "[0,\"\",0,0]", leftInWebView(app.id))
        }
    }

    /** O processo do navegador é um só para todas as páginas: se ele cai durante uma limpeza ou uma conferência do aparelho, o Quil continua de pé. */
    @Test
    fun theBrowserProcessDyingWhileCleaningKeepsQuilOpen() {
        org.junit.Assume.assumeTrue("sem WebView utilizável aqui", modern)
        val id = quil.install("Limpar na queda").id; val down = CountDownLatch(1); var finished = false
        main {
            WebDataCleaner.older(c, id) { finished = true }
            reader = WebView(c).apply {
                webViewClient = object : WebViewClient() { override fun onRenderProcessGone(v: WebView, d: android.webkit.RenderProcessGoneDetail): Boolean { v.destroy(); down.countDown(); return true } }
                loadUrl("chrome://crash")
            }
        }
        assertTrue("o processo do navegador caiu", down.await(20, TimeUnit.SECONDS)); reader = null; SystemClock.sleep(1_500)
        // chegar aqui já é a prova: sem o tratamento, o Android encerra o processo do Quil. E uma página nova funciona em seguida
        Log.i("QuilTeste", "[limpeza] navegador caiu; limpeza terminou antes: $finished"); assertEquals("[0,\"\",0,0]", leftInWebView(id))
    }

    /** Remover pela tela com o app aberto: antes a janela continuava viva (e nos recentes) e gravava de novo o que acabara de ser apagado. */
    @Test
    fun removingAnOpenAppClosesItFirst() {
        for (e in engines()) {
            val (app, s) = open("Aberto ${e.id}", e); s.js("setInterval(() => localStorage.setItem('segredo', String(Date.now())), 50); return 1")
            c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_ROUTE, "details/${app.id}"))
            screen.reach("Remover app e seus dados"); SystemClock.sleep(900) /* o que autoriza só vale depois de um instante na tela */; screen.tap("Remover")
            quil.waitFor(20_000, "o app sai do Quil") { runBlocking { quil.container.repository.get(app.id) } == null }
            assertFalse("a janela fechou", RunnerActivity.isLive(app.id)); assertFalse("saiu dos recentes", app.id in com.santiovox.quilproduction.runtime.SystemControls.open(c))
            waitClean(app.id); if (e == WebEngine.WEBVIEW) assertEquals("nada ficou no navegador", "[0,\"\",0,0]", leftInWebView(app.id))
        }
    }

    /** Links que um programa do Linux deixa numa pasta de app: para outro app, para ela mesma, para o nada (todo ambiente do Python tem um desses) e para um arquivo. */
    private fun links(dir: File, neighbour: File, note: File) { dir.mkdirs(); for ((n, to) in listOf("vizinho" to neighbour.path, "laco" to dir.path, "laco2" to dir.path, "nada" to "/nao/existe", "arquivo" to note.path)) android.system.Os.symlink(to, File(dir, n).path) }

    /** Apagar uma pasta do app, ou o app inteiro, apagava também o que os links apontavam. */
    @Test
    fun erasingNeverGoesThroughALink() {
        val a = quil.install("Com links"); val b = quil.install("Vizinho"); val repo = quil.container.repository; val s = quil.open(a)
        val mine = repo.dataDir(a.id).apply { mkdirs() }; val theirs = repo.dataDir(b.id).apply { mkdirs() }; val note = File(theirs, "sub/nota.txt").apply { parentFile!!.mkdirs(); writeText("do vizinho") }
        fun safe(why: String) = assertEquals(why, "do vizinho", note.takeIf { it.isFile }?.readText())
        links(File(mine, "pasta"), theirs, note)
        val wrote = s.obj("const t = Date.now(); await Quil.fs.writeText('nota.txt', 'x'); return { ms: Date.now() - t }").getInt("ms"); assertTrue("gravar com links em laço na pasta levou $wrote ms", wrote < 5_000)
        val said = s.obj("return await Quil.fs.remove('pasta', { recursive: true }).then(() => ({ ok: true }), (e) => ({ ok: false, code: e.code }))"); safe("apagar uma pasta do app não apaga o vizinho ($said)")
        assertTrue("$said", said.getBoolean("ok")); assertFalse(File(mine, "pasta").exists())
        links(File(mine, "pasta"), theirs, note); s.close(); runBlocking { repo.remove(a.id) }
        safe("remover o app não apaga o vizinho"); assertFalse(repo.appDir(a.id).exists())
    }

    /** Um link quebrado ou em laço derrubava a cópia de segurança, e a atualização seguia sem ela. */
    @Test
    fun aVersionIsKeptEvenWithLinksInside() {
        val a = quil.install("Com links"); val b = quil.install("Vizinho"); val repo = quil.container.repository
        val mine = repo.dataDir(a.id).apply { mkdirs() }; val theirs = repo.dataDir(b.id).apply { mkdirs() }; val note = File(theirs, "sub/nota.txt").apply { parentFile!!.mkdirs(); writeText("do vizinho") }
        links(File(mine, "pasta"), theirs, note); File(mine, "meu.txt").writeText("meu")
        val v = runBlocking { repo.versions.snapshot(a) }; assertTrue("a versão é guardada mesmo com links", v != null && v.hasData)
        val kept = File(repo.appDir(a.id), "versions/${v!!.id}/data"); assertEquals("meu", File(kept, "meu.txt").readText())
        assertTrue("o link foi guardado como link", listOf("vizinho", "laco", "nada", "arquivo").all { java.nio.file.Files.isSymbolicLink(File(kept, "pasta/$it").toPath()) }); assertTrue("${v.bytes}", v.bytes < 200_000)
        // compactar: o que aponta para fora, para o nada ou de volta para uma pasta acima não entra
        val zip = File(c.cacheDir, "links.zip"); com.santiovox.quilproduction.runtime.Archives.create(listOf(mine), zip, "zip", com.santiovox.quilproduction.runtime.ArchiveLimits(1L shl 20, 100))
        assertEquals(setOf("data/", "data/pasta/", "data/meu.txt"), java.util.zip.ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toSet() }); zip.delete()
        File(mine, "meu.txt").writeText("mudou"); runBlocking { repo.versions.restore(a.id, v.id, withData = true) }
        assertEquals("meu", File(mine, "meu.txt").readText()); assertEquals("voltar a versão não toca no vizinho", "do vizinho", note.takeIf { it.isFile }?.readText())
    }

    /** WebView anterior à limpeza por site (API DELETE_BROWSING_DATA): o caminho antigo também não deixa nada. */
    @Test
    fun theOldWebViewPathErasesTooIncludingLocalStorage() {
        assumeTrue("este WebView não abre os apps do Quil", modern)
        val (app, s) = open("Antigo", WebEngine.WEBVIEW); s.js(store); SystemClock.sleep(1_500); s.close()
        val end = CountDownLatch(1); main { WebDataCleaner.older(c, app.id) { end.countDown() } }; assertTrue(end.await(20, TimeUnit.SECONDS)); SystemClock.sleep(1_000)
        assertEquals("[0,\"\",0,0]", leftInWebView(app.id))
    }

    /** O Quil foi encerrado no meio da remoção: a anotação fica e a próxima abertura termina, sem tocar em app instalado. */
    @Test
    fun aRemovalInterruptedByTheSystemIsFinishedLater() {
        val e = engines().last(); val (gone, s) = open("Some", e); s.js(store); SystemClock.sleep(1_500); s.close()
        val (kept, t) = open("Fica", e); t.js("localStorage.setItem('segredo', 'meu'); return 1;"); SystemClock.sleep(1_500); t.close()
        runBlocking { quil.container.repository.remove(gone.id) }
        c.getSharedPreferences("limpeza-web", 0).edit().putBoolean(gone.id, true).putBoolean(kept.id, true).commit()
        main { WebDataCleaner.finish(c) }; waitClean(gone.id)
        assertEquals(emptySet<String>(), WebDataCleaner.unfinished(c).intersect(setOf(gone.id, kept.id)))
        if (e == WebEngine.WEBVIEW) assertEquals("[0,\"\",0,0]", leftInWebView(gone.id))
        val again = quil.open(kept); assertEquals("o app instalado não perde nada", "meu", again.js("return localStorage.getItem('segredo')")); again.close()
    }
}
