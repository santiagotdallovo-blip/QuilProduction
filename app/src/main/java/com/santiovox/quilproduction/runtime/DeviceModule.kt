package com.santiovox.quilproduction.runtime

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Sensores do aparelho em fluxo: o app recebe lotes `sensor.data` (no máximo ~30 mensagens por segundo, qualquer que seja a taxa). */
private class SensorStream(
    private val sm: SensorManager,
    private val listener: SensorEventListener,
    private val handler: Handler,
    private val flusher: Runnable,
) : Closeable {
    override fun close() {
        runCatching { sm.unregisterListener(listener) }
        handler.removeCallbacks(flusher)
    }
}

private class TtsStream(val tts: TextToSpeech) : Closeable {
    override fun close() {
        runCatching { tts.stop() }
        runCatching { tts.shutdown() }
    }
}

object SensorsModule {
    private const val FLUSH_MS = 33L
    private const val MAX_BATCH = 400

    private val TYPES = linkedMapOf(
        "accelerometer" to Sensor.TYPE_ACCELEROMETER,
        "gyroscope" to Sensor.TYPE_GYROSCOPE,
        "magnetometer" to Sensor.TYPE_MAGNETIC_FIELD,
        "gravity" to Sensor.TYPE_GRAVITY,
        "linear_acceleration" to Sensor.TYPE_LINEAR_ACCELERATION,
        "rotation_vector" to Sensor.TYPE_ROTATION_VECTOR,
        "game_rotation_vector" to Sensor.TYPE_GAME_ROTATION_VECTOR,
        "geomagnetic_rotation_vector" to Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR,
        "light" to Sensor.TYPE_LIGHT,
        "proximity" to Sensor.TYPE_PROXIMITY,
        "pressure" to Sensor.TYPE_PRESSURE,
        "humidity" to Sensor.TYPE_RELATIVE_HUMIDITY,
        "temperature" to Sensor.TYPE_AMBIENT_TEMPERATURE,
        "step_counter" to Sensor.TYPE_STEP_COUNTER,
        "step_detector" to Sensor.TYPE_STEP_DETECTOR,
        "heart_rate" to Sensor.TYPE_HEART_RATE,
    )

    /** Qual permissão do Quil cada sensor exige. */
    internal fun permissionFor(name: String): QuilPermission = when (name) {
        "heart_rate" -> QuilPermission.SENSORS_BODY
        "step_counter", "step_detector" -> QuilPermission.SENSORS_ACTIVITY
        else -> QuilPermission.SENSORS
    }

    internal fun knownTypes(): Set<String> = TYPES.keys

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["sensors.list"] = BridgeMethod { ctx, _ ->
            val sm = ctx.services.context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val arr = JSONArray()
            for ((name, type) in TYPES) {
                val s = sm.getDefaultSensor(type) ?: continue
                arr.put(
                    JSONObject().put("type", name).put("name", s.name).put("vendor", s.vendor).put("maxRange", s.maximumRange.toDouble())
                        .put("resolution", s.resolution.toDouble()).put("minDelayUs", s.minDelay).put("permission", permissionFor(name).id),
                )
            }
            JSONObject().put("sensors", arr)
        }

        m["sensors.start"] = BridgeMethod { ctx, p ->
            val name = p.optString("type", "")
            val type = TYPES[name] ?: throw BridgeException("bad_type", "Sensor desconhecido. Use: ${TYPES.keys.joinToString(", ")}")
            val perm = permissionFor(name)
            if (!ctx.gate.check(perm)) throw BridgeException("permission_denied", "Permissão '${perm.id}' negada", perm.id)
            if (perm.androidPermissions.isNotEmpty() && !ctx.services.host.requestPermissions(perm.androidPermissions, perm.requireAll)) {
                ctx.services.host.notifyBlocked("O Android negou a permissão. Libere em Configurações para usar este sensor.", offerSettings = true)
                throw BridgeException("android_permission_denied", "Permissão negada no Android")
            }
            val sm = ctx.services.context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
            val sensor = sm.getDefaultSensor(type) ?: throw BridgeException("sensor_unavailable", "Este aparelho não tem o sensor '$name'")
            val hz = p.optDouble("hz", 50.0).takeIf { !it.isNaN() }?.coerceIn(0.2, 400.0) ?: 50.0
            val periodUs = (1_000_000.0 / hz).toInt()

            val sid = ctx.streams.newId("sen")
            val hub = ctx.streams
            val handler = Handler(Looper.getMainLooper())
            val buffer = ArrayList<DoubleArray>()
            var accuracy = 0
            val flusher = object : Runnable {
                override fun run() {
                    if (buffer.isEmpty()) return
                    val arr = JSONArray()
                    buffer.forEach { row -> arr.put(JSONArray().also { j -> row.forEach { v -> j.put(v) } }) }
                    buffer.clear()
                    hub.emit(sid, "sensor.data", JSONObject().put("type", name).put("a", arr).put("accuracy", accuracy))
                }
            }
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    val n = minOf(e.values.size, 6)
                    val row = DoubleArray(n + 1)
                    row[0] = e.timestamp / 1_000_000.0 // ms desde o boot (mesma base de performance.now do Android, não a do JS)
                    for (i in 0 until n) row[i + 1] = e.values[i].toDouble()
                    accuracy = e.accuracy
                    val first = buffer.isEmpty()
                    buffer.add(row)
                    if (buffer.size >= MAX_BATCH) { handler.removeCallbacks(flusher); flusher.run() }
                    else if (first) handler.postDelayed(flusher, FLUSH_MS)
                }

