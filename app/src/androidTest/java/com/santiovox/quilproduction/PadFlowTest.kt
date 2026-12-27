package com.santiovox.quilproduction

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.pad.PadKind
import com.santiovox.quilproduction.pad.PadMode
import com.santiovox.quilproduction.pad.PadPreset
import com.santiovox.quilproduction.pad.PadProfile
import com.santiovox.quilproduction.pad.PadProfiles
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** V5 AD-21, com um controle Xbox virtual criado no núcleo do Android: o caminho é o mesmo de um controle ligado por cabo. */
@RunWith(AndroidJUnit4::class)
class PadFlowTest {
    private val quil = QuilHarness(); private val c get() = quil.context; private val see = TestScreen(); private var pad: VirtualPad? = null
    @Before fun start() { assumeTrue("uinput pelo teste só no Android 12+", Build.VERSION.SDK_INT >= 31); see.shell("input keyevent KEYCODE_WAKEUP"); see.shell("wm dismiss-keyguard") }
    @After fun end() { pad?.close(); quil.cleanUp() }

    private val game = """<!doctype html><meta name=viewport content="width=device-width"><script type="quil+json">{"id":"pad.teste","name":"%s","version":"1"}</script><body style="margin:0"><canvas id=c width=300 height=600 style="width:100vw;height:100vh;background:#123;display:block"></canvas>
        <script>window.L=[];for(const t of ['keydown','keyup'])addEventListener(t,e=>L.push(t+':'+e.code+':'+e.isTrusted));let mx=0;c.addEventListener('mousemove',e=>{mx+=e.movementX;window.MX=mx});for(const t of ['mousedown','mouseup','click'])c.addEventListener(t,e=>L.push(t+':'+e.button));%s</script>"""
    private fun QuilHarness.Session.until(what: String, js: String, ms: Long = 8_000) { val end = SystemClock.uptimeMillis() + ms; while (js("return !!($js)").toString() != "true") { if (SystemClock.uptimeMillis() > end) throw AssertionError("$what: " + js("return JSON.stringify([window.L,window.MX,document.hasFocus()])")); Thread.sleep(100) } }

    @Test
    fun aGameThatOnlyKnowsKeyboardAndMousePlaysWithThePadAndSurvivesUnplugging() {
        val app = quil.installHtml(game.format("Teclado", ""), emptySet()); PadProfiles.save(c, app.id, PadProfile(preset = PadPreset.ARROWS)); val s = quil.open(app); val p = VirtualPad().also { pad = it }
        assertEquals(PadKind.XBOX, PadProfiles.connected().first { it.name == "Controle de teste" }.kind)
        p.press(VirtualPad.A); s.until("A vira espaço, como tecla de verdade", "L.includes('keydown:Space:true') && L.includes('keyup:Space:true')")
        p.axis(16, 1); s.until("direcional", "L.includes('keydown:ArrowRight:true')"); p.axis(16, 0); s.until("soltou", "L.includes('keyup:ArrowRight:true')")
        p.axis(VirtualPad.RX, 32000); s.until("alavanca direita move o mouse", "window.MX>40"); p.axis(VirtualPad.RX, 0)
        p.axis(VirtualPad.RT, 255); s.until("gatilho aperta", "L.includes('mousedown:0')"); p.axis(VirtualPad.RT, 0); s.until("gatilho solta e clica", "L.includes('mouseup:0') && L.includes('click:0')")
        // desliga com a tecla apertada: ela sobe, o aviso aparece e os controles da tela assumem
        s.js("L.length=0;return 1"); p.axis(VirtualPad.LX, 32000); s.until("andando", "L.includes('keydown:ArrowRight:true')"); p.close(); pad = null
        s.until("nada fica apertado", "L.includes('keyup:ArrowRight:true')"); see.see("O controle desligou"); see.see("Botão A"); see.tapAnywhere("Botão B"); s.until("botão da tela", "L.includes('keydown:Escape:true') && L.includes('keyup:Escape:true')")
        pad = VirtualPad(); see.gone("O controle desligou"); see.gone("Botão A")
    }

