package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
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
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors

/** Funções nativas do llama.cpp (app/src/main/cpp/quil_llm.cpp). Só carregadas no processo isolado. */
object LlamaNative {
    external fun init(libDir: String): String
    external fun load(fd: Int, contextSize: Int, threads: Int, embeddings: Boolean, gpuLayers: Int): Long
    external fun loadGpu(libDir: String): String
    external fun describe(handle: Long): String
    external fun tokenize(handle: Long, text: ByteArray): IntArray
    external fun chat(handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>): ByteArray
    external fun generate(handle: Long, prompt: ByteArray, maxTokens: Int, temperature: Float, topP: Float, topK: Int, seed: Int, timeoutMs: Long, sink: TokenSink, grammar: ByteArray?, minP: Float, repeatPenalty: Float, reuse: Boolean): String
    external fun embed(handle: Long, text: ByteArray): FloatArray
    external fun cancel(handle: Long)
}

/** Recebe o texto gerado, pedaço a pedaço; devolver false interrompe. */
interface TokenSink {
    fun token(bytes: ByteArray): Boolean
}

internal object LlmProtocol {
    const val LOAD = 1
    const val GENERATE = 2
    const val TOKENIZE = 3
    const val EMBED = 4
    const val CANCEL = 5
    const val REPLY = 10
    const val TOKEN = 11
    const val MAX_CONTEXT = 65_536
    const val MAX_PROMPT_BYTES = 256 * 1024
}

/**
 * Modelos de linguagem (GGUF) num processo ISOLADO: o arquivo vem do app e é interpretado por código nativo sem
 * permissões, sem dados e sem rede; o modelo chega só por um descritor de arquivo. NÃO use nada do app aqui.
 */
open class LlmSandboxService : Service() {
    private val thread = HandlerThread("llm-ipc").apply { start() }
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    private var handle = 0L

