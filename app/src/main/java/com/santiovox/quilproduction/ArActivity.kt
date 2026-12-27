package com.santiovox.quilproduction

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.ar.core.Anchor
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import com.santiovox.quilproduction.ui.PanelViews
import com.santiovox.quilproduction.ui.WrapRow
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.sqrt

/**
 * Régua de realidade aumentada (ARCore): o usuário marca pontos em superfícies reais e o app recebe as posições
 * (em metros, no sistema de coordenadas da sessão) e as distâncias entre pontos seguidos. A imagem da câmera não sai
 * desta tela.
 */
class ArActivity : ComponentActivity(), GLSurfaceView.Renderer {
    private var session: Session? = null
    private var installRequested = false
    private var noticeShown = false
    private lateinit var surface: GLSurfaceView
    private lateinit var overlay: Overlay
    private lateinit var status: TextView

    private val taps = ConcurrentLinkedQueue<FloatArray>()
    private val anchors = ArrayList<Anchor>() // só a thread do OpenGL mexe

    @Volatile private var undo = false
    @Volatile private var finishRequested = false
    @Volatile private var done = false
    private var viewWidth = 1
    private var viewHeight = 1
    private var geometryChanged = true
    private var texture = 0
    private var program = 0
    private val quad: FloatBuffer = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texCoords: FloatBuffer = floats(FloatArray(8))
    private val maxPoints by lazy { intent.getIntExtra(EXTRA_MAX_POINTS, 20).coerceIn(1, 100) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surface = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(this@ArActivity)
        }
        root.addView(surface, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        overlay = Overlay(this)
        root.addView(overlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        status = PanelViews.caption(this, "Iniciando a realidade aumentada…")
        root.addView(status, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(16); leftMargin = dp(16); rightMargin = dp(16) })
        val bar = WrapRow(this)
        bar.addView(PanelViews.button(this, "Cancelar", R.drawable.ic_q_fechar) { setResult(RESULT_CANCELED); finish() })
        bar.addView(PanelViews.button(this, "Marcar", R.drawable.ic_q_marcar) { taps.add(floatArrayOf(viewWidth / 2f, viewHeight / 2f)) })
        bar.addView(PanelViews.button(this, "Desfazer", R.drawable.ic_q_desfazer) { undo = true })
        bar.addView(PanelViews.button(this, "Concluir", R.drawable.ic_q_concluir, primary = true) { finishRequested = true })
        root.addView(bar, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM).apply { bottomMargin = dp(32) })
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            bar.setPadding(safe.left + dp(12), 0, safe.right + dp(12), safe.bottom)
            status.translationY = safe.top.toFloat()
            insets
        }
        overlay.setOnTouchListener(TapListener())
        setContentView(root)
    }

    private inner class TapListener : View.OnTouchListener {
        @SuppressLint("ClickableViewAccessibility") // o botão "Marcar" é a alternativa acessível
        override fun onTouch(v: View, event: MotionEvent): Boolean {
            if (event.action == MotionEvent.ACTION_UP) taps.add(floatArrayOf(event.x, event.y))
            return true
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun noticeAccepted(): Boolean {
        if (com.santiovox.quilproduction.runtime.ArNotice.accepted(this)) return true
        if (!noticeShown) { noticeShown = true; com.santiovox.quilproduction.runtime.ArNotice.show(this) { ok -> if (ok) startSession() else { setResult(RESULT_CANCELED); finish() } } }
        return false
    }

    override fun onResume() {
        super.onResume()
        if (noticeAccepted()) startSession()
    }

    private fun startSession() {
        if (session == null) {
            try {
                // Instala ou atualiza o "Google Play Services para RA" se faltar (o Google pede a confirmação).
                if (ArCoreApk.getInstance().requestInstall(this, !installRequested) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installRequested = true
                    return
                }
                val s = Session(this)
                try {
                    val config = Config(s)
                    config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                    config.focusMode = Config.FocusMode.AUTO
                    if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) config.depthMode = Config.DepthMode.AUTOMATIC
                    s.configure(config)
                } catch (e: Exception) {
                    s.close() // a sessão segura a câmera e memória nativa: sem isto, a próxima tentativa falhava
                    throw e
                }
                session = s
            } catch (e: UnavailableUserDeclinedInstallationException) {
                return fail("ar_unavailable", "A instalação do Google Play Services para RA foi recusada")
            } catch (e: Exception) {
                return fail("ar_unavailable", "Realidade aumentada indisponível: ${e.javaClass.simpleName}")
            }
        }
        try {
            session?.resume()
        } catch (e: CameraNotAvailableException) {
            session?.close()
            session = null
            return fail("camera_unavailable", "Câmera indisponível")
        }
        geometryChanged = true
        surface.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (session != null) {
            surface.onPause()
            session?.pause()
        }
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    private fun fail(code: String, message: String) {
        done = true
        setResult(RESULT_FIRST_USER, Intent().putExtra(EXTRA_ERROR, code).putExtra(EXTRA_MESSAGE, message))
        finish()
    }

    // ---------------------------------------------------------------- OpenGL (thread própria)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        fun shader(type: Int, source: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, source); GLES20.glCompileShader(it) }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, "attribute vec4 p; attribute vec2 t; varying vec2 v; void main(){ gl_Position=p; v=t; }"))
        GLES20.glAttachShader(
            program,
            shader(
                GLES20.GL_FRAGMENT_SHADER,
                "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES s; varying vec2 v; void main(){ gl_FragColor=texture2D(s,v); }",
            ),
        )
        GLES20.glLinkProgram(program)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        geometryChanged = true
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = session ?: return
        if (done) return
        val frame: Frame = try {
            if (geometryChanged) {
                @Suppress("DEPRECATION")
                s.setDisplayGeometry(windowManager.defaultDisplay.rotation, viewWidth, viewHeight)
                geometryChanged = false
            }
            s.setCameraTextureName(texture)
            s.update()
        } catch (e: Exception) {
            return
        }
        drawCamera(frame)
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        if (undo) {
            undo = false
            anchors.removeLastOrNull()?.detach()
        }
        while (true) {
            val tap = taps.poll() ?: break
            if (!tracking || anchors.size >= maxPoints) continue
            val hit = frame.hitTest(tap[0], tap[1]).firstOrNull { h ->
                when (val t = h.trackable) {
                    is Plane -> t.isPoseInPolygon(h.hitPose)
                    is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
                    is DepthPoint -> true
                    else -> false
                }
            }
            if (hit != null) anchors.add(hit.createAnchor())
        }
        val planes = s.getAllTrackables(Plane::class.java).count { it.trackingState == TrackingState.TRACKING }
        val world = anchors.map { it.pose.translation }
        val segments = world.zipWithNext { a, b -> distance(a, b) }
        publish(camera, world, segments, tracking, planes)
        if (finishRequested) {
            finishRequested = false
            done = true
            val points = JSONArray()
            world.forEach { points.put(JSONObject().put("x", it[0].toDouble()).put("y", it[1].toDouble()).put("z", it[2].toDouble())) }
            val result = JSONObject().put("points", points)
                .put("segments", JSONArray(segments.map { it.toDouble() }))
                .put("total", segments.sumOf { it.toDouble() })
                .put("planes", planes)
                .put("tracking", tracking)
            runOnUiThread {
                setResult(RESULT_OK, Intent().putExtra(EXTRA_RESULT, result.toString()))
                finish()
            }
        }
    }

    private fun drawCamera(frame: Frame) {
        if (frame.hasDisplayGeometryChanged() || !coordsReady) {
            quad.position(0)
            texCoords.position(0)
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, texCoords)
            coordsReady = true
        }
        if (frame.timestamp == 0L) return
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        val p = GLES20.glGetAttribLocation(program, "p")
        val t = GLES20.glGetAttribLocation(program, "t")
        quad.position(0)
        texCoords.position(0)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(p)
        GLES20.glDisableVertexAttribArray(t)
    }

    private var coordsReady = false

    private fun publish(camera: com.google.ar.core.Camera, world: List<FloatArray>, segments: List<Float>, tracking: Boolean, planes: Int) {
        val view = FloatArray(16)
        val projection = FloatArray(16)
        val viewProjection = FloatArray(16)
        camera.getViewMatrix(view, 0)
        camera.getProjectionMatrix(projection, 0, 0.05f, 100f)
        Matrix.multiplyMM(viewProjection, 0, projection, 0, view, 0)
        val screen = world.map { w ->
            val clip = FloatArray(4)
            Matrix.multiplyMV(clip, 0, viewProjection, 0, floatArrayOf(w[0], w[1], w[2], 1f), 0)
            if (clip[3] <= 0f) null else floatArrayOf((clip[0] / clip[3] + 1f) / 2f * viewWidth, (1f - clip[1] / clip[3]) / 2f * viewHeight)
        }
        val message = when {
            !tracking -> "Mova o aparelho devagar para a realidade aumentada se localizar"
            planes == 0 -> "Procurando superfícies… aponte para o chão ou uma mesa"
            world.isEmpty() -> "Aponte o centro para um ponto e toque em Marcar"
            else -> "${world.size} ponto(s)" + if (segments.isNotEmpty()) " · total ${length(segments.sum())}" else ""
        }
        runOnUiThread {
            status.text = message
            overlay.show(screen, segments.map { length(it) }, tracking)
        }
    }

    private fun distance(a: FloatArray, b: FloatArray): Float {
        val x = a[0] - b[0]
        val y = a[1] - b[1]
        val z = a[2] - b[2]
        return sqrt(x * x + y * y + z * z)
    }

    private fun length(meters: Float) = if (meters < 1f) "%.1f cm".format(meters * 100) else "%.2f m".format(meters)

    private class Overlay(context: Context) : View(context) {
        private var points: List<FloatArray?> = emptyList()
        private var labels: List<String> = emptyList()
        private var tracking = false
        private val density = context.resources.displayMetrics.density
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(140, 123, 255); strokeWidth = 3 * density; style = Paint.Style.STROKE }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15 * density; textAlign = Paint.Align.CENTER; setShadowLayer(6f, 0f, 0f, Color.BLACK) }

        fun show(p: List<FloatArray?>, l: List<String>, t: Boolean) {
            points = p
            labels = l
            tracking = t
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            for (i in 0 until points.size - 1) {
                val a = points[i] ?: continue
                val b = points[i + 1] ?: continue
                canvas.drawLine(a[0], a[1], b[0], b[1], line)
                labels.getOrNull(i)?.let { canvas.drawText(it, (a[0] + b[0]) / 2, (a[1] + b[1]) / 2 - 8 * density, text) }
            }
            points.filterNotNull().forEach { canvas.drawCircle(it[0], it[1], 6 * density, dot) }
            line.alpha = if (tracking) 255 else 90
            canvas.drawCircle(width / 2f, height / 2f, 14 * density, line)
        }
    }

    companion object {
        const val EXTRA_MAX_POINTS = "maxPoints"
        const val EXTRA_RESULT = "result"
        const val EXTRA_ERROR = "error"
        const val EXTRA_MESSAGE = "message"

        private fun floats(values: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(values); position(0) }
    }
}
