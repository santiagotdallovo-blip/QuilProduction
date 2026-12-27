package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * `Quil.llm`: modelos de linguagem GGUF executados no aparelho (llama.cpp, CPU), um por app, num processo isolado
 * ([LlmSandboxService]). O modelo é um arquivo do próprio app; nada é enviado para fora.
 */
object LlmModule {
    private val ABIS_64 = setOf("arm64-v8a", "x86_64")
    private val ABIS_32 = setOf("armeabi-v7a", "x86")
    /** Em 32 bits o processo tem pouco espaço de endereços: modelos pequenos. */
    private const val MAX_MODEL_32 = 1024L * 1024 * 1024
    private const val MAX_GRAMMAR = 64 * 1024
    /** Um para conversar e outro para embeddings (busca nos documentos do usuário). */
    private const val MAX_LOADED = 2
    private const val MIN_TIMEOUT = 5_000L
    private const val MAX_TIMEOUT = 30 * 60_000L

    private fun primaryAbi(): String? = Build.SUPPORTED_ABIS?.firstOrNull()

    fun supported(abi: String? = primaryAbi()): Boolean = abi in ABIS_64 || abi in ABIS_32

    /** Tamanho máximo do modelo: três quartos da memória do aparelho (o resto é do Android e do app); em 32 bits, 1 GB. */
    fun maxModelBytes(totalMemory: Long, abi: String? = primaryAbi()): Long =
        (totalMemory / 4 * 3).let { if (abi in ABIS_32) minOf(it, MAX_MODEL_32) else it }

    private fun totalMemory(context: Context): Long {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        return info.totalMem
    }

    /** Os 4 primeiros bytes de um GGUF. */
    fun isGguf(file: File): Boolean = runCatching {
        RandomAccessFile(file, "r").use { f -> ByteArray(4).also { f.readFully(it) }.contentEquals("GGUF".toByteArray()) }
    }.getOrDefault(false)

    private fun session(ctx: BridgeContext, p: JSONObject): LlmSession =
        ctx.streams.get(p.optString("sid", "")) as? LlmSession ?: throw BridgeException("bad_handle", "Modelo não está carregado")

    private fun promptBytes(text: String) {
        if (text.toByteArray().size > LlmProtocol.MAX_PROMPT_BYTES) throw BridgeException("too_large", "Texto maior que 256 KB")
    }

