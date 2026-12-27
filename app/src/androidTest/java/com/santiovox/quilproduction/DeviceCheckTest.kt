package com.santiovox.quilproduction

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.perf.DeviceCheck
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.wipe
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** V5 AD-02 e AD-05: um modelo real medido em cada caminho, com a CPU de referência, e a ficha do aparelho feita de provas executadas. */
@RunWith(AndroidJUnit4::class)
class DeviceCheckTest {
    private val quil = QuilHarness(); private val c get() = quil.context
    @After fun end() = quil.cleanUp()

    private fun model(app: String) = c.assets.open("modelos/mobilenetv2-12.onnx").use { i -> File(quil.container.repository.dataDir(app), "rede.onnx").apply { parentFile!!.mkdirs() }.outputStream().use(i::copyTo) }
    private fun JSONObject.path(id: String) = getJSONArray("paths").let { a -> (0 until a.length()).map(a::getJSONObject).first { it.getString("path") == id } }

    @Test
    fun aRealNetworkIsMeasuredInsideTheSandboxAndAutoUsesTheWinner() {
        val app = quil.install("Rede", listOf("accelerator"), emptyList()); model(app.id); val s = quil.open(app)
        val r = s.obj("return await Quil.models.qualify('rede.onnx', { runs: 10 })", 240_000); android.util.Log.i("QuilTeste", "medida isolada: $r")
        assertTrue(r.getBoolean("isolated")); val cpu = r.path("cpu"); val x = r.path("xnnpack"); val n = r.path("nnapi")
        assertTrue(cpu.getBoolean("withinTolerance")); assertEquals(0.0, cpu.getJSONObject("error").getDouble("maxRelative"), 0.0); assertEquals(10, cpu.getInt("runs"))
        assertTrue(x.toString(), x.getBoolean("withinTolerance") && x.getJSONObject("error").getBoolean("sameTop")); assertEquals("isolado: sem perfil, e dito", "unknown", x.getJSONObject("states").getString("executed")); assertTrue(x.getString("operatorsWhy").isNotEmpty())
        assertFalse("sem a permissão, nem tenta", n.getJSONObject("states").getBoolean("available")); assertFalse(n.has("medianMs")); assertTrue("accelerator" in n.getJSONObject("states").getString("why"))
        for (p in listOf(cpu, x)) { assertTrue(p.getDouble("medianMs") > 0 && p.getDouble("p95Ms") >= p.getDouble("medianMs")); assertTrue(p.getJSONObject("memory").getLong("runningKb") > 5_000); assertTrue(p.getJSONObject("thermal").has("after")) }
        // o automático carrega o que ganhou, e diz por que não foi pelo NNAPI
        val a = s.obj("const m = await Quil.models.load('rede.onnx', { accelerator: 'auto' }); const a = m.accelerator; await m.close(); return a"); assertEquals(r.getString("best"), a.getString("effective")); assertTrue(a.toString(), "medição" in a.getJSONArray("fallbacks").toString())
        assertEquals("bad_args", s.obj("try { await Quil.models.qualify('rede.onnx', { tolerance: 3 }); return {} } catch (e) { return { e: e.code } }").getString("e"))
    }

    @Test
    fun withThePermissionEveryOperatorIsAccountedForAndAMissingNpuIsSaid() {
        val app = quil.install("RedeAcel", listOf("accelerator"), listOf(QuilPermission.ACCELERATOR.id)); model(app.id); val s = quil.open(app)
        val r = s.obj("return await Quil.models.qualify('rede.onnx', { runs: 5 })", 240_000); android.util.Log.i("QuilTeste", "medida com perfil: $r")
        assertFalse(r.getBoolean("isolated")); val ops = r.path("cpu").getJSONArray("operators"); assertTrue(ops.length() >= 3); assertTrue("Conv" in ops.toString() || "FusedConv" in ops.toString())
        assertEquals("all", r.path("cpu").getJSONObject("states").getString("executed")); assertTrue(r.path("xnnpack").getJSONObject("states").getString("executed") in setOf("part", "all"))
        if (DeviceCheck.emulator()) { val n = r.path("nnapi").getJSONObject("states"); assertFalse("teste negativo: o emulador não tem NPU", n.getBoolean("available")); assertTrue(n.getString("executed") in setOf("unproven", "none", "no")); assertFalse(r.getString("best").startsWith("nnapi")) }
    }

    @Test
    fun theSheetIsMadeOfTestsThatRan() {
        val seen = ArrayList<String>(); val sheet = runBlocking { DeviceCheck.run(c) { _, t -> seen += t } }; val text = DeviceCheck.text(sheet); android.util.Log.i("QuilTeste", "ficha em ${sheet.getLong("tookMs")} ms\n$text")
        val items = DeviceCheck.items(sheet); assertEquals(DeviceCheck.count, items.size); assertEquals(DeviceCheck.count + 1, seen.size)
        val web = com.santiovox.quilproduction.runtime.WebViewFactory.fallsHere() // só no emulador de 16 KB com WebView antigo: a ficha tem de dizer que ele não serve, com o motivo
        if (web) items.first { it.getString("id") == "motor.webview" }.let { assertEquals(DeviceCheck.State.FAILED, DeviceCheck.state(it)); assertTrue(it.toString(), "fecha sozinho" in it.getString("text")) }
        val failed = items.filter { DeviceCheck.state(it) == DeviceCheck.State.FAILED && !(web && it.getString("id") == "motor.webview") }; assertTrue(failed.joinToString("\n"), failed.isEmpty())
        fun state(id: String) = DeviceCheck.state(items.first { it.getString("id") == id })
        for (id in listOfNotNull("ia.cpu", "ia.xnnpack", "motor.webview".takeIf { !web }, "dados.disco", "dados.cofre", "som.voz", "entrada.tela")) assertEquals(id, DeviceCheck.State.OK, state(id))
        val gl = c.getSystemService(android.app.ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion // o Quil precisa do 3.1; um aparelho com 2.0 ou 3.0 tem de dizer "não existe", nunca "falhou"
        assertEquals("gpu.gles com OpenGL ES ${gl shr 16}.${gl and 0xffff}", if (gl >= 0x30001) DeviceCheck.State.OK else DeviceCheck.State.ABSENT, state("gpu.gles"))
        assertEquals("o que não foi feito é dito", DeviceCheck.State.SKIPPED, state("motor.programas")); assertTrue(sheet.getJSONArray("byHand").length() >= 5)
        if (DeviceCheck.emulator()) { assertEquals("emulador", sheet.getString("environment")); assertEquals(DeviceCheck.State.ABSENT, state("ia.nnapi")) }
        assertEquals(64, sheet.getJSONObject("quil").getString("apkSha256").length); assertEquals(sheet.toString(), DeviceCheck.last(c).toString())
        val raw = sheet.toString(); for (k in listOf("serial", "androidId", "accounts", "ssid")) assertFalse(k, raw.contains("\"$k\"", true))
        assertFalse("nada fica do Linux de prova", File(c.filesDir, "termux/apps/conferiraparelho").exists())
    }

    @Test
    fun thePersonRunsItFromTheScreen() {
        val see = TestScreen(); see.shell("input keyevent KEYCODE_WAKEUP"); see.shell("wm dismiss-keyguard"); File(c.filesDir, "ficha").wipe()
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra(MainActivity.EXTRA_ROUTE, "aparelho"))
        see.tap("Conferir agora"); see.see("Parar"); see.see("Conferir de novo", 240_000); see.see("Rede neural na CPU"); see.reach("Copiar como texto")
    }
}
