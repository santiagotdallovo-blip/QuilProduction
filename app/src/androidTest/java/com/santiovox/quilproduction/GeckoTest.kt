package com.santiovox.quilproduction

import android.os.SystemClock
import android.util.Log
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.gecko.GeckoGate
import com.santiovox.quilproduction.gecko.GeckoPage
import com.santiovox.quilproduction.runtime.Continuity
import com.santiovox.quilproduction.runtime.WebEngine
import com.santiovox.quilproduction.runtime.WebEngines
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket

/** AD-22: o mesmo app, o mesmo conjunto de provas, nos dois motores. */
@RunWith(AndroidJUnit4::class)
class GeckoTest {
    private val quil = QuilHarness()
    private val c get() = quil.context

    @After fun after() = quil.cleanUp()

    private fun use(a: AppEntity, e: WebEngine) = runBlocking { WebEngines.choose(c, a.id, e); assertEquals(e, WebEngines.of(c, a.id)) }
    /** Os dois motores; num aparelho de WebView antigo demais só existe o Gecko. */
    private fun both(test: (WebEngine) -> Unit) = WebEngine.entries.filter { it == WebEngine.GECKO || com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null }.forEach { e -> Log.i("QuilTeste", "motor: ${e.label}"); test(e) }
    private fun note(e: WebEngine, t: String) = Log.i("QuilTeste", "[${e.id}] $t")

