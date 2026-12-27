package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.ImportException
import com.santiovox.quilproduction.importer.LanguageChoice
import com.santiovox.quilproduction.runtime.AppCleanup
import com.santiovox.quilproduction.runtime.Forge
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** V5 F04 e F05: linguagens e motores feitos por apps comuns, do arquivo ao app rodando, com versões presas em cada projeto. */
@RunWith(AndroidJUnit4::class)
class ForgeTest {
    private val quil = QuilHarness()
    private val c get() = quil.context

    @After
    fun tearDown() { listOf("ipe", "sol").forEach { Forge.associate(c, it, null) }; quil.cleanUp() }

    private fun example(name: String) = quil.instrumentation.context.assets.open(name).bufferedReader().use { it.readText() }

    private fun import(name: String, text: String): AppEntity = runBlocking {
        val f = File(c.cacheDir, "forja-${System.nanoTime()}").apply { writeText(text) }
        val staged = quil.container.stager.stageOwnFile(f, name)
        quil.container.repository.install(staged.request, InstallMode.New, emptySet()).also { quil.installedIds() += it.id; f.delete() }
    }

    private fun remove(app: AppEntity) = runBlocking { AppCleanup.onRemove(c, app.id); quil.container.repository.remove(app.id); quil.installedIds().remove(app.id) }

    private fun language(name: String, version: String, says: String): AppEntity {
        val manifest = JSONObject().put("id", "com.quil.teste.${name.lowercase()}").put("name", name).put("version", version)
            .put("languages", JSONArray().put(JSONObject().put("id", "sol").put("name", name).put("version", version).put("extensions", JSONArray().put("sol")).put("compiler", "#c")))
        return quil.installHtml(
            "<!doctype html><title>$name</title><script type=\"quil+json\">$manifest</script>" +
                "<script type=\"quil+code\" id=\"c\">function compile({source}) { if (source.includes('trava')) for (;;) {} return { js: 'print(' + JSON.stringify('$says ' + source.trim()) + ')' }; }</script><h1>$name</h1>", emptySet(),
        )
    }

    private fun output(app: AppEntity): String {
        val s = quil.open(app)
        quil.waitFor(10_000, "programa pronto") { s.raw("document.documentElement.dataset.pronto || ''") == "\"1\"" }
        return (s.js("return document.getElementById('saida').textContent + document.getElementById('app').textContent") as String).also { s.close() }
    }

    @Test
    fun aProgramInALanguageMadeInsideQuilBecomesAnAppAndKeepsWorkingWithoutIt() {
        val ipe = quil.installHtml(example("linguagem-ipe.html"), emptySet())
        val p = import("soma.ipe", "guarda total = 0\nrepete i de 1 ate 4\n  total = total + i\nfim\nmostra \"total\", total\n")
        assertTrue(output(p), output(p).contains("total 10"))
        // o erro diz a linha do arquivo original, e nada é instalado
        val before = quil.installedIds().size
        val e = assertThrows(ImportException::class.java) { import("ruim.ipe", "guarda a = 1\nmostra b\n") }
        assertTrue(e.message, e.message!!.contains("linha 2")); assertEquals(before, quil.installedIds().size)
        remove(ipe)
        assertTrue("o app não depende do app da linguagem", output(p).contains("total 10"))
    }

    @Test
    fun anErrorWhileRunningPointsToTheOriginalLine() {
        quil.installHtml(example("linguagem-ipe.html"), emptySet())
        val text = output(import("queda.ipe", "guarda a = nada\nmostra \"antes\"\nmostra a.nome\n"))
        assertTrue(text, text.contains("antes") && text.contains("linha 3"))
    }

    @Test
    fun aCompilerThatNeverEndsIsStoppedAndTheAppKeepsAnswering() {
        val a = language("Presa", "1.0.0", "ola")
        val s = quil.open(a)
        val r = s.obj("const t = Date.now(); let code = ''; try { await Quil.forge.compile({ language: 'sol', source: 'trava', timeout: 1500 }) } catch (e) { code = e.code } const ms = Date.now() - t; const ok = await Quil.forge.compile({ language: 'sol', source: 'bem' }); return { code, ms, js: ok.js };")
        assertEquals("timeout", r.getString("code")); assertTrue("$r", r.getInt("ms") in 1_000..8_000); assertEquals("print(\"ola bem\")", r.getString("js"))
    }

