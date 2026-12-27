package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.Diagnostics
import com.santiovox.quilproduction.runtime.DiagnosticsModule
import com.santiovox.quilproduction.runtime.FeedbackInput
import com.santiovox.quilproduction.runtime.Redactor
import com.santiovox.quilproduction.ui.notesDiff
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Central Feedback e Erros: máscara de segredos, agrupamento de erros iguais, validação de feedback, notas por versão. */
class DiagnosticsUnitTest {
    @Test
    fun secretsAreMaskedInEveryKnownFormat() {
        val cases = mapOf(
            "Authorization: Bearer abcdefghijklmnop123" to "abcdefghijklmnop123",
            "headers {\"authorization\":\"Basic dXNlcjpwYXNz\"}" to "dXNlcjpwYXNz",
            "url?token=abc123segredo&x=1" to "abc123segredo",
            "{\"password\": \"hunter2\"}" to "hunter2",
            "senha=minhaSenha99" to "minhaSenha99",
            "jwt eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.dozjgNryP4J3jVmNHl0w5N_XgL0n3I9PlFUP0THsR8U" to "eyJhbGciOiJIUzI1NiJ9",
            "git https://usuario:ghp_abcdefghijklmnopqrstuvwxyz0123@github.com/x" to "ghp_abcdefghijklmnopqrstuvwxyz0123",
            "chave sk-ant-api03-abcdefghijklmnopqrstuv" to "sk-ant-api03-abcdefghijklmnopqrstuv",
            "AWS AKIAABCDEFGHIJKLMNOP fim" to "AKIAABCDEFGHIJKLMNOP",
            "-----BEGIN OPENSSH PRIVATE KEY-----\nb3BlbnNzaC1rZXk\n-----END OPENSSH PRIVATE KEY-----" to "b3BlbnNzaC1rZXk",
        )
        for ((text, secret) in cases) {
            val out = Redactor.clean(text)!!
            assertFalse("vazou em: $out", secret in out)
            assertTrue(out, Redactor.MASK in out)
        }
        // texto comum passa intacto
        assertEquals("TypeError: x is undefined at main.js:12", Redactor.clean("TypeError: x is undefined at main.js:12"))
    }

    @Test
    fun theSameProblemWithDifferentNumbersHasTheSameFingerprint() {
        val a = Diagnostics.fingerprint("app", "error", "js", null, "Falhou no item 12 após 300 ms", "/main.js", 10)
        val b = Diagnostics.fingerprint("app", "error", "js", null, "Falhou no item 7 após 41 ms", "/main.js", 10)
        val outraLinha = Diagnostics.fingerprint("app", "error", "js", null, "Falhou no item 7 após 41 ms", "/main.js", 11)
        val outroApp = Diagnostics.fingerprint("outro", "error", "js", null, "Falhou no item 12 após 300 ms", "/main.js", 10)
        assertEquals(a, b)
        assertNotEquals(a, outraLinha)
        assertNotEquals(a, outroApp)
    }

    @Test
    fun feedbackFromTheSdkIsValidatedAndTrimmed() {
        val ok = FeedbackInput.from(JSONObject().put("type", "bug").put("title", "x".repeat(500)).put("rating", 5).put("priority", "high"))
        assertEquals(200, ok.title.length)
        assertEquals(5, ok.rating)
        for (bad in listOf(JSONObject().put("type", "spam"), JSONObject().put("rating", 9), JSONObject().put("priority", "urgentíssimo"))) {
            val r = runCatching { FeedbackInput.from(bad) }
            assertTrue(bad.toString(), r.exceptionOrNull()?.let { it is com.santiovox.quilproduction.runtime.BridgeException && it.code == "bad_args" } == true)
        }
        // o texto inicial sugerido ao formulário nunca falha
        assertEquals("other", FeedbackInput.from(JSONObject().put("type", "spam"), lenient = true).type)
        assertEquals(listOf("TRACE", "DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL"), Diagnostics.SEVERITIES)
        assertTrue("validated" in Diagnostics.STATES && "fixed_by_developer" in Diagnostics.STATES)
    }

    @Test
    fun filesLoseTheVirtualOriginAndNotesShowWhatChanged() {
        assertEquals("/js/app.js", DiagnosticsModule.shortFile("https://abc123.invalid/js/app.js"))
        assertEquals("blob:x", DiagnosticsModule.shortFile("blob:x"))
        val v1 = JSONObject().put("changes", JSONArray().put("a")).put("pending", JSONArray().put("p1").put("p2")).put("tests", "manual")
        val v2 = JSONObject().put("changes", JSONArray().put("a").put("b")).put("pending", JSONArray().put("p2")).put("limits", "sem GPS")
        val diff = notesDiff(v2, v1)
        assertTrue(diff.toString(), "+ changes: b" in diff && "− pending: p1" in diff && "+ limits" in diff && "− tests" in diff)
    }

    @Test
    fun browserAdviceIsNotAnAppError() {
        val level = com.santiovox.quilproduction.runtime.PageConsole.Companion::levelOf
        for (m in listOf("Ignored attempt to cancel a touchstart event with cancelable=false, for example because scrolling is in progress and cannot be interrupted.",
            "[Intervention] Slow network is detected.", "ResizeObserver loop completed with undelivered notifications.")) assertEquals(m, "warn", level("error", m))
        for (m in listOf("Uncaught TypeError: x is not a function", "falhou: Ignored attempt to cancel a touchstart event", "erro meu")) assertEquals(m, "error", level("error", m))
        assertEquals("log", level("log", "[Violation] qualquer"))
    }
}
