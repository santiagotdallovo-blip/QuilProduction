package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.opengl.GLES30
import android.opengl.GLES31
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Vulkan Compute (cpp/quil_vk.c). Só o processo isolado da GPU carrega esta biblioteca. */
internal object VulkanNative {
    init { System.loadLibrary("quilvk") }
    @JvmStatic external fun info(): String
    @JvmStatic external fun compile(source: String, errorOut: Array<String?>): ByteArray?
    @JvmStatic external fun run(spirv: ByteArray, inputs: Array<ByteArray?>, sizes: IntArray, outputs: Array<ByteArray?>, groups: IntArray, push: ByteArray?, timeoutMs: Long): String
}

/**
 * OpenCL do fabricante e NNAPI (cpp/quil_accel.c), por dlopen: aparelho sem OpenCL ou Android antigo só responde
 * "indisponível". Também só no processo isolado da GPU, porque drivers de fabricante podem travar ou derrubar o processo.
 */
internal object AccelNative {
    init { System.loadLibrary("quilaccel") }
    @JvmStatic external fun openclInfo(): String
    @JvmStatic external fun openclRun(source: String, kernel: String, kinds: IntArray, inputs: Array<ByteArray?>, sizes: IntArray, scalars: DoubleArray,
                                      outputs: Array<ByteArray?>, global: LongArray, local: LongArray?): String
    @JvmStatic external fun nnapiProbe(): String
}

internal object GpuProtocol {
    const val INFO = 1
    const val RUN = 2
    const val VK_INFO = 3
    const val VK_RUN = 4
    const val CL_INFO = 5
    const val CL_RUN = 6
    const val NN_PROBE = 7
    const val ORT_INFO = 8
    const val MAX_CL_ARGS = 16
    const val MAX_SPIRV_BYTES = 4 * 1024 * 1024
    const val REPLY = 10
    const val MAX_SHADER_CHARS = 64 * 1024
    const val MAX_BUFFERS = 8
    const val MAX_BYTES = 128 * 1024 * 1024
}

/**
 * Compute shaders (OpenGL ES 3.1) do app num processo ISOLADO: um shader que trave ou derrube o driver da GPU
 * derruba só este processo. Dados entram e saem por descritores de arquivo.
 */
open class GpuSandboxService : Service() {
    private val thread = HandlerThread("gpu").apply { start() }
    private var ready = false
    private var maxGroups = IntArray(3)
    private val handler by lazy {
        object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val data = msg.data
                data.classLoader = ParcelFileDescriptor::class.java.classLoader
                val out = Bundle()
                var killAfterReply = false
                try {
                    @Suppress("DEPRECATION")
                    val json = when (msg.what) {
                        GpuProtocol.INFO -> info()
                        GpuProtocol.VK_INFO -> JSONObject(VulkanNative.info())
                        GpuProtocol.VK_RUN -> vulkanRun(JSONObject(data.getString("request")!!), data.getParcelable("in")!!, data.getParcelable("out")!!)
                        GpuProtocol.CL_INFO -> JSONObject(AccelNative.openclInfo())
                        GpuProtocol.CL_RUN -> openclRun(JSONObject(data.getString("request")!!), data.getParcelable("in")!!, data.getParcelable("out")!!)
                        GpuProtocol.NN_PROBE -> JSONObject(AccelNative.nnapiProbe())
                        else -> run(JSONObject(data.getString("request")!!), data.getParcelable("in")!!, data.getParcelable("out")!!)
                    }
                    out.putString("json", json.toString())
                } catch (e: Unsupported) {
                    out.putString("unsupported", e.message)
                } catch (e: GpuTimeout) {
                    out.putString("timeout", "A GPU passou do tempo limite; o processo isolado foi encerrado")
                    killAfterReply = true
                } catch (e: Throwable) {
                    out.putString("error", e.message?.take(2000) ?: e.javaClass.simpleName)
                }
                val m = Message.obtain(null, GpuProtocol.REPLY)
                m.data = out
                runCatching { reply.send(m) }
                // trabalho ainda na GPU: só o fim do processo libera com segurança (o driver recolhe o contexto)
                if (killAfterReply) android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }
    private val messenger by lazy { Messenger(handler) }

    private class Unsupported(message: String) : RuntimeException(message)
    private class GpuTimeout : RuntimeException("timeout")

