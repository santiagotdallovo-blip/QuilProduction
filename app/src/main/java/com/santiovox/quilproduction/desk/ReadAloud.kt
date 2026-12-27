package com.santiovox.quilproduction.desk

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.OfflineVoice
import com.santiovox.quilproduction.runtime.VoiceQueue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

/**
 * A leitura em voz alta do Quil (V5 AD-23): um documento por vez, com as vozes que vêm no aplicativo, sem internet. Continua com a tela apagada, obedece
 * aos botões do fone e lembra onde cada texto parou.
 */
object ReadAloud {
    /** [at] é o trecho que está sendo lido; [word], a palavra (posições no texto inteiro). */
    data class State(val title: String, val text: String, val note: String?, val parts: List<IntRange>, val at: Int, val word: IntRange? = null, val playing: Boolean = false, val error: String? = null, val lang: String? = null)
    data class Loading(val name: String, val page: Int = 0, val pages: Int = 0)

    private const val PREFS = "quil-leitura"; private const val OWNER = "quil:leitura"
    private val now = MutableStateFlow<State?>(null); private val busy = MutableStateFlow<Loading?>(null); private val failed = MutableStateFlow<String?>(null)
    val state: StateFlow<State?> = now
    val loading: StateFlow<Loading?> = busy
    val problem: StateFlow<String?> = failed
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO); private var job: Job? = null; private var session: MediaSession? = null
    @Volatile private var turn = 0

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun rate(c: Context) = prefs(c).getFloat("ritmo", 1f)
    fun pitch(c: Context) = prefs(c).getFloat("tom", 1f)
    /** A pessoa escolheu uma voz? Sem escolha, a voz acompanha o idioma de cada texto. */
    fun chosen(c: Context): Boolean = prefs(c).getString("voz", null)?.let { OfflineVoice.byId(c, it) } != null
    /** A voz escolhida; sem escolha, a do idioma do texto e, na dúvida, a do aparelho. */
    fun voice(c: Context): OfflineVoice.Voice = prefs(c).getString("voz", null)?.let { OfflineVoice.byId(c, it) } ?: now.value?.lang?.let { OfflineVoice.match(c, it) } ?: OfflineVoice.match(c, Locale.getDefault().toLanguageTag()) ?: OfflineVoice.voices(c).first()
    fun setRate(c: Context, v: Float) { prefs(c).edit().putFloat("ritmo", v.coerceIn(0.5f, 3f)).apply(); again(c) }
    fun setPitch(c: Context, v: Float) { prefs(c).edit().putFloat("tom", v.coerceIn(0.5f, 1.9f)).apply(); again(c) }
    fun setVoice(c: Context, id: String?) { prefs(c).edit().apply { if (id == null) remove("voz") else putString("voz", id) }.apply(); again(c) }
    private fun options(c: Context) = OfflineVoice.Options(voice(c), rate = rate(c).toDouble(), pitch = pitch(c).toDouble())

    /** Abre um documento (sem começar a falar). */
    fun load(c: Context, f: File, name: String = f.name, delete: Boolean = false) {
        val app = c.applicationContext; close(app); job?.cancel(); failed.value = null; busy.value = Loading(name)
        job = scope.launch {
            val me = coroutineContext[Job]!!
            try { val r = DocText.read(app, f, name, { p, n -> if (me.isActive) busy.value = Loading(name, p, n) }) { me.isActive }; if (me.isActive) open(app, r.title, r.text, r.note) }
            catch (e: BridgeException) { if (e.code != "cancelled") failed.value = e.message } catch (e: java.util.concurrent.CancellationException) { throw e } catch (e: Exception) { failed.value = "Não foi possível ler «$name»: ${e.message ?: e.javaClass.simpleName}" } catch (_: OutOfMemoryError) { failed.value = "«$name» é grande demais para a memória livre agora." }
            finally { if (me.isActive) busy.value = null; if (delete) f.delete() }
        }
    }
    fun cancelLoading() { job?.cancel(); busy.value = null }
    fun forgetProblem() { failed.value = null }

    @Synchronized fun open(c: Context, title: String, text: String, note: String? = null) {
        close(c); failed.value = null; val parts = split(text); if (parts.isEmpty()) { failed.value = "Não há texto para ler."; return }
        now.value = State(title, text, note, parts, prefs(c).getInt(key(text), 0).coerceIn(0, parts.lastIndex), lang = Tongue.guess(text))
    }

    private fun key(text: String) = "pos:" + text.length + ":" + text.hashCode()

    /** Parágrafos; um parágrafo enorme vira vários, cortados no fim de uma frase. */
    internal fun split(text: String): List<IntRange> {
        val out = ArrayList<IntRange>(); val by = if (text.contains("\n\n")) "\n\n" else "\n"; var at = 0
        while (at < text.length) {
            val end = text.indexOf(by, at).let { if (it < 0) text.length else it }
            var a = at; var b = end; while (a < b && text[a].isWhitespace()) a++; while (b > a && text[b - 1].isWhitespace()) b--
            if (b > a && (a until b).any { text[it].isLetterOrDigit() }) { if (b - a <= 1500) out += a until b else OfflineVoice.pieces(text.substring(a, b)).forEach { out += a + it.first..a + it.last } }
            at = end + by.length
        }
        return out
    }

    @Synchronized fun toggle(c: Context) { val s = now.value ?: return; if (s.playing) pause(c) else play(c) }
    /** Continua da palavra em que parou. */
    // A tela, o fone e a voz mexem aqui ao mesmo tempo, cada um na sua thread: sem a trava, uma palavra dita no instante da pausa apagava a pausa.
    @Synchronized fun play(c: Context) { val s = now.value ?: return; speak(c, s.at, s.word?.first) }
    @Synchronized fun jump(c: Context, part: Int, talk: Boolean = now.value?.playing == true) { val s = now.value ?: return; val i = part.coerceIn(0, s.parts.lastIndex); if (talk) speak(c, i, null) else { stop(c); now.value = now.value?.copy(at = i, word = null); keep(c) } }
    @Synchronized fun pause(c: Context) { stop(c); now.value = now.value?.copy(playing = false); keep(c); hold(c, false) }
    @Synchronized private fun again(c: Context) { val s = now.value ?: return; if (s.playing) speak(c, s.at, s.word?.first) }

    @Synchronized fun close(c: Context) { if (now.value != null) { stop(c); keep(c) }; now.value = null; hold(c, false); session?.release(); session = null }

    private fun stop(c: Context) { turn++; VoiceQueue.of(c, OWNER).stopAll() }
    private fun keep(c: Context) { val s = now.value ?: return; prefs(c).edit().apply { if (s.at == 0) remove(key(s.text)) else putInt(key(s.text), s.at) }.apply() }

    @Synchronized private fun speak(c: Context, part: Int, from: Int?) {
        stop(c); val s = now.value ?: return; val mine = turn; val o = options(c); val q = VoiceQueue.of(c, OWNER)
        now.value = s.copy(at = part, word = null, playing = true, error = null); hold(c, true)
        fun enqueue(i: Int, start: Int?) {
            if (i > s.parts.lastIndex || mine != turn) return
            val r = s.parts[i]; val a = start?.takeIf { it in r } ?: r.first
            q.say(s.text.substring(a, r.last + 1), o, 1f, add = true, events = object : VoiceQueue.Events {
                override fun start() = synchronized(ReadAloud) { if (mine == turn) { now.value = now.value?.copy(at = i, word = null); keep(c) } }
                override fun word(from: Int, chars: Int) = synchronized(ReadAloud) { if (mine == turn) now.value = now.value?.copy(at = i, word = a + from until a + from + chars) }
                override fun done() = synchronized(ReadAloud) { if (mine == turn) { if (i == s.parts.lastIndex) { turn++; now.value = now.value?.copy(at = 0, word = null, playing = false); keep(c); hold(c, false) } else enqueue(i + 2, null) } }
                override fun stopped() = synchronized(ReadAloud) { if (mine == turn) { turn++; q.stopAll(); now.value = now.value?.copy(playing = false); keep(c); hold(c, false) } } // o Android deu o som a outro
                override fun error(e: BridgeException) = synchronized(ReadAloud) { if (mine == turn) { turn++; q.stopAll(); now.value = now.value?.copy(playing = false, error = e.message); hold(c, false) } }
            })
        }
        try { enqueue(part, from); enqueue(part + 1, null) } catch (e: BridgeException) { now.value = now.value?.copy(playing = false, error = e.message); hold(c, false) }
    }

    /** Mantém a fala com a tela apagada e responde ao fone e à tela de bloqueio. */
    private fun hold(c: Context, on: Boolean) {
        val app = c.applicationContext; val s = now.value
        if (on) app.container.keeper.acquire(OWNER, "Lendo ${s?.title.orEmpty()}") else app.container.keeper.release(OWNER)
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (now.value == null) return@post
            val m = session ?: MediaSession(app, "quil-leitura").also { new ->
                new.setCallback(object : MediaSession.Callback() { override fun onPlay() = play(app); override fun onPause() = pause(app); override fun onStop() = pause(app); override fun onSkipToNext() = jump(app, (now.value?.at ?: 0) + 1); override fun onSkipToPrevious() = jump(app, (now.value?.at ?: 0) - 1) }); session = new
            }
            m.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, s?.title).putString(MediaMetadata.METADATA_KEY_ARTIST, "Leitura do Quil").build())
            m.setPlaybackState(PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_STOP).setState(if (on) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, rate(app)).build())
            m.isActive = true
        }
    }

    /** Grava o texto inteiro num arquivo de áudio, na pasta do Quil. */
    fun save(c: Context): Boolean {
        val s = now.value ?: return false; val app = c.applicationContext; val o = options(app); val name = s.title.map { if (FileDesk.checkName(it.toString()) == null || it == ' ') it else '_' }.joinToString("").take(120).trim().ifEmpty { "leitura" }
        return FileDesk.start(app, "Gravando «${s.title}» em áudio") { _, go -> val out = FileDesk.free(FileDesk.own(app), "$name.wav"); val ms = OfflineVoice.toWav(app, s.text, o, out, go); "«${out.name}» gravado, com ${ms / 60000} min ${ms / 1000 % 60} s." to out }
    }
}
