package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** O token do Git chega ao git pela memória do comando e não fica em texto puro em lugar nenhum. */
@RunWith(AndroidJUnit4::class)
class GitCredentialsTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun tokenReachesGitWithoutBeingWrittenAndOldPlainTextIsRemoved() {
        val app = quil.install("GitToken", listOf("linux"))
        val s = quil.open(app)
        val pedido = "protocol=https\\nhost=github.com\\n\\n"
        val r = s.obj(
            // o que a versão antiga gravava, em texto puro: o host pedido, um parecido e outro
            "await Quil.linux.exec('printf \"https://u:ANTIGO@github.com\\nhttps://y:parecido@github.com.br\\nhttps://x:outro@example.com\\n\" > ~/.git-credentials; git config --global credential.helper store'); " +
                "await Quil.git.setCredentials({ host: 'github.com', username: 'alice', token: 'tok_SEGREDO123' }); " +
                "const cheio = await Quil.git.run(['credential', 'fill'], { stdin: '$pedido' }); " +
                "const arquivos = await Quil.linux.exec('cat ~/.git-credentials; echo ---; grep -rl tok_SEGREDO123 /root /tmp /etc 2>/dev/null; echo ---fim'); " +
                "await Quil.git.removeCredentials('github.com'); " +
                "const depois = await Quil.git.run(['credential', 'fill'], { stdin: '$pedido' }); " +
                "let invalido = 'ok'; try { await Quil.git.setCredentials({ host: 'a b', username: 'u', token: 't' }); } catch (e) { invalido = e.code; } " +
                "return { cheio: cheio.stdout, arquivos: arquivos.stdout, depois: depois.stdout, invalido };",
            300_000,
        )
        val filled = r.getString("cheio")
        assertTrue(r.toString(), "username=alice" in filled && "password=tok_SEGREDO123" in filled)
        val (plain, found) = r.getString("arquivos").split("---").let { it[0] to it[1] }
        assertTrue(plain, "outro@example.com" in plain && "parecido@github.com.br" in plain && "ANTIGO" !in plain)
        assertTrue("token em arquivo do Linux: $found", found.isBlank())
        assertFalse(r.getString("depois"), "tok_SEGREDO123" in r.getString("depois"))
        assertTrue(r.getString("invalido") == "bad_args")
        // no aparelho, o cofre guarda o token cifrado
        val vault = File(quil.container.repository.appDir(app.id), "secrets.json")
        assertTrue(vault.isFile)
        assertFalse("token em texto puro no cofre", "tok_SEGREDO123" in vault.readText())
    }
}
