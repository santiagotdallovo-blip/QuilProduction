package com.santiovox.quilproduction

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.QuilTouchService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Fora do app: elementos sobre outros apps (M-06), toques em outro app (M-05) e a Central pelo controle (M-03). */
@RunWith(AndroidJUnit4::class)
class OutsideTest {
    private val quil = QuilHarness()
    private val pkg = quil.context.packageName
    // sem isto, o UiAutomation do teste desliga os serviços de acessibilidade do aparelho
    private val ua: UiAutomation = quil.instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).apply {
        serviceInfo = serviceInfo.apply { flags = flags or android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS }
    }

    private fun sh(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }

    /** Procura em TODAS as janelas (as do Quil sobre outros apps também). */
    private fun node(text: String): AccessibilityNodeInfo? {
        val queue = ArrayDeque(ua.fresh().windows.mapNotNull { it.root })
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.text?.contains(text) == true || n.contentDescription?.contains(text) == true) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { queue += it }
        }
        return null
    }

    private fun tap(text: String) {
        quil.waitFor(10_000, "«$text» na tela") { node(text) != null }
        var n = node(text)
        while (n != null && !n.isClickable) n = n.parent
        // Android 9: a automação do teste e o serviço de toques do Quil dividem uma trava do próprio Android no mesmo processo, e a ação esperaria 10 s: toque real
        if (android.os.Build.VERSION.SDK_INT < 29) { val b = android.graphics.Rect(); n!!.getBoundsInScreen(b); sh("input tap ${b.centerX()} ${b.centerY()}"); return }
        assertTrue("«$text» não aceita toque", n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    @After
    fun tearDown() {
        sh("settings delete secure enabled_accessibility_services")
        sh("settings put secure accessibility_enabled 0")
        sh("appops set $pkg SYSTEM_ALERT_WINDOW default")
        com.santiovox.quilproduction.window.ControllerPrefs.setOutside(quil.context, false)
        quil.cleanUp()
    }

    @Test
    fun theIslandLivesOverOtherAppsAndObeysTheUser() {
        sh("appops set $pkg SYSTEM_ALERT_WINDOW deny") // instalado com -g, o Android já concede: aqui a pessoa ainda não liberou
        val app = quil.install("Ilha", listOf("overlay.elements"))
        val s = quil.open(app)
        val refused = s.js("try { await Quil.overlay.island({title: 'x'}); return 'mostrou'; } catch (e) { return e.code; }")
        assertEquals("android_special_permission_needed", refused)
        SystemClock.sleep(1_500)
        sh("input keyevent KEYCODE_BACK") // a tela "Exibir sobre outros apps" que o Quil abriu
        sh("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        s.js(
            "window.eventos = []; window.ilha = await Quil.overlay.island({id: 'forno', title: 'Forno ligado', text: 'Pizza', progress: 40, persist: true, autoCollapse: 0, " +
                "buttons: [{id: 'mais', label: 'Mais cinco'}], onevent: (t, d) => eventos.push(t + (d.button ? ':' + d.button : ''))}); " +
                "await Quil.overlay.filter({color: '#ff9329', opacity: 1}); await Quil.overlay.hud({live: ['clock', 'ram'], lines: ['linha fixa']}); return 1",
        )
        val st = s.obj("return await Quil.overlay.status()")
        val showing = st.getJSONArray("showing")
        assertEquals(3, showing.length())
        // o filtro não bloqueia o toque: por cima de 0,8 o Android recusaria o toque no app de baixo
        val filter = (0 until 3).map { showing.getJSONObject(it) }.first { it.getString("kind") == "filter" }
        assertFalse(filter.getBoolean("touchable")); assertTrue(filter.getDouble("opacity") <= 0.8)
        assertTrue("a janela da ilha é do tamanho dela", (0 until 3).map { showing.getJSONObject(it) }.first { it.getString("kind") == "island" }.getInt("height") < 120)

        // sobre outro app
        sh("am start -W -n $pkg.test/com.santiovox.quilproduction.AlvoActivity")
        tap("Forno ligado")
        tap("Mais cinco")
        quil.waitFor(10_000, "a página recebeu o botão") { s.raw("JSON.stringify(eventos)").contains("action:mais") }
        assertTrue(s.raw("JSON.stringify(eventos)").contains("expand"))
        s.js("await ilha.update({title: 'Pronto', progress: 100}); return 1")
        quil.waitFor(5_000, "ilha atualizada") { node("Pronto") != null }
        // com `persist` a ilha fica depois que o app fecha, e o Android continua protegendo o processo por ela
        s.close(); SystemClock.sleep(500)
        assertTrue("a ilha some quando o app fecha", node("Pronto") != null)
        assertTrue("a ilha persistente perdeu a proteção do Android", quil.container.keeper.holds().any { it.key == "${app.id}:overlay" })
        // toque longo: de quem é, com Fechar
        var n = node("Pronto"); while (n != null && !n.isLongClickable) n = n.parent
        n!!.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        quil.waitFor(5_000, "identidade do elemento") { node("Ilha · Quil") != null }
        tap("Fechar")
        quil.waitFor(5_000, "ilha fechada") { node("Pronto") == null }
        // retirar a permissão tira tudo da tela
        quil.set(app, QuilPermission.OVERLAY_ELEMENTS, PermState.DENY)
        quil.waitFor(5_000, "tudo fora da tela") { com.santiovox.quilproduction.runtime.OverlayController.list(app.id).length() == 0 }
        quil.waitFor(2_000, "segundo plano solto") { !quil.container.keeper.isActiveForApp(app.id) }
    }

    @Test
    fun aPageOfTheAppRunsInsideAnOverlay() {
        sh("appops set $pkg SYSTEM_ALERT_WINDOW allow")
        val app = quil.install("Painel", listOf("overlay.elements"))
        val s = quil.open(app)
        val r = s.obj(
            "const canal = new BroadcastChannel('painel'); const veio = new Promise(ok => { canal.onmessage = e => ok(e.data); }); " +
                "window.h = await Quil.overlay.web({id: 'central', page: 'index.html', width: '90%', height: 260, gravity: 'bottom'}); return h.info;",
        )
        assertEquals("web", r.getString("kind"))
        quil.waitFor(15_000, "a página do app dentro da sobreposição") { node("Painel · Quil") != null }
        val bad = s.js("const r = []; for (const p of ['https://exemplo.com', '../x', '/_quil/sdk']) { try { await Quil.overlay.web({page: p}); r.push('ok'); } catch (e) { r.push(e.code); } } return r.join()")
        assertEquals("bad_args,bad_args,bad_args", bad)
        s.close()
        // sem `persist`, some junto com o app
        quil.waitFor(5_000, "sobreposição fechada com o app") { com.santiovox.quilproduction.runtime.OverlayController.list(app.id).length() == 0 }
    }

    @Test
    fun aScriptTouchesAnotherAppOnlyAfterTheUserStartsIt() {
        val app = quil.install("Roteiros", listOf("touch.outside"))
        val s = quil.open(app)
        sh("settings put secure enabled_accessibility_services $pkg/com.santiovox.quilproduction.runtime.QuilTouchService")
        sh("settings put secure accessibility_enabled 1")
        quil.waitFor(15_000, "serviço de toques ligado") { QuilTouchService.running != null }
        assertEquals("not_allowed", s.js("try { await Quil.touch.prepare({apps: ['com.android.settings'], steps: [{tap: 'x'}]}); return 'ok'; } catch (e) { return e.code; }"))
        s.js(
            "window.ev = []; await Quil.touch.prepare({name: 'Somar', repeat: 3, pause: 50, onevent: (t, d) => ev.push(t + ':' + (d.reason || d.package || '')), " +
                "steps: [{tap: 'Somar um'}, {if: 'Total: 99', then: [{key: 'home'}]}, {type: 'Ana', into: 'Nome'}, {waitFor: 'Ana', timeout: 3000}]}); return 1",
        )
        // o painel aberto dentro do Quil não toca no próprio Quil
        tap("Iniciar")
        quil.waitFor(5_000, "recusa no próprio Quil") { s.raw("JSON.stringify(ev)").contains("refused") }
        sh("am start -W -n $pkg.test/com.santiovox.quilproduction.AlvoActivity")
        quil.waitFor(10_000, "outro app") { node("Total: 0") != null }
        SystemClock.sleep(1_000)
        assertTrue("nada acontece antes do Iniciar", node("Total: 0") != null)
        tap("Iniciar")
        quil.waitFor(30_000, "três somas (${s.raw("JSON.stringify(ev)")})") { node("Total: 3") != null }
        quil.waitFor(15_000, "fim do roteiro") { s.raw("JSON.stringify(ev)").contains("stopped:done") }
        // campo de senha: recusado
        s.js("await Quil.touch.prepare({name: 'Senha', steps: [{type: '1234', into: 'Segredo', timeout: 1500}], onevent: (t, d) => ev.push('senha-' + t + ':' + (d.reason || ''))}); return 1")
        tap("Iniciar")
        quil.waitFor(15_000, "senha recusada") { Regex("senha-stopped:(timeout|not_allowed)").containsMatchIn(s.raw("JSON.stringify(ev)")) }
        // Parar no meio, e o roteiro não segue a pessoa para outro app
        s.js("await Quil.touch.prepare({name: 'Longo', repeat: 500, steps: [{tap: 'Somar um'}, {wait: 300}], onevent: (t, d) => ev.push('longo-' + t + ':' + (d.reason || ''))}); return 1")
        tap("Iniciar"); SystemClock.sleep(1_200); tap("Parar")
        quil.waitFor(5_000, "parado pela pessoa") { s.raw("JSON.stringify(ev)").contains("longo-stopped:user") }
        tap("Iniciar"); SystemClock.sleep(800)
        sh("am start -W -a android.settings.SETTINGS")
        quil.waitFor(8_000, "parou ao trocar de app: ${s.raw("JSON.stringify(ev)")}") { s.raw("JSON.stringify(ev)").contains("longo-stopped:left_app") }
        quil.set(app, QuilPermission.TOUCH_OUTSIDE, PermState.DENY)
        quil.waitFor(5_000, "painel retirado com a permissão") { node("Longo ·") == null }
    }

    /** A janela de um diálogo ou menu não passa as teclas à atividade: o Android convertia o botão Xbox em "ir para a tela inicial". */
    @Test
    fun theGuideButtonOpensTheHubWithAMenuADialogOrAPermissionRequestInFront() {
        fun guide(what: String) {
            SystemClock.sleep(700)
            sh("input gamepad keyevent KEYCODE_BUTTON_MODE")
            quil.waitFor(10_000, "Central por cima de: $what") { node("Central do Quil") != null }
            sh("input gamepad keyevent KEYCODE_BUTTON_B")
            quil.waitFor(10_000, "Central fechada ($what)") { node("Central do Quil") == null }
        }
        quil.context.startActivity(android.content.Intent(quil.context, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        tap("Mais opções")
        quil.waitFor(10_000, "menu aberto") { node("Nova pasta") != null }
        guide("menu")
        tap("Nova pasta")
        quil.waitFor(10_000, "diálogo aberto") { node("Nome da pasta") != null }
        guide("diálogo")
        assertTrue("o diálogo continua lá", node("Nome da pasta") != null)
        val app = quil.install("Pede", listOf("sensors"))
        quil.set(app, QuilPermission.SENSORS, PermState.ASK)
        quil.open(app).start("pedido", "await Quil.sensors.watch('accelerometer', () => {}); return 1")
        quil.waitFor(10_000, "pedido de permissão") { node("quer usar") != null }
        guide("pedido de permissão")
        assertTrue("o pedido continua sem resposta", node("quer usar") != null)
    }

    @Test
    fun theGuideButtonOpensTheHubAndTheControllerDrivesIt() {
        val other = quil.install("Zebra", emptyList())
        quil.open(other).close()
        val app = quil.install("Jogo", emptyList())
        quil.open(app)
        // a janela com o foco, não a atividade "resumed": a tecla vai para quem tem o foco, e a Central que está fechando ainda o tem por um instante
        fun top() = sh(if (android.os.Build.VERSION.SDK_INT < 29) "dumpsys window windows" else "dumpsys window displays").lineSequence().firstOrNull { it.contains("mCurrentFocus") }.orEmpty()
        sh("input gamepad keyevent KEYCODE_BUTTON_MODE")
        quil.waitFor(10_000, "Central aberta") { node("Central do Quil") != null }
        assertTrue("o app mais recente vem primeiro", node("Abrir Zebra") != null || node("Zebra") != null)
        sh("input gamepad keyevent KEYCODE_BUTTON_B")
        quil.waitFor(10_000, "B volta ao jogo: ${top()}") { top().contains("RunnerActivity") }
        SystemClock.sleep(700) // a troca de foco leva alguns quadros para chegar a quem distribui as teclas
        sh("input gamepad keyevent KEYCODE_BUTTON_MODE")
        quil.waitFor(10_000, "Central de novo") { node("Central do Quil") != null }
        SystemClock.sleep(700)
        sh("input gamepad keyevent KEYCODE_BUTTON_A") // o foco começa no app mais recente
        quil.waitFor(15_000, "A abriu o outro app: ${top()}") { sh("dumpsys activity activities").lineSequence().any { it.contains("ResumedActivity") && it.contains("RunnerActivity") } && node("Zebra") != null }
    }
}
