package com.santiovox.quilproduction

import com.santiovox.quilproduction.importer.QuilPatchFormat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** V5 H13: formato quilpatch/1 — conferência da base, conflito por linha, hashes e aplicação. */
class QuilPatchFormatTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val html = "<!doctype html>\n<title>Copos</title>\n<script>\nlet total = 0;\nfunction somar(n) { total = total - n; }\n</script>\n"

    private fun www(): File = tmp.newFolder().also { File(it, "index.html").writeText(html); File(it, "velho.js").writeText("// velho\n") }

    private fun sha(s: String) = QuilPatchFormat.sha256(s.toByteArray())

    private fun patch(ops: JSONArray, from: String = "1.0.0", files: Map<String, String> = emptyMap(), id: String = "com.teste.copos"): File {
        val m = JSONObject().put("format", QuilPatchFormat.FORMAT).put("app", JSONObject().put("id", id).put("fromVersion", from).put("toVersion", "1.0.1"))
            .put("description", "corrige a soma").put("operations", ops)
        val f = tmp.newFile("p${System.nanoTime()}.quilpatch")
        ZipOutputStream(f.outputStream()).use { z ->
            z.putNextEntry(ZipEntry(QuilPatchFormat.MANIFEST)); z.write(m.toString().toByteArray()); z.closeEntry()
            for ((p, c) in files) { z.putNextEntry(ZipEntry("files/$p")); z.write(c.toByteArray()); z.closeEntry() }
        }
        return f
    }

    private fun edit(sha: String = sha(html), remove: String = "function somar(n) { total = total - n; }", at: Int = 5) = JSONObject()
        .put("op", "edit").put("path", "index.html").put("sha256", sha)
        .put("hunks", JSONArray().put(JSONObject().put("at", at).put("remove", JSONArray().put(remove)).put("add", JSONArray().put("function somar(n) { total = total + n; }"))))

    @Test
    fun aTwoLineFixIsPreviewedAndAppliedLeavingOtherFilesAlone() {
        val w = www()
        val novo = "export const v = 1;\n"
        val ops = JSONArray().put(edit()).put(JSONObject().put("op", "put").put("path", "js/novo.js").put("sha256", JSONObject.NULL).put("result", sha(novo)))
            .put(JSONObject().put("op", "delete").put("path", "velho.js").put("sha256", sha("// velho\n")))
        val p = QuilPatchFormat.read(patch(ops, files = mapOf("js/novo.js" to novo)))
        assertTrue(QuilPatchFormat.looksLikePatch(patch(ops, files = mapOf("js/novo.js" to novo))))
        val plan = QuilPatchFormat.plan(p, "com.teste.copos", "1.0.0", w)
        assertTrue(plan.problems.toString(), plan.ok)
        assertEquals(listOf("editado", "novo", "removido"), plan.changes.map { it.kind })
        assertTrue(plan.changes[0].preview.contains("+function somar(n) { total = total + n; }"))
        assertEquals("a prévia não grava nada", html, File(w, "index.html").readText())
        val out = File(tmp.root, "saida")
        QuilPatchFormat.materialize(plan, w, out)
        assertEquals(html.replace("total - n", "total + n"), File(out, "index.html").readText())
        assertEquals(novo, File(out, "js/novo.js").readText())
        assertFalse(File(out, "velho.js").exists())
        assertTrue("o original continua intacto", File(w, "velho.js").exists())
    }

    @Test
    fun aDivergentBaseIsRefusedWithTheReason() {
        val w = www()
        val p = QuilPatchFormat.read(patch(JSONArray().put(edit(sha = sha("outra coisa")))))
        val wrongHash = QuilPatchFormat.plan(p, "com.teste.copos", "1.0.0", w)
        assertFalse(wrongHash.ok)
        assertTrue(wrongHash.problems.toString(), wrongHash.problems.any { it.contains("mudou desde que o patch foi feito") })
        val wrongVersion = QuilPatchFormat.plan(QuilPatchFormat.read(patch(JSONArray().put(edit()), from = "0.9.0")), "com.teste.copos", "1.0.0", w)
        assertTrue(wrongVersion.problems.any { it.contains("parte da versão 0.9.0") })
        val wrongApp = QuilPatchFormat.plan(QuilPatchFormat.read(patch(JSONArray().put(edit()), id = "com.outro")), "com.teste.copos", "1.0.0", w)
        assertTrue(wrongApp.problems.any { it.contains("é para «com.outro»") })
        // hash certo, mas a linha não bate (patch mal feito): conflito com a linha esperada e a encontrada
        val conflict = QuilPatchFormat.plan(QuilPatchFormat.read(patch(JSONArray().put(edit(remove = "linha que não existe")))), "com.teste.copos", "1.0.0", w)
        assertTrue(conflict.problems.toString(), conflict.problems.any { it.contains("Conflito em «index.html», linha 5") })
        val newButExists = QuilPatchFormat.plan(QuilPatchFormat.read(patch(JSONArray().put(JSONObject().put("op", "put").put("path", "velho.js")), files = mapOf("velho.js" to "x"))), "com.teste.copos", "1.0.0", w)
        assertTrue(newButExists.problems.any { it.contains("já existe") })
    }

    @Test
    fun malformedOrDangerousPatchesAreRejectedBeforeAnyPlan() {
        fun bad(ops: JSONArray, files: Map<String, String> = emptyMap(), code: String) {
            try {
                QuilPatchFormat.read(patch(ops, files = files)); throw AssertionError("aceitou $ops")
            } catch (e: QuilPatchFormat.PatchException) {
                assertEquals(e.message, code, e.code)
            }
        }
        bad(JSONArray().put(JSONObject().put("op", "delete").put("path", "../fora.txt").put("sha256", "a")), code = "invalid")
        bad(JSONArray().put(JSONObject().put("op", "delete").put("path", "/abs.txt").put("sha256", "a")), code = "invalid")
        bad(JSONArray().put(JSONObject().put("op", "delete").put("path", "a.txt")), code = "invalid") // sem sha256
        bad(JSONArray().put(JSONObject().put("op", "chmod").put("path", "a.txt").put("sha256", "a")), code = "invalid")
        bad(JSONArray().put(JSONObject().put("op", "put").put("path", "a.txt")), code = "invalid") // sem o arquivo
        bad(JSONArray().put(edit()).put(edit()), code = "invalid") // mesmo caminho duas vezes
        bad(JSONArray().put(edit()), files = mapOf("sobra.txt" to "x"), code = "invalid") // arquivo sem operação
        bad(JSONArray(), code = "invalid")
    }

    @Test
    fun hunksApplyAgainstTheOriginalLinesAndOverlapsAreRefused() {
        val w = tmp.newFolder().also { File(it, "a.txt").writeText("1\n2\n3\n4\n5\n") }
        val s = QuilPatchFormat.sha256(File(w, "a.txt").readBytes())
        fun op(vararg h: JSONObject) = JSONArray().put(JSONObject().put("op", "edit").put("path", "a.txt").put("sha256", s).put("hunks", JSONArray(h.toList())))
        fun h(at: Int, remove: List<String>, add: List<String>) = JSONObject().put("at", at).put("remove", JSONArray(remove)).put("add", JSONArray(add))
        val two = QuilPatchFormat.plan(QuilPatchFormat.read(patch(op(h(2, listOf("2"), listOf("dois", "2b")), h(5, listOf("5"), listOf("cinco"))))), "com.teste.copos", "1.0.0", w)
        assertTrue(two.problems.toString(), two.ok)
        val out = File(tmp.root, "o2"); QuilPatchFormat.materialize(two, w, out)
        assertEquals("1\ndois\n2b\n3\n4\ncinco\n", File(out, "a.txt").readText())
        val insertAtEnd = QuilPatchFormat.plan(QuilPatchFormat.read(patch(op(h(6, emptyList(), listOf("6"))))), "com.teste.copos", "1.0.0", w)
        assertTrue(insertAtEnd.problems.toString(), insertAtEnd.ok)
        val overlap = QuilPatchFormat.plan(QuilPatchFormat.read(patch(op(h(2, listOf("2", "3"), listOf("x")), h(3, listOf("3"), listOf("y"))))), "com.teste.copos", "1.0.0", w)
        assertTrue(overlap.problems.toString(), overlap.problems.any { it.contains("sobrepostos") })
        val pastEnd = QuilPatchFormat.plan(QuilPatchFormat.read(patch(op(h(9, listOf("9"), listOf("x"))))), "com.teste.copos", "1.0.0", w)
        assertTrue(pastEnd.problems.any { it.contains("não existe") })
    }

    /** O arquivo gerado pelo make-quilpatch.mjs da skill: o Quil aplica e chega byte a byte em «depois». */
    @Test
    fun thePatchMadeByTheSkillGeneratorAppliesToTheSameResult() {
        val base = listOf("../skill/quil-app-builder/tests/fixtures/quilpatch", "skill/quil-app-builder/tests/fixtures/quilpatch").map(::File).first { it.isDirectory }
        val antes = File(base, "antes")
        val depois = File(base, "depois")
        val patch = QuilPatchFormat.read(File(base, "correcao.quilpatch"))
        assertEquals("com.exemplo.copos", patch.appId)
        val plan = QuilPatchFormat.plan(patch, "com.exemplo.copos", "1.0.0", antes)
        assertTrue(plan.problems.toString(), plan.ok)
        val out = File(tmp.root, "da-skill")
        QuilPatchFormat.materialize(plan, antes, out)
        val want = depois.walkTopDown().filter { it.isFile }.associate { it.relativeTo(depois).invariantSeparatorsPath to it.readBytes() }
        val got = out.walkTopDown().filter { it.isFile }.associate { it.relativeTo(out).invariantSeparatorsPath to it.readBytes() }
        assertEquals(want.keys, got.keys)
        for ((k, v) in want) assertTrue(k, v.contentEquals(got.getValue(k)))
        // aplicado em cima do resultado (já 1.0.1), é recusado
        assertFalse(QuilPatchFormat.plan(patch, "com.exemplo.copos", "1.0.1", out).ok)
    }
}
