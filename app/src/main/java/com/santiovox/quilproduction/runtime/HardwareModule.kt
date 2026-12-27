package com.santiovox.quilproduction.runtime

import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.UUID

/** `Quil.hardware` (perfil e temperatura) e `Quil.compute.gpu` (compute shaders num processo isolado). */
object HardwareModule {
    private const val GPU_KEY = "gpu"

    private val opening = java.util.WeakHashMap<Any, Mutex>() // só a thread principal mexe

    /** A sessão de GPU do app, uma só: quem pede enquanto a primeira ainda abre espera por ela. */
    private suspend fun gpuSession(ctx: BridgeContext): Pair<String, GpuSession> = opening.getOrPut(ctx.streams) { Mutex() }.withLock {
        val existing = ctx.streams.findPrefix(GPU_KEY)
        if (existing != null) {
            val s = ctx.streams.get(existing) as? GpuSession
            if (s != null && !s.dead) return@withLock existing to s
            ctx.streams.close(existing)
        }
        val sid = ctx.streams.newId(GPU_KEY)
        val session = IsolatedBinding.open { GpuSession(ctx.services.context, sid) }
        ctx.streams.registerOrClose(sid, session)
        sid to session
    }

    /** Valida o pedido de um compute shader; devolve o pedido para o processo isolado e os dados de entrada. */
    fun gpuRequest(p: JSONObject, decode: (Any?) -> ByteArray): Pair<JSONObject, List<ByteArray>> {
        val shader = p.optString("shader", "")
        if (shader.isEmpty() || shader.length > GpuProtocol.MAX_SHADER_CHARS || !shader.trimStart().startsWith("#version 3")) {
            throw BridgeException("bad_args", "shader: GLSL ES começando com \"#version 310 es\", até 64 KB")
        }
        val dispatch = p.optJSONArray("dispatch") ?: throw BridgeException("bad_args", "dispatch: [x, y, z]")
        if (dispatch.length() !in 1..3) throw BridgeException("bad_args", "dispatch: de 1 a 3 números")
        val buffers = p.optJSONArray("buffers") ?: throw BridgeException("bad_args", "Informe buffers")
        if (buffers.length() !in 1..GpuProtocol.MAX_BUFFERS) throw BridgeException("bad_args", "de 1 a ${GpuProtocol.MAX_BUFFERS} buffers")
        val specs = JSONArray()
        val data = ArrayList<ByteArray>()
        val bindings = HashSet<Int>()
        var total = 0L
        for (i in 0 until buffers.length()) {
            val b = buffers.optJSONObject(i) ?: throw BridgeException("bad_args", "buffer inválido")
            val binding = b.optInt("binding", -1)
            if (binding !in 0 until GpuProtocol.MAX_BUFFERS || !bindings.add(binding)) throw BridgeException("bad_args", "binding de 0 a 7, sem repetir")
            val bytes = if (b.has("b64")) decode(b.get("b64")) else null
            val size = bytes?.size ?: b.optInt("size", 0)
            if (size <= 0 || size % 4 != 0) throw BridgeException("bad_args", "cada buffer precisa de dados ou size, em múltiplos de 4 bytes")
            total += size
            if (total > GpuProtocol.MAX_BYTES) throw BridgeException("too_large", "Buffers maiores que 128 MB")
            if (bytes != null) data.add(bytes)
            specs.put(JSONObject().put("binding", binding).put("size", size).put("hasData", bytes != null).put("read", b.optBoolean("read", false)))
        }
        val request = JSONObject().put("shader", shader).put("dispatch", dispatch).put("buffers", specs)
        return request to data
    }

