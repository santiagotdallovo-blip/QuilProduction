package com.santiovox.quilproduction.runtime

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import ai.onnxruntime.providers.NNAPIFlags
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.EnumSet

/**
 * V5 §12 (NPU e aceleração): como um modelo ONNX escolhe o provedor de execução.
 *
 *  - `cpu` e `xnnpack` rodam no processo ISOLADO (só CPU; o XNNPACK usa NEON/SSE, sem falar com driver).
 *  - `nnapi` precisa da libneuralnetworks, que cai num processo isolado (medido no Android 17): roda no processo
 *    `:onnxacc`, que NÃO é isolado e tem a identidade do Quil. Por isso exige a permissão `accelerator` (alto risco).
 *  - `auto` nunca pergunta nada: usa o NNAPI só se a permissão JÁ estiver em Permitir e a sonda tiver provado um
 *    dispositivo que não é a referência em CPU; senão XNNPACK; senão CPU. O resultado diz o que foi usado.
 *
 * "Usou a NPU" só se afirma com o perfil do ONNX Runtime por nó ([parseProfile]) e o NNAPI sem a CPU de referência
 * (`npuOnly`): o provedor de cada nó é o que o próprio runtime registrou, não o que se pediu.
 */
internal object OnnxAccel {
    enum class Kind(val id: String) { CPU("cpu"), XNNPACK("xnnpack"), NNAPI("nnapi"), AUTO("auto") }

    data class Plan(
        val kind: Kind = Kind.CPU,
        /** NNAPI sem o dispositivo de referência em CPU: só GPU/NPU/DSP do fabricante (NNAPI_FLAG_CPU_DISABLED). */
        val npuOnly: Boolean = false,
        val fp16: Boolean = false,
        val nchw: Boolean = false,
        /** Threads de cálculo; 0 = até 4, conforme os núcleos. */
        val threads: Int = 0,
    ) {
        /** Precisa do processo não isolado? */
        val needsDriver: Boolean get() = kind == Kind.NNAPI

        fun toJson(): JSONObject = JSONObject().put("accelerator", kind.id).put("npuOnly", npuOnly).put("fp16", fp16).put("nchw", nchw).put("threads", threads)

        companion object {
            fun fromJson(j: JSONObject?): Plan = parse(j ?: JSONObject())
        }
    }

    // nomes como o ONNX Runtime os devolve (medido no aparelho; não são "NNAPI" nem "XNNPACK")
    const val CPU_PROVIDER = "CPUExecutionProvider"
    const val NNAPI_PROVIDER = "NnapiExecutionProvider"
    const val XNNPACK_PROVIDER = "XnnpackExecutionProvider"
    const val WEBGPU_PROVIDER = "WebGpuExecutionProvider"
    const val QNN_PROVIDER = "QNNExecutionProvider"

    fun parse(p: JSONObject): Plan {
        val raw = p.optString("accelerator", "").ifEmpty { "cpu" }.lowercase()
        val kind = Kind.entries.firstOrNull { it.id == raw }
            ?: throw BridgeException("bad_args", "accelerator: ${Kind.entries.joinToString(", ") { it.id }}")
        val npuOnly = p.optBoolean("npuOnly", false)
        val fp16 = p.optBoolean("fp16", false)
        val nchw = p.optBoolean("nchw", false)
        if ((npuOnly || fp16 || nchw) && kind != Kind.NNAPI && kind != Kind.AUTO) {
            throw BridgeException("bad_args", "npuOnly, fp16 e nchw só valem com accelerator 'nnapi' ou 'auto'")
        }
        return Plan(kind, npuOnly, fp16, nchw, p.optInt("threads", 0).coerceIn(0, 16))
    }

    fun nnapiFlags(plan: Plan): EnumSet<NNAPIFlags> {
        val flags = EnumSet.noneOf(NNAPIFlags::class.java)
        if (plan.npuOnly) flags.add(NNAPIFlags.CPU_DISABLED)
        if (plan.fp16) flags.add(NNAPIFlags.USE_FP16)
        if (plan.nchw) flags.add(NNAPIFlags.USE_NCHW)
        return flags
    }

