package com.santiovox.quilproduction

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.Scheduler
import com.santiovox.quilproduction.runtime.WidgetStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Revogar uma permissão precisa valer na hora, com o app aberto ou fechado. */
@RunWith(AndroidJUnit4::class)
class RevocationTest {
    private val quil = QuilHarness()

    /** Num aparelho recém-criado o diálogo de notificações do Android travaria o teste esperando um toque. */
    @get:org.junit.Rule
    val notificationPermission: org.junit.rules.TestRule =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            androidx.test.rule.GrantPermissionRule.grant(android.Manifest.permission.POST_NOTIFICATIONS)
        } else {
            org.junit.rules.TestRule { base, _ -> base }
        }

    @After
    fun tearDown() = quil.cleanUp()

    private val server = listOf("network.server", "network.loopback")

    @Test
    fun revokingServerClosesTheOpenPortImmediately() {
        val app = quil.install("Servidor", server)
        val s = quil.open(app)
        val before = s.obj(
            "window.srv = await Quil.server.start({ port: 0, onrequest: (q, r) => r.send('vivo') }); " +
                "const r = await Quil.http.fetch('http://127.0.0.1:' + window.srv.port + '/'); return { porta: window.srv.port, texto: await r.text() };",
        )
        assertEquals("vivo", before.getString("texto"))
        quil.set(app, QuilPermission.NETWORK_SERVER, PermState.DENY)
        SystemClock.sleep(800)
        val after = s.obj(
            "try { const r = await Quil.http.fetch('http://127.0.0.1:${before.getInt("porta")}/', { timeout: 4000 }); return { respondeu: await r.text() }; } " +
                "catch (e) { return { erro: e.code }; }",
        )
        assertTrue("a porta continuou aberta: $after", after.has("erro"))
        val again = s.obj("try { await Quil.server.start({ port: 0 }); return { ok: true }; } catch (e) { return { erro: e.code }; }")
        assertEquals("permission_denied", again.getString("erro"))
    }

    @Test
    fun callInFlightIsCancelledAndDeliversNothing() {
        val app = quil.install("EmAndamento", server)
        val s = quil.open(app)
        s.js("window.srv = await Quil.server.start({ port: 0, onrequest: () => new Promise(() => {}) }); return window.srv.port;")
        s.start("lenta", "try { await Quil.http.fetch('http://127.0.0.1:' + window.srv.port + '/', { timeout: 30000 }); return 'respondeu'; } catch (e) { return e.code; }")
        SystemClock.sleep(1500)
        val revokedAt = SystemClock.elapsedRealtime()
        quil.set(app, QuilPermission.NETWORK_LOOPBACK, PermState.DENY)
        assertEquals("permission_denied", s.result("lenta", 10_000))
        assertTrue("demorou demais para cancelar", SystemClock.elapsedRealtime() - revokedAt < 6_000)
        assertEquals(
            "permission_denied",
            s.js("try { await Quil.http.fetch('http://127.0.0.1:9/'); return 'ok'; } catch (e) { return e.code; }"),
        )
    }

    @Test
    fun revokingWidgetsErasesWhatWasShown() {
        val app = quil.install("Mostrador", listOf("widgets"))
        val s = quil.open(app)
        s.js("await Quil.widgets.update({ title: 'Saldo', lines: ['R$ 10'] }); return 1;")
        assertNotNull(WidgetStore.content(quil.context, app.id))
        quil.set(app, QuilPermission.WIDGETS, PermState.DENY)
        quil.waitFor(5_000, "conteúdo do widget apagado") { WidgetStore.content(quil.context, app.id) == null }
        assertEquals("permission_denied", s.js("try { await Quil.widgets.update({ title: 'x' }); return 'ok'; } catch (e) { return e.code; }"))
    }

    @Test
    fun revokingScheduleWithTheAppClosedCancelsItsJobs() {
        val app = quil.install("Agendado", listOf("schedule", "notifications"))
        val s = quil.open(app)
        s.js("await Quil.scheduler.set('depois', { inMs: 3600000, notification: { title: 't', body: 'b' } }); return 1;")
        assertEquals(1, Scheduler.list(quil.context, app.id).size)
        s.close()
        quil.set(app, QuilPermission.SCHEDULE, PermState.DENY)
        quil.waitFor(5_000, "agendamento removido") { Scheduler.list(quil.context, app.id).isEmpty() }
    }

    @Test
    fun updateThatDropsAPermissionRemovesWhatItHadCreated() {
        val app = quil.install("Atualizado", listOf("schedule", "notifications", "widgets"))
        val s = quil.open(app)
        s.js(
            "await Quil.scheduler.set('depois', { inMs: 3600000, notification: { title: 't', body: 'b' } }); " +
                "await Quil.widgets.update({ title: 'x' }); return 1;",
        )
        s.close()
        quil.set(app, QuilPermission.WIDGETS, PermState.ASK)
        quil.waitFor(5_000, "widget apagado ao voltar para perguntar") { WidgetStore.content(quil.context, app.id) == null }
        val updated = quil.update(quil.app(app.id), listOf("notifications"))
        assertTrue("schedule" !in updated.grantedPermissions)
        quil.waitFor(5_000, "agendamento removido pela atualização") { Scheduler.list(quil.context, app.id).isEmpty() }
        assertNull(WidgetStore.content(quil.context, app.id))
    }

    /** A página perdia a permissão na ponte e seguia com ela na Web quando a foto geral dos apps chegava depois (só às vezes). */
    @Test
    fun everyRevocationReloadsThePageEvenWithManyAppsInstalled() {
        repeat(25) { quil.install("Vizinho $it", listOf("sensors")) }
        val app = quil.install("Revogado", listOf("sensors"))
        val s = quil.open(app)
        repeat(8) { round ->
            quil.set(app, QuilPermission.SENSORS, PermState.ALLOW)
            quil.waitFor(5_000, "permissão de volta ($round)") { quil.container.registry.get(app.id)!!.stateOf(QuilPermission.SENSORS) == PermState.ALLOW }
            s.read("window.marca = 1")
            quil.set(app, QuilPermission.SENSORS, PermState.DENY)
            quil.waitFor(10_000, "página recarregada na volta $round") { s.read("typeof window.marca") == "\"undefined\"" && s.read("typeof window.Quil") == "\"object\"" }
        }
    }

    /** Sem espera nenhuma entre gravar e perguntar: a decisão vale no instante em que fica gravada, e duas juntas não se desfazem. */
    @Test
    fun aDecisionIsInForceTheMomentItIsSavedAndTwoAtOnceAreBothKept() {
        val app = quil.install("Instante", listOf("sensors", "widgets"))
        fun now(p: QuilPermission) = quil.container.registry.get(app.id)!!.stateOf(p)
        repeat(40) { round ->
            val state = if (round % 2 == 0) PermState.DENY else PermState.ALLOW
            quil.set(app, QuilPermission.SENSORS, state)
            assertEquals("volta $round", state, now(QuilPermission.SENSORS))
        }
        repeat(20) { round ->
            val state = if (round % 2 == 0) PermState.DENY else PermState.ALLOW
            listOf(QuilPermission.SENSORS, QuilPermission.WIDGETS).map { p -> kotlin.concurrent.thread { quil.set(app, p, state) } }.forEach { it.join() }
            assertEquals("juntas, volta $round", state to state, now(QuilPermission.SENSORS) to now(QuilPermission.WIDGETS))
        }
        // o usuário nega enquanto uma troca de versão, que leu o app antes, ainda copia arquivos: a troca não devolve a permissão
        quil.set(app, QuilPermission.SENSORS, PermState.ALLOW)
        kotlinx.coroutines.runBlocking {
            val before = quil.container.repository.get(app.id)!!
            quil.container.repository.setPermissionState(app.id, QuilPermission.SENSORS, PermState.DENY)
            quil.container.repository.replaceEntity(before, before.copy(version = "2.0.0"))
        }
        assertEquals("2.0.0" to PermState.DENY, quil.container.registry.get(app.id)!!.let { it.version to it.stateOf(QuilPermission.SENSORS) })
        kotlinx.coroutines.runBlocking { quil.container.repository.remove(app.id) }
        assertEquals("removido some na hora", null, quil.container.registry.get(app.id))
    }

    @Test
    fun openSecretPolicyAndSensorStreamsCloseOnRevoke() {
        val sensors = quil.context.getSystemService(android.hardware.SensorManager::class.java)
        org.junit.Assume.assumeTrue("sem acelerômetro (TV)", sensors.getDefaultSensor(android.hardware.Sensor.TYPE_ACCELEROMETER) != null)
        val app = quil.install("Sensores", listOf("sensors"))
        val s = quil.open(app)
        s.js("window.leituras = 0; window.fluxo = await Quil.sensors.watch('accelerometer', { hz: 20 }, () => window.leituras++); return 1;")
        quil.waitFor(8_000, "leituras do acelerômetro") { s.raw("window.leituras").toInt() > 3 }
        quil.set(app, QuilPermission.SENSORS, PermState.DENY)
        // A revogação de sensores recarrega a página (a própria página tinha acesso); depois disso nada mais chega.
        quil.waitFor(20_000, "página recarregada") { s.read("typeof window.leituras") == "\"undefined\"" && s.read("typeof window.Quil") == "\"object\"" }
        assertEquals("permission_denied", s.js("try { await Quil.sensors.watch('accelerometer', () => {}); return 'ok'; } catch (e) { return e.code; }"))
    }
}
