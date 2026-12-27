package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.R
import kotlinx.coroutines.CompletableDeferred
import java.io.File

/** O que uma gravação terminada produziu. */
data class RecordResult(val reason: String, val ok: Boolean, val size: Long, val durationMs: Long)

/**
 * Gravação da tela (MediaProjection + MediaRecorder) num serviço em primeiro plano com notificação e botão Parar.
 * O consentimento é o diálogo do próprio Android, pedido a cada gravação. Só uma gravação por vez.
 */
class ScreenRecordService : Service() {
    class Session(
        val appId: String,
        val appName: String,
        val file: File,
        val audio: Boolean,
        val maxMs: Long,
        val maxSide: Int,
        val fps: Int,
        val bitrate: Int,
    ) {
        val started = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<RecordResult>()

        /** Chamado uma vez, quando a gravação acaba por qualquer motivo. */
        @Volatile
        var onFinished: ((RecordResult) -> Unit)? = null

        /** Pedido de parada que chegou antes de o serviço começar. */
        @Volatile
        var stopRequested: String? = null
    }

    private var recorder: MediaRecorder? = null
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var current: Session? = null
    private var startedAt = 0L
    private val main = Handler(Looper.getMainLooper())

    /** Limite de duração pelo relógio: o do MediaRecorder só vale quando chega um quadro novo (tela parada atrasa). */
    private val limit = Runnable { finish("max_duration") }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            finish("user")
            if (current == null) stopSelf()
            return START_NOT_STICKY
        }
        val s = session
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        // O Android exige startForeground logo depois de startForegroundService, mesmo se formos desistir.
        goForeground(s)
        if (s == null || data == null || current != null) {
            if (current == null) stopSelf()
            return START_NOT_STICKY
        }
        current = s
        try {
            start(s, intent.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED), data)
            s.started.complete(Unit)
            s.stopRequested?.let { finish(it) }
        } catch (e: Exception) {
            s.started.completeExceptionally(BridgeException("record_error", "Não foi possível gravar: ${e.message?.take(120)}"))
            finish("error")
        }
        return START_NOT_STICKY
    }

    // Mesmo falso positivo do lint já tratado no FloatingService: o manifesto declara mediaProjection|microphone.
    @android.annotation.SuppressLint("ForegroundServiceType")
    private fun goForeground(s: Session?) {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Gravação de tela", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(this, 1, Intent(this, ScreenRecordService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_quil)
            .setContentTitle("Gravando a tela")
            .setContentText("Pedido por «${s?.appName ?: "um app"}»")
            .setOngoing(true)
            .addAction(0, "Parar", stop)
            .build()
        if (Build.VERSION.SDK_INT < 29) {
            startForeground(NOTIFICATION_ID, n)
            return
        }
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (s?.audio == true && Build.VERSION.SDK_INT >= 30) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        startForeground(NOTIFICATION_ID, n, types)
    }

    private fun start(s: Session, code: Int, data: Intent) {
        val manager = getSystemService(MediaProjectionManager::class.java)
        val p = manager.getMediaProjection(code, data) ?: error("o Android não liberou a captura")
        projection = p
        p.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() = finish("system")
        }, main)
        val screen = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val turned = screen.rotation == Surface.ROTATION_90 || screen.rotation == Surface.ROTATION_270
        val nativeW = if (turned) screen.mode.physicalHeight else screen.mode.physicalWidth
        val nativeH = if (turned) screen.mode.physicalWidth else screen.mode.physicalHeight
        val scale = minOf(1.0, s.maxSide.toDouble() / maxOf(nativeW, nativeH))
        // Codificadores exigem dimensões múltiplas de 2; múltiplos de 16 funcionam em mais aparelhos.
        val width = ((nativeW * scale).toInt() / 16) * 16
        val height = ((nativeH * scale).toInt() / 16) * 16
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        recorder = r
        s.file.parentFile?.mkdirs()
        if (s.audio) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        if (s.audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(128_000)
        }
        r.setVideoSize(width, height)
        r.setVideoFrameRate(s.fps)
        r.setVideoEncodingBitRate(s.bitrate)
        r.setMaxDuration(s.maxMs.toInt())
        r.setOutputFile(s.file.absolutePath)
        r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) main.post { finish("max_duration") } }
        r.setOnErrorListener { _, _, _ -> main.post { finish("error") } }
        r.prepare()
        display = p.createVirtualDisplay(
            "quil-record", width, height, resources.configuration.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null,
        )
        r.start()
        startedAt = SystemClock.elapsedRealtime()
        main.postDelayed(limit, s.maxMs)
    }

    /** Encerra a gravação (uma vez só) e avisa quem pediu. Sempre na thread principal. */
    private fun finish(reason: String) {
        val s = current ?: return
        current = null
        main.removeCallbacks(limit)
        val duration = if (startedAt > 0) SystemClock.elapsedRealtime() - startedAt else 0
        var ok = startedAt > 0
        recorder?.let { r ->
            if (ok) ok = runCatching { r.stop() }.isSuccess // stop() falha se nenhum quadro foi gravado
            runCatching { r.release() }
        }
        recorder = null
        runCatching { display?.release() }
        display = null
        runCatching { projection?.stop() }
        projection = null
        startedAt = 0
        if (!ok) s.file.delete()
        val result = RecordResult(reason, ok, if (ok) s.file.length() else 0, duration)
        if (session === s) session = null
        s.finished.complete(result)
        s.onFinished?.invoke(result)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        finish("destroyed")
        instance = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "quil_record"
        private const val NOTIFICATION_ID = 7302
        private const val ACTION_STOP = "com.santiovox.quilproduction.STOP_RECORDING"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"

        @Volatile
        var session: Session? = null

        @Volatile
        private var instance: ScreenRecordService? = null

        fun start(context: Context, s: Session, resultCode: Int, data: Intent) {
            session = s
            ContextCompat.startForegroundService(
                context,
                Intent(context, ScreenRecordService::class.java).putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data),
            )
        }

        /** Para a gravação atual (se houver). Pode ser chamado de qualquer thread. */
        fun stop(reason: String) {
            val s = session ?: return
            s.stopRequested = reason
            Handler(Looper.getMainLooper()).post { instance?.finish(reason) }
        }

        fun stopForApp(appId: String, reason: String) {
            if (session?.appId == appId) stop(reason)
        }

        /** O serviço não chegou a começar: libera a vaga. */
        fun abandon(s: Session) {
            if (session === s) session = null
        }
    }
}
