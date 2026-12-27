package com.santiovox.quilproduction

import com.santiovox.quilproduction.manifest.AppIntegration
import com.santiovox.quilproduction.manifest.ManifestScan
import com.santiovox.quilproduction.manifest.ManifestScanner
import com.santiovox.quilproduction.manifest.WebManifest
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.DeviceTier
import com.santiovox.quilproduction.runtime.ScheduleLog
import com.santiovox.quilproduction.runtime.Triggers
import com.santiovox.quilproduction.ui.TaskTexts
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** As regras puras da 4.12.0: faixa do aparelho, motivo do atraso, gatilhos, atalhos/compartilhar e manifesto de site. */
class BackgroundAndIntegrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun input(ram: Long, cores: Int = 8, freq: Long = 2_800, vulkan: Int = 103, free: Long = ram / 2, thermal: Int = 0, save: Boolean = false, is64: Boolean = true, low: Boolean = false, media: Int = 0) =
        DeviceTier.Input(ram, free, low, cores, cores / 2, freq, is64, vulkan, media, 3.0, 120.0, thermal, save)

    private fun tier(i: DeviceTier.Input) = DeviceTier.decide(i).getString("tier")

    @Test
    fun theDeviceTierFollowsTheHardwareAndTheUserCanOverrideIt() {
        assertEquals("high", tier(input(11_500)))
        assertEquals("medium", tier(input(5_600)))
        assertEquals("medium", tier(input(11_500, vulkan = 100)))
        assertEquals("basic", tier(input(1_900)))
        assertEquals("basic", tier(input(11_500, low = true)))
        assertEquals("basic", tier(input(5_600, is64 = false)))
        assertEquals("basic", tier(input(3_600, cores = 4, freq = 1_500)))
        assertEquals("high", tier(input(5_600, media = 33)))
        val mine = DeviceTier.decide(input(1_900), "high")
        assertEquals("high", mine.getString("tier")); assertEquals("basic", mine.getString("auto")); assertEquals("user", mine.getString("source"))
        // valor estranho guardado não vira faixa
        assertEquals("medium", DeviceTier.decide(input(5_600), "turbo").getString("tier"))
        for (i in listOf(input(11_500), input(5_600), input(1_900))) assertTrue(DeviceTier.decide(i).getJSONArray("reasons").length() > 0)
    }

    @Test
    fun heatAndPowerSavingLowerTheChoicesWithoutChangingTheTier() {
        val cool = DeviceTier.decide(input(11_500)); val hot = DeviceTier.decide(input(11_500, thermal = 3)); val saving = DeviceTier.decide(input(11_500, save = true))
        assertEquals("high", hot.getString("tier"))
        assertEquals(120, cool.getJSONObject("choices").getInt("fps"))
        assertTrue(hot.getJSONObject("choices").getInt("fps") <= 60)
        assertTrue(hot.getJSONObject("choices").getInt("threads") < cool.getJSONObject("choices").getInt("threads"))
        assertEquals(60, saving.getJSONObject("choices").getInt("fps"))
        // o modelo sugerido cabe na memória LIVRE, e um aparelho de 32 bits não recebe sugestão nenhuma
        assertTrue(DeviceTier.decide(input(8_000, free = 1_000)).getJSONObject("choices").getLong("maxModelMb") <= 600)
        assertEquals(0, DeviceTier.decide(input(3_600, is64 = false)).getJSONObject("choices").getLong("maxModelMb"))
        // um único núcleo não pede zero nem menos threads
        assertEquals(1, DeviceTier.decide(input(1_900, cores = 1)).getJSONObject("choices").getInt("threads"))
    }

    private fun late(ms: Long, doze: Boolean = false, save: Boolean = false, bucket: Int = 10, free: Boolean = true, exact: Boolean = true, boot: Boolean = false) =
        ScheduleLog.reason(ms, ScheduleLog.Conditions(doze, save, bucket, free, exact, boot))

    @Test
    fun aDelayedTaskAlwaysSaysWhy() {
        assertNull(late(30_000, doze = true))
        assertTrue(late(600_000, doze = true)!!.contains("repouso"))
        assertTrue(late(600_000, doze = true, boot = true)!!.contains("desligado"))
        assertTrue(late(600_000, bucket = 45)!!.contains("restringiu"))
        assertTrue(late(600_000, save = true)!!.contains("economia"))
        assertTrue(late(600_000, exact = false)!!.contains("exatos"))
        assertTrue(late(600_000, free = false)!!.contains("bateria"))
        assertTrue(late(600_000)!!.contains("sem dizer"))
    }

    private fun code(f: () -> Unit) = try { f(); "ok" } catch (e: BridgeException) { e.code }

    @Test
    fun triggersAcceptOnlyWhatAndroidDeliversToAClosedApp() {
        assertEquals("charging", Triggers.parse(JSONObject("""{"when":"charging"}""")).getString("event"))
        val bt = Triggers.parse(JSONObject("""{"when":{"event":"bluetooth","device":" Fone ","once":true,"cooldownMs":5}}"""))
        assertEquals("Fone", bt.getString("device")); assertTrue(bt.getBoolean("once")); assertEquals(Triggers.MIN_COOLDOWN_MS, bt.getLong("cooldownMs"))
        assertEquals("bad_args", code { Triggers.parse(JSONObject("""{"when":"headset"}""")) })
        assertEquals("bad_args", code { Triggers.parse(JSONObject("""{"when":{}}""")) })
        // os números dos trabalhos dos gatilhos nunca coincidem com os dos scripts
        for (k in listOf("a/x", "b/y", "c/z")) assertTrue(Triggers.jobId(k) and 0x40000000 != 0 && Triggers.jobId(k) > 0)
    }

    private fun integration(json: String, w: MutableList<String> = mutableListOf()) = AppIntegration.parse(JSONObject(json), w)

    @Test
    fun shortcutsAndShareAreCheckedAndNeverRefuseTheApp() {
        val w = mutableListOf<String>()
        val i = integration("""{"shortcuts":[{"id":"nova","name":"Nova nota"},{"id":"nova","name":"Repetida"},{"id":"site","name":"Site","url":"https://exemplo.com"},{"id":"sobe","name":"Sobe","url":"../outro/x.html"},{"id":"ok","name":"Abrir","url":"paginas/a.html?x=1#fim"}],
            "share":{"accept":["image/*","foo","application/pdf"]}}""", w)
        assertEquals(listOf("nova", "ok"), i.shortcuts.map { it.id })
        assertEquals("/paginas/a.html?x=1#fim", i.shortcuts[1].url)
        assertEquals(4, w.size)
        assertTrue(i.accepts(listOf("image/png", "application/pdf"), false))
        assertFalse(i.accepts(listOf("image/png", "video/mp4"), false))
        assertFalse("só arquivos: texto puro não entra", i.accepts(emptyList(), true))
        assertTrue(integration("""{"share":{"text":true}}""").accepts(emptyList(), true))
        assertTrue("nada aceito = ignorado", integration("""{"share":{"accept":[],"text":false}}""").share == null)
        // vai e volta pelo banco
        val again = AppIntegration.of(i.toJson())
        assertEquals(i.toJson(), again.toJson())
        assertTrue(AppIntegration.of("lixo").empty)
        for (bad in listOf("javascript:alert(1)", "//evil.com/x", "https://a", "\\\\srv\\x", "a/../../b", "", "x\u0000y")) assertNull(bad, AppIntegration.safeUrl(bad))
    }

    private fun file(name: String, text: String) = File(tmp.root, name).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun png(name: String) = File(tmp.root, name).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(64)) }

    @Test
    fun aWebAppManifestBecomesAQuilManifest() {
        val page = file("site/index.html", "<html><head><link rel='manifest' crossorigin href=\"app/manifest.webmanifest?v=3\"></head></html>")
        file("site/app/inicio.html", "<h1>oi</h1>"); png("site/app/i/192.png"); png("site/app/i/512m.png")
        file("site/app/manifest.webmanifest", """{"name":"Um nome que passa muito do limite de quarenta letras","short_name":"Notas","description":"Anote","display":"fullscreen","start_url":"./inicio.html?de=pwa",
            "icons":[{"src":"i/192.png","sizes":"192x192"},{"src":"i/512m.png","sizes":"512x512","purpose":"maskable"},{"src":"i/falta.png","sizes":"1024x1024"}],
            "shortcuts":[{"name":"Nova nota","url":"inicio.html?nova=1"},{"name":"Fora","url":"https://exemplo.com/"}],
            "share_target":{"action":"inicio.html","params":{"title":"t","text":"x","url":"u"}},"file_handlers":[]}""")
        val root = File(tmp.root, "site")
        val found = WebManifest.find(root, page)!!
        assertEquals("manifest.webmanifest", found.name)
        val w = WebManifest.convert(root, found, "web.abc", "index.html")
        assertEquals("192.png", w.icon!!.name)
        assertTrue(w.notes.any { "file_handlers" in it })
        val m = (ManifestScanner.parse(w.quil.toString()) as ManifestScan.Found).manifest
        assertEquals("Notas", m.name); assertEquals("app/inicio.html", m.entry); assertEquals("immersive", m.display)
        assertEquals(listOf("/app/inicio.html?nova=1"), m.integration.shortcuts.map { it.url })
        val share = m.integration.share!!
        assertEquals("/app/inicio.html", share.url); assertEquals(mapOf("title" to "t", "text" to "x", "url" to "u"), share.params); assertTrue(share.text)
    }

    @Test
    fun aMiniAppBecomesAnAppAndSaysWhatDoesNotExistHere() {
        file("mini/pages/index/index.html", "<p>"); file("mini/pages/detalhe/detalhe.html", "<p>"); file("mini/app.js", "App({})")
        file("mini/manifest.json", """{"app_id":"org.Example.miniapp","name":"Mini","icons":[],"version":{"name":"1.0.1","code":11},"platform_version":{"min_code":1},"pages":["pages/index/index","pages/detalhe/detalhe"],
            "window":{"fullscreen":true},"req_permissions":[{"name":"system.permission.LOCATION","reason":"mapa"},{"name":"system.permission.CALENDAR"}],"widgets":[{"name":"w","path":"widgets/i"}]}""")
        val root = File(tmp.root, "mini"); val page = File(root, "pages/index/index.html")
        val w = WebManifest.convert(root, WebManifest.find(root, page)!!, "web.m", "pages/index/index.html")
        val m = (ManifestScanner.parse(w.quil.toString()) as ManifestScan.Found).manifest
        assertEquals("org.example.miniapp", m.id); assertEquals("1.0.1", m.version); assertEquals("pages/index/index.html", m.entry); assertEquals("immersive", m.display); assertEquals(listOf("location"), m.permissions.toList())
        for (said in listOf("system.permission.CALENDAR", "widgets", "App()")) assertTrue(said, w.notes.any { said in it })
        assertTrue("não é PWA", w.notes.none { "PWA" in it })
        // página que não existe ou que sai do pacote não vira página inicial
        file("mini/manifest.json", """{"app_id":"org.example.miniapp","name":"Mini","pages":["../../fora"]}""")
        assertEquals("pages/index/index.html", WebManifest.convert(root, WebManifest.find(root, page)!!, "web.m", "pages/index/index.html").quil.getString("entry"))
    }

    @Test
    fun otherManifestsAndPathsOutsideThePackageAreNotUsed() {
        file("segredo.webmanifest", """{"name":"x","start_url":"/"}""")
        val page = file("ext/index.html", "<link rel=manifest href='../segredo.webmanifest'>")
        file("ext/manifest.json", """{"manifest_version":3,"name":"Extensão"}""")
        assertNull(WebManifest.find(File(tmp.root, "ext"), page))
        // POST de arquivos: aceito, mas dito que não há servidor para receber
        val p2 = file("post/index.html", "<p>")
        file("post/manifest.json", """{"name":"Fotos","start_url":".","share_target":{"action":"/recebe","method":"POST","params":{"files":[{"name":"f","accept":["image/*",".jpg"]}]}}}""")
        val w = WebManifest.convert(File(tmp.root, "post"), WebManifest.find(File(tmp.root, "post"), p2)!!, "web.p", "index.html")
        val m = (ManifestScanner.parse(w.quil.toString()) as ManifestScan.Found).manifest
        assertEquals("index.html", m.entry); assertEquals(listOf("image/*"), m.integration.share!!.accept); assertEquals("", m.integration.share!!.url)
        assertTrue(w.notes.any { "POST" in it })
    }

    @Test
    fun languagesAndEnginesAreReadStrictlyAndABadOneNeverRefusesTheApp() {
        val w = mutableListOf<String>()
        val i = AppIntegration.parse(JSONObject("""{
            "languages":[{"id":"sol","name":"Sol","version":"1.2.0","extensions":[".SOL","sol","s o l"],"compiler":"#c","library":"lib/base.js"},
                {"id":"sol","extensions":["x"],"compiler":"#c"},{"id":"fuga","extensions":["f"],"compiler":"../fora.js"},{"id":"web","extensions":["w"],"compiler":"https://exemplo.com/c.js"},{"id":"vazia","extensions":[],"compiler":"#c"}, 7],
            "engines":[{"id":"traco","module":"motor/index.js","handles":["cena-1","má"]},{"id":"nada"},{"id":"v","version":"../1","module":"a.js"}]}"""), w)
        val l = i.languages.single()
        assertEquals("sol", l.id); assertEquals(listOf("sol"), l.extensions); assertEquals("#c", l.compiler); assertEquals("lib/base.js", l.library); assertEquals("", l.sample)
        val e = i.engines.single()
        assertEquals("motor/index.js", e.module); assertEquals("1.0.0", e.version); assertEquals(listOf("cena-1"), e.handles)
        assertEquals("cada item recusado tem um aviso", 7, w.size)
        val back = AppIntegration.of(i.toJson())
        assertEquals(l.version, back.languages.single().version); assertEquals(e.module, back.engines.single().module)
        assertTrue(AppIntegration.parse(JSONObject("""{"languages":"sol","engines":{}}"""), w).empty)
    }

    @Test
    fun thePanelTextsSayWhatHappened() {
        val d = { ms: Long -> "[$ms]" }
        assertEquals("Próxima: [5] · repete a cada 24 h", TaskTexts.whenText(JSONObject("""{"at":5,"repeat":86400000}"""), d))
        assertEquals("Dispara ao conectar Fone, uma vez", TaskTexts.whenText(JSONObject("""{"when":{"event":"bluetooth","device":"Fone","once":true}}"""), d))
        assertEquals("Programa Python e notificação", TaskTexts.does(JSONObject("""{"script":{"engine":"python"},"notification":{}}""")))
        assertEquals("Ainda não rodou.", TaskTexts.last(null, d))
        assertEquals("Última: [9] (horário), com 12 min de atraso. Falhou: sem rede.", TaskTexts.last(JSONObject("""{"at":9,"cause":"horário","delayMs":720000,"status":"failed","error":"sem rede"}"""), d))
    }
}
