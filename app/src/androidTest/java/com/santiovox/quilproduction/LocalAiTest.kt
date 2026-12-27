package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** IA local da 4.12 (M-08). Precisa de `files/sonda.gguf` no app de teste (ver IsolatedAiTest); sem ele é PULADO. */
@RunWith(AndroidJUnit4::class)
class LocalAiTest {
    private val quil = QuilHarness()

    @After fun clean() = quil.cleanUp()

    private lateinit var dir: File

    private fun app(name: String, vararg names: String): QuilHarness.Session {
        val source = File(quil.context.filesDir, "sonda.gguf")
        assumeTrue("sem files/sonda.gguf: modelo de linguagem não testado", source.isFile)
        val app = quil.install(name)
        dir = quil.container.repository.dataDir(app.id).apply { mkdirs() }
        names.forEach { source.copyTo(File(dir, it)) }
        return quil.open(app)
    }

    @Test
    fun theHeaderSaysIfTheModelFitsWithoutLoadingIt() {
        val s = app("IA cabe", "m.gguf")
        File(dir, "cortado.gguf").writeBytes(File(dir, "m.gguf").inputStream().use { i -> ByteArray(3000).also { i.read(it) } })
        File(dir, "falso.gguf").writeText("nada disso é um modelo")
        val r = s.obj(
            "const t0 = performance.now(), c = await Quil.llm.check('m.gguf'), ms = performance.now() - t0, big = await Quil.llm.check('m.gguf', {contextSize: 65536}); " +
                "const code = p => Quil.llm.check(p).then(() => 'ok', e => e.code); return {c, ms, big, cut: await code('cortado.gguf'), fake: await code('falso.gguf'), none: await code('nada.gguf')};",
        )
        val c = r.getJSONObject("c")
        assertEquals(c.toString(), "llama", c.getString("architecture")); assertEquals("Q4_K_M", c.getString("quantization")); assertEquals(30, c.getInt("layers")); assertEquals(8192, c.getInt("trainedContext"))
        assertTrue(c.toString(), c.getBoolean("ok") && c.getBoolean("hasChatTemplate") && !c.getBoolean("embeddings"))
        // 30 camadas x 3 cabeças x 64 x 2 vetores x 2 bytes x 2048 posições
        assertEquals(30L * 3 * 128 * 2 * 2048, c.getLong("cacheBytes"))
        assertTrue("o contexto maior pede mais memória", r.getJSONObject("big").getLong("needBytes") > c.getLong("needBytes"))
        assertEquals("model_error", r.getString("cut")); assertEquals("model_error", r.getString("fake")); assertEquals("not_found", r.getString("none"))
        android.util.Log.i("QuilTeste", "llm.check em ${r.getDouble("ms")} ms: ${c.getString("message")}")
    }

    @Test
    fun theAnswerAlwaysObeysTheSchema() {
        val r = app("IA JSON", "m.gguf").obj(
            """
            const m = await Quil.llm.load('m.gguf', {contextSize: 1024});
            const schema = {type: 'object', properties: {cor: {enum: ['azul', 'verde', 'vermelho']}, nota: {type: 'integer'}, tags: {type: 'array', items: {type: 'string', maxLength: 12}, minItems: 2, maxItems: 2}}, required: ['cor', 'nota', 'tags']};
            const out = [];
            // temperatura alta de propósito: sem a gramática este modelo de 135M não acerta o formato
            for (let k = 0; k < 4; k++) out.push((await m.chat([{role: 'user', content: 'Describe the sky.'}], {json: schema, temperature: 1.6, maxTokens: 200, seed: k + 1})).json);
            const short = await m.generate({prompt: 'x', json: schema, maxTokens: 3}).then(() => 'ok', e => e.code);
            const yes = await m.generate({prompt: 'Is water wet? ', grammar: 'root ::= "sim" | "nao"', maxTokens: 8});
            const bad = await m.generate({prompt: 'x', grammar: 'isto não é gramática ::= ('}).then(() => 'ok', e => e.code + ': ' + e.message);
            const pat = await m.generate({prompt: 'x', json: {type: 'string', pattern: 'a+'}}).then(() => 'ok', e => e.code);
            const after = await m.generate({prompt: 'The capital of France is', maxTokens: 6, temperature: 0});
            await m.close();
            return {out, short, yes: yes.text, bad, pat, after: after.text};
            """,
            240_000,
        )
        val out = r.getJSONArray("out"); assertEquals(4, out.length())
        for (i in 0 until 4) out.getJSONObject(i).let { o ->
            assertTrue(o.toString(), o.getString("cor") in setOf("azul", "verde", "vermelho") && o.get("nota") is Number && o.getJSONArray("tags").length() == 2 && (0..1).all { o.getJSONArray("tags").getString(it).length <= 12 })
        }
        assertEquals("json_incomplete", r.getString("short")); assertTrue(r.getString("yes") in setOf("sim", "nao")); assertTrue(r.getString("bad"), r.getString("bad").startsWith("model_error"))
        assertEquals("unsupported", r.getString("pat")); assertTrue("o modelo continua vivo depois de uma gramática ruim", r.getString("after").isNotEmpty())
        android.util.Log.i("QuilTeste", "IA com esquema: $out")
    }

    @Test
    fun aConversationOnlyProcessesWhatChangedAndTwoModelsFit() {
        val r = app("IA conversa", "m.gguf", "e.gguf").obj(
            """
            const m = await Quil.llm.load('m.gguf', {contextSize: 2048}), e = await Quil.llm.load('e.gguf', {contextSize: 512, embeddings: true});
            const third = await Quil.llm.load('m.gguf').then(() => 'ok', x => x.code);
            const long = 'You are a helpful guide. ' + 'Remember that the museum opens at nine and closes at six. '.repeat(40);
            const talk = [{role: 'system', content: long}, {role: 'user', content: 'Hello!'}];
            const a = await m.chat(talk, {maxTokens: 24, temperature: 0});
            talk.push({role: 'assistant', content: a.text}, {role: 'user', content: 'When does it open?'});
            const b = await m.chat(talk, {maxTokens: 24, temperature: 0});
            const fresh = await m.chat(talk, {maxTokens: 24, temperature: 0, reuse: false});
            const v = await e.embed('museum'), w = await e.embed('gallery');
            let dot = 0; v.forEach((x, i) => dot += x * w[i]);
            await m.close(); await e.close();
            return {third, a, b, fresh, dot, size: v.length};
            """,
            300_000,
        )
        val a = r.getJSONObject("a"); val b = r.getJSONObject("b"); val fresh = r.getJSONObject("fresh")
        assertEquals("busy", r.getString("third")); assertEquals(0, a.getInt("reusedTokens")); assertTrue(b.toString(), b.getInt("reusedTokens") > 400); assertEquals(0, fresh.getInt("reusedTokens"))
        assertEquals("reaproveitar o cache não muda a resposta", fresh.getString("text"), b.getString("text"))
        assertTrue("primeira palavra mais rápida: $b x $fresh", b.getLong("firstTokenMs") < fresh.getLong("firstTokenMs")); assertTrue(r.getDouble("dot") in 0.0..1.0001); assertEquals(576, r.getInt("size"))
        android.util.Log.i("QuilTeste", "conversa: 1ª palavra em ${b.getLong("firstTokenMs")} ms com cache, ${fresh.getLong("firstTokenMs")} ms sem; ${b.getInt("reusedTokens")} de ${b.getInt("promptTokens")} tokens aproveitados")
    }
}
