package com.santiovox.quilproduction

import com.santiovox.quilproduction.runtime.BridgeException
import com.santiovox.quilproduction.runtime.ModelQualifier
import com.santiovox.quilproduction.runtime.OnnxAccel
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** V5 AD-02: a escolha do caminho de cálculo segue o que foi medido, e os cinco estados não se confundem. */
class ModelQualifierTest {
    private fun floats(vararg v: Float) = ByteBuffer.allocate(v.size * 4).order(ByteOrder.nativeOrder()).apply { v.forEach(::putFloat) }.array()
    private fun info(type: String, length: Int, name: String = "y") = JSONArray().put(JSONObject().put("name", name).put("type", type).put("offset", 0).put("length", length))
    private fun path(id: String, ms: Double?, executed: String = "all", good: Boolean = true) = JSONObject().put("path", id).put("label", id.uppercase()).put("states", JSONObject().put("executed", executed)).apply { if (ms != null) put("medianMs", ms).put("withinTolerance", good) }
    private fun best(vararg r: JSONObject) = ModelQualifier.choose(r.toList()).first

    @Test
    fun theFastestCorrectPathWinsAndLeavingTheSandboxNeedsARealGain() {
        assertEquals("xnnpack", best(path("cpu", 10.0), path("xnnpack", 7.0, "part")))
        assertEquals("npu mais rápida", "nnapi", best(path("cpu", 10.0), path("xnnpack", 7.0), path("nnapi", 3.0)))
        assertEquals("ganho de menos de 10% não paga sair do isolamento", "xnnpack", best(path("cpu", 10.0), path("xnnpack", 7.0), path("nnapi", 6.6)))
        assertEquals("rápido e errado não serve", "cpu", best(path("cpu", 10.0), path("nnapi", 1.0, good = false)))
        assertTrue("tolerância" in ModelQualifier.choose(listOf(path("cpu", 10.0), path("nnapi", 1.0, good = false))).second)
        assertEquals("recebeu, mas ninguém provou que há NPU", "cpu", best(path("cpu", 10.0), path("nnapi", 1.0, "unproven")))
        assertEquals("nada foi executado lá", "cpu", best(path("cpu", 10.0), path("nnapi", 1.0, "none")))
        assertEquals("sem perfil no processo isolado ainda vale: os dois são CPU", "xnnpack", best(path("cpu", 10.0, "unknown"), path("xnnpack", 7.0, "unknown"), path("nnapi", null, "no")))
    }

    @Test
    fun theFiveStatesComeFromTheProfile() {
        fun states(kind: OnnxAccel.Kind, outside: Int, total: Int, proven: Boolean?): JSONObject {
            val s = JSONObject().put("requested", kind.id).put("fallback", JSONObject.NULL)
            ModelQualifier.executed(JSONObject(), s, OnnxAccel.Plan(kind), JSONObject().put("measured", true).put("nodesOutsideCpuProvider", outside).put("nodesTotal", total), proven); return s
        }
        assertEquals("part", states(OnnxAccel.Kind.XNNPACK, 3, 5, null).getString("executed")); assertEquals(2, states(OnnxAccel.Kind.XNNPACK, 3, 5, null).getJSONObject("fallback").getInt("nodes"))
        assertEquals("all", states(OnnxAccel.Kind.NNAPI, 5, 5, true).getString("executed")); assertTrue(states(OnnxAccel.Kind.NNAPI, 5, 5, true).isNull("fallback"))
        assertEquals("unproven", states(OnnxAccel.Kind.NNAPI, 5, 5, false).getString("executed")); assertEquals("none", states(OnnxAccel.Kind.NNAPI, 0, 5, true).getString("executed"))
        val s = JSONObject(); ModelQualifier.executed(JSONObject(), s, OnnxAccel.Plan(), JSONObject().put("measured", false).put("reason", "isolado"), null); assertEquals("unknown", s.getString("executed"))
    }