    /**
     * Agrega o perfil do ONNX Runtime (formato Chrome trace: um vetor de eventos; os de `cat` = "Node" e nome terminado em
     * `_kernel_time` trazem `args.provider`). Devolve, por provedor, os nós e os microssegundos, e quantos nós rodaram
     * fora do provedor de CPU.
     */
    fun parseProfile(json: String): JSONObject {
        val events = JSONArray(json)
        val nodes = LinkedHashMap<String, MutableSet<String>>()
        val micros = HashMap<String, Long>()
        val operators = LinkedHashMap<Pair<String, String>, Pair<MutableSet<String>, LongArray>>() // (operador, provedor) -> nós, [microssegundos]
        for (i in 0 until events.length()) {
            val e = events.optJSONObject(i) ?: continue
            if (e.optString("cat") != "Node") continue
            val name = e.optString("name")
            if (!name.endsWith("_kernel_time")) continue
            val provider = e.optJSONObject("args")?.optString("provider").orEmpty().ifEmpty { "desconhecido" }
            nodes.getOrPut(provider) { LinkedHashSet() }.add(name.removeSuffix("_kernel_time"))
            micros[provider] = (micros[provider] ?: 0L) + e.optLong("dur")
            val op = e.optJSONObject("args")?.optString("op_name").orEmpty().ifEmpty { "desconhecido" }.let { if (it.startsWith("NNAPI_")) "bloco entregue ao NNAPI" else it }
            operators.getOrPut(op to provider) { LinkedHashSet<String>() to LongArray(1) }.let { (n, t) -> n += name; t[0] += e.optLong("dur") }
        }
        val providers = JSONObject()
        var accelerated = 0
        var total = 0
        for ((provider, set) in nodes) {
            providers.put(provider, JSONObject().put("nodes", set.size).put("micros", micros[provider] ?: 0L))
            total += set.size
            if (provider != CPU_PROVIDER) accelerated += set.size
        }
        return JSONObject().put("executionProviders", providers).put("nodesTotal", total).put("nodesOutsideCpuProvider", accelerated)
            .put("operators", JSONArray(operators.entries.sortedByDescending { it.value.second[0] }.take(60).map { (k, v) -> JSONObject().put("op", k.first).put("provider", k.second).put("nodes", v.first.size).put("micros", v.second[0]) }))
    }

    /**
     * O que o ONNX Runtime embutido sabe fazer neste aparelho (roda no processo `:acel`, sem abrir modelo nenhum):
     * provedores compilados e os dispositivos que ele enxerga pela API de provedores plugáveis.
     */
    fun ortInfo(): JSONObject {
        val providers = JSONArray()
        OrtEnvironment.getAvailableProviders().forEach { providers.put(it.getName()) }
        val devices = JSONArray()
        var devicesError: String? = null
        try {
            OrtEnvironment.getEnvironment().epDevices.forEach { d ->
                devices.put(
                    JSONObject().put("ep", d.epName).put("vendor", d.epVendor).put("type", d.device.type.toString()).put("deviceVendor", d.device.vendor),
                )
            }
        } catch (e: Throwable) {
            devicesError = "${e.javaClass.simpleName}: ${e.message?.take(200)}"
        }
        return JSONObject().put("providers", providers).put("epDevices", devices).put("epDevicesError", devicesError ?: JSONObject.NULL)
    }

    /**
     * Frase honesta sobre o que o perfil prova. O perfil diz em que PROVEDOR do ONNX Runtime cada nó rodou, não em que
     * dispositivo: o NNAPI não informa qual dispositivo executou o quê. Medido no emulador (só a referência em CPU), um nó
     * foi atribuído ao NNAPI mesmo com NNAPI_FLAG_CPU_DISABLED. Por isso NPU só é compatível quando a sonda do aparelho
     * ([nnapiDeviceProven], de AcceleratorReport) provou um dispositivo NPU/GPU; e mesmo então é compatível, não provado.
     */
    fun verdict(plan: Plan, profile: JSONObject, nnapiDeviceProven: Boolean?): String {
        val outside = profile.optInt("nodesOutsideCpuProvider")
        val total = profile.optInt("nodesTotal")
        val providers = profile.optJSONObject("executionProviders") ?: JSONObject()
        return when {
            total == 0 -> "nenhum nó foi registrado: rode o modelo ao menos uma vez antes de pedir o relatório"
            plan.kind == Kind.CPU -> "todos os $total nós rodaram na CPU (provedor padrão)"
            plan.kind == Kind.XNNPACK && providers.has(XNNPACK_PROVIDER) ->
                "$outside de $total nós rodaram no XNNPACK (CPU otimizada); o resto no provedor padrão"
            plan.kind == Kind.XNNPACK -> "o XNNPACK foi criado, mas nenhum nó foi atribuído a ele: tudo rodou no provedor padrão"
            providers.has(NNAPI_PROVIDER) -> {
                val where = "$outside de $total nós rodaram no provedor NNAPI do ONNX Runtime"
                when (nnapiDeviceProven) {
                    false -> "$where, mas o NNAPI deste aparelho não tem NPU/GPU provada (só a referência em CPU): NÃO foi NPU"
                    null -> "$where; os dispositivos do NNAPI não puderam ser consultados, então isto não prova NPU"
                    true -> "$where; este aparelho tem um dispositivo NPU/GPU provado" +
                        (if (plan.npuOnly) "" else " (sem npuOnly o Android pode ter usado a CPU de referência)") +
                        ", mas o NNAPI não informa qual dispositivo executou cada nó: é compatível com NPU, não prova"
                }
            }
            else -> "o NNAPI foi criado, mas nenhum nó foi atribuído a ele: tudo rodou no provedor padrão"
        }
    }
}

/**
 * Uma sessão do ONNX Runtime dentro de um serviço (isolado ou `:onnxacc`). [profileDir] só existe no processo não
 * isolado: o isolado não tem onde gravar o perfil, e então não mede por nó (diz isso no relatório).
 */
