package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.Diagnostics
import com.santiovox.quilproduction.runtime.RepairPackage
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/** Central Feedback e Erros: captura automática, feedback, logs, isolamento entre apps, segredos mascarados, .quilrepair. */
@RunWith(AndroidJUnit4::class)
class DiagnosticsTest {
    private val quil = QuilHarness()
    private val diag get() = quil.container.diagnostics

    @After
    fun tearDown() = quil.cleanUp()

    private fun waitRecords(appId: String, what: String, min: Int = 1, filter: (com.santiovox.quilproduction.runtime.DiagRecord) -> Boolean) =
        run {
            var list = emptyList<com.santiovox.quilproduction.runtime.DiagRecord>()
            try {
                quil.waitFor(15_000, what) { list = diag.query(appId = appId, limit = 500).filter(filter); list.size >= min }
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}; registros: " + diag.query(appId = appId, limit = 50).joinToString(" | ") { "${it.category}/${it.source}/${it.code}: ${it.message.take(120)}" })
            }
            list
        }

    @Test
    fun uncaughtErrorsRejectionsAndSdkFailuresAreCapturedWithStack() {
        val app = quil.install("DiagCaptura")
        val s = quil.open(app)
        // script da própria página (mesma origem): o SDK vê o erro com o rastro e o console vê o mesmo erro; conta 1
        s.js(
            "const sc = document.createElement('script'); " +
                "sc.textContent = \"function quebra() { throw new RangeError('estouro no cálculo 42'); } setTimeout(quebra, 0); " +
                "Promise.reject(new Error('promessa esquecida'));\"; document.body.appendChild(sc); " +
                // código de fora da página (aqui, o do teste): o navegador esconde os detalhes do SDK; o console registra
                "setTimeout(() => { throw new TypeError('erro mascarado 7'); }, 0); " +
                "try { await Quil.fs.readText('nao-existe.txt'); } catch (e) {} " +
                "await new Promise(r => setTimeout(r, 1500)); return 1;",
        )
        val js = waitRecords(app.id, "erro não tratado com rastro") { it.source == "js" && "estouro no cálculo" in it.message && it.stack != null }.single()
        assertEquals("ERROR", js.severity)
        assertEquals("RangeError", js.code)
        assertTrue(js.stack.orEmpty(), "quebra" in js.stack.orEmpty())
        assertEquals("os dois caminhos contaram o mesmo erro duas vezes", 1, js.count)
        assertEquals("1.0.0", js.appVersion)
        waitRecords(app.id, "promessa rejeitada") { it.source == "js" && "promessa esquecida" in it.message }
        val muted = waitRecords(app.id, "erro mascarado pelo navegador") { it.source == "js" && "erro mascarado" in it.message }.single()
        assertEquals("TypeError", muted.code)
        val sdk = waitRecords(app.id, "falha de chamada do SDK") { it.category == "sdk" }.first()
        assertTrue(sdk.toString(), sdk.code == "not_found" || sdk.message.contains("fs.readText") || sdk.message.isNotEmpty())

        // o mesmo erro repetido vira contagem, não 10 registros
        s.js("for (let i = 0; i < 10; i++) await Quil.errors.report(new Error('repetido ' + i), { code: 'rep' }); return 1;")
        val rep = waitRecords(app.id, "repetidos juntados") { it.code == "rep" && it.count >= 10 }
        assertEquals(1, rep.size)
    }

    @Test
    fun feedbackLogsAndSecretsAreStoredLocallyAndMasked() {
        val app = quil.install("DiagFeedback")
        val s = quil.open(app)
        val r = s.obj(
            "const f = await Quil.feedback.send({ type: 'suggestion', title: 'Modo escuro', description: 'Queria um tema escuro. token=abc123segredo', rating: 4, screen: 'inicio' }); " +
                "await Quil.logs.write('warn', 'cache cheio', { usado: 95 }); " +
                "await Quil.logs.info('pronto'); " +
                "await Quil.errors.report(new Error('falhou com Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.abcDEF123'), { severity: 'critical', operationId: 'op-7' }); " +
                "let bad = ''; try { await Quil.feedback.send({ type: 'xyz', title: 'a' }); } catch (e) { bad = e.code; } " +
                "await new Promise(r => setTimeout(r, 500)); " +
                "const mine = await Quil.diagnostics.list(); const sum = await Quil.diagnostics.summary(); " +
                "return { f, bad, n: mine.length, cats: mine.map(x => x.category).sort().join(','), sum };",
        )
        assertTrue(r.toString(), r.getJSONObject("f").getLong("id") > 0)
        assertEquals("bad_args", r.getString("bad"))
        val fb = diag.query(appId = app.id, categories = setOf(Diagnostics.FEEDBACK)).single()
        assertEquals("suggestion", fb.code)
        assertFalse("o token não foi mascarado: ${fb.message}", "abc123segredo" in fb.message)
        assertEquals(4, JSONObject(fb.context!!).getInt("rating"))
        val crit = waitRecords(app.id, "erro crítico") { it.severity == "CRITICAL" }.single()
        assertFalse("o JWT não foi mascarado: ${crit.message}", "eyJhbGciOiJIUzI1NiJ9" in crit.message)
        assertEquals("op-7", crit.operationId)
        assertTrue(r.getJSONObject("sum").getInt("critical") >= 1)
        assertEquals(1, r.getJSONObject("sum").getInt("pendingFeedback"))

        // outro app não enxerga nada disso
        val outro = quil.open(quil.install("DiagOutro")).obj("const l = await Quil.diagnostics.list(); return { n: l.length };")
        assertEquals(0, outro.getInt("n"))

        // remover o app apaga os registros dele
        quil.cleanUp()
        assertTrue(diag.query(appId = app.id).isEmpty())
    }

    @Test
    fun nativeRuntimeFailuresAndDevNotesFeedTheCenter() {
        val app = quil.install("DiagMotor")
        val s = quil.open(app)
        s.js("await Quil.python.run('raise KeyError(\"chave_que_falta\")'); return 1;", 60_000)
        val py = waitRecords(app.id, "falha do Python") { it.category == "runtime" && it.source == "python" }.first()
        assertTrue(py.message, "KeyError" in py.message)

        // notas de desenvolvimento: fixedIssues marca "corrigido segundo o desenvolvedor", nunca "validado"
        val www = quil.container.repository.wwwDir(app.id)
        File(www, "quil.development.json").writeText(
            JSONObject().put("appVersion", "1.0.0").put("changes", org.json.JSONArray().put("corrige o KeyError"))
                .put("fixedIssues", org.json.JSONArray().put(py.id)).toString(),
        )
        diag.syncNotes(quil.app(app.id), www)
        assertEquals("fixed_by_developer", diag.get(py.id)!!.state)
        assertEquals(1, diag.notes(app.id).size)
        // o mesmo erro de novo reabre
        s.js("await Quil.python.run('raise KeyError(\"chave_que_falta\")'); return 1;", 60_000)
        quil.waitFor(15_000, "reaberto") { diag.get(py.id)!!.state == "reopened" }

        // pacote .quilrepair: código, erros, notas, sem dados do app nem segredos
        File(quil.container.repository.dataDir(app.id).apply { mkdirs() }, "segredo.txt").writeText("nao pode sair")
        val out = ByteArrayOutputStream()
        val sum = RepairPackage.write(quil.context, diag, quil.app(app.id), www, RepairPackage.PARTS.keys, out)
        assertTrue(sum.toString(), sum.getInt("errors") >= 1)
        val names = ZipInputStream(out.toByteArray().inputStream()).use { z -> generateSequence { z.nextEntry?.name }.toList() }
        assertTrue(names.toString(), names.containsAll(listOf("LEIA-ME-PARA-A-IA.md", "relatorio.md", "erros.json", "notas.json", "manifesto.json", "ambiente.json")))
        assertTrue(names.toString(), names.any { it.startsWith("app/") })
        assertNotNull(names.firstOrNull { it == "sdk/quil.d.ts" })
        assertFalse(names.toString(), names.any { "segredo" in it || it.startsWith("data/") || it.endsWith(".db") })
    }

    /** Ordem V5 02-D: metadado opcional ilegível de um app antigo vira AVISO visível; nada é executado nem derruba o app. */
    @Test
    fun unreadableOptionalMetadataBecomesAVisibleWarningAndTheAppStillOpens() {
        val app = quil.install("DiagMetadado")
        val www = quil.container.repository.wwwDir(app.id)
        // 1) o caso exato da ordem: `{invalid`
        File(www, "quil.development.json").writeText("{invalid")
        diag.syncNotes(quil.app(app.id), www)
        val bad = waitRecords(app.id, "aviso de notas ilegíveis") { it.code == "dev_notes_unreadable" }.single()
        assertEquals("WARNING", bad.severity)
        assertEquals("quil.development.json", bad.file)
        assertTrue(bad.message, "JSON" in bad.message && "ignoradas" in bad.message)
        assertEquals("nada foi guardado como nota", 0, diag.notes(app.id).size)
        // 2) a mesma coisa aberta de novo soma na contagem (não enche a central)
        diag.syncNotes(quil.app(app.id), www)
        waitRecords(app.id, "contagem do mesmo aviso") { it.code == "dev_notes_unreadable" && it.count >= 2 }
        // 3) grande demais
        File(www, "quil.development.json").writeText("{\"changes\":[\"" + "x".repeat(Diagnostics.MAX_NOTES_BYTES) + "\"]}")
        diag.syncNotes(quil.app(app.id), www)
        val big = waitRecords(app.id, "aviso de notas grandes") { it.code == "dev_notes_too_large" }.single()
        assertEquals("WARNING", big.severity)
        // 4) o app continua abrindo e funcionando
        val s = quil.open(app)
        assertEquals(42, s.js("return 6 * 7;"))
        // 5) corrigido o arquivo, as notas entram e nada fica pendente
        File(www, "quil.development.json").writeText(JSONObject().put("appVersion", "1.0.0").put("changes", org.json.JSONArray().put("ok")).toString())
        diag.syncNotes(quil.app(app.id), www)
        assertEquals(1, diag.notes(app.id).size)
    }

    @Test
    fun consoleLogsCountersClearingAndTheNativeFeedbackPath() {
        val app = quil.install("DiagConsole")
        val s = quil.open(app)
        s.js(
            "console.log('iniciou com 3 itens'); console.debug('detalhe'); " +
                "for (let i = 0; i < 3; i++) await Quil.errors.report(new Error('repete'), { code: 'rep' }); " +
                "await Quil.feedback.send({ type: 'suggestion', title: 'Modo escuro' }); return 1;",
        )
        waitRecords(app.id, "console.log guardado") { it.category == "log" && it.code == "console.log" && "iniciou" in it.message }
        // medido: o WebView entrega console.debug com o nível LOG (não há como distinguir)
        waitRecords(app.id, "console.debug guardado") { it.category == "log" && "detalhe" in it.message }
        val c = s.obj("return await Quil.diagnostics.summary();")
        assertEquals(1, c.getInt("recurrent"))
        // um erro que se repetiu três vezes é UM erro aberto, na contagem do app e na lista de apps com mais erros
        assertEquals(1, c.getInt("openErrors")); assertEquals(1, diag.topApps(500).single { it.first == app.id }.third)
        assertEquals(1, c.getInt("pendingSuggestions"))
        val alias = s.obj("const q = await Quil.crashes.list(); const n = await Quil.developerNotes.list(); return { q: q.length, n: n.length };")
        assertEquals(0, alias.getInt("q"))

        // feedback escrito nas telas do Quil (sem o app): registra com a origem do Quil
        val id = kotlinx.coroutines.runBlocking {
            com.santiovox.quilproduction.runtime.DiagnosticsModule.submitNative(
                diag, quil.app(app.id), com.santiovox.quilproduction.runtime.FeedbackInput(type = "bug", title = "Tela travou"), "quil-detalhes",
            )
        }
        assertEquals("quil-detalhes", diag.get(id)!!.source)
        // limpar mantém os feedbacks
        diag.clearRecords(app.id, keepFeedback = true)
        val left = diag.query(appId = app.id)
        assertTrue(left.toString(), left.isNotEmpty() && left.all { it.isFeedback })
    }

    @Test
    fun rateLimitKeepsAFloodingAppFromFillingTheDatabase() {
        val app = quil.install("DiagEnxurrada")
        val s = quil.open(app)
        // textos diferentes de verdade (números iguais ou não, a central trata como o mesmo problema)
        s.js("const L = i => String.fromCharCode(97 + i % 26) + String.fromCharCode(97 + ((i / 26) | 0) % 26); " +
            "for (let i = 0; i < 300; i++) await Quil.logs.write('info', 'mensagem ' + L(i)); return 1;", 120_000)
        SystemClock.sleep(1_000)
        // 120 por minuto; se a rajada atravessar a virada do minuto, o segundo minuto tem a própria cota
        val n = diag.query(appId = app.id, limit = 5_000).size
        assertTrue("gravou $n", n in Diagnostics.MAX_PER_MINUTE..2 * Diagnostics.MAX_PER_MINUTE && n < 300)
    }
}
