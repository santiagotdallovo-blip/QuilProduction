package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.santiovox.quilproduction.RunnerActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap

/**
 * `Quil.display` (4.5.0): tela adaptativa — tamanho, densidade, rotação, recorte da câmera, barras e teclado na tela,
 * taxa de atualização, se é TV, dispositivos de entrada; brilho só da janela do app, taxa preferida e modo de recorte;
 * avisos de mudança. E `Quil.display.gamepad`: botões e eixos de controles (medido: `navigator.getGamepads` do WebView
 * existe, mas não viu o controle injetado no emulador).
 * Não precisa de permissão: só afeta a janela do próprio app.
 */
object DisplayModule {
    private class Watch(val appId: String, val hub: StreamHub, val sid: String, val gamepad: Boolean) : Closeable {
        override fun close() {
            watches.remove(sid)
        }
    }

    private val watches = ConcurrentHashMap<String, Watch>()

    private fun activity(ctx: BridgeContext): Activity =
        ctx.services.host.hostActivity ?: throw BridgeException("unavailable_floating", "Precisa da tela do app (não na janela flutuante)")

    private fun isTv(c: Context) =
        c.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION

    private fun devices(c: Context): JSONObject {
        var keyboard = false; var mouse = false; var touch = false
        val pads = JSONArray()
        val im = c.getSystemService(InputManager::class.java)
        for (id in im.inputDeviceIds) {
            val d = im.getInputDevice(id) ?: continue
            val s = d.sources
            if (d.isVirtual) continue
            if (d.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC) keyboard = true
            if (s and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE || s and InputDevice.SOURCE_TOUCHPAD == InputDevice.SOURCE_TOUCHPAD) mouse = true
            if (s and InputDevice.SOURCE_TOUCHSCREEN == InputDevice.SOURCE_TOUCHSCREEN) touch = true
            if (isGamepad(s)) pads.put(JSONObject().put("id", id).put("name", d.name))
        }
        return JSONObject().put("keyboard", keyboard).put("mouse", mouse).put("touch", touch).put("gamepads", pads)
    }

    fun isGamepad(source: Int) =
        source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