    /**
     * V5 §14: valida o pedido Vulkan. Código: `glsl` ("#version 4xx", compilado no processo isolado) ou `spirvB64`.
     * Buffers na ordem dos bindings 0..n-1 (set 0). Devolve o pedido e os bytes (código + dados) na ordem do arquivo.
     */
    fun vulkanRequest(p: JSONObject, decode: (Any?) -> ByteArray): Pair<JSONObject, List<ByteArray>> {
        val glsl = p.optString("glsl", "")
        val code: ByteArray
        val type: String
        if (glsl.isNotEmpty()) {
            if (glsl.length > GpuProtocol.MAX_SHADER_CHARS || !glsl.trimStart().startsWith("#version 4")) {
                throw BridgeException("bad_args", "glsl: GLSL para Vulkan começando com \"#version 450\", até 64 KB")
            }
            code = glsl.toByteArray(Charsets.UTF_8); type = "glsl"
        } else {
            code = p.opt("spirvB64")?.takeIf { it != JSONObject.NULL && it != "" }?.let(decode) ?: throw BridgeException("bad_args", "Informe glsl ou spirvB64")
            if (code.size > GpuProtocol.MAX_SPIRV_BYTES || code.size % 4 != 0) throw BridgeException("bad_args", "SPIR-V inválido ou maior que 4 MB")
            type = "spirv"
        }
        val dispatch = p.optJSONArray("dispatch") ?: throw BridgeException("bad_args", "dispatch: [x, y, z]")
        val buffers = p.optJSONArray("buffers") ?: throw BridgeException("bad_args", "Informe buffers")
        if (buffers.length() !in 1..GpuProtocol.MAX_BUFFERS) throw BridgeException("bad_args", "de 1 a ${GpuProtocol.MAX_BUFFERS} buffers")
        val specs = JSONArray()
        val data = ArrayList<ByteArray>().apply { add(code) }
        var total = 0L
        for (i in 0 until buffers.length()) {
            val b = buffers.optJSONObject(i) ?: throw BridgeException("bad_args", "buffer inválido")
            if (b.has("binding") && b.optInt("binding") != i) throw BridgeException("bad_args", "no Vulkan os buffers vão na ordem dos bindings 0..n-1")
            val bytes = if (b.has("b64")) decode(b.get("b64")) else null
            val size = bytes?.size ?: b.optInt("size", 0)
            if (size <= 0 || size % 4 != 0) throw BridgeException("bad_args", "cada buffer precisa de dados ou size, em múltiplos de 4 bytes")
            total += size
            if (total > GpuProtocol.MAX_BYTES) throw BridgeException("too_large", "Buffers maiores que 128 MB")
            if (bytes != null) data.add(bytes)
            specs.put(JSONObject().put("size", size).put("hasData", bytes != null).put("read", b.optBoolean("read", false)))
        }
        val push = p.opt("pushB64")?.takeIf { it != JSONObject.NULL && it != "" }?.let(decode)
        if (push != null && (push.size > 128 || push.size % 4 != 0)) throw BridgeException("bad_args", "push: até 128 bytes, múltiplos de 4")
        val request = JSONObject().put("codeType", type).put("codeBytes", code.size).put("dispatch", dispatch).put("buffers", specs)
        if (push != null) request.put("push", java.util.Base64.getEncoder().encodeToString(push))
        return request to data
    }

