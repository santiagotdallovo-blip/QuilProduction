package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Processo ":acel" (não isolado; ver o manifesto): roda só a sonda do NNAPI, com o modelo de teste fixo do Quil. Responde
 * uma vez e se encerra, para não deixar drivers de fabricante carregados.
 */
class AcceleratorProbeService : Service() {
    private val thread = HandlerThread("acel").apply { start() }
    private val messenger by lazy {
        Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                val reply = msg.replyTo ?: return
                val out = Bundle()
                try {
                    out.putString("json", if (msg.what == GpuProtocol.ORT_INFO) OnnxAccel.ortInfo().toString() else AccelNative.nnapiProbe())
                } catch (e: Throwable) {
                    out.putString("error", e.message?.take(2000) ?: e.javaClass.simpleName)
                }
                runCatching { reply.send(Message.obtain(null, GpuProtocol.REPLY).apply { data = out }) }
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        /** Liga, pede a sonda, desliga. Uma queda do processo vira erro claro (e não derruba o Quil). */
        suspend fun probe(context: Context, what: Int = GpuProtocol.NN_PROBE, timeoutMs: Long = 60_000): JSONObject {
            val result = CompletableDeferred<Bundle>()
            val replies = Messenger(object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    result.complete(msg.data)
                }
            })
            val died = BridgeException("sandbox_error", "A sonda do NNAPI derrubou o próprio processo (driver do aparelho); o Quil segue normal")
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val m = Message.obtain(null, what).apply { replyTo = replies }
                    try {
                        Messenger(binder).send(m)
                    } catch (_: Exception) {
                        result.completeExceptionally(died)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) { result.completeExceptionally(died) }
                override fun onBindingDied(name: ComponentName?) { result.completeExceptionally(died) }
                override fun onNullBinding(name: ComponentName?) { result.completeExceptionally(died) }
            }
            val app = context.applicationContext
            if (!app.bindService(Intent(app, AcceleratorProbeService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                throw BridgeException("unavailable", "O Android não criou o processo da sonda")
            }
            try {
                val data = try {
                    withTimeout(timeoutMs) { result.await() }
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    throw BridgeException("timeout", "A sonda do NNAPI passou do tempo limite")
                }
                data.getString("error")?.let { throw BridgeException("accel_error", it) }
                return JSONObject(data.getString("json")!!)
            } finally {
                runCatching { app.unbindService(connection) }
            }
        }
    }
}

/**
 * V5 §12: transforma a sonda do NNAPI (cpp/quil_accel.c) num relatório honesto. Regras:
 *  - "executou" só quando o modelo de teste compilou E executou NAQUELE dispositivo E o resultado bateu com a CPU;
 *  - "nnapi-reference" é a implementação de referência do Android, em software na CPU: não é acelerador;
 *  - um dispositivo do tipo ACCELERATOR é a NPU/DSP/TPU que o fabricante declarou ao Android; só declarar não prova uso;
 *  - SDKs proprietários (QNN da Qualcomm, Samsung ENN, MediaTek NeuroPilot) não passam por aqui: ficam "não verificados".
 */
object AcceleratorReport {
    private const val REFERENCE = "nnapi-reference"

    fun classify(device: JSONObject): String {
        val name = device.optString("name")
        val type = device.optString("type")
        val proven = device.optBoolean("executed") && device.optBoolean("correct")
        return when {
            name == REFERENCE || name.startsWith("$REFERENCE-") -> "software_reference"
            type == "cpu" -> if (proven) "cpu_driver_executed" else "cpu_driver_declared"
            type == "gpu" -> if (proven) "gpu_executed" else "gpu_declared"
            type == "accelerator" -> when {
                proven -> "npu_executed"
                device.optBoolean("executed") -> "npu_wrong_result"
                device.optBoolean("compiled") -> "npu_compiled_not_executed"
                device.optBoolean("fullyConnectedSupported") -> "npu_supported_not_compiled"
                else -> "npu_declared_op_unsupported"
            }
            else -> if (proven) "other_executed" else "other_declared"
        }
    }

