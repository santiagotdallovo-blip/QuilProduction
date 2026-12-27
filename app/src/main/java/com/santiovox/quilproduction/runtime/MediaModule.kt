package com.santiovox.quilproduction.runtime

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException

/** `Quil.media`: imagens (informações e transformação), quadros de vídeo, páginas de PDF e envio à galeria. */
object MediaModule {
    private const val MAX_PIXELS = 48_000_000L

    private suspend fun file(ctx: BridgeContext, p: JSONObject, key: String = "path") =
        FsModule.resolve(ctx, JSONObject().put("scope", p.optString("scope", "private")).put("path", p.optString(key, "")))

    private suspend fun <T> media(block: () -> T): T = withContext(Dispatchers.IO) {
        try {
            block()
        } catch (e: BridgeException) {
            throw e
        } catch (e: IOException) {
            throw BridgeException("bad_media", e.message?.take(160) ?: "Arquivo não reconhecido")
        } catch (e: IllegalArgumentException) {
            throw BridgeException("bad_media", e.message?.take(160) ?: "Parâmetros ou arquivo inválidos")
        } catch (e: RuntimeException) {
            throw BridgeException("bad_media", e.message?.take(160) ?: e.javaClass.simpleName)
        } catch (e: OutOfMemoryError) {
            throw BridgeException("out_of_memory", "Imagem grande demais para a memória disponível")
        }
    }

    private fun format(name: String, path: String): Pair<Bitmap.CompressFormat, String> {
        val f = name.ifEmpty { path.substringAfterLast('.', "") }.lowercase()
        return when (f) {
            "png" -> Bitmap.CompressFormat.PNG to "png"
            "webp" -> (if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP) to "webp"
            "jpg", "jpeg" -> Bitmap.CompressFormat.JPEG to "jpeg"
            else -> throw BridgeException("bad_args", "format: png, jpeg ou webp")
        }
    }

