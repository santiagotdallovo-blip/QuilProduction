package com.santiovox.quilproduction

import android.Manifest
import android.app.Activity
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.PlaybackState
import android.net.Uri
import android.view.InputDevice
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.runtime.MediaSessions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Código comum da Web, sem nenhuma chamada `Quil.*`, usando as APIs que o WebView não tem. */
@RunWith(AndroidJUnit4::class)
class WebStandardTest {
    private val quil = QuilHarness()
    private val nm = quil.context.getSystemService(NotificationManager::class.java)
    private val monitors = ArrayList<Instrumentation.ActivityMonitor>()

    @Before fun grant() { if (android.os.Build.VERSION.SDK_INT >= 33) quil.instrumentation.uiAutomation.grantRuntimePermission(quil.context.packageName, Manifest.permission.POST_NOTIFICATIONS) }
    @After fun clean() { monitors.forEach { quil.instrumentation.removeMonitor(it) }; quil.cleanUp() }

    /** Responde no lugar das telas do Android (compartilhar, abrir, salvar). */
    private fun intercept(answer: (Intent) -> Instrumentation.ActivityResult?): List<Intent> {
        val seen = CopyOnWriteArrayList<Intent>()
        val m = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? = answer(intent)?.also { seen += intent }.also { android.util.Log.i("QuilTeste", "seletor pediu $intent -> ${it != null}") }
        }
        quil.instrumentation.addMonitor(m); monitors += m
        return seen
    }

    /** Jogo que chama navigator.vibrate sem conferir parava no GeckoView, que não tem a função. */
    @Test
    fun vibrationAndBatteryExistInBothEngines() {
        for (e in com.santiovox.quilproduction.runtime.WebEngine.entries.filter { if (it == com.santiovox.quilproduction.runtime.WebEngine.WEBVIEW) com.santiovox.quilproduction.runtime.WebViewFactory.unsupportedReason() == null else com.santiovox.quilproduction.gecko.GeckoEngine.unavailable(quil.context) == null }) {
            val a = quil.install("Vibra ${e.id}"); kotlinx.coroutines.runBlocking { com.santiovox.quilproduction.runtime.WebEngines.choose(quil.context, a.id, e) }; val s = quil.open(a)
            val r = s.obj("const b = await navigator.getBattery(); return { v: typeof navigator.vibrate([30, 20, 30]), stop: typeof navigator.vibrate(0), level: b.level, charging: typeof b.charging, real: (await Quil.device.info()).battery.level };")
            assertEquals(r.toString(), "boolean", r.getString("v")); assertEquals("boolean", r.getString("stop")); assertEquals("boolean", r.getString("charging")); assertEquals(r.toString(), r.getDouble("real") / 100, r.getDouble("level"), 0.011); s.close()
        }
    }

    @Test
    fun shareFollowsTheStandard() {
        val seen = intercept { if (it.action == Intent.ACTION_CHOOSER) Instrumentation.ActivityResult(Activity.RESULT_OK, null) else null }
        val r = quil.open(quil.install("Padrao")).obj(
            """
            const own = k => Object.prototype.hasOwnProperty.call(navigator, k);
            const f = new File(['a,b\n1,2'], 'tabela.csv', {type: 'text/csv'}), bad = await navigator.share({}).then(() => 'ok', e => e.name);
            const can = [navigator.canShare({files: [f]}), navigator.canShare({}), navigator.canShare({url: '/x'})];
            await navigator.share({title: 'Título', text: 'oi', url: 'https://example.com/a'}); await navigator.share({files: [f]});
            return {has: {share: own('share'), media: own('mediaSession'), bt: own('bluetooth'), serial: own('serial'), wake: own('wakeLock'), pick: !/native code/.test(showOpenFilePicker)}, bad, can};
            """,
        )
        android.util.Log.i("QuilTeste", "padrão: $r")
        assertEquals("TypeError", r.getString("bad")); assertEquals("[true,false,true]", r.getJSONArray("can").toString())
        val shared = seen.filter { it.action == Intent.ACTION_CHOOSER }.map { @Suppress("DEPRECATION") it.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!! }
        assertEquals(2, shared.size); assertTrue(shared[0].getStringExtra(Intent.EXTRA_TEXT)!!.let { "Título" in it && "https://example.com/a" in it }); assertEquals("text/csv", shared[1].type)
    }

    /** Vale para o seletor do próprio WebView (novo) e para o do Quil (WebView antigo): o mesmo código, com um toque de verdade. */
    @Test
    fun filePickersOpenAndSaveInPlaceAfterARealTap() {
        val dir = File(quil.context.cacheDir, "share").apply { mkdirs() }
        val doc = File(dir, "nota-${System.nanoTime()}.txt").apply { writeText("um") }; val saved = File(dir, "salvo-${System.nanoTime()}.txt")
        fun uri(f: File) = androidx.core.content.FileProvider.getUriForFile(quil.context, "${quil.context.packageName}.fileprovider", f)
        fun plain(i: Intent): Intent = if (i.action == Intent.ACTION_CHOOSER) @Suppress("DEPRECATION") i.getParcelableExtra(Intent.EXTRA_INTENT)!! else i
        val seen = intercept {
            when (plain(it).action) {
                Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri(doc)))
                Intent.ACTION_CREATE_DOCUMENT -> Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(uri(saved.apply { createNewFile() })))
                else -> null
            }
        }
        val s = quil.open(quil.install("Arquivos", listOf("storage.files"), listOf("storage.files")))
        s.js("window.log = {}; for (const [n, fn] of Object.entries({Abrir: () => showOpenFilePicker({types: [{description: 'Texto', accept: {'text/plain': ['.txt']}}]}).then(h => h[0]), Salvar: () => showSaveFilePicker({suggestedName: 'salvo.txt', types: [{accept: {'text/plain': ['.txt']}}]}), Gravar: async () => { const w = await window.h.createWritable(); await w.write('novo '); await w.write(new Blob(['texto'])); await w.write({type: 'write', position: 0, data: 'N'}); await w.close(); const k = await window.h.createWritable({keepExistingData: true}); await k.seek(4); await k.truncate(4); await k.write('!'); await k.close(); const x = await window.h.createWritable(); await x.write('lixo'); await x.abort(); return window.h; }})) { const b = document.createElement('button'); b.textContent = n; b.style.cssText = 'display:block;font-size:30px;margin:20px;padding:20px'; b.onclick = () => fn().then(h => { window.h = h; log[n] = 'ok:' + h.name; }, e => { log[n] = e.name + ': ' + e.message; }); document.body.append(b); } return 1")
        fun press(name: String): String { tapButton(s, name); quil.waitFor(15_000, "$name: ${s.raw("JSON.stringify(log)")} ${seen.map { plain(it).action }}") { s.raw("!!log['$name']") == "true" }; return s.js("const r = log['$name']; delete log['$name']; return r") as String }
        try {
            assertEquals("ok:", press("Abrir").take(3)); assertEquals("um", s.js("return await (await h.getFile()).text()"))
            val wrote = press("Gravar"); android.util.Log.i("QuilTeste", "seletor: gravou=$wrote pediu=${seen.map { plain(it).action }}")
            assertEquals("ok:", wrote.take(3)); assertEquals("abortar não estraga o arquivo", "Novo!", doc.readText())
            assertEquals("ok:", press("Salvar").take(3)); assertEquals(Intent.ACTION_CREATE_DOCUMENT, plain(seen.last()).action)
            press("Gravar"); assertEquals("Novo!", saved.readText())
            monitors.forEach { quil.instrumentation.removeMonitor(it) }; monitors.clear()
            intercept { if (plain(it).action in setOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_GET_CONTENT)) Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null) else null }
            assertEquals("AbortError", press("Abrir").substringBefore(':'))
        } finally { doc.delete(); saved.delete() }
    }

    /** Pela tela verdadeira do Android: escolher a pasta, permitir, e depois ler, criar, gravar e apagar dentro dela. */
    @Test
    fun aChosenFolderCanBeReadAndChangedButNothingOutsideIt() {
        val name = "QuilPasta${System.nanoTime() % 1_000_000}"
        fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(quil.instrumentation.uiAutomation.executeShellCommand(c)).use { it.readBytes().decodeToString() }
        shell("mkdir -p /sdcard/Documents/$name/dentro"); shell("cp /system/etc/hosts /sdcard/Documents/$name/um.txt"); shell("cp /system/etc/hosts /sdcard/Documents/$name/dentro/dois.txt")
        try {
            val s = quil.open(quil.install("Pastas", listOf("storage.files"), listOf("storage.files")))
            s.js("window.log = {}; const b = document.createElement('button'); b.textContent = 'Pasta'; b.style.cssText = 'display:block;font-size:30px;margin:20px;padding:20px'; b.onclick = () => showDirectoryPicker().then(d => { window.d = d; log.Pasta = 'ok:' + d.name; }, e => log.Pasta = e.name + ':' + e.message); document.body.append(b); return 1")
            tapButton(s, "Pasta")
            // começa onde a pessoa estava da última vez: vai até a pasta de teste
            fun nodes(): List<android.view.accessibility.AccessibilityNodeInfo> { val out = ArrayList<android.view.accessibility.AccessibilityNodeInfo>(); fun walk(n: android.view.accessibility.AccessibilityNodeInfo?) { n ?: return; out += n; for (i in 0 until n.childCount) walk(n.getChild(i)) }; walk(quil.instrumentation.uiAutomation.fresh().rootInActiveWindow); return out }
            fun texts() = nodes().mapNotNull { it.text?.toString() }
            fun press(vararg t: String) { quil.waitFor(15_000, "${t.toList()} em ${texts()}") { nodes().any { it.text?.toString()?.lowercase() in t } }; var n: android.view.accessibility.AccessibilityNodeInfo? = nodes().first { it.text?.toString()?.lowercase() in t }; val box = android.graphics.Rect().also { n!!.getBoundsInScreen(it) }; while (n != null && !n.isClickable) n = n.parent
                // no Android 9 os itens da lista não se dizem clicáveis: toca neles
                if (n?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) != true) tap(box.exactCenterX(), box.exactCenterY(), true) }
            quil.waitFor(15_000, "a tela de pastas do Android") { nodes().any { it.packageName?.contains("documentsui") == true } }
            android.util.Log.i("QuilTeste", "pastas: ${texts()}")
            quil.waitFor(20_000, "as pastas na tela") { texts().any { it == name || it == "Documents" } }; if (texts().none { it == name }) press("documents")
            press(name.lowercase()); press("use this folder", "usar esta pasta", "select", "selecionar"); if (android.os.Build.VERSION.SDK_INT >= 30) press("allow", "permitir")
            quil.waitFor(15_000, "a pasta chega ao app") { s.raw("!!log.Pasta") == "true" }
            assertEquals("ok:$name", s.js("return log.Pasta"))
            val r = s.obj("""
                const names = []; for await (const [n, h] of d) names.push(n + ':' + h.kind); names.sort();
                const err = async f => { try { await f(); return 'ok'; } catch (e) { return e.name; } };
                const sub = await d.getDirectoryHandle('dentro'), nova = await d.getDirectoryHandle('nova', { create: true });
                const f = await nova.getFileHandle('dados.json', { create: true }), w = await f.createWritable(); await w.write('{"a":1}'); await w.close();
                let list = null; for await (const h of nova.values()) list = await (await h.getFile()).text();
                const bad = [await err(() => d.getFileHandle('nao-existe.txt')), await err(() => d.getFileHandle('../fora.txt', { create: true })), await err(() => d.getFileHandle('dentro')), await err(() => d.removeEntry('dentro'))];
                const same = [await nova.isSameEntry(await d.getDirectoryHandle('nova')), await nova.isSameEntry(sub), await f.isSameEntry(await nova.getFileHandle('dados.json'))];
                await d.removeEntry('um.txt'); await d.removeEntry('dentro', { recursive: true });
                const after = []; for await (const n of d.keys()) after.push(n);
                return { names, list, bad, same, after };
            """)
            assertEquals("""["dentro:directory","um.txt:file"]""", r.getJSONArray("names").toString()); assertEquals("{\"a\":1}", r.getString("list"))
            assertEquals("""["NotFoundError","TypeError","TypeMismatchError","InvalidModificationError"]""", r.getJSONArray("bad").toString()); assertEquals("[true,false,true]", r.getJSONArray("same").toString())
            assertEquals("""["nova"]""", r.getJSONArray("after").toString()); assertEquals("nova", shell("ls /sdcard/Documents/$name").trim()); assertEquals("{\"a\":1}", shell("cat /sdcard/Documents/$name/nova/dados.json").trim())
        } finally { shell("rm -r /sdcard/Documents/$name") }
    }

    @Test
    fun notificationsCarryTheFaceOfEachApp() {
        val a = quil.install("Azul", listOf("notifications"), listOf("notifications")); val b = quil.install("Verde", listOf("notifications"), listOf("notifications"))
        val s = quil.open(a)
        val r = s.obj(
            """
            window.got = []; const before = Notification.permission, p = await Notification.requestPermission();
            const c = document.createElement('canvas'); c.width = c.height = 64; const g = c.getContext('2d'); g.fillStyle = '#ff0000'; g.fillRect(0, 0, 64, 64);
            window.n = new Notification('Pedido pronto', {body: 'Retire no balcão', tag: 'pedido', icon: c.toDataURL(), data: {id: 7}}); n.onclick = e => got.push('click' + n.data.id); n.addEventListener('show', () => got.push('show'));
            await new Promise(ok => n.addEventListener('show', ok)); return {before, p, title: n.title, got};
            """,
        )
        assertEquals("granted", r.getString("before")); assertEquals("granted", r.getString("p")); assertEquals("[\"show\"]", r.getJSONArray("got").toString())
        val t = quil.open(b); t.js("new Notification('Outro app'); await new Promise(ok => setTimeout(ok, 700)); return 1")
        fun of(id: String) = nm.activeNotifications.first { it.tag == id && it.id != 0 }.notification
        quil.waitFor(5_000, "as duas notificações") { nm.activeNotifications.any { it.tag == a.id } && nm.activeNotifications.any { it.tag == b.id } }
        fun pixel(n: Notification, small: Boolean): Pair<Int, Int> {
            val d = (if (small) n.smallIcon else n.getLargeIcon()).loadDrawable(quil.context)!!; val bmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 48, 48); d.draw(android.graphics.Canvas(bmp)); val px = IntArray(48 * 48); bmp.getPixels(px, 0, 48, 0, 0, 48, 48); return bmp.getPixel(24, 4) to px.contentHashCode()
        }
        val na = of(a.id); val nb = of(b.id)
        assertEquals("o ícone pedido pela página", 0xFFFF0000.toInt(), pixel(na, false).first); assertNotEquals("cada app com o seu ícone", pixel(na, false).second, pixel(nb, false).second)
        assertNotEquals("e com a sua inicial na barra de status", pixel(na, true).second, pixel(nb, true).second); assertNotEquals(na.color, nb.color)
        na.contentIntent.send()
        s.js("for (let i = 0; i < 40 && got.length < 2; i++) await new Promise(ok => setTimeout(ok, 100)); return got.join()").let { assertEquals("show,click7", it) }
        s.js("const n = new Notification('x', {tag: 'fecha'}); await new Promise(ok => n.onshow = ok); n.close(); await new Promise(ok => setTimeout(ok, 400)); return 1")
        assertTrue(nm.activeNotifications.none { it.tag == a.id && it.notification.extras.getString(Notification.EXTRA_TITLE) == "x" })
    }

    @Test
    fun mediaSessionReachesTheSystemAndButtonsReachThePage() {
        val app = quil.install("Radio", listOf("notifications"), listOf("notifications"))
        val s = quil.open(app)
        s.js(
            """
            window.got = []; const c = document.createElement('canvas'); c.width = c.height = 300; const g = c.getContext('2d'); g.fillStyle = '#00ff00'; g.fillRect(0, 0, 300, 300);
            navigator.mediaSession.metadata = new MediaMetadata({title: 'Faixa 1', artist: 'Banda', album: 'Disco', artwork: [{src: c.toDataURL(), sizes: '300x300', type: 'image/png'}]});
            for (const a of ['nexttrack', 'previoustrack', 'seekto', 'pause', 'play']) navigator.mediaSession.setActionHandler(a, d => { got.push(d.action + (d.seekTime ?? '')); if (d.action === 'pause') navigator.mediaSession.playbackState = 'paused'; });
            navigator.mediaSession.setPositionState({duration: 200, position: 30, playbackRate: 1}); navigator.mediaSession.playbackState = 'playing'; return 1
            """,
        )
        quil.waitFor(10_000, "a sessão de mídia") { MediaSessions.controller(app.id)?.playbackState?.state == PlaybackState.STATE_PLAYING }
        val c = MediaSessions.controller(app.id)!!
        assertEquals("Faixa 1", c.metadata!!.getString(MediaMetadata.METADATA_KEY_TITLE)); assertEquals("Banda", c.metadata!!.getString(MediaMetadata.METADATA_KEY_ARTIST)); assertEquals(200_000, c.metadata!!.getLong(MediaMetadata.METADATA_KEY_DURATION))
        assertEquals(0xFF00FF00.toInt(), c.metadata!!.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)!!.getPixel(20, 20)); assertTrue(c.playbackState!!.position in 30_000L..32_000L)
        quil.waitFor(5_000, "a notificação do player") { nm.activeNotifications.any { it.tag == "quil-midia" } }
        val n = nm.activeNotifications.first { it.tag == "quil-midia" }.notification
        assertNotNull(n.extras.get(Notification.EXTRA_MEDIA_SESSION)); assertEquals(3, n.actions.size)
        c.transportControls.skipToNext(); c.transportControls.seekTo(90_000); n.actions[1].actionIntent.send()
        assertEquals("nexttrack,pause,seekto90", s.js("for (let i = 0; i < 40 && got.length < 3; i++) await new Promise(ok => setTimeout(ok, 100)); return got.slice().sort().join()"))
        quil.waitFor(5_000, "a pausa") { MediaSessions.controller(app.id)?.playbackState?.state == PlaybackState.STATE_PAUSED }
        s.close()
        quil.waitFor(5_000, "o player sair") { MediaSessions.controller(app.id) == null && nm.activeNotifications.none { it.tag == "quil-midia" } }
    }

    @Test
    fun aRealAudioElementDrivesTheSessionWithoutExtraCode() {
        val app = quil.install("Audio", listOf("notifications"), listOf("notifications"))
        val s = quil.open(app)
        s.js(
            """
            const rate = 8000, n = rate * 20, b = new DataView(new ArrayBuffer(44 + n)), t = (o, x) => [...x].forEach((c, i) => b.setUint8(o + i, c.charCodeAt(0)));
            t(0, 'RIFF'); b.setUint32(4, 36 + n, true); t(8, 'WAVEfmt '); b.setUint32(16, 16, true); b.setUint16(20, 1, true); b.setUint16(22, 1, true); b.setUint32(24, rate, true); b.setUint32(28, rate, true); b.setUint16(32, 1, true); b.setUint16(34, 8, true); t(36, 'data'); b.setUint32(40, n, true); for (let i = 0; i < n; i++) b.setUint8(44 + i, 128);
            window.au = new Audio(URL.createObjectURL(new Blob([b.buffer], {type: 'audio/wav'}))); navigator.mediaSession.metadata = new MediaMetadata({title: 'Silêncio'}); await au.play(); return 1
            """,
        )
        quil.waitFor(10_000, "tocando") { MediaSessions.controller(app.id)?.playbackState?.state == PlaybackState.STATE_PLAYING }
        MediaSessions.controller(app.id)!!.let { c -> assertEquals(20_000, c.metadata!!.getLong(MediaMetadata.METADATA_KEY_DURATION)); c.transportControls.pause() }
        assertEquals(true, s.js("for (let i = 0; i < 40 && !au.paused; i++) await new Promise(ok => setTimeout(ok, 100)); return au.paused"))
    }

    @Test
    fun aGamepadShowsUpInTheStandardLayout() {
        val s = quil.open(quil.install("Pad"))
        assertEquals("[null,null,null,null]", s.js("window.got = []; addEventListener('gamepadconnected', e => got.push(e.gamepad.mapping)); await new Promise(ok => setTimeout(ok, 500)); return JSON.stringify(navigator.getGamepads())"))
        fun key(code: Int, action: Int) = quil.instrumentation.runOnMainSync { s.activity.dispatchKeyEvent(KeyEvent(0, 0, action, code, 0, 0, 77, 0, 0, InputDevice.SOURCE_GAMEPAD)) }
        key(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_DOWN); key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN)
        val r = s.obj("for (let i = 0; i < 30 && !navigator.getGamepads()[0]?.buttons[14].pressed; i++) await new Promise(ok => setTimeout(ok, 50)); const p = navigator.getGamepads()[0]; return {a: p.buttons[0].pressed, b: p.buttons[1].pressed, left: p.buttons[14].value, n: p.buttons.length, axes: p.axes.length, ev: got, rumble: await p.vibrationActuator.playEffect('dual-rumble', {duration: 10, strongMagnitude: 1}).then(() => 'ok', e => e.name)};")
        assertTrue(r.toString(), r.getBoolean("a") && !r.getBoolean("b")); assertEquals(1, r.getInt("left")); assertEquals(17, r.getInt("n")); assertEquals(4, r.getInt("axes")); assertEquals("[\"standard\"]", r.getJSONArray("ev").toString()); assertEquals("NotFoundError", r.getString("rumble"))
        key(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.ACTION_UP)
        assertEquals(false, s.js("await new Promise(ok => setTimeout(ok, 300)); return navigator.getGamepads()[0].buttons[0].pressed"))
    }

    /** Sem aparelho USB/Bluetooth no emulador: o rádio é simulado; o que se prova é o contrato padrão por cima dele. */
    @Test
    fun webSerialAndWebBluetoothKeepTheStandardContract() {
        val s = quil.open(quil.install("Radio Serial"))
        s.start("ser", """
            const chan = () => { const h = {}; return {on: (e, f) => { h[e] = f; }, emit: (e, x) => h[e] && h[e](x), write: async b => { chan.sent.push(...b); }, close: async () => { chan.closed = true; }, setSignals: async x => { chan.sig = x; }}; }; chan.sent = [];
            Quil.serial.list = async () => [{name: 'a', vendorId: 0x10c4, productId: 0xea60, product: 'CP2102'}, {name: 'b', vendorId: 1, productId: 2, product: 'Outro'}]; let c; Quil.serial.open = async (n, o) => { chan.opened = [n, o.baudRate]; return c = chan(); };
            const port = await navigator.serial.requestPort({filters: [{usbVendorId: 0x10c4}]}); await port.open({baudRate: 115200});
            const w = port.writable.getWriter(); await w.write(new Uint8Array([1, 2, 3])); w.releaseLock(); c.emit('data', new TextEncoder().encode('olá')); const rd = port.readable.getReader(), {value} = await rd.read(); rd.releaseLock(); await port.setSignals({dataTerminalReady: true});
            const twice = await port.open({baudRate: 1}).then(() => 'ok', e => e.name); await port.close(); return {o: chan.opened, sent: chan.sent, got: new TextDecoder().decode(value), sig: chan.sig, twice, closed: chan.closed, id: port.getInfo().usbVendorId, n: (await navigator.serial.getPorts()).length};
        """)
        // a escolha é do usuário: o teste toca no botão da lista (a sombra é fechada de propósito; o toque é na tela)
        android.os.SystemClock.sleep(1200)
        shot("escolha-serial"); tapText(s, "CP2102")
        val r = s.result("ser", 20_000) as org.json.JSONObject
        assertEquals("[\"a\",115200]", r.getJSONArray("o").toString()); assertEquals("[1,2,3]", r.getJSONArray("sent").toString()); assertEquals("olá", r.getString("got")); assertTrue(r.getJSONObject("sig").getBoolean("dtr")); assertEquals("InvalidStateError", r.getString("twice")); assertTrue(r.getBoolean("closed")); assertEquals(1, r.getInt("n"))

        s.start("bt", """
            const h = {}; let sub; Quil.bluetooth.scan = async (o, fn) => { window.scanOpt = o; setTimeout(() => fn({address: 'AA:BB', name: 'Cinta'}), 50); return {done: new Promise(() => {}), stop: async () => { window.stopped = true; }}; };
            Quil.bluetooth.connect = async a => ({services: [{uuid: '0000180d-0000-1000-8000-00805f9b34fb', characteristics: [{uuid: '00002a37-0000-1000-8000-00805f9b34fb', properties: ['notify', 'read']}]}], on: (e, f) => { h[e] = f; }, read: async () => new Uint8Array([0, 71]), subscribe: async (a, b, f) => { sub = f; }, unsubscribe: async () => {}, disconnect: async () => {}});
            const d = await navigator.bluetooth.requestDevice({filters: [{services: ['heart_rate']}]}), g = await d.gatt.connect(), sv = await g.getPrimaryService('heart_rate'), ch = await sv.getCharacteristic(0x2a37), v = (await ch.readValue()).getUint8(1);
            await ch.startNotifications(); const beat = await new Promise(ok => { ch.addEventListener('characteristicvaluechanged', e => ok(e.target.value.getUint8(1))); sub(new Uint8Array([0, 88])); });
            const miss = await g.getPrimaryService('battery_service').then(() => 'ok', e => e.name); const off = new Promise(ok => d.addEventListener('gattserverdisconnected', e => ok(e.target.name))); h.disconnect(); return {name: d.name, v, beat, notify: ch.properties.notify, miss, off: await off, connected: d.gatt.connected, svc: scanOpt.service, stopped: !!window.stopped};
        """)
        android.os.SystemClock.sleep(1200); tapText(s, "Cinta")
        val b = s.result("bt", 20_000) as org.json.JSONObject
        assertEquals("Cinta", b.getString("name")); assertEquals(71, b.getInt("v")); assertEquals(88, b.getInt("beat")); assertTrue(b.getBoolean("notify") && b.getBoolean("stopped") && !b.getBoolean("connected")); assertEquals("NotFoundError", b.getString("miss")); assertEquals("Cinta", b.getString("off")); assertEquals("0000180d-0000-1000-8000-00805f9b34fb", b.getString("svc"))
    }

    private fun shot(name: String) = quil.instrumentation.uiAutomation.takeScreenshot()?.let { b -> File(quil.context.getExternalFilesDir(null), "$name.png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) } }

    /** Toque de verdade num botão da PÁGINA, pela posição dele (a árvore de acessibilidade do WebView só existe com um serviço ligado). */
    private fun tapButton(s: QuilHarness.Session, text: String) {
        val p = org.json.JSONArray(org.json.JSONTokener(s.raw("(() => { const r = [...document.querySelectorAll('button')].find(b => b.textContent === '$text').getBoundingClientRect(); return JSON.stringify([(r.left + r.width / 2) / innerWidth, (r.top + r.height / 2) / innerHeight]); })()")).nextValue() as String)
        val at = IntArray(2); var w = 0; var h = 0
        quil.waitFor(10_000, "a tela do app na frente") { var f = false; quil.instrumentation.runOnMainSync { f = s.page.view.hasWindowFocus(); s.page.view.getLocationOnScreen(at); w = s.page.view.width; h = s.page.view.height }; f }
        tap(at[0] + (p.getDouble(0) * w).toFloat(), at[1] + (p.getDouble(1) * h).toFloat())
    }

    private fun tap(x: Float, y: Float, otherApp: Boolean = false) {
        val t = android.os.SystemClock.uptimeMillis()
        listOf(android.view.MotionEvent.ACTION_DOWN to 0L, android.view.MotionEvent.ACTION_UP to 60L).forEach { (a, d) ->
            val m = android.view.MotionEvent.obtain(t, t + d, a, x, y, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            if (otherApp) quil.instrumentation.uiAutomation.injectInputEvent(m, true) else quil.instrumentation.sendPointerSync(m)
        }
    }

    private fun tapText(s: QuilHarness.Session, text: String) {
        var box: android.graphics.Rect? = null
        fun look(n: android.view.accessibility.AccessibilityNodeInfo?) {
            if (n == null || box != null) return
            if (n.text?.contains(text) == true && n.isClickable) { box = android.graphics.Rect().also { n.getBoundsInScreen(it) }; return }
            for (i in 0 until n.childCount) look(n.getChild(i))
        }
        quil.waitFor(10_000, "«$text» na lista") { look(quil.instrumentation.uiAutomation.fresh().rootInActiveWindow); box != null }
        tap(box!!.exactCenterX(), box!!.exactCenterY())
    }
}
