package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.WebEngine
import com.santiovox.quilproduction.runtime.WebEngines
import com.santiovox.quilproduction.runtime.WebViewFactory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** O cofre do Android por trás de Quil.crypto: o que entra volta igual em qualquer tamanho, e o que foi mexido é recusado. */
@RunWith(AndroidJUnit4::class)
class VaultTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun everySizeComesBackTheSameInBothEngines() {
        for (e in WebEngine.entries.filter { if (it == WebEngine.WEBVIEW) WebViewFactory.unsupportedReason() == null else com.santiovox.quilproduction.gecko.GeckoEngine.unavailable(quil.context) == null }) {
            val a = quil.install("Cofre ${e.id}"); runBlocking { WebEngines.choose(quil.context, a.id, e) }; val s = quil.open(a); assertEquals(e, s.page.engine)
            val r = s.js(
                "await Quil.crypto.createKey('t', { type: 'aes', overwrite: true }); const out = {}; for (const n of [0, 1, 1000, 32767, 32768, 65536, 100001, 262144, 524288, 700000, 2097152]) { " +
                    "const d = new Uint8Array(n); for (let i = 0; i < n; i++) d[i] = (i * 31 + (i >> 8)) & 255; " +
                    "try { const box = await Quil.crypto.encrypt('t', d); const b = await Quil.crypto.decrypt('t', box); let bad = b.length === n ? 0 : 1; for (let i = 0; i < n && !bad; i++) if (b[i] !== d[i]) bad = 1; out[n] = bad ? 'DIFERENTE' : 'ok'; } " +
                    "catch (x) { out[n] = x.code + ': ' + x.message; } } return JSON.stringify(out);",
                180_000,
            ) as String
            Log.i("QuilTeste", "[${e.id}] cofre: $r")
            val j = org.json.JSONObject(r); assertTrue(r, j.getString("2097152").startsWith("too_large")); j.remove("2097152") // acima do limite: recusa clara, nunca um pedaço
            assertEquals(e.id, "ok", j.keys().asSequence().map { j.getString(it) }.distinct().joinToString())
            val changed = s.js(
                "const box = await Quil.crypto.encrypt('t', new Uint8Array(200000)); const d = typeof box.data === 'string' ? Uint8Array.from(atob(box.data), c => c.charCodeAt(0)) : box.data.slice(); d[150000] ^= 1; " +
                    "try { await Quil.crypto.decrypt('t', Object.assign({}, box, { data: d })); return 'ABRIU'; } catch (x) { return x.code; }", 60_000,
            )
            assertEquals("${e.id}: conteúdo alterado", "bad_data", changed); s.close()
        }
    }
}