    @Test
    fun aGameThatUnderstandsPadsReceivesItUntouchedAndTheScreenPadLooksLikeOne() {
        val app = quil.installHtml(game.format("Com controle", "addEventListener('gamepadconnected',e=>L.push('ligou:'+e.gamepad.id));setInterval(()=>{const g=[...navigator.getGamepads()].filter(Boolean);window.G=g.map(x=>x.id+'|'+x.mapping+'|'+x.buttons.map(b=>+b.pressed).join('')+'|'+x.axes.map(a=>a.toFixed(1)))},30)"), emptySet()); val s = quil.open(app); val p = VirtualPad().also { pad = it }
        p.press(VirtualPad.A); p.down(VirtualPad.A); Thread.sleep(400); android.util.Log.i("QuilTeste", "getGamepads com o controle virtual: " + s.js("return JSON.stringify([window.G,L])"))
        s.until("o WebView entrega o controle", "window.G.some(x=>x.split('|')[2].startsWith('1'))"); p.up(VirtualPad.A); assertEquals("nenhuma tecla inventada", "false", s.js("return L.some(x=>x.startsWith('key'))").toString())
        p.close(); pad = null; see.see("O controle desligou"); see.tapAnywhere("Continuar"); see.tapAnywhere("Botão A"); s.until("o controle da tela aparece para a página", "L.some(x=>x.startsWith('ligou:Quil: controle na tela'))")
        assertEquals("false", s.js("return L.some(x=>x.startsWith('key'))").toString())
    }

    /** O mesmo controle com o app aberto pelo GeckoView: vira teclado e mouse num jogo, chega inteiro a outro e nada fica apertado ao desligar. */
    @Test
    fun thePadWorksTheSameInGeckoView() {
        fun gecko(id: String) = kotlinx.coroutines.runBlocking { com.santiovox.quilproduction.runtime.WebEngines.choose(c, id, com.santiovox.quilproduction.runtime.WebEngine.GECKO); assumeTrue("sem GeckoView neste processador", com.santiovox.quilproduction.runtime.WebEngines.of(c, id) == com.santiovox.quilproduction.runtime.WebEngine.GECKO) }
        val app = quil.installHtml(game.format("Teclado Gecko", ""), emptySet()); PadProfiles.save(c, app.id, PadProfile(preset = PadPreset.ARROWS)); gecko(app.id); val s = quil.open(app); val p = VirtualPad().also { pad = it }
        p.press(VirtualPad.A); s.until("A vira espaço, como tecla de verdade", "L.includes('keydown:Space:true') && L.includes('keyup:Space:true')")
        p.axis(VirtualPad.RX, 32000); s.until("alavanca direita move o mouse", "window.MX>40"); p.axis(VirtualPad.RX, 0)
        p.axis(VirtualPad.RT, 255); s.until("gatilho aperta", "L.includes('mousedown:0')"); p.axis(VirtualPad.RT, 0); s.until("gatilho solta e clica", "L.includes('mouseup:0') && L.includes('click:0')")
        s.js("L.length=0;return 1"); p.axis(VirtualPad.LX, 32000); s.until("andando", "L.includes('keydown:ArrowRight:true')"); p.close(); pad = null
        s.until("nada fica apertado", "L.includes('keyup:ArrowRight:true')"); see.see("O controle desligou"); s.close()
        val own = quil.installHtml(game.format("Controle Gecko", "addEventListener('gamepadconnected',e=>L.push('ligou:'+e.gamepad.id));setInterval(()=>{const g=[...navigator.getGamepads()].filter(Boolean);window.G=g.map(x=>x.id+'|'+x.mapping+'|'+x.buttons.map(b=>+b.pressed).join(''))},16)"), emptySet())
        gecko(own.id); val o = quil.open(own); val q = VirtualPad().also { pad = it }
        q.press(VirtualPad.A); q.down(VirtualPad.A); Thread.sleep(400); android.util.Log.i("QuilTeste", "[gecko] getGamepads com o controle virtual: " + o.js("return JSON.stringify([window.G,L])"))
        o.until("o GeckoView entrega o controle", "window.G.some(x=>x.split('|')[2].startsWith('1'))"); q.up(VirtualPad.A); assertEquals("nenhuma tecla inventada", "false", o.js("return L.some(x=>x.startsWith('key'))").toString())
    }

