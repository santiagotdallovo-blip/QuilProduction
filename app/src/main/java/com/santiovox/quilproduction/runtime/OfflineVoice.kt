package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.AssetManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** eSpeak NG (GPL-3.0-or-later). Só é carregado dentro de [VoiceSandboxService]. */
internal object NativeVoice {
    init { System.loadLibrary("quilvoz") }

    interface Sink { fun audio(pcm: ShortArray, from: Int, chars: Int): Boolean }

    @JvmStatic external fun init(assets: AssetManager): Int
    @JvmStatic external fun speak(utf8: ByteArray, voice: String, rate: Int, pitch: Int, range: Int, volume: Int, gap: Int, ssml: Boolean, sink: Sink): Int
    @JvmStatic external fun phonemes(utf8: ByteArray, voice: String): String?
}

/** Transforma texto em som num processo ISOLADO: o texto vem de um app e é interpretado por código C. As vozes são lidas do próprio APK. */
open class VoiceSandboxService : Service() {
    private val work = Executors.newSingleThreadExecutor()
    private var rate = 0

    private val messenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { msg ->
            val b = msg.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
            @Suppress("DEPRECATION") val out = b.getParcelable<ParcelFileDescriptor>("out")
            if (out != null) work.execute { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(out).use { answer(b, DataOutputStream(it.buffered(16 * 1024))) } } }
            true
        })
    }

    private fun answer(b: Bundle, o: DataOutputStream) {
        if (rate == 0) rate = NativeVoice.init(assets)
        val text = b.getString("text").orEmpty().replace('\u0000', ' ').toByteArray(Charsets.UTF_8) + 0
        o.writeInt(rate)
        if (rate <= 0) { o.flush(); return }
        if (b.getBoolean("phonemes")) { val p = NativeVoice.phonemes(text, b.getString("voice")!!); o.writeByte(if (p == null) 1 else 0); val d = p.orEmpty().toByteArray(Charsets.UTF_8); o.writeInt(d.size); o.write(d); o.flush(); return }
        var bytes = ByteArray(0)
        val status = NativeVoice.speak(text, b.getString("voice")!!, b.getInt("rate"), b.getInt("pitch"), b.getInt("range"), 100, b.getInt("gap"), b.getBoolean("ssml"), object : NativeVoice.Sink {
            override fun audio(pcm: ShortArray, from: Int, chars: Int): Boolean = try {
                o.writeByte('A'.code); o.writeInt(from); o.writeInt(chars); o.writeInt(pcm.size)
                if (bytes.size < pcm.size * 2) bytes = ByteArray(pcm.size * 2)
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm); o.write(bytes, 0, pcm.size * 2); o.flush(); true
            } catch (_: IOException) { false } // o outro lado fechou: foi interrompido
        })
        o.writeByte('Z'.code); o.writeInt(status); o.flush()
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder
    override fun onDestroy() { super.onDestroy(); android.os.Process.killProcess(android.os.Process.myPid()) }
}

/** As vozes que vêm no Quil e o processo que as fala. */
object OfflineVoice {
    /** [file]: o que o eSpeak abre («roa/pt-br»); [tags]: idiomas atendidos, o principal primeiro. */
    class Voice(val file: String, val name: String, val tags: List<String>) { val id get() = PREFIX + file; val lang get() = tags.first() }
    class Options(val voice: Voice, val variant: String = "", val rate: Double = 1.0, val pitch: Double = 1.0, val range: Double = 1.0, val gap: Int = 0, val ssml: Boolean = false)

    const val PREFIX = "quil:"
    const val WORDS_PER_MINUTE = 175
    private const val INDEX = "voz/indice.txt"
    @Volatile private var known: List<Voice>? = null
    @Volatile private var variants: List<String> = emptyList()

    /** `v<TAB>arquivo<TAB>nome<TAB>idiomas` e `t<TAB>timbre`, gerado por tools/quilkit/vozes.py. */
    fun voices(c: Context): List<Voice> = known ?: c.assets.open(INDEX).bufferedReader().useLines { l ->
        val v = ArrayList<Voice>(); val t = ArrayList<String>()
        l.forEach { s -> val p = s.split('\t'); if (p[0] == "v" && p.size == 4) v += Voice(p[1], p[2], p[3].split(' ')) else if (p[0] == "t") t += p[1] }
        variants = t; known = v; v
    }

