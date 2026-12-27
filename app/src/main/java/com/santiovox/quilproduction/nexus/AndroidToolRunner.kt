package com.santiovox.quilproduction.nexus

import android.content.Context
import com.santiovox.quilproduction.data.AppRegistry
import com.santiovox.quilproduction.data.AppRepository
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.BridgeContext
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.BridgeServices
import com.santiovox.quilproduction.runtime.DetachedHost
import com.santiovox.quilproduction.runtime.FileInfo
import com.santiovox.quilproduction.runtime.FileSession
import com.santiovox.quilproduction.runtime.FsModule
import com.santiovox.quilproduction.runtime.NativeRuntime
import com.santiovox.quilproduction.runtime.NativeRuntimeModule
import com.santiovox.quilproduction.runtime.NetException
import com.santiovox.quilproduction.runtime.OcrModule
import com.santiovox.quilproduction.runtime.PermissionGate
import com.santiovox.quilproduction.runtime.ProcessRegistry
import com.santiovox.quilproduction.runtime.IsolatedBinding
import com.santiovox.quilproduction.runtime.RuntimeExit
import com.santiovox.quilproduction.runtime.RuntimeSession
import com.santiovox.quilproduction.runtime.StreamHub
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.SecureRandom

/** Empresta a UMA chamada um arquivo que o chamador abriu (o handle continua sendo dele): a ferramenta lê por pedaços, nunca recebe caminho. */
class FileSessionGrant(private val files: FileSession, private val handle: String, info: FileInfo) : GrantReader {
    override val name: String = info.name
    override val size: Long = info.size
    override val mime: String = info.mime

    override fun read(offset: Long, length: Int): ByteArray = try {
        files.read(handle, offset.coerceAtLeast(0), length.coerceIn(1, CHUNK)).first
    } catch (e: IOException) {
        throw NexusException("grant_invalid", "O arquivo emprestado deixou de estar aberto no app que chamou")
    }

