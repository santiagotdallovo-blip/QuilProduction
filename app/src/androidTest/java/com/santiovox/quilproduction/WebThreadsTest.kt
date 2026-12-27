package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.WebThreads
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** `threads: true`: SharedArrayBuffer e vários núcleos de verdade, só no app que pediu. */
@RunWith(AndroidJUnit4::class)
class WebThreadsTest {
    private val quil = QuilHarness()

    @After fun clean() = quil.cleanUp()

    private fun html(name: String, extra: String) = "<!doctype html><html><head><meta charset=utf-8><title>$name</title>" +
        "<script type='quil+json'>{\"format\":1,\"id\":\"teste.${name.lowercase()}\",\"name\":\"$name\",\"version\":\"1.0.0\",\"permissions\":[]$extra}</script></head><body><iframe id=q srcdoc='<p>quadro</p>'></iframe></body></html>"

    @Test
    fun onlyTheAppThatAsksGetsSharedMemoryAndRunsInParallel() {
        val plain = quil.open(quil.installHtml(html("SemThreads", ""), emptySet()))
        val p = plain.obj("return {iso: self.crossOriginIsolated, sab: typeof SharedArrayBuffer};")
        assertFalse(p.toString(), p.getBoolean("iso"))

        val s = quil.open(quil.installHtml(html("ComThreads", ",\"threads\":true"), emptySet()))
        val state = s.obj("return {iso: self.crossOriginIsolated, sab: typeof SharedArrayBuffer, ua: navigator.userAgent, cores: navigator.hardwareConcurrency};")
        android.util.Log.i("QuilTeste", "threads: suporte=${WebThreads.supported()} $state")
        assumeTrue("este WebView não tem a lista de origens isoladas", WebThreads.supported())
        assertTrue(state.toString(), state.getBoolean("iso")); assertEquals("function", state.getString("sab"))
        val r = s.obj(
            """
            const src = `onmessage = e => { const {sab, i, n, end} = e.data, v = new Int32Array(sab); Atomics.add(v, 0, 1); Atomics.notify(v, 0); while (Atomics.load(v, 0) < n) Atomics.wait(v, 0, Atomics.load(v, 0), 50);
              const t0 = performance.now(); let x = 0; for (let k = 0; k < 6e7; k++) x = (x * 31 + k) | 0; Atomics.add(v, 1, 1); postMessage({i, iso: self.crossOriginIsolated, ms: performance.now() - t0, x}); }`;
            const url = URL.createObjectURL(new Blob([src], {type: 'text/javascript'}));
            const run = async n => { const sab = new SharedArrayBuffer(8), t0 = performance.now(); const l = await Promise.all([...Array(n)].map((_, i) => new Promise((ok, no) => { const w = new Worker(url); w.onmessage = e => { ok(e.data); w.terminate(); }; w.onerror = no; w.postMessage({sab, i, n}); })));
              return {done: new Int32Array(sab)[1], wall: performance.now() - t0, sum: l.reduce((a, b) => a + b.ms, 0), iso: l.every(x => x.iso)}; };
            // módulo com memória compartilhada: (module (memory (export "m") 1 1 shared) (func (export "f") (result i32) i32.const 0 i32.const 5 i32.atomic.rmw.add i32.const 0 i32.atomic.load i32.add))
            const bytes = new Uint8Array([0,97,115,109,1,0,0,0,1,5,1,96,0,1,127,3,2,1,0,5,4,1,3,1,1,7,9,2,1,109,2,0,1,102,0,0,10,19,1,17,0,65,0,65,5,254,30,2,0,65,0,254,16,2,0,106,11]);
            const {instance} = await WebAssembly.instantiate(bytes);
            return {four: await run(4), wasm: instance.exports.f(), shared: instance.exports.m.buffer instanceof SharedArrayBuffer, frame: document.getElementById('q').contentDocument.body.innerText.trim()};
            """,
            90_000,
        )
        android.util.Log.i("QuilTeste", "threads: $r")
        val four = r.getJSONObject("four")
        assertEquals(4, four.getInt("done")); assertTrue(r.toString(), four.getBoolean("iso")); assertEquals(5, r.getInt("wasm")); assertTrue(r.getBoolean("shared")); assertEquals("quadro", r.getString("frame"))
        assertTrue("rodou em paralelo: $four", four.getDouble("wall") < four.getDouble("sum") * 0.75)
        assertFalse("o outro app continua sem isolamento", plain.obj("return {iso: self.crossOriginIsolated};").getBoolean("iso"))
    }
}