    @Test
    fun anOrdinaryPageCanBeUsedWithoutTouching() {
        val app = quil.installHtml("""<!doctype html><meta name=viewport content="width=device-width"><script type="quil+json">{"id":"pad.pagina","name":"Pagina","version":"1"}</script><body style="margin:0;height:4000px"><button id=b style="position:fixed;left:30%;top:40%;width:40%;height:20%" onclick="window.K=(window.K||0)+1">Ok</button>""", emptySet()); val s = quil.open(app); val p = VirtualPad().also { pad = it }
        p.axis(VirtualPad.LX, 16000); Thread.sleep(120); p.axis(VirtualPad.LX, 0); p.press(VirtualPad.A); s.until("A clica onde a seta está", "window.K===1")
        p.axis(4, 32000); s.until("a alavanca direita rola", "scrollY>150"); p.axis(4, 0)
    }

    @Test
    fun theConsoleIsUsedWithoutTouchAndComesBackToTheRightPoster() {
        val names = listOf("Primeiro", "Segundo", "Terceiro"); val apps = names.map { n -> quil.installHtml("""<!doctype html><script type="quil+json">{"id":"pad.${n.lowercase()}","name":"$n","version":"1"}</script><h1>Aqui e o $n</h1>""", emptySet()) }
        val p = VirtualPad().also { pad = it }
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra(MainActivity.EXTRA_ROUTE, "console")); see.see("Trocar de lista")
        // a lista em que os apps aparecem depende do que já existe no aparelho: percorre cada uma até o fim
        fun there() = see.focused().contains("Segundo")
        for (list in 1..5) {
            var before = ""; while (!there() && see.focused() != before) { before = see.focused(); p.dpad(1, 0); Thread.sleep(300) }
            if (there()) break; p.press(VirtualPad.R1); Thread.sleep(700)
        }
        assertTrue("foco: ${see.focused()}", see.focused()?.contains("Segundo") == true)
        p.press(VirtualPad.A); see.see("Aqui e o Segundo", 20_000)
        // Select + Start juntos, sem depender do botão Xbox
        p.down(VirtualPad.SELECT); p.down(VirtualPad.START); Thread.sleep(900); p.up(VirtualPad.START); p.up(VirtualPad.SELECT); see.see("Voltar ao app"); see.tapAnywhere("Fechar o app")
        see.see("Trocar de lista", 20_000); Thread.sleep(800); assertTrue("voltou com o foco em: ${see.focused()}", see.focused()?.contains("Segundo") == true)
        p.press(VirtualPad.B); see.gone("Trocar de lista")
    }

    @Test
    fun thePersonChangesAButtonAndTriesIt() {
        val app = quil.installHtml(game.format("Trocar", ""), emptySet()); val p = VirtualPad().also { pad = it }
        c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra(MainActivity.EXTRA_ROUTE, "controle/${app.id}")); see.see("Controle de teste")
        see.tap("Testar os botões"); p.press(VirtualPad.Y, 300); see.see("Já responderam: Y"); p.press(VirtualPad.B, 1_600); see.see("Quem recebe o controle")
        see.tap("Vira teclado e mouse"); see.reach("X", exact = true); see.reach("Tab", exact = true); quil.waitFor(8_000, "a troca do X foi guardada") { PadProfiles.load(c, app.id).keys.isNotEmpty() }
        PadProfiles.load(c, app.id).let { assertEquals(PadMode.KEYS, it.mode); assertEquals(mapOf(com.santiovox.quilproduction.pad.PadButton.X to "Tab"), it.keys) }
        kotlinx.coroutines.runBlocking { com.santiovox.quilproduction.runtime.AppCleanup.onRemove(c, app.id); quil.container.repository.remove(app.id) }; val end = SystemClock.uptimeMillis() + 5_000; while (PadProfiles.own(c, app.id) && SystemClock.uptimeMillis() < end) Thread.sleep(100); assertFalse("remover o app leva o perfil", PadProfiles.own(c, app.id))
    }

    /** AD-21: na TV ou com controle, o que não tem botão (medidas no alto de Desempenho) também se alcança, e só depois disso o foco sai para a barra de cima. */
    @Test
    fun theArrowsReachWhatHasNoButton() {
        val p = VirtualPad().also { pad = it }; screen("desempenho"); see.see("Desempenho")
        repeat(12) { p.dpad(0, 1); Thread.sleep(200) }; see.gone("Temperatura da bateria")
        val end = SystemClock.uptimeMillis() + 25_000; var top = false
        while (see.focused()?.contains("Voltar") != true) { assertTrue("não chegou à barra; foco em ${see.focused()}", SystemClock.uptimeMillis() < end); p.dpad(0, -1); Thread.sleep(350); top = top || see.find("Temperatura da bateria") != null }
        assertTrue("as medidas do alto apareceram antes de o foco sair", top)
    }

    /** AD-21: passar por um campo com o controle não cobre a tela com o teclado; confirmar no campo, sim. */
    @Test
    fun theKeyboardOnlyRisesWhenThePersonConfirms() {
        val before = see.shell("settings get secure show_ime_with_hard_keyboard").trim(); see.shell("settings put secure show_ime_with_hard_keyboard 1")
        fun shown() = Regex("mInputShown=true").containsMatchIn(see.shell("dumpsys input_method"))
        try {
            val p = VirtualPad().also { pad = it }; screen("criar"); see.see("Que app você quer?"); Thread.sleep(800)
            repeat(6) { if (see.focused()?.contains("Descreva") != true) { p.dpad(0, if (it < 3) -1 else 1); Thread.sleep(300) } }; assertTrue("foco: ${see.focused()}", see.focused()?.contains("Descreva") == true)
            Thread.sleep(1_200); assertFalse("o teclado subiu sozinho", shown())
            p.press(VirtualPad.A); val end = SystemClock.uptimeMillis() + 6_000; while (!shown()) { assertTrue("A no campo não abriu o teclado", SystemClock.uptimeMillis() < end); Thread.sleep(150) }
        } finally { see.shell(if (before == "null") "settings delete secure show_ime_with_hard_keyboard" else "settings put secure show_ime_with_hard_keyboard $before") }
    }

    /** AD-21: sem controle nenhum, a tela tem todos os botões de um Xbox: a alavanca direita, o direcional que escorrega de um lado para o outro, L3 e R3. */
    @Test
    fun theScreenPadHasEveryButtonOfARealOne() {
        val app = quil.installHtml(game.format("Completo", "window.B={};window.R=0;setInterval(()=>{const g=[...navigator.getGamepads()].filter(Boolean)[0];if(!g)return;g.buttons.forEach((b,i)=>{if(b.pressed)B[i]=(B[i]||0)+1});R=Math.max(R,g.axes[2]);window.AGORA=g.buttons.filter(b=>b.pressed).length+'|'+g.axes.join()},16);"), emptySet())
        PadProfiles.save(c, app.id, PadProfile(mode = PadMode.APP, touch = true)); val s = quil.open(app)
        see.see("Mais botões"); see.tapAnywhere("Mais botões"); see.see("Direcional para cima"); see.see("Só os botões principais"); assertTrue("a escolha fica guardada neste app", PadProfiles.load(c, app.id).full)
        fun hold(what: String) = see.see(what).bounds.let { see.shell("input swipe ${it.centerX()} ${it.centerY()} ${it.centerX()} ${it.centerY()} 600") } // o jogo olha o controle a cada quadro: um toque de 0 ms cairia entre dois
        hold("Botão L3"); s.until("L3", "B[10]"); hold("Botão R3"); s.until("R3", "B[11]")
        val r = see.see("Alavanca direita").bounds; see.shell("input swipe ${r.centerX()} ${r.centerY()} ${r.right - 6} ${r.centerY()} 2500"); android.util.Log.i("QuilTeste", "alavanca direita chegou a ${s.raw("window.R")}"); s.until("alavanca direita", "R>0.8")
        // o dedo começa em cima, escorrega para a direita e só então levanta
        val up = see.see("Direcional para cima").bounds; val right = see.see("Direcional para a direita").bounds; s.js("B={};return 1")
        see.shell("input swipe ${up.centerX()} ${up.centerY()} ${right.centerX()} ${right.centerY()} 700"); s.until("cima e direita no mesmo toque", "B[12] && B[15] && !B[13] && !B[14]"); s.until("nada fica apertado", "AGORA==='0|0,0,0,0'")
        see.shell("screencap -p /data/local/tmp/controles.png")
        see.tapAnywhere("Só os botões principais"); see.gone("Direcional para cima")
    }

    private fun screen(route: String) = c.startActivity(Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra(MainActivity.EXTRA_ROUTE, route))
}
