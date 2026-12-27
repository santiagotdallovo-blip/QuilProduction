package com.santiovox.quilproduction.runtime

import android.os.Bundle
import android.util.Base64
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

private class ShellStream(val process: SandboxProcess, private val release: () -> Unit) : Closeable {
    override fun close() {
        process.close()
        release()
    }
}

/**
 * `Quil.shell`: sh e utilitários do Android num processo isolado (ver [ShellSandboxService]). Serve para scripts de
 * texto, pipes, awk/sed/grep e cálculos. Não há PTY, rede, nem arquivos graváveis: para Linux completo, `Quil.linux`
 * (Termux).
 */
object ShellModule {
    private const val MAX_PER_APP = 4
    private const val MAX_COMMAND_CHARS = 100_000
    private const val MAX_STDIN_BYTES = 1024 * 1024
    private val running = ConcurrentHashMap<String, AtomicInteger>()

    private fun acquire(appId: String): () -> Unit {
        val c = running.getOrPut(appId) { AtomicInteger() }
        if (c.incrementAndGet() > MAX_PER_APP) {
            c.decrementAndGet()
            throw BridgeException("busy", "No máximo $MAX_PER_APP comandos isolados ao mesmo tempo")
        }
        val released = java.util.concurrent.atomic.AtomicBoolean()
        return { if (released.compareAndSet(false, true)) c.decrementAndGet() }
    }

    private fun command(p: JSONObject): String {
        val c = p.optString("command", "")
        if (c.isBlank() || c.length > MAX_COMMAND_CHARS || c.contains('\u0000')) throw BridgeException("bad_args", "command inválido")
        return c
    }

    private fun bytes(p: JSONObject, textKey: String, b64Key: String): ByteArray? {
        val data = when {
            p.has(b64Key) && !p.isNull(b64Key) -> Base64.decode(p.optString(b64Key), Base64.DEFAULT)
            p.has(textKey) && !p.isNull(textKey) -> p.optString(textKey).toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (data != null && data.size > MAX_STDIN_BYTES) throw BridgeException("too_large", "Entrada maior que 1 MB")
        return data
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["shell.exec"] = BridgeMethod(QuilPermission.SHELL) { ctx, p ->
            val cmd = command(p)
            val stdin = bytes(p, "stdin", "stdinB64")
            val timeout = p.optLong("timeout", 20_000).coerceIn(500, 600_000)
            val release = acquire(ctx.app.id)
            val sid = ctx.streams.newId("shx")
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val done = CompletableDeferred<Bundle>()
            ctx.audit("shell", cmd.take(200))
            try {
                val proc = IsolatedBinding.open {
                    SandboxProcess(
                        // o nome da instância aparece no nome do processo: não leva o id do app
                        ctx.services.context, sid, cmd, timeout,
                        onOutput = { stream, data -> (if (stream == 2) err else out).write(data) },
                        onExit = { done.complete(it) },
                    )
                }
                // Registrado como canal para a revogação da permissão (ou o fechamento do app) encerrar o comando.
                ctx.streams.registerOrClose(sid, ShellStream(proc, release), QuilPermission.SHELL)
                proc.write(stdin, eof = true)
                val r = done.await()
                if (r.getBoolean("killed")) throw BridgeException("cancelled", "Comando encerrado (permissão revogada, stream fechado ou app fechando)")
                r.getString("error")?.let { throw BridgeException("sandbox_error", it) }
                val binary = p.optBoolean("binary", false)
                JSONObject()
                    .put("exitCode", r.getInt("code"))
                    .put("ok", r.getInt("code") == 0 && !r.getBoolean("timedOut"))
                    .put("timedOut", r.getBoolean("timedOut"))
                    .put("truncated", r.getBoolean("truncated"))
                    .apply {
                        if (binary) {
                            put("stdoutB64", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                            put("stderrB64", Base64.encodeToString(err.toByteArray(), Base64.NO_WRAP))
                        } else {
                            put("stdout", out.toString("UTF-8"))
                            put("stderr", err.toString("UTF-8"))
                        }
                    }
            } finally {
                ctx.streams.close(sid)
                release()
            }
        }

        // Processo com saída em fluxo: eventos shell.out {stream:1|2, b64} e shell.exit {exitCode, timedOut}.
        m["shell.spawn"] = BridgeMethod(QuilPermission.SHELL) { ctx, p ->
            val cmd = command(p)
            val timeout = p.optLong("timeout", 600_000).coerceIn(500, 6 * 3_600_000L)
            val release = acquire(ctx.app.id)
            val sid = ctx.streams.newId("sh")
            val hub = ctx.streams
            ctx.audit("shell", "spawn: ${cmd.take(200)}")
            try {
                val proc = IsolatedBinding.open {
                    SandboxProcess(
                        ctx.services.context, sid, cmd, timeout,
                        onOutput = { stream, data ->
                            hub.emitBytes(sid, "shell.out", JSONObject().put("stream", stream), data)
                        },
                        onExit = { r ->
                            hub.emit(
                                sid, "shell.exit",
                                JSONObject().put("exitCode", r.getInt("code")).put("timedOut", r.getBoolean("timedOut"))
                                    .put("truncated", r.getBoolean("truncated")).put("killed", r.getBoolean("killed"))
                                    .apply { r.getString("error")?.let { put("error", it) } },
                            )
                            release()
                            hub.close(sid)
                        },
                    )
                }
                hub.registerOrClose(sid, ShellStream(proc, release), QuilPermission.SHELL)
                bytes(p, "stdin", "stdinB64")?.let { proc.write(it, eof = p.optBoolean("eof", false)) }
            } catch (e: Throwable) {
                release()
                throw e
            }
            JSONObject().put("sid", sid)
        }

        m["shell.write"] = BridgeMethod(QuilPermission.SHELL) { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? ShellStream ?: throw BridgeException("bad_handle", "Processo não está rodando")
            s.process.write(bytes(p, "text", "b64"), eof = p.optBoolean("eof", false))
            JSONObject()
        }
    }
}