    /** SPIR-V compilado por SHA-256 do GLSL (só a thread "gpu" usa); os 32 mais recentes. */
    private val spirvCache = object : LinkedHashMap<String, ByteArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > 32
    }

    private fun ensureContext() {
        if (ready) return
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) throw Unsupported("sem EGL neste aparelho")
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val attributes = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] == 0) throw Unsupported("sem OpenGL ES 3")
        val ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (ctx == EGL14.EGL_NO_CONTEXT) throw Unsupported("não foi possível criar o contexto OpenGL ES 3")
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) throw Unsupported("não foi possível ativar o contexto OpenGL ES")
        val major = IntArray(1)
        val minor = IntArray(1)
        GLES20.glGetIntegerv(GLES30.GL_MAJOR_VERSION, major, 0)
        GLES20.glGetIntegerv(GLES30.GL_MINOR_VERSION, minor, 0)
        if (major[0] * 10 + minor[0] < 31) throw Unsupported("compute shader exige OpenGL ES 3.1; este aparelho tem ${major[0]}.${minor[0]}")
        for (i in 0 until 3) GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_COUNT, i, maxGroups, i)
        ready = true
    }

    private fun integer(name: Int): Int = IntArray(1).also { GLES20.glGetIntegerv(name, it, 0) }[0]

    private fun info(): JSONObject {
        ensureContext()
        val sizes = IntArray(3).also { a -> for (i in 0 until 3) GLES31.glGetIntegeri_v(GLES31.GL_MAX_COMPUTE_WORK_GROUP_SIZE, i, a, i) }
        return JSONObject()
            .put("api", "OpenGL ES compute")
            .put("renderer", GLES20.glGetString(GLES20.GL_RENDERER))
            .put("vendor", GLES20.glGetString(GLES20.GL_VENDOR))
            .put("version", GLES20.glGetString(GLES20.GL_VERSION))
            .put("extensions", JSONArray(GLES20.glGetString(GLES20.GL_EXTENSIONS).orEmpty().split(' ').filter { it.isNotBlank() }))
            .put("maxWorkGroupCount", JSONArray(maxGroups.toList()))
            .put("maxWorkGroupSize", JSONArray(sizes.toList()))
            .put("maxInvocations", integer(GLES31.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS))
            .put("maxStorageBufferBindings", integer(GLES31.GL_MAX_COMBINED_SHADER_STORAGE_BLOCKS))
            .put("maxStorageBlockBytes", integer(GLES31.GL_MAX_SHADER_STORAGE_BLOCK_SIZE))
    }

    private fun check(step: String) {
        val e = GLES20.glGetError()
        if (e != GLES20.GL_NO_ERROR) error("erro OpenGL 0x${Integer.toHexString(e)} em $step")
    }

    private fun run(request: JSONObject, input: ParcelFileDescriptor, output: ParcelFileDescriptor): JSONObject {
        ensureContext()
        val dispatch = request.getJSONArray("dispatch").let { a -> IntArray(3) { if (it < a.length()) a.getInt(it) else 1 } }
        for (i in 0 until 3) require(dispatch[i] in 1..maxGroups[i]) { "dispatch[$i] precisa estar entre 1 e ${maxGroups[i]}" }
        val shader = GLES20.glCreateShader(GLES31.GL_COMPUTE_SHADER)
        val program = GLES20.glCreateProgram()
        val specs = request.getJSONArray("buffers")
        val ids = IntArray(specs.length())
        try {
            val compileStart = System.nanoTime()
            GLES20.glShaderSource(shader, request.getString("shader"))
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) error("shader não compilou: " + GLES20.glGetShaderInfoLog(shader))
            GLES20.glAttachShader(program, shader)
            GLES20.glLinkProgram(program)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) error("programa não ligou: " + GLES20.glGetProgramInfoLog(program))
            val compileNanos = System.nanoTime() - compileStart
            GLES20.glGenBuffers(ids.size, ids, 0)
            DataInputStream(FileInputStream(input.fileDescriptor)).use { data ->
                for (i in ids.indices) {
                    val spec = specs.getJSONObject(i)
                    val size = spec.getInt("size")
                    val buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
                    if (spec.getBoolean("hasData")) {
                        val bytes = ByteArray(size)
                        data.readFully(bytes)
                        buffer.put(bytes).flip()
                    }
                    GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ids[i])
                    GLES20.glBufferData(GLES31.GL_SHADER_STORAGE_BUFFER, size, buffer, GLES30.GL_STATIC_COPY)
                    GLES30.glBindBufferBase(GLES31.GL_SHADER_STORAGE_BUFFER, spec.getInt("binding"), ids[i])
                    check("criar buffer ${spec.getInt("binding")}")
                }
            }
            val started = System.nanoTime()
            GLES20.glUseProgram(program)
            GLES31.glDispatchCompute(dispatch[0], dispatch[1], dispatch[2])
            GLES31.glMemoryBarrier(GLES31.GL_BUFFER_UPDATE_BARRIER_BIT)
            GLES20.glFinish()
            check("executar")
            val computeNanos = System.nanoTime() - started
            val results = JSONArray()
            FileOutputStream(output.fileDescriptor).use { out ->
                var offset = 0
                for (i in ids.indices) {
                    val spec = specs.getJSONObject(i)
                    if (!spec.getBoolean("read")) continue
                    val size = spec.getInt("size")
                    GLES20.glBindBuffer(GLES31.GL_SHADER_STORAGE_BUFFER, ids[i])
                    val mapped = GLES30.glMapBufferRange(GLES31.GL_SHADER_STORAGE_BUFFER, 0, size, GLES30.GL_MAP_READ_BIT) as? ByteBuffer
                        ?: error("não foi possível ler o buffer ${spec.getInt("binding")}")
                    val bytes = ByteArray(size).also { mapped.get(it) }
                    GLES30.glUnmapBuffer(GLES31.GL_SHADER_STORAGE_BUFFER)
                    out.write(bytes)
                    results.put(JSONObject().put("binding", spec.getInt("binding")).put("offset", offset).put("size", size))
                    offset += size
                }
            }
            return JSONObject().put("outputs", results).put("compileMs", compileNanos / 1e6).put("computeMs", computeNanos / 1e6)
                .put("renderer", GLES20.glGetString(GLES20.GL_RENDERER))
        } finally {
            GLES20.glDeleteBuffers(ids.size, ids, 0)
            GLES20.glDeleteProgram(program)
            GLES20.glDeleteShader(shader)
            input.close()
            output.close()
            GLES20.glGetError()
        }
    }

    /**
     * Vulkan: o arquivo de entrada traz [SPIR-V ou GLSL][dados dos buffers]; a resposta grava os buffers lidos no de saída.
     * GLSL é compilado aqui (shaderc), no mesmo processo isolado.
     */
    private fun vulkanRun(request: JSONObject, input: ParcelFileDescriptor, output: ParcelFileDescriptor): JSONObject {
        try {
            val specs = request.getJSONArray("buffers")
            val n = specs.length()
            val sizes = IntArray(n) { specs.getJSONObject(it).getInt("size") }
            val inputs = arrayOfNulls<ByteArray>(n)
            var spirv: ByteArray
            var compileMs: Double? = null
            DataInputStream(FileInputStream(input.fileDescriptor)).use { d ->
                val code = ByteArray(request.getInt("codeBytes")).also { d.readFully(it) }
                if (request.optString("codeType") == "glsl") {
                    // mesmo GLSL de novo (laços, benchmarks): reaproveita o SPIR-V já compilado neste processo
                    val key = java.security.MessageDigest.getInstance("SHA-256").digest(code).joinToString("") { "%02x".format(it) }
                    val cached = spirvCache[key]
                    if (cached != null) spirv = cached else {
                        val err = arrayOfNulls<String>(1)
                        val t = System.nanoTime()
                        spirv = VulkanNative.compile(String(code, Charsets.UTF_8), err) ?: throw IllegalArgumentException("GLSL não compilou: " + (err[0] ?: "?"))
                        compileMs = (System.nanoTime() - t) / 1e6
                        spirvCache[key] = spirv
                    }
                } else spirv = code
                for (i in 0 until n) if (specs.getJSONObject(i).getBoolean("hasData")) inputs[i] = ByteArray(sizes[i]).also { d.readFully(it) }
            }
            val outputs = arrayOfNulls<ByteArray>(n)
            for (i in 0 until n) if (specs.getJSONObject(i).getBoolean("read")) outputs[i] = ByteArray(sizes[i])
            val groups = request.getJSONArray("dispatch").let { a -> IntArray(3) { if (it < a.length()) a.getInt(it) else 1 } }
            val push = request.optString("push", "").takeIf { it.isNotEmpty() }?.let { java.util.Base64.getDecoder().decode(it) }
            val res = JSONObject(VulkanNative.run(spirv, inputs, sizes, outputs, groups, push, request.optLong("timeout", 30_000)))
            if (res.optBoolean("timeout")) throw GpuTimeout()
            res.optString("unsupported").takeIf { it.isNotEmpty() }?.let { throw Unsupported(it) }
            res.optString("error").takeIf { it.isNotEmpty() }?.let { error("Vulkan: $it (VkResult ${res.optInt("vkResult")})") }
            val results = JSONArray()
            FileOutputStream(output.fileDescriptor).use { out ->
                var offset = 0
                for (i in 0 until n) {
                    val o = outputs[i] ?: continue
                    out.write(o)
                    results.put(JSONObject().put("binding", i).put("offset", offset).put("size", o.size))
                    offset += o.size
                }
            }
            return res.put("outputs", results).put("compileMs", compileMs ?: JSONObject.NULL).put("spirvBytes", spirv.size)
        } finally {
            input.close()
            output.close()
        }
    }

    /** OpenCL: argumentos na ordem do kernel; os dados dos buffers chegam pelo descritor de entrada, na mesma ordem. */
    private fun openclRun(request: JSONObject, input: ParcelFileDescriptor, output: ParcelFileDescriptor): JSONObject {
        try {
            val args = request.getJSONArray("args")
            val n = args.length()
            val kinds = IntArray(n)
            val sizes = IntArray(n)
            val scalars = DoubleArray(n)
            val inputs = arrayOfNulls<ByteArray>(n)
            val outputs = arrayOfNulls<ByteArray>(n)
            DataInputStream(FileInputStream(input.fileDescriptor)).use { d ->
                for (i in 0 until n) {
                    val a = args.getJSONObject(i)
                    when (a.getString("kind")) {
                        "buffer" -> {
                            kinds[i] = 0
                            sizes[i] = a.getInt("size")
                            if (a.getBoolean("hasData")) inputs[i] = ByteArray(sizes[i]).also { d.readFully(it) }
                            if (a.getBoolean("read")) outputs[i] = ByteArray(sizes[i])
                        }
                        "int" -> { kinds[i] = 1; scalars[i] = a.getDouble("value") }
                        else -> { kinds[i] = 2; scalars[i] = a.getDouble("value") }
                    }
                }
            }
            fun dims(a: JSONArray?) = a?.let { LongArray(3) { i -> if (i < a.length()) a.getLong(i) else 1L } }
            val res = JSONObject(AccelNative.openclRun(request.getString("source"), request.getString("kernel"), kinds, inputs, sizes, scalars, outputs,
                dims(request.getJSONArray("global"))!!, dims(request.optJSONArray("local"))))
            res.optString("unsupported").takeIf { it.isNotEmpty() }?.let { throw Unsupported(it) }
            if (res.has("error")) {
                val log = res.optString("log").takeIf { it.isNotEmpty() && it != "null" }
                error("OpenCL: ${res.getString("error")} (cl_int ${res.optInt("clError")})" + (log?.let { "\n$it" } ?: ""))
            }
            val results = JSONArray()
            FileOutputStream(output.fileDescriptor).use { out ->
                var offset = 0
                for (i in 0 until n) {
                    val o = outputs[i] ?: continue
                    out.write(o)
                    results.put(JSONObject().put("binding", i).put("offset", offset).put("size", o.size))
                    offset += o.size
                }
            }
            return res.put("outputs", results)
        } finally {
            input.close()
            output.close()
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

/** Lado do Quil: processo isolado da GPU deste app. Fechar encerra o processo. */
class GpuSession(private val context: Context, instance: String) : Closeable {
    private val connected = CompletableDeferred<Messenger>()
    private val lock = Mutex()
    private var pending: CompletableDeferred<Bundle>? = null
    private var binding: IsolatedBinding? = null

    @Volatile
    var dead = false
        private set

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            pending?.complete(msg.data)
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            connected.complete(Messenger(binder))
        }

        override fun onServiceDisconnected(name: ComponentName?) = fail()
        override fun onBindingDied(name: ComponentName?) = fail()
        override fun onNullBinding(name: ComponentName?) = fail()
    }

    private fun fail() {
        dead = true
        val e = BridgeException("sandbox_error", "O processo da GPU terminou (shader inválido, memória ou driver)")
        connected.completeExceptionally(e)
        pending?.completeExceptionally(e)
    }

    init {
        binding = IsolatedBinding.bind(context, listOf(GpuSandboxService::class.java, GpuSandboxSlot2::class.java), instance, connection)
            ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
    }

    suspend fun request(what: Int, data: Bundle, timeoutMs: Long): JSONObject = lock.withLock {
        val reply = CompletableDeferred<Bundle>()
        val result = try {
            withTimeout(timeoutMs) {
                val service = connected.await()
                pending = reply
                val m = Message.obtain(null, what)
                m.data = data
                m.replyTo = replies
                service.send(m)
                reply.await()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            close()
            throw BridgeException("timeout", "A GPU passou do tempo limite; o processo foi encerrado")
        } catch (e: android.os.RemoteException) {
            fail()
            throw BridgeException("sandbox_error", "O processo da GPU terminou")
        } finally {
            pending = null
        }
        result.getString("timeout")?.let {
            close()
            throw BridgeException("timeout", it)
        }
        result.getString("unsupported")?.let { throw BridgeException("unsupported", it) }
        result.getString("error")?.let { throw BridgeException("gpu_error", it) }
        JSONObject(result.getString("json")!!)
    }

    override fun close() {
        binding?.let {
            it.unbind()
            binding = null
        }
        fail()
    }
}
