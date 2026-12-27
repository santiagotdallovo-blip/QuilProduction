package com.santiovox.quilproduction

import ai.onnxruntime.providers.NNAPIFlags
import com.santiovox.quilproduction.runtime.AcceleratorReport
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.OnnxAccel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** V5 §12 (NPU e aceleração): escolha do provedor, leitura do perfil por nó e o que o relatório afirma (e não afirma). */
class OnnxAccelTest {
    private fun code(block: () -> Unit): String = try {
        block()
        "ok"
    } catch (e: BridgeException) {
        e.code
    }

    @Test
    fun defaultIsIsolatedCpuAndOnlyNnapiNeedsTheDriverProcess() {
        val plan = OnnxAccel.parse(JSONObject())
        assertEquals(OnnxAccel.Kind.CPU, plan.kind)
        assertFalse(plan.needsDriver)
        assertEquals(OnnxAccel.Kind.CPU, OnnxAccel.parse(JSONObject().put("accelerator", "")).kind)
        assertFalse(OnnxAccel.parse(JSONObject().put("accelerator", "xnnpack")).needsDriver)
        assertTrue(OnnxAccel.parse(JSONObject().put("accelerator", "NNAPI")).needsDriver)
        // 'auto' é resolvido pelo host em planos concretos: ele mesmo nunca é o plano de um serviço
        assertFalse(OnnxAccel.parse(JSONObject().put("accelerator", "auto")).needsDriver)
    }

    @Test
    fun invalidRequestsAreRefusedBeforeAnyProcessStarts() {
        assertEquals("bad_args", code { OnnxAccel.parse(JSONObject().put("accelerator", "qnn")) })
        assertEquals("bad_args", code { OnnxAccel.parse(JSONObject().put("accelerator", "gpu")) })
        // opções do NNAPI num provedor que não as tem: erro, em vez de ignorar em silêncio
        assertEquals("bad_args", code { OnnxAccel.parse(JSONObject().put("accelerator", "cpu").put("npuOnly", true)) })
        assertEquals("bad_args", code { OnnxAccel.parse(JSONObject().put("accelerator", "xnnpack").put("fp16", true)) })
        assertEquals("ok", code { OnnxAccel.parse(JSONObject().put("accelerator", "auto").put("npuOnly", true)) })
    }