                override fun onAccuracyChanged(s: Sensor, a: Int) {
                    accuracy = a
                }
            }
            val ok = try {
                sm.registerListener(listener, sensor, periodUs, handler)
            } catch (e: SecurityException) {
                throw BridgeException("rate_not_allowed", "O Android recusou esta taxa de amostragem")
            }
            if (!ok) throw BridgeException("sensor_unavailable", "Não foi possível ligar o sensor")
            try {
                ctx.streams.register(sid, SensorStream(sm, listener, handler, flusher), perm)
            } catch (e: IllegalStateException) {
                sm.unregisterListener(listener)
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            JSONObject().put("sid", sid).put("hz", hz).put("sensor", sensor.name)
        }
    }
}

/** Informações do aparelho e controles de tela, área de transferência, vibração, voz e compartilhamento. */
object DeviceModule {
    private val openLimiters = ConcurrentHashMap<String, RateLimiter>()
    private val OPENABLE = setOf("http", "https", "mailto", "tel", "sms", "geo")

    @Suppress("DEPRECATION")
    private fun vibrator(c: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= 31) (c.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        else c.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["device.info"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val dm = c.resources.displayMetrics
            val o = JSONObject()
                .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("androidSdk", Build.VERSION.SDK_INT)
                .put("androidRelease", Build.VERSION.RELEASE)
                .put("locale", Locale.getDefault().toLanguageTag()).put("timezone", java.util.TimeZone.getDefault().id)
                .put("screen", JSONObject().put("widthPx", dm.widthPixels).put("heightPx", dm.heightPixels).put("density", dm.density.toDouble()))
                .put("cpuCores", Runtime.getRuntime().availableProcessors())
                .put("memoryMb", Runtime.getRuntime().maxMemory() / (1024 * 1024))
            runCatching {
                val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                if (b != null) {
                    val level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    o.put(
                        "battery",
                        JSONObject().put("level", if (level >= 0 && scale > 0) level * 100.0 / scale else -1.0)
                            .put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL),
                    )
                }
            }
            runCatching {
                val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
                val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                val type = when {
                    caps == null -> "none"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                    else -> "other"
                }
                o.put("network", JSONObject().put("type", type).put("metered", !(caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) ?: true)))
            }
            o
        }

        // ---------------------------------------------------------------- tela
        m["screen.keepOn"] = BridgeMethod { ctx, p ->
            ctx.services.host.setKeepScreenOn(p.optBoolean("on", true))
            JSONObject()
        }
        m["screen.orientation"] = BridgeMethod { ctx, p ->
            val mode = p.optString("mode", "auto")
            if (mode !in setOf("auto", "portrait", "landscape", "portrait-reverse", "landscape-reverse", "sensor")) throw BridgeException("bad_mode", "Modo de orientação inválido")
            JSONObject().put("ok", ctx.services.host.setOrientation(mode))
        }
        m["screen.immersive"] = BridgeMethod { ctx, p ->
            ctx.services.host.setImmersive(p.optBoolean("on", true))
            // o pedido do app é só um dos votos: o usuário (Detalhes ou o botão "Sair da tela cheia") vence. A resposta diz o que vale.
            ctx.services.host.windowInfo() ?: JSONObject()
        }

        // ---------------------------------------------------------------- área de transferência
        m["clipboard.read"] = BridgeMethod(QuilPermission.CLIPBOARD) { ctx, _ ->
            val cm = ctx.services.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx.services.context)?.toString().orEmpty()
            JSONObject().put("text", text.take(1_000_000))
        }
        m["clipboard.write"] = BridgeMethod(QuilPermission.CLIPBOARD) { ctx, p ->
            val cm = ctx.services.context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Quil", p.optString("text", "").take(1_000_000)))
            JSONObject()
        }

        // ---------------------------------------------------------------- vibração, compartilhar, abrir link
        m["device.vibrate"] = BridgeMethod { ctx, p ->
            val pattern: LongArray = p.optJSONArray("pattern")?.let { a ->
                LongArray(minOf(a.length(), 20)) { a.optLong(it, 0L).coerceIn(0L, 2000L) }
            } ?: longArrayOf(0L, p.optLong("ms", 50L).coerceIn(1L, 2000L))
            if (pattern.sum() > 5000L) throw BridgeException("too_long", "Vibração de no máximo 5 segundos")
            if (pattern.all { it == 0L }) throw BridgeException("bad_args", "A vibração precisa de ao menos uma duração maior que zero")
            val vib = vibrator(ctx.services.context)
            if (vib == null || !vib.hasVibrator()) {
                JSONObject().put("vibrated", false)
            } else {
                vib.vibrate(VibrationEffect.createWaveform(pattern, -1))
                JSONObject().put("vibrated", true)
            }
        }
        m["device.cancelVibration"] = BridgeMethod { ctx, _ ->
            vibrator(ctx.services.context)?.cancel()
            JSONObject()
        }
        m["share.text"] = BridgeMethod { ctx, p ->
            val text = p.optString("text", "").take(100_000).takeIf { it.isNotEmpty() }
            val url = p.optString("url", "").take(4000).takeIf { it.isNotEmpty() }
            if (text == null && url == null) throw BridgeException("bad_args", "Informe text e/ou url")
            JSONObject().put("shown", ctx.services.host.shareText(text, url))
        }
        m["system.openUrl"] = BridgeMethod { ctx, p ->
            val uri = Uri.parse(p.optString("url", ""))
            val scheme = uri.scheme?.lowercase()
            if (scheme == null || scheme !in OPENABLE) throw BridgeException("bad_url", "Só http, https, mailto, tel, sms e geo")
            if (!openLimiters.getOrPut(ctx.app.id) { RateLimiter(5, 60_000) }.tryAcquire()) throw BridgeException("rate_limited", "Muitos links abertos")
            ctx.services.host.openExternal(uri)
            JSONObject()
        }

        // ---------------------------------------------------------------- voz (TTS)
        m["tts.speak"] = BridgeMethod { ctx, p ->
            val text = p.optString("text", "").take(4000)
            if (text.isBlank()) throw BridgeException("bad_args", "Texto vazio")
            val engine = p.optString("engine", "").takeIf { !p.isNull("engine") }.orEmpty(); if (engine !in setOf("", "auto", "system", "quil")) throw BridgeException("bad_args", "engine: 'auto', 'system' ou 'quil'")
            if (engine == "quil" || p.optString("voice", "").startsWith(OfflineVoice.PREFIX)) return@BridgeMethod VoiceModule.speak(ctx, p)
            // sem mecanismo de voz no aparelho, ou sem este idioma nele, falam as vozes offline do Quil; quem pediu 'system' recebe o erro
            fun offline(e: BridgeException) = if (engine != "system" && p.optString("voice", "").isEmpty() && VoiceModule.find(ctx.services.context, p) != null) VoiceModule.speak(ctx, p) else throw e
            val sid = ctx.streams.newId("tts")
            val hub = ctx.streams
            val ready = CompletableDeferred<Int>()
            val tts = TextToSpeech(ctx.services.context) { status -> ready.complete(status) }
            // Sem mecanismo de voz instalado o callback de inicialização pode nunca vir: não deixa a chamada pendurada.
            val status = kotlinx.coroutines.withTimeoutOrNull(8_000) { ready.await() } ?: TextToSpeech.ERROR
            if (status != TextToSpeech.SUCCESS) {
                tts.shutdown()
                return@BridgeMethod offline(BridgeException("tts_unavailable", "O Android não tem um mecanismo de voz disponível"))
            }
            p.optString("lang", "").takeIf { it.isNotEmpty() }?.let { tag ->
                val r = tts.setLanguage(Locale.forLanguageTag(tag))
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts.shutdown()
                    return@BridgeMethod offline(BridgeException("tts_language", "Idioma de voz indisponível: $tag"))
                }
            }
            // Voz específica (nome devolvido por tts.voices); tem prioridade sobre o idioma.
            p.optString("voice", "").takeIf { it.isNotEmpty() }?.let { wanted ->
                val voice = runCatching { tts.voices?.firstOrNull { it.name == wanted } }.getOrNull()
                if (voice == null || tts.setVoice(voice) != TextToSpeech.SUCCESS) {
                    tts.shutdown()
                    throw BridgeException("tts_voice", "Voz indisponível: ${wanted.take(60)}")
                }
            }
            tts.setSpeechRate(p.optDouble("rate", 1.0).toFloat().coerceIn(0.25f, 4f))
            tts.setPitch(p.optDouble("pitch", 1.0).toFloat().coerceIn(0.25f, 4f))
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) { hub.emit(sid, "tts.start") }
                override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) { hub.emit(sid, "tts.word", JSONObject().put("start", start).put("end", end)) }
                override fun onDone(utteranceId: String?) { hub.emit(sid, "tts.done"); hub.close(sid) }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) { hub.emit(sid, "tts.error"); hub.close(sid) }
            })
            try {
                ctx.streams.register(sid, TtsStream(tts))
            } catch (e: IllegalStateException) {
                tts.shutdown()
                throw BridgeException("limit_reached", e.message ?: "limite")
            }
            val volume = Bundle().apply { if (p.has("volume")) putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, p.optDouble("volume", 1.0).toFloat().coerceIn(0f, 1f)) }
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, volume, sid) != TextToSpeech.SUCCESS) {
                ctx.streams.close(sid)
                throw BridgeException("tts_error", "Não foi possível falar")
            }
            JSONObject().put("sid", sid).put("engine", "system")
        }
    }
}
