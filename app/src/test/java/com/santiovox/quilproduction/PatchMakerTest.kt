package com.santiovox.quilproduction

import com.santiovox.quilproduction.importer.PatchMaker
import com.santiovox.quilproduction.importer.PatchMaker.Edit
import com.santiovox.quilproduction.importer.QuilPatchFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** V5 AD-04: de "troque isto por aquilo" a um .quilpatch que o Quil confere e aplica. */
class PatchMakerTest {
    @get:Rule val tmp = TemporaryFolder()
    private val html = "<!doctype html>\r\n<script type=\"quil+json\">{\"id\":\"com.a\",\"version\": \"1.0.0\"}</script>\r\n<p>a</p>\r\n<p>b</p>\r\n<p>fim</p>"

    private fun www(vararg f: Pair<String, String>) = tmp.newFolder().also { d -> f.forEach { (n, t) -> File(d, n).apply { parentFile!!.mkdirs(); writeText(t) } } }
    private fun run(www: File, vararg e: Edit, to: String = "1.0.1"): File {
        val p = File(tmp.root, "p-${System.nanoTime()}.quilpatch"); PatchMaker.make(www, "com.a", "1.0.0", to, "teste", e.toList(), p)
        val plan = QuilPatchFormat.plan(QuilPatchFormat.read(p), "com.a", "1.0.0", www); assertTrue(plan.problems.toString(), plan.ok)
        return File(tmp.root, "r-${System.nanoTime()}").also { QuilPatchFormat.materialize(plan, www, it) }
    }
    private fun refuse(www: File, vararg e: Edit, to: String = "1.0.1") = (runCatching { run(www, *e, to = to) }.exceptionOrNull() as QuilPatchFormat.PatchException).message!!

    @Test
    fun aTextSwapBecomesASmallPatchAndTheVersionGoesUpAlone() {
        val r = run(www("index.html" to html), Edit("index.html", "<p>b</p>", "<p>B</p>\r\n<p>c</p>"))
        assertEquals(html.replace("1.0.0", "1.0.1").replace("<p>b</p>", "<p>B</p>\r\n<p>c</p>"), File(r, "index.html").readText())
        // duas trocas no mesmo arquivo, e quem já mudou a versão não a tem mudada de novo
        val two = run(www("index.html" to html), Edit("index.html", "\"1.0.0\"", "\"2.0.0\""), Edit("index.html", "<p>a</p>", ""), to = "2.0.0")
        assertEquals(html.replace("1.0.0", "2.0.0").replace("<p>a</p>", ""), File(two, "index.html").readText())
    }

    @Test
    fun aPackageGetsNewRemovedAndRewrittenFiles() {
        val d = www("quil.json" to "{\"id\":\"com.a\",\"version\":\"1.0.0\"}", "index.html" to html, "js/velho.js" to "1", "js/a.js" to "x\ny\nz")
        val r = run(d, Edit("js/novo.js", content = "ação"), Edit("js/velho.js", delete = true), Edit("js/a.js", content = "x\nY\nz"))
        assertEquals("ação", File(r, "js/novo.js").readText()); assertFalse(File(r, "js/velho.js").exists()); assertEquals("x\nY\nz", File(r, "js/a.js").readText())
        assertTrue("1.0.1" in File(r, "quil.json").readText()); assertEquals("num pacote a versão é a do quil.json", html, File(r, "index.html").readText())
    }

    @Test
    fun whatIsAmbiguousOrOutsideIsRefusedWithTheReason() {
        val d = www("index.html" to html)
        assertTrue("vezes" in refuse(d, Edit("index.html", "<p>", "<b>"))); assertTrue("não existe em" in refuse(d, Edit("index.html", "nada", "x")))
        assertTrue("sai da pasta" in refuse(d, Edit("../fora.txt", content = "x"))); assertTrue("não existe" in refuse(d, Edit("sumiu.js", delete = true)))
        assertTrue("diferente" in refuse(d, Edit("index.html", "<p>a</p>", "x"), to = "1.0.0")); assertTrue("Nenhuma troca" in refuse(d))
        assertTrue("content" in refuse(d, Edit("novo.js", "a", "b")))
    }
}
