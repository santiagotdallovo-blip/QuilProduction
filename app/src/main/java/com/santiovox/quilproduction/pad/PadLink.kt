package com.santiovox.quilproduction.pad

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.input.InputManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.runtime.DisplayModule
import com.santiovox.quilproduction.runtime.PageSession
import com.santiovox.quilproduction.window.GamepadKeys

/**
 * O controle dentro de um app aberto (AD-21). A página que entende controle o recebe por [DisplayModule]; para as outras, o [PadTranslator] o transforma
 * em teclas de verdade e na seta do mouse. Cuida também dos controles na tela, do giroscópio e do controle que desliga no meio do jogo.
 */
class PadLink(private val a: RunnerActivity, val appId: String, private val page: () -> PageSession?) : InputManager.InputDeviceListener, PadTranslator.Sink, SensorEventListener, Choreographer.FrameCallback {
    var profile by mutableStateOf(PadProfile()); private set
    var kind by mutableStateOf(AppKind.APP)
    /** O controle que desligou no meio do uso; null = nenhum. */
    var lost by mutableStateOf<String?>(null)
    /** Controles na tela à mostra. */
    var touch by mutableStateOf(false); private set
    /** Posição da seta do mouse, em fração da página; null = escondida. */
    var cursor by mutableStateOf<Pair<Float, Float>?>(null); private set

    private val translator = PadTranslator(this).apply { pointing = { cursor != null } }
    private val input = a.getSystemService(InputManager::class.java); private val sensors = a.getSystemService(SensorManager::class.java)
    private val main = Handler(Looper.getMainLooper()); private val used = HashMap<Int, String>()
    private var stamp = -1L; private var on = false; private var framed = false; private var last = 0L; private var movedAt = 0L; private var gyroAt = 0L; private var gyroWanted = false

    // ------------------------------------------------------------------ vida da tela

    fun resume() {
        on = true; reload(); input.registerInputDeviceListener(this, main)
        for (id in used.keys.toList()) if (InputDevice.getDevice(id) == null) onInputDeviceRemoved(id) // desligou enquanto outra tela estava na frente
    }

    /** Nada fica apertado enquanto o app está atrás de outra tela. */
    fun pause() { on = false; letGo(); DisplayModule.screenPad(a, appId, false); input.unregisterInputDeviceListener(this); sensors?.unregisterListener(this); gyroWanted = false; cursor = null }

    private fun reload() {
        val s = PadProfiles.stamp(a, appId); if (s != stamp) { stamp = s; profile = PadProfiles.load(a, appId); if (lost == null) touch = false }
        showTouch(touch || profile.touch)
        translator.use(profile, kind); gyro()
    }

    fun kind(k: AppKind) { kind = k; translator.use(profile, k) }
    private fun letGo() { translator.release(); if (axes.any { it != 0f }) { axes.fill(0f); DisplayModule.deliverTouch(appId, axes) } }

    // ------------------------------------------------------------------ quem recebe

    /** Traduz mesmo que a página entenda controle: a pessoa escolheu teclas, ou é um programa cujo motor só conhece teclado e mouse. */
    val always get() = profile.mode == PadMode.KEYS || profile.mode == PadMode.AUTO && kind.keys
    private fun translates() = always || profile.mode == PadMode.AUTO && !DisplayModule.watching(appId)

    /** Todo evento do controle passa por aqui antes de alguém o receber: guarda qual está em uso, para avisar se ele desligar. */
    fun notice(e: InputEvent) {
        if (!GamepadKeys.isGamepad(e.source)) return
        // o Android ainda solta as teclas de um controle que acabou de sair: esse evento não o traz de volta
        e.device?.takeIf { InputDevice.getDevice(it.id) != null }?.let { d -> used[d.id] = d.name; if (lost != null) back() }
        if (translator.pressed.isNotEmpty() && !translates()) translator.release() // a página passou a acompanhar o controle com uma tecla apertada
    }
    private fun back() { lost = null; if (!profile.touch) showTouch(false) }

    /** true = o Quil cuidou da tecla; false = segue para a página. */
    fun onKey(e: KeyEvent): Boolean {
        val b = PadButton.of(e.keyCode) ?: return false
        if (!GamepadKeys.isGamepad(e.source) || !translates() || e.action != KeyEvent.ACTION_DOWN && e.action != KeyEvent.ACTION_UP) return false
        translator.button(b, e.action == KeyEvent.ACTION_DOWN, e.repeatCount); frames(); return true
    }

