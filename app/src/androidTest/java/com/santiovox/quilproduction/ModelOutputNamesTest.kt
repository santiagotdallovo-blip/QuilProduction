package com.santiovox.quilproduction

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.NativeBridge
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream

/**
 * V5 R1 (4.10.0) com o ONNX Runtime de verdade, numa página de verdade: um modelo cuja saída se chama `_meta` tem essa saída
 * entregue ao app (antes os tempos a sobrescreviam). O modelo é gerado AQUI (Identity e Relu sobre X), então o valor esperado
 * de cada saída é conhecido por fora do ONNX Runtime. O verificador do kit só simula a ponte; este teste usa o processo isolado real.
 */
@RunWith(AndroidJUnit4::class)
class ModelOutputNamesTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun varint(n: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = n
        while (true) {
            val b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v == 0L) {
                out.write(b)
                return out.toByteArray()
            }
            out.write(b or 0x80)
        }
    }

    private fun num(field: Int, value: Long) = varint((field.toLong() shl 3)) + varint(value)
    private fun blob(field: Int, data: ByteArray) = varint((field.toLong() shl 3) or 2) + varint(data.size.toLong()) + data
    private fun blob(field: Int, text: String) = blob(field, text.toByteArray())

    private fun valueInfo(name: String, dims: List<Int>): ByteArray {
        val shape = dims.fold(ByteArray(0)) { acc, d -> acc + blob(1, num(1, d.toLong())) }
        val tensorType = num(1, 1) + blob(2, shape)
        return blob(1, name) + blob(2, blob(1, tensorType))
    }

    private fun node(op: String, input: String, output: String, name: String) = blob(1, input) + blob(2, output) + blob(3, name) + blob(4, op)

    /** X[1,4] -> Identity -> [identityOut]; X -> Relu -> Y. */
    private fun model(identityOut: String): ByteArray {
        val graph = blob(1, node("Identity", "X", identityOut, "copia")) + blob(1, node("Relu", "X", "Y", "relu")) +
            blob(2, "quil-saidas") + blob(11, valueInfo("X", listOf(1, 4))) +
            blob(12, valueInfo(identityOut, listOf(1, 4))) + blob(12, valueInfo("Y", listOf(1, 4)))
        return num(1, 8) + blob(2, "quil") + blob(7, graph) + blob(8, blob(1, "") + num(2, 13))
    }

    private fun prepare(identityOut: String): String =
        "await Quil.fs.writeFile('m.onnx', Uint8Array.from(atob('${Base64.encodeToString(model(identityOut), Base64.NO_WRAP)}'), c => c.charCodeAt(0))); " +
            "const m = await Quil.models.load('m.onnx'); " +
            "const o = await m.run({ X: { data: Float32Array.from([-1, 2, -3, 4]), dims: [1, 4] } }); "

    private fun list(a: JSONArray) = (0 until a.length()).map { a.getDouble(it) }

    @Test
    fun anOutputNamedMetaIsDeliveredAsTheModelsTensorAndTheTimingsComeFromModelsTiming() {
        assumeFalse("bibliotecas de outra arquitetura (instalação forçada)", NativeBridge.translated(quil.context))
        val app = quil.open(quil.install("SaidaMeta"))
        val r = app.obj(
            prepare("_meta") + "const t = Quil.models.timing(o); await m.close(); " +
                "return { names: Object.keys(o).sort(), meta: Array.from(o._meta.data), metaIsTiming: 'runMs' in o._meta, y: Array.from(o.Y.data), timing: t, none: Quil.models.timing({}) };",
            120_000,
        )
        android.util.Log.i("QuilTeste", "saidas: $r")
        assertEquals(listOf("Y", "_meta"), (0 until r.getJSONArray("names").length()).map { r.getJSONArray("names").getString(it) })
        assertEquals("a saída _meta é o tensor do modelo (X copiado), não os tempos", listOf(-1.0, 2.0, -3.0, 4.0), list(r.getJSONArray("meta")))
        assertFalse(r.getBoolean("metaIsTiming"))
        assertEquals(listOf(0.0, 2.0, 0.0, 4.0), list(r.getJSONArray("y")))
        val t = r.getJSONObject("timing")
        assertTrue("runMs é um tempo real", t.getDouble("runMs") >= 0.0)
        assertTrue("ms (com a ponte) não é menor que runMs", t.getDouble("ms") >= t.getDouble("runMs"))
        assertTrue("objeto que não veio de run() não tem tempos", r.isNull("none"))
    }

    @Test
    fun withoutAnOutputNamedMetaTheOldWayToReadTimingsStillWorks() {
        assumeFalse("bibliotecas de outra arquitetura (instalação forçada)", NativeBridge.translated(quil.context))
        val app = quil.open(quil.install("SaidaComum"))
        val r = app.obj(
            prepare("Z") + "const t = Quil.models.timing(o); await m.close(); " +
                "return { names: Object.keys(o).sort(), z: Array.from(o.Z.data), old: o._meta.runMs, viaTiming: t.runMs, enumerable: Object.keys(o).includes('_meta') };",
            120_000,
        )
        assertEquals(listOf("Y", "Z"), (0 until r.getJSONArray("names").length()).map { r.getJSONArray("names").getString(it) })
        assertEquals(listOf(-1.0, 2.0, -3.0, 4.0), list(r.getJSONArray("z")))
        assertEquals("o._meta (não enumerável) segue trazendo os tempos quando não há colisão", r.getDouble("viaTiming"), r.getDouble("old"), 0.0)
        assertFalse(r.getBoolean("enumerable"))
    }
}
