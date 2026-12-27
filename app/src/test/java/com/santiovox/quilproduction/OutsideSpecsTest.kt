package com.santiovox.quilproduction

import com.santiovox.quilproduction.data.AppPlace
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.OverlaySpec
import com.santiovox.quilproduction.runtime.TouchScript
import com.santiovox.quilproduction.runtime.WidgetLook
import com.santiovox.quilproduction.runtime.WidgetSpec
import com.santiovox.quilproduction.window.GuideGesture
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** As regras puras do que sai do app: sobreposições, roteiros de toques, widgets e o gesto do controle. */
class OutsideSpecsTest {
    private fun code(f: () -> Unit): String = try { f(); "ok" } catch (e: BridgeException) { e.code }
    private fun overlay(j: String) = OverlaySpec.parse(JSONObject(j))
    private fun script(steps: String, more: String = "") = TouchScript.parse(JSONObject("{\"steps\":$steps$more}"))

    @Test
    fun overlaysCannotBlockTouchesNorHideTheirOwner() {
        // acima de 0,8 o Android descarta o toque no app de baixo: um filtro nunca passa disso, nem com update
        assertEquals(0.8f, overlay("""{"kind":"filter","opacity":1}""").opacity, 0f)
        assertFalse(overlay("""{"kind":"filter","touchable":true}""").touchable)
        assertEquals(0.8f, overlay("""{"kind":"hud"}""").merge(JSONObject("""{"opacity":1,"kind":"web","id":"outro"}""")).opacity, 0f)
        assertEquals("hud", overlay("""{"kind":"hud"}""").merge(JSONObject("""{"kind":"web"}""")).kind)
        // página grande sempre tem a barra com o nome do app, mesmo pedindo sem
        val web = overlay("""{"kind":"web","page":"a.html","bar":false}""")
        assertTrue(web.needsBar(1000, 2000, 1000, 2000)); assertFalse(web.needsBar(300, 300, 1000, 2000))
    }

    @Test
    fun overlayInputIsChecked() {
        for (page in listOf("", "https://x.com", "../a.html", "/_quil/runtime/x", "a\\\\b")) assertEquals(page, "bad_args", code { overlay("""{"kind":"web","page":"$page"}""") })
        assertEquals("bad_args", code { overlay("""{"kind":"janela"}""") })
        assertEquals("bad_args", code { overlay("""{"kind":"island","id":"Com Espaço"}""") })
        assertEquals("bad_args", code { overlay("""{"kind":"bubble","width":"muito"}""") })
        assertEquals("bad_args", code { overlay("""{"kind":"edge","open":{"kind":"bubble","open":{"kind":"hud"}}}""") })
        assertEquals("bad_args", code { overlay("""{"kind":"edge","id":"a","open":{"kind":"web","id":"a","page":"x.html"}}""") })
        assertEquals("ok", code { overlay("""{"kind":"edge","open":{"kind":"web","page":"central.html","width":"90%","height":400}}""") })
        val s = overlay("""{"kind":"web","page":"a.html","width":"50%","height":100}""")
        assertEquals(500, s.px(s.width, 1000, 2f, 320)); assertEquals(200, s.px(s.height, 2000, 2f, 240))
        assertEquals(1000, s.px(5000f, 1000, 2f, 0))
        assertEquals(0x80112233.toInt(), OverlaySpec.parseColor("#11223380")); assertEquals(0xFFAABBCC.toInt(), OverlaySpec.parseColor("#abc")); assertNull(OverlaySpec.parseColor("red"))
    }

    @Test
    fun touchScriptsRefuseMoneyPasswordsAndSettings() {
        for (p in listOf("com.android.settings", "com.google.android.permissioncontroller", "com.android.vending", "com.nu.production", "com.itau", "com.itau.empresas", "br.com.bb.android", "com.paypal.android.p2pmobile", "com.exemplo.bank", "com.meu.wallet", "com.x8bit.bitwarden", "com.picpay"))
            assertTrue(p, TouchScript.blocked(p))
        for (p in listOf("com.whatsapp", "com.bankai.jogo.anime".replace("bankai", "naruto"), "com.supercell.clashofclans", "com.android.chrome", "com.spotify.music", "org.itaucard.nao".replace("itaucard", "receitas")))
            assertFalse(p, TouchScript.blocked(p))
        assertEquals("not_allowed", code { script("""[{"tap":"x"}]""", ""","apps":["com.android.settings"]""") })
    }