    private fun generation(p: JSONObject): JSONObject {
        val out = JSONObject()
        val messages = p.optJSONArray("messages")
        if (messages != null) {
            if (messages.length() == 0 || messages.length() > 200) throw BridgeException("bad_args", "messages: de 1 a 200")
            for (i in 0 until messages.length()) {
                val m = messages.optJSONObject(i)
                if (m == null || m.optString("role") !in setOf("system", "user", "assistant") || m.optString("content").isEmpty()) {
                    throw BridgeException("bad_args", "cada mensagem precisa de role (system, user, assistant) e content")
                }
            }
            promptBytes(messages.toString())
            out.put("messages", messages)
        } else {
            val prompt = p.optString("prompt", "")
            if (prompt.isEmpty()) throw BridgeException("bad_args", "Informe prompt ou messages")
            promptBytes(prompt)
            out.put("prompt", prompt)
        }
        val temperature = p.optDouble("temperature", 0.8)
        val topP = p.optDouble("topP", 0.95)
        if (temperature !in 0.0..5.0 || topP !in 0.0..1.0) throw BridgeException("bad_args", "temperature de 0 a 5; topP de 0 a 1")
        val minP = p.optDouble("minP", 0.0)
        val repeat = p.optDouble("repeatPenalty", 1.0)
        if (minP !in 0.0..1.0 || repeat !in 0.5..3.0) throw BridgeException("bad_args", "minP de 0 a 1; repeatPenalty de 0,5 a 3")
        val grammar = p.optString("grammar", "").takeIf { !p.isNull("grammar") }.orEmpty()
        if (grammar.length > MAX_GRAMMAR) throw BridgeException("too_large", "Gramática maior que 64 KB")
        // com semente pedida, o resultado precisa se repetir: nada de aproveitar o cache da conversa anterior
        out.put("minP", minP).put("repeatPenalty", repeat).put("grammar", grammar).put("reuse", p.optBoolean("reuse", p.optInt("seed", -1) < 0))
        return out.put("maxTokens", p.optInt("maxTokens", 256).coerceIn(1, LlmProtocol.MAX_CONTEXT))
            .put("temperature", temperature).put("topP", topP).put("topK", p.optInt("topK", 40).coerceIn(1, 1000))
            .put("seed", p.optInt("seed", -1)).put("timeout", p.optLong("timeout", 300_000).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT))
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["llm.info"] = BridgeMethod { ctx, _ ->
            val root = ctx.services.repo.dataDir(ctx.app.id)
            val models = withContext(Dispatchers.IO) {
                JSONArray().apply {
                    root.tree().maxDepth(8).filter { it.isFile && !it.isLink() && it.name.endsWith(".gguf", true) }.take(100).forEach {
                        put(JSONObject().put("path", it.relativeTo(root).invariantSeparatorsPath).put("size", it.length()))
                    }
                }
            }
            JSONObject().put("supported", supported()).put("engine", "llama.cpp 1.1.0 (CPU; Vulkan opcional nos 64 bits com {gpu})")
                .put("maxModelBytes", maxModelBytes(totalMemory(ctx.services.context)))
                .put("recommendedThreads", HardwareProfile.recommendedThreads()).put("models", models)
        }

        // Lê só o cabeçalho e diz se cabe, antes de gastar minutos (ou derrubar o processo) carregando.
        m["llm.check"] = BridgeMethod { ctx, p ->
            val file = FsModule.resolve(ctx, p)
            if (!file.isFile) throw BridgeException("not_found", "Modelo não encontrado")
            val info = withContext(Dispatchers.IO) { runCatching { GgufInfo.read(file) }.getOrNull() } ?: throw BridgeException("model_error", "O arquivo não é um GGUF válido (ou está incompleto)")
            val mem = ActivityManager.MemoryInfo().also { ctx.services.context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
            info.advise(file.length(), p.optInt("contextSize", 2048).coerceIn(64, LlmProtocol.MAX_CONTEXT), mem.availMem, mem.totalMem, maxModelBytes(mem.totalMem))
        }

        m["llm.load"] = BridgeMethod { ctx, p ->
            if (!supported()) throw BridgeException("unsupported", "Processador sem suporte a modelos de linguagem")
            if (ctx.streams.countPrefix("llm") >= MAX_LOADED) throw BridgeException("busy", "Já há $MAX_LOADED modelos carregados: feche um (close) antes")
            val file = FsModule.resolve(ctx, p)
            if (!file.isFile) throw BridgeException("not_found", "Modelo não encontrado")
            if (!withContext(Dispatchers.IO) { isGguf(file) }) throw BridgeException("model_error", "O arquivo não está no formato GGUF")
            val limit = maxModelBytes(totalMemory(ctx.services.context))
            if (file.length() > limit) throw BridgeException("too_large", "Modelo de ${file.length() / 1048576} MB; este aparelho aceita até ${limit / 1048576} MB")
            // o perfil de desempenho escolhido pela pessoa vence o pedido do app
            val perf = com.santiovox.quilproduction.perf.PerfHub.plan(ctx.app.id) ?: com.santiovox.quilproduction.perf.PerfProfiles.plan(ctx.services.context, ctx.app.id)
            val request = JSONObject()
                .put("contextSize", p.optInt("contextSize", 2048).coerceIn(64, LlmProtocol.MAX_CONTEXT).let { n -> perf.context?.let { minOf(n, it) } ?: n })
                .put("threads", p.optInt("threads", 0).let { if (it > 0) (if (perf.limits) minOf(it, perf.threads) else it).coerceAtMost(16) else if (perf.limits) perf.threads else HardwareProfile.recommendedThreads() })
                .put("embeddings", p.optBoolean("embeddings", false))
            // V5 Fase 2: gpu = false (padrão, só CPU) | true (exige GPU; falha se não houver) | "auto" (tenta, senão CPU)
            val gpu = when (perf.ai) { "cpu" -> "off"; "gpu" -> "auto"; else -> when (p.opt("gpu")) { true, "true", "required" -> "required"; "auto" -> "auto"; else -> "off" } }
            request.put("gpu", gpu).put("gpuLayers", p.optInt("gpuLayers", 999).coerceIn(1, 999))
            val sid = ctx.streams.newId("llm")
            val llm = IsolatedBinding.open { LlmSession(ctx.services.context, sid) }
            ctx.streams.registerOrClose(sid, llm)
            try {
                val started = System.currentTimeMillis()
                val info = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                    llm.request(LlmProtocol.LOAD, request, p.optLong("timeout", 180_000).coerceIn(MIN_TIMEOUT, MAX_TIMEOUT), model = fd)
                }
                ctx.audit("llm", "carregado ${file.name} (${file.length() / 1048576} MB)")
                info.put("sid", sid).put("loadMs", System.currentTimeMillis() - started)
                if (!info.has("backend")) info.put("backend", "cpu")
                info
            } catch (e: Exception) {
                ctx.streams.close(sid)
                throw e
            }
        }

