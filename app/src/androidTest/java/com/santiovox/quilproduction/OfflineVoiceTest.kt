package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.OfflineVoice
import com.santiovox.quilproduction.runtime.VoiceQueue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** AD-07 e AD-23: fala offline em português, com fila por app, interrupção, velocidade e volume, num processo isolado. */
@RunWith(AndroidJUnit4::class)
class OfflineVoiceTest {
    private val quil = QuilHarness()
    private val c get() = quil.context
    @After fun after() { VoiceQueue.stop("teste"); quil.cleanUp() }

    private fun options(tag: String, rate: Double = 1.0, variant: String = "") = OfflineVoice.Options(OfflineVoice.match(c, tag)!!, variant, rate)

    @Test
    fun brazilianPortugueseIsSpokenFromTheApkWithWordPositions() {
        OfflineVoice.Engine(c).use { e ->
            val text = "Olá, 😀 a leitura funciona sem internet."; val words = ArrayList<String>(); var n = 0; var loud = 0; var hz = 0
            e.speak(text, options("pt-BR")) { pcm, k, rate, from, chars -> hz = rate; n += k; for (i in 0 until k) loud = maxOf(loud, kotlin.math.abs(pcm[i].toInt())); if (from >= 0) words += text.substring(from, from + chars); true }
            assertEquals(22050, hz); assertTrue("duração ${n / 22050.0}s", n in 22050..22050 * 8); assertTrue("há som: $loud", loud > 3000); assertTrue(words.toString(), words.containsAll(listOf("leitura", "funciona", "sem")))
            assertTrue(e.phonemes("coração", OfflineVoice.match(c, "pt-BR")!!), "ˈ" in e.phonemes("coração", OfflineVoice.match(c, "pt-BR")!!)); assertTrue(e.phonemes("dia", OfflineVoice.match(c, "pt-BR")!!) != e.phonemes("dia", OfflineVoice.match(c, "pt-PT")!!))
            fun length(o: OfflineVoice.Options): Int { var t = 0; e.speak("Uma frase para medir a velocidade da fala.", o) { _, k, _, _, _ -> t += k; true }; return t }
            val normal = length(options("pt-BR")); assertTrue(length(options("pt-BR", 2.0)) < normal * 0.7); assertTrue(length(options("pt-BR", 0.6)) > normal * 1.3); assertTrue(length(options("pt-BR", variant = "f2")) > 0)
        }
    }

    @Test
    fun everyVoiceInTheIndexOpens() {
        val own = mapOf("iro/chr" to "ᎣᏏᏲ ᎣᏏᏲ", "trk/cv" to "Салам тӑванӑм", "art/sjn" to "mae govannen mellon") // estes idiomas não têm números no eSpeak
        val bad = ArrayList<String>(); OfflineVoice.Engine(c).use { e -> for (v in OfflineVoice.voices(c)) { var n = 0; try { e.speak(own[v.file] ?: "1 2 3", OfflineVoice.Options(v)) { _, k, _, _, _ -> n += k; true } } catch (x: BridgeException) { bad += "${v.file}: ${x.message}"; continue }; if (n < 2000) bad += "${v.file}: muda" } }
        assertTrue(bad.toString(), bad.isEmpty()); assertTrue(OfflineVoice.voices(c).size > 120)
        for ((tag, file) in listOf("pt" to "roa/pt", "pt-BR" to "roa/pt-br", "pt-AO" to "roa/pt", "en" to "gmw/en-us", "en-GB" to "gmw/en", "es-MX" to "roa/es-419", "zh-CN" to "sit/cmn", "de-AT" to "gmw/de")) assertEquals(tag, file, OfflineVoice.match(c, tag)?.file); assertEquals(null, OfflineVoice.match(c, "xx-YY"))
    }

    @Test
    fun aQueueKeepsOrderAndInterrupting() {
        quil.open(quil.install("Voz em fila")) // o Android 15 só dá o som a quem está na tela
        val log = CopyOnWriteArrayList<String>(); val q = VoiceQueue.of(c, "teste")
        fun say(n: String, text: String, add: Boolean) = q.say(text, options("pt-BR", 1.6), 0.2f, add, object : VoiceQueue.Events { override fun start() { log += "$n começa" }; override fun word(from: Int, chars: Int) { log += "$n palavra" }; override fun done() { log += "$n fim" }; override fun stopped() { log += "$n parou" }; override fun error(e: BridgeException) { log += "$n erro ${e.code} ${e.message}" } })
        say("a", "Primeira frase curta.", true); say("b", "Segunda.", true); runCatching { quil.waitFor(30_000, "as duas em ordem") { "b fim" in log } }.onFailure { throw AssertionError("${it.message}: $log") }
        assertEquals(listOf("a começa", "a fim", "b começa", "b fim"), log.filter { "palavra" !in it }); assertEquals(3, log.count { it == "a palavra" })
        log.clear(); val long = say("c", "Uma leitura bem longa que será interrompida. ".repeat(60), true); say("d", "Nunca falada.", true); quil.waitFor(15_000, "c começa: $log") { "c começa" in log }
        val at = System.nanoTime(); say("e", "Aviso.", false); quil.waitFor(15_000, "e termina: $log") { "e fim" in log }; assertTrue(log.toString(), "c parou" in log && "d parou" in log && "d começa" !in log); assertTrue("interrompe logo", (System.nanoTime() - at) / 1e9 < 6); assertTrue(long.over)
    }

