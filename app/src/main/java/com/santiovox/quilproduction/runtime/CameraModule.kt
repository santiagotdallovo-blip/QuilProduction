package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import com.santiovox.quilproduction.CameraActivity
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** `Quil.camera`: foto, vídeo e leitura de códigos numa tela nativa (CameraX), com arquivos na pasta do app. */
object CameraModule {
    private suspend fun androidPermissions(ctx: BridgeContext, perms: List<QuilPermission>) {
        val list = perms.flatMap { it.androidPermissions }
        if (!ctx.services.host.requestPermissions(list, true)) {
            ctx.services.host.notifyBlocked("O Android negou a permissão de câmera/microfone. Libere em Configurações.", offerSettings = true)
            throw BridgeException("android_permission_denied", "Permissão negada no Android")
        }
    }

    private suspend fun open(ctx: BridgeContext, intent: Intent): Intent {
        val r = withContext(Dispatchers.Main.immediate) { ctx.services.host.startForResult(intent) }
        if (r.resultCode == Activity.RESULT_FIRST_USER) {
            throw BridgeException(
                r.data?.getStringExtra(CameraActivity.EXTRA_ERROR) ?: "camera_error",
                r.data?.getStringExtra(CameraActivity.EXTRA_TEXT) ?: "Falha na câmera",
            )
        }
        if (r.resultCode != Activity.RESULT_OK) throw BridgeException("cancelled", "Cancelado pelo usuário")
        return r.data ?: Intent()
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["camera.capture"] = BridgeMethod(QuilPermission.CAMERA) { ctx, p ->
            val mode = p.optString("mode", "photo")
            if (mode != "photo" && mode != "video") throw BridgeException("bad_args", "mode: photo ou video")
            val audio = mode == "video" && p.optBoolean("audio", false)
            if (audio) NetAccess.need(ctx, QuilPermission.MICROPHONE)
            val path = p.optString("path", "").ifEmpty { "camera/${System.currentTimeMillis()}.${if (mode == "video") "mp4" else "jpg"}" }
            val target = FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", path))
            androidPermissions(ctx, listOfNotNull(QuilPermission.CAMERA, QuilPermission.MICROPHONE.takeIf { audio }))
            val i = Intent(ctx.services.context, CameraActivity::class.java)
                .putExtra(CameraActivity.EXTRA_MODE, mode)
                .putExtra(CameraActivity.EXTRA_OUTPUT, target.absolutePath)
                .putExtra(CameraActivity.EXTRA_LENS, p.optString("lens", "back"))
                .putExtra(CameraActivity.EXTRA_FLASH, p.optString("flash", "off"))
                .putExtra(CameraActivity.EXTRA_ZOOM, p.optDouble("zoom", 0.0).toFloat())
                .putExtra(CameraActivity.EXTRA_AUDIO, audio)
                .putExtra(CameraActivity.EXTRA_MAX_MS, p.optLong("maxSeconds", 60).coerceIn(1, 3600) * 1000)
                .putExtra(CameraActivity.EXTRA_TITLE, "${ctx.app.name} — ${if (mode == "video") "vídeo" else "foto"}")
            ctx.audit("camera", "captura $mode")
            open(ctx, i)
            if (!target.isFile || target.length() == 0L) throw BridgeException("camera_error", "A câmera não gravou o arquivo")
            JSONObject().put("path", path).put("size", target.length()).put("mode", mode)
        }

        m["camera.scan"] = BridgeMethod(QuilPermission.CAMERA) { ctx, p ->
            val formats = p.optJSONArray("formats")
            Barcodes.formats(formats) // valida antes de abrir a tela
            androidPermissions(ctx, listOf(QuilPermission.CAMERA))
            val i = Intent(ctx.services.context, CameraActivity::class.java)
                .putExtra(CameraActivity.EXTRA_MODE, "scan")
                .putExtra(CameraActivity.EXTRA_LENS, p.optString("lens", "back"))
                .putExtra(CameraActivity.EXTRA_ZOOM, p.optDouble("zoom", 0.0).toFloat())
                .putExtra(CameraActivity.EXTRA_FORMATS, formats?.toString())
                .putExtra(CameraActivity.EXTRA_TITLE, p.optString("title", "").take(80).ifEmpty { "Aponte para o código" })
            ctx.audit("camera", "leitura de código")
            val data = open(ctx, i)
            JSONObject().put("text", data.getStringExtra(CameraActivity.EXTRA_TEXT).orEmpty())
                .put("format", data.getStringExtra(CameraActivity.EXTRA_FORMAT).orEmpty())
        }

        // Gerar um código (sem câmera, sem permissão). O desenho em SVG é feito no SDK.
        m["camera.encode"] = BridgeMethod { _, p ->
            val text = p.optString("text", "")
            if (text.isEmpty() || text.length > 3000) throw BridgeException("bad_args", "text: 1 a 3000 caracteres")
            val format = Barcodes.formats(JSONArray().put(p.optString("format", "").ifEmpty { "qr" }))[0]
            val rows = try {
                withContext(Dispatchers.Default) { Barcodes.encode(text, format, p.optInt("margin", if (format == com.google.zxing.BarcodeFormat.QR_CODE) 4 else 10).coerceIn(0, 40)) }
            } catch (e: Exception) { // IllegalArgumentException (conteúdo que o formato não aceita) ou WriterException (não cabe)
                throw BridgeException("bad_args", "Este texto não cabe ou não é aceito no formato pedido: ${e.message?.take(120)}")
            }
            JSONObject().put("rows", JSONArray(rows))
        }

        // Ler códigos de uma imagem do app (sem câmera, sem permissão).
        m["camera.decode"] = BridgeMethod { ctx, p ->
            val formats = Barcodes.formats(p.optJSONArray("formats"))
            val f = FsModule.resolve(ctx, p)
            withContext(Dispatchers.Default) {
                if (!f.isFile) throw BridgeException("not_found", "Imagem não encontrada")
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                if (bounds.outWidth <= 0) throw BridgeException("bad_media", "Não é uma imagem")
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2048) sample *= 2
                val bmp = BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: throw BridgeException("bad_media", "Imagem corrompida")
                val pixels = IntArray(bmp.width * bmp.height)
                bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                val found = Barcodes.decodeArgb(pixels, bmp.width, bmp.height, formats)
                bmp.recycle()
                JSONObject().put(
                    "results",
                    JSONArray().apply { found?.let { put(JSONObject().put("text", it.first).put("format", Barcodes.name(it.second))) } },
                )
            }
        }
    }
}
