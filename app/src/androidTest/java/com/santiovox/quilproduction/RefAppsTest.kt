package com.santiovox.quilproduction

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.data.InstallMode
import com.santiovox.quilproduction.runtime.Diagnostics
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Os 25 apps de referência da V5 (exemplos/referencia-v5) no emulador: cada um é importado pelo importador de verdade, abre
 * com o SDK, não registra erro não tratado ao carregar e executa o PRÓPRIO caso negativo (botão #neg-rodar), que tem de
 * terminar com "CONFERE" (a recusa esperada) e nunca com "DIVERGENTE". As permissões declaradas são concedidas como o usuário
 * faria ao usar; as confirmações do Quil que aparecerem são respondidas "sim". Não prova o fluxo principal de quem depende de
 * hardware, conta ou modelo (veja exemplos/referencia-v5/LEIA-ME.md).
 */
@RunWith(Parameterized::class)
class RefAppsTest(private val name: String) {
    companion object {
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun apps(): List<Array<Any>> {
            val assets = InstrumentationRegistry.getInstrumentation().context.assets
            val list = assets.list("")!!.filter { Regex("^\\d\\d-.+").matches(it) }.sorted()
            return list.map { arrayOf<Any>(it) }
        }
    }

    private val quil = QuilHarness()
    private val c = quil.context
    private val testAssets = InstrumentationRegistry.getInstrumentation().context.assets

    @After
    fun tearDown() = quil.cleanUp()

    private fun install(): AppEntity = runBlocking {
        val staged = if (name.endsWith(".html")) {
            c.container.stager.stageText(testAssets.open(name).readBytes().toString(Charsets.UTF_8))
        } else {
            // pasta de pacote (05): zip montado como o pack.py da skill faria
            val zip = File(c.externalCacheDir!!, "$name-${System.nanoTime()}.quil")
            ZipOutputStream(zip.outputStream()).use { z ->
                fun walk(dir: String, rel: String) {
                    val kids = testAssets.list(dir).orEmpty()
                    if (kids.isEmpty()) {
                        z.putNextEntry(ZipEntry(rel)); testAssets.open(dir).use { it.copyTo(z) }; z.closeEntry()
                    } else kids.forEach { walk("$dir/$it", if (rel.isEmpty()) it else "$rel/$it") }
                }
                walk(name, "")
            }
            c.container.stager.stageUri(Uri.fromFile(zip)).also { zip.deleteOnExit() }
        }
        assertTrue("$name: requisitos bloqueiam a instalação: ${staged.blockers}", staged.blockers.isEmpty())
        // o usuário toca em "Permitir" no diálogo do Android: sem isso o diálogo do sistema fica aberto e o caso trava
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        staged.request.declaredPermissions.mapNotNull { QuilPermission.fromId(it) }.flatMap { it.androidPermissions }.distinct()
            .forEach { runCatching { ui.grantRuntimePermission(c.packageName, it) } }
        c.container.repository.install(staged.request, InstallMode.New, staged.request.declaredPermissions.toSet())
            .also { quil.installedIds().add(it.id) }
    }

    private fun errorsOf(app: AppEntity) = c.container.diagnostics.query(appId = app.id, limit = 200)
        .filter { !it.isFeedback && Diagnostics.severityRank(it.severity) >= Diagnostics.severityRank("ERROR") }

    @Test
    fun importsOpensWithoutErrorsAndItsNegativeCaseConfirms() {
        val app = install()
        assertTrue("$name: manifesto com o id de referência", app.manifestId.startsWith("com.quil.referencia."))
        assertEquals("1.0.0", app.version)
        val s = quil.open(app)
        val page = s.obj(
            """
            await new Promise(r => setTimeout(r, 1500));
            const aviso = [...document.querySelectorAll('*')].some(e => e.children.length === 0 && /abra (este app )?no quil/i.test(e.textContent || '') && e.offsetParent !== null);
            return { title: document.title, main: !!document.querySelector('main'), neg: !!document.getElementById('neg-rodar'), aviso };
            """.trimIndent(),
        )
        assertTrue("$name: tem <main> (${page})", page.getBoolean("main"))
        assertTrue("$name: tem o caso negativo executável", page.getBoolean("neg"))
        assertFalse("$name: mostra 'abra no Quil' DENTRO do Quil", page.getBoolean("aviso"))
        Thread.sleep(600)
        assertEquals("$name: erro não tratado ao carregar: ${errorsOf(app).map { it.message.take(200) }}", 0, errorsOf(app).size)

        val r: JSONObject = s.jsConfirming(
            "ref $name",
            """
            const b = document.getElementById('neg-rodar');
            b.scrollIntoView(); b.click();
            const out = document.getElementById('neg-saida') || document.querySelector('#neg-rodar ~ [role=status]');
            const t0 = Date.now();
            while (Date.now() - t0 < 170000) {
              const t = (out && out.textContent || '').trim();
              if (/^(CONFERE|DIVERGENTE)/.test(t)) return { texto: t };
              await new Promise(r => setTimeout(r, 250));
            }
            return { texto: 'SEM RESULTADO: ' + (out && out.textContent) };
            """.trimIndent(),
            timeoutMs = 200_000,
        )
        val texto = r.getString("texto")
        android.util.Log.i("QuilRef", "$name → $texto")
        assertTrue("$name: caso negativo → $texto", texto.startsWith("CONFERE"))
        val after = errorsOf(app)
        assertEquals("$name: erro não tratado durante o caso negativo: ${after.map { it.message.take(200) }}", 0, after.size)
    }
}