    /** Bibliotecas/dispositivos do fabricante presentes (só existência; nada é carregado). */
    fun vendorPresence(exists: (String) -> Boolean = { java.io.File(it).exists() }): JSONObject {
        val probes = mapOf(
            "qualcommQnnHtp" to listOf("/vendor/lib64/libQnnHtp.so", "/system/vendor/lib64/libQnnHtp.so"),
            "qualcommHexagonRpc" to listOf("/vendor/lib64/libcdsprpc.so", "/vendor/lib64/libadsprpc.so", "/dev/fastrpc-cdsp", "/dev/adsprpc-smd"),
            "qualcommSnpe" to listOf("/vendor/lib64/libSNPE.so"),
            "mediatekNeuron" to listOf("/vendor/lib64/libneuron_adapter.so", "/vendor/lib64/libneuronusdk_adapter.mtk.so"),
            "samsungEnn" to listOf("/vendor/lib64/libenn_public_api_cpp.so", "/vendor/lib64/libeden_rt_stub.edgetpu.samsung.so"),
            "googleEdgeTpu" to listOf("/vendor/lib64/libedgetpu_client.google.so"),
        )
        val out = JSONObject()
        for ((k, paths) in probes) out.put(k, paths.any { p -> runCatching { exists(p) }.getOrDefault(false) })
        return out
    }

    fun build(nnapi: JSONObject, sdk: Int, ort: JSONObject? = null): JSONObject {
        val devices = nnapi.optJSONArray("devices") ?: JSONArray()
        val out = JSONArray()
        var npuDeclared = 0
        var npuExecuted = 0
        var gpuExecuted = 0
        for (i in 0 until devices.length()) {
            val d = devices.getJSONObject(i)
            val status = classify(d)
            if (d.optString("type") == "accelerator") npuDeclared++
            if (status == "npu_executed") npuExecuted++
            if (status == "gpu_executed") gpuExecuted++
            out.put(JSONObject(d.toString()).put("status", status))
        }
        val summary = when {
            !nnapi.optBoolean("available") -> "NNAPI indisponível: ${nnapi.optString("reason")}"
            npuExecuted > 0 -> "NPU/DSP verificada: o modelo de teste executou no acelerador com resultado correto"
            npuDeclared > 0 -> "o Android declara NPU/DSP, mas o modelo de teste não executou nela (ver status de cada dispositivo)"
            gpuExecuted > 0 -> "sem NPU/DSP declarada; a GPU executou o modelo de teste pelo NNAPI"
            devices.length() > 0 -> "sem NPU/DSP declarada ao Android; só implementação em CPU"
            else -> "o NNAPI não listou nenhum dispositivo"
        }
        return JSONObject()
            .put("format", "quil-accelerators/1")
            .put("nnapi", JSONObject().put("available", nnapi.optBoolean("available")).put("reason", nnapi.opt("reason") ?: JSONObject.NULL)
                .put("deprecatedSinceAndroid15", sdk >= 35).put("testModel", nnapi.opt("testModel") ?: JSONObject.NULL))
            .put("devices", out)
            .put("npuDeclared", npuDeclared > 0)
            .put("npuExecuted", npuExecuted > 0)
            .put("summary", summary)
            .put("vendorSdks", JSONObject()
                .put("status", "not_verified")
                .put("present", vendorPresence())
                .put("note", "QNN/Hexagon (Qualcomm), ENN (Samsung) e NeuroPilot (MediaTek): o Quil só vê se as bibliotecas existem no aparelho; " +
                    "usá-las exige o SDK do fabricante e um aparelho com o chip (não validado: sem aparelho físico)"))
            // processo próprio ":acel", não isolado (a libneuralnetworks cai em processo isolado); só o modelo de teste do Quil
            .put("isolated", false)
            .put("process", ":acel")
            .put("ort", ortSection(ort))
            .put("qnn", qnnSection(ort))
            .put("recommendation", recommend(npuExecuted > 0 || gpuExecuted > 0, ort))
    }

    private fun hasProvider(ort: JSONObject?, name: String): Boolean {
        val arr = ort?.optJSONArray("providers") ?: return false
        return (0 until arr.length()).any { arr.optString(it) == name }
    }

    /** Provedores do ONNX Runtime embutido (nomes do ORT: CPUExecutionProvider, NnapiExecutionProvider, ...). */
    fun ortSection(ort: JSONObject?): JSONObject {
        if (ort == null) return JSONObject().put("available", false).put("reason", "o ONNX Runtime não foi consultado")
        return JSONObject().put("available", true)
            .put("providers", ort.optJSONArray("providers") ?: JSONArray())
            .put("epDevices", ort.optJSONArray("epDevices") ?: JSONArray())
            .put("epDevicesError", ort.opt("epDevicesError") ?: JSONObject.NULL)
            .put("xnnpack", hasProvider(ort, OnnxAccel.XNNPACK_PROVIDER)).put("nnapi", hasProvider(ort, OnnxAccel.NNAPI_PROVIDER))
            .put("webgpu", hasProvider(ort, OnnxAccel.WEBGPU_PROVIDER))
    }

