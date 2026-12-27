package com.santiovox.quilproduction

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import android.opengl.Matrix
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.permissions.PermState
import com.santiovox.quilproduction.permissions.QuilPermission
import com.santiovox.quilproduction.runtime.ArModule
import com.santiovox.quilproduction.runtime.ArSource
import com.santiovox.quilproduction.runtime.matrixJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Realidade aumentada (M-19). O emulador não tem ARCore: a camada nativa é provada com uma fonte de teste que desenha verde e tem um chão a 1,2 m;
 * o modo câmera + sensores e o modo 3D rodam de verdade. ARCore num aparelho real continua sem prova.
 */
@RunWith(AndroidJUnit4::class)
class ArSessionTest {
    private val quil = QuilHarness()
    private val automation = quil.instrumentation.uiAutomation

    /** Câmera parada na origem olhando para -Z, chão em y = -1,2, fundo verde. */
    private class Fake : ArSource {
        override val name = "arcore"
        val closed = AtomicBoolean()
        @Volatile var resumed = 0
        @Volatile var paused = 0
        private val anchors = HashMap<String, FloatArray>()
        private var w = 1; private var h = 1; private var n = 0; private var last = 0L
        private val proj = FloatArray(16); private val view = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
        override fun created() = Unit
        override fun geometry(rotation: Int, width: Int, height: Int) { w = width; h = height; Matrix.perspectiveM(proj, 0, 60f, width / height.toFloat(), 0.05f, 100f) }
        override fun frame(): JSONObject? {
            GLES20.glClearColor(0f, 0.8f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            val now = System.currentTimeMillis(); if (now - last < 33) return null; last = now
            val floor = FloatArray(16).also { Matrix.setIdentityM(it, 0); it[13] = -1.2f; it[14] = -2f }
            return JSONObject().put("t", now).put("k", true).put("v", matrixJson(view)).put("p", matrixJson(proj)).put("l", JSONArray(listOf(1, 1, 1, 0.5)))
                .put("s", JSONArray().put(JSONObject().put("id", "f1").put("kind", "floor").put("matrix", matrixJson(floor)).put("width", 4).put("depth", 4).put("polygon", JSONArray())))
                .put("a", JSONObject().apply { anchors.forEach { (k, v) -> put(k, matrixJson(v)) } })
        }
        override fun hit(x: Float, y: Float, anchor: Boolean): JSONArray {
            val dy = (1 - 2 * y / h) / proj[5]; val dx = (2 * x / w - 1) / proj[0]
            if (dy >= -0.01f) return JSONArray()
            val t = -1.2f / dy
            val m = FloatArray(16).also { Matrix.setIdentityM(it, 0); it[12] = dx * t; it[13] = -1.2f; it[14] = -t }
            val j = JSONObject().put("kind", "floor").put("distance", t.toDouble()).put("matrix", matrixJson(m))
            if (anchor) { val id = "a${++n}"; anchors[id] = m; j.put("anchor", id) }
            return JSONArray().put(j)
        }
        override fun dropAnchor(id: String) { anchors.remove(id) }
        override fun resume() { resumed++ }
        override fun pause() { paused++ }
        override fun close() { closed.set(true) }
    }

    @Before fun grant() = automation.grantRuntimePermission(quil.context.packageName, Manifest.permission.CAMERA)
    @After fun clean() { ArModule.testSource = null; quil.cleanUp() }

