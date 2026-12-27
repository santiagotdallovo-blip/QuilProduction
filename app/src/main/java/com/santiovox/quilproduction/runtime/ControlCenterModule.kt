package com.santiovox.quilproduction.runtime

import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.permissions.SpecialAccesses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * Central de controle e acessos especiais (4.5.0):
 *  - `Quil.controlCenter`: volume, lanterna, brilho, Não Perturbe, mídia de outros apps e painéis do Android
 *    (permissão `controlcenter`; brilho, Não Perturbe e mídia também exigem um acesso especial dado ao Quil);
 *  - `Quil.notificationListener`: notificações de outros apps (permissão `notifications.read` + acesso a notificações);
 *  - `Quil.launcher.usage`: tempo de uso dos apps (permissão `apps.usage` + acesso ao uso);
 *  - `Quil.access`: estado dos acessos especiais do Quil e a tela do Android para ligá-los.
 *
 * O Android não deixa um app comum substituir a central de controle nem a cortina do sistema: isto é o que dá para
 * fazer DENTRO de um app (por exemplo, a tela inicial de um launcher do Quil).
 */
object ControlCenterModule {
    private val STREAMS = mapOf(
        "music" to AudioManager.STREAM_MUSIC, "ring" to AudioManager.STREAM_RING, "alarm" to AudioManager.STREAM_ALARM,
        "notification" to AudioManager.STREAM_NOTIFICATION, "call" to AudioManager.STREAM_VOICE_CALL, "system" to AudioManager.STREAM_SYSTEM,
    )
    private val DND_MODES = mapOf(
        "all" to NotificationManager.INTERRUPTION_FILTER_ALL, "priority" to NotificationManager.INTERRUPTION_FILTER_PRIORITY,
        "alarms" to NotificationManager.INTERRUPTION_FILTER_ALARMS, "none" to NotificationManager.INTERRUPTION_FILTER_NONE,
    )
    private val lastOpen = ConcurrentHashMap<String, Long>()

    @Volatile
    internal var torchOn: Boolean? = null
        private set
    private var torchWatching = false

    private val lastAutoOpen = ConcurrentHashMap<String, Long>()

    /**
     * Precisa do acesso especial: sem ele, falha com o código de sempre e abre a tela do Android — no máximo uma vez por
     * minuto por app e acesso (4.5.1): um app que consulta sem parar não pode prender o usuário nas Configurações.
     */
    internal fun needSpecial(ctx: BridgeContext, kind: SpecialAccess) {
        val c = ctx.services.context
        if (SpecialAccesses.granted(c, kind)) return
        val now = SystemClock.elapsedRealtime()
        val key = "${ctx.app.id}|$kind"
        val last = lastAutoOpen[key]
        if (last == null || now - last >= 60_000) {
            lastAutoOpen[key] = now
            ctx.services.host.openSpecialAccessSettings(kind)
        }
        val info = SpecialAccesses.info(kind)
        throw BridgeException("android_special_permission_needed", "Libere \"${info.title}\" para o Quil no Android e tente de novo", info.id)
    }

    /** Volume pedido: `value` absoluto ou `delta` em passos (0 = não muda), sempre dentro do que o fluxo aceita. */
    internal fun targetVolume(now: Int, min: Int, max: Int, p: JSONObject): Int {
        val wanted = if (p.has("delta")) now + p.optInt("delta", 0).coerceIn(-1000, 1000) else p.optInt("value", now)
        return wanted.coerceIn(minOf(min, max), max)
    }

    /** Liga ou desliga a lanterna; false = a câmera está em uso ou não há lanterna. */
    internal fun torch(c: Context, on: Boolean): Boolean { val id = torchCamera(c) ?: return false; watchTorch(c); return runCatching { c.getSystemService(CameraManager::class.java).setTorchMode(id, on); torchOn = on }.isSuccess }

    /** A lanterna é a da câmera TRASEIRA; um flash frontal (selfie) só serve quando é o único. */
    internal fun torchCamera(c: Context): String? {
        val cm = c.getSystemService(CameraManager::class.java)
        return runCatching {
            val withFlash = cm.cameraIdList.filter { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            withFlash.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK }
                ?: withFlash.firstOrNull()
        }.getOrNull()
    }

