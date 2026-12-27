package com.santiovox.quilproduction.runtime

import android.content.Context
import android.content.SharedPreferences
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.MotionEvent
import android.view.SurfaceHolder
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Papel de parede animado do Quil (4.5.0): roda um fragment shader GLSL ES 1.0 dado por um app (`Quil.wallpaper.live`),
 * no formato do Shadertoy: `void mainImage(out vec4 cor, in vec2 pixel)` com `iTime`, `iResolution`, `iTouch` e
 * `iOffset`. Um só papel de parede animado por vez (o do último app que o definiu). Para de desenhar quando não está
 * visível (bateria) e limita os quadros por segundo.
 */
object LiveShader {
    const val MAX_CHARS = 64 * 1024
    private const val PREFS = "papel_animado"

    const val DEFAULT = "void mainImage(out vec4 c, in vec2 p) { vec2 uv = p / iResolution.xy; " +
        "c = vec4(0.05 + 0.05 * sin(iTime * 0.3 + uv.x * 3.0), 0.06, 0.10 + 0.08 * uv.y, 1.0); }"

    private const val VERTEX = "attribute vec2 a; void main() { gl_Position = vec4(a, 0.0, 1.0); }"

    fun fragment(user: String) = "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n" +
        "uniform float iTime; uniform vec3 iResolution; uniform vec2 iTouch; uniform float iOffset;\n#line 1\n" +
        user + "\nvoid main() { vec4 c = vec4(0.0); mainImage(c, gl_FragCoord.xy); gl_FragColor = vec4(c.rgb, 1.0); }\n"

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** {appId, shader, fps} ou null. */
    fun current(c: Context): JSONObject? = prefs(c).getString("atual", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    fun save(c: Context, appId: String, shader: String, fps: Int) {
        prefs(c).edit().putString("atual", JSONObject().put("appId", appId).put("shader", shader).put("fps", fps).toString()).apply()
    }

    fun clear(c: Context) = prefs(c).edit().remove("atual").apply()

    fun forgetApp(c: Context, appId: String) {
        if (current(c)?.optString("appId") == appId) clear(c)
    }

    /** Compila e liga o programa no contexto GL atual. Devolve o programa (>0) ou lança com a mensagem do compilador. */
    fun program(user: String): Int {
        fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(s)
                GLES20.glDeleteShader(s)
                throw IllegalArgumentException(log.trim().take(2000).ifEmpty { "erro de compilação" })
            }
            return s
        }
        val v = shader(GLES20.GL_VERTEX_SHADER, VERTEX)
        val f = shader(GLES20.GL_FRAGMENT_SHADER, fragment(user))
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, v)
        GLES20.glAttachShader(p, f)
        GLES20.glBindAttribLocation(p, 0, "a")
        GLES20.glLinkProgram(p)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        GLES20.glDeleteShader(v)
        GLES20.glDeleteShader(f)
        if (ok[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(p)
            GLES20.glDeleteProgram(p)
            throw IllegalArgumentException(log.trim().take(2000).ifEmpty { "erro ao ligar o programa" })
        }
        return p
    }

    /** EGL com uma superfície (janela) ou um pbuffer 1×1 (só para conferir a compilação). */
    class Egl(window: Any?) {
        val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val context: EGLContext
        val surface: EGLSurface

        init {
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "EGL indisponível" }
            val attrs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, if (window != null) EGL14.EGL_WINDOW_BIT else EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            check(EGL14.eglChooseConfig(display, attrs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "sem configuração EGL" }
            context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            surface = if (window != null) EGL14.eglCreateWindowSurface(display, configs[0], window, intArrayOf(EGL14.EGL_NONE), 0)
            else EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)) { "EGL não ligou a superfície" }
        }

        fun swap() = EGL14.eglSwapBuffers(display, surface)

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, surface)
            EGL14.eglDestroyContext(display, context)
            EGL14.eglTerminate(display)
        }
    }

    /** Confere se o shader compila neste aparelho (num contexto próprio, fora da tela). null = compila. */
    fun check(user: String): String? {
        val egl = runCatching { Egl(null) }.getOrElse { return null } // sem EGL aqui: o motor do papel de parede avisará
        return try {
            GLES20.glDeleteProgram(program(user))
            null
        } catch (e: IllegalArgumentException) {
            e.message
        } finally {
            egl.release()
        }
    }
}

