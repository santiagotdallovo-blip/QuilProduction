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
import android.os.RemoteException
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Mensagens entre o Quil e o processo isolado. */
internal object ShellProtocol {
    const val START = 1
    const val STDIN = 2
    const val KILL = 3
    const val OUT = 11
    const val EXIT = 12

    const val CHUNK = 32 * 1024
    const val MAX_OUTPUT = 4 * 1024 * 1024

    /**
     * O Android dá a todos os processos isolados o grupo que enxerga a lista de processos: a LINHA DE COMANDO de um é
     * legível pelos outros (inclusive de outros apps do Quil); o ambiente não é. Por isso o texto do comando vai numa
     * variável de ambiente, e a linha de comando do `sh` é sempre a mesma.
     */
    const val COMMAND_VAR = "QUIL_CMD"
    const val RUNNER = "__quil_cmd=\$QUIL_CMD; unset QUIL_CMD; eval -- \"\$__quil_cmd\""
}

/**
 * Roda UM comando num processo isolado do Android (`android:isolatedProcess="true"`): UID próprio e descartável, sem
 * nenhuma permissão, sem acesso aos dados do Quil nem de outros apps, sem rede, sem armazenamento gravável. É uma
 * fronteira imposta pelo sistema, não pelo Quil. Cada comando usa uma instância própria; ao desligar, o processo
 * inteiro (inclusive filhos) é morto.
 *
 * NÃO use nada do app aqui (banco, container, arquivos): este processo não tem acesso a eles.
 */
open class ShellSandboxService : Service() {
    private var process: Process? = null
    private val stdinWriter = Executors.newSingleThreadExecutor()
    private val handler = object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                ShellProtocol.START -> start(msg.data, msg.replyTo ?: return)
                ShellProtocol.STDIN -> stdin(msg.data)
                ShellProtocol.KILL -> process?.destroyForcibly()
            }
        }
    }
    private val messenger = Messenger(handler)

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        process?.destroyForcibly()
        super.onDestroy()
        // Encerra o processo isolado inteiro (leva junto os filhos do shell).
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    private fun start(data: Bundle, reply: Messenger) {
        if (process != null) return
        val command = data.getString("command") ?: return
        val timeout = data.getLong("timeout", 20_000)
        fun send(what: Int, b: Bundle) {
            val m = Message.obtain(null, what)
            m.data = b
            try { reply.send(m) } catch (_: RemoteException) { process?.destroyForcibly() }
        }
        val p = try {
            ProcessBuilder(OwnShell.path(this), "-c", ShellProtocol.RUNNER).apply {
                environment().apply {
                    clear()
                    put("PATH", OwnShell.searchPath())
                    put("HOME", "/")
                    put("TERM", "dumb")
                    put(ShellProtocol.COMMAND_VAR, command)
                }
                directory(java.io.File("/"))
            }.start()
        } catch (e: Exception) {
            send(ShellProtocol.EXIT, Bundle().apply { putInt("code", 126); putString("error", "${e.javaClass.simpleName}: ${e.message?.take(200)}") })
            return
        }
        process = p
        val total = AtomicLong()
        val truncated = AtomicBoolean()
        fun pump(input: InputStream, stream: Int) = Thread {
            val buf = ByteArray(ShellProtocol.CHUNK)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    val before = total.getAndAdd(n.toLong())
                    if (before >= ShellProtocol.MAX_OUTPUT) { truncated.set(true); continue } // continua drenando
                    val keep = minOf(n.toLong(), ShellProtocol.MAX_OUTPUT - before).toInt()
                    if (keep < n) truncated.set(true)
                    send(ShellProtocol.OUT, Bundle().apply { putInt("stream", stream); putByteArray("data", buf.copyOf(keep)) })
                }
            } catch (_: java.io.IOException) {
                // processo morto
            }
        }.apply { isDaemon = true; start() }
        val out = pump(p.inputStream, 1)
        val err = pump(p.errorStream, 2)
        Thread {
            val finished = try { p.waitFor(timeout, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { false }
            if (!finished) p.destroyForcibly()
            val code = try { p.waitFor() } catch (_: InterruptedException) { -1 }
            // Um filho em segundo plano pode manter a saída aberta: espera um pouco e segue.
            out.join(1_500)
            err.join(1_500)
            send(ShellProtocol.EXIT, Bundle().apply { putInt("code", code); putBoolean("timedOut", !finished); putBoolean("truncated", truncated.get()) })
        }.apply { isDaemon = true }.start()
    }

    private fun stdin(data: Bundle) {
        val p = process ?: return
        val bytes = data.getByteArray("data")
        val eof = data.getBoolean("eof", false)
        stdinWriter.execute {
            try {
                if (bytes != null && bytes.isNotEmpty()) { p.outputStream.write(bytes); p.outputStream.flush() }
                if (eof) p.outputStream.close()
            } catch (_: java.io.IOException) {
                // o processo já terminou
            }
        }
    }
}