    fun info(a: Activity): JSONObject {
        val dm = a.resources.displayMetrics
        val d = dm.density
        val display = if (Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay
        val rotation = when (display?.rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        val insets = ViewCompat.getRootWindowInsets(a.window.decorView)
        fun box(t: Int, l: Int, b: Int, r: Int) = JSONObject().put("top", t / d).put("left", l / d).put("bottom", b / d).put("right", r / d)
        val bars = insets?.getInsets(WindowInsetsCompat.Type.systemBars())
        val ime = insets?.getInsets(WindowInsetsCompat.Type.ime())
        val cut = insets?.displayCutout
        val rates = JSONArray()
        if (display != null) display.supportedModes.map { it.refreshRate }.distinct().sorted().forEach { rates.put(it.toDouble()) }
        val attrs = a.window.attributes
        return JSONObject()
            .put("width", a.window.decorView.width / d).put("height", a.window.decorView.height / d)
            .put("density", d.toDouble()).put("dpi", dm.densityDpi)
            .put("rotation", rotation)
            .put("orientation", if (a.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) "landscape" else "portrait")
            .put("refreshRate", (display?.refreshRate ?: 60f).toDouble()).put("refreshRates", rates)
            .put("systemBars", bars?.let { box(it.top, it.left, it.bottom, it.right) } ?: JSONObject.NULL)
            .put("keyboard", JSONObject().put("visible", insets?.isVisible(WindowInsetsCompat.Type.ime()) == true).put("height", (ime?.bottom ?: 0) / d))
            .put("cutout", if (cut == null) JSONObject.NULL else box(cut.safeInsetTop, cut.safeInsetLeft, cut.safeInsetBottom, cut.safeInsetRight)
                .put("rects", JSONArray(cut.boundingRects.map { r -> JSONObject().put("x", r.left / d).put("y", r.top / d).put("width", r.width() / d).put("height", r.height() / d) })))
            .put("cutoutMode", when (if (Build.VERSION.SDK_INT >= 28) attrs.layoutInDisplayCutoutMode else 0) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES -> "shortEdges"
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER -> "never"
                3 /* ALWAYS, API 30 */ -> "always"
                else -> "default"
            })
            .put("brightness", if (attrs.screenBrightness < 0) JSONObject.NULL else attrs.screenBrightness.toDouble())
            .put("tv", isTv(a))
            .put("hdr", Build.VERSION.SDK_INT >= 26 && display?.isHdr == true)
            .put("wideColor", Build.VERSION.SDK_INT >= 26 && display?.isWideColorGamut == true)
            .put("input", devices(a))
            .put("window", windowInfo(a))
    }

    /** Tela cheia e zoom em vigor (de onde vem cada um), mais o modo de janela em que o app está. */
    private fun windowInfo(a: Activity): Any {
        val base = (a as? com.santiovox.quilproduction.runtime.RunnerHost)?.windowInfo() ?: JSONObject()
        base.put("multiWindow", Build.VERSION.SDK_INT >= 24 && a.isInMultiWindowMode)
        base.put("pip", Build.VERSION.SDK_INT >= 24 && a.isInPictureInPictureMode)
        return base
    }

    /** A tela do app mudou (rotação, tamanho, teclado físico...): avisa quem acompanha. */
    fun notifyChanged(a: RunnerActivity, appId: String) {
        val list = watches.values.filter { it.appId == appId && !it.gamepad }
        if (list.isEmpty()) return
        a.window.decorView.post {
            val i = runCatching { info(a) }.getOrNull() ?: return@post
            list.forEach { it.hub.emit(it.sid, "display.changed", i) }
        }
    }

    /** Botão do controle: entregue à página se ela acompanha o controle (senão segue para o WebView). */
    fun deliverKey(appId: String, e: KeyEvent): Boolean {
        if (!isGamepad(e.source)) return false
        val list = watches.values.filter { it.appId == appId && it.gamepad }
        if (list.isEmpty()) return false
        if (e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return true
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount > 0) return true
        val data = JSONObject().put("device", e.deviceId).put("pressed", e.action == KeyEvent.ACTION_DOWN)
            .put("code", e.keyCode).put("button", KeyEvent.keyCodeToString(e.keyCode).removePrefix("KEYCODE_").removePrefix("BUTTON_").lowercase())
        list.forEach { it.hub.emit(it.sid, "gamepad.button", data) }
        return true
    }

    private val AXES = listOf(
        MotionEvent.AXIS_X to "lx", MotionEvent.AXIS_Y to "ly", MotionEvent.AXIS_Z to "rx", MotionEvent.AXIS_RZ to "ry",
        MotionEvent.AXIS_HAT_X to "hatX", MotionEvent.AXIS_HAT_Y to "hatY", MotionEvent.AXIS_LTRIGGER to "lt", MotionEvent.AXIS_RTRIGGER to "rt",
        MotionEvent.AXIS_BRAKE to "brake", MotionEvent.AXIS_GAS to "gas",
    )

    fun deliverMotion(appId: String, e: MotionEvent): Boolean {
        if (!isGamepad(e.source) || e.actionMasked != MotionEvent.ACTION_MOVE) return false
        val list = watches.values.filter { it.appId == appId && it.gamepad }
        if (list.isEmpty()) return false
        val axes = JSONObject()
        for ((axis, name) in AXES) {
            val v = e.getAxisValue(axis)
            axes.put(name, if (kotlin.math.abs(v) < 0.02f) 0.0 else v.toDouble())
        }
        val data = JSONObject().put("device", e.deviceId).put("axes", axes)
        list.forEach { it.hub.emit(it.sid, "gamepad.axes", data) }
        return true
    }

    /** O controle desenhado na tela, para quem acompanha `Quil.display.gamepad` (device -1). */
    fun deliverTouch(appId: String, b: com.santiovox.quilproduction.pad.PadButton, down: Boolean): Boolean = touch(appId, "gamepad.button", JSONObject().put("device", -1).put("pressed", down).put("code", b.key)
        .put("button", KeyEvent.keyCodeToString(b.key).removePrefix("KEYCODE_").removePrefix("BUTTON_").lowercase()))
    /** [v]: alavancas (lx, ly, rx, ry), gatilhos (lt, rt) e direcional (x, y): os eixos dizem o estado inteiro, então o que está apertado vai junto. */
    fun deliverTouch(appId: String, v: FloatArray): Boolean = touch(appId, "gamepad.axes", JSONObject().put("device", -1).put("axes", JSONObject().apply { listOf("lx", "ly", "rx", "ry", "lt", "rt", "hatX", "hatY").forEachIndexed { i, n -> put(n, v[i].toDouble()) }; listOf("brake", "gas").forEach { put(it, 0.0) } }))
    /** A página deste app acompanha controles (`navigator.getGamepads`, `gamepadconnected` ou `Quil.display.gamepad`)? */
    fun watching(appId: String) = watches.values.any { it.appId == appId && it.gamepad }
    private val drawn = ConcurrentHashMap.newKeySet<String>()
    /** O controle desenhado na tela apareceu ou sumiu: para a página é um controle ligado ou desligado. */
    fun screenPad(c: Context, appId: String, on: Boolean) { if (if (on) drawn.add(appId) else drawn.remove(appId)) touch(appId, "gamepad.devices", JSONObject().put("gamepads", pads(c, appId))) }
    private fun pads(c: Context, appId: String): JSONArray = devices(c).getJSONArray("gamepads").apply { if (appId in drawn) put(JSONObject().put("id", -1).put("name", "Quil: controle na tela")) }
    private fun touch(appId: String, event: String, data: JSONObject): Boolean { val l = watches.values.filter { it.appId == appId && it.gamepad }; l.forEach { it.hub.emit(it.sid, event, data) }; return l.isNotEmpty() }

    fun register(m: MutableMap<String, BridgeMethod>) {
        m["display.info"] = BridgeMethod { ctx, _ ->
            val a = activity(ctx)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { info(a) }
        }

        // Brilho só desta janela (0–1; null/-1 = o do sistema). Some quando o app fecha.
        m["display.brightness"] = BridgeMethod { ctx, p ->
            val a = activity(ctx)
            val v = if (p.isNull("value")) -1.0 else p.optDouble("value", -1.0)
            if (!v.isNaN() && v != -1.0 && (v < 0 || v > 1)) throw BridgeException("bad_args", "value: de 0 a 1, ou null para o brilho do sistema")
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                a.window.attributes = a.window.attributes.apply { screenBrightness = if (v < 0) WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else v.toFloat() }
            }
            JSONObject()
        }

        // Taxa de atualização preferida (o Android escolhe o modo mais próximo com a mesma resolução).
        m["display.refreshRate"] = BridgeMethod { ctx, p ->
            val a = activity(ctx)
            val hz = p.optDouble("hz", 0.0)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                val display = if (Build.VERSION.SDK_INT >= 30) a.display else @Suppress("DEPRECATION") a.windowManager.defaultDisplay
                val current = display?.mode
                val mode = if (hz <= 0 || display == null || current == null) null
                else display.supportedModes.filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                    .minByOrNull { kotlin.math.abs(it.refreshRate - hz) }
                a.window.attributes = a.window.attributes.apply { preferredDisplayModeId = mode?.modeId ?: 0 }
                JSONObject().put("refreshRate", (mode?.refreshRate ?: display?.refreshRate ?: 60f).toDouble())
            }
        }

