package com.santiovox.quilproduction.runtime

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * `navigator.mediaSession` do app: título, capa e botões na tela bloqueada, no painel do sistema, no fone Bluetooth e no relógio. Uma sessão por app.
 * O som continua sendo o da página; aqui só passam os metadados e os botões. Tocando e com `background` já permitido, segura o app vivo; em pausa,
 * solta depois de [PAUSED_HOLD_MS] (um player esquecido não gasta bateria a noite toda).
 */
object MediaSessions {
    private const val PAUSED_HOLD_MS = 10 * 60_000L
    private const val TAG = "quil-midia"
    private const val MAX_TEXT = 200
    private val ACTIONS = linkedMapOf(
        "previoustrack" to PlaybackState.ACTION_SKIP_TO_PREVIOUS, "seekbackward" to PlaybackState.ACTION_REWIND,
        "play" to (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE), "pause" to (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE),
        "seekforward" to PlaybackState.ACTION_FAST_FORWARD, "nexttrack" to PlaybackState.ACTION_SKIP_TO_NEXT,
        "stop" to PlaybackState.ACTION_STOP, "seekto" to PlaybackState.ACTION_SEEK_TO,
    )
    private val live = ConcurrentHashMap<String, Live>()
    private val main = Handler(Looper.getMainLooper())

    /** Toda a sessão vive na thread principal (é onde o Android entrega os botões). */
    private class Live(val context: Context, val app: AppEntity, val hub: StreamHub, val sid: String) : Closeable {
        val session = MediaSession(context, "Quil:${app.id}")
        var art: Bitmap? = null
        var shown = ""
        private val release = Runnable { context.container.keeper.release(key) }
        private val key = "${app.id}:midia"

        init {
            session.setCallback(object : MediaSession.Callback() {
                override fun onPlay() = tell("play")
                override fun onPause() = tell("pause")
                override fun onSkipToNext() = tell("nexttrack")
                override fun onSkipToPrevious() = tell("previoustrack")
                override fun onFastForward() = tell("seekforward")
                override fun onRewind() = tell("seekbackward")
                override fun onStop() = tell("stop")
                override fun onSeekTo(pos: Long) = tell("seekto", pos / 1000.0)
            }, main)
        }

        fun tell(action: String, seek: Double? = null) = hub.emit(sid, "media.action", JSONObject().put("action", action).apply { if (seek != null) put("seekTime", seek) })

        fun hold(state: String, mayRunBehind: Boolean) {
            main.removeCallbacks(release)
            when {
                state == "playing" && mayRunBehind -> context.container.keeper.acquire(key, "${app.name} (tocando)")
                state == "paused" -> main.postDelayed(release, PAUSED_HOLD_MS)
                else -> release.run()
            }
        }

        override fun close() {
            main.post {
                if (live[app.id] === this) live.remove(app.id)
                main.removeCallbacks(release); release.run()
                session.isActive = false; session.release()
                context.getSystemService(NotificationManager::class.java).cancel(TAG, app.id.hashCode())
            }
        }
    }

    fun dispatch(appId: String, action: String) { if (action in ACTIONS) live[appId]?.tell(action) }
    /** Para os testes: o que o sistema vê. */
    internal fun controllers() = live.values.map { it.session.controller }
    internal fun controller(appId: String) = live[appId]?.session?.controller

    private fun number(p: JSONObject, key: String, default: Double) = p.optDouble(key, default).let { if (it.isNaN() || it.isInfinite()) default else it }

