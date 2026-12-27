package com.santiovox.quilproduction

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** O runtime WebAssembly isolado com um programa WASI de verdade (gerado por tools/wasi_minimo.py). */
@RunWith(AndroidJUnit4::class)
class RuntimeTest {
    private val quil = QuilHarness()

    @After
    fun tearDown() = quil.cleanUp()

    private val wasi = "AGFzbQEAAAABIgVgBH9/f38Bf2AJf39/f39+fn9/AX9gAX8Bf2ABfwBgAAACrAEFFndhc2lfc25hcHNob3RfcHJldmlldzEHZmRfcmVhZAAAFndhc2lfc25hcHNob3RfcHJldmlldzEIZmRfd3JpdGUAABZ3YXNpX3NuYXBzaG90X3ByZXZpZXcxCXBhdGhfb3BlbgABFndhc2lfc25hcHNob3RfcHJldmlldzEIZmRfY2xvc2UAAhZ3YXNpX3NuYXBzaG90X3ByZXZpZXcxCXByb2NfZXhpdAADAwIBBAUDAQABBxMCBm1lbW9yeQIABl9zdGFydAAFCuUBAeIBAEH0A0GAAjYCAEH4A0HIATYCAEEAQfQDQQFB2AQQABpB/ANBEDYCAEGABEEFNgIAQYQEQYACNgIAQYgEQdgEKAIANgIAQQFB/ANBAkHgBBABGkEDQQBBIEEJQQFCf0J/QQBB3AQQAhpB3AQoAgBBhARBAUHgBBABGkHcBCgCABADGkEDQQBBMEELQQBCf0J/QQBB3AQQAhpBjARBvAU2AgBBkARByAE2AgBB3AQoAgBBjARBAUHkBBAAGkGUBEG8BTYCAEGYBEHkBCgCADYCAEEBQZQEQQFB4AQQARpBAxAECwspAwBBEAsFb2xhOiAAQSALCXNhaWRhLnR4dABBMAsLZW50cmFkYS50eHQ="

    /** Teclado físico e controle chegam à página assim que o app abre: sem esperar um toque (V5 M-03). */
    @Test
    fun theKeyboardReachesThePageBeforeAnyTouch() {
        val app = quil.install("Teclado")
        val s = quil.open(app)
        s.js("window.teclas = []; addEventListener('keydown', e => teclas.push(e.key)); return 1;")
        quil.waitFor(10_000, "janela em primeiro plano") { s.activity.hasWindowFocus() }
        quil.waitFor(10_000, "página com o foco") { s.page.view.hasFocus() }
        quil.instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_A)
        quil.waitFor(10_000, "a tecla na página") { s.raw("teclas.join()").contains("a") }
    }

    /** Com um app na tela, pedir outro (notificação, Central, atalho) abre o outro; e voltar ao primeiro traz a tela dele, sem criar uma segunda. */
    @Test
    fun askingForAnotherAppWithOneOnScreenOpensTheOther() {
        val a = quil.install("Primeiro"); val b = quil.install("Segundo"); val first = quil.open(a); val second = quil.open(b)
        quil.waitFor(10_000, "o segundo na frente") { second.activity.hasWindowFocus() }
        for ((from, to, id) in listOf(Triple(second, first, a.id), Triple(first, second, b.id))) {
            quil.instrumentation.runOnMainSync { from.activity.startActivity(RunnerActivity.intent(from.activity, id).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            quil.waitFor(10_000, "o app pedido na frente") { to.activity.hasWindowFocus() }
        }
        val tasks = quil.context.getSystemService(android.app.ActivityManager::class.java).appTasks.mapNotNull { it.taskInfo }.filter { it.baseIntent.data?.host == "app" && it.baseIntent.data!!.pathSegments.first() in listOf(a.id, b.id) }
        assertEquals("uma tarefa por app", listOf(a.id, b.id).sorted(), tasks.map { it.baseIntent.data!!.pathSegments.first() }.sorted()); assertEquals("uma tela em cada", listOf(1, 1), tasks.map { it.numActivities })
    }

    @Test
    fun wasiProgramReadsInputWritesFilesAndExitsWithItsCode() {
        val app = quil.install("Wasi")
        val s = quil.open(app)
        val r = s.obj(
            """
            const modulo = Uint8Array.from(atob('$wasi'), c => c.charCodeAt(0));
            const r = await Quil.wasm.run(modulo, { stdin: 'mundo\n', files: { 'entrada.txt': 'conteudo da entrada' } });
            return { exit: r.exitCode, out: r.stdout, err: r.stderr, nomes: Object.keys(r.files), saida: new TextDecoder().decode(r.files['saida.txt']) };
            """,
        )
        assertEquals(3, r.getInt("exit"))
        assertEquals("ola: mundo\nconteudo da entrada", r.getString("out"))
        assertEquals("mundo\n", r.getString("saida"))
        assertEquals("[\"saida.txt\"]", r.getJSONArray("nomes").toString())
    }
}