    fun variants(c: Context): List<String> { voices(c); return variants }

    /** «pt-BR» -> a voz do Brasil; «pt-AO» -> a de Portugal ou a do Brasil, nunca a de outro idioma. */
    fun match(c: Context, tag: String): Voice? = pick(voices(c), tag)

    internal fun pick(all: List<Voice>, tag: String): Voice? {
        val want = tag.trim().replace('_', '-').lowercase(Locale.ROOT); if (want.isEmpty()) return null
        val alias = when { want == "zh" || want.startsWith("zh-") && !want.startsWith("zh-hk") -> "cmn"; want.startsWith("zh-hk") -> "yue"; want == "nb" || want == "nn" || want.startsWith("nb-") -> "nb"; want == "en" -> "en-us"; want == "iw" -> "he"; want == "in" -> "id"; else -> want }
        val main = alias.substringBefore('-')
        return all.firstOrNull { it.lang == alias } ?: all.firstOrNull { alias in it.tags } ?: all.firstOrNull { it.lang == main } ?: all.firstOrNull { main in it.tags } ?: all.firstOrNull { it.lang.substringBefore('-') == main }
    }

    fun byId(c: Context, id: String): Voice? = id.removePrefix(PREFIX).lowercase(Locale.ROOT).let { f -> voices(c).firstOrNull { it.file == f } }

    /** Corta onde a voz já pararia: um livro inteiro é falado aos pedaços, sem esperar tudo ficar pronto nem mandar tudo de uma vez ao outro processo. */
    internal fun pieces(text: String, max: Int = 1200): List<IntRange> {
        val out = ArrayList<IntRange>(); var at = 0
        while (at < text.length) {
            var end = minOf(text.length, at + max)
            if (end < text.length) {
                val cut = (end - 1 downTo at + max / 3).firstOrNull { text[it] == '\n' || (text[it] in ".!?…。！？" && it + 1 < text.length && text[it + 1].isWhitespace()) || text[it] in "。！？" } ?: (end - 1 downTo at + max / 3).firstOrNull { text[it] in ",;:" && text[it + 1].isWhitespace() } ?: (end - 1 downTo at + 1).firstOrNull { text[it].isWhitespace() }
                end = (cut ?: (end - 1)) + 1; if (end < text.length && text[end - 1].isHighSurrogate()) end--
            }
            if (text.substring(at, end).isNotBlank()) out += at until end
            at = end
        }
        return out
    }

    /** Um processo de fala, reaproveitado enquanto há o que falar. Uma síntese por vez. */
    /** Os processos de fala dos apps e, à parte, o do leitor de tela: no Android 8 e 9 as vagas são contadas, e um app falando não pode calar quem depende da voz. */
    private val forApps = listOf(VoiceSandboxService::class.java, VoiceSandboxSlot2::class.java)
    val forReader = listOf(VoiceSandboxReader::class.java)

    class Engine(context: Context, services: List<Class<out Service>> = forApps) : Closeable {
        private val ready = CountDownLatch(1); @Volatile private var service: Messenger? = null; @Volatile private var closed = false
        private val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { service = binder?.let { Messenger(it) }; ready.countDown() }
            override fun onServiceDisconnected(name: ComponentName?) { service = null }
        }
        private val binding = IsolatedBinding.bind(context.applicationContext, services, "voz-" + UUID.randomUUID(), connection) ?: throw BridgeException("tts_unavailable", "O Android não criou o processo de fala")