    @Test
    fun touchScriptsAreReadBeforeAnythingRuns() {
        val s = script("""[{"tap":"Enviar","times":3},{"hold":[0.5,0.9]},{"swipe":[[0.5,0.8],[0.5,0.2]]},{"type":"oi","into":{"id":"campo"}},{"key":"back"},{"wait":50},{"waitFor":"Pronto"},
            {"if":"Anúncio","then":[{"tap":"Fechar"}],"else":[{"wait":1}]},{"pinch":{"from":0.1,"to":0.5}}]""", ""","repeat":5""")
        assertEquals(9, s.steps.size); assertEquals(5, s.repeat)
        assertEquals(listOf("tocar em «Enviar» (3 vezes)", "segurar 50%, 90%", "arrastar", "escrever «oi»", "Voltar"), s.describe().take(5))
        for (bad in listOf("[]", """[{"tap":[2,0.5]}]""", """[{"tap":{}}]""", """[{"dance":1}]""", """[{"key":"power"}]""", """[{"waitFor":[0.1,0.1]}]""", """[{"swipe":[[0,0]]}]""", """["tap"]""")) assertEquals(bad, "bad_args", code { script(bad) })
        val many = (1..501).joinToString(",", "[", "]") { """{"wait":1}""" }
        assertEquals("limit_reached", code { script(many) })
        // os passos dentro de condições também contam
        assertEquals("limit_reached", code { script("""[{"if":"a","then":$many}]""") })
    }

    @Test
    fun widgetsKeepTheOldFormatAndTheUserLookWins() {
        val old = WidgetSpec.parse(JSONObject("""{"title":"Água","lines":["2 copos"],"progress":40,"action":"Beber"}"""), "App")
        assertEquals("main", old.name); assertEquals("Beber", old.buttons.single().id); assertEquals("", old.buttons.single().run); assertEquals(40, old.progress)
        assertEquals("App", WidgetSpec.parse(JSONObject("{}"), "App").title)
        assertEquals("bad_args", code { WidgetSpec.parse(JSONObject("""{"id":"Meu Widget"}"""), "App") })
        val s = WidgetSpec.parse(JSONObject("""{"id":"clima","background":"#ffffff","buttons":[{"id":"mais","label":"+1","run":"somar"}],"grid":{"columns":2,"rows":1,"actions":["a",null]},"chart":[1,"x",3]}"""), "App")
        assertEquals("somar", s.buttons.single().run); assertEquals("a", s.cells[0]!!.id); assertNull(s.cells[1]); assertEquals(3, s.chart.size)
        assertEquals("texto escuro num fundo claro", 0xFF16181F.toInt(), WidgetLook().colors(s).second)
        assertEquals(0, WidgetLook("clear").colors(s).first ushr 24)
        assertEquals(127, WidgetLook("dark", 50).colors(s).first ushr 24)
        assertEquals(1, WidgetSpec.rowsThatFit(60, 80, 48, 5)); assertEquals(3, WidgetSpec.rowsThatFit(250, 80, 48, 5)); assertEquals(0, WidgetSpec.rowsThatFit(250, 80, 48, 0))
    }

    @Test
    fun theGuideGestureLeavesSelectAndStartToTheGame() {
        val waiting = ArrayList<Runnable>(); var opened = 0
        val g = GuideGesture({ _, r -> waiting += r }) { opened++ }
        val (mode, select, start, a) = listOf(110, 109, 108, 96)
        assertTrue(g.onKey(mode, true, 0)); assertEquals(0, opened); assertTrue(g.onKey(mode, false, 0)); assertEquals(1, opened)
        assertFalse(g.onKey(a, true, 0))
        assertFalse(g.onKey(select, true, 0)); assertFalse(g.onKey(start, true, 0)); assertFalse(g.onKey(start, false, 0))
        waiting.forEach { it.run() }; assertEquals("soltou antes do tempo", 1, opened)
        waiting.clear(); g.onKey(start, true, 0); g.onKey(start, true, 1); waiting.forEach { it.run() }; assertEquals(2, opened)
    }

    @Test
    fun theHubShowsTheLastAppsFirst() {
        fun app(id: String, opened: Long?) = com.santiovox.quilproduction.data.AppEntity(id, id, id.uppercase(), "1", "", false, false, emptySet(), emptySet(), "", 0, true, 0, 0, opened)
        val rows = hubRows(listOf(app("a", 1), app("b", 5), app("c", null), app("d", 3)), listOf(AppPlace("c", null, true)), from = "b")
        assertEquals(listOf("Continuar", "Favoritos", "Todos os apps"), rows.map { it.first })
        assertEquals("sem o app de onde se veio", listOf("d", "a"), rows[0].second.map { it.id }); assertEquals(4, rows[2].second.size)
        assertTrue(hubRows(emptyList(), emptyList(), null).isEmpty())
    }