    private val handler by lazy {
        object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                // cancelar é atendido na hora, enquanto o trabalho roda na outra thread
                if (msg.what == LlmProtocol.CANCEL) {
                    if (handle != 0L) LlamaNative.cancel(handle)
                    return
                }
                val reply = msg.replyTo ?: return
                val what = msg.what
                val data = Bundle(msg.data)
                data.classLoader = ParcelFileDescriptor::class.java.classLoader
                worker.execute {
                    val out = Bundle()
                    try {
                        out.putString("json", serve(what, data, reply).toString())
                    } catch (e: Throwable) {
                        out.putString("error", e.message?.take(300) ?: e.javaClass.simpleName)
                    }
                    send(reply, LlmProtocol.REPLY, out)
                }
            }
        }
    }
    private val messenger by lazy { Messenger(handler) }

    private fun send(to: Messenger, what: Int, data: Bundle): Boolean {
        val m = Message.obtain(null, what)
        m.data = data
        return runCatching { to.send(m) }.isSuccess
    }

    private fun serve(what: Int, data: Bundle, reply: Messenger): JSONObject {
        val request = JSONObject(data.getString("request") ?: "{}")
        if (what == LlmProtocol.LOAD) {
            check(handle == 0L) { "modelo já carregado" }
            System.loadLibrary("quil_llm")
            val system = LlamaNative.init(applicationInfo.nativeLibraryDir)
            @Suppress("DEPRECATION")
            val model = data.getParcelable<ParcelFileDescriptor>("model") ?: error("sem modelo")
            // GPU só quando pedida (o backend Vulkan nem é carregado no modo CPU)
            val mode = request.optString("gpu", "off")
            var gpuLayers = 0
            var accel: JSONObject? = null
            if (mode != "off") {
                accel = JSONObject(LlamaNative.loadGpu(applicationInfo.nativeLibraryDir))
                if (accel.optBoolean("available")) gpuLayers = request.optInt("gpuLayers", 999)
                else if (mode == "required") throw IllegalStateException("GPU indisponível: " + accel.optString("reason"))
            }
            handle = model.use {
                LlamaNative.load(it.fd, request.getInt("contextSize"), request.getInt("threads"), request.getBoolean("embeddings"), gpuLayers)
            }
            val info = JSONObject(LlamaNative.describe(handle)).put("cpu", system.trim()).put("threads", request.getInt("threads"))
            if (gpuLayers > 0) info.put("backend", "vulkan").put("gpuLayers", gpuLayers).put("gpu", accel)
            else info.put("backend", "cpu").put("gpu", accel ?: JSONObject().put("requested", false))
            return info
        }
        check(handle != 0L) { "modelo não carregado" }
        return when (what) {
            LlmProtocol.TOKENIZE -> JSONObject().put("tokens", JSONArray(LlamaNative.tokenize(handle, request.getString("text").toByteArray())))
            LlmProtocol.EMBED -> {
                val v = LlamaNative.embed(handle, request.getString("text").toByteArray())
                val bytes = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN)
                v.forEach { bytes.putFloat(it) }
                JSONObject().put("size", v.size).put("b64", android.util.Base64.encodeToString(bytes.array(), android.util.Base64.NO_WRAP))
            }
            LlmProtocol.GENERATE -> {
                val messages = request.optJSONArray("messages")
                val prompt = if (messages != null) {
                    val roles = Array(messages.length()) { messages.getJSONObject(it).getString("role").toByteArray() }
                    val contents = Array(messages.length()) { messages.getJSONObject(it).getString("content").toByteArray() }
                    LlamaNative.chat(handle, roles, contents)
                } else request.getString("prompt").toByteArray()
                val result = LlamaNative.generate(
                    handle, prompt, request.getInt("maxTokens"), request.getDouble("temperature").toFloat(), request.getDouble("topP").toFloat(),
                    request.getInt("topK"), request.getInt("seed"), request.getLong("timeout"),
                    object : TokenSink {
                        override fun token(bytes: ByteArray): Boolean = send(reply, LlmProtocol.TOKEN, Bundle().apply { putByteArray("t", bytes) })
                    },
                    request.optString("grammar", "").takeIf { it.isNotEmpty() }?.toByteArray(), request.optDouble("minP", 0.0).toFloat(),
                    request.optDouble("repeatPenalty", 1.0).toFloat(), request.optBoolean("reuse", true),
                )
                JSONObject(result)
            }
            else -> error("pedido desconhecido")
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

/** Lado do Quil: um processo isolado com um modelo. Fechar encerra o processo (libera toda a memória). */
class LlmSession(private val context: Context, instance: String) : Closeable {
    private val connected = CompletableDeferred<Messenger>()
    private val lock = Mutex()
    private var pending: CompletableDeferred<Bundle>? = null
    private var onToken: ((ByteArray) -> Unit)? = null
    private var service: Messenger? = null
    private var binding: IsolatedBinding? = null

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                LlmProtocol.TOKEN -> msg.data.getByteArray("t")?.let { onToken?.invoke(it) }
                LlmProtocol.REPLY -> pending?.complete(msg.data)
            }
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val m = Messenger(binder)
            service = m
            connected.complete(m)
        }

        override fun onServiceDisconnected(name: ComponentName?) = fail()
        override fun onBindingDied(name: ComponentName?) = fail()
        override fun onNullBinding(name: ComponentName?) = fail()
    }

    private fun fail() {
        val e = BridgeException("sandbox_error", "O processo do modelo terminou (memória insuficiente ou modelo inválido)")
        connected.completeExceptionally(e)
        pending?.completeExceptionally(e)
    }

    init {
        binding = IsolatedBinding.bind(context, listOf(LlmSandboxService::class.java, LlmSandboxSlot2::class.java), instance, connection)
            ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
    }

    suspend fun request(what: Int, body: JSONObject, timeoutMs: Long, model: ParcelFileDescriptor? = null, tokens: ((ByteArray) -> Unit)? = null): JSONObject {
        if (lock.isLocked) throw BridgeException("busy", "Este modelo já está respondendo; espere ou cancele")
        return lock.withLock {
            val reply = CompletableDeferred<Bundle>()
            val result = try {
                withTimeout(timeoutMs) {
                    val target = connected.await()
                    pending = reply
                    onToken = tokens
                    val m = Message.obtain(null, what)
                    m.data = Bundle().apply {
                        putString("request", body.toString())
                        if (model != null) putParcelable("model", model)
                    }
                    m.replyTo = replies
                    target.send(m)
                    reply.await()
                }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                close()
                throw BridgeException("timeout", "O modelo passou do tempo limite e foi descarregado")
            } catch (e: android.os.RemoteException) {
                throw BridgeException("sandbox_error", "O processo do modelo terminou")
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancel()
                throw e
            } finally {
                pending = null
                onToken = null
            }
            result.getString("error")?.let { throw BridgeException("model_error", it) }
            JSONObject(result.getString("json")!!)
        }
    }

    /** Interrompe a geração em andamento (o modelo continua carregado). */
    fun cancel() {
        val target = service ?: return
        runCatching { target.send(Message.obtain(null, LlmProtocol.CANCEL)) }
    }

    override fun close() {
        binding?.let {
            cancel()
            it.unbind()
            binding = null
        }
        fail()
    }
}