        private fun <T> ask(b: Bundle, read: (DataInputStream, Int) -> T): T {
            if (closed || !ready.await(20, TimeUnit.SECONDS) || closed) throw BridgeException("tts_unavailable", "O processo de fala não respondeu")
            val (from, to) = ParcelFileDescriptor.createPipe()
            try { (service ?: throw BridgeException("tts_error", "O processo de fala terminou")).send(Message.obtain().apply { data = b.apply { putParcelable("out", to) } }) } catch (e: Throwable) { from.close(); throw if (e is android.os.RemoteException) BridgeException("tts_error", "O processo de fala terminou") else e } finally { to.close() }
            try {
                DataInputStream(BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(from), 32 * 1024)).use { i ->
                    val rate = i.readInt(); if (rate !in 8000..48000) throw BridgeException("tts_unavailable", "Os dados de voz não abriram"); return read(i, rate)
                }
            } catch (e: EOFException) { throw BridgeException("tts_error", "O processo de fala parou no meio") } catch (e: IOException) { throw BridgeException("tts_error", "Falha ao falar") }
        }

        /** [sink] recebe som, taxa e a palavra que começa ali (posição e tamanho em UTF-16, ou -1); devolver false interrompe. */
        fun speak(text: String, o: Options, sink: (pcm: ShortArray, count: Int, rate: Int, from: Int, chars: Int) -> Boolean) {
            val b = Bundle().apply {
                putString("text", text); putString("voice", o.voice.file + if (o.variant.isEmpty()) "" else "+" + o.variant.lowercase(Locale.ROOT)); putBoolean("ssml", o.ssml); putInt("gap", o.gap.coerceIn(0, 100))
                putInt("rate", (o.rate * WORDS_PER_MINUTE).toInt().coerceIn(80, 450)); putInt("pitch", (o.pitch * 50).toInt().coerceIn(0, 99)); putInt("range", (o.range * 50).toInt().coerceIn(0, 99))
            }
            ask(b) { i, rate ->
                var pcm = ShortArray(4096); var raw = ByteArray(8192)
                while (true) when (i.readUnsignedByte()) {
                    'A'.code -> {
                        val from = i.readInt(); val chars = i.readInt(); val n = i.readInt(); if (n !in 0..(1 shl 20)) throw IOException("quadro inválido")
                        if (n > pcm.size) { pcm = ShortArray(n); raw = ByteArray(n * 2) }
                        i.readFully(raw, 0, n * 2); ByteBuffer.wrap(raw, 0, n * 2).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm, 0, n)
                        // o eSpeak conta caracteres a partir de 1; o JavaScript e o Android contam unidades UTF-16 a partir de 0
                        val start = if (from > 0) runCatching { text.offsetByCodePoints(0, from - 1) }.getOrDefault(-1) else -1; val len = if (start >= 0) runCatching { text.offsetByCodePoints(start, chars) - start }.getOrDefault(0) else 0
                        if (!sink(pcm, n, rate, start, len)) return@ask
                    }
                    'Z'.code -> { val s = i.readInt(); if (s != 0) throw BridgeException(if (s == 1) "tts_voice" else "tts_error", if (s == 1) "Voz indisponível: ${o.voice.name}" else "Falha ao falar"); return@ask }
                    else -> throw IOException("quadro inválido")
                }
            }
        }

        fun phonemes(text: String, voice: Voice): String = ask(Bundle().apply { putString("text", text); putString("voice", voice.file); putBoolean("phonemes", true) }) { i, _ ->
            if (i.readUnsignedByte() != 0) throw BridgeException("tts_voice", "Voz indisponível: ${voice.name}"); val n = i.readInt(); if (n !in 0..65536) throw IOException("quadro inválido"); String(ByteArray(n).also { i.readFully(it) }, Charsets.UTF_8)
        }

        override fun close() { closed = true; binding.unbind(); ready.countDown() } // quem esperava o processo abrir é avisado já
    }

    /** Grava um WAV (PCM 16 bits, mono). O arquivo só aparece quando está inteiro. Devolve a duração em ms. */
    fun toWav(c: Context, text: String, o: Options, out: File, keepGoing: () -> Boolean = { true }): Long {
        val tmp = File(out.path + ".parcial"); out.parentFile?.mkdirs()
        try {
            var frames = 0L; var hz = 0
            RandomAccessFile(tmp, "rw").use { f ->
                f.setLength(0); f.write(ByteArray(44))
                Engine(c).use { e -> for (p in pieces(text)) { if (!keepGoing()) throw BridgeException("cancelled", "Cancelado"); e.speak(text.substring(p), o) { pcm, n, rate, _, _ -> hz = rate; val b = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN); b.asShortBuffer().put(pcm, 0, n); f.write(b.array()); frames += n; if (frames * 2 > 2_000_000_000L) throw BridgeException("too_large", "O áudio passa de 2 GB"); keepGoing() } } }
                if (!keepGoing()) throw BridgeException("cancelled", "Cancelado")
                if (frames == 0L) throw BridgeException("tts_error", "Nada para falar neste texto")
                val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN); h.put("RIFF".toByteArray()).putInt((36 + frames * 2).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(hz).putInt(hz * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt((frames * 2).toInt())
                f.seek(0); f.write(h.array()); f.fd.sync()
            }
            if (out.exists() && !out.delete() || !tmp.renameTo(out)) throw BridgeException("io_error", "Não foi possível gravar o áudio")
            return frames * 1000 / hz
        } finally { tmp.delete() }
    }
}

