package com.santiovox.quilproduction.runtime

import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Base64
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** `Quil.models`: modelos .onnx executados no aparelho, cada um num processo isolado ([OnnxSandboxService]). */
object ModelsModule {
    private const val MAX_SESSIONS = 2
    private const val MAX_INPUT = 256L * 1024 * 1024
    private const val MAX_INLINE_OUTPUT = 8 * 1024 * 1024

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["models.list"] = BridgeMethod { ctx, _ ->
            val root = ctx.services.repo.dataDir(ctx.app.id)
            val arr = withContext(Dispatchers.IO) {
                JSONArray().apply {
                    root.tree().maxDepth(8).filter { it.isFile && !it.isLink() && it.name.endsWith(".onnx", true) }.take(200).forEach {
                        put(JSONObject().put("path", it.relativeTo(root).invariantSeparatorsPath).put("size", it.length()))
                    }
                }
            }
            JSONObject().put("models", arr)
        }

        m["models.load"] = BridgeMethod { ctx, p ->
            val context = ctx.services.context
            if (NativeBridge.translated(context)) {
                throw BridgeException(
                    "unsupported",
                    "O ONNX Runtime não funciona com as bibliotecas ${NativeBridge.libraryAbi(context)} traduzidas para " +
                        "${NativeBridge.processAbi()}: reinstale o Quil sem forçar a arquitetura",
                )
            }
            val requested = OnnxAccel.parse(p)
            if (ctx.streams.countPrefix("ort") >= MAX_SESSIONS) throw BridgeException("busy", "No máximo $MAX_SESSIONS modelos carregados; feche um (close)")
            val file = FsModule.resolve(ctx, p)
            if (!file.isFile) throw BridgeException("not_found", "Modelo não encontrado")
            if (file.length() > OnnxProtocol.MAX_MODEL_BYTES) throw BridgeException("too_large", "Modelo maior que 512 MB")
            val timeout = p.optLong("timeout", 120_000)
            val fallbacks = JSONArray()
            val attempts = plans(ctx, requested, fallbacks, file)
            val limit = com.santiovox.quilproduction.perf.PerfProfiles.limits(context, ctx.app.id)?.threads
            for ((i, attempt) in attempts.withIndex()) {
                val accelerated = attempt.second
                // o perfil de desempenho da pessoa vence o que o app pediu
                val plan = attempt.first.copy(threads = limit?.let { if (requested.threads > 0) minOf(it, requested.threads) else it } ?: requested.threads)
                val sid = ctx.streams.newId("ort")
                val session = IsolatedBinding.open { OnnxSession(context, sid, accelerated) }
                session.plan = plan
                ctx.streams.registerOrClose(sid, session)
                try {
                    val info = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        session.request(
                            OnnxProtocol.LOAD,
                            Bundle().apply {
                                putParcelable("model", pfd)
                                putString("plan", plan.toJson().toString())
                            },
                            timeout,
                        )
                    }
                    ctx.audit("models", "carregado ${file.name} (${file.length() / 1024} KB) em ${plan.kind.id}${if (accelerated) " (processo não isolado)" else ""}")
                    return@BridgeMethod info.put("sid", sid).put(
                        "accelerator",
                        JSONObject().put("requested", requested.kind.id).put("effective", plan.kind.id).put("isolated", !accelerated)
                            .put("npuOnly", plan.npuOnly).put("fallbacks", fallbacks)
                            // AD-02: pedir, existir, carregar, executar e recuar são coisas diferentes; "executed" só o perfil diz (report)
                            .put("states", JSONObject().put("requested", requested.kind.id).put("available", JSONArray(attempts.map { it.first.kind.id }.distinct())).put("loaded", plan.kind.id)
                                .put("executed", JSONObject.NULL).put("fallback", if (fallbacks.length() == 0) JSONObject.NULL else plan.kind.id)),
                    )
                } catch (e: Exception) {
                    ctx.streams.close(sid)
                    // só o 'auto' recua; um pedido explícito falha com o erro real
                    if (requested.kind != OnnxAccel.Kind.AUTO || i == attempts.lastIndex) throw e
                    fallbacks.put(JSONObject().put("tried", plan.kind.id).put("reason", (e.message ?: e.javaClass.simpleName).take(300)))
                }
            }
            throw BridgeException("model_error", "Nenhum provedor carregou o modelo")
        }

        // AD-02: mede o modelo em cada caminho, com a CPU de referência; o 'auto' passa a usar o que ganhou
        m["models.qualify"] = BridgeMethod { ctx, p ->
            val c = ctx.services.context
            if (NativeBridge.translated(c)) throw BridgeException("unsupported", "O ONNX Runtime não funciona com bibliotecas traduzidas: reinstale o Quil sem forçar a arquitetura")
            val file = FsModule.resolve(ctx, p); if (!file.isFile) throw BridgeException("not_found", "Modelo não encontrado")
            if (file.length() > OnnxProtocol.MAX_MODEL_BYTES) throw BridgeException("too_large", "Modelo maior que 512 MB")
            if (ctx.streams.countPrefix("ort") >= MAX_SESSIONS) throw BridgeException("busy", "Feche um modelo antes de medir: os abertos disputariam o processador")
            val driver = ctx.gate.peek(QuilPermission.ACCELERATOR) == PermState.ALLOW || (p.optBoolean("npu") && ctx.gate.check(QuilPermission.ACCELERATOR))
            val given = p.optJSONArray("inputs")?.let { a -> List(a.length()) { i ->
                val o = a.getJSONObject(i); val type = OnnxProtocol.TYPES[o.optString("type")] ?: throw BridgeException("bad_args", "type: ${OnnxProtocol.TYPES.keys.joinToString()}")
                val dims = o.optJSONArray("dims")?.let { d -> List(d.length()) { d.getLong(it) } } ?: throw BridgeException("bad_args", "Informe dims")
                val bytes = Base64.decode(o.optString("b64", ""), Base64.DEFAULT); if (bytes.size.toLong() != dims.fold(1L) { x, y -> x * y } * OnnxProtocol.bytesPer(type)) throw BridgeException("bad_args", "Entrada «${o.optString("name")}»: o tamanho não bate com dims")
                ModelQualifier.Input(o.optString("name"), o.optString("type"), dims, bytes)
            } }
            val dims = p.optJSONObject("dims")?.let { d -> d.keys().asSequence().associateWith { d.getLong(it) } } ?: emptyMap()
            val tolerance = p.optDouble("tolerance", 0.01).also { if (it.isNaN() || it < 0 || it > 1) throw BridgeException("bad_args", "tolerance: de 0 a 1") }
            ModelQualifier.run(c, file, given, ModelQualifier.Options(p.optInt("runs", 20).coerceIn(3, 200), tolerance, p.optInt("threads", 0).coerceIn(0, 16), dims, driver,
                "a permissão 'accelerator' não está em Permitir (peça com npu: true)"))
                .also { ctx.audit("models", "medido ${file.name}: ${it.getString("best")}") }
        }

        // V5 §12: em que provedor cada nó rodou (perfil do ONNX Runtime). Só o accelerator 'nnapi' mede; o isolado diz por quê.
        m["models.report"] = BridgeMethod { ctx, p ->
            val session = ctx.streams.get(p.optString("sid", "")) as? OnnxSession ?: throw BridgeException("bad_handle", "Modelo não está carregado")
            val report = session.request(OnnxProtocol.REPORT, Bundle(), p.optLong("timeout", 30_000).coerceIn(1_000, 120_000))
            if (report.optBoolean("measured")) {
                // o perfil só sabe o PROVEDOR de cada nó; se há NPU/GPU provada neste aparelho quem diz é a sonda do NNAPI
                val proven = if (session.plan.kind == OnnxAccel.Kind.NNAPI) {
                    try {
                        AcceleratorReport.hasVerifiedAccelerator(withContext(Dispatchers.Main.immediate) { AcceleratorReport.current(ctx.services.context).first })
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else null
                report.put("verdict", OnnxAccel.verdict(session.plan, report, proven))
                val st = JSONObject().put("requested", session.plan.kind.id).put("loaded", session.plan.kind.id).put("fallback", JSONObject.NULL)
                ModelQualifier.executed(JSONObject(), st, session.plan, report, proven); report.put("states", st)
            }
            report.put("accelerator", session.plan.toJson()).put("isolated", !session.accelerated)
        }

        m["models.run"] = BridgeMethod { ctx, p ->
            val sid = p.optString("sid", "")
            val session = ctx.streams.get(sid) as? OnnxSession ?: throw BridgeException("bad_handle", "Modelo não está carregado")
            val inputs = p.optJSONArray("inputs") ?: throw BridgeException("bad_args", "Informe inputs")
            if (inputs.length() == 0 || inputs.length() > 32) throw BridgeException("bad_args", "de 1 a 32 entradas")
            val work = File(ctx.services.context.cacheDir, "onnx/${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val inFile = File(work, "in.bin")
                val outFile = File(work, "out.bin")
                val request = JSONArray()
                var offset = 0L
                // Os dados de cada entrada vêm em base64 ou de um arquivo privado (binário cru, ordem do aparelho: little-endian).
                val chunks = (0 until inputs.length()).map { i ->
                    val o = inputs.getJSONObject(i)
                    val type = OnnxProtocol.TYPES[o.optString("type")] ?: throw BridgeException("bad_args", "type: ${OnnxProtocol.TYPES.keys.joinToString()}")
                    val dims = o.optJSONArray("dims") ?: throw BridgeException("bad_args", "Informe dims")
                    var count = 1L
                    for (d in 0 until dims.length()) {
                        val v = dims.getLong(d)
                        if (v < 0 || v > 100_000_000) throw BridgeException("bad_args", "dims inválido")
                        count *= v
                        if (count > MAX_INPUT) throw BridgeException("too_large", "Entrada grande demais")
                    }
                    val bytes = if (o.has("path")) {
                        val f = FsModule.resolve(ctx, o)
                        if (!f.isFile || f.length() > MAX_INPUT) throw BridgeException("not_found", "Arquivo de entrada inválido")
                        withContext(Dispatchers.IO) { f.readBytes() }
                    } else Base64.decode(o.optString("b64", ""), Base64.DEFAULT)
                    if (bytes.size.toLong() != count * OnnxProtocol.bytesPer(type)) {
                        throw BridgeException("bad_args", "Entrada «${o.optString("name")}»: ${bytes.size} bytes, mas dims pedem ${count * OnnxProtocol.bytesPer(type)}")
                    }
                    request.put(JSONObject().put("name", o.optString("name")).put("type", o.optString("type")).put("dims", dims).put("offset", offset).put("length", bytes.size))
                    offset += bytes.size
                    if (offset > MAX_INPUT) throw BridgeException("too_large", "Entradas maiores que 256 MB")
                    bytes
                }
                withContext(Dispatchers.IO) {
                    inFile.outputStream().use { out -> chunks.forEach { out.write(it) } }
                    outFile.createNewFile()
                }
                val started = System.currentTimeMillis()
                val reply = ParcelFileDescriptor.open(inFile, ParcelFileDescriptor.MODE_READ_ONLY).use { inFd ->
                    ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_WRITE).use { outFd ->
                        session.request(
                            OnnxProtocol.RUN,
                            Bundle().apply {
                                putString("request", JSONObject().put("inputs", request).toString())
                                putParcelable("in", inFd)
                                putParcelable("out", outFd)
                            },
                            p.optLong("timeout", 120_000).coerceIn(1_000, 600_000),
                        )
                    }
                }
                val outputDir = p.optString("outputDir", "")
                val outputs = reply.getJSONArray("outputs")
                withContext(Dispatchers.IO) {
                    val data = outFile.readBytes()
                    if (outputDir.isEmpty() && data.size > MAX_INLINE_OUTPUT) {
                        throw BridgeException("too_large", "Saída maior que 8 MB: informe outputDir para gravar em arquivos")
                    }
                    for (i in 0 until outputs.length()) {
                        val o = outputs.getJSONObject(i)
                        val part = data.copyOfRange(o.getInt("offset"), o.getInt("offset") + o.getInt("length"))
                        if (outputDir.isEmpty()) o.put("b64", Base64.encodeToString(part, Base64.NO_WRAP))
                        else {
                            val rel = "$outputDir/${o.getString("name").replace(Regex("[^A-Za-z0-9_.-]"), "_")}.bin"
                            val target = FsModule.resolve(ctx, JSONObject().put("scope", "private").put("path", rel))
                            target.parentFile?.mkdirs()
                            target.writeBytes(part)
                            o.put("path", rel)
                        }
                        o.remove("offset")
                    }
                }
                JSONObject().put("outputs", outputs).put("ms", System.currentTimeMillis() - started).put("runMs", reply.optDouble("runMs", -1.0))
            } finally {
                work.wipe()
            }
        }
    }

    /**
     * Cadeia de tentativas (plano, no processo não isolado?). Explícito: uma tentativa. 'auto': NNAPI (só com a permissão
     * JÁ em Permitir e um dispositivo NPU/GPU provado pela sonda), depois XNNPACK, depois CPU, anotando cada recuo.
     */
    private suspend fun plans(ctx: BridgeContext, requested: OnnxAccel.Plan, fallbacks: JSONArray, file: File): List<Pair<OnnxAccel.Plan, Boolean>> = when (requested.kind) {
        OnnxAccel.Kind.CPU, OnnxAccel.Kind.XNNPACK -> listOf(requested to false)
        OnnxAccel.Kind.NNAPI -> {
            if (!ctx.gate.check(QuilPermission.ACCELERATOR)) {
                throw BridgeException("permission_denied", "Permissão 'accelerator' negada: o NNAPI roda num processo sem isolamento", QuilPermission.ACCELERATOR.id)
            }
            listOf(requested to true)
        }
        OnnxAccel.Kind.AUTO -> {
            val out = ArrayList<Pair<OnnxAccel.Plan, Boolean>>()
            val measured = withContext(Dispatchers.IO) { ModelQualifier.best(ctx.services.context, file) }
            val blocker = if (measured != null && !measured.startsWith("nnapi")) "neste modelo a medição escolheu $measured (Quil.models.qualify)" else autoNnapiBlocker(ctx)
            if (blocker == null) out += OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true, fp16 = requested.fp16 || measured == "nnapi-fp16", nchw = requested.nchw) to true
            else fallbacks.put(JSONObject().put("tried", "nnapi").put("reason", blocker))
            if (measured != "cpu") out += OnnxAccel.Plan(OnnxAccel.Kind.XNNPACK) to false
            out += OnnxAccel.Plan(OnnxAccel.Kind.CPU) to false
            out
        }
    }

    /** Por que o 'auto' NÃO usa o NNAPI (null = pode usar). Nunca pergunta ao usuário. */
    private suspend fun autoNnapiBlocker(ctx: BridgeContext): String? {
        if (ctx.gate.peek(QuilPermission.ACCELERATOR) != PermState.ALLOW) return "a permissão 'accelerator' não está em Permitir (o 'auto' não pergunta)"
        val report = try {
            withContext(Dispatchers.Main.immediate) { AcceleratorReport.current(ctx.services.context).first }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return "a sonda do NNAPI falhou: ${e.message?.take(120)}"
        }
        return if (AcceleratorReport.hasVerifiedAccelerator(report)) null else "nenhum dispositivo NPU/GPU do NNAPI executou o modelo de teste com resultado correto neste aparelho"
    }
}
