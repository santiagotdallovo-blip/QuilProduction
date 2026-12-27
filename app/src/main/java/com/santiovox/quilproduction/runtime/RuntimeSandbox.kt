package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal object RuntimeProtocol {
    const val START = 1
    const val KILL = 2
    const val EXIT = 11

    const val PYTHON_LAUNCHER = "libquilpython.so"
    const val PYTHON_STDLIB = "libquilpystd.so"
    const val NODE_LAUNCHER = "libquilnode.so"
    const val NODE_BOOT = "libquilnodeboot.so"

    /** O carregador da libc do Node (musl, da Alpine): é ele que inicia, com o node como argumento. */
    const val NODE_LOADER = "libnmusl.so"
    val NODE_MODES = setOf("commonjs", "module", "typescript", "module-typescript")

    fun launcher(runtime: String) = if (runtime == "node") NODE_LAUNCHER else PYTHON_LAUNCHER

    /** Linha JSON de um pedido ou resposta da ponte (o corpo binário vem à parte). */
    const val MAX_HEADER = 1024 * 1024
    const val MAX_PAYLOAD = 64L * 1024 * 1024
    const val CHUNK = 64 * 1024
}

/**
 * Motores nativos (CPython, Node.js) num processo ISOLADO do Android: UID próprio e descartável, sem permissões, sem
 * rede, sem arquivos do Quil nem de outros apps e sem disco gravável. Este serviço só inicia o executável (que veio no
 * APK), espera o fim e o mata a pedido: entrada, saída e a ponte com o Quil passam por pipes direto entre o programa e
 * o processo do Quil.
 *
 * NÃO use nada do app aqui.
 */
open class RuntimeSandboxService : Service() {
    @Volatile
    private var pid = 0
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                RuntimeProtocol.START -> start(msg.data, msg.replyTo ?: return)
                RuntimeProtocol.KILL -> pid.takeIf { it > 0 }?.let(NativeSpawn::killGroup)
            }
        }
    }
    private val messenger = Messenger(handler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        pid.takeIf { it > 0 }?.let(NativeSpawn::killGroup)
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    @Suppress("DEPRECATION")
    private fun fd(b: Bundle, key: String): ParcelFileDescriptor? = b.getParcelable(key)

    private fun start(data: Bundle, reply: Messenger) {
        data.classLoader = ParcelFileDescriptor::class.java.classLoader
        // a ordem é a dos descritores no Python: 0, 1, 2, 3 (pedidos à ponte), 4 (respostas), 5 (código)
        val fds = listOf("stdin", "stdout", "stderr", "brokerOut", "brokerIn", "code").map { fd(data, it) }
        fun exit(code: Int, error: String?) {
            val m = Message.obtain(null, RuntimeProtocol.EXIT)
            m.data = Bundle().apply { putInt("code", code); error?.let { putString("error", it) } }
            try { reply.send(m) } catch (_: RemoteException) { /* o Quil já se foi */ }
        }
        try {
            if (pid != 0) return
            if (fds.any { it == null }) return exit(-1, "Pedido incompleto")
            val runtime = data.getString("runtime") ?: "python"
            val lib = applicationInfo.nativeLibraryDir
            val launcher = File(lib, RuntimeProtocol.launcher(runtime))
            if (!launcher.isFile) return exit(-1, "Motor nativo indisponível nesta arquitetura")
            val common = listOf(
                "LD_LIBRARY_PATH=$lib", "HOME=/", "PATH=" + OwnShell.searchPath(), "LANG=C.UTF-8", "TERM=dumb",
                "QUIL_BROKER_OUT=3", "QUIL_BROKER_IN=4", "QUIL_CODE_FD=5", "QUIL_ARGS=" + (data.getString("args") ?: "[]"),
            )
            // o código vem pelo descritor 5: a linha de comando é sempre esta (outros processos isolados a enxergam)
            val (argv, env) = if (runtime == "node") {
                val mode = data.getString("mode")?.takeIf { it in RuntimeProtocol.NODE_MODES } ?: "commonjs"
                arrayOf("$lib/${RuntimeProtocol.NODE_LOADER}", "--preload", listOfNotNull("$lib/libnchamadas.so", OwnShell.hook(this, musl = true)).joinToString(":"), launcher.path, "$lib/${RuntimeProtocol.NODE_BOOT}") to
                    (common + listOf("QUIL_NODE_MODE=$mode", "NODE_OPTIONS=", "OPENSSL_CONF=/dev/null"))
            } else {
                arrayOf(launcher.path, "-X", "utf8", "-c", "import _quilboot; _quilboot.run()") to (
                    common + listOf(
                        "PYTHONHOME=$lib", "PYTHONPATH=$lib/${RuntimeProtocol.PYTHON_STDLIB}", "QUIL_PYEXT=$lib",
                        "PYTHONDONTWRITEBYTECODE=1", "PYTHONNOUSERSITE=1", "PYTHONUNBUFFERED=1", "PYTHONIOENCODING=utf-8", "PYTHONSAFEPATH=1",
                    ) + listOfNotNull(OwnShell.hook(this, musl = false)?.let { "LD_PRELOAD=$it" })
                    )
            }
            val p = NativeSpawn.spawn(argv[0], argv, env.toTypedArray(), fds.map { it!!.fd }.toIntArray(), "/")
            if (p <= 0) return exit(-1, "Não foi possível iniciar o motor $runtime (erro ${-p})")
            pid = p
            Thread {
                val code = NativeSpawn.waitFor(p)
                exit(code, null)
            }.apply { isDaemon = true; name = "$runtime-wait" }.start()
        } finally {
            // o filho já tem as cópias dele
            fds.forEach { runCatching { it?.close() } }
        }
    }
}

