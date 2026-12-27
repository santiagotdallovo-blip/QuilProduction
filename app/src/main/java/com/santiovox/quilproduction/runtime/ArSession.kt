package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.LightEstimate
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/** Matriz 4×4 em JSON, por colunas (como o WebGL espera), com precisão de décimo de milímetro. */
internal fun matrixJson(m: FloatArray): JSONArray = JSONArray().apply { m.forEach { put(Math.round(it * 1e5) / 1e5) } }

/** De onde vêm as poses e a imagem: o ARCore, ou uma fonte de teste. Tudo roda na thread do OpenGL, menos [resume], [pause] e [close]. */
interface ArSource : Closeable {
    val name: String
    fun created()
    fun geometry(rotation: Int, width: Int, height: Int)
    /** Avança um quadro e desenha a câmera no fundo. null = ainda sem quadro. */
    fun frame(): JSONObject?
    /** Superfícies reais sob um ponto da tela (pixels), da mais próxima para a mais distante. */
    fun hit(x: Float, y: Float, anchor: Boolean): JSONArray
    fun dropAnchor(id: String)
    fun resume()
    fun pause()
}

/**
 * Sessão de realidade aumentada ATRÁS da página (V5 M-19): a câmera é desenhada numa camada nativa por baixo do WebView, que fica transparente, e a
 * página recebe a pose, a projeção, a luz e as superfícies de cada quadro. O app desenha por cima com o que quiser (three.js, WebGL, HTML) e nunca
 * recebe a imagem da câmera sem pedir a foto.
 */
class ArLayer(private val activity: ComponentActivity, private val holder: FrameLayout, private val page: android.webkit.WebView, private val source: ArSource, private val emit: (String, JSONObject) -> Unit) : Closeable, GLSurfaceView.Renderer {
    private val main = Handler(Looper.getMainLooper())
    private val jobs = ConcurrentLinkedQueue<() -> Unit>()
    /** Pontos da tela (0 a 1) que a página pediu para medir a cada quadro. */
    val watched = ConcurrentHashMap<String, FloatArray>()
    private val closed = AtomicBoolean()
    private var surface: GLSurfaceView? = null
    private var width = 1
    private var height = 1
    private var failures = 0
    private val lifecycle = LifecycleEventObserver { _, e ->
        if (e == Lifecycle.Event.ON_RESUME) start() else if (e == Lifecycle.Event.ON_PAUSE) stop()
    }