    /**
     * V5 §15: valida o pedido OpenCL. `source` (OpenCL C 1.2, até 64 KB), `kernel` (nome), `args` na ordem do kernel:
     * {buffer: {b64|size, read}} | {int: n} | {float: x}; `global` [x,y,z] e `local` opcional.
     */
    fun openclRequest(p: JSONObject, decode: (Any?) -> ByteArray): Pair<JSONObject, List<ByteArray>> {
        val source = p.optString("source", "")
        if (source.isBlank() || source.length > GpuProtocol.MAX_SHADER_CHARS || !source.contains("__kernel") && !source.contains("kernel ")) {
            throw BridgeException("bad_args", "source: código OpenCL C com __kernel, até 64 KB")
        }
        val kernel = p.optString("kernel", "")
        if (!Regex("[A-Za-z_][A-Za-z0-9_]{0,63}").matches(kernel)) throw BridgeException("bad_args", "kernel: nome da função __kernel")
        val args = p.optJSONArray("args") ?: throw BridgeException("bad_args", "Informe args")
        if (args.length() !in 1..GpuProtocol.MAX_CL_ARGS) throw BridgeException("bad_args", "de 1 a ${GpuProtocol.MAX_CL_ARGS} argumentos")
        fun dims(name: String, required: Boolean): JSONArray? {
            val a = p.optJSONArray(name) ?: if (required) throw BridgeException("bad_args", "$name: [x, y, z]") else return null
            if (a.length() !in 1..3) throw BridgeException("bad_args", "$name: de 1 a 3 números")
            for (i in 0 until a.length()) if (a.optLong(i, 0) !in 1..(1L shl 30)) throw BridgeException("bad_args", "$name: números de 1 a 2^30")
            return a
        }
        val global = dims("global", true)!!
        val local = dims("local", false)
        if (local != null && local.length() != global.length()) throw BridgeException("bad_args", "local precisa ter as mesmas dimensões que global")
        val specs = JSONArray()
        val data = ArrayList<ByteArray>()
        var total = 0L
        var buffers = 0
        for (i in 0 until args.length()) {
            val a = args.optJSONObject(i) ?: throw BridgeException("bad_args", "argumento $i inválido")
            when {
                a.has("buffer") -> {
                    val b = a.optJSONObject("buffer") ?: throw BridgeException("bad_args", "argumento $i: buffer precisa ser um objeto")
                    val bytes = if (b.has("b64")) decode(b.get("b64")) else null
                    val size = bytes?.size ?: b.optInt("size", 0)
                    if (size <= 0) throw BridgeException("bad_args", "argumento $i: buffer precisa de dados ou size")
                    total += size
                    if (total > GpuProtocol.MAX_BYTES) throw BridgeException("too_large", "Buffers maiores que 128 MB")
                    if (++buffers > GpuProtocol.MAX_BUFFERS) throw BridgeException("bad_args", "até ${GpuProtocol.MAX_BUFFERS} buffers")
                    if (bytes != null) data.add(bytes)
                    specs.put(JSONObject().put("kind", "buffer").put("size", size).put("hasData", bytes != null).put("read", b.optBoolean("read", false)))
                }
                a.has("int") -> {
                    val v = a.optLong("int", Long.MIN_VALUE)
                    if (v !in Int.MIN_VALUE..Int.MAX_VALUE) throw BridgeException("bad_args", "argumento $i: int de 32 bits")
                    specs.put(JSONObject().put("kind", "int").put("value", v))
                }
                a.has("float") -> {
                    val v = a.optDouble("float", Double.NaN)
                    if (v.isNaN()) throw BridgeException("bad_args", "argumento $i: float")
                    specs.put(JSONObject().put("kind", "float").put("value", v))
                }
                else -> throw BridgeException("bad_args", "argumento $i: use {buffer}, {int} ou {float}")
            }
        }
        val request = JSONObject().put("source", source).put("kernel", kernel).put("args", specs).put("global", global)
        if (local != null) request.put("local", local)
        return request to data
    }

    /**
     * O processo isolado não é confiável (um shader pode explorar o driver): a resposta só vale se cada saída for um
     * buffer pedido com read=true, no tamanho pedido, em sequência, e o arquivo tiver exatamente esse total.
     */
    fun checkedOutputs(what: Int, request: JSONObject, reply: JSONObject, outFile: File): JSONArray {
        val expected = ArrayList<Pair<Int, Int>>() // binding/índice -> tamanho, na ordem do arquivo
        when (what) {
            GpuProtocol.CL_RUN -> request.getJSONArray("args").let { a -> for (i in 0 until a.length()) a.getJSONObject(i).takeIf { it.optString("kind") == "buffer" && it.optBoolean("read") }?.let { expected += i to it.getInt("size") } }
            GpuProtocol.RUN -> request.getJSONArray("buffers").let { a -> (0 until a.length()).map { a.getJSONObject(it) }.filter { it.optBoolean("read") }.forEach { expected += it.getInt("binding") to it.getInt("size") } }
            else -> request.getJSONArray("buffers").let { a -> for (i in 0 until a.length()) a.getJSONObject(i).takeIf { it.optBoolean("read") }?.let { expected += i to it.getInt("size") } }
        }
        val got = reply.optJSONArray("outputs") ?: JSONArray()
        val bad = BridgeException("sandbox_error", "O processo da GPU devolveu saídas que não correspondem ao pedido")
        if (got.length() != expected.size) throw bad
        val out = JSONArray()
        var offset = 0L
        for ((i, e) in expected.withIndex()) {
            val o = got.optJSONObject(i) ?: throw bad
            if (o.optInt("binding", -1) != e.first || o.optLong("size", -1) != e.second.toLong() || o.optLong("offset", -1) != offset) throw bad
            out.put(JSONObject().put("binding", e.first).put("offset", offset).put("size", e.second))
            offset += e.second
        }
        if (outFile.length() != offset) throw bad
        return out
    }