internal class OnnxEngine(private val profileDir: File?) {
    private var session: OrtSession? = null
    private var plan = OnnxAccel.Plan()
    private var profiling = false
    private var report: JSONObject? = null

    fun load(bytes: ByteArray, plan: OnnxAccel.Plan, measure: Boolean = false): JSONObject {
        val before = if (measure) android.os.Debug.getPss() else 0L; val from = System.nanoTime()
        if (plan.kind == OnnxAccel.Kind.AUTO) throw IllegalStateException("auto é resolvido pelo host, não pelo serviço")
        val env = OrtEnvironment.getEnvironment()
        env.setTelemetry(false)
        val threads = if (plan.threads > 0) plan.threads else Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(threads)
            when (plan.kind) {
                OnnxAccel.Kind.CPU, OnnxAccel.Kind.AUTO -> Unit
                OnnxAccel.Kind.XNNPACK -> options.addXnnpack(mapOf("intra_op_num_threads" to threads.toString()))
                OnnxAccel.Kind.NNAPI -> options.addNnapi(OnnxAccel.nnapiFlags(plan))
            }
            if (profileDir != null) {
                profileDir.mkdirs()
                options.enableProfiling(File(profileDir, "perfil").absolutePath)
                profiling = true
            }
            session = env.createSession(bytes, options)
        }
        this.plan = plan
        val s = session!!; val took = (System.nanoTime() - from) / 1e6
        fun describe(info: Map<String, ai.onnxruntime.NodeInfo>) = JSONArray().apply {
            info.forEach { (name, node) ->
                val t = node.info as? TensorInfo
                put(
                    JSONObject().put("name", name).put("type", t?.let { OnnxProtocol.name(it.type) } ?: "não tensor")
                        .put("shape", JSONArray(t?.shape?.toList() ?: emptyList<Long>())),
                )
            }
        }
        return JSONObject().put("inputs", describe(s.inputInfo)).put("outputs", describe(s.outputInfo)).put("loadMs", took)
            .apply { if (measure) put("pssBeforeKb", before).put("pssAfterKb", android.os.Debug.getPss()) }
    }

    fun run(request: JSONObject, all: ByteArray, out: OutputStream): JSONObject {
        val s = session ?: error("modelo não carregado")
        val env = OrtEnvironment.getEnvironment()
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            val inputs = request.getJSONArray("inputs")
            for (i in 0 until inputs.length()) {
                val o = inputs.getJSONObject(i)
                val type = OnnxProtocol.TYPES[o.getString("type")] ?: error("tipo não suportado: ${o.getString("type")}")
                val dims = o.getJSONArray("dims").let { a -> LongArray(a.length()) { a.getLong(it) } }
                val length = o.getInt("length")
                val buffer = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder())
                buffer.put(all, o.getInt("offset"), length).flip()
                tensors[o.getString("name")] = OnnxTensor.createTensor(env, buffer, dims, type)
            }
            val result = JSONArray()
            var offset = 0
            // medição: as mesmas entradas várias vezes, sem a ponte no meio; só a última saída volta
            val times = JSONArray()
            repeat(request.optInt("repeat", 1).coerceIn(1, 500) - 1) { val t = System.nanoTime(); s.run(tensors).close(); times.put((System.nanoTime() - t) / 1e6) }
            val started = System.nanoTime()
            s.run(tensors).use { r ->
                val runMs = (System.nanoTime() - started) / 1e6; times.put(runMs)
                for (entry in r) {
                    val value = entry.value as? OnnxTensor ?: continue
                    val info = value.info
                    val bytes = value.byteBuffer ?: error("saída não numérica: ${entry.key}")
                    val chunk = ByteArray(bytes.remaining()).also { bytes.get(it) }
                    out.write(chunk)
                    result.put(
                        JSONObject().put("name", entry.key).put("type", OnnxProtocol.name(info.type))
                            .put("dims", JSONArray(info.shape.toList())).put("offset", offset).put("length", chunk.size),
                    )
                    offset += chunk.size
                }
                return JSONObject().put("outputs", result).put("runMs", runMs).put("runs", times).apply { if (request.optBoolean("measure")) put("pssKb", android.os.Debug.getPss()) }
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    /** Encerra o perfil (uma vez) e diz em que provedor cada nó rodou. Chamadas seguintes devolvem o mesmo resultado. */
    fun report(): JSONObject {
        report?.let { return it }
        val s = session ?: error("modelo não carregado")
        val result = if (!profiling) {
            JSONObject().put("measured", false).put(
                "reason",
                "este processo é isolado e não tem onde gravar o perfil por nó do ONNX Runtime; só o accelerator 'nnapi' (processo :onnxacc) mede",
            )
        } else {
            val path = s.endProfiling()
            profiling = false
            val file = File(path)
            val parsed = OnnxAccel.parseProfile(file.readText())
            file.delete()
            parsed.put("measured", true)
        }
        report = result
        return result
    }

    fun close() {
        runCatching { session?.close() }
        session = null
    }
}
