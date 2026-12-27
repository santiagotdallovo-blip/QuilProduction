package com.santiovox.quilproduction

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.NativeBridge
import com.santiovox.quilproduction.runtime.OnnxAccel
import com.santiovox.quilproduction.runtime.OnnxEngine
import com.santiovox.quilproduction.runtime.wipe
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max

/**
 * V5 §12 (NPU e aceleração) no aparelho de teste, com o ONNX Runtime de verdade: o modelo (um MLP de 3 camadas Gemm+Relu)
 * é gerado AQUI, o resultado esperado é calculado por fora do ONNX Runtime, e cada provedor tem de bater com ele.
 *
 * O que este teste PODE provar no emulador: que cada caminho executa e dá o resultado certo, em que provedor cada nó rodou
 * (perfil do próprio ONNX Runtime) e que as regras de permissão e de recuo valem. O que NÃO pode provar: NPU de fabricante
 * (o emulador só tem a referência em CPU do NNAPI).
 */
@RunWith(AndroidJUnit4::class)
class AcceleratedModelsTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    // ------------------------------------------------------------------ modelo gerado por fora do ONNX Runtime

    private object Mlp {
        const val IN = 64
        const val HIDDEN = 64
        const val OUT = 10
        fun w1(i: Int, j: Int) = (((i * 7 + j * 3) % 11) - 5) / 16f
        fun b1(i: Int) = ((i % 5) - 2) / 8f
        fun w2(i: Int, j: Int) = (((i * 5 + j * 11) % 13) - 6) / 16f
        fun b2(i: Int) = ((i % 3) - 1) / 8f
        fun w3(i: Int, j: Int) = (((i * 3 + j * 5) % 7) - 3) / 8f
        fun b3(i: Int) = (i % 4) / 8f
        fun x(j: Int) = ((j % 9) - 4) / 4f

        /** O mesmo cálculo em Kotlin, sem ONNX Runtime. */
        fun expected(): FloatArray {
            val x = FloatArray(IN) { x(it) }
            val h1 = FloatArray(HIDDEN) { i -> max(0f, (0 until IN).sumOf { j -> (x[j] * w1(i, j)).toDouble() }.toFloat() + b1(i)) }
            val h2 = FloatArray(HIDDEN) { i -> max(0f, (0 until HIDDEN).sumOf { j -> (h1[j] * w2(i, j)).toDouble() }.toFloat() + b2(i)) }
            return FloatArray(OUT) { i -> (0 until HIDDEN).sumOf { j -> (h2[j] * w3(i, j)).toDouble() }.toFloat() + b3(i) }
        }
    }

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

    private fun tensor(name: String, dims: List<Int>, values: FloatArray): ByteArray {
        val raw = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> values.forEach { b.putFloat(it) } }.array()
        return dims.fold(ByteArray(0)) { acc, d -> acc + num(1, d.toLong()) } + num(2, 1) + blob(8, name) + blob(9, raw)
    }

    private fun valueInfo(name: String, dims: List<Int>): ByteArray {
        val shape = dims.fold(ByteArray(0)) { acc, d -> acc + blob(1, num(1, d.toLong())) }
        val tensorType = num(1, 1) + blob(2, shape)
        return blob(1, name) + blob(2, blob(1, tensorType))
    }

    private fun node(op: String, inputs: List<String>, outputs: List<String>, name: String, transB: Boolean = false): ByteArray {
        var n = inputs.fold(ByteArray(0)) { acc, i -> acc + blob(1, i) } + outputs.fold(ByteArray(0)) { acc, o -> acc + blob(2, o) } + blob(3, name) + blob(4, op)
        if (transB) n += blob(5, blob(1, "transB") + num(3, 1) + num(20, 2)) // atributo INT transB = 1
        return n
    }

    /** Gemm(X, W[out,in] com transB, B) -> Relu -> Gemm -> Relu -> Gemm. Pesos como inicializadores (o NNAPI exige constantes). */
    private fun model(): ByteArray {
        fun mat(out: Int, inn: Int, f: (Int, Int) -> Float) = FloatArray(out * inn) { f(it / inn, it % inn) }
        val graph = blob(1, node("Gemm", listOf("X", "W1", "B1"), listOf("H1"), "fc1", transB = true)) +
            blob(1, node("Relu", listOf("H1"), listOf("R1"), "relu1")) +
            blob(1, node("Gemm", listOf("R1", "W2", "B2"), listOf("H2"), "fc2", transB = true)) +
            blob(1, node("Relu", listOf("H2"), listOf("R2"), "relu2")) +
            blob(1, node("Gemm", listOf("R2", "W3", "B3"), listOf("Y"), "fc3", transB = true)) +
            blob(2, "quil-mlp") +
            blob(5, tensor("W1", listOf(Mlp.HIDDEN, Mlp.IN), mat(Mlp.HIDDEN, Mlp.IN, Mlp::w1))) +
            blob(5, tensor("B1", listOf(Mlp.HIDDEN), FloatArray(Mlp.HIDDEN) { Mlp.b1(it) })) +
            blob(5, tensor("W2", listOf(Mlp.HIDDEN, Mlp.HIDDEN), mat(Mlp.HIDDEN, Mlp.HIDDEN, Mlp::w2))) +
            blob(5, tensor("B2", listOf(Mlp.HIDDEN), FloatArray(Mlp.HIDDEN) { Mlp.b2(it) })) +
            blob(5, tensor("W3", listOf(Mlp.OUT, Mlp.HIDDEN), mat(Mlp.OUT, Mlp.HIDDEN, Mlp::w3))) +
            blob(5, tensor("B3", listOf(Mlp.OUT), FloatArray(Mlp.OUT) { Mlp.b3(it) })) +
            blob(11, valueInfo("X", listOf(1, Mlp.IN))) +
            blob(12, valueInfo("Y", listOf(1, Mlp.OUT)))
        return num(1, 8) + blob(2, "quil") + blob(7, graph) + blob(8, blob(1, "") + num(2, 13))
    }

    private val expected = Mlp.expected()

    // ------------------------------------------------------------------ caminho 1: o motor, direto no processo do teste

    /** Roda o modelo no motor, no processo do teste. Devolve a saída, o relatório por nó e a mediana de runMs (30 rodadas após 3 de aquecimento). */
    private fun runEngine(plan: OnnxAccel.Plan): Triple<FloatArray, JSONObject, Double> {
        val dir = File(quil.context.cacheDir, "teste-aceleracao/${plan.kind.id}${plan.npuOnly}").apply { wipe() }
        val engine = OnnxEngine(dir)
        try {
            engine.load(model(), plan)
            val x = ByteBuffer.allocate(Mlp.IN * 4).order(ByteOrder.nativeOrder()).also { b -> for (j in 0 until Mlp.IN) b.putFloat(Mlp.x(j)) }.array()
            val request = JSONObject().put("inputs", JSONArray().put(JSONObject().put("name", "X").put("type", "float32").put("dims", JSONArray(listOf(1, Mlp.IN))).put("offset", 0).put("length", x.size)))
            fun once(): Pair<FloatArray, Double> {
                val out = ByteArrayOutputStream()
                val meta = engine.run(request, x, out)
                assertEquals(1, meta.getJSONArray("outputs").length())
                val y = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.nativeOrder()).asFloatBuffer().let { fb -> FloatArray(fb.remaining()) { fb.get() } }
                return y to meta.getDouble("runMs")
            }
            val (y, firstMs) = once() // a primeira rodada inclui a compilação do grafo (no NNAPI, bem mais que as seguintes)
            repeat(3) { once() }
            val times = List(30) { once().second }.sorted()
            val report = engine.report().put("firstRunMs", firstMs).put("medianRunMs", times[times.size / 2])
            return Triple(y, report, times[times.size / 2])
        } finally {
            engine.close()
        }
    }

    private fun assertMatches(y: FloatArray, what: String) {
        assertEquals(what, Mlp.OUT, y.size)
        for (i in y.indices) assertTrue("$what: saída $i = ${y[i]}, esperado ${expected[i]}", abs(y[i] - expected[i]) < 1e-3f)
    }

    @Test
    fun everyProviderGivesTheRightAnswerAndTheProfileSaysWhereEachNodeRan() {
        assumeFalse("bibliotecas de outra arquitetura (instalação forçada)", NativeBridge.translated(quil.context))
        val log = JSONObject()
        for (plan in listOf(
            OnnxAccel.Plan(OnnxAccel.Kind.CPU),
            OnnxAccel.Plan(OnnxAccel.Kind.XNNPACK),
            OnnxAccel.Plan(OnnxAccel.Kind.NNAPI),
            OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true),
        )) {
            val key = "${plan.kind.id}${if (plan.npuOnly) "+npuOnly" else ""}"
            val r = try {
                val (y, report, _) = runEngine(plan)
                assertMatches(y, key)
                report
            } catch (e: Throwable) {
                // um provedor pode não existir neste aparelho: o erro real fica registrado, mas só o NNAPI com npuOnly pode falhar
                if (plan.kind == OnnxAccel.Kind.NNAPI && plan.npuOnly) JSONObject().put("erro", "${e.javaClass.simpleName}: ${e.message?.take(300)}") else throw e
            }
            log.put(key, r)
        }
        android.util.Log.i("QuilTeste", "aceleração por provedor: $log")
        val cpu = log.getJSONObject("cpu")
        assertTrue(cpu.getBoolean("measured"))
        assertEquals("o provedor padrão fica com todos os nós", 0, cpu.getInt("nodesOutsideCpuProvider"))
        // o ONNX Runtime funde cada Gemm+Relu da CPU num só nó: 3 nós (medido)
        assertEquals(3, cpu.getInt("nodesTotal"))
        val providersOf = { key: String -> log.getJSONObject(key).getJSONObject("executionProviders") }
        // XNNPACK: pegou nós de verdade (medido: os 3 Gemm; os 2 Relu ficaram na CPU)
        assertTrue(providersOf("xnnpack").getJSONObject(OnnxAccel.XNNPACK_PROVIDER).getInt("nodes") >= 1)
        // NNAPI: o grafo inteiro virou uma partição do NNAPI (medido)
        assertTrue(providersOf("nnapi").getJSONObject(OnnxAccel.NNAPI_PROVIDER).getInt("nodes") >= 1)
        // O ACHADO que o relatório precisa respeitar: o emulador só tem a referência em CPU, e mesmo com npuOnly o nó foi para o NNAPI
        val npu = log.getJSONObject("nnapi+npuOnly")
        if (!npu.has("erro")) {
            assertTrue("com npuOnly o nó ainda foi atribuído ao NNAPI (medido)", npu.getInt("nodesOutsideCpuProvider") >= 1)
            val verdict = OnnxAccel.verdict(OnnxAccel.Plan(OnnxAccel.Kind.NNAPI, npuOnly = true), npu, nnapiDeviceProven = false)
            assertTrue(verdict, verdict.contains("NÃO foi NPU"))
        }
    }

    // ------------------------------------------------------------------ caminho 2: pela ponte, com permissões e processos de verdade

    private fun prepare(): String =
        "await Quil.fs.writeFile('m.onnx', Uint8Array.from(atob('${Base64.encodeToString(model(), Base64.NO_WRAP)}'), c => c.charCodeAt(0))); " +
            "const feeds = { X: { data: Float32Array.from({ length: 64 }, (_, j) => ((j % 9) - 4) / 4), dims: [1, 64] } }; " +
            "const want = ${JSONArray(expected.map { it.toDouble() })}; " +
            "const diff = o => Math.max(...Array.from(o.Y.data).map((v, i) => Math.abs(v - want[i]))); "

    @Test
    fun bridgeRespectsPermissionsRunsNnapiOutsideTheSandboxAndAutoNeverAsks() {
        assumeFalse("bibliotecas de outra arquitetura (instalação forçada)", NativeBridge.translated(quil.context))
        val withPerm = quil.open(quil.install("AccComPerm", permissions = listOf(QuilPermission.ACCELERATOR.id)))

        // relatório do aparelho: ONNX Runtime com NNAPI e XNNPACK, QNN desligado e dito por quê
        val rep = withPerm.obj("return await Quil.compute.accelerators();", 120_000)
        android.util.Log.i("QuilTeste", "aceleradores: ${rep.toString().take(3500)}")
        val ort = rep.getJSONObject("ort")
        assertTrue(ort.getBoolean("available"))
        assertTrue("XNNPACK no ONNX Runtime embutido", ort.getBoolean("xnnpack"))
        assertTrue("NNAPI no ONNX Runtime embutido", ort.getBoolean("nnapi"))
        assertFalse(rep.getJSONObject("qnn").getBoolean("usableByQuil"))
        assertNotNull(rep.getJSONObject("recommendation").getString("why"))

        // NNAPI explícito com a permissão: roda FORA do isolamento, certo, e o perfil por nó existe
        val nn = withPerm.obj(
            prepare() + "const m = await Quil.models.load('m.onnx', { accelerator: 'nnapi' }); const o = await m.run(feeds); const r = await m.report(); " +
                "const info = m.accelerator; await m.close(); return { info, diff: diff(o), runMs: o._meta.runMs, r };",
            180_000,
        )
        android.util.Log.i("QuilTeste", "nnapi pela ponte: $nn")
        assertEquals("nnapi", nn.getJSONObject("info").getString("effective"))
        assertFalse("o NNAPI não roda isolado", nn.getJSONObject("info").getBoolean("isolated"))
        assertTrue("diferença ${nn.getDouble("diff")}", nn.getDouble("diff") < 1e-3)
        assertTrue(nn.getJSONObject("r").getBoolean("measured"))
        assertTrue(nn.getJSONObject("r").getInt("nodesTotal") > 0)

        // XNNPACK pelo caminho isolado: certo, e o relatório diz que o isolado não mede por nó
        val xn = withPerm.obj(
            prepare() + "const m = await Quil.models.load('m.onnx', { accelerator: 'xnnpack' }); const o = await m.run(feeds); const r = await m.report(); " +
                "const info = m.accelerator; await m.close(); return { info, diff: diff(o), r };",
            180_000,
        )
        assertEquals("xnnpack", xn.getJSONObject("info").getString("effective"))
        assertTrue(xn.getJSONObject("info").getBoolean("isolated"))
        assertTrue(xn.getDouble("diff") < 1e-3)
        assertFalse(xn.getJSONObject("r").getBoolean("measured"))

        // pedido inválido
        assertEquals("bad_args", withPerm.js(prepare() + "try { await Quil.models.load('m.onnx', { accelerator: 'qnn' }); return 'carregou'; } catch (e) { return e.code; }", 60_000))
        assertEquals("bad_args", withPerm.js(prepare() + "try { await Quil.models.load('m.onnx', { accelerator: 'cpu', npuOnly: true }); return 'carregou'; } catch (e) { return e.code; }", 60_000))

        // sem a permissão: o NNAPI é recusado (nunca roda sem isolamento escondido); o 'auto' recua SEM perguntar e diz por quê
        val without = quil.install("AccSemPerm", permissions = listOf(QuilPermission.ACCELERATOR.id), granted = emptyList())
        quil.set(without, QuilPermission.ACCELERATOR, PermState.DENY)
        val denied = quil.open(quil.app(without.id))
        assertEquals("permission_denied", denied.js(prepare() + "try { await Quil.models.load('m.onnx', { accelerator: 'nnapi' }); return 'carregou'; } catch (e) { return e.code; }", 60_000))
        val auto = denied.obj(
            prepare() + "const m = await Quil.models.load('m.onnx', { accelerator: 'auto' }); const o = await m.run(feeds); const info = m.accelerator; await m.close(); return { info, diff: diff(o) };",
            180_000,
        )
        android.util.Log.i("QuilTeste", "auto sem permissão: $auto")
        assertEquals("auto", auto.getJSONObject("info").getString("requested"))
        assertEquals("xnnpack", auto.getJSONObject("info").getString("effective"))
        assertTrue(auto.getJSONObject("info").getBoolean("isolated"))
        assertEquals("nnapi", auto.getJSONObject("info").getJSONArray("fallbacks").getJSONObject(0).getString("tried"))
        assertTrue(auto.getJSONObject("info").getJSONArray("fallbacks").getJSONObject(0).getString("reason").contains("accelerator"))
        assertTrue(auto.getDouble("diff") < 1e-3)

        // 'auto' COM a permissão, mas no emulador só há a referência em CPU: não usa o NNAPI e diz que nenhum dispositivo foi provado
        val autoAllowed = withPerm.obj(
            prepare() + "const m = await Quil.models.load('m.onnx', { accelerator: 'auto' }); const info = m.accelerator; await m.close(); return { info };",
            180_000,
        )
        android.util.Log.i("QuilTeste", "auto com permissão: $autoAllowed")
        val info = autoAllowed.getJSONObject("info")
        assertEquals("xnnpack", info.getString("effective"))
        assertTrue(info.getJSONArray("fallbacks").getJSONObject(0).getString("reason").contains("NPU/GPU"))
    }

    @Test
    fun twoAppsShareTheAcceleratedProcessWithoutMixingModelsAndClosingOneKeepsTheOther() {
        assumeFalse("bibliotecas de outra arquitetura (instalação forçada)", NativeBridge.translated(quil.context))
        val a = quil.open(quil.install("AccA", permissions = listOf(QuilPermission.ACCELERATOR.id)))
        val b = quil.open(quil.install("AccB", permissions = listOf(QuilPermission.ACCELERATOR.id)))
        a.js(prepare() + "window.ma = await Quil.models.load('m.onnx', { accelerator: 'nnapi' }); return diff(await window.ma.run(feeds));", 180_000)
        val diffB = b.js(prepare() + "window.mb = await Quil.models.load('m.onnx', { accelerator: 'nnapi' }); return diff(await window.mb.run(feeds));", 180_000) as Number
        assertTrue(diffB.toDouble() < 1e-3)
        a.js("await window.ma.close(); return 1;")
        val again = b.js(
            "const feeds = { X: { data: Float32Array.from({ length: 64 }, (_, j) => ((j % 9) - 4) / 4), dims: [1, 64] } }; " +
                "const want = ${JSONArray(expected.map { it.toDouble() })}; const o = await window.mb.run(feeds); " +
                "return Math.max(...Array.from(o.Y.data).map((v, i) => Math.abs(v - want[i])));",
            120_000,
        ) as Number
        assertTrue("o outro app continua certo após o primeiro fechar: $again", again.toDouble() < 1e-3)
        b.js("await window.mb.close(); return 1;")
    }
}