    fun register(m: MutableMap<String, BridgeMethod>) {
        // Cria ou atualiza a sessão deste app -> {sid}. Botões chegam como media.action {action, seekTime}. Fecha com stream.close.
        m["media.session"] = BridgeMethod(QuilPermission.NOTIFICATIONS) { ctx, p ->
            val state = p.optString("state", "none")
            if (state !in setOf("playing", "paused", "none")) throw BridgeException("bad_args", "state: playing, paused ou none")
            val actions = p.optJSONArray("actions")?.let { a -> (0 until minOf(a.length(), 20)).map { a.optString(it) } }.orEmpty().filter { it in ACTIONS }.toSet()
            val art = p.optString("artworkB64", "").takeIf { it.isNotEmpty() }?.let {
                if (it.length > 6_000_000) throw BridgeException("too_large", "capa maior que 4 MB")
                withContext(Dispatchers.IO) { runCatching { decodeSmall(Base64.decode(it, Base64.DEFAULT), 512) }.getOrNull() }
            }
            val behind = ctx.gate.peek(QuilPermission.BACKGROUND) == PermState.ALLOW
            withContext(Dispatchers.Main) {
                val old = live[ctx.app.id]
                val s = if (old != null && old.hub === ctx.streams && ctx.streams.has(old.sid)) old else {
                    old?.let { it.hub.close(it.sid) }
                    val sid = ctx.streams.newId("media")
                    val n = Live(ctx.services.context.applicationContext, ctx.app, ctx.streams, sid)
                    ctx.streams.registerOrClose(sid, n, QuilPermission.NOTIFICATIONS)
                    live[ctx.app.id] = n
                    n
                }
                if (art != null) s.art = art else if (p.optBoolean("noArtwork")) s.art = null
                val title = p.optString("title", "").trim().take(MAX_TEXT).ifEmpty { ctx.app.name }
                val artist = p.optString("artist", "").trim().take(MAX_TEXT); val album = p.optString("album", "").trim().take(MAX_TEXT)
                val duration = number(p, "duration", 0.0).coerceIn(0.0, 1e7)
                val position = number(p, "position", 0.0).coerceIn(0.0, 1e7)
                val rate = number(p, "rate", 1.0).coerceIn(0.0, 16.0).toFloat()
                s.session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).putString(MediaMetadata.METADATA_KEY_ARTIST, artist.ifEmpty { ctx.app.name })
                    .putString(MediaMetadata.METADATA_KEY_ALBUM, album).putLong(MediaMetadata.METADATA_KEY_DURATION, if (duration > 0) (duration * 1000).toLong() else -1L)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, s.art ?: ctx.services.notifier.largeIcon(ctx.app)).build())
                val code = when (state) { "playing" -> PlaybackState.STATE_PLAYING; "paused" -> PlaybackState.STATE_PAUSED; else -> PlaybackState.STATE_NONE }
                s.session.setPlaybackState(PlaybackState.Builder().setActions(actions.fold(0L) { m, a -> m or ACTIONS.getValue(a) }).setState(code, (position * 1000).toLong(), if (state == "playing") rate else 0f).build())
                s.session.isActive = state != "none"
                s.hold(state, behind)
                val look = listOf(title, artist, state, actions.joinToString(), System.identityHashCode(s.art)).joinToString("|")
                if (look != s.shown) { s.shown = look; notify(s, ctx.services.notifier, title, artist, state, actions) }
                JSONObject().put("sid", s.sid)
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission", "NotificationPermission") // sem permissão no Android, só não aparece: a sessão continua valendo no fone e no painel
    private fun notify(s: Live, notifier: Notifier, title: String, artist: String, state: String, actions: Set<String>) {
        val c = s.context
        val nm = c.getSystemService(NotificationManager::class.java)
        val channel = notifier.mediaChannel(s.app)
        if (state == "none" || channel == null || !notifier.enabled()) return nm.cancel(TAG, s.app.id.hashCode())
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val b = Notification.Builder(c, channel).setSmallIcon(notifier.smallIcon(s.app, null).toIcon(c)).setLargeIcon(s.art ?: notifier.largeIcon(s.app)).setColor(notifier.appColor(s.app))
            .setContentTitle(title).setContentText(artist).setSubText(s.app.name).setOngoing(state == "playing").setShowWhen(false).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(PendingIntent.getActivity(c, 0, RunnerActivity.intent(c, s.app.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags))
            .setDeleteIntent(button(c, s.app.id, "stop", flags))
        // até o Android 12 os botões vêm da notificação; do 13 em diante o sistema os tira da própria sessão
        val row = listOf("previoustrack", "seekbackward", if (state == "playing") "pause" else "play", "seekforward", "nexttrack").filter { it in actions }
        row.forEach { b.addAction(Notification.Action.Builder(Icon.createWithResource(c, ICONS.getValue(it).first), ICONS.getValue(it).second, button(c, s.app.id, it, flags)).build()) }
        val middle = row.indexOfFirst { it == "play" || it == "pause" }
        val compact = if (row.size <= 3) row.indices.toList() else listOf(0, middle, row.size - 1).filter { it >= 0 }.distinct()
        b.style = Notification.MediaStyle().setMediaSession(s.session.sessionToken).setShowActionsInCompactView(*compact.toIntArray())
        nm.notify(TAG, s.app.id.hashCode(), b.build())
    }

    private val ICONS = mapOf(
        "previoustrack" to (android.R.drawable.ic_media_previous to "Anterior"), "nexttrack" to (android.R.drawable.ic_media_next to "Próxima"),
        "play" to (android.R.drawable.ic_media_play to "Tocar"), "pause" to (android.R.drawable.ic_media_pause to "Pausar"),
        "seekbackward" to (android.R.drawable.ic_media_rew to "Voltar"), "seekforward" to (android.R.drawable.ic_media_ff to "Avançar"),
    )

    private fun button(c: Context, appId: String, action: String, flags: Int) = PendingIntent.getBroadcast(
        c, 0, Intent(c, MediaActionReceiver::class.java).setData(Uri.Builder().scheme("quil-midia").authority(appId).appendPath(action).build()), flags,
    )
}

class MediaActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val u = intent.data?.takeIf { it.scheme == "quil-midia" } ?: return
        MediaSessions.dispatch(u.host ?: return, u.lastPathSegment ?: return)
    }
}
