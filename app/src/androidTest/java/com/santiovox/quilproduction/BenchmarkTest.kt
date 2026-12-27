package com.santiovox.quilproduction

import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Medições de desempenho, memória, processamento e armazenamento com o Quil de verdade. Cada resultado vai para o log
 * (tag QuilBench) e para files/benchmarks.json. Números de emulador servem para comparar versões na MESMA máquina,
 * não para prometer desempenho num celular. Bateria não é medida aqui (veja docs/BENCHMARKS.md).
 */
@RunWith(AndroidJUnit4::class)
class BenchmarkTest {
    private val quil = QuilHarness()
    private val results = JSONObject()

    @After
    fun tearDown() = quil.cleanUp()

    private fun record(name: String, value: Any) {
        results.put(name, value)
        Log.i("QuilBench", "$name = $value")
    }

    private fun pssKb(): Int = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss

    /** PSS (KB) de um processo pelo dumpsys (o renderizador do WebView roda em outro processo). */
    private fun pssOf(pattern: Regex): Int {
        val output = shell("ps -A -o PID,NAME")
        return output.lines().mapNotNull { line ->
            val parts = line.trim().split(Regex("\\s+"), 2)
            if (parts.size == 2 && pattern.containsMatchIn(parts[1])) parts[0] else null
        }.sumOf { pid ->
            Regex("TOTAL PSS:\\s+(\\d+)|TOTAL\\s+(\\d+)").find(shell("dumpsys meminfo $pid"))?.let { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toInt() } ?: 0
        }
    }

