package com.santiovox.quilproduction.runtime

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.Locale

private class RecognizerStream(private val recognizer: SpeechRecognizer) : Closeable {
    override fun close() {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { recognizer.cancel() }
            runCatching { recognizer.destroy() }
        }
    }
}

/** `Quil.speech`: reconhecimento de fala do aparelho (o serviço instalado decide se funciona offline). */
object SpeechModule {
    private fun errorName(code: Int) = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "audio"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permission"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network"
        SpeechRecognizer.ERROR_NO_MATCH -> "no_match"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "busy"
        SpeechRecognizer.ERROR_SERVER -> "server"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "silence"
        12 -> "language_not_supported"
        13 -> "language_unavailable"
        else -> "error_$code"
    }

    private fun texts(b: Bundle?): JSONArray {
        val list = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
        return JSONArray(list)
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["speech.available"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("available", SpeechRecognizer.isRecognitionAvailable(c))
                .put("onDevice", Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(c))
        }

        m["speech.start"] = BridgeMethod(QuilPermission.MICROPHONE) { ctx, p ->
            val host = ctx.services.host
            if (!host.requestPermissions(QuilPermission.MICROPHONE.androidPermissions, true)) {
                host.notifyBlocked("O Android negou o microfone. Libere em Configurações.", offerSettings = true)
                throw BridgeException("android_permission_denied", "Permissão de microfone negada no Android")
            }
            val c = ctx.services.context
            val offline = p.optBoolean("offline", false)
            val onDevice = offline && Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(c)
            if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(c)) {
                throw BridgeException("unavailable", "Nenhum serviço de reconhecimento de fala instalado")
            }
            if (ctx.streams.countPrefix("stt") >= 1) throw BridgeException("busy", "Já há um reconhecimento em andamento")
            val sid = ctx.streams.newId("stt")
            val hub = ctx.streams
            withContext(Dispatchers.Main.immediate) {
                val recognizer = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(c) else SpeechRecognizer.createSpeechRecognizer(c)
                recognizer.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = hub.emit(sid, "speech.ready")
                    override fun onBeginningOfSpeech() = hub.emit(sid, "speech.begin")
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = hub.emit(sid, "speech.end")
                    override fun onError(error: Int) {
                        hub.emit(sid, "speech.error", JSONObject().put("code", errorName(error)))
                        hub.close(sid)
                    }
                    override fun onResults(results: Bundle?) {
                        val conf = JSONArray()
                        results?.getFloatArray(SpeechRecognizer.CONFIDENCE_SCORES)?.forEach { conf.put(it.toDouble()) }
                        hub.emit(sid, "speech.result", JSONObject().put("texts", texts(results)).put("confidence", conf))
                        hub.close(sid)
                    }
                    override fun onPartialResults(partialResults: Bundle?) = hub.emit(sid, "speech.partial", JSONObject().put("texts", texts(partialResults)))
                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })
                hub.registerOrClose(sid, RecognizerStream(recognizer), QuilPermission.MICROPHONE)
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, p.optBoolean("partial", true))
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, offline)
                    .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, p.optInt("maxResults", 3).coerceIn(1, 10))
                p.optString("lang", "").takeIf { it.isNotEmpty() }?.let { intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
                recognizer.startListening(intent)
            }
            ctx.audit("speech", "start")
            JSONObject().put("sid", sid).put("onDevice", onDevice)
        }

        m["tts.voices"] = BridgeMethod { ctx, _ ->
            val ready = CompletableDeferred<Int>()
            val tts = TextToSpeech(ctx.services.context) { ready.complete(it) }
            try {
                val status = withTimeoutOrNull(8_000) { ready.await() } ?: TextToSpeech.ERROR
                val voices = if (status != TextToSpeech.SUCCESS) emptyList() else runCatching { tts.voices }.getOrNull().orEmpty().filterNot { it.name.startsWith(OfflineVoice.PREFIX) }.sortedBy { it.name }.take(500)
                val own = OfflineVoice.voices(ctx.services.context)
                JSONObject().put("engine", if (status == TextToSpeech.SUCCESS) tts.defaultEngine ?: "" else "").put("variants", JSONArray(OfflineVoice.variants(ctx.services.context))).put("default", Locale.getDefault().toLanguageTag())
                    .put("voices", JSONArray(voices.map { JSONObject().put("name", it.name).put("lang", it.locale.toLanguageTag()).put("quality", it.quality).put("offline", !it.isNetworkConnectionRequired).put("engine", "system") } +
                        own.map { JSONObject().put("name", it.id).put("label", it.name).put("lang", java.util.Locale.forLanguageTag(it.lang).toLanguageTag()).put("langs", JSONArray(it.tags)).put("offline", true).put("engine", "quil") }))
            } finally {
                tts.shutdown()
            }
        }
    }
}