/** Como um programa terminou. */
class RuntimeExit(val code: Int, val timedOut: Boolean, val truncated: Boolean, val killed: Boolean, val error: String?)

/**
 * Lado do Quil: um programa ([runtime] "python" ou "node") num processo isolado. [broker] atende os pedidos do módulo
 * `quil` (arquivos e rede do app, com as permissões dele). [onOutput] e [onExit] chegam na thread principal; [onExit]
 * uma única vez.
 */
class RuntimeSession(
    private val context: Context,
    instance: String,
    private val runtime: String,
    private val mode: String?,
    private val code: String,
    private val args: String,
    private val timeoutMs: Long,
    private val maxOutput: Long,
    private val onOutput: (stream: Int, data: ByteArray) -> Unit,
    private val broker: suspend (method: String, params: JSONObject, body: ByteArray) -> Pair<JSONObject, ByteArray>,
    private val onExit: (RuntimeExit) -> Unit,
) : Closeable {
    private val main = Handler(Looper.getMainLooper())
    private val stdin = ParcelFileDescriptor.createPipe()
    private val stdout = ParcelFileDescriptor.createPipe()
    private val stderr = ParcelFileDescriptor.createPipe()
    private val brokerOut = ParcelFileDescriptor.createPipe()
    private val brokerIn = ParcelFileDescriptor.createPipe()
    private val codePipe = ParcelFileDescriptor.createPipe()
    private val stdinWriter = Executors.newSingleThreadExecutor()
    private val stdinStream: OutputStream = ParcelFileDescriptor.AutoCloseOutputStream(stdin[1])
    private val pumps = CountDownLatch(2)
    private val total = AtomicLong()
    private val truncated = AtomicBoolean()
    private var binding: IsolatedBinding? = null
    private var service: Messenger? = null
    private var started = false
    private var finished = false
    /** onExit já foi entregue: depois disso, nenhuma saída chega ao app. */
    private var delivered = false
    private var timedOut = false
    private var killed = false

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (msg.what == RuntimeProtocol.EXIT) exited(msg.data.getInt("code"), msg.data.getString("error"))
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (finished || started) return
            started = true
            val m = Message.obtain(null, RuntimeProtocol.START)
            m.data = Bundle().apply {
                putParcelable("stdin", stdin[0]); putParcelable("stdout", stdout[1]); putParcelable("stderr", stderr[1])
                putParcelable("brokerOut", brokerOut[1]); putParcelable("brokerIn", brokerIn[0]); putParcelable("code", codePipe[0])
                putString("args", args)
                putString("runtime", runtime)
                mode?.let { putString("mode", it) }
            }
            m.replyTo = replies
            service = Messenger(binder)
            try {
                service?.send(m)
            } catch (_: RemoteException) {
                return exited(-1, "O processo isolado terminou inesperadamente")
            }
            // o processo isolado já recebeu as pontas dele
            listOf(stdin[0], stdout[1], stderr[1], brokerOut[1], brokerIn[0], codePipe[0]).forEach { runCatching { it.close() } }
            thread("$runtime-code") {
                runCatching { ParcelFileDescriptor.AutoCloseOutputStream(codePipe[1]).use { it.write(code.toByteArray(Charsets.UTF_8)) } }
            }
            pump(ParcelFileDescriptor.AutoCloseInputStream(stdout[0]), 1)
            pump(ParcelFileDescriptor.AutoCloseInputStream(stderr[0]), 2)
            thread("$runtime-broker") { serveBroker() }
        }

        override fun onServiceDisconnected(name: ComponentName?) = exited(-1, "O processo isolado terminou inesperadamente")
        override fun onBindingDied(name: ComponentName?) = exited(-1, "O processo isolado terminou inesperadamente")
        override fun onNullBinding(name: ComponentName?) = exited(-1, "O Android não criou o processo isolado")
    }

    init {
        binding = try {
            IsolatedBinding.bind(context, SERVICES, instance, connection) ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
        } catch (e: Exception) { stdinWriter.shutdown(); closePipes(); throw e }
        main.postDelayed({ if (!finished) { timedOut = true; kill() } }, timeoutMs)
    }

    /** Dados para a entrada padrão (na ordem em que chegam); [eof] fecha a entrada. */
    fun write(data: ByteArray?, eof: Boolean) {
        stdinWriter.execute {
            try {
                if (data != null && data.isNotEmpty()) { stdinStream.write(data); stdinStream.flush() }
                if (eof) stdinStream.close()
            } catch (_: java.io.IOException) {
                // o programa já terminou ou fechou a entrada
            }
        }
    }

    private fun thread(name: String, block: () -> Unit) = Thread(block).apply { isDaemon = true; this.name = name; start() }

    private fun pump(input: InputStream, stream: Int) = thread("$runtime-out$stream") {
        val buf = ByteArray(RuntimeProtocol.CHUNK)
        try {
            input.use {
                while (true) {
                    val n = it.read(buf)
                    if (n < 0) break
                    val before = total.getAndAdd(n.toLong())
                    if (before >= maxOutput) { truncated.set(true); continue } // continua drenando
                    val keep = minOf(n.toLong(), maxOutput - before).toInt()
                    if (keep < n) truncated.set(true)
                    val chunk = buf.copyOf(keep)
                    main.post { if (!delivered) onOutput(stream, chunk) }
                }
            }
        } catch (_: java.io.IOException) {
            // pipe fechado
        } finally {
            pumps.countDown()
        }
    }

    /** Pedidos do módulo `quil`: uma linha JSON {id, m, p, bytes} + bytes; resposta no mesmo formato. */
    private fun serveBroker() {
        val input = BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(brokerOut[0]), 65536)
        val output = ParcelFileDescriptor.AutoCloseOutputStream(brokerIn[1])
        try {
            while (true) {
                val line = readLine(input) ?: break
                var id = 0L
                val response = try {
                    val req = JSONObject(line)
                    id = req.optLong("id")
                    val size = req.optLong("bytes", 0)
                    if (size < 0 || size > RuntimeProtocol.MAX_PAYLOAD) throw BridgeException("too_large", "Dados maiores que 64 MB por pedido")
                    val body = readExactly(input, size.toInt())
                    val (result, bytes) = runBlocking { broker(req.optString("m"), req.optJSONObject("p") ?: JSONObject(), body) }
                    if (bytes.size > RuntimeProtocol.MAX_PAYLOAD) throw BridgeException("too_large", "Resposta maior que 64 MB")
                    JSONObject().put("id", id).put("ok", true).put("result", result).put("bytes", bytes.size) to bytes
                } catch (e: BridgeException) {
                    error(id, e.code, e.message) to EMPTY
                } catch (e: NetException) {
                    error(id, e.code, e.message) to EMPTY
                } catch (e: org.json.JSONException) {
                    error(id, "bad_args", "Pedido inválido") to EMPTY
                } catch (e: java.io.IOException) {
                    if (finished) break
                    error(id, "io_error", e.message?.take(200)) to EMPTY
                }
                output.write((response.first.toString() + "\n").toByteArray(Charsets.UTF_8))
                output.write(response.second)
                output.flush()
            }
        } catch (_: java.io.IOException) {
            // o programa terminou
        } finally {
            runCatching { input.close() }
            runCatching { output.close() }
        }
    }

    private fun error(id: Long, code: String, message: String?) =
        JSONObject().put("id", id).put("ok", false).put("error", JSONObject().put("code", code).put("message", message ?: code)).put("bytes", 0)

    private fun readLine(input: InputStream): String? {
        val buf = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (b == '\n'.code) return buf.toString("UTF-8")
            if (buf.size() >= RuntimeProtocol.MAX_HEADER) throw BridgeException("too_large", "Pedido grande demais")
            buf.write(b)
        }
    }

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(out, off, n - off)
            if (r < 0) throw java.io.EOFException("pedido incompleto")
            off += r
        }
        return out
    }

    private fun kill() {
        try {
            service?.send(Message.obtain(null, RuntimeProtocol.KILL))
        } catch (_: RemoteException) {
            // o processo isolado já terminou
        }
        // se o aviso de fim não vier, encerra pelo lado do Quil
        main.postDelayed({ exited(-1, null) }, 5_000)
    }

    /** Fim do programa: espera a saída escrita até ali (um filho em segundo plano pode segurar o pipe) e avisa. */
    private fun exited(code: Int, error: String?) {
        if (Looper.myLooper() != Looper.getMainLooper()) return run { main.post { exited(code, error) } }
        if (finished) return
        finished = true
        val result = { RuntimeExit(code, timedOut, truncated.get(), killed, error) }
        val waitForOutput = started
        thread("$runtime-exit") {
            if (waitForOutput) pumps.await(1_500, TimeUnit.MILLISECONDS)
            // postado depois das últimas saídas: o app recebe tudo antes do fim
            main.post {
                delivered = true
                onExit(result())
                release()
            }
        }
    }

    private fun release() {
        binding?.unbind()
        binding = null
        stdinWriter.shutdown()
        runCatching { stdinStream.close() }
        closePipes()
    }

    private fun closePipes() {
        (stdin + stdout + stderr + brokerOut + brokerIn + codePipe).forEach { runCatching { it.close() } }
    }

    /** Encerra o programa (permissão revogada, app fechado, kill()). */
    override fun close() {
        if (Looper.myLooper() != Looper.getMainLooper()) return run { main.post { close() } }
        if (finished) return
        killed = true
        if (started) kill() else exited(-1, null)
    }

    private companion object {
        val EMPTY = ByteArray(0)
        val SERVICES = listOf(RuntimeSandboxService::class.java, RuntimeSandboxSlot2::class.java)
    }
}
