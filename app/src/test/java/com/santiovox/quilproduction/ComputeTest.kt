package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.AcceleratorReport
import com.santiovox.quilproduction.runtime.BinaryFrame
import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.HardwareModule
import com.santiovox.quilproduction.runtime.HardwareProfile
import com.santiovox.quilproduction.runtime.LlmModule
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

class ComputeTest {
    private fun request(vararg change: Pair<String, Any?>): JSONObject {
        val p = JSONObject().put("shader", "#version 310 es\nvoid main(){}").put("dispatch", JSONArray(listOf(1)))
            .put("buffers", JSONArray().put(JSONObject().put("binding", 0).put("size", 16).put("read", true)))
        for ((key, value) in change) if (value == null) p.remove(key) else p.put(key, value)
        return p
    }

    private fun code(p: JSONObject): String = try {
        HardwareModule.gpuRequest(p) { BinaryFrame.resolve(it, emptyList()) }
        "ok"
    } catch (e: BridgeException) {
        e.code
    }

    @Test
    fun gpuRequestsAreValidatedBeforeReachingTheDriver() {
        assertEquals("ok", code(request()))
        assertEquals("bad_args", code(request("shader" to "void main(){}")))
        assertEquals("bad_args", code(request("shader" to "#version 310 es\n" + "x".repeat(70_000))))
        assertEquals("bad_args", code(request("dispatch" to JSONArray(listOf(1, 1, 1, 1)))))
        assertEquals("bad_args", code(request("buffers" to JSONArray())))
        val repeated = JSONArray().put(JSONObject().put("binding", 1).put("size", 4)).put(JSONObject().put("binding", 1).put("size", 4))
        assertEquals("bad_args", code(request("buffers" to repeated)))
        assertEquals("bad_args", code(request("buffers" to JSONArray().put(JSONObject().put("binding", 8).put("size", 4)))))
        assertEquals("bad_args", code(request("buffers" to JSONArray().put(JSONObject().put("binding", 0).put("size", 6)))))
        assertEquals("too_large", code(request("buffers" to JSONArray().put(JSONObject().put("binding", 0).put("size", 200 * 1024 * 1024)))))
    }

    @Test
    fun threadsLeaveRoomForTheSystem() {
        assertEquals(4, HardwareProfile.recommendedThreads(List(6) { 3_000_000L }))
        assertEquals(6, HardwareProfile.recommendedThreads(listOf(3_300_000L) + List(5) { 3_000_000L } + List(2) { 2_000_000L }))
        assertEquals(4, HardwareProfile.recommendedThreads(List(4) { 2_800_000L } + List(4) { 1_800_000L }))
        assertEquals(1, HardwareProfile.recommendedThreads(List(2) { 0L }))
        assertEquals(8, HardwareProfile.recommendedThreads(List(16) { 3_000_000L }))
    }

    @Test
    fun cpuFeaturesComeOnlyFromTheKernelList() {
        val arm = "processor : 0\nFeatures\t: fp asimd aes sha2 asimddp i8mm bf16\nCPU part : 0xd0b\n"
        assertEquals(listOf("asimd", "asimddp", "i8mm", "bf16", "aes", "sha2"), HardwareProfile.cpuFeatures(arm))
        assertEquals(emptyList<String>(), HardwareProfile.cpuFeatures("sem nada"))
    }