    private fun shot(name: String): Bitmap {
        val b = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        File(quil.context.getExternalFilesDir(null), "ra-$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
        return b
    }

    private fun green(c: Int) = Color.green(c) > 150 && Color.red(c) < 90 && Color.blue(c) < 90

    /** Sem o que o teste precisa, ele fica pulado, com o motivo; não conta como aprovado. */
    private fun needWebGl2(s: QuilHarness.Session) = org.junit.Assume.assumeTrue("este aparelho não tem WebGL 2 (a biblioteca 3D exige)", s.raw("!!document.createElement('canvas').getContext('webgl2')") == "true")
    private fun needLayer(s: QuilHarness.Session) {
        if (s.page.engine == com.santiovox.quilproduction.runtime.WebEngine.WEBVIEW) return
        assertEquals("unsupported", s.js("try { await Quil.ar.session({mode: 'arcore'}); return 'abriu'; } catch (e) { return e.code; }"))
        org.junit.Assume.assumeTrue("câmera atrás da página só no WebView; este aparelho abre no GeckoView", false)
    }

    @Test
    fun theCameraLayerRunsBehindThePageAndFeedsTheSession() {
        val fake = Fake(); ArModule.testSource = { fake }
        val app = quil.install("RA nativa", listOf("camera"))
        val s = quil.open(app); needLayer(s)
        s.js("""window.ar = await Quil.ar.session({mode: 'arcore'}); window.n = 0; ar.on('frame', () => n++); ar.on('end', () => window.over = true); return ar.mode""")
        quil.waitFor(10_000, "quadros") { s.raw("window.n > 5") == "true" }
        val r = JSONObject(s.js("""
            const h = await ar.hit(0.5, 0.9), up = await ar.hit(0.5, 0.1), a = await ar.anchor(0.5, 0.8), w = ar.watch(0.5, 0.75);
            await new Promise(r => setTimeout(r, 500));
            const p = await ar.photo(null);
            const seen = w.last(); w.stop(); const hadAnchor = !!ar.anchors[a.id]; await a.remove();
            return JSON.stringify({kind: h[0].kind, y: h[0].position[1], up: up.length, floor: ar.floorY, light: ar.light.intensity, watch: seen && seen.position[1], hadAnchor, left: Object.keys(ar.anchors).length, photo: p.type + ':' + (p.size > 500), surf: ar.surfaces.length});
        """).toString())
        assertEquals("floor", r.getString("kind")); assertEquals(-1.2, r.getDouble("y"), 0.01); assertEquals(0, r.getInt("up"))
        assertEquals(-1.2, r.getDouble("floor"), 0.01); assertEquals(0.5, r.getDouble("light"), 0.01); assertEquals(-1.2, r.getDouble("watch"), 0.01)
        assertTrue(r.getBoolean("hadAnchor")); assertEquals(0, r.getInt("left")); assertEquals("image/jpeg:true", r.getString("photo")); assertEquals(1, r.getInt("surf"))
        val b = shot("camada-nativa")
        assertTrue("a câmera não aparece atrás da página", green(b.getPixel(b.width / 2, b.height * 2 / 3)))
        // retirar a permissão fecha a câmera na hora
        quil.set(app, QuilPermission.CAMERA, PermState.DENY)
        quil.waitFor(8_000, "câmera fechada ao revogar") { fake.closed.get() } // a página recarrega ao perder a câmera: nada dela para olhar
        android.os.SystemClock.sleep(500)
        val after = automation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        assertFalse("a camada ficou na tela", green(after.getPixel(after.width / 2, after.height * 2 / 3)))
    }

    @Test
    fun leavingTheAppPausesAndClosesTheCamera() {
        val fake = Fake(); ArModule.testSource = { fake }
        val s = quil.open(quil.install("RA sai", listOf("camera"))); needLayer(s)
        s.js("window.ar = await Quil.ar.session({mode: 'arcore'}); return 1")
        quil.waitFor(5_000, "câmera ligada") { fake.resumed == 1 }
        s.close()
        quil.waitFor(8_000, "câmera fechada ao sair") { fake.closed.get() && fake.paused == 1 }
    }

    @Test
    fun oneLineShowsAModelWithTheCameraAndSensors() {
        val s = quil.open(quil.install("RA sensores", listOf("camera"), runtimes = listOf("three"))); needWebGl2(s)
        s.raw("""window.err = null; window.done = null; window.ready = null;
            Quil.ar.show({shape: 'cube', color: '#ff5533', size: 0.5, title: 'Caixa', mode: 'sensors', onready: v => window.ready = v}).then(r => window.done = r, e => window.err = e.code + ' ' + e.message)""")
        quil.waitFor(40_000, "cena pronta") { check(s.raw("window.err") == "null") { s.raw("window.err") }; s.raw("!!window.ready && !!ready.session.view") == "true" }
        val r = JSONObject(s.js("""
            const s = ready.session, it = ready.items[0]; await new Promise(r => setTimeout(r, 1500));
            const before = it.placed;
            it.place([0, s.floorY, -1.5]);
            const v = document.querySelector('.quil-ar video'); await new Promise(r => setTimeout(r, 800));
            const foto = await ready.photo();
            return JSON.stringify({mode: s.mode, before, motion: s.motion, video: v.videoWidth > 0, buttons: [...document.querySelectorAll('.quil-ar button')].map(b => b.getAttribute('aria-label')), hidden: getComputedStyle(document.querySelector('h1')).visibility, foto: foto.size > 1000, calls: ready.renderer.info.render.triangles});
        """).toString())
        assertEquals("sensors", r.getString("mode")); assertFalse(r.getBoolean("before")); assertTrue("sem vídeo da câmera", r.getBoolean("video"))
        assertEquals("""["Fechar","Tirar foto"]""", r.getJSONArray("buttons").toString()); assertEquals("hidden", r.getString("hidden"))
        assertTrue(r.getBoolean("foto")); assertTrue("nada desenhado", r.getInt("calls") > 0)
        shot("camera-e-sensores")
        s.raw("document.querySelector('.quil-ar button').click()")
        quil.waitFor(5_000, "fechar") { s.raw("window.done && done.mode + done.placed + !document.querySelector('.quil-ar') + document.documentElement.className") == "\"sensorstruetrue\"" }
    }

    @Test
    fun a3dModelOpensWithoutCameraPermission() {
        val s = quil.open(quil.install("RA 3D", listOf("camera"), granted = emptyList(), runtimes = listOf("three"))); needWebGl2(s)
        val r = JSONObject(s.js("""
            const T = await import(location.origin + '/_quil/runtime/three/three.module.js'), {GLTFExporter} = await import(location.origin + '/_quil/runtime/three/jsm/exporters/GLTFExporter.js');
            const g = new T.Group(); g.add(new T.Mesh(new T.TorusKnotGeometry(3, 1, 80, 12), new T.MeshStandardMaterial({color: 0x44aaff})));
            const bin = await new GLTFExporter().parseAsync(g, {binary: true}), url = URL.createObjectURL(new Blob([bin]));
            window.v = await Quil.ar.scene({mode: '3d', over: true});
            const it = await v.add({model: url, format: 'glb', size: 0.8, spin: true}); await new Promise(r => setTimeout(r, 900));
            const turned = it.object.rotation.y !== 0; it.spin = 0; it.object.rotation.y = 0; it.object.updateMatrixWorld(true);
            const b = new T.Box3().setFromObject(it.model), z = b.getSize(new T.Vector3());
            const bad = await v.add({model: 'x.zzz'}).then(() => 'abriu', e => e.code);
            return JSON.stringify({mode: v.mode, placed: it.placed, big: Math.max(z.x, z.y, z.z), base: b.min.y - v.session.floorY, turned, bad, tri: v.renderer.info.render.triangles});
        """).toString())
        assertEquals("3d", r.getString("mode")); assertTrue(r.getBoolean("placed")); assertEquals(0.8, r.getDouble("big"), 0.02); assertEquals(0.0, r.getDouble("base"), 0.02)
        assertTrue(r.getBoolean("turned")); assertEquals("unsupported", r.getString("bad")); assertTrue(r.getInt("tri") > 1000)
        val b = shot("3d")
        val blue = (0 until 400).count { val c = b.getPixel(b.width * (it % 20) / 20 + 5, b.height * (it / 20) / 20 + 5); Color.blue(c) > Color.red(c) + 60 }
        assertTrue("o modelo não aparece ($blue)", blue > 8)
    }

    @Test
    fun standardWebXrCodeRunsUnchanged() {
        val fake = Fake(); ArModule.testSource = { fake }
        val s = quil.open(quil.install("RA WebXR", listOf("camera"), runtimes = listOf("three"))); needWebGl2(s); needLayer(s)
        val r = JSONObject(s.js("""
            const T = await import(location.origin + '/_quil/runtime/three/three.module.js');
            const ok = await navigator.xr.isSessionSupported('immersive-ar'), vr = await navigator.xr.isSessionSupported('immersive-vr');
            const canvas = document.createElement('canvas'); document.body.appendChild(canvas);
            const renderer = new T.WebGLRenderer({canvas, alpha: true, antialias: true}), scene = new T.Scene(), camera = new T.PerspectiveCamera();
            renderer.xr.enabled = true;
            const box = new T.Mesh(new T.BoxGeometry(0.5, 0.5, 0.5), new T.MeshBasicMaterial({color: 0xff0000})); box.position.set(0, 0, -2); scene.add(box);
            const session = await navigator.xr.requestSession('immersive-ar', {requiredFeatures: ['hit-test'], optionalFeatures: ['dom-overlay']});
            renderer.xr.setReferenceSpaceType('local'); await renderer.xr.setSession(session);
            const viewer = await session.requestReferenceSpace('viewer'), src = await session.requestHitTestSource({space: viewer});
            let frames = 0, hits = 0, eye = null, selected = 0;
            session.addEventListener('select', e => { selected += e.frame ? 1 : 0; });
            renderer.setAnimationLoop((t, f) => { if (!f) return; frames++; hits += f.getHitTestResults(src).length; const p = f.getViewerPose(renderer.xr.getReferenceSpace()); eye = p && p.transform.position.z; renderer.render(scene, camera); });
            for (let i = 0; i < 200 && !(frames > 5 && hits); i++) await new Promise(r => setTimeout(r, 100)); // até 20 s: emulador lento
            window.xs = session; window.ended = 0; session.addEventListener('end', () => window.ended++);
            const st = document.querySelector('.quil-ar'); for (const t of ['pointerdown', 'pointerup']) st.dispatchEvent(new PointerEvent(t, {pointerId: 1, clientX: 100, clientY: 100, bubbles: true}));
            return JSON.stringify({ok, vr, frames, hits, eye, selected, presenting: renderer.xr.isPresenting});
        """).toString())
        assertTrue(r.getBoolean("ok")); assertFalse(r.getBoolean("vr")); assertTrue("quadros: $r", r.getInt("frames") > 5); assertEquals(1, r.getInt("selected")); assertTrue(r.getBoolean("presenting"))
        val b = shot("webxr")
        assertTrue("o cubo não aparece", Color.red(b.getPixel(b.width / 2, b.height / 2)) > 200 && Color.green(b.getPixel(b.width / 2, b.height / 2)) < 60)
        assertTrue("a câmera não aparece atrás", green(b.getPixel(b.width / 2, b.height * 9 / 10)))
        s.js("await xs.end(); return 1")
        quil.waitFor(5_000, "fim da sessão") { fake.closed.get() && s.raw("window.ended") == "1" }
    }

    @Test
    fun missingDeclarationsExplainWhatToDo() {
        val s = quil.open(quil.install("RA sem declarar"))
        assertEquals("runtime_not_declared", s.js("return await Quil.ar.show('a.glb').then(() => 'ok', e => e.code)").toString())
        assertEquals("false", s.js("return String(await navigator.xr.isSessionSupported('immersive-ar'))").toString())
        assertEquals("bad_args", s.js("return await Quil.ar.session({mode: 'x'}).then(() => 'ok', e => e.code)").toString())
    }
}
