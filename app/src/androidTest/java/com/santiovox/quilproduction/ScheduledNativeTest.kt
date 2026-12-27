package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.Scheduler
import com.santiovox.quilproduction.runtime.ScriptJobs
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Python e Node agendados (Quil.scheduler com script.engine), sem o Termux: o disparo é o mesmo do alarme
 * (Scheduler.fire), com a tela do app já fechada. A ponte só atende a pasta do app e a rede já permitida.
 */
@RunWith(AndroidJUnit4::class)
class ScheduledNativeTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun result(appId: String, id: String): JSONObject {
        val f = ScriptJobs.resultFile(quil.context, appId, id)
        quil.waitFor(90_000, "resultado do agendamento $id") { f.isFile && f.length() > 0 }
        return JSONObject(f.readText())
    }

    @Test
    fun pythonAndNodeRunScheduledWithTheAppClosed() {
        val app = quil.install("AgendaNativa", listOf("schedule"))
        val s = quil.open(app)
        val py = "import quil\nquil.write_text('agendado-py.txt', 'py ' + str(len(INPUT['fetched'])))\n" +
            "try:\n    quil.fetch('https://example.com/')\n    rede = 'ABRIU'\nexcept quil.QuilError as e:\n    rede = e.code\n" +
            "print(json.dumps({'soma': sum(INPUT['data']), 'rede': rede}))"
        val node = "const quil = require('quil'); quil.writeText('agendado-node.txt', 'node ' + process.version);\n" +
            "console.log(JSON.stringify({ dobro: INPUT.data.map(n => n * 2) }));"
        s.js(
            "await Quil.scheduler.set('py', { inMs: 3600000, script: { engine: 'python', code: ${JSONObject.quote(py)}, input: [1, 2, 3] } }); " +
                "await Quil.scheduler.set('nd', { inMs: 3600000, script: { engine: 'node', code: ${JSONObject.quote(node)}, input: [4, 5] } }); " +
                "let ruim = ''; try { await Quil.scheduler.set('x', { inMs: 3600000, script: { engine: 'ruby', code: 'puts 1' } }); } catch (e) { ruim = e.code; } " +
                "window.ruim = ruim; return 1;",
        )
        assertEquals("bad_args", s.raw("window.ruim").trim('"'))
        s.close()

        runBlocking {
            Scheduler.fire(quil.context, "${app.id}/py")
            Scheduler.fire(quil.context, "${app.id}/nd")
        }
        val rp = result(app.id, "py")
        assertTrue(rp.toString(), rp.getBoolean("ok"))
        assertEquals(6, rp.getJSONObject("result").getInt("soma"))
        // sem network.internet salva como Permitir, a rede é recusada (não há a quem perguntar)
        assertEquals("permission_denied", rp.getJSONObject("result").getString("rede"))
        val rn = result(app.id, "nd")
        assertTrue(rn.toString(), rn.getBoolean("ok"))
        assertEquals("[8,10]", rn.getJSONObject("result").getJSONArray("dobro").toString())
        val data = quil.container.repository.dataDir(app.id)
        assertEquals("py 0", File(data, "agendado-py.txt").readText())
        assertEquals("node v26.15.1", File(data, "agendado-node.txt").readText())
        // disparo único: sai da lista
        assertFalse(Scheduler.list(quil.context, app.id).any { it.optString("id") == "py" })
    }

    /** O alarme de verdade, com a tela apagada, fora da tomada e o Android em repouso profundo (Doze). */
    @Test
    fun theAlarmRingsInDeepSleepWithTheInternetOpenForAMoment() {
        fun shell(cmd: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(cmd)).use { it.readBytes().decodeToString().trim() }
        val pkg = quil.context.packageName
        val app = quil.install("Repouso", listOf("schedule"))
        val s = quil.open(app)
        shell("appops set $pkg SCHEDULE_EXACT_ALARM allow")
        try {
            s.js("await Quil.scheduler.set('hora', { inMs: 15000, script: { code: 'return { ok: 1 };' } }); await Quil.scheduler.set('rede', { inMs: 15000, requireNetwork: true, script: { code: 'return { ok: 2 };' } }); return 1;")
            s.close()
            shell("dumpsys battery unplug"); shell("input keyevent KEYCODE_SLEEP"); shell("dumpsys deviceidle enable all")
            quil.waitFor(12_000, "repouso profundo: ${shell("dumpsys deviceidle get deep")}") { shell("dumpsys deviceidle force-idle deep"); shell("dumpsys deviceidle get deep") == "IDLE" }
            val r = result(app.id, "hora")
            assertTrue(r.toString(), r.getBoolean("ok"))
            assertEquals("continua em repouso", "IDLE", shell("dumpsys deviceidle get deep"))
            val run = com.santiovox.quilproduction.runtime.ScheduleLog.list(quil.context, "${app.id}/hora").getJSONObject(0)
            android.util.Log.i("QuilTeste", "repouso: $run")
            assertTrue("no horário: $run", run.getLong("delayMs") < 30_000)
            // o alarme abre a rede do app por cerca de 10 s, mesmo em repouso: quem pede internet também roda
            assertTrue(result(app.id, "rede").getBoolean("ok")); assertEquals("IDLE", shell("dumpsys deviceidle get deep"))
        } finally {
            shell("dumpsys deviceidle unforce"); shell("dumpsys battery reset"); shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
            // o acesso a alarmes exatos fica: retirá-lo faz o Android encerrar o app no meio dos testes
        }
    }

    /** Uma parada forçada (ou perder o acesso a alarmes exatos) apaga os alarmes: ao abrir de novo, o que falta volta, uma vez só. */
    @Test
    fun alarmsErasedByAndroidComeBackAtTheNextStart() {
        fun armed(id: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand("dumpsys alarm")).use { it.readBytes().decodeToString() }.let { d -> val at = Scheduler.list(quil.context, id.substringBefore('/')).first { it.getString("id") == id.substringAfter('/') }.getLong("at"); d.lineSequence().count { "Alarm{" in it && ("origWhen $at " in it || " when $at " in it) && quil.context.packageName in it } }
        val app = quil.install("Volta", listOf("schedule")); val s = quil.open(app); val c = quil.context
        s.js("await Quil.scheduler.set('horafutura', { inMs: 3600000, script: { code: 'return 1;' } }); await Quil.scheduler.set('horapassada', { inMs: 3600000, script: { code: 'return 2;' } }); return 1;"); s.close()
        val k = "${app.id}/horafutura"; val late = "${app.id}/horapassada"
        val am = c.getSystemService(android.app.AlarmManager::class.java)
        assertEquals(1, armed(k)); am.cancel(Scheduler.pendingIntent(c, k)); assertEquals(0, armed(k))
        Scheduler.heal(c, overdue = false); assertEquals("voltou", 1, armed(k)); Scheduler.heal(c, overdue = false); assertEquals("sem repetir", 1, armed(k))
        // passou da hora com o app parado: não volta na primeira conferência, só depois
        val job = Scheduler.list(c, app.id).first { it.getString("id") == "horapassada" }
        Scheduler.put(c, app.id, "horapassada", job.put("at", System.currentTimeMillis() + 1_000)); am.cancel(Scheduler.pendingIntent(c, late)); android.os.SystemClock.sleep(1_200)
        Scheduler.heal(c, overdue = false); android.os.SystemClock.sleep(6_000); assertFalse(ScriptJobs.resultFile(c, app.id, "horapassada").isFile)
        Scheduler.heal(c, overdue = true)
        assertTrue(result(app.id, "horapassada").getBoolean("ok")); assertFalse(Scheduler.list(c, app.id).any { it.getString("id") == "horapassada" })
    }

    @Test
    fun aFailingScheduledProgramGoesToTheFeedbackCenter() {
        val app = quil.install("AgendaFalha", listOf("schedule"))
        val s = quil.open(app)
        s.js("await Quil.scheduler.set('quebra', { inMs: 3600000, script: { engine: 'python', code: 'raise RuntimeError(\"agendado quebrou\")' } }); return 1;")
        s.close()
        runBlocking { Scheduler.fire(quil.context, "${app.id}/quebra") }
        val r = result(app.id, "quebra")
        assertFalse(r.getBoolean("ok"))
        assertEquals(1, r.getInt("exitCode"))
        quil.waitFor(15_000, "falha na central") {
            quil.container.diagnostics.query(appId = app.id).any { it.category == "runtime" && "agendado quebrou" in it.message }
        }
    }
}