    private fun shoot(n: String) { val b = quil.instrumentation.uiAutomation.takeScreenshot() ?: return; java.io.File(c.getExternalFilesDir(null), "$n.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) } }

    /** O meio de um elemento, em pontos da tela. */
    private fun spot(s: QuilHarness.Session, selector: String): Pair<Float, Float> {
        val r = s.obj("const e = document.querySelector('$selector').getBoundingClientRect(); return { x: (e.x + e.width / 2) / innerWidth, y: (e.y + e.height / 2) / innerHeight }")
        val at = IntArray(2); var w = 0; var h = 0
        quil.instrumentation.runOnMainSync { s.page.view.getLocationOnScreen(at); w = s.page.view.width; h = s.page.view.height }
        return at[0] + (r.getDouble("x") * w).toFloat() to at[1] + (r.getDouble("y") * h).toFloat()
    }

    /** Toque de verdade no meio de um elemento. */
    private fun tap(s: QuilHarness.Session, selector: String) {
        val (x, y) = spot(s, selector); val t = SystemClock.uptimeMillis()
        for ((a, d) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 60L)) { SystemClock.sleep(d); val m = MotionEvent.obtain(t, t + d, a, x, y, 0).apply { source = android.view.InputDevice.SOURCE_TOUCHSCREEN }; quil.instrumentation.uiAutomation.injectInputEvent(m, true); m.recycle() }
    }


    private fun screen(text: String, timeoutMs: Long = 15_000): AccessibilityNodeInfo {
        var n: AccessibilityNodeInfo? = null
        quil.waitFor(timeoutMs, "«$text» na tela") { n = quil.instrumentation.uiAutomation.fresh().rootInActiveWindow?.findAccessibilityNodeInfosByText(text)?.firstOrNull { it.isVisibleToUser }; n != null }
        return n!!
    }
    private fun press(text: String) { var n: AccessibilityNodeInfo? = screen(text); while (n != null && !n.isClickable) n = n.parent; assertTrue(n!!.performAction(AccessibilityNodeInfo.ACTION_CLICK)) }

    @Test fun theBridgeTheFilesAndTheIsolationAreTheSame() = both { e ->
        val a = quil.install("Ponte ${e.id}", listOf("storage.files")); use(a, e); val s = quil.open(a); assertEquals(e, s.page.engine); note(e, "aberto em ${s.openMs} ms")
        val o = s.obj("""
            const u = new Uint8Array(9000000); for (let i = 0; i < u.length; i++) u[i] = i * 7 >> 2;
            const t = performance.now(); await Quil.fs.writeFile('pasta/dados.bin', u); await Quil.fs.writeFile('texto.txt', 'ação ☺ ' + location.origin);
            const v = await Quil.fs.readBytes('pasta/dados.bin'); let same = v.length === u.length; for (let i = 0; i < u.length && same; i++) same = v[i] === u[i];
            const ms = Math.round(performance.now() - t), url = await Quil.fs.url('pasta/dados.bin'), r = await fetch(url, { headers: { Range: 'bytes=1000000-1000009' } });
            const part = new Uint8Array(await r.arrayBuffer()), all = (await (await fetch(url)).arrayBuffer()).byteLength;
            let other; try { other = (await fetch(location.origin.replace(/[a-z0-9]+(?=\.(invalid|localhost)$)/i, 'outroapp') + '/')).status; } catch (x) { other = 'recusado'; }
            return { same, ms, texto: await Quil.fs.readText('texto.txt') === 'ação ☺ ' + location.origin, estado: r.status, parte: part.length === 10 && part.every((x, i) => x === (((1000000 + i) * 7 >> 2) & 255)), all, other,
              seguro: isSecureContext, script: document.scripts.length, porta: typeof __quilNative, erro: await Quil.fs.readText('nada.txt').then(() => 'leu', x => x.code) }""")
        note(e, o.toString())
        assertTrue(o.toString(), o.getBoolean("same") && o.getBoolean("texto") && o.getBoolean("parte") && o.getBoolean("seguro"))
        assertEquals(206, o.getInt("estado")); assertEquals(9_000_000, o.getInt("all")); assertEquals("recusado", o.getString("other")); assertEquals("not_found", o.getString("erro"))
        s.close()
    }

    @Test fun anOldSiteRunsInBoth() = both { e ->
        val page = "<html><head><title>Loja do Z\u00e9</title><meta http-equiv=\"Content-Type\" content=\"text/html; charset=windows-1252\"><script language=\"JavaScript\">var veio=typeof Quil; function soma(){document.forms[0].total.value=eval(document.forms[0].a.value)+1; return false;}</script></head>" +
            "<body bgcolor=#C0C0C0 onload=\"window.carregou=1\"><center><table width=760 border=1><tr><td><font size=5>Pre\u00e7o: 10 \u20ac</font></td></tr></table><form onsubmit=\"return soma()\"><input name=a value='2*3'><input name=total><input type=submit id=vai value=Somar></form><script>document.write('<p id=escrito>'+(document.all?'tudo':'nada')+'</p>')</script></center></body></html>"
        val f = java.io.File(c.cacheDir, "antigo.html").apply { writeBytes(page.toByteArray(charset("windows-1252"))) }
        val a = runBlocking { val st = quil.container.stager.stageOwnFile(f, "loja antiga ${e.id}.html"); quil.container.repository.install(st.request, com.santiovox.quilproduction.data.InstallMode.New, emptySet()) }; quil.installedIds().add(a.id)
        use(a, e); val s = quil.open(a); tap(s, "#vai"); SystemClock.sleep(500)
        val o = s.obj("return { preco: document.querySelector('font').textContent, veio, carregou: window.carregou, total: document.forms[0].total.value, escrito: document.getElementById('escrito').textContent, modo: document.compatMode, titulo: document.title, largura: innerWidth, corta: document.documentElement.scrollWidth > innerWidth + 1 }")
        note(e, o.toString())
        assertEquals("Pre\u00e7o: 10 \u20ac", o.getString("preco")); assertEquals("object", o.getString("veio")); assertEquals(1, o.getInt("carregou")); assertEquals("7", o.getString("total")); assertEquals("BackCompat", o.getString("modo"))
        assertFalse("a página de 760 cabe na tela", o.getBoolean("corta")); s.close()
    }

    @Test fun threeDDrawsInBoth() = both { e ->
        val a = quil.install("Tres D ${e.id}"); use(a, e); val s = quil.open(a)
        val o = s.obj("""
            const k = document.createElement('canvas'); k.width = k.height = 256; document.body.append(k); const g = k.getContext('webgl2', { depth: true, preserveDrawingBuffer: true }); if (!g) return { gl: null, um: !!document.createElement('canvas').getContext('webgl') };
            const sh = (t, x) => { const y = g.createShader(t); g.shaderSource(y, '#version 300 es\nprecision highp float;' + x); g.compileShader(y); if (!g.getShaderParameter(y, g.COMPILE_STATUS)) throw new Error(g.getShaderInfoLog(y)); return y; };
            const p = g.createProgram(); g.attachShader(p, sh(g.VERTEX_SHADER, 'in vec3 p; uniform float z; void main(){ gl_Position = vec4(p.xy, z, 1.); }')); g.attachShader(p, sh(g.FRAGMENT_SHADER, 'uniform vec4 c; out vec4 o; void main(){ o = c; }')); g.linkProgram(p); g.useProgram(p);
            g.bindBuffer(g.ARRAY_BUFFER, g.createBuffer()); g.bufferData(g.ARRAY_BUFFER, new Float32Array([-1,-1,0, 3,-1,0, -1,3,0]), g.STATIC_DRAW); const l = g.getAttribLocation(p, 'p'); g.enableVertexAttribArray(l); g.vertexAttribPointer(l, 3, g.FLOAT, false, 0, 0); g.enable(g.DEPTH_TEST);
            const draw = (z, c) => { g.uniform1f(g.getUniformLocation(p, 'z'), z); g.uniform4fv(g.getUniformLocation(p, 'c'), c); g.drawArrays(g.TRIANGLES, 0, 3); };
            draw(-.5, [0, 1, 0, 1]); draw(.5, [1, 0, 0, 1]); const px = new Uint8Array(4); g.readPixels(128, 128, 1, 1, g.RGBA, g.UNSIGNED_BYTE, px);
            let n = 0; const t0 = performance.now(); await new Promise(ok => { const f = () => { draw(-.5, [0, 1, 0, 1]); n++; performance.now() - t0 < 2000 ? requestAnimationFrame(f) : ok(); }; requestAnimationFrame(f); });
            const d = g.getExtension('WEBGL_debug_renderer_info'); return { px: Array.from(px).join(), qps: Math.round(n / 2), gl: g.getParameter(d ? d.UNMASKED_RENDERER_WEBGL : g.RENDERER), wasm: typeof WebAssembly }""")
        val es = quil.context.getSystemService(android.app.ActivityManager::class.java).deviceConfigurationInfo.reqGlEsVersion
        if (o.isNull("gl") && es < 0x30000) { note(e, "só OpenGL ES 2: $o"); assertTrue("sem WebGL 2, o WebGL 1 tem de existir", o.getBoolean("um")); s.close(); return@both }
        note(e, o.toString()); assertEquals("0,255,0,255", o.getString("px")); assertTrue("quadros: $o", o.getInt("qps") >= 10); s.close()
    }

    @Test fun whatWasNotAllowedStaysClosedInBoth() = both { e ->
        val a = quil.install("Negado ${e.id}", listOf("network.internet", "device.camera"), granted = emptyList()); for (p in listOf(com.santiovox.quilproduction.permissions.QuilPermission.NETWORK_INTERNET, com.santiovox.quilproduction.permissions.QuilPermission.CAMERA, com.santiovox.quilproduction.permissions.QuilPermission.LOCATION)) quil.set(a, p, com.santiovox.quilproduction.permissions.PermState.DENY)
        use(a, e); val s = quil.open(a)
        val o = s.obj("""
            const no = p => Promise.race([p.then(() => 'passou', x => x.name || 'erro'), new Promise(ok => setTimeout(ok, 15000, 'sem resposta'))]);
            const ws = new Promise((ok, x) => { try { const w = new WebSocket('wss://example.com/'); w.onopen = ok; w.onerror = () => x({ name: 'fechado' }); } catch (z) { x(z); } });
            const img = new Promise((ok, x) => { const i = new Image(); i.onload = ok; i.onerror = () => x({ name: 'sem imagem' }); i.src = 'https://www.google.com/favicon.ico'; });
            const lugar = new Promise((ok, x) => { const t = performance.now(); navigator.geolocation.getCurrentPosition(ok, z => { window.lugarFoi = z.code + ' em ' + Math.round(performance.now() - t); x({ name: 'negado ' + z.code }); }); });
            const pop = (() => { try { return window.open('https://example.com/') === null; } catch (_) { return true; } })();
            return { rede: await no(fetch('https://example.com/', { mode: 'no-cors' })), ws: await no(ws), img: await no(img), lugar: await no(lugar), camera: await no(navigator.mediaDevices.getUserMedia({ video: true })), pop, quil: await Quil.http.fetch('https://example.com/').then(() => 'passou', x => x.code) }""")
        SystemClock.sleep(3000); note(e, o.toString() + s.raw("window.lugarFoi")); shoot("negado-${e.id}")
        for (k in listOf("rede", "ws", "img", "lugar", "camera", "quil")) assertFalse("$k: $o", o.getString(k) == "passou" || o.getString(k) == "sem resposta"); assertTrue(o.getBoolean("pop"))
        s.raw("location.href = 'https://example.com/'; 0"); SystemClock.sleep(1500); assertTrue("a página não sai do lugar", s.read("location.host").startsWith("\"${a.id}.")); s.close()
    }

    @Test fun fullScreenOpensAndTheBackButtonLeavesItInBoth() = both { e ->
        val a = quil.install("Cheia ${e.id}"); use(a, e); val s = quil.open(a)
        s.js("document.body.innerHTML = '<div id=palco style=\"width:200px;height:200px;background:#0a0\">jogo</div><button id=b style=\"width:200px;height:80px\">cheia</button>'; document.getElementById('b').onclick = () => document.getElementById('palco').requestFullscreen().catch(x => window.falha = String(x)); return 1")
        tap(s, "#b"); quil.waitFor(10_000, "tela cheia (${s.raw("window.falha")})") { s.raw("!!document.fullscreenElement") == "true" }
        SystemClock.sleep(600); val o = s.obj("const r = document.getElementById('palco').getBoundingClientRect(); return { w: r.width / screen.width, h: r.height / screen.height }"); note(e, o.toString()); assertTrue(o.toString(), o.getDouble("w") > .95 && o.getDouble("h") > .85)
        quil.instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        quil.waitFor(10_000, "sair da tela cheia") { s.raw("!!document.fullscreenElement") == "false" }; assertFalse(s.activity.isFinishing); s.close()
    }

    /** As janelas da página são as mesmas nos dois motores: título com o nome do app, botões em português e saída para a página que insiste. */
    @Test fun theQuestionsOfThePageAreTheSameInBoth() = both { e ->
        val a = quil.install("Perguntas ${e.id}"); use(a, e); val s = quil.open(a); s.raw("window.pausa = () => new Promise(ok => setTimeout(ok, 300)); 0")
        s.start("p1", "await pausa(); return confirm('Apagar tudo mesmo?')"); screen("Apagar tudo mesmo?"); screen("Perguntas ${e.id}"); assertTrue(quil.instrumentation.uiAutomation.fresh().rootInActiveWindow.findAccessibilityNodeInfosByText(".invalid").isEmpty()); press("OK"); assertEquals(true, s.result("p1"))
        s.start("p2", "await pausa(); return prompt('Seu nome?', 'Ana')"); screen("Seu nome?"); press("OK"); assertEquals("Ana", s.result("p2"))
        s.start("p3", "await pausa(); return confirm('De novo?')"); screen("De novo?"); press("Cancelar"); assertEquals(false, s.result("p3"))
        s.start("p4", "await pausa(); return confirm('E agora?')"); screen("E agora?"); press("Não mostrar mais"); assertEquals(false, s.result("p4"))
        s.start("p5", "await pausa(); const t = performance.now(); return [confirm('Insisto'), performance.now() - t < 1000].join()"); assertEquals("false,true", s.result("p5"))
        s.js("document.body.innerHTML = '<select id=s style=\"width:240px;height:80px\"><optgroup label=Frutas><option value=1>Uva</option><option value=2>Manga</option></optgroup></select>'; return 1")
        tap(s, "#s"); press("Manga"); quil.waitFor(5_000, "a escolha chegar") { s.raw("document.getElementById('s').value") == "\"2\"" }
        // uma tela com a internet permitida alcança a rede pelo Quil; o console da página chega à central
        s.raw("console.error('erro de prova do gecko'); 0"); quil.waitFor(5_000, "o console na central") { quil.container.debug.events(a.id).any { "erro de prova do gecko" in it.text } }
        s.close()
    }

    /** AD-22: escolher um arquivo, baixar com o link comum da Web e usar a câmera, com e sem permissão. */
    @Test fun filesAndCameraWorkTheSameInBoth() = both { e ->
        val doc = java.io.File(c.cacheDir, "share").apply { mkdirs() }.let { java.io.File(it, "nota-${System.nanoTime()}.txt").apply { writeText("do aparelho") } }
        val uri = androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.fileprovider", doc)
        val m = object : android.app.Instrumentation.ActivityMonitor() {
            override fun onStartActivity(i: android.content.Intent): android.app.Instrumentation.ActivityResult? {
                @Suppress("DEPRECATION") val real = if (i.action == android.content.Intent.ACTION_CHOOSER) i.getParcelableExtra(android.content.Intent.EXTRA_INTENT)!! else i
                return if (real.action in setOf(android.content.Intent.ACTION_GET_CONTENT, android.content.Intent.ACTION_OPEN_DOCUMENT)) android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, android.content.Intent().setData(uri)) else null
            }
        }
        quil.instrumentation.addMonitor(m); val out = "saida-${System.nanoTime()}.txt"
        try {
            for (p in listOf(android.Manifest.permission.CAMERA)) quil.instrumentation.uiAutomation.grantRuntimePermission(c.packageName, p)
            val a = quil.install("Arquivos${e.id}", listOf("storage.files", "camera")); use(a, e); val s = quil.open(a)
            s.js("document.body.innerHTML = '<input id=f type=file accept=\"text/plain\" style=\"display:block;width:280px;height:90px\"><a id=d style=\"display:block;width:280px;height:90px;font-size:30px\">Baixar</a>'; const d = document.getElementById('d'); d.download = '$out'; d.href = URL.createObjectURL(new Blob(['ação'], {type: 'text/plain'})); return 1")
            s.js("window.K = []; for (const n of ['pointerdown', 'click', 'change', 'cancel']) document.addEventListener(n, ev => K.push(n + ':' + ev.target.id), true); return 1")
            tap(s, "#f"); quil.waitFor(15_000, "o arquivo na página; eventos ${SystemClock.sleep(3_000).let { s.raw("JSON.stringify(K)") }}") { s.raw("document.getElementById('f').files.length") == "1" }
            assertEquals("do aparelho", s.js("return await document.getElementById('f').files[0].text()"))
            fun old() = @Suppress("DEPRECATION") android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS).walkTopDown().maxDepth(3).firstOrNull { it.name == out }
            fun saved(): String? = if (android.os.Build.VERSION.SDK_INT < 29) old()?.takeIf { it.length() > 0 }?.readText() else c.contentResolver.query(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf("_id"), "_display_name=?", arrayOf(out), null)?.use { q -> if (!q.moveToFirst()) null else c.contentResolver.openInputStream(android.content.ContentUris.withAppendedId(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, q.getLong(0)))?.use { String(it.readBytes()) } }
            tap(s, "#d"); quil.waitFor(15_000, "o arquivo em Downloads") { saved() != null }; assertEquals("ação", saved())
            val cam = s.js("const s = await navigator.mediaDevices.getUserMedia({video: true}); const v = document.createElement('video'); v.muted = true; v.srcObject = s; document.body.append(v); await v.play(); for (let i = 0; i < 80 && !v.videoWidth; i++) await new Promise(o => setTimeout(o, 100)); const w = v.videoWidth; s.getTracks().forEach(t => t.stop()); return w")
            note(e, "câmera: $cam px"); assertTrue("câmera $cam", cam.toString().toDouble() > 0); s.close()
            val no = quil.install("SemCamera${e.id}", listOf("camera"), granted = emptyList()); quil.set(no, com.santiovox.quilproduction.permissions.QuilPermission.CAMERA, com.santiovox.quilproduction.permissions.PermState.DENY); use(no, e); val n = quil.open(no)
            assertEquals("NotAllowedError", n.js("return await navigator.mediaDevices.getUserMedia({video: true}).then(() => 'abriu', e => e.name)")); n.close()
        } finally { quil.instrumentation.removeMonitor(m); doc.delete(); if (android.os.Build.VERSION.SDK_INT >= 29) c.contentResolver.delete(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, "_display_name=?", arrayOf(out)) }
    }

    /** AD-21: mouse e teclado ligados ao aparelho. O botão direito é da página, e nem ele nem a rodinha tiram a pessoa do app. */
    @Test fun aRealMouseAndKeyboardWorkTheSameInBoth() { assumeTrue("o Android só deixa criar um mouse de teste a partir do 12", android.os.Build.VERSION.SDK_INT >= 31); VirtualMouse().use { m -> VirtualKeys("Teclado de teste", listOf(17, 105)).use { k -> both { e ->
        val a = quil.install("Mouse ${e.id}"); use(a, e); val s = quil.open(a)
        s.js("document.body.innerHTML = '<div id=p style=\"height:300px;background:#cde\">alvo</div><div style=\"height:4000px\"></div>'; window.M = []; window.P = []; const p = document.getElementById('p'); " +
            "for (const n of ['mousemove', 'mousedown', 'mouseup', 'click', 'contextmenu']) p.addEventListener(n, ev => { const k = n + ev.button; if (M[M.length - 1] !== k) M.push(k); if (n == 'contextmenu') ev.preventDefault(); }); " +
            "p.addEventListener('pointerdown', ev => P.push(ev.pointerType)); for (const n of ['keydown', 'keyup']) addEventListener(n, ev => { if (!ev.repeat) M.push(n + ev.code + ev.isTrusted); }); return 1")
        fun saw() = s.raw("JSON.stringify([M, P, Math.round(scrollY)])").replace("\\", "")
        assertTrue("o cursor não chegou à página: ${saw()}", m.seek { "mousemove0" in saw() }); repeat(4) { m.move(4, 6) }
        m.click(VirtualMouse.LEFT); SystemClock.sleep(700); note(e, "depois do clique: ${saw()}"); quil.waitFor(8_000, "o clique") { saw().let { "mousedown0" in it && "mouseup0" in it && "click0" in it && "\"mouse\"" in it } }
        m.click(VirtualMouse.RIGHT); SystemClock.sleep(1_500); note(e, "mouse: ${saw()}"); assertTrue("o botão direito: ${saw()}", "contextmenu2" in saw() || "mousedown2" in saw())
        repeat(6) { m.wheel(-1) }; quil.waitFor(8_000, "a rodinha rola") { s.raw("Math.round(scrollY)").toInt() > 60 }
        k.press(17); k.press(105); quil.waitFor(8_000, "as teclas") { saw().let { "keydownKeyWtrue" in it && "keyupKeyWtrue" in it && "keydownArrowLefttrue" in it && "keyupArrowLefttrue" in it } }
        note(e, "mouse e teclado: ${saw()}"); assertFalse("o app continua aberto", s.activity.isFinishing); s.close()
    } } } }

    /** O microfone pela página: grava de verdade quando a pessoa deixou; negado, a página recebe a recusa do padrão da Web. */
    @Test fun theMicrophoneWorksTheSameInBoth() = both { e ->
        quil.instrumentation.uiAutomation.grantRuntimePermission(c.packageName, android.Manifest.permission.RECORD_AUDIO)
        val a = quil.install("Microfone ${e.id}", listOf("microphone")); use(a, e); val s = quil.open(a)
        val got = s.obj("const m = await navigator.mediaDevices.getUserMedia({audio: true}), r = new MediaRecorder(m), parts = []; r.ondataavailable = ev => parts.push(ev.data); const end = new Promise(o => r.onstop = o); const state = m.getAudioTracks()[0].readyState; " +
            "r.start(); await new Promise(o => setTimeout(o, 1500)); r.stop(); await end; m.getTracks().forEach(t => t.stop()); return { bytes: new Blob(parts).size, tipo: r.mimeType, estado: state }")
        note(e, "microfone: $got"); assertEquals("live", got.getString("estado")); assertTrue("gravou: $got", got.getInt("bytes") > 200); s.close()
        val no = quil.install("SemMicrofone${e.id}", listOf("microphone"), granted = emptyList()); quil.set(no, com.santiovox.quilproduction.permissions.QuilPermission.MICROPHONE, com.santiovox.quilproduction.permissions.PermState.DENY); use(no, e); val n = quil.open(no)
        assertEquals("NotAllowedError", n.js("return await navigator.mediaDevices.getUserMedia({audio: true}).then(() => 'abriu', e => e.name)")); n.close()
    }

    /** Um app atrás de outro continua: som, servidor, ferramentas emprestadas, contagem. Tem de valer igual nos dois motores. */
    @Test fun anAppBehindAnotherKeepsWorkingInBoth() = both { e ->
        val a = quil.install("Atras ${e.id}"); use(a, e); val s = quil.open(a); val b = quil.install("Frente ${e.id}"); use(b, e)
        s.js("window.T = 0; window.G = 0; setInterval(() => { T++; Quil.fs.writeText('conta.txt', String(T)).then(() => Quil.fs.readText('conta.txt')).then(() => G++); }, 1000); return 1")
        quil.waitFor(10_000, "a contagem começar") { s.raw("G").toInt() >= 2 }
        val f = quil.open(b); SystemClock.sleep(3_000); val before = s.raw("JSON.stringify([T, G])"); SystemClock.sleep(12_000); val after = s.raw("JSON.stringify([T, G, document.visibilityState])"); note(e, "atrás: $before -> $after"); f.close()
        fun n(v: String, i: Int) = v.replace("\"", "").replace("\\", "").trim('[', ']').split(',')[i].toInt()
        assertTrue("relógio parado: $before -> $after", n(after, 0) - n(before, 0) >= 8); assertTrue("ponte parada: $before -> $after", n(after, 1) - n(before, 1) >= 8); s.close()
    }

    @Test fun theInternetPassesOnlyWithPermissionAndNobodyElseUsesTheDoor() {
        val a = quil.install("Com rede", listOf("network.internet")); use(a, WebEngine.GECKO); val s = quil.open(a)
        assertEquals("opaque", s.js("return (await fetch('https://example.com/', { mode: 'no-cors', cache: 'no-store' })).type"))
        fun ask(text: String): String = Socket("127.0.0.1", GeckoGate.port()).use { k -> k.soTimeout = 5_000; k.getOutputStream().write(text.toByteArray()); k.getInputStream().bufferedReader().readLine().orEmpty() }
        assertTrue(ask("GET http://${a.id}.localhost/ HTTP/1.1\r\nHost: ${a.id}.localhost\r\n\r\n").contains("403"))
        assertTrue(ask("GET http://${a.id}.localhost/ HTTP/1.1\r\nHost: ${a.id}.localhost\r\nCookie: __quilPorta=${"0".repeat(48)}\r\n\r\n").contains("403"))
        assertTrue(ask("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n").contains("407"))
        // http puro vai para o endereço seguro, onde a permissão é conferida; nada sai daqui
        assertTrue(ask("GET http://example.com/a?b HTTP/1.1\r\nHost: example.com\r\n\r\n").contains("307")); assertTrue(ask("GET http://example.com:8080/ HTTP/1.1\r\nHost: example.com\r\n\r\n").contains("403"))
        fun socks(user: String, pass: String): String = Socket("127.0.0.1", GeckoGate.port()).use { k -> k.soTimeout = 20_000; val o = k.getOutputStream(); val i = k.getInputStream()
            o.write(byteArrayOf(5, 1, 2)); val way = i.read() to i.read(); o.write(byteArrayOf(1, user.length.toByte()) + user.toByteArray() + byteArrayOf(pass.length.toByte()) + pass.toByteArray()); i.read(); if (i.read() != 0) return@use "senha recusada $way"
            o.write(byteArrayOf(5, 1, 0, 3, 11) + "example.com".toByteArray() + byteArrayOf(1, 0xBB.toByte())); i.read(); "resposta ${i.read()}" }
        assertEquals("resposta 0", socks(a.id, GeckoGate.key)); assertEquals("resposta 2", socks("aaaaaaaaaaaaaaaa", GeckoGate.key)); assertEquals("senha recusada (5, 2)", socks(a.id, "0".repeat(48)))
        assertTrue("a assinatura de um app que não está aberto não passa", ask("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\nProxy-Authorization: Basic ${java.util.Base64.getEncoder().encodeToString("aaaaaaaaaaaaaaaa:${GeckoGate.key}".toByteArray())}\r\n\r\n").contains("403")); s.close()
    }

    private val fetchOut = "await fetch('https://example.com/?' + Math.random(), { mode: 'no-cors', cache: 'no-store' }).then(r => r.type, x => x.name)"

    /**
     * A internet é de cada app. O portão do GeckoView via só "alguém do Gecko": com um app permitido aberto, outro em Perguntar saía sem que a pessoa fosse
     * perguntada (achado em 24/12/2026). Vale também para o service worker registrado antes de a permissão cair.
     */
    @Test fun aNeighborsInternetOpensNothingForTheOthers() {
        val near = quil.install("Vizinho", listOf("network.internet")); use(near, WebEngine.GECKO); val n = quil.open(near); assertEquals("opaque", n.js("return $fetchOut"))
        val net = com.santiovox.quilproduction.permissions.QuilPermission.NETWORK_INTERNET
        val ask = quil.install("Pergunta", listOf("network.internet"), granted = emptyList()); quil.set(ask, net, com.santiovox.quilproduction.permissions.PermState.ASK); use(ask, WebEngine.GECKO); val s = quil.open(ask)
        s.start("rede", "return $fetchOut"); quil.waitFor(15_000, "a pergunta, em nome de quem pediu") { s.activity.pendingPrompt?.perm == net }; assertEquals(null, n.activity.pendingPrompt); SystemClock.sleep(1_500); assertEquals("espera a resposta", "true", s.raw("window['rede'] === null"))
        quil.instrumentation.runOnMainSync { s.activity.pendingPrompt!!.answer.complete(com.santiovox.quilproduction.permissions.PromptResult.DENY_ONCE) }
        assertEquals("TypeError", s.result("rede").toString()); assertEquals("uma recusa basta", null, s.activity.pendingPrompt); s.close()
        val gone = quil.install("Perde", listOf("network.internet", "storage.files")); use(gone, WebEngine.GECKO); val g = quil.open(gone)
        val worker = "const u = new URL(await Quil.fs.url('sw.js'), location.href).href, r = await navigator.serviceWorker.getRegistration(u) || await navigator.serviceWorker.register(u); " +
            "while (!r.active) await new Promise(ok => setTimeout(ok, 100)); const c = new MessageChannel(), got = new Promise(ok => { c.port1.onmessage = e => ok(e.data); setTimeout(ok, 20000, 'sem resposta'); }); r.active.postMessage('vai', [c.port2]); return await got;"
        g.js("await Quil.fs.writeFile('sw.js', \"onmessage = e => { const p = e.ports[0]; fetch('https://example.com/?' + Math.random(), { mode: 'no-cors', cache: 'no-store' }).then(r => p.postMessage(r.type), x => p.postMessage(x.name)); };\"); return 1")
        assertEquals("com a permissão, o service worker sai", "opaque", g.js(worker))
        quil.set(gone, net, com.santiovox.quilproduction.permissions.PermState.DENY); SystemClock.sleep(3_000)
        val after = g.js(worker).toString(); assertFalse("depois de revogada: $after", after == "opaque" || after == "sem resposta"); assertEquals("TypeError", g.js("return $fetchOut")); g.close()
        assertEquals("o vizinho continua com a dele", "opaque", n.js("return $fetchOut")); n.close()
    }

    /** Uma página com a internet negada não empresta a janela de outra da mesma origem que não tenha a regra dela (a de erro não tinha, nos dois motores). */
    @Test fun aFrameOnAnErrorPageIsNotAWayOut() {
        val hits = java.util.concurrent.atomic.AtomicInteger(); val server = java.net.ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { runCatching { while (true) server.accept().use { hits.incrementAndGet() } } }.start()
        val net = com.santiovox.quilproduction.permissions.QuilPermission.NETWORK_INTERNET
        val out = "const go = W => new Promise(ok => { try { const s = new W('ws://127.0.0.1:${server.localPort}/'); s.onopen = s.onerror = s.onclose = () => ok('tentou'); } catch (x) { ok(x.name); } setTimeout(ok, 8000, 'sem resposta'); });"
        try {
            both { e ->
                val free = quil.install("Livre ${e.id}", listOf("network.internet")); use(free, e); val f = quil.open(free); hits.set(0); f.js("$out await go(WebSocket); return 1")
                assertTrue("[${e.id}] a sonda não alcança o servidor nem com permissão", hits.get() > 0) // sem isto, o zero de baixo não provaria nada
                val a = quil.install("Preso ${e.id}", listOf("network.internet"), granted = emptyList()); quil.set(a, net, com.santiovox.quilproduction.permissions.PermState.DENY); use(a, e); val s = quil.open(a); hits.set(0)
                val o = s.obj("""$out const r = { propria: await go(WebSocket) };
                    for (const src of ['/nao-existe.xyz', '/_quil/gecko.js', '/_quil/nada', 'about:blank']) {
                      const q = document.createElement('iframe'); const up = new Promise(ok => { q.onload = ok; setTimeout(ok, 5000); }); q.src = src; document.body.append(q); await up;
                      let W; try { W = q.contentWindow.WebSocket; } catch (_) { r[src] = 'fechado'; continue; } r[src] = await go(W); }
                    return r;""")
                note(e, "saídas tentadas: $o; conexões: ${hits.get()}"); assertEquals("[${e.id}] $o", 0, hits.get())
                val local = "return await fetch('http://127.0.0.1:${server.localPort}/', { mode: 'no-cors' }).then(r => r.type, x => x.name)"; hits.set(0); s.js(local); assertEquals("[${e.id}] http ao aparelho, negado", 0, hits.get()); f.js(local); assertTrue("[${e.id}] http ao aparelho, com permissão", hits.get() > 0); s.close(); f.close()
            }
        } finally { server.close() }
    }

    /** Internet negada: por cada caminho que uma página tem para fora, nenhuma conexão. O mesmo roteiro com a permissão prova que a sonda enxerga. */
    @Test fun withTheInternetDeniedNoPathOfAPageLeadsOut() {
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>(); val hits = java.util.concurrent.atomic.AtomicInteger(); val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { runCatching { while (true) { val k = server.accept(); hits.incrementAndGet(); Thread { runCatching { k.use { it.soTimeout = 3_000; seen += (it.getInputStream().bufferedReader().readLine() ?: "sem pedido").split(' ').getOrElse(1) { "?" }; it.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray()) } } }.start() } } }.start()
        val net = com.santiovox.quilproduction.permissions.QuilPermission.NETWORK_INTERNET
        val out = """const to = n => 'http://127.0.0.1:${server.localPort}/' + n, el = (tag, at, up = document.body) => { const e = document.createElement(tag); for (const k in at) e.setAttribute(k, at[k]); up.append(e); return e; }, wait = ms => new Promise(ok => setTimeout(ok, ms)), tries = {
              preconnect: () => el('link', { rel: 'preconnect', href: to('') }, document.head), prefetch: () => el('link', { rel: 'prefetch', href: to('prefetch') }, document.head), preload: () => el('link', { rel: 'preload', as: 'image', href: to('preload') }, document.head),
              modulo: () => import(to('modulo.js')).catch(() => 0), estilo: () => el('link', { rel: 'stylesheet', href: to('estilo.css') }, document.head), fundo: () => { el('div', { style: 'width:9px;height:9px;background:url(' + to('fundo') + ')' }); }, fonte: () => new FontFace('x', 'url(' + to('fonte') + ')').load().catch(() => 0),
              imagem: () => { new Image().src = to('imagem'); }, video: () => el('video', { src: to('video'), preload: 'auto' }), objeto: () => el('object', { data: to('objeto') }), quadro: () => el('iframe', { src: to('quadro') }),
              ping: () => { const a = el('a', { href: '#x', ping: to('ping') }); a.click(); }, beacon: () => navigator.sendBeacon(to('beacon'), 'x'), eventos: () => { const s = new EventSource(to('eventos')); setTimeout(() => s.close(), 900); },
              formulario: () => { el('iframe', { name: 'alvo' }); const f = el('form', { action: to('formulario'), method: 'post', target: 'alvo' }); f.submit(); }, solto: () => fetch(to('solto'), { mode: 'no-cors', keepalive: true }).catch(() => 0),
              trabalho: () => { new Worker(URL.createObjectURL(new Blob(["fetch('" + to('trabalho') + "', { mode: 'no-cors' }).catch(() => 0); try { new WebSocket('" + to('ws').replace('http', 'ws') + "'); } catch (_) {}"]))); },
              vazio: () => { const q = el('iframe', { srcdoc: '<img src="' + to('srcdoc') + '">' }); const e = el('iframe', {}); e.contentWindow.fetch(to('vazio'), { mode: 'no-cors' }).catch(() => 0); },
              dados: () => el('iframe', { src: 'data:text/html,<script>fetch("' + to('dados') + '",{mode:"no-cors"})</scr' + 'ipt>' }), svg: () => el('iframe', { src: URL.createObjectURL(new Blob(['<svg xmlns="http://www.w3.org/2000/svg"><image href="' + to('svg') + '"/></svg>'], { type: 'image/svg+xml' })) }) };
            for (const k in tries) { try { await Promise.race([tries[k](), wait(1500)]); } catch (_) { } } await wait(3000); return Object.keys(tries).length;"""
        val udp = java.net.DatagramSocket(0, java.net.InetAddress.getByName("0.0.0.0")); val packets = java.util.concurrent.atomic.AtomicInteger()
        Thread { runCatching { val p = java.net.DatagramPacket(ByteArray(2048), 2048); while (true) { udp.receive(p); packets.incrementAndGet() } } }.start()
        val call = "const pc = new RTCPeerConnection({ iceServers: [{ urls: 'stun:127.0.0.1:${udp.localPort}' }, { urls: 'turn:127.0.0.1:${server.localPort}?transport=tcp', username: 'a', credential: 'b' }] }); pc.createDataChannel('x'); await pc.setLocalDescription(await pc.createOffer()); await new Promise(ok => setTimeout(ok, 4000)); pc.close(); return 1"
        try {
            both { e ->
                val free = quil.install("Solto ${e.id}", listOf("network.internet")); use(free, e); val f = quil.open(free); hits.set(0); seen.clear(); val n = f.js(out, 90_000) as Int
                val reach = seen.toSortedSet(); note(e, "com a permissão saem $reach de $n caminhos (${hits.get()} conexões)"); assertTrue("[${e.id}] a sonda quase não enxerga: $reach", reach.size >= 10); f.close(); SystemClock.sleep(1_500)
                val a = quil.install("Trancado ${e.id}", listOf("network.internet"), granted = emptyList()); quil.set(a, net, com.santiovox.quilproduction.permissions.PermState.DENY); use(a, e); val s = quil.open(a); hits.set(0); seen.clear(); s.js(out, 90_000)
                // no WebView, `preconnect` abre uma conexão vazia que nada no Android deixa desligar (limite L13): nem um pedido sai por ela. O modo estrito fecha
                note(e, "negada: ${hits.get()} conexões $seen"); assertEquals("[${e.id}] pedido com a internet negada", emptySet<String>(), seen - "sem"); assertTrue("[${e.id}] ${hits.get()} conexões", hits.get() <= if (e == WebEngine.GECKO) 0 else 1)
                hits.set(0); packets.set(0); s.js(call); note(e, "WebRTC negado: ${packets.get()} pacotes, ${hits.get()} conexões"); if (e == WebEngine.GECKO) assertEquals("WebRTC no GeckoView", 0, packets.get() + hits.get()); s.close()
            }
        } finally { server.close(); udp.close() }
    }

    /** O automático não troca de motor sozinho: um app que abriu no Gecko (WebView antigo) continua lá, com os dados, quando a loja atualiza o WebView. */
    @Test fun theAutomaticChoiceStaysWhereTheDataIs() {
        val f = java.io.File(c.filesDir, "motores-web.json"); fun mark(id: String) = runCatching { org.json.JSONObject(f.readText()).optString(id) }.getOrDefault("")
        val first = WebEngines.usual(c, "aaaaaaaaaaaaaaaa"); val a = quil.install("Fica"); quil.open(a).close()
        assertEquals("o primeiro uso é lembrado", "auto:${first.id}", mark(a.id)); assertEquals("continua automático", null, WebEngines.chosen(c, a.id))
        val b = quil.install("Nasceu no Gecko"); f.writeText((runCatching { org.json.JSONObject(f.readText()) }.getOrDefault(org.json.JSONObject())).put(b.id, "auto:gecko").toString())
        val s = quil.open(b); assertEquals(WebEngine.GECKO, s.page.engine); s.js("localStorage.setItem('ponto', '42'); return 1"); SystemClock.sleep(1_500); s.close()
        val again = quil.open(b); assertEquals(WebEngine.GECKO, again.page.engine); assertEquals("42", again.js("return localStorage.getItem('ponto')")); again.close()
        // a pessoa pede o automático de novo: aí os dados vão junto
        runBlocking { WebEngines.choose(c, b.id, null) }; val last = quil.open(b); assertEquals(first, last.page.engine); assertEquals("42", last.js("return localStorage.getItem('ponto')")); last.close()
    }

    /**
     * A página nova já abriu o banco quando o motor ainda não avisou que ela começou (aparelho lento, tela ocupada): o aviso atrasado fechava o
     * banco dela. E o que a página anterior abriu precisa fechar: 24 recargas passariam do limite de 16 bancos abertos.
     */
    @Test fun whatANewPageOpensAtOnceStaysOpenInBoth() = both { e ->
        val head = """<script type="application/quil+json">{"name":"Abre logo","version":"1.0.0"}</script>"""
        val a = quil.installHtml("""<!doctype html><html lang="pt-BR"><head><meta charset="utf-8">$head<title>Abre logo</title><script>window.N = Math.random(); Quil.sql.open('b').then(d => { window.D = d; window.R = 'abriu' }, x => { window.R = 'abrir: ' + x.code + ' ' + x.message });</script></head><body>ok</body></html>""", emptySet())
        use(a, e); val s = quil.open(a); val main = android.os.Handler(android.os.Looper.getMainLooper()); val bad = ArrayList<String>()
        repeat(24) { i ->
            val before = s.raw("window.N"); s.raw("setTimeout(() => location.reload(), 0)")
            repeat(14) { main.postDelayed({ SystemClock.sleep(45) }, it * 50L) } // a thread principal quase sempre ocupada
            SystemClock.sleep(900) // uma pergunta feita no meio da troca de página fica sem resposta
            quil.waitFor(20_000, "recarga $i") { val n = s.raw("window.N"); n != before && n != "null" && s.raw("window.R || ''") != "\"\"" }
            SystemClock.sleep(250); val r = s.js("try { await window.D.query('select 1 as x'); return 'ok' } catch (x) { return window.R + ' / ' + (x.code || x) + ' ' + x.message }").toString()
            if (r != "ok") bad += "$i: $r"
        }
        note(e, "bancos perdidos em 24 recargas: ${bad.size} ${bad.take(3)}"); assertTrue("[${e.id}] ${bad.size} de 24: ${bad.take(4)}", bad.isEmpty()); s.close()
    }

    @Test fun aPageWithoutViewportUsesTheDeviceWidthInBoth() = both { e ->
        val bare = quil.installHtml("<!doctype html><title>x</title><main>oi</main>", emptySet()); use(bare, e); val s = quil.open(bare)
        val wide = quil.context.resources.displayMetrics.let { it.widthPixels / it.density }; val got = s.raw("innerWidth").toFloat(); note(e, "largura $got de $wide"); assertTrue("$got de $wide", got in wide * 0.8f..wide * 1.05f); s.close()
        val own = quil.installHtml("<!doctype html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1, viewport-fit=cover\"><title>x</title></head><main>oi</main>", emptySet()); use(own, e); val z = quil.open(own)
        assertEquals("só o da página", "1", z.raw("document.querySelectorAll('meta[name=viewport]').length")); assertTrue(z.raw("document.querySelector('meta[name=viewport]').content").contains("viewport-fit")); z.close()
    }

    @Test fun afterTwoCrashesTheAppGoesBackToTheWebViewWithItsData() {
        org.junit.Assume.assumeTrue("o WebView deste aparelho é antigo demais: não há para onde voltar", com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null)
        val a = quil.install("Queda"); use(a, WebEngine.GECKO)
        repeat(2) { n ->
            val s = quil.open(a); if (n == 0) s.js("localStorage.setItem('ponto', '42'); return 1") else assertEquals("42", s.js("return localStorage.getItem('ponto')"))
            SystemClock.sleep(1_500); quil.instrumentation.runOnMainSync { val g = s.page as GeckoPage; g.session.navigationDelegate = null; g.session.loadUri("about:crashcontent") }
            if (n == 1) quil.waitFor(60_000, "a volta ao WebView") { WebEngines.of(c, a.id) == WebEngine.WEBVIEW } else SystemClock.sleep(4_000)
            s.close()
        }
        val s = quil.open(a); assertEquals(WebEngine.WEBVIEW, s.page.engine); assertEquals("42", s.js("return localStorage.getItem('ponto')")); s.close()
    }
}