/**
 * A fila de fala de UM dono (um app, ou a tela do Quil): as falas dele saem em ordem, sem se sobrepor, e nada de um dono interrompe outro
 * a não ser o foco de áudio do Android. O processo de fala fecha sozinho 30 s depois da última
 * (2 s no Android 8 e 9, onde só cabem dois ao mesmo tempo e um app parado não pode ocupar o lugar de outro).
 */
class VoiceQueue private constructor(private val context: Context, private val owner: String) {
    interface Events { fun start() {}; fun word(from: Int, chars: Int) {}; fun done() {}; fun stopped() {}; fun error(e: BridgeException) {} }

    inner class Item internal constructor(internal val text: String, internal val o: OfflineVoice.Options, volume: Float, internal val events: Events, internal val number: Long) : Closeable {
        @Volatile internal var cancelled = false; @Volatile internal var paused = false; @Volatile internal var over = false; @Volatile internal var volume = volume; @Volatile internal var track: AudioTrack? = null
        fun pause() { paused = true; runCatching { track?.pause() } }
        fun resume() { paused = false; runCatching { track?.play() } }
        fun volume(v: Float) { volume = v; runCatching { track?.setVolume(v) } }
        override fun close() { cancelled = true; runCatching { track?.pause(); track?.flush() } }
    }

    private val line = LinkedBlockingDeque<Item>()
    private var running = false
    private var count = 0L
    /** Tudo o que foi pedido até este número está cancelado: alcança também a fala que já saiu da fila e ainda não começou. */
    @Volatile private var silent = 0L
    private val audio = context.getSystemService(AudioManager::class.java)

    @Synchronized
    fun say(text: String, o: OfflineVoice.Options, volume: Float, add: Boolean, events: Events): Item {
        if (!add) stopAll()
        if (line.size >= 200) throw BridgeException("limit_reached", "Falas demais na fila (máximo 200)")
        val item = Item(text, o, volume.coerceIn(0f, 1f), events, ++count); line += item; current?.let { if (!add) it.close() }
        if (!running) { running = true; thread(name = "voz-$owner", isDaemon = true) { work() } }
        return item
    }

    @Volatile private var current: Item? = null

    @Synchronized
    fun stopAll() { silent = count; val gone = ArrayList<Item>(); line.drainTo(gone); gone.forEach { it.cancelled = true; it.events.stopped() }; current?.close() }

    private fun work() {
        var engine: OfflineVoice.Engine? = null
        try {
            while (true) {
                val item = line.poll(if (android.os.Build.VERSION.SDK_INT >= 29) 30 else 2, TimeUnit.SECONDS)
                if (item == null) { synchronized(this) { if (line.isEmpty()) { running = false; return } }; continue }
                current = item; if (item.number <= silent) item.cancelled = true
                try {
                    if (!item.cancelled) { val e = engine ?: OfflineVoice.Engine(context).also { engine = it }; play(e, item) }
                    item.over = true; if (item.cancelled) item.events.stopped() else item.events.done()
                } catch (e: BridgeException) { runCatching { engine?.close() }; engine = null; item.over = true; if (item.cancelled) item.events.stopped() else item.events.error(e) } catch (e: Exception) { runCatching { engine?.close() }; engine = null; item.over = true; item.events.error(BridgeException("tts_error", e.message?.take(120) ?: "Falha ao falar")) }
                current = null
            }
        } finally { runCatching { engine?.close() } }
    }