    @Synchronized
    internal fun watchTorch(c: Context) {
        if (torchWatching) return
        torchWatching = true
        c.getSystemService(CameraManager::class.java).registerTorchCallback(object : CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                torchOn = enabled
            }
        }, Handler(Looper.getMainLooper()))
    }

    private fun status(ctx: BridgeContext): JSONObject {
        val c = ctx.services.context
        val am = c.getSystemService(AudioManager::class.java)
        val volume = JSONObject()
        for ((name, s) in STREAMS) {
            volume.put(name, JSONObject().put("value", am.getStreamVolume(s)).put("max", am.getStreamMaxVolume(s))
                .put("min", if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(s) else 0))
        }
        val cr = c.contentResolver
        val brightness = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(-1)
        val auto = runCatching { Settings.System.getInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC }.getOrDefault(false)
        val nm = c.getSystemService(NotificationManager::class.java)
        val dnd = DND_MODES.entries.firstOrNull { it.value == nm.currentInterruptionFilter }?.key ?: "unknown"
        val torch = torchCamera(c)
        if (torch != null) watchTorch(c)
        return JSONObject()
            .put("volume", volume)
            .put("ringerMode", when (am.ringerMode) { AudioManager.RINGER_MODE_SILENT -> "silent"; AudioManager.RINGER_MODE_VIBRATE -> "vibrate"; else -> "normal" })
            .put("brightness", JSONObject().put("value", if (brightness >= 0) brightness / 255.0 else JSONObject.NULL).put("auto", auto)
                .put("canChange", SpecialAccesses.granted(c, SpecialAccess.WRITE_SETTINGS)))
            .put("torch", JSONObject().put("available", torch != null).put("on", torchOn ?: JSONObject.NULL))
            .put("dnd", JSONObject().put("mode", dnd).put("canChange", SpecialAccesses.granted(c, SpecialAccess.DND)))
            .put("media", JSONObject().put("canControl", SpecialAccesses.granted(c, SpecialAccess.NOTIFICATION_LISTENER)))
    }

    internal fun controllers(c: Context): List<MediaController> =
        c.getSystemService(MediaSessionManager::class.java).getActiveSessions(QuilNotificationListener.component(c))
            .filter { it.packageName != c.packageName }

    /** Segue as sessões que abrem e fecham e cada mudança delas. Avisos juntos (150 ms): trocar de música gera vários de uma vez. */
    private class MediaWatch(private val c: Context, private val fn: (List<MediaController>) -> Unit) : Closeable, MediaSessionManager.OnActiveSessionsChangedListener {
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private val manager = c.getSystemService(MediaSessionManager::class.java)
        private var watched = emptyList<Pair<MediaController, MediaController.Callback>>()
        private val tell = Runnable { fn(watched.map { it.first }) }

        init {
            manager.addOnActiveSessionsChangedListener(this, QuilNotificationListener.component(c), main)
            onActiveSessionsChanged(controllers(c))
        }

        private fun soon() { main.removeCallbacks(tell); main.postDelayed(tell, 150) }

        override fun onActiveSessionsChanged(list: List<MediaController>?) {
            watched.forEach { (m, cb) -> m.unregisterCallback(cb) }
            watched = list.orEmpty().filter { it.packageName != c.packageName }.map { m ->
                val cb = object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) = soon()
                    override fun onMetadataChanged(metadata: MediaMetadata?) = soon()
                    override fun onSessionDestroyed() = soon()
                }
                m.registerCallback(cb, main)
                m to cb
            }
            soon()
        }

        override fun close() {
            main.removeCallbacks(tell)
            manager.removeOnActiveSessionsChangedListener(this)
            main.post { watched.forEach { (m, cb) -> m.unregisterCallback(cb) }; watched = emptyList() }
        }
    }

    private fun mediaJson(c: Context, m: MediaController): JSONObject {
        val md = m.metadata
        val st = m.playbackState
        val state = when (st?.state) {
            PlaybackState.STATE_PLAYING -> "playing"; PlaybackState.STATE_PAUSED -> "paused"; PlaybackState.STATE_STOPPED -> "stopped"
            PlaybackState.STATE_BUFFERING -> "buffering"; PlaybackState.STATE_NONE, null -> "none"; else -> "other"
        }
        val label = runCatching {
            @Suppress("DEPRECATION") c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(m.packageName, 0)).toString()
        }.getOrElse { m.packageName }
        val actions = st?.actions ?: 0L
        return JSONObject()
            .put("package", m.packageName).put("app", label)
            .put("title", md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: JSONObject.NULL)
            .put("artist", md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: JSONObject.NULL)
            .put("album", md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: JSONObject.NULL)
            .put("durationMs", md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0)
            .put("state", state)
            .put("positionMs", st?.position ?: 0)
            .put("canPause", actions and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE) != 0L)
            .put("canSkip", actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
            .put("canSeek", actions and PlaybackState.ACTION_SEEK_TO != 0L)
    }

    private class NotificationStream(private val hook: (String, android.service.notification.StatusBarNotification) -> Unit) : Closeable {
        init {
            QuilNotificationListener.subscribers += hook
        }

        override fun close() {
            QuilNotificationListener.subscribers -= hook
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // ---------------------------------------------------------------- acessos especiais (camada Android -> Quil)
        m["access.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("accesses", JSONArray(SpecialAccesses.all.map { i ->
                JSONObject().put("id", i.id).put("title", i.title).put("purpose", i.purpose)
                    .put("supported", SpecialAccesses.supported(c, i.kind)).put("granted", SpecialAccesses.supported(c, i.kind) && SpecialAccesses.granted(c, i.kind))
            }))
        }
        // Abre a tela do Android onde o usuário decide (nada é concedido pelo app). No máximo uma a cada 5 s por app.
        m["access.open"] = BridgeMethod { ctx, p ->
            val kind = SpecialAccesses.fromId(p.optString("id")) ?: throw BridgeException("bad_args", "Acesso especial desconhecido")
            if (!SpecialAccesses.supported(ctx.services.context, kind)) throw BridgeException("unsupported", "Este acesso não existe neste aparelho ou nesta versão do Android")
            val now = SystemClock.elapsedRealtime()
            val last = lastOpen.put(ctx.app.id, now)
            if (last != null && now - last < 5_000) throw BridgeException("rate_limited", "Espere alguns segundos")
            ctx.services.host.openSpecialAccessSettings(kind)
            JSONObject().put("opened", true)
        }

        // ---------------------------------------------------------------- central de controle
        m["controlcenter.status"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, _ -> status(ctx) }

        m["controlcenter.volume"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            val am = ctx.services.context.getSystemService(AudioManager::class.java)
            val s = STREAMS[p.optString("stream", "music")] ?: throw BridgeException("bad_args", "stream: ${STREAMS.keys.joinToString(", ")}")
            val flags = if (p.optBoolean("show", false)) AudioManager.FLAG_SHOW_UI else 0
            val before = am.getStreamVolume(s)
            val wanted = targetVolume(before, if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(s) else 0, am.getStreamMaxVolume(s), p)
            try {
                am.setStreamVolume(s, wanted, flags)
            } catch (e: SecurityException) {
                // com o Não Perturbe ligado o Android recusa mexer no volume da campainha sem o acesso ao Não Perturbe
                throw BridgeException("android_special_permission_needed", "O Android recusou (Não Perturbe ligado): ${e.message?.take(120)}", "dnd")
            }
            ctx.audit("controlcenter", "volume ${p.optString("stream", "music")}")
            // O Android pode ignorar o pedido sem erro (volume fixo, política do aparelho, fluxo sem som em segundo plano no Android 17).
            val now = am.getStreamVolume(s)
            JSONObject().put("value", now).put("max", am.getStreamMaxVolume(s)).put("requested", wanted).put("applied", now == wanted).apply {
                if (now != wanted) put("reason", if (am.isVolumeFixed) "fixed_volume" else "ignored_by_android")
            }
        }

        m["controlcenter.torch"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            val c = ctx.services.context
            val id = torchCamera(c) ?: throw BridgeException("unsupported", "Este aparelho não tem lanterna")
            watchTorch(c)
            val on = p.optBoolean("on", true)
            try {
                c.getSystemService(CameraManager::class.java).setTorchMode(id, on)
            } catch (e: Exception) {
                throw BridgeException("unavailable", "Lanterna indisponível agora (a câmera pode estar em uso): ${e.message?.take(120)}")
            }
            torchOn = on
            ctx.audit("controlcenter", "lanterna ${if (on) "ligada" else "desligada"}")
            JSONObject().put("on", on)
        }

        // Brilho do SISTEMA (acesso especial "Alterar configurações do sistema"). Para só a tela do app, use display.
        m["controlcenter.brightness"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            needSpecial(ctx, SpecialAccess.WRITE_SETTINGS)
            val cr = ctx.services.context.contentResolver
            if (p.has("auto")) {
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE,
                    if (p.optBoolean("auto")) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
            }
            if (p.has("value")) {
                val v = p.optDouble("value", -1.0)
                if (v.isNaN() || v < 0 || v > 1) throw BridgeException("bad_args", "value: de 0 a 1")
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(cr, Settings.System.SCREEN_BRIGHTNESS, (v * 255).toInt().coerceIn(1, 255))
            }
            ctx.audit("controlcenter", "brilho do sistema")
            status(ctx).getJSONObject("brightness")
        }

        m["controlcenter.dnd"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            val mode = DND_MODES[p.optString("mode")] ?: throw BridgeException("bad_args", "mode: ${DND_MODES.keys.joinToString(", ")}")
            needSpecial(ctx, SpecialAccess.DND)
            val nm = ctx.services.context.getSystemService(NotificationManager::class.java); nm.setInterruptionFilter(mode)
            ctx.audit("controlcenter", "não perturbe: ${p.optString("mode")}")
            // o Android aplica depois de responder: quem lesse o estado em seguida veria o modo antigo
            kotlinx.coroutines.withTimeoutOrNull(2_000) { while (nm.currentInterruptionFilter != mode) kotlinx.coroutines.delay(25) }
            JSONObject().put("mode", DND_MODES.entries.firstOrNull { it.value == nm.currentInterruptionFilter }?.key ?: p.optString("mode"))
        }

        m["controlcenter.media.list"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, _ ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val c = ctx.services.context
            JSONObject().put("sessions", JSONArray(controllers(c).map { mediaJson(c, it) }))
        }

        // o que está tocando, na hora em que muda (música, posição, volume do app), sem ficar perguntando
        m["controlcenter.media.watch"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, _ ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val c = ctx.services.context
            val sid = ctx.streams.newId("midia")
            val streams = ctx.streams
            val w = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) { MediaWatch(c) { list -> streams.emit(sid, "media.changed", JSONObject().put("sessions", JSONArray(list.map { mediaJson(c, it) }))) } }
            streams.registerOrClose(sid, w)
            JSONObject().put("sid", sid)
        }

        // capa do que está tocando, reduzida (JPEG)
        m["controlcenter.media.art"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val target = p.optString("package")
            val md = controllers(ctx.services.context).firstOrNull { target.isEmpty() || it.packageName == target }?.metadata
            val bmp = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            if (bmp == null) JSONObject().put("data", JSONObject.NULL) else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val max = p.optInt("size", 256).coerceIn(32, 640)
                val k = minOf(1f, max.toFloat() / maxOf(bmp.width, bmp.height))
                val soft = if (bmp.config == android.graphics.Bitmap.Config.HARDWARE) bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else bmp
                val small = android.graphics.Bitmap.createScaledBitmap(soft, (soft.width * k).toInt().coerceAtLeast(1), (soft.height * k).toInt().coerceAtLeast(1), true)
                val out = java.io.ByteArrayOutputStream().also { small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, it) }
                JSONObject().put("data", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)).put("mime", "image/jpeg").put("width", small.width).put("height", small.height)
            }
        }

        m["controlcenter.media.command"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val c = ctx.services.context
            val list = controllers(c)
            val target = p.optString("package", "").ifEmpty { null }
            val mc = (if (target == null) list.firstOrNull() else list.firstOrNull { it.packageName == target })
                ?: throw BridgeException("not_found", "Nenhuma mídia tocando${target?.let { " em $it" } ?: ""}")
            val t = mc.transportControls
            when (p.optString("action")) {
                "play" -> t.play()
                "pause" -> t.pause()
                "toggle" -> if (mc.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
                "next" -> t.skipToNext()
                "previous" -> t.skipToPrevious()
                "stop" -> t.stop()
                "seek" -> t.seekTo(p.optLong("positionMs", 0).coerceAtLeast(0))
                else -> throw BridgeException("bad_args", "action: play, pause, toggle, next, previous, stop ou seek")
            }
            ctx.audit("controlcenter", "mídia ${p.optString("action")} em ${mc.packageName}")
            JSONObject().put("package", mc.packageName)
        }

        // Painéis do Android (o próprio sistema mostra os interruptores: o Android 10+ não deixa apps ligarem o Wi-Fi).
        m["controlcenter.panel"] = BridgeMethod(QuilPermission.CONTROL_CENTER) { ctx, p ->
            val panel = p.optString("panel")
            val action = when (panel) {
                "internet" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_INTERNET_CONNECTIVITY else Settings.ACTION_WIRELESS_SETTINGS
                "wifi" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS
                "volume" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_VOLUME else Settings.ACTION_SOUND_SETTINGS
                "nfc" -> if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_NFC else Settings.ACTION_NFC_SETTINGS
                "bluetooth" -> Settings.ACTION_BLUETOOTH_SETTINGS
                "display" -> Settings.ACTION_DISPLAY_SETTINGS
                "sound" -> Settings.ACTION_SOUND_SETTINGS
                "battery" -> Intent.ACTION_POWER_USAGE_SUMMARY
                "location" -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
                "settings" -> Settings.ACTION_SETTINGS
                else -> throw BridgeException("bad_args", "panel: internet, wifi, volume, nfc, bluetooth, display, sound, battery, location ou settings")
            }
            val ok = runCatching { ctx.services.context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
            JSONObject().put("opened", ok)
        }

        // ---------------------------------------------------------------- notificações de outros apps
        m["notificationListener.status"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            JSONObject().put("granted", SpecialAccesses.granted(c, SpecialAccess.NOTIFICATION_LISTENER))
                .put("connected", QuilNotificationListener.instance != null)
                .put("quilPermission", ctx.gate.peek(QuilPermission.NOTIFICATIONS_READ).name.lowercase())
        }

        m["notificationListener.list"] = BridgeMethod(QuilPermission.NOTIFICATIONS_READ) { ctx, _ ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val c = ctx.services.context
            val l = QuilNotificationListener.instance ?: throw BridgeException("unavailable", "O Android ainda não ligou o acesso a notificações do Quil; tente em alguns segundos")
            ctx.audit("notifications.read", "lista")
            JSONObject().put("notifications", JSONArray(l.activeNotifications.orEmpty().filter { QuilNotificationListener.visible(c, it) }
                .sortedByDescending { it.postTime }.map { QuilNotificationListener.json(c, it) }))
        }

        m["notificationListener.dismiss"] = BridgeMethod(QuilPermission.NOTIFICATIONS_READ) { ctx, p ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val l = QuilNotificationListener.instance ?: throw BridgeException("unavailable", "Acesso a notificações ainda não conectado")
            val key = p.optString("key")
            if (key.isEmpty()) throw BridgeException("bad_args", "key")
            val c = ctx.services.context
            if (l.activeNotifications.orEmpty().none { it.key == key && QuilNotificationListener.visible(c, it) }) throw BridgeException("not_found", "Notificação não encontrada")
            l.cancelNotification(key)
            ctx.audit("notifications.read", "dispensou uma notificação")
            JSONObject().put("dismissed", true)
        }

        // Eventos notif.posted / notif.removed {notification} até stream.close.
        m["notificationListener.subscribe"] = BridgeMethod(QuilPermission.NOTIFICATIONS_READ) { ctx, _ ->
            needSpecial(ctx, SpecialAccess.NOTIFICATION_LISTENER)
            val c = ctx.services.context
            val sid = ctx.streams.newId("nl")
            val hub = ctx.streams
            ctx.streams.registerOrClose(sid, NotificationStream { type, sbn ->
                hub.emit(sid, "notif.$type", JSONObject().put("notification", QuilNotificationListener.json(c, sbn)))
            }, QuilPermission.NOTIFICATIONS_READ)
            JSONObject().put("sid", sid)
        }

        // ---------------------------------------------------------------- uso dos apps (para launchers)
        m["launcher.usage"] = BridgeMethod(QuilPermission.APPS_USAGE) { ctx, p ->
            needSpecial(ctx, SpecialAccess.USAGE_STATS)
            val c = ctx.services.context
            val days = p.optInt("days", 7).coerceIn(1, 60)
            val limit = p.optInt("limit", 30).coerceIn(1, 200)
            val end = System.currentTimeMillis()
            val stats = withContext(Dispatchers.IO) {
                c.getSystemService(UsageStatsManager::class.java).queryAndAggregateUsageStats(end - days * 86_400_000L, end)
            }
            val pm = c.packageManager
            ctx.audit("apps.usage", "uso dos últimos $days dias")
            val list = stats.values.filter { it.totalTimeInForeground > 0 && it.packageName != c.packageName && pm.getLaunchIntentForPackage(it.packageName) != null }
                .sortedByDescending { it.totalTimeInForeground }.take(limit)
                .map { u ->
                    val label = runCatching { @Suppress("DEPRECATION") pm.getApplicationLabel(pm.getApplicationInfo(u.packageName, 0)).toString() }.getOrElse { u.packageName }
                    JSONObject().put("package", u.packageName).put("label", label).put("totalMs", u.totalTimeInForeground).put("lastUsed", u.lastTimeUsed)
                }
            JSONObject().put("days", days).put("apps", JSONArray(list))
        }
    }
}
