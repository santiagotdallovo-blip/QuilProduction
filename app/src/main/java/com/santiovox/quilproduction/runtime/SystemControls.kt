package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import com.santiovox.quilproduction.permissions.SpecialAccess
import com.santiovox.quilproduction.permissions.SpecialAccesses

/** Os controles do aparelho que a Central do Quil usa. Cada um diz a verdade: o que falta autorizar aparece como «liberar», nunca como um botão que não faz nada. */
object SystemControls {
    class Level(val value: Float, val steps: Int)

    fun volume(c: Context): Level { val a = c.getSystemService(AudioManager::class.java); val max = a.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1); return Level(a.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max, max) }
    fun volume(c: Context, v: Float) { val a = c.getSystemService(AudioManager::class.java); runCatching { a.setStreamVolume(AudioManager.STREAM_MUSIC, kotlin.math.round(v * a.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).toInt(), 0) } }

    fun canBrighten(c: Context) = SpecialAccesses.granted(c, SpecialAccess.WRITE_SETTINGS)
    /** O olho percebe o brilho em escala de raiz: metade da barra parece metade da luz. */
    fun brightness(c: Context): Float = kotlin.math.sqrt(runCatching { Settings.System.getInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS) }.getOrDefault(128) / 255f).coerceIn(0f, 1f)
    fun brightness(c: Context, v: Float) {
        if (!canBrighten(c)) return
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        Settings.System.putInt(c.contentResolver, Settings.System.SCREEN_BRIGHTNESS, (v * v * 255).toInt().coerceIn(1, 255))
    }

    fun quiet(c: Context) = c.getSystemService(NotificationManager::class.java).currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
    /** false = falta a autorização do Android. */
    fun quiet(c: Context, on: Boolean): Boolean { if (!SpecialAccesses.granted(c, SpecialAccess.DND)) return false; c.getSystemService(NotificationManager::class.java).setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL); return true }

    fun network(c: Context): String {
        val m = c.getSystemService(ConnectivityManager::class.java); val k = m.activeNetwork?.let { m.getNetworkCapabilities(it) } ?: return "Sem internet"
        val by = when { k.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"; k.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"; k.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Cabo"; k.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Dados móveis"; else -> "Conectado" }
        return if (k.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) by else "$by, sem internet"
    }

    /** Um painel do próprio Android por cima da Central; antes do Android 10, a tela de configurações. */
    fun panel(a: Activity, what: String) {
        val i = when (what) { "internet" -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(Settings.ACTION_WIRELESS_SETTINGS); "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS); "som" -> if (Build.VERSION.SDK_INT >= 29) Intent(Settings.Panel.ACTION_VOLUME) else Intent(Settings.ACTION_SOUND_SETTINGS); "acessibilidade" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS); else -> Intent(Settings.ACTION_SETTINGS) }
        runCatching { a.startActivity(i) }
    }

    /** Os apps do Quil com janela aberta (a lista de recentes do Android), do mais novo ao mais velho. */
    fun open(c: Context): List<String> = tasks(c).mapNotNull { t -> runCatching { t.taskInfo?.baseIntent }.getOrNull()?.let(::appOf) }.distinct()
    /** Fecha a janela do app, como arrastar para fora dos recentes. */
    fun close(c: Context, appId: String): Boolean = tasks(c).filter { t -> runCatching { t.taskInfo?.baseIntent }.getOrNull()?.let(::appOf) == appId }.onEach { it.finishAndRemoveTask() }.isNotEmpty()
    private fun tasks(c: Context) = runCatching { c.getSystemService(ActivityManager::class.java).appTasks }.getOrDefault(emptyList())
    private fun appOf(i: Intent) = i.data?.takeIf { it.scheme == "quil" && it.host == "app" }?.pathSegments?.firstOrNull()

    class Playing(val title: String, val by: String, val playing: Boolean, val canSkip: Boolean, val controller: MediaController)
    fun canSeeMedia(c: Context) = SpecialAccesses.granted(c, SpecialAccess.NOTIFICATION_LISTENER)
    /** O que toca nos outros apps (com acesso às notificações) e nos apps do Quil. */
    fun playing(c: Context): List<Playing> = ((if (canSeeMedia(c)) runCatching { ControlCenterModule.controllers(c) }.getOrDefault(emptyList()) else emptyList()) + MediaSessions.controllers()).mapNotNull { m ->
        val s = m.playbackState ?: return@mapNotNull null; if (s.state != PlaybackState.STATE_PLAYING && s.state != PlaybackState.STATE_PAUSED && s.state != PlaybackState.STATE_BUFFERING) return@mapNotNull null
        val d = m.metadata; val title = d?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val app = runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(m.packageName, 0)).toString() }.getOrDefault("")
        Playing(title, d.getString(MediaMetadata.METADATA_KEY_ARTIST)?.takeIf { it.isNotBlank() } ?: app, s.state != PlaybackState.STATE_PAUSED, s.actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L, m)
    }.sortedByDescending { it.playing }
}
