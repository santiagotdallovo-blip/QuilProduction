package com.santiovox.quilproduction.runtime

import android.os.SystemClock
import android.util.Base64
import com.santiovox.quilproduction.data.AppEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private class RuntimeStream(val session: RuntimeSession, private val release: () -> Unit, appId: String, kind: String, label: String) : Closeable {
    // Aparece em Processos e Execução enquanto roda (o processo é isolado: sem pid próprio visível ao Quil).
    private val entry = ProcessRegistry.add(appId, kind, label, 0, network = false, service = null) { session.close() }

    override fun close() {
        ProcessRegistry.remove(entry.id)
        session.close()
        release()
    }
}

/** Um motor nativo: executável que veio no APK e roda num processo isolado ([RuntimeSandboxService]). */
class NativeRuntime(val id: String, val label: String, val version: String) {
    fun available(context: android.content.Context): Boolean = missing(context) == null

    /** Por que ele não roda aqui, em palavras; null quando roda. A mesma frase vale para o SDK, o Nexus, as tarefas agendadas e Este aparelho. */
    fun missing(context: android.content.Context): String? = when {
        !File(context.applicationInfo.nativeLibraryDir, RuntimeProtocol.launcher(id)).isFile -> "$label nativo só em processadores de 64 bits (arm64-v8a, x86_64)"
        id == "node" && !LinuxBase.fits() -> "$label nativo não abre neste aparelho: é um x86_64 com páginas de memória de 16 KB, e o programa exige 4 KB"
        else -> null
    }
}

/**
 * `Quil.python` e `Quil.node` com o motor NATIVO: CPython 3.14 (python.org) e Node.js 26 (o da Alpine,
 * com a musl junto), no processador do aparelho, cada programa num processo isolado. Só em 64 bits.
 * Não exigem permissão, como `Quil.wasm`: o processo não alcança nada; arquivos (pasta privada do app) e internet
 * passam pela ponte [broker], com a identidade e as permissões do app.
 */
object NativeRuntimeModule {
    val PYTHON = NativeRuntime("python", "Python", "3.14.10")
    val NODE = NativeRuntime("node", "Node.js", "26.15.1")

    private const val MAX_PER_APP = 2
    private const val MAX_CODE_CHARS = 1_000_000
    private const val MAX_STDIN_BYTES = 8 * 1024 * 1024
    private const val MAX_OUTPUT = 8L * 1024 * 1024
    private val EMPTY = ByteArray(0)
    private val running = ConcurrentHashMap<String, AtomicInteger>()

    /** Métodos que a ponte reaproveita (as mesmas regras e permissões do SDK). */
    private val methods by lazy { BridgeMethods.build() }

    /** Sem `engine`: apps que declaram o Linux continuam no Linux; os outros usam o motor nativo. */
    fun defaultEngine(app: AppEntity): String =
        if ("linux" in app.declaredPermissions || "termux" in app.declaredPermissions) "linux" else "native"

    private fun acquire(appId: String, rt: NativeRuntime): () -> Unit {
        val c = running.getOrPut("$appId/${rt.id}") { AtomicInteger() }
        if (c.incrementAndGet() > MAX_PER_APP) {
            c.decrementAndGet()
            throw BridgeException("busy", "No máximo $MAX_PER_APP programas ${rt.label} nativos ao mesmo tempo")
        }
        val released = AtomicBoolean()
        return { if (released.compareAndSet(false, true)) c.decrementAndGet() }
    }

    private fun code(p: JSONObject): String {
        val c = p.optString("code", "")
        if (c.length > MAX_CODE_CHARS || c.contains('\u0000')) throw BridgeException("bad_args", "code inválido (até 1 milhão de caracteres)")
        return c
    }