    private class Word(val frame: Long, val from: Int, val chars: Int)

    /** Por que o Android não deu o som: uma ligação, ou (Android 15 em diante) ninguém na tela nem mantido em segundo plano. */
    private fun refused(): BridgeException = if (android.os.Build.VERSION.SDK_INT >= 35 && audio.mode == AudioManager.MODE_NORMAL)
        BridgeException("unavailable_background", "O Android só deixa falar com o app na tela ou mantido em segundo plano")
        else BridgeException("audio_busy", "O som está em uso por uma ligação ou outro app")

    private fun play(engine: OfflineVoice.Engine, item: Item) {
        val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).setOnAudioFocusChangeListener({ if (it == AudioManager.AUDIOFOCUS_LOSS) item.close() else if (it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) item.pause() else if (it == AudioManager.AUDIOFOCUS_GAIN) item.resume() }, Handler(Looper.getMainLooper())).build()
        if (audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_FAILED) throw refused()
        var track: AudioTrack? = null; var written = 0L; var started = false; val words = ArrayDeque<Word>()
        fun head(): Long = track?.let { it.playbackHeadPosition.toLong() and 0xFFFFFFFFL } ?: 0L
        fun tell() { val h = head(); while (words.isNotEmpty() && words.first().frame <= h) words.removeFirst().let { item.events.word(it.from, it.chars) } }
        try {
            for (p in OfflineVoice.pieces(item.text)) {
                if (item.cancelled) break
                engine.speak(item.text.substring(p), item.o) { pcm, n, rate, from, chars ->
                    val t = track ?: AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate)).setTransferMode(AudioTrack.MODE_STREAM).build().also { it.setVolume(item.volume); track = it; item.track = it; if (!item.paused) it.play() }
                    if (from >= 0 && chars > 0) words += Word(written, p.first + from, chars)
                    var at = 0
                    while (at < n && !item.cancelled) {
                        val k = t.write(pcm, at, minOf(n - at, 1024), AudioTrack.WRITE_NON_BLOCKING); if (k < 0) throw BridgeException("tts_error", "A saída de som falhou ($k)")
                        if (!started && k > 0) { started = true; item.events.start() }
                        at += k; written += k; tell(); if (k == 0) Thread.sleep(15)
                    }
                    !item.cancelled
                }
            }
            val t = track ?: return
            if (!item.cancelled) { if (!item.paused) t.stop(); var stuck = 0; var last = -1L; while (!item.cancelled && head() < written) { tell(); val h = head(); if (item.paused || h != last) stuck = 0 else if (++stuck > 100) break; if (!item.paused && t.playState == AudioTrack.PLAYSTATE_PAUSED) t.play(); last = h; Thread.sleep(20) }; if (!item.cancelled) { words.forEach { item.events.word(it.from, it.chars) } } }
        } finally { item.track = null; runCatching { track?.release() }; audio.abandonAudioFocusRequest(focus) }
    }

    companion object {
        private val all = ConcurrentHashMap<String, VoiceQueue>()
        fun of(c: Context, owner: String): VoiceQueue = all.getOrPut(owner) { VoiceQueue(c.applicationContext, owner) }
        /** O app fechou, perdeu a vez ou foi removido. */
        fun stop(owner: String) { all[owner]?.stopAll() }
    }
}