    private fun shell(command: String): String {
        val pfd = quil.instrumentation.uiAutomation.executeShellCommand(command)
        return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    @Test
    fun measureEverything() {
        val cpuStart = Process.getElapsedCpuTime()
        val wallStart = SystemClock.elapsedRealtime()
        record("aparelho", "${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${Runtime.getRuntime().availableProcessors()} núcleos")
        record("memoria_quil_antes_kb", pssKb())

        val app = quil.install(
            "Bancada", listOf("network.server", "network.loopback"), runtimes = listOf("pyodide", "typescript"),
        )
        val opens = ArrayList<Long>()
        var s = quil.open(app)
        opens.add(s.openMs)
        repeat(5) {
            s.close()
            s = quil.open(app)
            opens.add(s.openMs)
        }
        record("abrir_app_ms_mediana", opens.drop(1).sorted()[2])
        record("abrir_app_ms_primeira", opens.first())
        record("memoria_quil_com_app_kb", pssKb())
        record("memoria_renderizador_webview_kb", pssOf(Regex("sandboxed_process")))

        fun measure(name: String, body: String, timeout: Long = 180_000) {
            val r = s.js(body, timeout)
            record(name, r!!)
        }

        measure(
            "ponte_chamada_ms_media",
            "const t = performance.now(); for (let i = 0; i < 500; i++) await Quil.app.info(); return +((performance.now() - t) / 500).toFixed(3);",
        )
        measure(
            "ponte_chamadas_paralelas_por_segundo",
            "const t = performance.now(); for (let k = 0; k < 20; k++) await Promise.all(Array.from({length: 50}, () => Quil.permissions.has('camera'))); " +
                "return Math.round(1000 / ((performance.now() - t) / 1000));",
        )
        measure(
            "arquivo_escrita_MBps",
            "const d = new Uint8Array(10 * 1024 * 1024); for (let i = 0; i < d.length; i += 4096) d[i] = i & 255; " +
                "const t = performance.now(); await Quil.fs.writeFile('b/10mb.bin', d); return +(10 / ((performance.now() - t) / 1000)).toFixed(1);",
        )
        measure(
            "arquivo_leitura_ponte_MBps",
            "const t = performance.now(); const b = await Quil.fs.readBytes('b/10mb.bin'); return +(b.length / 1048576 / ((performance.now() - t) / 1000)).toFixed(1);",
        )
        measure(
            "arquivo_leitura_url_MBps",
            "const t = performance.now(); const b = await (await fetch(Quil.fs.url('b/10mb.bin'))).arrayBuffer(); return +(b.byteLength / 1048576 / ((performance.now() - t) / 1000)).toFixed(1);",
        )
        measure(
            "sqlite_10mil_insercoes_ms",
            "const db = await Quil.sql.open('bench'); await db.exec('CREATE TABLE IF NOT EXISTS t(i INTEGER, s TEXT)'); " +
                "const st = Array.from({length: 10000}, (_, i) => ({ sql: 'INSERT INTO t VALUES (?, ?)', params: [i, 'linha ' + i] })); " +
                "const t = performance.now(); for (let k = 0; k < st.length; k += 500) await db.batch(st.slice(k, k + 500)); const ms = Math.round(performance.now() - t); await db.close(); return ms;",
        )
        measure(
            "sqlite_consulta_10mil_ms",
            "const db = await Quil.sql.open('bench'); const t = performance.now(); const r = await db.query('SELECT * FROM t', [], { maxRows: 10000 }); const ms = Math.round(performance.now() - t); await db.close(); return ms + ' (' + r.length + ' linhas)';",
        )
        measure(
            "http_nativo_local_10MB_MBps",
            "const srv = await Quil.server.start({ port: 0, root: 'b' }); const base = 'http://127.0.0.1:' + srv.port; let t = performance.now(); " +
                "let total = 0; for (let i = 0; i < 4; i++) { const r = await Quil.http.fetch(base + '/10mb.bin'); total += (await r.arrayBuffer()).byteLength; } " +
                "const mbps = +(total / 1048576 / ((performance.now() - t) / 1000)).toFixed(1); await srv.stop(); return mbps;",
        )
        measure(
            "aes_gcm_keystore_512KB_ms",
            "await Quil.crypto.createKey('b', { type: 'aes', overwrite: true }); const d = new Uint8Array(524288); const t = performance.now(); " +
                "for (let i = 0; i < 5; i++) { const box = await Quil.crypto.encrypt('b', d); await Quil.crypto.decrypt('b', box); } return Math.round((performance.now() - t) / 10);",
        )
        measure(
            "wasm_isolado_primeira_ms",
            "const t = performance.now(); await Quil.wasm.script('return 1', null); return Math.round(performance.now() - t);",
        )
        measure(
            "wasm_isolado_seguinte_ms",
            "const t = performance.now(); for (let i = 0; i < 20; i++) await Quil.wasm.script('return 1', null); return +((performance.now() - t) / 20).toFixed(1);",
        )
        measure(
            "calculo_js_pagina_ms",
            "const t = performance.now(); let a = 0; for (let i = 0; i < 2e8; i++) a = (a + i * 7) % 1000003; return Math.round(performance.now() - t);",
        )
        // Não há SharedArrayBuffer (a página não é "cross-origin isolated"): a alternativa ao WASM com threads é
        // dividir o trabalho entre Workers independentes. Aqui o MESMO total de contas dividido em 4.
        measure("shared_array_buffer", "return typeof SharedArrayBuffer + ' / crossOriginIsolated=' + self.crossOriginIsolated;")
        measure(
            "calculo_4_workers_ms",
            "const code = 'onmessage = e => { const n = e.data; let a = 0; for (let i = 0; i < n; i++) a = (a + i * 7) % 1000003; postMessage(a); }'; " +
                "const url = URL.createObjectURL(new Blob([code], { type: 'text/javascript' })); " +
                "const workers = Array.from({ length: 4 }, () => new Worker(url)); const t = performance.now(); " +
                "await Promise.all(workers.map(w => new Promise((res, rej) => { w.onmessage = res; w.onerror = rej; w.postMessage(5e7); }))); " +
                "const ms = Math.round(performance.now() - t); workers.forEach(w => w.terminate()); return ms;",
        )
        measure(
            "calculo_js_isolado_ms",
            "const r = await Quil.wasm.script('const t = Date.now(); let a = 0; for (let i = 0; i < 2e8; i++) a = (a + i * 7) % 1000003; return Date.now() - t', null, { timeout: 120000 }); return r.result;",
        )
        measure(
            "pyodide_carga_ms",
            "const t = performance.now(); await Quil.pyodide.load(); return Math.round(performance.now() - t);",
        )
        measure(
            "pyodide_soma_10milhoes_ms",
            "const t = performance.now(); await Quil.pyodide.run('sum(range(10_000_000))'); return Math.round(performance.now() - t);",
        )
        measure(
            "typescript_carga_ms",
            "const t = performance.now(); await Quil.ts.load(); return Math.round(performance.now() - t);",
        )
        measure(
            "ocr_900x260_ms",
            "const c = document.createElement('canvas'); c.width = 900; c.height = 260; const g = c.getContext('2d'); g.fillStyle = '#fff'; g.fillRect(0, 0, 900, 260); " +
                "g.fillStyle = '#000'; g.font = '52px sans-serif'; g.fillText('Relatório de produção 1234', 30, 120); " +
                "await Quil.fs.writeFile('b/ocr.png', await new Promise(r => c.toBlob(r, 'image/png'))); await Quil.ocr.run('b/ocr.png'); " +
                "const t = performance.now(); for (let i = 0; i < 3; i++) await Quil.ocr.run('b/ocr.png'); return Math.round((performance.now() - t) / 3);",
        )
        record("memoria_quil_fim_kb", pssKb())
        record("memoria_renderizador_fim_kb", pssOf(Regex("sandboxed_process")))
        record("cpu_do_processo_quil_ms", Process.getElapsedCpuTime() - cpuStart)
        record("duracao_total_ms", SystemClock.elapsedRealtime() - wallStart)

        val info = quil.context.applicationInfo
        record("apk_instalado_MB", File(info.sourceDir).length() / 1048576)
        fun size(f: File): Long = if (f.isDirectory) (f.listFiles()?.sumOf { size(it) } ?: 0) else f.length()
        record("dados_do_app_de_teste_MB", size(quil.container.repository.appDir(app.id)) / 1048576)
        record("tessdata_copiado_MB", size(File(quil.context.noBackupFilesDir, "tesseract")) / 1048576)
        File(quil.context.filesDir, "benchmarks.json").writeText(results.toString(2))
    }
}
