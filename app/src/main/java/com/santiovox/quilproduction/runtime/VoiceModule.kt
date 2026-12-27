package com.santiovox.quilproduction.runtime

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.util.Locale

/** A fala offline do Quil na ponte: `Quil.tts.speak(..., {engine: 'quil'})`, `toFile` e `phonemes`. Nada aqui usa a rede. */
object VoiceModule {
    private const val MAX_TEXT = 1_000_000

    fun find(c: Context, p: JSONObject): OfflineVoice.Voice? {
        p.optString("voice", "").takeIf { it.isNotEmpty() && !p.isNull("voice") }?.let { return OfflineVoice.byId(c, it) }
        val tag = p.optString("lang", "").takeIf { it.isNotEmpty() && !p.isNull("lang") }
        return if (tag != null) OfflineVoice.match(c, tag) else OfflineVoice.match(c, Locale.getDefault().toLanguageTag()) ?: OfflineVoice.match(c, "pt-BR")
    }

    private fun options(c: Context, p: JSONObject): OfflineVoice.Options {
        val voice = find(c, p) ?: throw BridgeException(if (p.optString("voice", "").isNotEmpty()) "tts_voice" else "tts_language", "O Quil não tem voz offline para «${p.optString("voice", "").ifEmpty { p.optString("lang") }.take(60)}»")
        val variant = p.optString("variant", "").takeIf { !p.isNull("variant") }.orEmpty().lowercase(Locale.ROOT)
        if (variant.isNotEmpty() && variant !in OfflineVoice.variants(c)) throw BridgeException("tts_voice", "Timbre desconhecido: ${variant.take(40)}")
        return OfflineVoice.Options(voice, variant, p.optDouble("rate", 1.0), p.optDouble("pitch", 1.0), p.optDouble("range", 1.0), p.optInt("gap", 0), p.optBoolean("ssml", false))
    }

    private fun text(p: JSONObject): String { val t = p.optString("text", ""); if (t.isBlank()) throw BridgeException("bad_args", "Texto vazio"); if (t.length > MAX_TEXT) throw BridgeException("too_large", "Texto com mais de $MAX_TEXT caracteres"); return t }

    fun speak(ctx: BridgeContext, p: JSONObject): JSONObject {
        val c = ctx.services.context; val o = options(c, p); val sid = ctx.streams.newId("tts"); val hub = ctx.streams
        var item: VoiceQueue.Item? = null
        ctx.streams.registerOrClose(sid, Closeable { item?.close() })
        item = VoiceQueue.of(c, ctx.app.id).say(text(p), o, p.optDouble("volume", 1.0).toFloat(), p.optString("queue") == "add", object : VoiceQueue.Events {
            override fun start() { hub.emit(sid, "tts.start") }
            override fun word(from: Int, chars: Int) { hub.emit(sid, "tts.word", JSONObject().put("start", from).put("end", from + chars)) }
            override fun done() { hub.emit(sid, "tts.done"); hub.close(sid) }
            override fun stopped() { hub.emit(sid, "tts.stopped"); hub.close(sid) }
            override fun error(e: BridgeException) { hub.emit(sid, "tts.error", JSONObject().put("code", e.code).put("message", e.message)); hub.close(sid) }
        })
        items[sid] = item
        items.entries.removeAll { it.value.over }
        return JSONObject().put("sid", sid).put("engine", "quil").put("voice", o.voice.id).put("lang", o.voice.lang)
    }

    private val items = java.util.concurrent.ConcurrentHashMap<String, VoiceQueue.Item>()

    fun register(m: MutableMap<String, BridgeMethod>) {
        // pausa, continua ou muda o volume de uma fala deste app (o sid é imprevisível e só o dono o conhece)
        m["tts.control"] = BridgeMethod { ctx, p ->
            val sid = p.optString("sid"); val i = items[sid]?.takeIf { !it.over && ctx.streams.has(sid) } ?: throw BridgeException("not_found", "Esta fala já terminou, ou é do mecanismo de voz do Android, que não permite pausar")
            when (p.optString("action")) { "pause" -> i.pause(); "resume" -> i.resume(); "volume" -> i.volume(p.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)); else -> throw BridgeException("bad_args", "action: pause, resume ou volume") }
            JSONObject()
        }
        m["tts.toFile"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context; val o = options(c, p); val t = text(p); val out = FsModule.resolve(ctx, p)
            withContext(Dispatchers.IO) { val ms = OfflineVoice.toWav(c, t, o, out) { isActive }; JSONObject().put("path", p.optString("path")).put("size", out.length()).put("durationMs", ms).put("voice", o.voice.id) }
        }
        m["tts.phonemes"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context; val o = options(c, p); val t = text(p); if (t.length > 4000) throw BridgeException("too_large", "Até 4000 caracteres")
            withContext(Dispatchers.IO) { OfflineVoice.Engine(c).use { JSONObject().put("ipa", it.phonemes(t, o.voice)).put("voice", o.voice.id) } }
        }
    }
}
