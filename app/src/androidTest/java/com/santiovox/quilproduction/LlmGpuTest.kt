package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * V5 Fase 2 (LLM acelerado): o mesmo GGUF na CPU e na GPU (backend Vulkan do llama.cpp, processo isolado).
 * Precisa de `files/sonda.gguf` no app de teste (ver IsolatedAiTest); sem ele é PULADO.
 * No emulador a GPU é a do PC por trás do gfxstream: o teste prova que o caminho funciona, não mede um celular.
 */
@RunWith(AndroidJUnit4::class)
class LlmGpuTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    @Test
    fun sameModelRunsOnCpuAndOnVulkan() {
        val source = File(quil.context.filesDir, "sonda.gguf")
        assumeTrue("sem files/sonda.gguf: LLM acelerado não testado", source.isFile)
        val app = quil.install("LlmGpu")
        source.copyTo(File(quil.container.repository.dataDir(app.id).apply { mkdirs() }, "m.gguf"))
        val s = quil.open(app)
        val run = "async function rodar(gpu) { const m = await Quil.llm.load('m.gguf', { contextSize: 512, gpu }); " +
            "const t0 = performance.now(); const g = await m.generate({ prompt: 'The capital of France is', maxTokens: 48, temperature: 0 }); " +
            "const ms = performance.now() - t0; await m.close(); " +
            "return { backend: m.info ? m.info.backend : null, info: m.info || null, tokens: g.tokens, text: g.text, tps: g.tokens / (ms / 1000) }; } "
        val cpu = s.obj(run + "return await rodar(false);", 240_000)
        Log.i("LlmGpuTest", "CPU: $cpu")
        val gpu = s.obj(run + "return await rodar('auto');", 300_000)
        Log.i("LlmGpuTest", "GPU (auto): $gpu")
        assertTrue(cpu.toString(), cpu.getInt("tokens") > 0)
        assertTrue(gpu.toString(), gpu.getInt("tokens") > 0)
        val info = gpu.optJSONObject("info")
        Log.i("LlmGpuTest", "backend usado: ${info?.optString("backend")} gpu=${info?.optJSONObject("gpu")}")
        // 'auto' nunca falha por falta de GPU; quando a GPU existe, o backend tem de ser o Vulkan
        if (info?.optJSONObject("gpu")?.optBoolean("available") == true) assertEquals("vulkan", info.getString("backend"))
        // pedir GPU obrigatória num aparelho sem ela falha com motivo (aqui só registra o que acontece)
        val strict = s.obj("try { const m = await Quil.llm.load('m.gguf', { contextSize: 256, gpu: true }); const b = m.info.backend; await m.close(); return { ok: true, b }; } " +
            "catch (e) { return { ok: false, code: e.code, message: e.message }; }", 240_000)
        Log.i("LlmGpuTest", "GPU obrigatória: $strict")
    }
}