    @Test
    fun errorIsMeasuredAgainstTheCpu() {
        fun diff(a: ByteArray, b: ByteArray, type: String = "float32") = ModelQualifier.compare(info(type, a.size), a, info(type, b.size), b)
        val same = diff(floats(1f, 9f, 3f), floats(1f, 9f, 3f)); assertTrue(same.within(0.0)); assertEquals(true, same.sameTop)
        val near = diff(floats(1f, 10f, 3f), floats(1.05f, 10f, 3f)); assertEquals(0.005, near.relative, 1e-6); assertTrue(near.within(0.01)); assertFalse(near.within(0.001))
        assertEquals("a classe mudou", false, diff(floats(9f, 10f), floats(10f, 9f)).sameTop)
        assertFalse("NaN de um lado só", diff(floats(1f, 2f), floats(Float.NaN, 2f)).within(1.0)); assertTrue(diff(floats(Float.NaN, 2f), floats(Float.NaN, 2f)).within(0.0))
        assertFalse(diff(floats(0f, 0f), floats(1f, 0f)).within(1.0)); assertTrue(diff(floats(0f, 0f), floats(0f, 0f)).within(0.0))
        assertEquals(1, diff(byteArrayOf(1, 2), byteArrayOf(1, 3), "uint8").different); assertFalse(ModelQualifier.compare(info("float32", 8), floats(1f, 2f), info("float32", 4), floats(1f)).within(1.0))
        assertFalse("resposta cortada", ModelQualifier.compare(info("float32", 8), floats(1f, 2f), info("float32", 8), floats(1f)).within(1.0))
    }

    @Test
    fun inventedInputsRepeatAndRespectTheDeclaredShape() {
        val d = JSONArray("""[{"name":"input","type":"float32","shape":[-1,3,4]},{"name":"ids","type":"int64","shape":[1,-1]}]""")
        val a = ModelQualifier.synthetic(d, mapOf("ids" to 8L)); val b = ModelQualifier.synthetic(d, mapOf("ids" to 8L))
        assertEquals(listOf(1L, 3L, 4L), a[0].dims); assertEquals(48, a[0].bytes.size); assertEquals(listOf(1L, 8L), a[1].dims); assertEquals(64, a[1].bytes.size)
        assertArrayEquals(a[0].bytes, b[0].bytes); assertArrayEquals(a[1].bytes, b[1].bytes)
        for (bad in listOf("""[{"name":"x","type":"string","shape":[1]}]""", """[{"name":"x","type":"float32","shape":[100000,100000]}]""", """[{"name":"x","type":"float32","shape":[4611686018427387904,8]}]"""))
            assertTrue(bad, runCatching { ModelQualifier.synthetic(JSONArray(bad), emptyMap()) }.exceptionOrNull() is BridgeException)
        assertEquals(3.0, ModelQualifier.percentile(listOf(1.0, 2.0, 3.0, 4.0, 5.0), 0.5), 0.0); assertEquals(5.0, ModelQualifier.percentile(listOf(1.0, 2.0, 3.0, 4.0, 5.0), 0.95), 0.0); assertEquals(7.0, ModelQualifier.percentile(listOf(7.0), 0.95), 0.0)
    }

    @Test
    fun theProfileIsGroupedByOperator() {
        val p = OnnxAccel.parseProfile("""[{"cat":"Node","name":"a_kernel_time","dur":10,"args":{"provider":"CPUExecutionProvider","op_name":"Conv"}},{"cat":"Node","name":"b_kernel_time","dur":30,"args":{"provider":"CPUExecutionProvider","op_name":"Conv"}},
            {"cat":"Node","name":"a_kernel_time","dur":5,"args":{"provider":"CPUExecutionProvider","op_name":"Conv"}},{"cat":"Node","name":"c_kernel_time","dur":90,"args":{"provider":"NnapiExecutionProvider","op_name":"NNAPI_123_0"}},{"cat":"Session","name":"model_run","dur":999}]""")
        val ops = p.getJSONArray("operators"); assertEquals("bloco entregue ao NNAPI", ops.getJSONObject(0).getString("op"))
        assertEquals("Conv", ops.getJSONObject(1).getString("op")); assertEquals(2, ops.getJSONObject(1).getInt("nodes")); assertEquals(45, ops.getJSONObject(1).getInt("micros"))
    }
}