/** O Quil como mecanismo de voz do Android: leitores de tela e outros apps podem falar com as vozes offline (Ajustes > Acessibilidade > Conversão de texto em voz). */
class QuilTtsService : android.speech.tts.TextToSpeechService() {
    @Volatile private var stop = false
    private var engine: OfflineVoice.Engine? = null
    private fun find(lang: String?, country: String?): OfflineVoice.Voice? { val l = runCatching { Locale("", "").let { _ -> Locale.forLanguageTag(Locale(lang.orEmpty()).toLanguageTag()) } }.getOrNull(); val two = Locale.getISOLanguages().firstOrNull { it == lang || runCatching { Locale(it).isO3Language }.getOrNull() == lang } ?: l?.language ?: lang.orEmpty(); val c2 = Locale.getISOCountries().firstOrNull { it == country || runCatching { Locale("", it).isO3Country }.getOrNull() == country }; return OfflineVoice.match(this, if (c2 == null) two else "$two-$c2") }
    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int { val v = find(lang, country) ?: return android.speech.tts.TextToSpeech.LANG_NOT_SUPPORTED; return if (!country.isNullOrEmpty() && v.lang.contains('-')) android.speech.tts.TextToSpeech.LANG_COUNTRY_AVAILABLE else android.speech.tts.TextToSpeech.LANG_AVAILABLE }
    override fun onGetLanguage(): Array<String> = Locale.getDefault().let { arrayOf(runCatching { it.isO3Language }.getOrDefault("por"), runCatching { it.isO3Country }.getOrDefault("BRA"), "") }
    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int = onIsLanguageAvailable(lang, country, variant)
    override fun onGetVoices(): MutableList<android.speech.tts.Voice> = OfflineVoice.voices(this).map { android.speech.tts.Voice(it.id, Locale.forLanguageTag(it.lang), android.speech.tts.Voice.QUALITY_LOW, android.speech.tts.Voice.LATENCY_VERY_LOW, false, emptySet()) }.toMutableList()
    override fun onIsValidVoiceName(voiceName: String?): Int = if (voiceName != null && OfflineVoice.byId(this, voiceName) != null) android.speech.tts.TextToSpeech.SUCCESS else android.speech.tts.TextToSpeech.ERROR
    override fun onLoadVoice(voiceName: String?): Int = onIsValidVoiceName(voiceName)
    override fun onGetDefaultVoiceNameFor(lang: String?, country: String?, variant: String?): String? = find(lang, country)?.id
    override fun onStop() { stop = true }
    override fun onDestroy() { engine?.close(); engine = null; super.onDestroy() }

    override fun onSynthesizeText(request: android.speech.tts.SynthesisRequest?, callback: android.speech.tts.SynthesisCallback?) {
        val r = request ?: return; val cb = callback ?: return; stop = false
        val text = r.charSequenceText?.toString().orEmpty(); val voice = r.voiceName?.let { OfflineVoice.byId(this, it) } ?: find(r.language, r.country) ?: run { cb.error(android.speech.tts.TextToSpeech.ERROR_INVALID_REQUEST); cb.done(); return }
        try {
            val e = engine ?: OfflineVoice.Engine(this, OfflineVoice.forReader).also { engine = it }; var begun = false
            for (p in OfflineVoice.pieces(text)) { if (stop) break
                e.speak(text.substring(p), OfflineVoice.Options(voice, rate = r.speechRate / 100.0, pitch = r.pitch / 100.0)) { pcm, n, hz, from, chars ->
                    if (!begun) { begun = true; cb.start(hz, AudioFormat.ENCODING_PCM_16BIT, 1) }
                    if (from >= 0 && android.os.Build.VERSION.SDK_INT >= 26) cb.rangeStart(0, p.first + from, p.first + from + chars)
                    val b = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN); b.asShortBuffer().put(pcm, 0, n); val a = b.array(); var at = 0; while (at < a.size && !stop) { val k = minOf(cb.maxBufferSize and 1.inv(), a.size - at); if (cb.audioAvailable(a, at, k) != android.speech.tts.TextToSpeech.SUCCESS) stop = true; at += k }
                    !stop
                }
            }
            if (!begun) cb.start(22050, AudioFormat.ENCODING_PCM_16BIT, 1)
            cb.done()
        } catch (x: BridgeException) {
            engine?.close(); engine = null
            // o Android só avisa quem pediu a fala se ela tiver começado: sem isto o leitor de tela esperaria para sempre
            if (!cb.hasStarted()) cb.start(22050, AudioFormat.ENCODING_PCM_16BIT, 1)
            cb.error(android.speech.tts.TextToSpeech.ERROR_SERVICE); cb.done()
        }
    }
}