    @Test
    fun onlyGgufFilesAreHandedToTheNativeLoader() {
        val dir = File(System.getProperty("java.io.tmpdir"), "quil-gguf-${System.nanoTime()}").apply { mkdirs() }
        try {
            val good = File(dir, "a.gguf").apply { writeBytes("GGUF".toByteArray() + ByteArray(8)) }
            val bad = File(dir, "b.gguf").apply { writeBytes("ELF!".toByteArray()) }
            val empty = File(dir, "c.gguf").apply { writeBytes(ByteArray(0)) }
            assertTrue(LlmModule.isGguf(good))
            assertFalse(LlmModule.isGguf(bad))
            assertFalse(LlmModule.isGguf(empty))
            assertEquals(3L * 1024, LlmModule.maxModelBytes(4L * 1024, "arm64-v8a"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun thirtyTwoBitProcessorsRunOnlySmallModels() {
        val eightGb = 8L * 1024 * 1024 * 1024
        assertTrue(LlmModule.supported("armeabi-v7a") && LlmModule.supported("x86") && LlmModule.supported("x86_64"))
        assertFalse(LlmModule.supported("mips"))
        assertEquals(1024L * 1024 * 1024, LlmModule.maxModelBytes(eightGb, "armeabi-v7a"))
        assertEquals(eightGb / 4 * 3, LlmModule.maxModelBytes(eightGb, "arm64-v8a"))
    }

    // ------------------------------------------------------------------ V5 Fase 2

    @Test
    fun binaryFramesRoundTripAndRejectGarbage() {
        val blocks = listOf(ByteArray(5) { it.toByte() }, ByteArray(0), ByteArray(70_000) { (it % 251).toByte() })
        val header = JSONObject().put("id", 7).put("m", "compute.vulkanRun").put("p", JSONObject().put("b64", JSONObject().put(BinaryFrame.REF, 2)))
        val frame = BinaryFrame.decode(BinaryFrame.encode(header, blocks))
        assertEquals(7, frame.header.getInt("id"))
        assertFalse(frame.header.has("bin"))
        assertEquals(3, frame.blocks.size)
        assertTrue(frame.blocks[2].contentEquals(blocks[2]))
        assertTrue(BinaryFrame.resolve(frame.header.getJSONObject("p").get("b64"), frame.blocks).contentEquals(blocks[2]))
        // base64 continua valendo (WebView sem ArrayBuffer)
        assertTrue(BinaryFrame.resolve(Base64.getEncoder().encodeToString(blocks[0]), emptyList()).contentEquals(blocks[0]))
        val good = BinaryFrame.encode(header, blocks)
        fun rejects(b: ByteArray) = try { BinaryFrame.decode(b); false } catch (_: IllegalArgumentException) { true }
        assertTrue(rejects(good.copyOf(good.size - 1)))                     // bloco cortado
        assertTrue(rejects(good + byteArrayOf(1)))                          // sobra no fim
        assertTrue(rejects(good.copyOf().also { it[0] = 'X'.code.toByte() })) // sem assinatura
        assertTrue(rejects(good.copyOf().also { it[4] = 0x7f; it[7] = 0x7f })) // cabeçalho maior que o quadro
        fun refCode(v: Any?) = try { BinaryFrame.resolve(v, frame.blocks); "ok" } catch (e: BridgeException) { e.code }
        assertEquals("bad_args", refCode(JSONObject().put(BinaryFrame.REF, 9)))
        assertEquals("bad_args", refCode(42))
        // cabeçalho aninhado demais é recusado antes do org.json (que é recursivo e estouraria a pilha)
        assertTrue(rejects(BinaryFrame.encode(JSONObject().put("id", 1).put("p", JSONArray()), emptyList()).let { f ->
            val deep = "{\"id\":1,\"p\":" + "[".repeat(100) + "]".repeat(100) + "}"
            val h = deep.toByteArray(); java.nio.ByteBuffer.allocate(8 + h.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).put(f, 0, 4).putInt(h.size).put(h).array()
        }))
        assertTrue(com.santiovox.quilproduction.runtime.JsonDepth.ok("{\"a\":\"[[[[[[[[\"}"))
        assertEquals(7L, BinaryFrame.peekId(BinaryFrame.encode(header, blocks)))
        assertEquals(-1L, BinaryFrame.peekId(ByteArray(20)))
    }

    private fun openclCode(change: (JSONObject) -> Unit): String {
        val p = JSONObject().put("source", "__kernel void k(__global float* a, int n){ }").put("kernel", "k")
            .put("args", JSONArray().put(JSONObject().put("buffer", JSONObject().put("size", 16).put("read", true))).put(JSONObject().put("int", 4)))
            .put("global", JSONArray(listOf(4)))
        change(p)
        return try { HardwareModule.openclRequest(p) { BinaryFrame.resolve(it, emptyList()) }; "ok" } catch (e: BridgeException) { e.code }
    }

    @Test
    fun openclRequestsAreValidatedBeforeReachingTheDriver() {
        assertEquals("ok", openclCode { })
        assertEquals("bad_args", openclCode { it.put("source", "int main(){}") })
        assertEquals("bad_args", openclCode { it.put("kernel", "k; system()") })
        assertEquals("bad_args", openclCode { it.put("global", JSONArray(listOf(0))) })
        assertEquals("bad_args", openclCode { it.put("local", JSONArray(listOf(2, 2))) })
        assertEquals("bad_args", openclCode { it.put("args", JSONArray().put(JSONObject().put("int", 1L shl 40))) })
        assertEquals("bad_args", openclCode { it.put("args", JSONArray().put(JSONObject().put("pointer", 1))) })
        assertEquals("too_large", openclCode { it.put("args", JSONArray().put(JSONObject().put("buffer", JSONObject().put("size", 200 * 1024 * 1024)))) })
        val (req, data) = HardwareModule.openclRequest(
            JSONObject().put("source", "__kernel void k(__global float* a){}").put("kernel", "k").put("global", JSONArray(listOf(1)))
                .put("args", JSONArray().put(JSONObject().put("buffer", JSONObject().put("b64", Base64.getEncoder().encodeToString(ByteArray(8))))))
        ) { BinaryFrame.resolve(it, emptyList()) }
        assertEquals(1, data.size)
        assertEquals(8, req.getJSONArray("args").getJSONObject(0).getInt("size"))
    }

    @Test
    fun vulkanRequestsCheckPushConstantsAndBindingOrder() {
        fun vk(change: (JSONObject) -> Unit): String {
            val p = JSONObject().put("glsl", "#version 450\nvoid main(){}").put("dispatch", JSONArray(listOf(1)))
                .put("buffers", JSONArray().put(JSONObject().put("size", 16).put("read", true)))
            change(p)
            return try { HardwareModule.vulkanRequest(p) { BinaryFrame.resolve(it, emptyList()) }; "ok" } catch (e: BridgeException) { e.code }
        }
        assertEquals("ok", vk { })
        assertEquals("ok", vk { it.put("pushB64", Base64.getEncoder().encodeToString(ByteArray(12))) })
        assertEquals("bad_args", vk { it.put("pushB64", Base64.getEncoder().encodeToString(ByteArray(130))) })
        assertEquals("bad_args", vk { it.put("glsl", "#version 310 es\nvoid main(){}") })
        assertEquals("bad_args", vk { it.remove("glsl"); it.put("spirvB64", Base64.getEncoder().encodeToString(ByteArray(6))) })
        assertEquals("bad_args", vk { it.put("buffers", JSONArray().put(JSONObject().put("binding", 1).put("size", 4))) })
    }

    @Test
    fun acceleratorReportNeverClaimsAnNpuThatDidNotRun() {
        fun dev(name: String, type: String, sup: Boolean, compiled: Boolean, executed: Boolean, correct: Boolean) = JSONObject()
            .put("name", name).put("type", type).put("fullyConnectedSupported", sup).put("compiled", compiled).put("executed", executed).put("correct", correct)
        val emulator = JSONObject().put("available", true).put("devices", JSONArray().put(dev("nnapi-reference", "cpu", true, true, true, true)))
        val r1 = AcceleratorReport.build(emulator, 37)
        assertFalse(r1.getBoolean("npuDeclared"))
        assertFalse(r1.getBoolean("npuExecuted"))
        assertEquals("software_reference", r1.getJSONArray("devices").getJSONObject(0).getString("status"))
        assertTrue(r1.getJSONObject("nnapi").getBoolean("deprecatedSinceAndroid15"))
        val phone = JSONObject().put("available", true).put("devices", JSONArray()
            .put(dev("qti-dsp", "accelerator", true, true, true, false))
            .put(dev("qti-hta", "accelerator", false, false, false, false))
            .put(dev("eden-drv", "accelerator", true, true, true, true)))
        val r2 = AcceleratorReport.build(phone, 33)
        val st = (0 until 3).map { r2.getJSONArray("devices").getJSONObject(it).getString("status") }
        assertEquals(listOf("npu_wrong_result", "npu_declared_op_unsupported", "npu_executed"), st)
        assertTrue(r2.getBoolean("npuExecuted"))
        val declaredOnly = JSONObject().put("available", true).put("devices", JSONArray().put(dev("x-npu", "accelerator", true, false, false, false)))
        assertFalse(AcceleratorReport.build(declaredOnly, 30).getBoolean("npuExecuted"))
        assertEquals("not_verified", r2.getJSONObject("vendorSdks").getString("status"))
        assertFalse(AcceleratorReport.build(JSONObject().put("available", false).put("reason", "sem libneuralnetworks.so"), 26).getBoolean("npuDeclared"))
    }

    @Test
    fun cpuClustersFollowFrequencies() {
        val c = HardwareProfile.clusters(listOf(1_800_000L, 1_800_000L, 2_400_000L, 2_400_000L, 3_000_000L), listOf(400, 400, 800, 800, 1024))
        assertEquals(3, c.length())
        assertEquals("prime", c.getJSONObject(0).getString("role"))
        assertEquals(listOf(4), (0 until c.getJSONObject(0).getJSONArray("cores").length()).map { c.getJSONObject(0).getJSONArray("cores").getInt(it) })
        assertEquals(1024, c.getJSONObject(0).getInt("capacity"))
        assertEquals("efficiency", c.getJSONObject(2).getString("role"))
        assertEquals(2, c.getJSONObject(2).getInt("count"))
        assertEquals("uniform", HardwareProfile.clusters(List(4) { 2_000_000L }).getJSONObject(0).getString("role"))
        assertEquals("unknown", HardwareProfile.clusters(List(4) { 0L }).getJSONObject(0).getString("role"))
        val two = HardwareProfile.clusters(List(4) { 1_000_000L } + List(4) { 2_000_000L })
        assertEquals(listOf("performance", "efficiency"), (0 until 2).map { two.getJSONObject(it).getString("role") })
    }
}
