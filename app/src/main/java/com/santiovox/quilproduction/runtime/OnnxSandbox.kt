package com.santiovox.quilproduction.runtime

import ai.onnxruntime.OnnxJavaType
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
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

internal object OnnxProtocol {
    const val LOAD = 1
    const val RUN = 2
    const val REPORT = 3
    const val CLOSE = 4
    const val REPLY = 10
    const val MAX_MODEL_BYTES = 512L * 1024 * 1024

    val TYPES = mapOf(
        "float32" to OnnxJavaType.FLOAT, "float64" to OnnxJavaType.DOUBLE, "int8" to OnnxJavaType.INT8, "uint8" to OnnxJavaType.UINT8,
        "int16" to OnnxJavaType.INT16, "int32" to OnnxJavaType.INT32, "int64" to OnnxJavaType.INT64, "bool" to OnnxJavaType.BOOL,
    )

    fun name(t: OnnxJavaType): String = TYPES.entries.firstOrNull { it.value == t }?.key ?: t.name.lowercase()

    fun bytesPer(t: OnnxJavaType): Int = when (t) {
        OnnxJavaType.FLOAT, OnnxJavaType.INT32 -> 4
        OnnxJavaType.DOUBLE, OnnxJavaType.INT64 -> 8
        OnnxJavaType.INT16 -> 2
        else -> 1
    }
}

/**
 * Inferência ONNX num processo ISOLADO do Android: o modelo (que vem do app) é interpretado por código nativo num
 * processo sem permissões, sem dados e sem rede. Recebe o modelo e os tensores só por descritores de arquivo.
 * NÃO use nada do app aqui.
 *
 * A mesma classe, sem isolamento, serve o `accelerator: 'nnapi'` em [OnnxAccelService] (ver [OnnxAccel]): lá há várias
 * sessões por processo e cada uma tem o seu motor, indexado pelo `sid` que o Quil manda em toda mensagem.
 */
open class OnnxSandboxService : Service() {
    private val thread = HandlerThread("onnx").apply { start() }
    private val engines = HashMap<String, OnnxEngine>()

    /** Onde gravar o perfil por nó; só o processo não isolado tem esse lugar. */
    protected open val profileDir: File? get() = null
    protected open val maxSessions: Int get() = 1
    protected open val allowDriver: Boolean get() = false

    private val handler by lazy {
        object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val data = msg.data
                data.classLoader = ParcelFileDescriptor::class.java.classLoader
                val sid = data.getString("sid") ?: ""
                val out = Bundle()
                try {
                    when (msg.what) {
                        OnnxProtocol.LOAD -> out.putString(
                            "json",
                            load(sid, fd(data, "model")!!, OnnxAccel.Plan.fromJson(data.getString("plan")?.let { JSONObject(it) }), data.getBoolean("measure")).toString(),
                        )
                        OnnxProtocol.RUN -> out.putString("json", run(sid, JSONObject(data.getString("request")!!), fd(data, "in")!!, fd(data, "out")!!).toString())
                        OnnxProtocol.REPORT -> out.putString("json", engine(sid).report().toString())
                        OnnxProtocol.CLOSE -> {
                            engines.remove(sid)?.close()
                            out.putString("json", "{}")
                        }
                    }
                } catch (e: Throwable) {
                    out.putString("error", "${e.javaClass.simpleName}: ${e.message?.take(500)}")
                }
                val m = Message.obtain(null, OnnxProtocol.REPLY)
                m.data = out
                runCatching { reply.send(m) }
            }
        }
    }
    private val messenger by lazy { Messenger(handler) }

    @Suppress("DEPRECATION")
    private fun fd(b: Bundle, key: String): ParcelFileDescriptor? = b.getParcelable(key)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun engine(sid: String): OnnxEngine = engines[sid] ?: error("modelo não carregado")

    private fun load(sid: String, model: ParcelFileDescriptor, plan: OnnxAccel.Plan, measure: Boolean): JSONObject {
        if (plan.needsDriver && !allowDriver) error("o NNAPI não roda num processo isolado (a libneuralnetworks cai nele)")
        if (sid !in engines && engines.size >= maxSessions) error("sessões demais neste processo")
        val bytes = model.use { FileInputStream(it.fileDescriptor).use { i -> i.readBytes() } }
        engines.remove(sid)?.close()
        val engine = OnnxEngine(profileDir?.let { File(it, sid.replace(Regex("[^A-Za-z0-9_-]"), "_")) })
        val info = engine.load(bytes, plan, measure)
        engines[sid] = engine
        return info
    }

    private fun run(sid: String, request: JSONObject, input: ParcelFileDescriptor, output: ParcelFileDescriptor): JSONObject {
        val e = engine(sid)
        val all = input.use { FileInputStream(it.fileDescriptor).use { i -> i.readBytes() } }
        return output.use { pfd -> FileOutputStream(pfd.fileDescriptor).use { out -> e.run(request, all, out) } }
    }
}

