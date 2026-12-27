package com.santiovox.quilproduction.runtime

import android.Manifest
import android.app.Activity
import android.media.projection.MediaProjectionManager
import android.os.Build
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.Closeable

/** `Quil.screen.record`: grava a tela num MP4 na pasta do app, com o consentimento do Android a cada gravação. */
object ScreenRecordModule {
    private fun RecordResult.json(path: String) = JSONObject().put("path", if (ok) path else JSONObject.NULL)
        .put("ok", ok).put("reason", reason).put("size", size).put("durationMs", durationMs)

    private val paths = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["screen.recordStart"] = BridgeMethod(QuilPermission.SCREEN_RECORD) { ctx, p ->
            val host = ctx.services.host
            val context = ctx.services.context
            if (ScreenRecordService.session != null) throw BridgeException("busy", "Já há uma gravação em andamento")
            val audio = p.optBoolean("audio", false)
            if (audio) {
                NetAccess.need(ctx, QuilPermission.MICROPHONE)
                if (!host.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO), true)) {
                    throw BridgeException("android_permission_denied", "O Android negou o microfone")
                }
            }
            val path = p.optString("path", "").ifEmpty { "gravacoes/${System.currentTimeMillis()}.mp4" }
            val file = FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", path))
            // A notificação com "Parar" é o controle visível; sem a permissão do Android ela só não aparece na barra.
            if (Build.VERSION.SDK_INT >= 33) host.requestPermissions(listOf(Manifest.permission.POST_NOTIFICATIONS), false)
            val manager = context.getSystemService(MediaProjectionManager::class.java)
            val consent = withContext(Dispatchers.Main.immediate) { host.startForResult(manager.createScreenCaptureIntent()) }
            val data = consent.data
            if (consent.resultCode != Activity.RESULT_OK || data == null) throw BridgeException("cancelled", "Gravação não autorizada no Android")
            val session = ScreenRecordService.Session(
                ctx.app.id, ctx.app.name, file, audio,
                maxMs = p.optLong("maxSeconds", 300).coerceIn(1, 3600) * 1000,
                maxSide = p.optInt("maxSide", 1280).coerceIn(320, 2560),
                fps = p.optInt("fps", 30).coerceIn(5, 60),
                bitrate = p.optInt("bitrate", 6_000_000).coerceIn(500_000, 20_000_000),
            )
            val sid = ctx.streams.newId("rec")
            val streams = ctx.streams
            session.onFinished = { r ->
                if (streams.has(sid)) {
                    streams.emit(sid, "record.stopped", r.json(path))
                    streams.close(sid)
                }
            }
            val permissions = listOfNotNull(QuilPermission.MICROPHONE.takeIf { audio }).toTypedArray()
            streams.registerOrClose(sid, Closeable { ScreenRecordService.stopForApp(session.appId, "closed") }, QuilPermission.SCREEN_RECORD, *permissions)
            paths[ctx.app.id] = path
            ctx.audit("screen", "gravação iniciada${if (audio) " com microfone" else ""}")
            try {
                ScreenRecordService.start(context, session, consent.resultCode, data)
                withTimeout(15_000) { session.started.await() }
            } catch (e: Exception) {
                ScreenRecordService.stop("error")
                ScreenRecordService.abandon(session)
                streams.close(sid)
                if (e is BridgeException) throw e
                if (e is TimeoutCancellationException) throw BridgeException("record_error", "O Android não iniciou a gravação")
                throw e
            }
            JSONObject().put("sid", sid).put("path", path)
        }

        // Parar é sempre seguro: não exige permissão.
        m["screen.recordStop"] = BridgeMethod { ctx, _ ->
            val s = ScreenRecordService.session
            if (s == null || s.appId != ctx.app.id) throw BridgeException("not_found", "Este app não está gravando")
            ScreenRecordService.stop("app")
            val r = withTimeout(15_000) { s.finished.await() }
            r.json(paths[ctx.app.id].orEmpty())
        }

        m["screen.recordStatus"] = BridgeMethod { ctx, _ ->
            val s = ScreenRecordService.session
            JSONObject().put("recording", s != null && s.appId == ctx.app.id).put("busy", s != null && s.appId != ctx.app.id)
        }
    }
}