        // Como a página ocupa a área do recorte da câmera em tela cheia (Quil.screen.immersive).
        m["display.cutout"] = BridgeMethod { ctx, p ->
            val a = activity(ctx)
            if (Build.VERSION.SDK_INT < 28) throw BridgeException("unsupported", "Recorte da câmera só no Android 9+")
            val mode = when (p.optString("mode", "default")) {
                "default" -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                "shortEdges" -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                "never" -> WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
                "always" -> if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else throw BridgeException("unsupported", "always só no Android 11+")
                else -> throw BridgeException("bad_args", "mode: default, shortEdges, never ou always")
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { a.window.attributes = a.window.attributes.apply { layoutInDisplayCutoutMode = mode } }
            JSONObject()
        }

        // Avisos display.changed {info} até stream.close.
        m["display.watch"] = BridgeMethod { ctx, _ ->
            val sid = ctx.streams.newId("dp")
            val w = Watch(ctx.app.id, ctx.streams, sid, gamepad = false)
            watches[sid] = w
            ctx.streams.registerOrClose(sid, w)
            JSONObject().put("sid", sid)
        }

        // Vibração do próprio controle (dois motores quando houver).
        m["display.rumble"] = BridgeMethod { ctx, p ->
            if (p.optInt("device", 0) == -1 && ctx.app.id in drawn) { // o controle desenhado na tela vibra o próprio aparelho, se a pessoa deixou
                @Suppress("DEPRECATION") val phone = ctx.services.context.getSystemService(Context.VIBRATOR_SERVICE) as android.os.Vibrator
                val force = maxOf(p.optDouble("strong", 0.0), p.optDouble("weak", 0.0)).let { if (it.isNaN()) 0.0 else it.coerceIn(0.0, 1.0) }; val time = p.optLong("duration", 200).coerceIn(0, 5000)
                val works = phone.hasVibrator() && com.santiovox.quilproduction.pad.PadProfiles.load(ctx.services.context, ctx.app.id).haptic
                if (works) { if (time == 0L || force == 0.0) phone.cancel() else phone.vibrate(android.os.VibrationEffect.createOneShot(time, (force * 255).toInt().coerceAtLeast(1))) }
                return@BridgeMethod JSONObject().put("motors", if (works) 1 else 0)
            }
            val d = InputDevice.getDevice(p.optInt("device", -1))?.takeIf { isGamepad(it.sources) } ?: throw BridgeException("not_found", "Controle não encontrado")
            val ms = p.optLong("duration", 200).coerceIn(0, 5000)
            fun level(k: String) = (p.optDouble(k, 0.0).let { if (it.isNaN()) 0.0 else it }.coerceIn(0.0, 1.0) * 255).toInt()
            val strong = level("strong"); val weak = level("weak")
            fun effect(v: Int) = android.os.VibrationEffect.createOneShot(ms, v)
            val motors = if (Build.VERSION.SDK_INT >= 31) {
                val vm = d.vibratorManager; val ids = vm.vibratorIds
                if (ids.isEmpty()) 0 else {
                    if (ms == 0L || strong + weak == 0) vm.cancel() else {
                        val c = android.os.CombinedVibration.startParallel()
                        if (ids.size == 1) c.addVibrator(ids[0], effect(maxOf(strong, weak))) else { if (strong > 0) c.addVibrator(ids[0], effect(strong)); if (weak > 0) c.addVibrator(ids[1], effect(weak)) }
                        vm.vibrate(c.combine())
                    }
                    ids.size
                }
            } else {
                @Suppress("DEPRECATION") val v = d.vibrator
                if (!v.hasVibrator()) 0 else { if (ms == 0L || strong + weak == 0) v.cancel() else v.vibrate(effect(maxOf(strong, weak))); 1 }
            }
            if (motors == 0) throw BridgeException("unsupported", "Este controle não vibra")
            JSONObject().put("motors", motors)
        }

        // Controles: gamepad.button {device, button, code, pressed} e gamepad.axes {device, axes}. Enquanto aberto, os botões
        // do controle vão para a página (não para o WebView).
        m["display.gamepad"] = BridgeMethod { ctx, _ ->
            val sid = ctx.streams.newId("gp")
            val w = Watch(ctx.app.id, ctx.streams, sid, gamepad = true)
            watches[sid] = w
            val im = ctx.services.context.getSystemService(InputManager::class.java)
            val changes = object : InputManager.InputDeviceListener {
                fun tell() = ctx.streams.emit(sid, "gamepad.devices", JSONObject().put("gamepads", pads(ctx.services.context, ctx.app.id)))
                override fun onInputDeviceAdded(id: Int) = tell()
                override fun onInputDeviceRemoved(id: Int) = tell()
                override fun onInputDeviceChanged(id: Int) = tell()
            }
            im.registerInputDeviceListener(changes, android.os.Handler(android.os.Looper.getMainLooper()))
            ctx.streams.registerOrClose(sid, Closeable { im.unregisterInputDeviceListener(changes); w.close() })
            JSONObject().put("sid", sid).put("gamepads", pads(ctx.services.context, ctx.app.id))
        }
    }
}
