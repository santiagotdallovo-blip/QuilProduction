package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 Fase 2 (computação): Vulkan com GLSL compilado no aparelho, OpenCL, NNAPI, roteador com medição salva e a ponte
 * binária (ArrayBuffer). Tudo pelo SDK, como um app faria; o processo da GPU é o isolado de sempre.
 *
 * No emulador: Vulkan vem do gfxstream (GPU do computador por trás), não há OpenCL e o NNAPI só tem a implementação de
 * referência em CPU. O teste exige o comportamento HONESTO nesses casos (indisponível com motivo; NPU não declarada).
 */
@RunWith(AndroidJUnit4::class)
class AcceleratedComputeTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private fun log(what: String, v: Any?) = android.util.Log.i("AcceleratedComputeTest", "$what: $v")

    /** Sem driver, o Quil tem de dizer por quê; e o que depende dele não é executado (fica pulado, não aprovado). */
    private fun needVulkan(s: QuilHarness.Session) {
        val i = s.obj("return await Quil.compute.vulkan.info();", 60_000); if (i.getBoolean("available")) return
        assertTrue(i.toString(), i.getString("reason").isNotBlank())
        val run = s.obj("try { await Quil.compute.vulkan.run({ glsl: '#version 450\\nvoid main(){}', dispatch: [1,1,1], buffers: [{ size: 16, read: true }] }); return { code: 'rodou' }; } catch (e) { return { code: e.code }; }", 60_000)
        assertEquals("unsupported", run.getString("code")); log("sem Vulkan", i); org.junit.Assume.assumeTrue("este aparelho não tem Vulkan: ${i.getString("reason")}", false)
    }

    @Test
    fun vulkanCompilesGlslOnDeviceAndComputesCorrectly() {
        val s = quil.open(quil.install("Vulkan")); needVulkan(s)
        val info = s.obj("return await Quil.compute.vulkan.info();", 60_000)
        log("vulkan.info", info)
        assertTrue(info.toString(), info.getBoolean("available"))
        assertTrue(info.getString("device").isNotBlank())
        val shader = "#version 450\\nlayout(local_size_x=64) in;\\nlayout(std430,binding=0) buffer B{uint v[];};\\n" +
            "layout(push_constant) uniform P{uint mul; uint add; uint count;} pc;\\n" +
            "void main(){uint i=gl_GlobalInvocationID.x; if(i<pc.count) v[i]=v[i]*pc.mul+pc.add;}"
        val r = s.obj(
            "const n = 100000; const data = new Uint32Array(n); for (let i = 0; i < n; i++) data[i] = i; " +
                "const r = await Quil.compute.vulkan.run({ glsl: '$shader', dispatch: [Math.ceil(n / 64), 1, 1], " +
                "push: new Uint32Array([3, 7, n]), buffers: [{ data, read: true }] }); " +
                "const o = new Uint32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, n); " +
                "let bad = 0; for (let i = 0; i < n; i++) if (o[i] !== i * 3 + 7) bad++; " +
                "return { bad, gpuMs: r.gpuMs, compileMs: r.compileMs, totalMs: r.totalMs, device: r.device, bin: !!window.__quilBin };",
            120_000,
        )
        log("vulkan.run", r)
        assertEquals(r.toString(), 0, r.getInt("bad"))
        assertTrue("GLSL compilado no aparelho", r.getDouble("compileMs") > 0)
        // matmul com push constants, conferido com a CPU
        val mm = s.obj(
            "const m = 96, k = 64, n = 80; const a = new Float32Array(m * k).map((_, i) => (i % 7) - 3); " +
                "const b = new Float32Array(k * n).map((_, i) => (i % 5) - 2); " +
                "const g = await Quil.compute.matmul(a, b, m, k, n, { backend: 'vulkan' }); " +
                "const c = await Quil.compute.matmul(a, b, m, k, n, { backend: 'cpu' }); " +
                "let bad = 0; for (let i = 0; i < m * n; i++) if (Math.abs(g.data[i] - c.data[i]) > 1e-3) bad++; " +
                "return { bad, backend: g.backend, gpuMs: g.gpuMs };",
            120_000,
        )
        log("vulkan.matmul", mm)
        assertEquals(mm.toString(), 0, mm.getInt("bad"))
        assertEquals("vulkan", mm.getString("backend"))
    }

    @Test
    fun vulkanRejectsBadCodeAndRecovers() {
        val s = quil.open(quil.install("VulkanErros")); needVulkan(s)
        val glslError = s.obj(
            "try { await Quil.compute.vulkan.run({ glsl: '#version 450\\nvoid main(){ isto nao compila; }', dispatch: [1,1,1], " +
                "buffers: [{ size: 16, read: true }] }); return { code: 'passou' }; } catch (e) { return { code: e.code, message: e.message }; }",
            60_000,
        )
        log("glsl inválido", glslError)
        assertEquals("gpu_error", glslError.getString("code"))
        assertTrue(glslError.getString("message"), glslError.getString("message").contains("GLSL não compilou"))
        // SPIR-V sem o número mágico: recusado antes do driver
        val spirvError = s.obj(
            "try { await Quil.compute.vulkan.run({ spirv: new Uint32Array([1, 2, 3, 4, 5]), dispatch: [1,1,1], " +
                "buffers: [{ size: 16, read: true }] }); return { code: 'passou' }; } catch (e) { return { code: e.code, message: e.message }; }",
            60_000,
        )
        log("spirv inválido", spirvError)
        assertNotEquals("passou", spirvError.getString("code"))
        // o mesmo processo continua respondendo depois dos erros
        val ok = s.obj(
            "const r = await Quil.compute.vulkan.run({ glsl: '#version 450\\nlayout(local_size_x=1) in;\\n" +
                "layout(std430,binding=0) buffer B{uint v[];};\\nvoid main(){ v[0] = 42u; }', dispatch: [1,1,1], buffers: [{ size: 4, read: true }] }); " +
                "return { v: new Uint32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, 1)[0] };",
            60_000,
        )
        assertEquals(42, ok.getInt("v"))
    }

    @Test
    fun largeBuffersTravelAsBinaryFrames() {
        val s = quil.open(quil.install("Binario")); needVulkan(s)
        // 48 MB de ida e de volta: em base64 isto passaria do limite de 4 MB de texto da ponte
        val r = s.obj(
            "if (!window.__quilBin) return { bin: false }; " +
                "const n = 12 * 1024 * 1024; const data = new Uint32Array(n); for (let i = 0; i < n; i++) data[i] = i; " +
                "const t0 = performance.now(); " +
                "const r = await Quil.compute.vulkan.run({ glsl: '#version 450\\nlayout(local_size_x=256) in;\\n" +
                "layout(std430,binding=0) buffer B{uint v[];};\\nvoid main(){uint i=gl_GlobalInvocationID.x; if(i<uint(v.length())) v[i]=v[i]+1u;}', " +
                "dispatch: [n / 256, 1, 1], buffers: [{ data, read: true }], timeout: 120000 }); " +
                "const o = new Uint32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, n); " +
                "let bad = 0; for (let i = 0; i < n; i += 4099) if (o[i] !== i + 1) bad++; if (o[n - 1] !== n) bad++; " +
                "return { bin: true, bad, bytes: o.byteLength, ms: Math.round(performance.now() - t0), gpuMs: r.gpuMs };",
            240_000,
        )
        log("binário 48 MB", r)
        assertTrue("o WebView do emulador deveria ter ArrayBuffer na ponte", r.getBoolean("bin"))
        assertEquals(r.toString(), 0, r.getInt("bad"))
        assertEquals(48 * 1024 * 1024, r.getInt("bytes"))
    }

    @Test
    fun openclAndAcceleratorsAreReportedHonestly() {
        val s = quil.open(quil.install("Aceleradores"))
        val cl = s.obj("return await Quil.compute.opencl.info();", 60_000)
        log("opencl.info", cl)
        if (!cl.getBoolean("available")) {
            assertTrue(cl.toString(), cl.getString("reason").isNotBlank())
            val run = s.obj(
                "try { await Quil.compute.opencl.run({ source: '__kernel void k(__global int* a){ a[0] = 1; }', kernel: 'k', global: [1], " +
                    "args: [{ buffer: { size: 4, read: true } }] }); return { code: 'rodou' }; } catch (e) { return { code: e.code, message: e.message }; }",
                60_000,
            )
            log("opencl.run sem driver", run)
            assertEquals("unsupported", run.getString("code"))
        } else {
            val run = s.obj(
                "const r = await Quil.compute.opencl.run({ source: '__kernel void k(__global int* a, int n){ int i = get_global_id(0); if (i < n) a[i] = i * 2 + 1; }', " +
                    "kernel: 'k', global: [1024], args: [{ buffer: { size: 4096, read: true } }, { int: 1024 }] }); " +
                    "const o = new Int32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, 1024); let bad = 0; " +
                    "for (let i = 0; i < 1024; i++) if (o[i] !== i * 2 + 1) bad++; return { bad, device: r.device };",
                60_000,
            )
            assertEquals(run.toString(), 0, run.getInt("bad"))
        }
        val acc = s.obj("return await Quil.compute.accelerators();", 120_000)
        log("accelerators", acc)
        val lists = android.os.Build.VERSION.SDK_INT >= 29 // antes disso o Android não diz quais aceleradores tem
        assertEquals(acc.toString(), lists, acc.getJSONObject("nnapi").getBoolean("available"))
        val devices = acc.getJSONArray("devices")
        assertEquals(acc.toString(), lists, devices.length() > 0)
        for (i in 0 until devices.length()) {
            val d = devices.getJSONObject(i)
            // o que o relatório chama de executado precisa ter executado e conferido de verdade
            if (d.getString("status").endsWith("_executed")) assertTrue(d.toString(), d.getBoolean("executed") && d.getBoolean("correct"))
        }
        val names = (0 until devices.length()).map { devices.getJSONObject(it).getString("name") }
        if (names.all { it.startsWith("nnapi-reference") }) {
            assertFalse("emulador não tem NPU", acc.getBoolean("npuDeclared"))
            assertFalse(acc.getBoolean("npuExecuted"))
        }
        val profile = s.obj("return await Quil.hardware.profile();", 30_000)
        assertTrue(profile.getJSONObject("cpu").getJSONArray("clusters").length() >= 1)
    }

    @Test
    fun routerExplainsAndLearnsFromBenchmark() {
        val s = quil.open(quil.install("Roteador"))
        val before = s.obj(
            "localStorage.removeItem('quil.compute.benchmark.v1'); const small = await Quil.compute.route({ m: 8, k: 8, n: 8 }); " +
                "const big = await Quil.compute.route({ m: 512, k: 512, n: 512 }); return { small, big };",
            120_000,
        )
        log("rota antes", before)
        assertEquals("cpu", before.getJSONObject("small").getString("backend"))
        assertFalse(before.getJSONObject("big").getBoolean("measured"))
        assertTrue(before.getJSONObject("big").getString("reason").contains("sem medição"))
        val bench = s.obj("return await Quil.compute.benchmark({ size: 192 });", 300_000)
        log("benchmark", bench)
        assertTrue(bench.getBoolean("saved"))
        val after = s.obj(
            "const r = await Quil.compute.route({ m: 512, k: 512, n: 512 }); " +
                "const a = new Float32Array(300 * 300).fill(1), b = new Float32Array(300 * 300).fill(2); " +
                "const mm = await Quil.compute.matmul(a, b, 300, 300, 300); " +
                "let bad = 0; for (let i = 0; i < mm.data.length; i++) if (Math.abs(mm.data[i] - 600) > 1e-2) bad++; " +
                "return { route: r, used: mm.backend, why: mm.route, fallback: mm.fallback || null, bad };",
            300_000,
        )
        log("rota depois", after)
        val route = after.getJSONObject("route")
        assertTrue(route.toString(), route.getBoolean("measured"))
        assertEquals(bench.getString("best"), route.getString("backend"))
        assertTrue(route.getString("reason").contains("medido neste aparelho"))
        assertEquals(0, after.getInt("bad"))
        assertEquals(route.getString("backend"), after.getJSONObject("why").getString("backend"))
    }
}