    override fun materialize(dir: File): File {
        dir.mkdirs()
        val out = File.createTempFile("grant", ".bin", dir)
        try {
            FileOutputStream(out).use { o ->
                var off = 0L
                while (true) {
                    val (bytes, eof) = try { files.read(handle, off, CHUNK) } catch (e: IOException) {
                        throw NexusException("grant_invalid", "O arquivo emprestado deixou de estar aberto no app que chamou")
                    }
                    if (bytes.isNotEmpty()) o.write(bytes)
                    off += bytes.size
                    if (off > NexusLimits.MAX_GRANT_BYTES) throw NexusException("too_large", "O arquivo emprestado passa de ${NexusLimits.MAX_GRANT_BYTES / 1024 / 1024} MB")
                    if (eof || bytes.isEmpty()) break
                }
            }
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
        return out
    }

    override fun close() = Unit

    private companion object {
        const val CHUNK = 512 * 1024
    }
}

/** Quem atende `nexus.invoke` de uma ferramenta em execução (a ferramenta chamando outra): o broker, com a corrente de chamadas dela. */
interface NestedHost {
    suspend fun invokeNested(parent: RunningCall, caller: BridgeContext, params: JSONObject): JSONObject
    fun endNested(parent: RunningCall)
}

/**
 * Executa uma ferramenta no runtime dela (Node ou Python nativos, num processo ISOLADO por chamada). O processo não tem rede,
 * disco gravável nem nada do Quil; tudo passa por [broker], que usa a identidade do PROVEDOR com um contexto sem tela: o que
 * exigiria perguntar ao usuário falha na hora (`permission_denied`), porque as permissões da ferramenta já tinham de estar em
 * Permitir para ela aparecer como ativa. Cancelar a corrotina encerra o processo.
 */
class AndroidToolRunner(
    private val context: Context,
    private val repo: AppRepository,
    private val registry: AppRegistry,
    private val loader: NexusLoader,
    private val servicesFor: (com.santiovox.quilproduction.runtime.RunnerHost) -> BridgeServices,
) : ToolRunner {
    lateinit var nested: NestedHost

    private class ToolRun(
        val call: RunningCall,
        val tool: ToolContract,
        val source: ToolSource,
        val esm: Boolean,
        val input: ByteArray,
        val pctx: BridgeContext,
        val job: Job,
    ) {
        val result = CompletableDeferred<ByteArray>()

        @Volatile
        var error: JSONObject? = null
        private val err = ByteArrayOutputStream()

        var lastProgress = 0L
        var pendingProgress: Pair<Double, String>? = null

        @Synchronized
        fun stderr(d: ByteArray) {
            if (err.size() < MAX_STDERR) err.write(d, 0, minOf(d.size, MAX_STDERR - err.size()))
        }

        @Synchronized
        fun stderrText(): String = err.toString("UTF-8").trim()
    }

    private val random = SecureRandom()
    private val hostCodes = HashMap<String, String>()

    private fun engineOf(runtime: String): NativeRuntime? = when (runtime) {
        // wasm (ABI quil-wasm/1) roda no WebAssembly do Node nativo, no mesmo processo isolado: sem disco e sem rede
        // shell (/system/bin/sh) é filho do Node isolado: mesmo UID isolado, mesmo grupo de processos (o prazo mata os dois)
        "node", "js", "wasm", "shell" -> NativeRuntimeModule.NODE
        "python" -> NativeRuntimeModule.PYTHON
        else -> null
    }

    /** Motivo pelo qual o runtime não roda neste aparelho (null = roda). O catálogo usa o mesmo. */
    fun unavailable(runtime: String): String? {
        val engine = engineOf(runtime) ?: return NexusRuntimes.unsupportedReason(runtime) ?: "runtime $runtime sem execução nesta versão"
        val why = engine.missing(context) ?: return null
        return if (runtime == "wasm" || runtime == "shell") "Ferramenta $runtime roda dentro do ${engine.label}. $why" else why
    }

    @Synchronized
    private fun hostCode(engine: NativeRuntime): String = hostCodes.getOrPut(engine.id) {
        context.assets.open(if (engine === NativeRuntimeModule.NODE) "nexus/tool-host.mjs" else "nexus/tool-host.py").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    private fun instanceName(): String {
        val b = ByteArray(8)
        random.nextBytes(b)
        return "nx_" + b.joinToString("") { "%02x".format(it) }
    }

    override suspend fun run(call: RunningCall, tool: ToolEntry, input: JSONObject): Any? {
        val c = tool.contract
        unavailable(c.runtime)?.let { throw NexusException("unsupported_runtime", it) }
        val engine = engineOf(c.runtime)!!
        val app = withContext(Dispatchers.IO) { repo.get(tool.app.id) } ?: throw NexusException("provider_gone", "«${tool.app.name}» não existe mais")
        val src = withContext(Dispatchers.IO) { loader.source(app, c) }
        val esm = engine === NativeRuntimeModule.NODE && c.runtime != "wasm" && c.runtime != "shell" && ToolCode.isEsModule(src.text)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val host = DetachedHost {}
        val services = servicesFor(host)
        val pctx = BridgeContext(app, services, FileSession(context, app.name), PermissionGate(app.id, registry, repo, host, scope), StreamHub({}), scope)
        val run = ToolRun(call, c, src, esm, input.toString().toByteArray(Charsets.UTF_8), pctx, Job())
        val done = CompletableDeferred<RuntimeExit>()
        var session: RuntimeSession? = null
        var entry: ProcessRegistry.Entry? = null
        services.audit.log(app.id, "nexus", "executou «${c.id}» a pedido de «${call.consumer.name.take(60)}»")
        try {
            session = IsolatedBinding.open {
                RuntimeSession(
                    context, instanceName(), engine.id, if (engine === NativeRuntimeModule.NODE) "module" else null, hostCode(engine), "[]",
                    call.timeoutMs + GRACE_MS, MAX_STD,
                    onOutput = { stream, data -> if (stream == 2) run.stderr(data) },
                    broker = { m, p, body -> broker(run, m, p, body) },
                    onExit = { done.complete(it) },
                )
            }
            entry = ProcessRegistry.add(app.id, "nexus-tool", "Nexus: «${c.id}» para «${call.consumer.name.take(60)}»", 0, network = c.network, service = null) {
                call.cancel("cancelled", "A chamada de «${c.id}» foi encerrada em Processos e Execução")
            }
            session.write(null, eof = true)
            val exit = done.await()
            call.throwIfCancelled()
            return outcome(app, c, run, exit, services)
        } finally {
            entry?.let { ProcessRegistry.remove(it.id) }
            run.job.cancel()
            session?.close()
            runCatching { pctx.files.close() }
            scope.cancel()
            nested.endNested(call)
        }
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun outcome(app: com.santiovox.quilproduction.data.AppEntity, c: ToolContract, run: ToolRun, exit: RuntimeExit, services: BridgeServices): Any? {
        run.error?.let { e ->
            val message = e.optString("message").ifBlank { "erro sem mensagem" }
            record(services, app, c, "tool_failed", message, run.stderrText())
            throw NexusException("tool_failed", "«${c.id}» falhou: $message", JSONObject().put("toolCode", e.optString("code")))
        }
        if (exit.timedOut) throw NexusException("timeout", "«${c.id}» passou do prazo e foi encerrada")
        if (exit.killed) throw NexusException("cancelled", "A ferramenta «${c.id}» foi encerrada")
        exit.error?.let { throw NexusException("tool_failed", "O Android não executou «${c.id}»: $it") }
        if (!run.result.isCompleted) {
            val tail = run.stderrText().lineSequence().lastOrNull { it.isNotBlank() }?.take(300)
            record(services, app, c, "exit_${exit.code}", tail ?: "terminou sem resultado", run.stderrText())
            throw NexusException("tool_failed", "«${c.id}» terminou sem devolver resultado (código ${exit.code})" + (tail?.let { ": $it" } ?: ""))
        }
        val text = String(run.result.getCompleted(), Charsets.UTF_8)
        return try {
            JSONTokener(text).nextValue()
        } catch (e: JSONException) {
            throw NexusException("bad_output", "«${c.id}» devolveu algo que não é JSON")
        }
    }

    private fun record(services: BridgeServices, app: com.santiovox.quilproduction.data.AppEntity, c: ToolContract, code: String, message: String, stderr: String) {
        runCatching {
            services.diagnostics?.record(
                app, severity = "ERROR", category = "runtime", source = "nexus", code = code,
                message = "Ferramenta «${c.id}»: ${message.take(400)}", stack = stderr.takeLast(8_000),
            )
        }
    }

    // ------------------------------------------------------------------ ponte da ferramenta

    /** Lista fechada de pedidos que uma ferramenta pode fazer; qualquer outro é recusado. */
    private suspend fun broker(run: ToolRun, m: String, p: JSONObject, body: ByteArray): Pair<JSONObject, ByteArray> {
        try {
            run.call.throwIfCancelled()
            return withContext(run.job) { dispatch(run, m, p, body) }
        } catch (e: CancellationException) {
            throw BridgeException("cancelled", "Chamada encerrada")
        } catch (e: NexusException) {
            throw BridgeException(e.code, e.message ?: e.code)
        } catch (e: BridgeException) {
            throw e
        } catch (e: NetException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw BridgeException("internal", "Erro interno na ponte da ferramenta")
        }
    }

    private suspend fun dispatch(run: ToolRun, m: String, p: JSONObject, body: ByteArray): Pair<JSONObject, ByteArray> {
        val call = run.call
        val c = run.tool
        return when (m) {
            "tool.source" -> JSONObject()
                .put("handler", c.handler).put("esm", run.esm).put("runtime", c.runtime).put("timeoutMs", c.timeoutMs)
                .put("call", JSONObject().put("id", call.id).put("tool", c.id).put("version", c.version).put("consumer", JSONObject().put("name", call.consumer.name)))
                .to(run.source.bytes)
            "tool.input" -> JSONObject() to run.input
            "tool.progress" -> {
                sendProgress(run, p.optDouble("fraction", 0.0).coerceIn(0.0, 1.0), p.optString("text", "").take(200))
                JSONObject() to EMPTY
            }
            "tool.result" -> {
                if (body.size > NexusLimits.MAX_OUTPUT_BYTES) throw NexusException("bad_output", "A saída de «${c.id}» passa de ${NexusLimits.MAX_OUTPUT_BYTES / 1024 / 1024} MB")
                if (!run.result.complete(body)) throw BridgeException("bad_args", "A ferramenta já devolveu o resultado")
                JSONObject() to EMPTY
            }
            "tool.error" -> {
                run.error = JSONObject().put("code", p.optString("code", "")).put("message", p.optString("message", "").take(1000))
                JSONObject() to EMPTY
            }
            "file.info" -> {
                val g = grant(run, p.optString("handle", ""))
                JSONObject().put("name", g.name).put("size", g.size).put("mime", g.mime) to EMPTY
            }
            "file.read" -> {
                val g = grant(run, p.optString("handle", ""))
                val bytes = withContext(Dispatchers.IO) { g.read(p.optLong("offset", 0), p.optInt("length", 65536)) }
                JSONObject().put("size", bytes.size) to bytes
            }
            "ocr.recognize" -> ocr(run, p) to EMPTY
            "fs.read", "fs.write", "fs.list", "fs.stat", "fs.mkdir", "fs.remove" -> NativeRuntimeModule.broker(run.pctx, m, p, body)
            "http.fetch" -> {
                if (!c.network) throw NexusException("network_blocked", "«${c.id}» não declarou network: true: o Quil não abre a rede para ela")
                NativeRuntimeModule.broker(run.pctx, m, p, body)
            }
            "nexus.invoke" -> nested.invokeNested(call, run.pctx, p) to EMPTY
            else -> throw BridgeException("unknown_method", "A ponte das ferramentas do Nexus não tem '$m'")
        }
    }

    /**
     * No máximo um aviso a cada [PROGRESS_EVERY_MS]; o que chega no intervalo não se perde: o ÚLTIMO fica guardado e sai quando o intervalo
     * termina (senão um "100%" logo depois de um "10%" nunca chegaria ao app).
     */
    private fun sendProgress(run: ToolRun, fraction: Double, text: String) {
        val now = System.currentTimeMillis()
        val wait: Long
        synchronized(run) {
            wait = run.lastProgress + PROGRESS_EVERY_MS - now
            if (wait <= 0) {
                run.lastProgress = now
                run.pendingProgress = null
            } else {
                val scheduled = run.pendingProgress != null
                run.pendingProgress = fraction to text
                if (scheduled) return
            }
        }
        if (wait <= 0) {
            run.call.progress(fraction, text)
            return
        }
        CoroutineScope(run.job + Dispatchers.Default).launch {
            delay(wait)
            val last = synchronized(run) { run.pendingProgress.also { run.pendingProgress = null; run.lastProgress = System.currentTimeMillis() } } ?: return@launch
            run.call.progress(last.first, last.second)
        }
    }

    private fun grant(run: ToolRun, handle: String): GrantReader =
        run.call.grants.resolve(run.call.id, handle) ?: throw NexusException("grant_invalid", "Este arquivo não foi emprestado à chamada (ou a chamada já terminou)")

    private suspend fun ocr(run: ToolRun, p: JSONObject): JSONObject {
        val pctx = run.pctx
        val opts = OcrModule.options(p) { FsModule.resolve(pctx, JSONObject().put("scope", "private").put("path", it)) }
        val handle = p.optString("handle", "")
        if (handle.isEmpty()) {
            val file = FsModule.resolve(pctx, JSONObject().put("scope", "private").put("path", p.optString("path", "")))
            return OcrModule.recognize(context, pctx.app.id, file, opts)
        }
        val reader = grant(run, handle)
        val tmp = withContext(Dispatchers.IO) { reader.materialize(File(context.cacheDir, "nexus-tmp")) }
        try {
            return OcrModule.recognize(context, pctx.app.id, tmp, opts)
        } finally {
            tmp.delete()
        }
    }

    private companion object {
        val EMPTY = ByteArray(0)
        const val MAX_STD = 256L * 1024
        const val MAX_STDERR = 16 * 1024
        const val GRACE_MS = 3_000L
        const val PROGRESS_EVERY_MS = 100L
    }
}

internal fun PermissionGate.isAllowed(p: QuilPermission): Boolean = saved(p) == PermState.ALLOW
