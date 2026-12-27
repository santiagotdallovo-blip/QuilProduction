package com.santiovox.quilproduction

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.santiovox.quilproduction.runtime.Barcodes
import com.santiovox.quilproduction.ui.PanelViews
import com.santiovox.quilproduction.ui.PanelViews.label
import com.santiovox.quilproduction.ui.WrapRow
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors

/**
 * Tela de câmera do Quil (CameraX): foto, vídeo ou leitura de códigos. Aberta só pelo próprio Quil, que passa o
 * arquivo de destino (dentro da pasta do app que pediu) e recebe o resultado.
 */
class CameraActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var status: TextView
    private lateinit var action: Button
    private var capture: ImageCapture? = null
    private var video: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var provider: ProcessCameraProvider? = null
    private var done = false

    @Volatile
    private var frames = 0
    private val analyzer = Executors.newSingleThreadExecutor()

    private val mode by lazy { intent.getStringExtra(EXTRA_MODE) ?: "photo" }
    private val output by lazy { intent.getStringExtra(EXTRA_OUTPUT)?.let { File(it) } }
    private var front = false

    private val guide = com.santiovox.quilproduction.window.GuideGesture { HubActivity.open(this) }

    @android.annotation.SuppressLint("RestrictedApi") // Activity.dispatchKeyEvent é público; a restrição é da sobrescrita do androidx
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        guide.onKey(event) || com.santiovox.quilproduction.window.GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        front = intent.getStringExtra(EXTRA_LENS) == "front"
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        preview = PreviewView(this)
        root.addView(preview, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = PanelViews.caption(this, intent.getStringExtra(EXTRA_TITLE) ?: "")
        status.visibility = if (status.text.isEmpty()) View.GONE else View.VISIBLE
        root.addView(status, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(16); leftMargin = dp(16); rightMargin = dp(16) })
        val bar = WrapRow(this)
        bar.addView(PanelViews.button(this, "Cancelar", R.drawable.ic_q_fechar) { finishCancelled() })
        action = PanelViews.button(this, if (mode == "video") "Gravar" else "Fotografar", if (mode == "video") R.drawable.ic_q_video else R.drawable.ic_q_camera, primary = true) { onAction() }
        if (mode != "scan") bar.addView(action)
        bar.addView(PanelViews.button(this, "Virar", R.drawable.ic_q_virar) { if (recording == null) { front = !front; bind() } })
        val barParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = dp(32) }
        root.addView(bar, barParams)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            bar.setPadding(safe.left + dp(12), 0, safe.right + dp(12), safe.bottom)
            status.translationY = safe.top.toFloat()
            insets
        }
        setContentView(root)
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            provider = runCatching { future.get() }.getOrNull()
            if (provider == null) finishError("camera_unavailable", "Câmera indisponível") else bind()
        }, ContextCompat.getMainExecutor(this))
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun bind() {
        val p = provider ?: return
        var selector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
        if (runCatching { p.hasCamera(selector) }.getOrDefault(false).not()) {
            selector = if (front) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
        }
        val view = Preview.Builder().build().also { it.surfaceProvider = preview.surfaceProvider }
        try {
            p.unbindAll()
            val camera = when (mode) {
                "video" -> {
                    val recorder = Recorder.Builder()
                        .setQualitySelector(QualitySelector.from(Quality.HD, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD)))
                        .build()
                    video = VideoCapture.withOutput(recorder)
                    p.bindToLifecycle(this, selector, view, video!!)
                }
                "scan" -> {
                    val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                    val formats = Barcodes.formats(intent.getStringExtra(EXTRA_FORMATS)?.let { JSONArray(it) })
                    analysis.setAnalyzer(analyzer) { image -> analyze(image, formats) }
                    p.bindToLifecycle(this, selector, view, analysis)
                }
                else -> {
                    val flash = when (intent.getStringExtra(EXTRA_FLASH)) { "on" -> ImageCapture.FLASH_MODE_ON; "auto" -> ImageCapture.FLASH_MODE_AUTO; else -> ImageCapture.FLASH_MODE_OFF }
                    capture = ImageCapture.Builder().setFlashMode(flash).build()
                    p.bindToLifecycle(this, selector, view, capture!!)
                }
            }
            camera.cameraControl.setLinearZoom(intent.getFloatExtra(EXTRA_ZOOM, 0f).coerceIn(0f, 1f))
        } catch (e: Exception) {
            finishError("camera_unavailable", "Não foi possível abrir a câmera: ${e.message?.take(120)}")
        }
    }

    private fun analyze(image: ImageProxy, formats: List<com.google.zxing.BarcodeFormat>) {
        image.use {
            if (done) return
            val plane = it.planes[0]
            frames++
            val found = Barcodes.decodeFrame(plane.buffer, plane.rowStride, it.width, it.height, it.imageInfo.rotationDegrees, formats)
            if (found != null) {
                done = true
                runOnUiThread {
                    setResult(RESULT_OK, Intent().putExtra(EXTRA_TEXT, found.first).putExtra(EXTRA_FORMAT, Barcodes.name(found.second)))
                    finish()
                }
            }
        }
    }

    @SuppressLint("MissingPermission") // o Quil só abre esta tela com as permissões já concedidas
    private fun onAction() {
        val file = output ?: return finishError("bad_path", "Sem destino")
        file.parentFile?.mkdirs()
        if (mode == "photo") {
            val c = capture ?: return
            action.isEnabled = false
            c.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                    done = true
                    setResult(RESULT_OK, Intent())
                    finish()
                }

                override fun onError(exception: ImageCaptureException) = finishError("camera_error", exception.message ?: "Falha ao fotografar")
            })
            return
        }
        recording?.let { it.stop(); return }
        val v = video ?: return
        val max = intent.getLongExtra(EXTRA_MAX_MS, 60_000)
        val options = FileOutputOptions.Builder(file).setDurationLimitMillis(max).build()
        var pending = v.output.prepareRecording(this, options)
        if (intent.getBooleanExtra(EXTRA_AUDIO, false)) pending = pending.withAudioEnabled()
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            if (event is VideoRecordEvent.Status) { status.visibility = View.VISIBLE; status.text = "Gravando ${event.recordingStats.recordedDurationNanos / 1_000_000_000}s" }
            if (event is VideoRecordEvent.Finalize) {
                recording = null
                val ok = !event.hasError() || event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED
                if (ok && file.length() > 0) {
                    done = true
                    setResult(RESULT_OK, Intent())
                    finish()
                } else finishError("camera_error", "A gravação falhou (código ${event.error})")
            }
        }
        action.label("Parar", R.drawable.ic_q_parar)
    }

    private fun finishError(code: String, message: String) {
        setResult(RESULT_FIRST_USER, Intent().putExtra(EXTRA_ERROR, code).putExtra(EXTRA_TEXT, message))
        finish()
    }

    private fun finishCancelled() {
        recording?.close()
        output?.delete()
        setResult(RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        if (mode == "scan") android.util.Log.i("QuilCamera", "leitor: $frames quadro(s) analisado(s)")
        recording?.close()
        provider?.unbindAll()
        analyzer.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_OUTPUT = "output"
        const val EXTRA_LENS = "lens"
        const val EXTRA_FLASH = "flash"
        const val EXTRA_ZOOM = "zoom"
        const val EXTRA_AUDIO = "audio"
        const val EXTRA_MAX_MS = "maxMs"
        const val EXTRA_FORMATS = "formats"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TEXT = "text"
        const val EXTRA_FORMAT = "format"
        const val EXTRA_ERROR = "error"
    }
}
