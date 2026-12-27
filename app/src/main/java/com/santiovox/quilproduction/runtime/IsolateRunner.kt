package com.santiovox.quilproduction.runtime

import android.content.Context
import androidx.javascriptengine.IsolateStartupParameters
import androidx.javascriptengine.JavaScriptIsolate
import androidx.javascriptengine.JavaScriptSandbox
import androidx.javascriptengine.MemoryLimitExceededException
import androidx.javascriptengine.SandboxDeadException
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Um programa a executar fora da página: script JavaScript ou módulo WebAssembly (com WASI). */
class IsolateRequest(
    val script: String? = null,
    val input: Any? = null,
    val wasm: ByteArray? = null,
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val files: Map<String, ByteArray> = emptyMap(),
    val stdin: ByteArray? = null,
    val fn: String? = null,
    val fnArgs: JSONArray? = null,
    val timeoutMs: Long = 30_000,
    val memoryMb: Int = 128,
)

/**
 * Executa JavaScript e WebAssembly no **JavaScriptEngine** do Android: um processo isolado fornecido pelo WebView, sem
 * DOM, sem rede e sem arquivos. O programa só enxerga o que for passado a ele e só devolve um texto. Não é o processo da
 * página nem o do Quil.
 *
 * Com o WebView antigo demais (Android 8 e 9 sem atualização, onde quem abre o app é o GeckoView) o mesmo arnês roda no Node isolado do Quil, que só
 * existe em 64 bits.
 */
object IsolateRunner {
    const val MAX_CODE_CHARS = 1_000_000
    const val MAX_WASM_BYTES = 64 * 1024 * 1024
    const val MAX_RESULT_BYTES = 24 * 1024 * 1024
    private const val RANDOM_POOL = 64 * 1024

    /** Abrir o processo e o Node não conta no tempo do programa. */
    private const val NODE_START_MS = 4_000L

    private val connect = Mutex()
    private val slots = Semaphore(4)
    private var sandbox: JavaScriptSandbox? = null

    /** No Android 8 e 9 os processos isolados são duas vagas contadas: o Quil usa uma por vez e deixa a outra para o app. */
    private val nodeSlot = Semaphore(1)

    /** O motor do WebView existe, mas sem os recursos de que o arnês precisa. */
    @Volatile
    private var lacking = false

    @Volatile
    private var harness: String? = null

    private val required = listOf(
        JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION,
        JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN,
        JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER,
        JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT,
        JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE,
    )

    private fun inWebView() = !lacking && JavaScriptSandbox.isSupported()

    fun isSupported(c: Context): Boolean = inWebView() || NativeRuntimeModule.NODE.available(c)

    /** Qual motor atende agora: "webview", "node" ou null. */
    fun engine(c: Context): String? = if (inWebView()) "webview" else if (NativeRuntimeModule.NODE.available(c)) "node" else null

    private suspend fun sandbox(context: Context): JavaScriptSandbox = connect.withLock {
        sandbox?.let { return@withLock it }
        val s = try {
            JavaScriptSandbox.createConnectedInstanceAsync(context.applicationContext).await()
        } catch (e: Exception) {
            throw BridgeException("sandbox_error", "Não foi possível iniciar o motor isolado: ${e.message?.take(160)}")
        }
        val missing = required.filterNot { s.isFeatureSupported(it) }
        if (missing.isNotEmpty()) {
            s.close(); lacking = true
            throw BridgeException("unsupported", "WebView antigo: faltam recursos ${missing.joinToString(", ")}")
        }
        sandbox = s
        s
    }

    private suspend fun reset(s: JavaScriptSandbox) = connect.withLock {
        if (sandbox === s) {
            runCatching { s.close() }
            sandbox = null
        }
    }

    private fun harness(context: Context): String =
        harness ?: context.assets.open("runtime/isolate.js").use { it.readBytes().toString(Charsets.UTF_8) }.also { harness = it }

    /** Devolve o JSON produzido pelo programa. Erros: timeout, memory_limit, script_error, sandbox_error, unsupported. */
    suspend fun run(context: Context, r: IsolateRequest): JSONObject {
        if (r.script != null && r.script.length > MAX_CODE_CHARS) throw BridgeException("too_large", "Código grande demais")
        if (r.wasm != null && r.wasm.size > MAX_WASM_BYTES) throw BridgeException("too_large", "Módulo maior que 64 MB")
        val node = NativeRuntimeModule.NODE.available(context)
        if (inWebView()) try { return runInWebView(context, r) } catch (e: BridgeException) { if (e.code != "unsupported" || !node) throw e }
        if (!node) throw BridgeException("unsupported", "Este WebView não oferece o motor JavaScript isolado (atualize o WebView)")
        return nodeSlot.withPermit { runInNode(context, r) }
    }

    /** O pedido e os dados que o arnês busca pelo nome, na mesma ordem nos dois motores. */
    private fun request(r: IsolateRequest): Pair<JSONObject, List<Pair<String, ByteArray>>> {
        val req = JSONObject(); val parts = ArrayList<Pair<String, ByteArray>>()
        if (r.wasm != null) {
            req.put("kind", "wasm").put("args", JSONArray(r.args)).put("env", JSONObject(r.env as Map<*, *>))
                .put("files", JSONArray(r.files.keys.toList())).put("hasStdin", r.stdin != null)
            r.fn?.let { req.put("fn", it) }
            r.fnArgs?.let { req.put("fnArgs", it) }
            parts += "wasm" to r.wasm
            r.files.values.forEachIndexed { n, bytes -> parts += "f$n" to bytes }
            r.stdin?.let { parts += "stdin" to it }
            parts += "random" to ByteArray(RANDOM_POOL).also { SecureRandom().nextBytes(it) }
        } else {
            req.put("kind", "script").put("code", r.script ?: "").put("input", r.input ?: JSONObject.NULL)
        }
        return req to parts
    }

