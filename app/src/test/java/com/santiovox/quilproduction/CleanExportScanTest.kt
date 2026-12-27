package com.santiovox.quilproduction

import com.santiovox.quilproduction.exporter.CleanExport
import com.santiovox.quilproduction.exporter.SecretScan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Item 02: a prévia da exportação diz ONDE há segredo embutido e QUE endereços o código cita, sem nunca mostrar o valor. */
class CleanExportScanTest {
    private fun kinds(text: String) = SecretScan.find(text, "app.js").map { it.line to it.kind }

    @Test
    fun knownKeysTokensAndCredentialsAreFoundWithLineAndKindOnly() {
        val text = listOf(
            "const a = 1;",
            "const apiKey = \"sk-abcdefghijklmnopqrstuvwx123456\";",
            "fetch(u, { headers: { Authorization: 'Bearer abcdefghijklmnop12345' } });",
            "const url = 'https://usuario:senha123@servidor.exemplo.com/x';",
            "const jwt = 'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.abcdefghijklmnop';",
            "-----BEGIN PRIVATE KEY-----",
            "var password = \"minhasenhaaqui\";",
        ).joinToString("\n")
        val found = kinds(text)
        assertTrue(found.toString(), (2 to "chave de serviço conhecida") in found)
        assertTrue(found.toString(), (3 to "cabeçalho Authorization com valor") in found)
        assertTrue(found.toString(), (4 to "usuário e senha numa URL") in found)
        assertTrue(found.toString(), (5 to "JWT") in found)
        assertTrue(found.toString(), (6 to "chave privada") in found)
        assertTrue(found.toString(), (7 to "senha, chave ou token escrito no código") in found)
        assertFalse("linha sem segredo", found.any { it.first == 1 })
        // o resultado não carrega o valor: só arquivo, linha e tipo
        val hit = SecretScan.find(text, "app.js").first()
        assertEquals("app.js", hit.file)
        val textFields = CleanExport.SecretHit::class.java.declaredFields.filter { it.type == String::class.java }.map { it.name }.toSet()
        assertEquals(setOf("file", "kind"), textFields)
    }

    @Test
    fun namesAndPlaceholdersThatAreNotSecretsAreIgnored() {
        val text = listOf(
            "const token = getToken();",
            "const password = \"your-password-here\";",
            "const apiKey = \"xxxxxxxxxxxx\";",
            "const secret = process.env.SECRET;",
            "const senha = '{{senha}}';",
            "const key = \"abc\";",
            "<input type=\"password\" name=\"password\">",
            "button.dataset.token = tokenFromServer;",
        ).joinToString("\n")
        assertEquals(emptyList<Pair<Int, String>>(), kinds(text))
    }

    @Test
    fun externalHostsAreListedOnceAndQuietOnesAreIgnored() {
        val text = """
            <script src="https://cdn.jsdelivr.net/npm/x@1/x.js"></script>
            <svg xmlns="http://www.w3.org/2000/svg"></svg>
            fetch("https://api.exemplo.com/v1"); fetch('https://api.exemplo.com/v2');
            new WebSocket("wss://tempo-real.exemplo.org:8443/s");
            const local = "http://localhost:3000/"; const meu = "https://abc123.invalid/x";
        """.trimIndent()
        assertEquals(setOf("api.exemplo.com", "cdn.jsdelivr.net", "tempo-real.exemplo.org"), CleanExport.hostsIn(text, "abc123"))
    }
}