    /**
     * Qualcomm QNN/Hexagon. Pelo ONNX Runtime só funciona se o provedor QNN estiver COMPILADO no runtime embutido (o
     * pacote `onnxruntime-android` padrão não o traz) E as bibliotecas HTP do fabricante estiverem acessíveis. Pelo NNAPI
     * (provedor `nnapi` com npuOnly) o Hexagon é alcançado quando o fabricante expõe a NPU como dispositivo ACCELERATOR.
     */
    fun qnnSection(ort: JSONObject?): JSONObject {
        val compiled = hasProvider(ort, OnnxAccel.QNN_PROVIDER)
        return JSONObject()
            .put("ortProviderCompiled", compiled)
            .put("vendorLibrariesPresent", vendorPresence().optBoolean("qualcommQnnHtp") || vendorPresence().optBoolean("qualcommHexagonRpc"))
            .put("usableByQuil", false)
            .put("reason", if (compiled) "o provedor QNN está no runtime, mas o Quil não carrega as bibliotecas HTP do fabricante nem foi validado em aparelho Snapdragon"
                else "o ONNX Runtime embutido não tem o provedor QNN; trocar o runtime por um com QNN muda o binário de todos os aparelhos ARM64 e exigiria validar em Snapdragon real (sem aparelho físico, não validado). O Hexagon só é alcançado pelo NNAPI, quando o fabricante o expõe")
    }

    /** O que o Quil recomenda para INFERÊNCIA de modelos .onnx neste aparelho (decisão, não promessa de velocidade). */
    fun recommend(verifiedNnapiDevice: Boolean, ort: JSONObject?): JSONObject {
        val (choice, why) = when {
            verifiedNnapiDevice && hasProvider(ort, OnnxAccel.NNAPI_PROVIDER) ->
                "nnapi" to "o NNAPI tem um dispositivo NPU/GPU que executou o modelo de teste com resultado correto (use accelerator 'nnapi' com npuOnly; exige a permissão accelerator)"
            hasProvider(ort, OnnxAccel.XNNPACK_PROVIDER) -> "xnnpack" to "sem NPU/GPU verificada pelo NNAPI; o XNNPACK é a CPU otimizada e roda no processo isolado"
            else -> "cpu" to "nenhum provedor acelerado disponível"
        }
        return JSONObject().put("modelInference", choice).put("why", why)
            .put("note", "a escolha é por disponibilidade e prova de execução; só o benchmark do seu modelo diz se é mais rápido (Quil.models.report e medições de runMs)")
    }

    /** Há um dispositivo NNAPI que não é a referência em CPU e provou executar o modelo de teste (NPU ou GPU)? */
    fun hasVerifiedAccelerator(report: JSONObject): Boolean {
        val devices = report.optJSONArray("devices") ?: return false
        return (0 until devices.length()).any { i ->
            val st = devices.optJSONObject(i)?.optString("status")
            st == "npu_executed" || st == "gpu_executed"
        }
    }

    @Volatile private var cache: JSONObject? = null
    @Volatile private var cachedAt = 0L

    /**
     * Relatório vigente. A sonda compila um modelo em cada acelerador: o resultado vale enquanto o Quil estiver aberto
     * ([refresh] refaz, no máximo uma vez por minuto), para nenhum app recriar o processo `:acel` em laço.
     * Devolve o relatório e se veio do cache.
     */
    suspend fun current(context: Context, refresh: Boolean = false): Pair<JSONObject, Boolean> {
        val cached = cache
        val fresh = refresh && System.currentTimeMillis() - cachedAt > 60_000
        if (cached != null && !fresh) return JSONObject(cached.toString()) to true
        val nn = AcceleratorProbeService.probe(context)
        // o runtime ONNX pode faltar ou cair: o relatório do NNAPI não depende dele
        val ort = runCatching { AcceleratorProbeService.probe(context, GpuProtocol.ORT_INFO) }.getOrNull()
        val report = build(nn, android.os.Build.VERSION.SDK_INT, ort)
        cache = report
        cachedAt = System.currentTimeMillis()
        return JSONObject(report.toString()) to false
    }
}