    private suspend fun runInNode(context: Context, r: IsolateRequest): JSONObject = withContext(Dispatchers.Default) {
        val started = System.currentTimeMillis(); val (req, parts) = request(r)
        val boot = context.assets.open("runtime/isolate-node.js").use { it.readBytes().toString(Charsets.UTF_8) }
        val head = JSONObject().put("source", "const __req = ${req};\n" + harness(context)).put("memoryMb", r.memoryMb.coerceIn(8, 512))
            .put("parts", JSONArray(parts.map { JSONArray(listOf(it.first, it.second.size)) }))
        val out = java.io.ByteArrayOutputStream(); val err = java.io.ByteArrayOutputStream(); val done = CompletableDeferred<RuntimeExit>()
        val session = IsolatedBinding.open {
            RuntimeSession(context, "isolado_${System.nanoTime()}", NativeRuntimeModule.NODE.id, "commonjs", boot, "[]", r.timeoutMs.coerceIn(100, 10 * 60_000L) + NODE_START_MS, MAX_RESULT_BYTES + 1L,
                onOutput = { stream, data -> (if (stream == 2) err else out).write(data) },
                broker = { _, _, _ -> throw BridgeException("denied", "O programa isolado não usa a ponte") }, onExit = { done.complete(it) })
        }
        try {
            session.write((head.toString() + "\n").toByteArray(Charsets.UTF_8), eof = parts.isEmpty())
            parts.forEachIndexed { i, p -> session.write(p.second, eof = i == parts.lastIndex) }
            val x = done.await()
            if (x.timedOut) throw BridgeException("timeout", "O programa passou do tempo limite e foi encerrado")
            if (x.truncated) throw BridgeException("too_large", "Resultado maior que ${MAX_RESULT_BYTES / 1024 / 1024} MB")
            val text = out.toString("UTF-8")
            when (text.firstOrNull()) {
                'K' -> JSONObject(text.substring(1)).put("ms", System.currentTimeMillis() - started)
                'M' -> throw BridgeException("memory_limit", "O programa passou do limite de memória")
                'E' -> throw BridgeException("script_error", text.substring(1).take(1000))
                else -> throw BridgeException("sandbox_error", x.error ?: "O motor isolado terminou com ${x.code}: ${err.toString("UTF-8").trim().takeLast(300)}")
            }
        } finally { session.close() }
    }

    private suspend fun runInWebView(context: Context, r: IsolateRequest): JSONObject = slots.withPermit {
        withContext(Dispatchers.Default) {
            val s = sandbox(context)
            val params = IsolateStartupParameters().apply {
                maxHeapSizeBytes = r.memoryMb.coerceIn(8, 512) * 1024L * 1024L
                maxEvaluationReturnSizeBytes = MAX_RESULT_BYTES
            }
            var isolate: JavaScriptIsolate? = null
            val started = System.currentTimeMillis()
            try {
                val i = s.createIsolate(params).also { isolate = it }
                val (req, parts) = request(r)
                parts.forEach { (name, bytes) -> i.provideNamedData(name, bytes) }
                // O pedido entra como literal JSON (JSON é JavaScript válido).
                val source = "const __req = ${req};\n" + harness(context)
                val text = withTimeout(r.timeoutMs.coerceIn(100, 10 * 60_000L)) { i.evaluateJavaScriptAsync(source).await() }
                JSONObject(text).put("ms", System.currentTimeMillis() - started)
            } catch (e: TimeoutCancellationException) {
                throw BridgeException("timeout", "O programa passou do tempo limite e foi encerrado")
            } catch (e: MemoryLimitExceededException) {
                // Ao estourar o limite o Android mata o processo isolado inteiro: o próximo pedido precisa de um novo.
                reset(s)
                throw BridgeException("memory_limit", "O programa passou do limite de memória")
            } catch (e: SandboxDeadException) {
                reset(s)
                throw BridgeException("sandbox_error", "O motor isolado foi encerrado (memória ou erro grave)")
            } catch (e: androidx.javascriptengine.IsolateTerminatedException) {
                reset(s)
                throw BridgeException("sandbox_error", "O programa foi encerrado pelo Android")
            } catch (e: androidx.javascriptengine.EvaluationFailedException) {
                throw BridgeException("script_error", e.message?.take(1000) ?: "Falha no programa")
            } catch (e: androidx.javascriptengine.EvaluationResultSizeLimitExceededException) {
                throw BridgeException("too_large", "Resultado maior que ${MAX_RESULT_BYTES / 1024 / 1024} MB")
            } finally {
                // Fechar o isolado encerra a execução em andamento (cancelamento, tempo limite).
                runCatching { isolate?.close() }
            }
        }
    }

    private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { c ->
        addListener({
            try {
                c.resume(get())
            } catch (e: ExecutionException) {
                c.resumeWithException(e.cause ?: e)
            } catch (e: Exception) {
                c.resumeWithException(e)
            }
        }, Runnable::run)
        c.invokeOnCancellation { cancel(true) }
    }
}