    fun onMotion(e: MotionEvent): Boolean {
        if (!GamepadKeys.isGamepad(e.source) || e.actionMasked != MotionEvent.ACTION_MOVE || !translates()) return false
        fun v(x: Int) = e.getAxisValue(x)
        translator.axes(v(MotionEvent.AXIS_X), v(MotionEvent.AXIS_Y), v(MotionEvent.AXIS_Z), v(MotionEvent.AXIS_RZ), v(MotionEvent.AXIS_HAT_X), v(MotionEvent.AXIS_HAT_Y), maxOf(v(MotionEvent.AXIS_LTRIGGER), v(MotionEvent.AXIS_BRAKE)), maxOf(v(MotionEvent.AXIS_RTRIGGER), v(MotionEvent.AXIS_GAS)))
        frames(); return true
    }

    // ------------------------------------------------------------------ controles na tela

    private val axes = FloatArray(8) // lx, ly, rx, ry, lt, rt, direcional x e y
    fun showTouch(show: Boolean) { if (!show && touch) letGo(); touch = show; DisplayModule.screenPad(a, appId, show && on) }

    fun touchButton(b: PadButton, down: Boolean) {
        when (b) { PadButton.L2 -> axes[4] = if (down) 1f else 0f; PadButton.R2 -> axes[5] = if (down) 1f else 0f
            PadButton.LEFT -> axes[6] = if (down) -1f else 0f; PadButton.RIGHT -> axes[6] = if (down) 1f else 0f; PadButton.UP -> axes[7] = if (down) -1f else 0f; PadButton.DOWN -> axes[7] = if (down) 1f else 0f; else -> Unit }
        when {
            translates() -> { translator.button(b, down, 0, "tela"); frames() }
            DisplayModule.deliverTouch(appId, b, down) -> Unit
            else -> { val now = SystemClock.uptimeMillis(); page()?.view?.dispatchKeyEvent(KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, b.key, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_GAMEPAD)) }
        }
    }
    /** Mostra ou guarda a alavanca direita, o direcional, L3 e R3, e lembra a escolha neste app. */
    fun showAll(all: Boolean) { letGo(); profile = profile.copy(full = all); PadProfiles.save(a, appId, profile); stamp = PadProfiles.stamp(a, appId); translator.use(profile, kind) }
    fun touchStick(left: Boolean, x: Float, y: Float) {
        val i = if (left) 0 else 2; axes[i] = x; axes[i + 1] = y
        if (translates()) { translator.axes(axes[0], axes[1], axes[2], axes[3], 0f, 0f, 0f, 0f, "tela"); frames() } else DisplayModule.deliverTouch(appId, axes)
    }

    // ------------------------------------------------------------------ desligou, ligou

    override fun onInputDeviceAdded(id: Int) { if (InputDevice.getDevice(id)?.let(PadProfiles::isPad) == true) back() }
    override fun onInputDeviceChanged(id: Int) = Unit
    override fun onInputDeviceRemoved(id: Int) {
        val name = used.remove(id) ?: return; letGo(); lost = name
        if (profile.fallback && a.packageManager.hasSystemFeature("android.hardware.touchscreen")) showTouch(true)
    }

    // ------------------------------------------------------------------ teclas e mouse

    private var meta = 0
    override fun key(id: String, down: Boolean, repeat: Int) {
        val k = PadKeys.of(id) ?: return; val v = page()?.view ?: return
        val bit = when (k.code) { KeyEvent.KEYCODE_SHIFT_LEFT -> KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON; KeyEvent.KEYCODE_CTRL_LEFT -> KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON; KeyEvent.KEYCODE_ALT_LEFT -> KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON; else -> 0 }
        meta = if (down) meta or bit else meta and bit.inv(); if (!v.hasFocus()) v.requestFocus()
        val now = SystemClock.uptimeMillis()
        v.dispatchKeyEvent(KeyEvent(now, now, if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, k.code, repeat, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, k.scan, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_KEYBOARD))
    }

    private var finger = 0L // toque em andamento no lugar do clique
    override fun mouse(button: Int, down: Boolean) {
        val (x, y) = cursor ?: (0.5f to 0.5f); cursor = x to y; movedAt = SystemClock.uptimeMillis(); frames(); val p = page() ?: return
        // Num desenho (jogo) vai um clique de mouse; numa página comum, um toque de verdade: abre listas, dá o foco e libera o som como o dedo.
        // As respostas do motor vêm na ordem dos pedidos, então apertar e soltar nunca se invertem.
        p.script("window.__quilPad?__quilPad.mouse('move',$x,$y,0,0):true") { r ->
            if (button != 0 || (finger == 0L && r == "true")) p.script("window.__quilPad&&__quilPad.mouse('${if (down) "down" else "up"}',$x,$y,0,0,$button)") else finger(if (down) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_UP, x, y)
        }
    }
    private fun finger(action: Int, x: Float, y: Float) {
        val v = page()?.view ?: return; val now = SystemClock.uptimeMillis(); if (action == MotionEvent.ACTION_DOWN) finger = now else if (finger == 0L) return
        val e = MotionEvent.obtain(finger, now, action, x * v.width, y * v.height, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }; v.dispatchTouchEvent(e); e.recycle(); if (action == MotionEvent.ACTION_UP) finger = 0L
    }
    override fun wheel(steps: Float) { val (x, y) = cursor ?: (0.5f to 0.5f); page()?.script("window.__quilPad&&__quilPad.wheel($x,$y,$steps)") }

    private fun frames() { if (!framed && on && (translator.moving || cursor != null || translator.gyroOn)) { framed = true; last = 0L; Choreographer.getInstance().postFrameCallback(this) } }
    override fun doFrame(nanos: Long) {
        framed = false; if (!on) return
        val s = translator.step(if (last == 0L) 16 else (nanos - last) / 1_000_000); val v = page()?.view; val now = SystemClock.uptimeMillis()
        if (v != null && v.width > 0 && v.height > 0 && (s.dx != 0f || s.dy != 0f)) {
            val m = minOf(v.width, v.height).toFloat(); val fx = s.dx * m / v.width; val fy = s.dy * m / v.height; val (x, y) = cursor ?: (0.5f to 0.5f)
            val nx = (x + fx).coerceIn(0f, 0.999f); val ny = (y + fy).coerceIn(0f, 0.999f); cursor = nx to ny; movedAt = now
            if (finger != 0L) finger(MotionEvent.ACTION_MOVE, nx, ny) else page()?.script("window.__quilPad&&__quilPad.mouse('move',$nx,$ny,$fx,$fy)")
        }
        if (s.wheel != 0f) wheel(s.wheel)
        if (cursor != null && now - movedAt > 4_000 && translator.pressed.none { it.startsWith("mouse") }) cursor = null
        frames(); last = if (framed) nanos else 0L
    }

    // ------------------------------------------------------------------ giroscópio

    /** Só liga o sensor quando ele tem o que mover: o mouse (teclas) ou a alavanca direita do controle na tela. */
    private fun gyro() {
        val want = on && profile.gyro != GyroUse.OFF; if (want == gyroWanted) return; gyroWanted = want; val s = sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        if (want && s != null) { gyroAt = 0; sensors.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME, main) } else sensors?.unregisterListener(this)
    }
    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
    @Suppress("DEPRECATION")
    override fun onSensorChanged(e: SensorEvent) {
        val dt = if (gyroAt == 0L) 0f else (e.timestamp - gyroAt) / 1e9f; gyroAt = e.timestamp; if (dt <= 0f || dt > 0.2f) return
        val (right, down) = turned(e.values[0], e.values[1], a.windowManager.defaultDisplay.rotation)
        if (!translates()) { if (touch && (profile.gyro == GyroUse.ALWAYS || axes[4] > 0f)) { axes[2] = (right / 3f).coerceIn(-1f, 1f); axes[3] = (down / 3f).coerceIn(-1f, 1f); DisplayModule.deliverTouch(appId, axes) } }
        else { translator.gyro(right, down, dt); frames() }
    }

    companion object {
        /** O giro nos eixos do aparelho, na orientação em que a tela está. */
        internal fun turned(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) { Surface.ROTATION_90 -> -x to y; Surface.ROTATION_180 -> y to x; Surface.ROTATION_270 -> x to -y; else -> -y to -x }
        fun hasGyro(c: Context) = c.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null
    }
}
