package com.santiovox.quilproduction

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.importer.PatchInstaller
import com.santiovox.quilproduction.importer.QuilPatchFormat
import com.santiovox.quilproduction.runtime.copyTree
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * V5 H13 no emulador: `.quilpatch` aplicado pelo caminho transacional da atualização, com os dados do app preservados,
 * recusa de base divergente, Desfazer que volta código e dados juntos, e a troca interrompida (processo morto no meio)
 * confirmada ou desfeita pelo diário ao iniciar.
 */
@RunWith(AndroidJUnit4::class)
class PatchTest {
    private val quil = QuilHarness()
    private val c = quil.context
    private val installer get() = PatchInstaller(c, c.container.repository, c.container.stager)

    @After
    fun tearDown() = quil.cleanUp()

    private val buggy = "function somar(n) { total = total - n; }"
    private val fixed = "function somar(n) { total = total + n; }"

    private fun page(version: String, inlineManifest: Boolean) = buildString {
        append("<!doctype html>\n<meta charset=\"utf-8\">\n<title>Copos</title>\n")
        if (inlineManifest) append("<script type=\"quil+json\">{\"id\":\"com.teste.patch.copos\",\"name\":\"Copos\",\"version\":\"$version\",\"permissions\":[]}</script>\n")
        append("<script>\nlet total = 0;\n$buggy\n</script>\n<h1>Copos</h1>\n")
    }

    private fun manifest(version: String) = "{\"id\":\"com.teste.patch.pacote\",\"name\":\"Copos Pacote\",\"version\":\"$version\",\"entry\":\"index.html\",\"permissions\":[]}"

    private fun installBundle(): AppEntity = runBlocking {
        val zip = File(c.externalCacheDir!!, "copos-${System.nanoTime()}.quil")
        ZipOutputStream(zip.outputStream()).use { z ->
            for ((n, b) in mapOf("quil.json" to manifest("1.0.0"), "index.html" to page("1.0.0", false), "js/util.js" to "export const x = 1;\n")) {
                z.putNextEntry(ZipEntry(n)); z.write(b.toByteArray()); z.closeEntry()
            }
        }
        val staged = c.container.stager.stageUri(Uri.fromFile(zip))
        c.container.repository.install(staged.request, InstallMode.New, emptySet()).also { quil.installedIds().add(it.id); zip.delete() }
    }

    private fun sha(s: String) = QuilPatchFormat.sha256(s.toByteArray())

    private fun lineOf(text: String, line: String) = text.split('\n').indexOf(line) + 1

    private fun hunk(text: String, old: String, new: String) = JSONObject().put("at", lineOf(text, old)).put("remove", JSONArray().put(old)).put("add", JSONArray().put(new))

    private fun patchFile(appId: String, ops: JSONArray, from: String = "1.0.0", to: String = "1.0.1", migration: Boolean = false): File {
        val m = JSONObject().put("format", QuilPatchFormat.FORMAT).put("app", JSONObject().put("id", appId).put("fromVersion", from).put("toVersion", to))
            .put("description", "corrige a soma").put("operations", ops).put("data", JSONObject().put("migration", migration))
        val f = File(c.cacheDir, "teste-${System.nanoTime()}.quilpatch")
        ZipOutputStream(f.outputStream()).use { z -> z.putNextEntry(ZipEntry(QuilPatchFormat.MANIFEST)); z.write(m.toString().toByteArray()); z.closeEntry() }
        return f
    }

    /** Arquivo do app E banco SQL: o Desfazer com migração tem de voltar os dois juntos. */
    private fun readData(app: AppEntity): String {
        val s = quil.open(app)
        val r = s.obj("""
            const f = await Quil.fs.readText('contagem.txt').catch(() => 'nada');
            const db = await Quil.sql.open('copos.db');
            await db.exec('create table if not exists t(v text)');
            const row = await db.get('select group_concat(v, ",") as v from t');
            return { v: f + '|' + (row && row.v || '') };
        """.trimIndent()).getString("v")
        s.close()
        return r
    }