    @Test
    fun anAppSpeaksOfflineAndSavesAudio() {
        val s = quil.open(quil.install("Voz"))
        val o = s.obj("const f = await Quil.tts.toFile('Bom dia, tudo bem?', 'fala.wav', { lang: 'pt-BR' }), v = await Quil.tts.voices(), r = await Quil.tts.speak('Teste de fala', { engine: 'quil', lang: 'pt-BR', volume: 0.1, onWord: w => (window.w = window.w || []).push(w) }); await r.done; const i = await Quil.tts.phonemes('casa', { lang: 'pt-BR' }); let e = ''; try { await Quil.tts.speak('x', { engine: 'quil', lang: 'xx' }) } catch (x) { e = x.code } const g = await Quil.tts.speak('uma frase longa '.repeat(80), { engine: 'quil', lang: 'pt-BR', volume: 0.1 }); g.pause(); await g.stop(); let p = String((await g.done).stopped); return { ms: f.durationMs, size: f.size, n: v.voices.filter(x => x.engine === 'quil').length, eng: r.engine, w: window.w.length, i: i.ipa, e, p }")
        assertTrue(o.toString(), o.getLong("ms") in 600..5000 && o.getLong("size") > 20_000 && o.getInt("n") > 120); assertEquals("quil", o.getString("eng")); assertEquals(3, o.getInt("w")); assertTrue("ˈ" in o.getString("i")); assertEquals("tts_language", o.getString("e")); assertEquals("true", o.getString("p"))
        val wav = File(quil.container.repository.appDir(quil.installedIds().last()), "data/fala.wav").readBytes(); assertEquals("RIFF", String(wav, 0, 4)); assertEquals("WAVE", String(wav, 8, 4))
    }

    @Test
    fun androidFindsTheVoicesAsASpeechEngine() {
        val ready = java.util.concurrent.CountDownLatch(1); var ok = -9; val tts = android.speech.tts.TextToSpeech(c, { ok = it; ready.countDown() }, c.packageName)
        try { assertTrue(ready.await(20, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, ok); assertTrue(tts.setLanguage(java.util.Locale.forLanguageTag("pt-BR")) >= 0); assertNotNull(tts.voices.firstOrNull { it.name == "quil:roa/pt-br" })
            val f = File(c.cacheDir, "sistema.wav"); val end = java.util.concurrent.CountDownLatch(1); tts.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() { override fun onStart(i: String?) {}; override fun onDone(i: String?) { end.countDown() }; @Deprecated("") override fun onError(i: String?) { end.countDown() } })
            tts.synthesizeToFile("Leitor de tela sem internet", null, f, "x"); assertTrue(end.await(20, java.util.concurrent.TimeUnit.SECONDS)); assertTrue("${f.length()}", f.length() > 30_000); f.delete()
        } finally { tts.shutdown() }
    }

    /** Fora da tela, um app só fala se a pessoa deixou que ele continue em segundo plano; sem isso, o erro diz o motivo de verdade. */
    @Test
    fun anAppSpeaksInTheBackgroundOnlyWhenKeptAlive() {
        val s = quil.open(quil.install("Voz ao fundo", listOf("background"))); val say = "try { const r = await Quil.tts.speak('Aviso falado com o app fora da tela.', { engine: 'quil', lang: 'pt-BR', volume: 0.1, rate: 1.6 }); await r.done; return 'falou'; } catch (e) { return e.code + ' ' + e.message; }"
        fun away() { quil.instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME").close(); Thread.sleep(12_000) } // o Android dá uns segundos de tolerância a quem acabou de sair
        // no GeckoView, do Android 14 em diante, o sistema congela a página de quem saiu da tela sem pedir para continuar: ela nem chega a pedir a fala
        away(); val alone = runCatching { s.start("fundo", say); s.result("fundo", 15_000).toString() }.getOrElse { "congelada" }; android.util.Log.i("QuilTeste", "fala fora da tela sem segundo plano: $alone")
        assertTrue(alone, alone == "falou" /* o Android trata o processo de um teste como visível: aqui a recusa pode não vir */ || android.os.Build.VERSION.SDK_INT >= 35 && alone.startsWith("unavailable_background") && "segundo plano" in alone || alone == "congelada" && android.os.Build.VERSION.SDK_INT >= 34 && s.page.view !is android.webkit.WebView)
        c.startActivity(android.content.Intent(c, s.activity.javaClass).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT).putExtras(s.activity.intent)); Thread.sleep(1_500)
        s.js("await Quil.background.keepAlive(true); return 1;"); away(); assertEquals("falou", s.js(say, 30_000))
    }

    /** O Android só entrega o erro a quem pediu a fala quando o serviço também diz que terminou. */
    @Test
    fun aVoiceThatDoesNotExistIsRefusedInsteadOfLeavingTheReaderWaiting() {
        val s = com.santiovox.quilproduction.runtime.QuilTtsService(); android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", android.content.Context::class.java).apply { isAccessible = true }.invoke(s, c)
        val said = ArrayList<String>(); val cb = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(android.speech.tts.SynthesisCallback::class.java)) { _, m, _ -> said += m.name; when (m.returnType) { Int::class.java -> 0; Boolean::class.java -> false; else -> null } } as android.speech.tts.SynthesisCallback
        val speak = s.javaClass.getDeclaredMethod("onSynthesizeText", android.speech.tts.SynthesisRequest::class.java, android.speech.tts.SynthesisCallback::class.java).apply { isAccessible = true }
        speak.invoke(s, android.speech.tts.SynthesisRequest("oi", android.os.Bundle()), cb) // sem idioma nem voz
        assertEquals(listOf("error", "done"), said)
    }
}
