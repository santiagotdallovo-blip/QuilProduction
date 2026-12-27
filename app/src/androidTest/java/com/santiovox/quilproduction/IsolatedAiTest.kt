package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.IsolatedBinding
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * ONNX, compute shader na GPU e modelo de linguagem, cada um no seu processo isolado: pelo caminho do Android 10+ e
 * pelo das vagas do Android 8 e 9 (forçado num Android novo; não substitui um Android 8 de verdade).
 *
 * O teste do modelo de linguagem precisa de um GGUF pequeno em `files/sonda.gguf` do app de teste; sem ele é PULADO:
 * `adb shell "cat /data/local/tmp/modelo.gguf | run-as com.santiovox.quilproduction.debug sh -c 'cat > files/sonda.gguf'"`
 */
@RunWith(AndroidJUnit4::class)
class IsolatedAiTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() {
        quil.cleanUp()
        IsolatedBinding.forceSlotsForTesting = false
    }

    @Test
    fun onnxModelsRun() = onnx(slots = false)

    @Test
    fun onnxModelsRunOnAndroid8Path() = onnx(slots = true)

    @Test
    fun computeShaderRuns() = gpu(slots = false)

    @Test
    fun computeShaderRunsOnAndroid8Path() = gpu(slots = true)

    @Test
    fun languageModelRuns() = llm(slots = false)

    @Test
    fun languageModelRunsOnAndroid8Path() = llm(slots = true)

    /** Carrega o modelo, tentando de novo enquanto a vaga do processo anterior não volta. */
    private val retry = "async function carregar(f) { for (let i = 0; ; i++) { try { return await f(); } " +
        "catch (e) { if (e.code !== 'busy' || i > 40) throw e; await new Promise(r => setTimeout(r, 250)); } } } "

    private fun onnx(slots: Boolean) {
        IsolatedBinding.forceSlotsForTesting = slots
        // y = X·W + B
        val model = "CAgSBHF1aWw6nwEKFwoBWAoBVxICWFcaA211bCIGTWF0TXVsChUKAlhXCgFCEgFZGgRzb21hIgNBZGQSC3F1aWwtbWluaW1vKiMIAwgCEAFCAVdKGAAAgD8AAABAAABAQAAAgEAAAKBAAADAQCoRCAIQAUIBQkoIAAAAPwAAAL9aEwoBWBIOCgwIARIICgIIAQoCCANiEwoBWRIOCgwIARIICgIIAQoCCAJCBAoAEA0="
        val prepare = "await Quil.fs.writeFile('m.onnx', Uint8Array.from(atob('$model'), c => c.charCodeAt(0))); "
        val a = quil.open(quil.install("OnnxA"))
        if (com.santiovox.quilproduction.runtime.NativeBridge.translated(quil.context)) {
            // bibliotecas de outra arquitetura (instalação forçada): recusa clara em vez de um processo que cai
            val code = a.js(prepare + "try { await Quil.models.load('m.onnx'); return 'carregou'; } catch (e) { return e.code; }", 90_000)
            assertEquals("unsupported", code)
            return
        }
        val first = a.obj(
            prepare + "window.m1 = await Quil.models.load('m.onnx'); window.m2 = await Quil.models.load('m.onnx'); " +
                "const o = await window.m2.run({ X: { data: new Float32Array([1, 1, 1]), dims: [1, 3] } }); " +
                "return { y: Array.from(o.Y.data).join(',') };",
            90_000,
        )
        assertEquals("9.5,11.5", first.getString("y"))
        // outro app, com as duas vagas ocupadas: no caminho do Android 8 o Quil recusa em vez de dividir um processo
        val b = quil.open(quil.install("OnnxB"))
        val other = b.js(
            prepare + "try { const m = await Quil.models.load('m.onnx'); await m.close(); return 'carregou'; } catch (e) { return e.code; }",
            90_000,
        )
        assertEquals(if (slots || android.os.Build.VERSION.SDK_INT < 29) "busy" else "carregou", other) // Android 8 e 9: sempre duas vagas
        a.js("await window.m1.close(); await window.m2.close(); return 1;")
        val again = b.obj(
            retry + "const m = await carregar(() => Quil.models.load('m.onnx')); " +
                "const o = await m.run({ X: { data: new Float32Array([1, 1, 1]), dims: [1, 3] } }); await m.close(); " +
                "return { y: Array.from(o.Y.data).join(',') };",
            90_000,
        )
        assertEquals("9.5,11.5", again.getString("y"))
    }

    private fun gpu(slots: Boolean) {
        IsolatedBinding.forceSlotsForTesting = slots
        val session = quil.open(quil.install("Gpu"))
        val info = session.obj("return await Quil.compute.gpu.info().catch(e => ({ available: false, code: e.code, reason: e.message }));", 60_000)
        if (info.opt("available") == false) { assertEquals(info.toString(), "unsupported", info.optString("code", "unsupported")); assertTrue(info.getString("reason").isNotBlank()); assumeTrue("sem cálculo na GPU neste aparelho: ${info.getString("reason")}", false) }
        val shader = "#version 310 es\\nlayout(local_size_x=64) in;\\nlayout(std430,binding=0) buffer B{uint v[];};\\n" +
            "void main(){uint i=gl_GlobalInvocationID.x; if(i<uint(v.length())) v[i]=v[i]*3u+7u;}"
        val r: JSONObject = session.obj(
            retry + "const data = new Uint32Array(5000); for (let i = 0; i < data.length; i++) data[i] = i; let ok = 0; let renderer = ''; " +
                "for (let k = 0; k < 3; k++) { const r = await carregar(() => Quil.compute.gpu.run({ shader: '$shader', " +
                "dispatch: [Math.ceil(data.length / 64), 1, 1], buffers: [{ binding: 0, data: data, read: true }] })); " +
                "const o = new Uint32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, data.length); " +
                "if (o.every((v, i) => v === i * 3 + 7)) ok++; renderer = r.renderer; } return { ok, renderer };",
            120_000,
        )
        assertEquals(r.toString(), 3, r.getInt("ok"))
        android.util.Log.i("IsolatedAiTest", "GPU (vagas=$slots): ${r.getString("renderer")}")
    }

    private fun llm(slots: Boolean) {
        val source = File(quil.context.filesDir, "sonda.gguf")
        assumeTrue("sem files/sonda.gguf: modelo de linguagem não testado", source.isFile)
        IsolatedBinding.forceSlotsForTesting = slots
        val app = quil.install("Llm")
        val dir = quil.container.repository.dataDir(app.id).apply { mkdirs() }
        source.copyTo(File(dir, "m.gguf"))
        val r = quil.open(app).obj(
            retry + "const out = []; for (let k = 0; k < 2; k++) { " +
                "const m = await carregar(() => Quil.llm.load('m.gguf', { contextSize: 256 })); " +
                "const g = await m.generate({ prompt: 'The capital of France is', maxTokens: 12, temperature: 0 }); " +
                "await m.close(); out.push(g.tokens + ':' + g.text); } return { primeira: out[0], segunda: out[1] };",
            240_000,
        )
        val first = r.getString("primeira")
        android.util.Log.i("IsolatedAiTest", "LLM (vagas=$slots): $first")
        assertTrue(r.toString(), first.substringBefore(':').toInt() > 0)
        // temperatura 0: o processo novo gera exatamente o mesmo
        assertEquals(first, r.getString("segunda"))
    }
}