    private fun writeData(app: AppEntity, v: String) {
        val s = quil.open(app)
        s.obj("""
            await Quil.fs.writeText('contagem.txt', '$v');
            const db = await Quil.sql.open('copos.db');
            await db.exec('create table if not exists t(v text)');
            await db.exec('delete from t');
            await db.exec('insert into t values (?)', ['$v-sql']);
            return { ok: true };
        """.trimIndent())
        s.close()
    }

    @Test
    fun aTwoLineFixToABundleKeepsTheDataAndUndoRestoresCodeAndDataTogether() {
        val app = installBundle()
        writeData(app, "dados-da-1.0.0")
        val www = c.container.repository.wwwDir(app.id)
        val html = File(www, "index.html").readText()
        val qj = File(www, "quil.json").readText()
        val ops = JSONArray()
            .put(JSONObject().put("op", "edit").put("path", "index.html").put("sha256", sha(html)).put("hunks", JSONArray().put(hunk(html, buggy, fixed))))
            .put(JSONObject().put("op", "edit").put("path", "quil.json").put("sha256", sha(qj)).put("hunks", JSONArray().put(hunk(qj, qj.split('\n')[0], manifest("1.0.1")))))
        val pf = patchFile("com.teste.patch.pacote", ops, migration = true)

        val plan = runBlocking { installer.preview(app.id, pf) }
        assertTrue(plan.problems.toString(), plan.ok)
        assertEquals(listOf("index.html", "quil.json"), plan.changes.map { it.path })
        val r = runBlocking { installer.apply(app.id, pf) }
        assertEquals("1.0.1", r.app.version)
        assertTrue("o patch guardou a cópia com os dados (migração declarada)", r.undoHasData && r.undoVersion != null)
        assertTrue(File(www, "index.html").readText().contains(fixed))
        assertEquals("o arquivo que o patch não tocou continua", "export const x = 1;\n", File(www, "js/util.js").readText())
        assertEquals("os dados do app continuam depois do patch", "dados-da-1.0.0|dados-da-1.0.0-sql", readData(app))
        // o Desfazer continua disponível para quem sair e voltar (outra instância do instalador)
        val pending = runBlocking { PatchInstaller(c, c.container.repository, c.container.stager).pendingUndo(app.id) }
        assertEquals(r.undoVersion, pending?.undoVersion)
        assertEquals("1.0.1", pending?.patchedVersion)

        // o mesmo patch de novo: a base agora é a 1.0.1 → recusado, nada muda
        try { runBlocking { installer.apply(app.id, pf) }; throw AssertionError("aplicou duas vezes") }
        catch (e: QuilPatchFormat.PatchException) { assertEquals("base_mismatch", e.code); assertTrue(e.message!!, e.message!!.contains("parte da versão 1.0.0")) }
        assertEquals("1.0.1", runBlocking { c.container.repository.get(app.id) }!!.version)

        // a "migração" do app grava dados novos; o Desfazer volta código E dados ao que eram antes do patch
        writeData(app, "dados-migrados-1.0.1")
        runBlocking { installer.undo(app.id, r.undoVersion!!, r.undoHasData) }
        val back = runBlocking { c.container.repository.get(app.id) }!!
        assertEquals("1.0.0", back.version)
        assertTrue(File(www, "index.html").readText().contains(buggy))
        assertEquals("arquivo e banco voltam juntos", "dados-da-1.0.0|dados-da-1.0.0-sql", readData(app))
        assertEquals("depois do Desfazer não sobra Desfazer", null, runBlocking { installer.pendingUndo(app.id) })
    }