/** Lado do Quil: uma conexão com uma instância isolada rodando um comando. */
class SandboxProcess(
    private val context: Context,
    instance: String,
    private val command: String,
    private val timeoutMs: Long,
    private val onOutput: (stream: Int, data: ByteArray) -> Unit,
    private val onExit: (Bundle) -> Unit,
) : Closeable {
    private var service: Messenger? = null
    private val pendingStdin = ArrayList<Pair<ByteArray?, Boolean>>()
    private var binding: IsolatedBinding? = null
    private var closed = false
    private var exited = false
    private val main = Handler(Looper.getMainLooper())

    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) {
            if (closed) return
            when (msg.what) {
                ShellProtocol.OUT -> msg.data.getByteArray("data")?.let { onOutput(msg.data.getInt("stream"), it) }
                ShellProtocol.EXIT -> finish(msg.data)
            }
        }
    })

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (closed) return
            val m = Messenger(binder)
            service = m
            val start = Message.obtain(null, ShellProtocol.START)
            start.data = Bundle().apply { putString("command", command); putLong("timeout", timeoutMs) }
            start.replyTo = replies
            if (!send(start)) return
            pendingStdin.forEach { (d, eof) -> sendStdin(d, eof) }
            pendingStdin.clear()
        }

        override fun onServiceDisconnected(name: ComponentName?) = finish(errorBundle("O processo isolado terminou inesperadamente"))
        override fun onBindingDied(name: ComponentName?) = finish(errorBundle("O processo isolado terminou inesperadamente"))
        override fun onNullBinding(name: ComponentName?) = finish(errorBundle("O Android não criou o processo isolado"))
    }

    init {
        binding = IsolatedBinding.bind(context, SERVICES, instance, connection)
            ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
        // Guarda de segurança: se o processo isolado nunca responder, encerra pelo lado do Quil.
        main.postDelayed({ if (!exited && !closed) finish(errorBundle("Sem resposta do processo isolado").apply { putBoolean("timedOut", true) }) }, timeoutMs + 10_000)
    }

    fun write(data: ByteArray?, eof: Boolean) {
        main.post {
            if (closed) return@post
            if (service == null) pendingStdin.add(data to eof) else sendStdin(data, eof)
        }
    }

    private fun sendStdin(data: ByteArray?, eof: Boolean) {
        var off = 0
        val size = data?.size ?: 0
        do {
            val n = minOf(ShellProtocol.CHUNK, size - off)
            val last = off + n >= size
            val m = Message.obtain(null, ShellProtocol.STDIN)
            m.data = Bundle().apply {
                if (data != null && n > 0) putByteArray("data", data.copyOfRange(off, off + n))
                putBoolean("eof", eof && last)
            }
            if (!send(m)) return
            off += n
        } while (off < size)
    }

    private fun send(m: Message): Boolean = try {
        service?.send(m)
        true
    } catch (_: RemoteException) {
        finish(errorBundle("O processo isolado terminou inesperadamente"))
        false
    }

    private fun errorBundle(message: String) = Bundle().apply { putInt("code", -1); putString("error", message) }

    private fun finish(b: Bundle) {
        if (exited || closed) return
        exited = true
        onExit(b)
        close()
    }

    private companion object {
        val SERVICES = listOf(ShellSandboxService::class.java, ShellSandboxSlot2::class.java, ShellSandboxSlot3::class.java, ShellSandboxSlot4::class.java)
    }

    override fun close() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { close() }
            return
        }
        if (closed) return
        closed = true
        service = null
        binding?.unbind()
        binding = null
        if (!exited) {
            exited = true
            onExit(errorBundle("Encerrado").apply { putBoolean("killed", true) })
        }
    }
}