    private fun stdin(p: JSONObject): ByteArray? {
        val data = when {
            p.has("stdinB64") && !p.isNull("stdinB64") -> Base64.decode(p.optString("stdinB64"), Base64.DEFAULT)
            p.has("stdin") && !p.isNull("stdin") -> p.optString("stdin").toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (data != null && data.size > MAX_STDIN_BYTES) throw BridgeException("too_large", "Entrada maior que 8 MB")
        return data
    }

    private fun args(p: JSONObject): String {
        val a = p.optJSONArray("args") ?: JSONArray()
        if (a.length() > 256 || a.toString().length > 64 * 1024) throw BridgeException("bad_args", "Argumentos demais")
        return JSONArray((0 until a.length()).map { a.opt(it)?.toString() ?: "" }).toString()
    }

    private fun mode(rt: NativeRuntime, p: JSONObject): String? {
        if (rt != NODE) return null
        val m = p.optString("mode", "commonjs")
        if (m !in RuntimeProtocol.NODE_MODES) throw BridgeException("bad_args", "mode: commonjs, module, typescript ou module-typescript")
        return m
    }

    private fun requireAvailable(ctx: BridgeContext, rt: NativeRuntime) {
        rt.missing(ctx.services.context)?.let { throw BridgeException("unsupported", "$it. Use engine 'linux'") }
    }

    /** Pedidos do módulo `quil` dos motores. Lista fechada: só a pasta privada do app e HTTP, com as regras do SDK. */
    internal suspend fun broker(ctx: BridgeContext, m: String, p: JSONObject, body: ByteArray): Pair<JSONObject, ByteArray> {
        fun privatePath() = JSONObject().put("scope", "private").put("path", p.optString("path", ""))
        return when (m) {
            "fs.read" -> {
                val f = FsModule.resolve(ctx, privatePath())
                withContext(Dispatchers.IO) {
                    if (!f.isFile) throw BridgeException("not_found", "Arquivo não encontrado")
                    if (f.length() > RuntimeProtocol.MAX_PAYLOAD) throw BridgeException("too_large", "Arquivo maior que 64 MB: leia em partes pelo SDK")
                    JSONObject().put("size", f.length()) to f.readBytes()
                }
            }
            "fs.write" -> {
                val f = FsModule.resolve(ctx, privatePath())
                withContext(Dispatchers.IO) {
                    FsModule.checkQuota(ctx)
                    f.parentFile?.mkdirs()
                    if (p.optBoolean("append", false)) {
                        f.appendBytes(body)
                    } else {
                        // grava ao lado e troca: quem lê nunca vê o arquivo pela metade
                        val tmp = File(f.parentFile, ".${f.name}.quil-tmp")
                        tmp.writeBytes(body)
                        if (!tmp.renameTo(f)) { f.writeBytes(body); tmp.delete() }
                    }
                    JSONObject().put("size", f.length()) to EMPTY
                }
            }
            "fs.list", "fs.stat", "fs.mkdir", "fs.remove" -> {
                val q = JSONObject(p.toString()).put("scope", "private")
                methods.getValue(m).handler(ctx, q) to EMPTY
            }
            "http.fetch" -> {
                val q = JSONObject(p.toString())
                q.remove("body")
                if (q.optBoolean("hasBody", false)) q.put("body", Base64.encodeToString(body, Base64.NO_WRAP)).put("bodyEncoding", "base64")
                q.remove("hasBody")
                val r = methods.getValue("http.fetch").handler(ctx, q)
                val bytes = Base64.decode(r.optString("body", ""), Base64.DEFAULT)
                r.remove("body")
                r to bytes
            }
            else -> throw BridgeException("unknown_method", "A ponte do motor nativo não tem '$m'")
        }
    }

    /** Erro do programa (código de saída diferente de zero) vai para a central Feedback e Erros. */
    private fun reportFailure(ctx: BridgeContext, rt: NativeRuntime, r: RuntimeExit, stderr: String) {
        if (r.code == 0 || r.killed) return
        ctx.services.diagnostics?.record(
            ctx.app, severity = "ERROR", category = "runtime", source = rt.id,
            code = if (r.timedOut) "timeout" else "exit_${r.code}",
            message = stderr.trim().lineSequence().lastOrNull { it.isNotBlank() }?.take(400) ?: "${rt.label} terminou com código ${r.code}",
            stack = stderr.takeLast(8_000),
        )
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        register(m, PYTHON)
        register(m, NODE)
    }

    private fun register(m: MutableMap<String, BridgeMethod>, rt: NativeRuntime) {
        val prefix = "${rt.id}.native"

        m["$prefix.info"] = BridgeMethod { ctx, _ ->
            val c = ctx.services.context
            val missing = rt.missing(c); val ok = missing == null
            JSONObject()
                .put("available", ok)
                .put("version", if (ok) rt.version else JSONObject.NULL)
                .put("abi", NativeBridge.libraryAbi(c))
                .put("translated", NativeBridge.translated(c))
                .put("defaultEngine", defaultEngine(ctx.app))
                .put("reason", missing ?: JSONObject.NULL)
        }

        m["$prefix.exec"] = BridgeMethod { ctx, p ->
            requireAvailable(ctx, rt)
            val src = code(p)
            val input = stdin(p)
            val mode = mode(rt, p)
            val timeout = p.optLong("timeout", 60_000).coerceIn(500, 600_000)
            val release = acquire(ctx.app.id, rt)
            val sid = ctx.streams.newId("${rt.id.take(2)}x")
            val out = ByteArrayOutputStream()
            val err = ByteArrayOutputStream()
            val done = CompletableDeferred<RuntimeExit>()
            val started = SystemClock.elapsedRealtime()
            ctx.audit(rt.id, "nativo: ${src.length} caracteres")
            try {
                val session = IsolatedBinding.open {
                    RuntimeSession(
                        ctx.services.context, sid, rt.id, mode, src, args(p), timeout, MAX_OUTPUT,
                        onOutput = { stream, data -> (if (stream == 2) err else out).write(data) },
                        broker = { method, q, body -> broker(ctx, method, q, body) },
                        onExit = { done.complete(it) },
                    )
                }
                ctx.streams.registerOrClose(sid, RuntimeStream(session, release, ctx.app.id, "${rt.id}-native", "${rt.label} nativo (${src.length} caracteres)"))
                session.write(input, eof = true)
                val r = done.await()
                if (r.killed && !r.timedOut) throw BridgeException("cancelled", "${rt.label} encerrado (app fechando, stream fechado ou permissão revogada)")
                r.error?.let { throw BridgeException("sandbox_error", it) }
                val stderrText = err.toString("UTF-8")
                reportFailure(ctx, rt, r, stderrText)
                val binary = p.optBoolean("binary", false)
                JSONObject()
                    .put("exitCode", r.code)
                    .put("ok", r.code == 0 && !r.timedOut)
                    .put("timedOut", r.timedOut)
                    .put("truncated", r.truncated)
                    .put("durationMs", SystemClock.elapsedRealtime() - started)
                    .put("engine", "native")
                    .apply {
                        if (binary) {
                            put("stdoutB64", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                            put("stderrB64", Base64.encodeToString(err.toByteArray(), Base64.NO_WRAP))
                        } else {
                            put("stdout", out.toString("UTF-8"))
                            put("stderr", stderrText)
                        }
                    }
            } finally {
                ctx.streams.close(sid)
                release()
            }
        }

        // Programa com saída em fluxo: eventos <id>.out {stream:1|2, b64} e <id>.exit {exitCode, timedOut, ...}.
        m["$prefix.spawn"] = BridgeMethod { ctx, p ->
            requireAvailable(ctx, rt)
            val src = code(p)
            val mode = mode(rt, p)
            val timeout = p.optLong("timeout", 3_600_000L).coerceIn(500, 6 * 3_600_000L)
            val release = acquire(ctx.app.id, rt)
            val sid = ctx.streams.newId(rt.id.take(2))
            val hub = ctx.streams
            val tail = StringBuilder()
            ctx.audit(rt.id, "nativo (fluxo): ${src.length} caracteres")
            try {
                val session = IsolatedBinding.open {
                    RuntimeSession(
                        ctx.services.context, sid, rt.id, mode, src, args(p), timeout, Long.MAX_VALUE,
                        onOutput = { stream, data ->
                            if (stream == 2) { tail.append(String(data, Charsets.UTF_8)); if (tail.length > 16_000) tail.delete(0, tail.length - 8_000) }
                            hub.emitBytes(sid, "${rt.id}.out", JSONObject().put("stream", stream), data)
                        },
                        broker = { method, q, body -> broker(ctx, method, q, body) },
                        onExit = { r ->
                            reportFailure(ctx, rt, r, tail.toString())
                            hub.emit(
                                sid, "${rt.id}.exit",
                                JSONObject().put("exitCode", r.code).put("timedOut", r.timedOut).put("killed", r.killed)
                                    .apply { r.error?.let { put("error", it) } },
                            )
                            release()
                            hub.close(sid)
                        },
                    )
                }
                hub.registerOrClose(sid, RuntimeStream(session, release, ctx.app.id, "${rt.id}-native", "${rt.label} nativo, em fluxo (${src.length} caracteres)"))
                stdin(p)?.let { session.write(it, eof = p.optBoolean("eof", false)) }
            } catch (e: Throwable) {
                release()
                throw e
            }
            JSONObject().put("sid", sid)
        }

        m["$prefix.write"] = BridgeMethod { ctx, p ->
            val s = ctx.streams.get(p.optString("sid", "")) as? RuntimeStream ?: throw BridgeException("bad_handle", "Programa não está rodando")
            val data = when {
                p.has("b64") -> Base64.decode(p.optString("b64"), Base64.DEFAULT)
                p.has("text") -> p.optString("text").toByteArray(Charsets.UTF_8)
                else -> null
            }
            if (data != null && data.size > MAX_STDIN_BYTES) throw BridgeException("too_large", "Entrada maior que 8 MB")
            s.session.write(data, eof = p.optBoolean("eof", false))
            JSONObject()
        }
    }
}