/**
 * O MESMO código, num processo PRÓPRIO e NÃO isolado (`:onnxacc`): é onde o NNAPI funciona. Roda com a identidade do
 * Quil e interpreta um modelo que vem de um app, por isso só é usado com a permissão `accelerator` (alto risco).
 */
class OnnxAccelService : OnnxSandboxService() {
    override val profileDir: File get() = File(cacheDir, "onnxacc")
    override val maxSessions: Int get() = 4
    override val allowDriver: Boolean get() = true
}

/**
 * Lado do Quil: uma sessão com um modelo carregado. Por padrão, uma instância ISOLADA; com [accelerated], o processo
 * `:onnxacc` (não isolado; só para o NNAPI, ver [OnnxAccel]). Fechar encerra o processo isolado (libera a memória) ou
 * descarrega o motor no `:onnxacc`.
 */
class OnnxSession(private val context: Context, private val instance: String, val accelerated: Boolean = false) : Closeable {
    private val connected = CompletableDeferred<Messenger>()
    private val lock = Mutex()
    private var pending: CompletableDeferred<Bundle>? = null
    private var binding: IsolatedBinding? = null
    private var boundDirect = false

    /** O que o Quil decidiu para esta sessão (pedido, provedor efetivo, recuos): devolvido no relatório. */
    internal var plan: OnnxAccel.Plan = OnnxAccel.Plan()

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
        val e = BridgeException("sandbox_error", "O processo de inferência terminou (memória insuficiente ou modelo inválido)")
        connected.completeExceptionally(e)
        pending?.completeExceptionally(e)
    }

    init {
        if (accelerated) {
            boundDirect = context.bindService(Intent(context, OnnxAccelService::class.java), connection, Context.BIND_AUTO_CREATE)
            if (!boundDirect) { runCatching { context.unbindService(connection) }; throw BridgeException("unavailable", "O Android não criou o processo da aceleração") }
        } else {
            binding = IsolatedBinding.bind(context, listOf(OnnxSandboxService::class.java, OnnxSandboxSlot2::class.java), instance, connection)
                ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
        }
    }

    suspend fun request(what: Int, data: Bundle, timeoutMs: Long): JSONObject = lock.withLock {
        val reply = CompletableDeferred<Bundle>()
        val result = try {
            withTimeout(timeoutMs) {
                val service = connected.await()
                pending = reply
                val m = Message.obtain(null, what)
                data.putString("sid", instance)
                m.data = data
                m.replyTo = replies
                service.send(m)
                reply.await()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            close()
            throw BridgeException("timeout", "A inferência passou do tempo limite; o modelo foi descarregado")
        } catch (e: android.os.RemoteException) {
            throw BridgeException("sandbox_error", "O processo de inferência terminou")
        } finally {
            pending = null
        }
        result.getString("error")?.let { throw BridgeException("model_error", it) }
        JSONObject(result.getString("json")!!)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun close() {
        if (boundDirect) {
            // descarrega o motor deste modelo no processo compartilhado antes de soltar a ligação
            if (connected.isCompleted && !connected.isCancelled) {
                runCatching {
                    val service = connected.getCompleted()
                    val m = Message.obtain(null, OnnxProtocol.CLOSE)
                    m.data = Bundle().apply { putString("sid", instance) }
                    m.replyTo = replies
                    service.send(m)
                }
            }
            boundDirect = false
            runCatching { context.unbindService(connection) }
        }
        binding?.let {
            it.unbind()
            binding = null
        }
        fail()
    }
}