    @Test
    fun nnapiFlagsFollowTheOptions() {
        assertTrue(OnnxAccel.nnapiFlags(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI)).isEmpty())
        val all = OnnxAccel.nnapiFlags(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true, fp16 = true, nchw = true))
        assertEquals(setOf(NNAPIFlags.CPU_DISABLED, NNAPIFlags.USE_FP16, NNAPIFlags.USE_NCHW), all)
        // nunca CPU_ONLY: pedir só a referência em CPU não é aceleração
        assertFalse(NNAPIFlags.CPU_ONLY in all)
    }

    @Test
    fun planSurvivesTheTripToTheService() {
        val plan = OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true, fp16 = true)
        assertEquals(plan, OnnxAccel.Plan.fromJson(JSONObject(plan.toJson().toString())))
    }

    private fun event(name: String, provider: String, dur: Long, cat: String = "Node") =
        JSONObject().put("cat", cat).put("name", name).put("dur", dur).put("args", JSONObject().put("provider", provider).put("op_name", "x"))

    @Test
    fun profileIsAggregatedByProvider() {
        val events = JSONArray()
            .put(event("model_loading_uri", "", 10, cat = "Session"))
            .put(event("mul_kernel_time", OnnxAccel.CPU_PROVIDER, 40))
            .put(event("mul_kernel_time", OnnxAccel.CPU_PROVIDER, 60)) // segunda inferência: o mesmo nó não conta de novo
            .put(event("NNAPI_partition_kernel_time", OnnxAccel.NNAPI_PROVIDER, 25))
            .put(event("soma_fence_before", OnnxAccel.CPU_PROVIDER, 1)) // não é de execução de kernel
        val r = OnnxAccel.parseProfile(events.toString())
        val p = r.getJSONObject("executionProviders")
        assertEquals(1, p.getJSONObject(OnnxAccel.CPU_PROVIDER).getInt("nodes"))
        assertEquals(100L, p.getJSONObject(OnnxAccel.CPU_PROVIDER).getLong("micros"))
        assertEquals(1, p.getJSONObject(OnnxAccel.NNAPI_PROVIDER).getInt("nodes"))
        assertEquals(2, r.getInt("nodesTotal"))
        assertEquals(1, r.getInt("nodesOutsideCpuProvider"))
        assertEquals(0, OnnxAccel.parseProfile("[]").getInt("nodesTotal"))
    }

    private fun profile(cpu: Int, other: String?, otherNodes: Int): JSONObject {
        val p = JSONObject().put(OnnxAccel.CPU_PROVIDER, JSONObject().put("nodes", cpu).put("micros", 1))
        if (other != null) p.put(other, JSONObject().put("nodes", otherNodes).put("micros", 1))
        return JSONObject().put("executionProviders", p).put("nodesTotal", cpu + otherNodes).put("nodesOutsideCpuProvider", otherNodes)
    }

    @Test
    fun verdictNeverClaimsMoreThanTheProfileProves() {
        val cpuPlan = OnnxAccel.Plan(OnnxAccel.Kind.CPU)
        assertTrue(OnnxAccel.verdict(cpuPlan, profile(3, null, 0), null).contains("na CPU"))
        assertTrue(OnnxAccel.verdict(cpuPlan, JSONObject().put("nodesTotal", 0), null).contains("rode o modelo"))
        // XNNPACK pedido, nada atribuído: diz que não acelerou
        val xnn = OnnxAccel.Plan(OnnxAccel.Kind.XNNPACK)
        assertTrue(OnnxAccel.verdict(xnn, profile(3, null, 0), null).contains("nenhum nó foi atribuído"))
        assertTrue(OnnxAccel.verdict(xnn, profile(2, OnnxAccel.XNNPACK_PROVIDER, 3), null).contains("3 de 5"))
        // MEDIDO no emulador: com npuOnly e só a referência em CPU, o nó foi para o NNAPI do mesmo jeito. Nó no NNAPI sem
        // NPU/GPU provada pela sonda NÃO é NPU, com ou sem npuOnly.
        for (npuOnly in listOf(false, true)) {
            val plan = OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = npuOnly)
            val none = OnnxAccel.verdict(plan, profile(0, OnnxAccel.NNAPI_PROVIDER, 1), false)
            assertTrue(none, none.contains("NÃO foi NPU"))
            val unknown = OnnxAccel.verdict(plan, profile(0, OnnxAccel.NNAPI_PROVIDER, 1), null)
            assertTrue(unknown, unknown.contains("não prova NPU"))
        }
        // com um dispositivo provado: só "compatível", nunca "provado" (o NNAPI não diz qual dispositivo rodou cada nó)
        val yes = OnnxAccel.verdict(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true), profile(0, OnnxAccel.NNAPI_PROVIDER, 2), true)
        assertTrue(yes, yes.contains("compatível com NPU, não prova") && !yes.contains("CPU de referência"))
        assertTrue(OnnxAccel.verdict(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI), profile(0, OnnxAccel.NNAPI_PROVIDER, 2), true).contains("CPU de referência"))
        assertTrue(OnnxAccel.verdict(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true), profile(2, null, 0), true).contains("nenhum nó foi atribuído"))
    }

    private fun ort(vararg providers: String) = JSONObject().put("providers", JSONArray(providers.toList())).put("epDevices", JSONArray())

    @Test
    fun reportRecommendsOnlyWhatWasProvenAndSaysWhyQnnIsOff() {
        val emulator = JSONObject().put("available", true).put("devices", JSONArray()
            .put(JSONObject().put("name", "nnapi-reference").put("type", "cpu").put("fullyConnectedSupported", true).put("compiled", true).put("executed", true).put("correct", true)))
        val r = AcceleratorReport.build(emulator, 37, ort(OnnxAccel.CPU_PROVIDER, OnnxAccel.NNAPI_PROVIDER, OnnxAccel.XNNPACK_PROVIDER, OnnxAccel.WEBGPU_PROVIDER))
        assertEquals("xnnpack", r.getJSONObject("recommendation").getString("modelInference"))
        assertTrue(r.getJSONObject("ort").getBoolean("xnnpack") && r.getJSONObject("ort").getBoolean("nnapi") && r.getJSONObject("ort").getBoolean("webgpu"))
        val qnn = r.getJSONObject("qnn")
        assertFalse(qnn.getBoolean("ortProviderCompiled"))
        assertFalse(qnn.getBoolean("usableByQuil"))
        assertTrue(qnn.getString("reason").contains("não tem o provedor QNN"))
        // sem consultar o ONNX Runtime o relatório do NNAPI continua válido e recomenda CPU
        val bare = AcceleratorReport.build(emulator, 37)
        assertFalse(bare.getJSONObject("ort").getBoolean("available"))
        assertEquals("cpu", bare.getJSONObject("recommendation").getString("modelInference"))

        val phone = JSONObject().put("available", true).put("devices", JSONArray()
            .put(JSONObject().put("name", "eden-drv").put("type", "accelerator").put("fullyConnectedSupported", true).put("compiled", true).put("executed", true).put("correct", true)))
        val rp = AcceleratorReport.build(phone, 33, ort(OnnxAccel.CPU_PROVIDER, OnnxAccel.NNAPI_PROVIDER, OnnxAccel.XNNPACK_PROVIDER, OnnxAccel.WEBGPU_PROVIDER))
        assertEquals("nnapi", rp.getJSONObject("recommendation").getString("modelInference"))
        assertTrue(AcceleratorReport.hasVerifiedAccelerator(rp))
        assertFalse(AcceleratorReport.hasVerifiedAccelerator(r))
        // NPU provada pelo NNAPI, mas o runtime não tem o provedor NNAPI: não recomenda o que não pode usar
        assertEquals("xnnpack", AcceleratorReport.build(phone, 33, ort(OnnxAccel.CPU_PROVIDER, OnnxAccel.XNNPACK_PROVIDER)).getJSONObject("recommendation").getString("modelInference"))
        // um provedor QNN compilado ainda não torna o QNN utilizável pelo Quil
        val withQnn = AcceleratorReport.build(phone, 33, ort(OnnxAccel.CPU_PROVIDER, OnnxAccel.QNN_PROVIDER)).getJSONObject("qnn")
        assertTrue(withQnn.getBoolean("ortProviderCompiled"))
        assertFalse(withQnn.getBoolean("usableByQuil"))
    }

    @Test
    fun failingTheExplicitRequestIsNotSilentlyDowngraded() {
        // regra do host: só o 'auto' recua; qualquer outro pedido mantém o provedor pedido (ver ModelsModule)
        for (k in listOf("cpu", "xnnpack", "nnapi")) assertFalse(OnnxAccel.parse(JSONObject().put("accelerator", k)).kind == OnnxAccel.Kind.AUTO)
        try {
            OnnxAccel.parse(JSONObject().put("accelerator", "x"))
            fail()
        } catch (_: BridgeException) {
        }
    }
}