    /** Decodifica respeitando a orientação EXIF, reduzindo já na leitura se passar do limite pedido. */
    private fun decode(source: File, maxSide: Int): Bitmap {
        if (Build.VERSION.SDK_INT < 28) return decodeLegacy(source, maxSide)
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(source)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = false
            val w = info.size.width
            val h = info.size.height
            val scale = fit(w, h, maxSide)
            if (scale < 1.0) decoder.setTargetSize(maxOf(1, (w * scale).toInt()), maxOf(1, (h * scale).toInt()))
        }
    }

    /** Quanto reduzir para caber em [maxSide] (0 = sem limite) e no máximo de pixels. */
    private fun fit(w: Int, h: Int, maxSide: Int): Double {
        var scale = 1.0
        if (maxSide > 0 && maxOf(w, h) > maxSide) scale = maxSide.toDouble() / maxOf(w, h)
        val pixels = (w * scale) * (h * scale)
        if (pixels > MAX_PIXELS) scale *= Math.sqrt(MAX_PIXELS / pixels)
        return scale
    }

    /** Android 8: BitmapFactory com subamostragem, redução final e rotação do EXIF (como o ImageDecoder faz). */
    private fun decodeLegacy(source: File, maxSide: Int): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw BridgeException("bad_media", "Não é uma imagem reconhecida")
        val scale = fit(bounds.outWidth, bounds.outHeight, maxSide)
        val targetW = maxOf(1, (bounds.outWidth * scale).toInt())
        val targetH = maxOf(1, (bounds.outHeight * scale).toInt())
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) sample *= 2
        var bmp = BitmapFactory.decodeFile(source.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw BridgeException("bad_media", "Não foi possível decodificar a imagem")
        if (bmp.width > targetW || bmp.height > targetH) bmp = Bitmap.createScaledBitmap(bmp, targetW, targetH, true)
        val orientation = runCatching { ExifInterface(source.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
        }
        return if (m.isIdentity) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    /** MediaMetadataRetriever só vira AutoCloseable no Android 10. */
    private fun <T> retriever(block: (MediaMetadataRetriever) -> T): T {
        val r = MediaMetadataRetriever()
        try {
            return block(r)
        } finally {
            r.release()
        }
    }

    private fun transform(src: File, p: JSONObject): Bitmap {
        val resize = p.optJSONObject("resize")
        // Reduzir já na decodificação quando o alvo é bem menor (menos memória); recorte precisa do original.
        val maxSide = if (p.optJSONObject("crop") == null) resize?.optInt("maxSide", 0) ?: 0 else 0
        var bmp = decode(src, maxSide)
        p.optJSONObject("crop")?.let { c ->
            val x = c.optInt("x").coerceIn(0, bmp.width - 1)
            val y = c.optInt("y").coerceIn(0, bmp.height - 1)
            val w = c.optInt("width", bmp.width).coerceIn(1, bmp.width - x)
            val h = c.optInt("height", bmp.height).coerceIn(1, bmp.height - y)
            bmp = Bitmap.createBitmap(bmp, x, y, w, h)
        }
        val m = Matrix()
        val rotate = p.optDouble("rotate", 0.0)
        if (p.optBoolean("flipHorizontal")) m.postScale(-1f, 1f)
        if (p.optBoolean("flipVertical")) m.postScale(1f, -1f)
        if (rotate != 0.0) m.postRotate(rotate.toFloat())
        if (!m.isIdentity) bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (resize != null) {
            var w = resize.optInt("width", 0)
            var h = resize.optInt("height", 0)
            val side = resize.optInt("maxSide", 0)
            if (side > 0 && maxOf(bmp.width, bmp.height) > side) {
                val s = side.toDouble() / maxOf(bmp.width, bmp.height)
                w = (bmp.width * s).toInt(); h = (bmp.height * s).toInt()
            }
            if (w > 0 && h <= 0) h = (bmp.height.toLong() * w / bmp.width).toInt()
            if (h > 0 && w <= 0) w = (bmp.width.toLong() * h / bmp.height).toInt()
            if (w > 0 && h > 0) {
                if (w.toLong() * h > MAX_PIXELS) throw BridgeException("too_large", "Resultado grande demais")
                bmp = Bitmap.createScaledBitmap(bmp, w, h, true)
            }
        }
        if (p.optBoolean("grayscale") || p.has("brightness") || p.has("contrast") || p.has("saturation")) {
            val out = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            val cm = ColorMatrix()
            if (p.optBoolean("grayscale")) cm.setSaturation(0f) else cm.setSaturation(p.optDouble("saturation", 1.0).toFloat().coerceIn(0f, 4f))
            val contrast = p.optDouble("contrast", 1.0).toFloat().coerceIn(0f, 4f)
            val bright = p.optDouble("brightness", 0.0).toFloat().coerceIn(-255f, 255f)
            val t = 128f * (1 - contrast) + bright
            cm.postConcat(ColorMatrix(floatArrayOf(contrast, 0f, 0f, 0f, t, 0f, contrast, 0f, 0f, t, 0f, 0f, contrast, 0f, t, 0f, 0f, 0f, 1f, 0f)))
            Canvas(out).drawBitmap(bmp, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(cm) })
            bmp = out
        }
        return bmp
    }

    private fun save(bmp: Bitmap, target: File, format: String, path: String, quality: Int): JSONObject {
        val (f, name) = format(format, path)
        target.parentFile?.mkdirs()
        val finalBmp = if (name == "jpeg" && bmp.hasAlpha()) {
            Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) } }
        } else bmp
        target.outputStream().use { if (!finalBmp.compress(f, quality, it)) throw BridgeException("io_error", "Falha ao gravar a imagem") }
        return JSONObject().put("path", path).put("width", finalBmp.width).put("height", finalBmp.height).put("size", target.length()).put("format", name)
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["media.imageInfo"] = BridgeMethod { ctx, p ->
            val f = file(ctx, p)
            media {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth <= 0) throw BridgeException("bad_media", "Não é uma imagem reconhecida")
                val result = JSONObject().put("width", o.outWidth).put("height", o.outHeight).put("mime", o.outMimeType).put("size", f.length())
                runCatching {
                    val e = ExifInterface(f.path)
                    val exif = JSONObject()
                    for (tag in listOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_DATETIME, ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_F_NUMBER)) {
                        e.getAttribute(tag)?.let { exif.put(tag, it) }
                    }
                    val ll = FloatArray(2)
                    @Suppress("DEPRECATION")
                    if (e.getLatLong(ll)) exif.put("latitude", ll[0].toDouble()).put("longitude", ll[1].toDouble())
                    result.put("exif", exif)
                }
                result
            }
        }

        // Também serve para CONVERTER e para remover metadados (EXIF não é copiado).
        m["media.imageTransform"] = BridgeMethod { ctx, p ->
            val src = file(ctx, p)
            val to = p.optString("to", "")
            val target = file(ctx, p, "to")
            media {
                if (!src.isFile) throw BridgeException("not_found", "Imagem não encontrada")
                save(transform(src, p), target, p.optString("format", ""), to, p.optInt("quality", 90).coerceIn(1, 100))
            }
        }

        m["media.videoInfo"] = BridgeMethod { ctx, p ->
            val f = file(ctx, p)
            media {
                retriever { r ->
                    r.setDataSource(f.path)
                    fun meta(k: Int) = r.extractMetadata(k)
                    JSONObject()
                        .put("durationMs", meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0)
                        .put("width", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0)
                        .put("height", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0)
                        .put("rotation", meta(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0)
                        .put("bitrate", meta(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0)
                        .put("mime", meta(MediaMetadataRetriever.METADATA_KEY_MIMETYPE) ?: "")
                        .put("hasAudio", meta(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null)
                        .put("hasVideo", meta(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null)
                        .put("title", meta(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: "")
                        .put("artist", meta(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "")
                }
            }
        }

        m["media.videoFrame"] = BridgeMethod { ctx, p ->
            val f = file(ctx, p)
            val to = p.optString("to", "")
            val target = file(ctx, p, "to")
            val timeUs = p.optLong("timeMs", 0).coerceAtLeast(0) * 1000
            media {
                retriever { r ->
                    r.setDataSource(f.path)
                    // Nunca amplia: o limite é o menor entre o pedido e o próprio vídeo.
                    val native = maxOf(
                        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
                        r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
                    )
                    val side = minOf(p.optInt("maxSide", 1280).coerceIn(16, 4096), if (native > 0) native else 4096)
                    val frame = (if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, side, side)
                    else r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)?.let { full ->
                        val s = minOf(1.0, side.toDouble() / maxOf(full.width, full.height))
                        if (s < 1.0) Bitmap.createScaledBitmap(full, maxOf(1, (full.width * s).toInt()), maxOf(1, (full.height * s).toInt()), true) else full
                    }) ?: throw BridgeException("bad_media", "Não foi possível extrair um quadro")
                    save(frame, target, p.optString("format", ""), to, p.optInt("quality", 90).coerceIn(1, 100))
                }
            }
        }

        m["media.pdfInfo"] = BridgeMethod { ctx, p ->
            val f = file(ctx, p)
            media {
                pdf(f) { r -> JSONObject().put("pages", r.pageCount) }
            }
        }

        m["media.pdfPage"] = BridgeMethod { ctx, p ->
            val f = file(ctx, p)
            val to = p.optString("to", "")
            val target = file(ctx, p, "to")
            media {
                pdf(f) { r ->
                    val index = p.optInt("page", 0)
                    if (index !in 0 until r.pageCount) throw BridgeException("bad_args", "Página inexistente (0 a ${r.pageCount - 1})")
                    r.openPage(index).use { page ->
                        val width = p.optInt("width", 1080).coerceIn(16, 4096)
                        val height = (page.height.toLong() * width / page.width).toInt().coerceIn(1, 8192)
                        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        save(bmp, target, p.optString("format", ""), to, p.optInt("quality", 90).coerceIn(1, 100))
                    }
                }
            }
        }

        // Publica uma imagem, vídeo ou áudio do app na galeria do aparelho (pasta Quil).
        m["media.saveToGallery"] = BridgeMethod(QuilPermission.STORAGE_FILES) { ctx, p ->
            val f = file(ctx, p)
            LegacyStorage.ensure(ctx)
            media {
                if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                val mime = MimeTypes.forName(f.name)
                val resolver = ctx.services.context.contentResolver
                val (collection, dir) = when {
                    mime.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to "Pictures/Quil"
                    mime.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to "Movies/Quil"
                    mime.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to "Music/Quil"
                    else -> throw BridgeException("bad_media", "Só imagens, vídeos e áudios vão para a galeria")
                }
                val publicName = SafeNames.fileName(p.optString("name", "").ifEmpty { f.name })
                if (Build.VERSION.SDK_INT < 29) {
                    val saved = LegacyStorage.copyToPublic(ctx.services.context, f, dir, publicName, mime)
                    return@media JSONObject().put("saved", true).put("folder", dir).put("path", saved)
                }
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, publicName)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, dir)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, v) ?: throw BridgeException("io_error", "A galeria recusou o arquivo")
                try {
                    resolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
                    resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                JSONObject().put("saved", true).put("folder", dir)
            }
        }
    }

    private fun <T> pdf(f: File, block: (PdfRenderer) -> T): T {
        if (!f.isFile) throw BridgeException("not_found", "PDF não encontrado")
        ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            val renderer = try { PdfRenderer(fd) } catch (e: SecurityException) { throw BridgeException("bad_media", "PDF protegido por senha") }
            renderer.use { return block(it) }
        }
    }
}