class QuilWallpaperService : WallpaperService() {
    override fun onCreateEngine(): Engine = ShaderEngine()

    private inner class ShaderEngine : Engine(), SharedPreferences.OnSharedPreferenceChangeListener {
        private var renderer: Renderer? = null

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(true)
            LiveShader.prefs(this@QuilWallpaperService).registerOnSharedPreferenceChangeListener(this)
        }

        override fun onDestroy() {
            LiveShader.prefs(this@QuilWallpaperService).unregisterOnSharedPreferenceChangeListener(this)
            renderer?.quit()
            renderer = null
            super.onDestroy()
        }

        override fun onSurfaceCreated(holder: SurfaceHolder) {
            renderer?.quit()
            renderer = Renderer(holder, LiveShader.current(this@QuilWallpaperService)).also {
                it.visible = isVisible
                it.start()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            renderer?.resize(width, height)
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            renderer?.quit()
            renderer = null
        }

        override fun onVisibilityChanged(visible: Boolean) {
            renderer?.visible = visible
        }

        override fun onTouchEvent(event: MotionEvent) {
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) renderer?.touch(event.x, event.y)
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            renderer?.offset = xOffset
        }

        override fun onSharedPreferenceChanged(p: SharedPreferences?, key: String?) {
            // outro shader: recria o desenho na mesma superfície
            val holder = surfaceHolder ?: return
            if (renderer != null) onSurfaceCreated(holder)
        }
    }

    /** Desenha numa thread própria; dorme enquanto invisível. */
    private class Renderer(private val holder: SurfaceHolder, config: JSONObject?) : Thread("quil-papel-animado") {
        private val shader = config?.optString("shader")?.takeIf { it.isNotBlank() } ?: LiveShader.DEFAULT
        private val frameMs = 1000L / (config?.optInt("fps", 30) ?: 30).coerceIn(1, 60)
        private val lock = Object()
        @Volatile private var running = true
        @Volatile var visible = true
            set(v) { field = v; synchronized(lock) { lock.notifyAll() } }
        @Volatile var offset = 0f
        @Volatile private var w = 0
        @Volatile private var h = 0
        @Volatile private var tx = 0f
        @Volatile private var ty = 0f
        private val started = SystemClock.elapsedRealtime()

        fun resize(width: Int, height: Int) { w = width; h = height }
        fun touch(x: Float, y: Float) { tx = x; ty = y }
        fun quit() {
            running = false
            synchronized(lock) { lock.notifyAll() }
            if (currentThread() !== this) join(2_000)
        }

        override fun run() {
            val egl = runCatching { LiveShader.Egl(holder.surface) }.getOrElse { return }
            try {
                val program = try {
                    LiveShader.program(shader)
                } catch (e: IllegalArgumentException) {
                    LiveShader.program(LiveShader.DEFAULT) // shader inválido neste aparelho: o padrão, sem travar
                }
                val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                    .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).apply { position(0) }
                GLES20.glUseProgram(program)
                val uTime = GLES20.glGetUniformLocation(program, "iTime")
                val uRes = GLES20.glGetUniformLocation(program, "iResolution")
                val uTouch = GLES20.glGetUniformLocation(program, "iTouch")
                val uOffset = GLES20.glGetUniformLocation(program, "iOffset")
                GLES20.glEnableVertexAttribArray(0)
                GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad)
                while (running) {
                    if (!visible) {
                        synchronized(lock) { while (running && !visible) lock.wait(1_000) }
                        continue
                    }
                    val t0 = SystemClock.elapsedRealtime()
                    GLES20.glViewport(0, 0, w.coerceAtLeast(1), h.coerceAtLeast(1))
                    GLES20.glUniform1f(uTime, (t0 - started) / 1000f)
                    GLES20.glUniform3f(uRes, w.toFloat(), h.toFloat(), 1f)
                    GLES20.glUniform2f(uTouch, tx, h - ty)
                    GLES20.glUniform1f(uOffset, offset)
                    if (w > 0 && h > 0) GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    egl.swap()
                    val spent = SystemClock.elapsedRealtime() - t0
                    if (spent < frameMs) sleep(frameMs - spent)
                }
            } catch (_: InterruptedException) {
            } finally {
                egl.release()
            }
        }
    }
}