    @Test
    fun aSingleFileAppIsPatchedAndAPatchThatLiesAboutTheVersionIsRefusedWithoutChangingAnything() {
        val app = quil.installHtml(page("1.0.0", true), emptySet())
        val www = c.container.repository.wwwDir(app.id)
        val html = File(www, "index.html").readText()
        val manifestLine = html.split('\n').first { it.contains("quil+json") }
        // mente: diz 1.0.1 mas não muda a versão no manifesto
        val liar = patchFile("com.teste.patch.copos", JSONArray().put(JSONObject().put("op", "edit").put("path", "index.html").put("sha256", sha(html)).put("hunks", JSONArray().put(hunk(html, buggy, fixed)))))
        try { runBlocking { installer.apply(app.id, liar) }; throw AssertionError("aceitou versão mentirosa") }
        catch (e: QuilPatchFormat.PatchException) { assertEquals("version_mismatch", e.code) }
        assertEquals("nada mudou", html, File(www, "index.html").readText())
        assertEquals("1.0.0", runBlocking { c.container.repository.get(app.id) }!!.version)

        val honest = patchFile("com.teste.patch.copos", JSONArray().put(JSONObject().put("op", "edit").put("path", "index.html").put("sha256", sha(html))
            .put("hunks", JSONArray().put(hunk(html, manifestLine, manifestLine.replace("\"1.0.0\"", "\"1.0.1\""))).put(hunk(html, buggy, fixed)))))
        val r = runBlocking { installer.apply(app.id, honest) }
        assertEquals("1.0.1", r.app.version)
        assertFalse("continua app de arquivo único", r.app.isBundle)
        assertTrue(File(www, "index.html").readText().contains(fixed))
        // o app abre e o código corrigido roda
        val s = quil.open(r.app)
        assertEquals(5, s.obj("somar(5); return { t: total };").getInt("t"))
        s.close()
        // sem migração, o Desfazer volta só o código: o que o usuário gravou depois do patch continua
        assertFalse("patch sem migração não promete voltar dados", r.undoHasData)
        writeData(r.app, "gravado-depois-do-patch")
        val pending = runBlocking { installer.pendingUndo(app.id) }!!
        assertFalse(pending.hasData)
        runBlocking { installer.undo(app.id, pending.undoVersion, pending.hasData) }
        assertEquals("1.0.0", runBlocking { c.container.repository.get(app.id) }!!.version)
        assertEquals("gravado-depois-do-patch|gravado-depois-do-patch-sql", readData(r.app))
        // reaplica (a base voltou a ser a 1.0.0) para seguir com o caso do arquivo extra
        val again = runBlocking { installer.apply(app.id, honest) }
        assertEquals("1.0.1", again.app.version)
        // um arquivo extra num app de arquivo único não é aceito
        val extra = File(c.cacheDir, "extra.quilpatch")
        val h2 = File(www, "index.html").readText()
        ZipOutputStream(extra.outputStream()).use { z ->
            val m = JSONObject().put("format", QuilPatchFormat.FORMAT).put("app", JSONObject().put("id", "com.teste.patch.copos").put("fromVersion", "1.0.1").put("toVersion", "1.0.2"))
                .put("operations", JSONArray().put(JSONObject().put("op", "put").put("path", "outro.js").put("sha256", JSONObject.NULL)))
            z.putNextEntry(ZipEntry(QuilPatchFormat.MANIFEST)); z.write(m.toString().toByteArray()); z.closeEntry()
            z.putNextEntry(ZipEntry("files/outro.js")); z.write("1".toByteArray()); z.closeEntry()
        }
        try { runBlocking { installer.apply(app.id, extra) }; throw AssertionError("aceitou arquivo extra") }
        catch (e: QuilPatchFormat.PatchException) { assertEquals("invalid", e.code) }
        assertEquals(h2, File(www, "index.html").readText())
    }