    /** Nada aparece cortado: o que não cabe some inteiro, do menos para o mais importante. */
    @Test
    fun aWidgetShowsOnlyWhatFits() {
        val clock = WidgetSpec(JSONObject("""{"title":"Placar","clock":"HH:mm","text":"Bom dia"}"""))
        clock.fit(150, 110, 1f).let { assertTrue(it.header); assertEquals(1, it.textLines) }
        clock.fit(150, 90, 1f).let { assertTrue(it.header); assertEquals(0, it.textLines) }
        clock.fit(150, 80, 1.5f).let { assertTrue(!it.header); assertEquals(0, it.textLines) }
        val sales = WidgetSpec(JSONObject("""{"title":"Hoje","value":"1.250","chart":[1,2,3],"items":["a","b","c","d"],"buttons":["x","y"]}"""))
        assertEquals(3, sales.fit(320, 330, 1f).items)
        // com a letra ampliada, título e subtítulo da linha passam de 48 dp: entram menos linhas, nenhuma cortada
        WidgetSpec(JSONObject("""{"title":"T","items":[{"label":"a","subtitle":"s"},{"label":"b"},{"label":"c"},{"label":"d"}]}""")).let { assertEquals(3, it.fit(320, 192, 1f).items); assertEquals(2, it.fit(320, 192, 1.5f).items) }
        sales.fit(320, 320, 1f).let { assertEquals(2, it.items); assertTrue(it.chart && it.header); assertEquals(1, it.buttonRows) }
        sales.fit(320, 110, 1f).let { assertEquals(0, it.items); assertTrue(!it.chart) }
        // botões estreitos demais viram outra linha, com 48 dp de toque
        WidgetSpec(JSONObject("""{"title":"T","buttons":["1","2","3","4","5","6"]}""")).let { assertEquals(2, it.fit(320, 200, 1f).buttonRows); assertEquals(4, it.fit(320, 200, 1f).perRow); assertEquals(1, it.fit(320, 80, 1f).buttonRows) }
        // só texto: nunca some por completo
        WidgetSpec(JSONObject("""{"text":"oi"}""")).fit(100, 30, 1.5f).let { assertEquals(1, it.textLines) }
    }

    /** `delta` anda quantos passos foram pedidos (andava só um) e nada sai do que o fluxo aceita. */
    @Test
    fun relativeVolumeMovesTheRequestedSteps() {
        fun to(now: Int, json: String, min: Int = 1, max: Int = 15) = com.santiovox.quilproduction.runtime.ControlCenterModule.targetVolume(now, min, max, org.json.JSONObject(json))
        assertEquals(10, to(5, """{"delta":5}""")); assertEquals(2, to(5, """{"delta":-3}""")); assertEquals(5, to(5, """{"delta":0}"""))
        assertEquals(15, to(14, """{"delta":2147483647}""")); assertEquals(1, to(5, """{"delta":-99}"""))
        assertEquals(7, to(5, """{"value":7}""")); assertEquals(15, to(5, """{"value":99}""")); assertEquals(5, to(5, "{}"))
    }

    /** Aparelho lento: vale a hora em que a pessoa apertou, não a hora em que o app conseguiu processar. */
    @Test
    fun aTapMadeBeforeThePromptWasVisibleNeverCountsHoweverLateItIsHandled() {
        val guard = com.santiovox.quilproduction.ui.Deliberate(); var accepted = 0
        guard(now = 50_000) { accepted++ }; assertEquals("ainda não foi mostrado", 0, accepted)
        guard.shownAt = 10_000
        guard.pressedAt = 9_900; guard(now = 11_500) { accepted++ }; assertEquals("apertou antes, processado 1,5 s depois", 0, accepted)
        guard.pressedAt = 10_300; guard(now = 11_500) { accepted++ }; assertEquals("apertou cedo demais", 0, accepted)
        guard.pressedAt = 10_800; guard(now = 11_500) { accepted++ }; assertEquals("aperto deliberado", 1, accepted)
        guard(now = 10_500) { accepted++ }; assertEquals("leitor de tela, cedo demais", 1, accepted)
        guard(now = 10_700) { accepted++ }; assertEquals("leitor de tela", 2, accepted)
        var told = 0; guard.covered = { told++ }
        guard.pressedAt = 12_000; guard.through = true; guard(now = 12_050) { accepted++ }; assertEquals("toque que atravessou outra janela", 2 to 1, accepted to told)
        guard.pressedAt = 13_000; guard(now = 13_050) { accepted++ }; assertEquals("sem nada por cima", 3 to 1, accepted to told)
    }

    @Test
    fun anAppPromptCannotBeAcceptedInItsFirstInstants() {
        org.junit.Assert.assertFalse(com.santiovox.quilproduction.ui.deliberate(1_000, 1_000)); org.junit.Assert.assertFalse(com.santiovox.quilproduction.ui.deliberate(1_000, 1_699))
        org.junit.Assert.assertTrue(com.santiovox.quilproduction.ui.deliberate(1_000, 1_700))
    }
}