    /** Envia ao processo isolado com os dados por arquivo; devolve a resposta com os buffers lidos em base64. */
    private suspend fun isolatedRun(ctx: BridgeContext, what: Int, request: JSONObject, inputs: List<ByteArray>, timeout: Long): JSONObject {
        val (sid, session) = withContext(Dispatchers.Main.immediate) { gpuSession(ctx) }
        val work = File(ctx.services.context.cacheDir, "gpu/${UUID.randomUUID()}")
        try {
            val inFile = File(work, "in.bin")
            val outFile = File(work, "out.bin")
            withContext(Dispatchers.IO) {
                work.mkdirs()
                inFile.outputStream().use { out -> inputs.forEach { out.write(it) } }
                outFile.createNewFile()
            }
            val reply = try {
                ParcelFileDescriptor.open(inFile, ParcelFileDescriptor.MODE_READ_ONLY).use { inFd ->
                    ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_WRITE).use { outFd ->
                        session.request(what, Bundle().apply {
                            putString("request", request.put("timeout", timeout).toString())
                            putParcelable("in", inFd)
                            putParcelable("out", outFd)
                        }, timeout + 15_000)
                    }
                }
            } catch (e: BridgeException) {
                if (e.code == "timeout" || e.code == "sandbox_error") ctx.streams.close(sid)
                throw e
            }
            val outputs = checkedOutputs(what, request, reply, outFile)
            val data = withContext(Dispatchers.IO) { outFile.readBytes() }
            for (i in 0 until outputs.length()) {
                val o = outputs.getJSONObject(i)
                o.put("b64", ctx.blob(data, o.getInt("offset"), o.getInt("size")))
                o.remove("offset")
            }
            return reply.put("outputs", outputs)
        } finally {
            work.wipe()
        }
    }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["compute.vulkanInfo"] = BridgeMethod { ctx, _ ->
            val (_, session) = withContext(Dispatchers.Main.immediate) { gpuSession(ctx) }
            session.request(GpuProtocol.VK_INFO, Bundle(), 20_000).put("isolated", true)
        }

        m["compute.vulkanRun"] = BridgeMethod { ctx, p ->
            val (request, inputs) = vulkanRequest(p) { ctx.bytes(it) }
            val timeout = p.optLong("timeout", 30_000).coerceIn(1_000, 300_000)
            isolatedRun(ctx, GpuProtocol.VK_RUN, request, inputs, timeout).put("backend", "vulkan").put("isolated", true)
        }

        m["compute.openclInfo"] = BridgeMethod { ctx, _ ->
            val (_, session) = withContext(Dispatchers.Main.immediate) { gpuSession(ctx) }
            session.request(GpuProtocol.CL_INFO, Bundle(), 20_000).put("isolated", true)
        }

        m["compute.openclRun"] = BridgeMethod { ctx, p ->
            val (request, inputs) = openclRequest(p) { ctx.bytes(it) }
            val timeout = p.optLong("timeout", 30_000).coerceIn(1_000, 300_000)
            isolatedRun(ctx, GpuProtocol.CL_RUN, request, inputs, timeout).put("backend", "opencl").put("isolated", true)
        }

        // V5 §12: aceleradores declarados pelo Android (NNAPI) e prova de execução de um modelo de teste em cada um.
        m["compute.accelerators"] = BridgeMethod { ctx, p ->
            val (report, cached) = withContext(Dispatchers.Main.immediate) { AcceleratorReport.current(ctx.services.context, p.optBoolean("refresh")) }
            if (cached) report.put("cached", true) else report
        }

        m["hardware.profile"] = BridgeMethod { ctx, _ -> withContext(Dispatchers.IO) { HardwareProfile.profile(ctx.services.context) } }

        // M-01: a decisão pronta (faixa, motivo e escolhas), com a troca que o usuário fez em Ajustes ou em Detalhes
        m["hardware.tier"] = BridgeMethod { ctx, _ -> withContext(Dispatchers.IO) { DeviceTier.current(ctx.services.context, ctx.app.id) } }

        m["hardware.thermal"] = BridgeMethod { ctx, _ -> HardwareProfile.thermal(ctx.services.context) }

        // Avisa quando o Android muda o nível de aquecimento (evento "hardware.thermal").
        m["hardware.watchThermal"] = BridgeMethod { ctx, _ ->
            if (Build.VERSION.SDK_INT < 29) throw BridgeException("unsupported", "O estado térmico exige Android 10 ou mais novo")
            val power = ctx.services.context.getSystemService(PowerManager::class.java)
            val sid = ctx.streams.newId("thr")
            val listener = PowerManager.OnThermalStatusChangedListener {
                ctx.streams.emit(sid, "hardware.thermal", HardwareProfile.thermal(ctx.services.context))
            }
            power.addThermalStatusListener(ctx.services.context.mainExecutor, listener)
            ctx.streams.registerOrClose(sid, Closeable { power.removeThermalStatusListener(listener) })
            JSONObject().put("sid", sid)
        }

        m["compute.gpuInfo"] = BridgeMethod { ctx, _ ->
            val (_, session) = withContext(Dispatchers.Main.immediate) { gpuSession(ctx) }
            session.request(GpuProtocol.INFO, Bundle(), 20_000).put("isolated", true)
        }

        m["compute.gpuRun"] = BridgeMethod { ctx, p ->
            val (request, inputs) = gpuRequest(p) { ctx.bytes(it) }
            val timeout = p.optLong("timeout", 30_000).coerceIn(1_000, 300_000)
            val (sid, session) = withContext(Dispatchers.Main.immediate) { gpuSession(ctx) }
            val work = File(ctx.services.context.cacheDir, "gpu/${UUID.randomUUID()}")
            try {
                val inFile = File(work, "in.bin")
                val outFile = File(work, "out.bin")
                withContext(Dispatchers.IO) {
                    work.mkdirs()
                    inFile.outputStream().use { out -> inputs.forEach { out.write(it) } }
                    outFile.createNewFile()
                }
                val reply = try {
                    ParcelFileDescriptor.open(inFile, ParcelFileDescriptor.MODE_READ_ONLY).use { inFd ->
                        ParcelFileDescriptor.open(outFile, ParcelFileDescriptor.MODE_READ_WRITE).use { outFd ->
                            session.request(
                                GpuProtocol.RUN,
                                Bundle().apply {
                                    putString("request", request.toString())
                                    putParcelable("in", inFd)
                                    putParcelable("out", outFd)
                                },
                                timeout,
                            )
                        }
                    }
                } catch (e: BridgeException) {
                    // processo morto ou travado: o próximo pedido cria outro
                    if (e.code == "timeout" || e.code == "sandbox_error") ctx.streams.close(sid)
                    throw e
                }
                val outputs = checkedOutputs(GpuProtocol.RUN, request, reply, outFile)
                reply.put("outputs", outputs)
                val data = withContext(Dispatchers.IO) { outFile.readBytes() }
                for (i in 0 until outputs.length()) {
                    val o = outputs.getJSONObject(i)
                    val from = o.getInt("offset")
                    o.put("b64", ctx.blob(data, from, o.getInt("size")))
                    o.remove("offset")
                }
                reply.put("backend", "gles-compute")
            } finally {
                work.wipe()
            }
        }
    }
}
