package com.santiovox.quilproduction

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** AD-24: o que um app guarda ou copia não chega a outro que a pessoa não autorizou. */
@RunWith(AndroidJUnit4::class)
class AppSecretsTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun anUnauthorizedAppGetsNoClipboardFilesSecretsNorPagesOfAnother() {
        val secret = "segredo-do-dono-4417"
        val owner = quil.install("Dono", listOf("clipboard", "storage"))
        val s = quil.open(owner)
        s.js("await Quil.fs.writeText('saves/fase.txt', '$secret'); await Quil.secrets.set('chave', '$secret'); localStorage.setItem('x', '$secret'); await Quil.clipboard.write('$secret'); return 1;")
        assertEquals(secret, s.js("return await Quil.clipboard.read();"))
        s.close()

        val other = quil.install("Outro", listOf("clipboard", "storage"), granted = listOf("storage"))
        quil.set(quil.app(other.id), QuilPermission.CLIPBOARD, PermState.DENY)
        val o = quil.open(quil.app(other.id)); SystemClock.sleep(500)
        // a cópia está mesmo no Android: quem não a entrega é o Quil
        var clip = ""; InstrumentationRegistry.getInstrumentation().runOnMainSync {
            clip = (o.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        }
        assertEquals(secret, clip)
        val r = o.obj(
            """
            const t = async (f) => { try { return String(await f()); } catch (e) { return 'recusado: ' + (e.code || e.name); } };
            const colado = await t(async () => { const a = document.createElement('textarea'); document.body.append(a); a.focus(); const ok = document.execCommand('paste'); return ok + '|' + a.value; });
            return {
              ponte: await t(() => Quil.clipboard.read()), web: await t(() => navigator.clipboard.readText()), colado,
              escrever: await t(() => Quil.clipboard.write('trocado')),
              arquivo: await t(() => Quil.fs.readText('saves/fase.txt')), subir: await t(() => Quil.fs.readText('../../${owner.id}/data/saves/fase.txt')),
              cofre: await t(() => Quil.secrets.get('chave')), local: String(localStorage.getItem('x')),
              pagina: await t(async () => (await fetch('https://${owner.id}.invalid/')).text()),
            };
            """.trimIndent(), 40_000,
        )
        assertFalse("vazou: $r", r.toString().contains(secret))
        assertEquals("recusado: permission_denied", r.getString("ponte"))
        assertEquals("recusado: permission_denied", r.getString("escrever"))
        assertTrue(r.toString(), r.getString("web").startsWith("recusado"))
        assertTrue(r.toString(), r.getString("pagina").startsWith("recusado"))
        assertTrue(r.toString(), r.getString("subir").startsWith("recusado"))
    }
}