    /** Só na thread principal. */
    fun open() {
        surface = GLSurfaceView(activity).apply {
            setEGLContextClientVersion(2)
            preserveEGLContextOnPause = true
            setRenderer(this@ArLayer)
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        holder.addView(surface, 0, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        PageCanvas.hide(page)
        activity.lifecycle.addObserver(lifecycle) // já em RESUMED: o Android repete o ON_RESUME para quem chega
    }

    private var running = false
    private fun start() {
        if (running || closed.get()) return
        try { source.resume() } catch (e: Exception) { return emit("ar.error", JSONObject().put("code", "camera_unavailable").put("message", "Câmera indisponível (${e.javaClass.simpleName})")) }
        running = true
        surface?.onResume()
    }

    private fun stop() {
        if (!running) return
        running = false
        surface?.onPause() // primeiro a thread do OpenGL para, depois a sessão: a ordem que o ARCore exige
        source.pause()
    }

    /** Roda [work] na thread do OpenGL no próximo quadro. */
    suspend fun <T> onGl(work: (Int, Int) -> T): T {
        if (closed.get()) throw BridgeException("bad_handle", "A sessão de realidade aumentada já foi fechada")
        val d = CompletableDeferred<Result<T>>()
        jobs.add { d.complete(runCatching { work(width, height) }) }
        return (kotlinx.coroutines.withTimeoutOrNull(5_000) { d.await() } ?: throw BridgeException("timeout", "A câmera não respondeu a tempo")).getOrThrow()
    }

    fun hit(x: Float, y: Float, anchor: Boolean): JSONArray = source.hit(x * width, y * height, anchor)
    fun drop(id: String) = source.dropAnchor(id)

    /** Foto só do fundo (a câmera), já no enquadramento da tela. */
    fun photo(): JSONObject {
        val b = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
        GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, b)
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(b) }
        val up = Bitmap.createBitmap(bmp, 0, 0, width, height, android.graphics.Matrix().apply { preScale(1f, -1f) }, false)
        val out = ByteArrayOutputStream()
        up.compress(Bitmap.CompressFormat.JPEG, 90, out)
        return JSONObject().put("width", width).put("height", height).put("jpeg", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) = source.created()

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width; this.height = height
        GLES20.glViewport(0, 0, width, height)
        @Suppress("DEPRECATION")
        source.geometry(activity.windowManager.defaultDisplay.rotation, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        if (closed.get()) return
        val f = try {
            source.frame().also { failures = 0 }
        } catch (e: Exception) {
            if (++failures == 60) emit("ar.error", JSONObject().put("code", "camera_error").put("message", "A câmera parou de responder (${e.javaClass.simpleName})"))
            null
        }
        while (true) (jobs.poll() ?: break)()
        if (f == null) return
        if (watched.isNotEmpty()) f.put("h", JSONObject().apply { watched.forEach { (k, p) -> put(k, runCatching { hit(p[0], p[1], false) }.getOrDefault(JSONArray())) } })
        emit("ar.frame", f)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val work = {
            activity.lifecycle.removeObserver(lifecycle)
            runCatching { stop() }
            surface?.let { holder.removeView(it) }
            surface = null
            PageCanvas.show(page)
            emit("ar.closed", JSONObject())
            Thread({ runCatching { source.close() } }, "quil-ra-fecha").start() // fechar o ARCore pode levar centenas de ms
        }
        if (Looper.myLooper() == Looper.getMainLooper()) work() else main.post { work() }
    }
}

/** ARCore de verdade. */
class ArCoreSource(activity: Activity, depth: Boolean) : ArSource {
    override val name = "arcore"
    private val session = Session(activity)
    val depthOn: Boolean
    private var texture = 0
    private var program = 0
    private var coordsReady = false
    private val quad = floats(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val texCoords = floats(FloatArray(8))
    private val anchors = LinkedHashMap<String, Anchor>()
    private var next = 0
    private var last: Frame? = null
    private var planesSent = 0L

    init {
        try {
            val c = Config(session)
            c.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
            c.focusMode = Config.FocusMode.AUTO
            c.lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
            depthOn = depth && session.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
            if (depthOn) c.depthMode = Config.DepthMode.AUTOMATIC
            session.configure(c)
        } catch (e: Exception) {
            session.close() // a sessão segura a câmera e memória nativa
            throw e
        }
    }

    override fun created() {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, texture)
        for ((k, v) in listOf(GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE)) GLES20.glTexParameteri(target, k, v)
        fun shader(type: Int, code: String) = GLES20.glCreateShader(type).also { GLES20.glShaderSource(it, code); GLES20.glCompileShader(it) }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, "attribute vec4 p; attribute vec2 t; varying vec2 v; void main(){ gl_Position=p; v=t; }"))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision mediump float; uniform samplerExternalOES s; varying vec2 v; void main(){ gl_FragColor=texture2D(s,v); }"))
        GLES20.glLinkProgram(program)
        session.setCameraTextureName(texture)
    }

    override fun geometry(rotation: Int, width: Int, height: Int) { session.setDisplayGeometry(rotation, width, height); coordsReady = false }

    override fun frame(): JSONObject? {
        val f = session.update()
        last = f
        if (f.timestamp == 0L) return null
        draw(f)
        val cam = f.camera
        val tracking = cam.trackingState == TrackingState.TRACKING
        val out = JSONObject().put("t", f.timestamp / 1_000_000).put("k", tracking)
        if (!tracking) return out.put("why", cam.trackingFailureReason.name.lowercase())
        val m = FloatArray(16)
        cam.getViewMatrix(m, 0); out.put("v", matrixJson(m))
        cam.getProjectionMatrix(m, 0, 0.05f, 100f); out.put("p", matrixJson(m))
        f.lightEstimate.takeIf { it.state == LightEstimate.State.VALID }?.let { l ->
            val c = FloatArray(4); l.getColorCorrection(c, 0)
            out.put("l", JSONArray().apply { c.forEach { put(Math.round(it * 1e3) / 1e3) } })
        }
        if (anchors.isNotEmpty()) out.put("a", JSONObject().apply { anchors.forEach { (id, a) -> if (a.trackingState == TrackingState.TRACKING) { a.pose.toMatrix(m, 0); put(id, matrixJson(m)) } } })
        val now = System.nanoTime()
        if (now - planesSent > 300_000_000L) { planesSent = now; out.put("s", planes()) } // as superfícies mudam devagar: 3 vezes por segundo bastam
        return out
    }

    private fun planes() = JSONArray().apply {
        val m = FloatArray(16)
        session.getAllTrackables(Plane::class.java).filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null }.forEach { p ->
            p.centerPose.toMatrix(m, 0)
            val b = p.polygon
            put(JSONObject().put("id", System.identityHashCode(p).toString(36)).put("kind", when (p.type) { Plane.Type.HORIZONTAL_UPWARD_FACING -> "floor"; Plane.Type.HORIZONTAL_DOWNWARD_FACING -> "ceiling"; else -> "wall" })
                .put("matrix", matrixJson(m)).put("width", p.extentX.toDouble()).put("depth", p.extentZ.toDouble())
                .put("polygon", JSONArray().apply { b.rewind(); while (b.hasRemaining()) put(Math.round(b.get() * 1e3) / 1e3) }))
        }
    }

    override fun hit(x: Float, y: Float, anchor: Boolean): JSONArray {
        val f = last ?: return JSONArray()
        val out = JSONArray()
        val m = FloatArray(16)
        fun kind(h: HitResult): String? = when (val t = h.trackable) {
            is Plane -> if (t.isPoseInPolygon(h.hitPose) && t.trackingState == TrackingState.TRACKING) (when (t.type) { Plane.Type.HORIZONTAL_UPWARD_FACING -> "floor"; Plane.Type.HORIZONTAL_DOWNWARD_FACING -> "ceiling"; else -> "wall" }) else null
            is DepthPoint -> "depth"
            is Point -> if (t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL) "point" else null
            else -> null
        }
        for (h in f.hitTest(x, y)) {
            val k = kind(h) ?: continue
            h.hitPose.toMatrix(m, 0)
            val j = JSONObject().put("kind", k).put("distance", Math.round(h.distance * 1e3) / 1e3).put("matrix", matrixJson(m))
            if (anchor) { if (anchors.size >= 100) throw BridgeException("limit_reached", "Até 100 âncoras por sessão"); val id = "a${++next}"; anchors[id] = h.createAnchor(); j.put("anchor", id) }
            out.put(j)
            if (anchor || out.length() >= 4) break
        }
        return out
    }

    override fun dropAnchor(id: String) { anchors.remove(id)?.detach() }
    override fun resume() = session.resume()
    override fun pause() = session.pause()
    override fun close() = session.close()

    private fun draw(f: Frame) {
        if (f.hasDisplayGeometryChanged() || !coordsReady) {
            quad.position(0); texCoords.position(0)
            f.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, texCoords)
            coordsReady = true
        }
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        val p = GLES20.glGetAttribLocation(program, "p")
        val t = GLES20.glGetAttribLocation(program, "t")
        quad.position(0); texCoords.position(0)
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, texCoords)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(p); GLES20.glDisableVertexAttribArray(t)
    }

    companion object {
        private fun floats(values: FloatArray): FloatBuffer = ByteBuffer.allocateDirect(values.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(values); position(0) }
    }
}