        // Gera texto; os pedaços chegam como eventos "llm.token" no canal do modelo.
        m["llm.generate"] = BridgeMethod { ctx, p ->
            val llm = session(ctx, p)
            val sid = p.getString("sid")
            val request = generation(p)
            val text = ByteArrayOutputStream()
            // o processo isolado não é confiável (GGUF malicioso): no máximo ~64 bytes por token pedido
            val maxBytes = (request.optLong("maxTokens", 256).coerceAtLeast(1) * 64).coerceAtMost(8L * 1024 * 1024)
            var overflow = false
            // o retorno de tokens roda na thread principal: nada de exceção aqui; fechar o processo encerra o pedido
            val result = try {
                llm.request(
                    LlmProtocol.GENERATE, request, request.getLong("timeout") + 30_000,
                    tokens = { bytes ->
                        if (overflow) return@request
                        if (text.size() + bytes.size > maxBytes) {
                            overflow = true
                            llm.close()
                            return@request
                        }
                        text.write(bytes)
                        ctx.streams.emit(sid, "llm.token", JSONObject().put("id", p.optString("id")).put("text", String(bytes, Charsets.UTF_8)))
                    },
                )
            } catch (e: BridgeException) {
                if (overflow) throw BridgeException("sandbox_error", "O processo do modelo mandou texto demais e foi encerrado")
                throw e
            }
            result.put("text", String(text.toByteArray(), Charsets.UTF_8))
        }

        m["llm.cancel"] = BridgeMethod { ctx, p ->
            session(ctx, p).cancel()
            JSONObject()
        }

        m["llm.tokenize"] = BridgeMethod { ctx, p ->
            val text = p.optString("text", "")
            promptBytes(text)
            session(ctx, p).request(LlmProtocol.TOKENIZE, JSONObject().put("text", text), 30_000)
        }

        m["llm.embed"] = BridgeMethod { ctx, p ->
            val text = p.optString("text", "")
            if (text.isEmpty()) throw BridgeException("bad_args", "Informe text")
            promptBytes(text)
            session(ctx, p).request(LlmProtocol.EMBED, JSONObject().put("text", text), 150_000).also {
                require(Base64.decode(it.getString("b64"), Base64.DEFAULT).size == it.getInt("size") * 4)
            }
        }
    }
}