    @Test
    fun anUpdateInterruptedMidSwapIsUndoneOrConfirmedFromTheJournalAtStartup() {
        val repo = c.container.repository
        val app = installBundle()
        val dir = repo.appDir(app.id)
        val www = repo.wwwDir(app.id)
        val original = File(www, "index.html").readText()
        // 1) morreu DEPOIS de trocar as pastas e ANTES de gravar o banco: www é a nova, www.old a antiga, banco antigo → desfaz
        www.copyTree(File(dir, "www.old"))
        File(www, "index.html").writeText("código novo pela metade")
        File(dir, AppRepository.SWAP_JOURNAL).writeText(JSONObject().put("target", "hash-da-versao-nova").put("at", System.currentTimeMillis()).put("snapshot", "").toString())
        val r1 = runBlocking { repo.recoverInterruptedSwaps() }
        assertEquals(listOf("${app.id}: desfeita"), r1)
        assertEquals(original, File(www, "index.html").readText())
        assertFalse(File(dir, "www.old").exists())
        assertFalse(File(dir, AppRepository.SWAP_JOURNAL).exists())
        // 2) morreu DEPOIS de gravar o banco e antes de limpar: banco já é a versão nova → confirma, só limpa
        www.copyTree(File(dir, "www.old"))
        val entity = runBlocking { repo.get(app.id) }!!
        File(dir, AppRepository.SWAP_JOURNAL).writeText(JSONObject().put("target", entity.sha256).put("at", entity.updatedAt).put("snapshot", "").toString())
        val r2 = runBlocking { repo.recoverInterruptedSwaps() }
        assertEquals(listOf("${app.id}: confirmada"), r2)
        assertEquals(original, File(www, "index.html").readText())
        assertFalse(File(dir, "www.old").exists())
        // 3) morreu entre renomear www→www.old e pôr a nova no lugar: não há www → volta a antiga
        assertTrue(www.renameTo(File(dir, "www.old")))
        File(dir, AppRepository.SWAP_JOURNAL).writeText(JSONObject().put("target", "outro").put("at", System.currentTimeMillis()).toString())
        assertEquals(listOf("${app.id}: desfeita"), runBlocking { repo.recoverInterruptedSwaps() })
        assertEquals(original, File(www, "index.html").readText())
        // e o app abre normalmente
        val s = quil.open(app)
        assertEquals(0, s.obj("return { t: total };").getInt("t"))
        s.close()
        assertTrue("sem diário pendente, nada a fazer", runBlocking { repo.recoverInterruptedSwaps() }.isEmpty())
    }

    @Test
    fun theTextForTheAiNumbersEveryLineCarriesHashesAndErrorsWithoutSecretsAndSaysWhatWasCut() {
        val app = installBundle()
        val www = c.container.repository.wwwDir(app.id)
        c.container.diagnostics.record(app, "ERROR", "js", "page", "falhou ao somar token=abc123segredo456", stack = "at somar (index.html:9)", file = "index.html", line = 9)
        Thread.sleep(800) // o registro grava numa thread própria
        val full = com.santiovox.quilproduction.runtime.RepairPackage.text(c, c.container.diagnostics, c.container.limitations, app, www, com.santiovox.quilproduction.runtime.RepairPackage.TEXT_FILE_BYTES)
        val html = File(www, "index.html").readText()
        val n = html.split('\n').size
        assertTrue(full, full.contains("=== index.html · $n linhas · sha256 ${QuilPatchFormat.sha256(html.toByteArray())} ==="))
        val line = lineOf(html, buggy)
        assertTrue("linha numerada", full.lines().any { it.trimStart().startsWith("$line| $buggy") })
        assertTrue(full.contains("=== js/util.js · "))
        assertTrue("o erro aparece", full.contains("falhou ao somar") && full.contains("(index.html:9)"))
        assertFalse("o segredo não sai", full.contains("abc123segredo456"))
        assertTrue("o prompt pede o menor patch", full.contains(".quilpatch"))
        assertFalse(full.contains("[TEXTO CORTADO"))
        // pequeno demais: corta e diz quais arquivos ficaram de fora
        val small = com.santiovox.quilproduction.runtime.RepairPackage.text(c, c.container.diagnostics, c.container.limitations, app, www, full.indexOf("## Código instalado") + 200)
        assertTrue(small, small.contains("[TEXTO CORTADO") && small.contains("js/util.js"))
        assertTrue("erros vêm antes do código e não se perdem no corte", small.contains("falhou ao somar"))
    }
}