    @Test
    fun twoLanguagesForTheSameExtensionAskOnceAndEachProjectKeepsItsOwnVersion() {
        val one = language("Um", "1.0.0", "um diz"); val two = language("Dois", "2.0.0", "dois diz")
        val choice = assertThrows(LanguageChoice::class.java) { import("oi.sol", "oi") }
        assertEquals(setOf(one.id, two.id), choice.options.map { it.app.id }.toSet())
        Forge.associate(c, "sol", choice.options.first { it.app.id == one.id }); val a = import("a.sol", "oi")
        Forge.associate(c, "sol", choice.options.first { it.app.id == two.id }); val b = import("b.sol", "oi")
        assertTrue(output(a).contains("um diz oi")); assertTrue(output(b).contains("dois diz oi"))
        val versions = listOf(a, b).map { JSONObject(File(quil.container.repository.wwwDir(it.id), "quil.json").readText()).getJSONObject("builtWith").getString("version") }
        assertEquals(listOf("1.0.0", "2.0.0"), versions)
    }

    @Test
    fun theSameProjectRunsInTwoEnginesAndAnotherAppUsesOneAfterItsOwnerIsGone() {
        val owner = quil.installHtml(example("dois-motores.html"), emptySet())
        val s = quil.open(owner)
        quil.waitFor(15_000, "o primeiro motor") { s.raw("!!(motor && motor.engine === 'traco')") == "true" }
        val r = s.obj(
            """
            motor.pause(); for (let i = 0; i < 30; i++) motor.step(1 / 60); const a = await motor.save();
            await usar('prisma'); motor.pause(); const b = await motor.save(); const kind = !!motor.instance;
            for (let i = 0; i < 30; i++) motor.step(1 / 60);
            const cv = document.querySelector('#palco canvas'), gl = cv.getContext('webgl2'); let px = new Uint8Array(4 * 64); if (gl) gl.readPixels((cv.width / 2 - 32) | 0, (cv.height / 2) | 0, 64, 1, gl.RGBA, gl.UNSIGNED_BYTE, px); else px = cv.getContext('2d').getImageData((cv.width / 2 - 32) | 0, (cv.height / 2) | 0, 64, 1).data;
            const c2 = await motor.save(); return { a, b, c: c2, engine: motor.engine, canvases: document.querySelectorAll('#palco canvas').length, lit: px.some(v => v > 0), kind, gl2: !!document.createElement('canvas').getContext('webgl2'), said: document.getElementById('estado').textContent };
            """,
        )
        fun first(k: String) = r.getJSONObject(k).getJSONArray("corpos").getJSONObject(0)
        // num aparelho só com OpenGL ES 2 o motor de WebGL 2 não abre: o de antes volta, com o mesmo estado, e a tela diz por quê
        if (r.getBoolean("gl2")) assertEquals("prisma", r.getString("engine")) else { assertEquals("traco", r.getString("engine")); assertTrue(r.getString("said"), "WebGL 2" in r.getString("said")) }
        assertEquals(1, r.getInt("canvases")); assertTrue("desenhou", r.getBoolean("lit"))
        assertEquals("o estado atravessa a troca", first("a").getDouble("x"), first("b").getDouble("x"), 0.12)
        assertFalse("a simulação anda no segundo motor", first("b").getDouble("y") == first("c").getDouble("y"))
        s.close()

        val user = quil.install("Usa motor")
        val u = quil.open(user)
        val scene = "{ tipo: 'cena-1', mundo: { largura: 10, altura: 16, gravidade: 9.8, quique: .8 }, fundo: ['#000', '#222'], corpos: [{ x: 5, y: 2, r: 1, vx: 1, vy: 0, cor: '#ffffff' }] }"
        val use = "const d = document.body.appendChild(document.createElement('div')); d.style.cssText = 'width:200px;height:300px'; const m = await Quil.forge.engine({ id: 'traco', canvas: d, project: $scene }); m.pause(); m.step(.5); const e = await m.save(); await m.stop(); d.remove(); return { v: m.version, reused: m.info.reused, y: e.corpos[0].y };"
        u.start("recusa", use); u.answerConfirm(false)
        assertEquals("cancelled", assertThrows(JsError::class.java) { u.result("recusa") }.code)
        u.start("aceita", use); val asked = u.answerConfirm(true)
        assertTrue(asked, asked.contains("permiss")); val first = u.result("aceita") as JSONObject
        assertFalse(first.getBoolean("reused")); assertTrue("$first", first.getDouble("y") > 2)
        remove(owner)
        val later = u.obj(use) // sem o app de origem, sem perguntar de novo
        assertTrue(later.getBoolean("reused")); assertEquals("1.0.0", later.getString("v"))
        assertEquals(true, u.js("return await Quil.forge.removeEngine('traco')"))
        assertEquals("not_found", assertThrows(JsError::class.java) { u.js(use) }.code)
        u.close()
    }
}
