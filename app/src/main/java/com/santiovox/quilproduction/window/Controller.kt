package com.santiovox.quilproduction.window

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.InputDevice
import android.view.KeyEvent
import com.santiovox.quilproduction.HubActivity
import com.santiovox.quilproduction.RunnerActivity

/** Escolhas do usuário para o controle (V5 M-03). O botão Xbox/Guia abre a Central dentro do Quil; fora dele, só com a opção e o serviço ligados. */
object ControllerPrefs {
    const val NAME = "quil-controle"
    private fun p(c: Context) = c.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun inside(c: Context) = p(c).getBoolean("dentro", true)
    fun setInside(c: Context, on: Boolean) = p(c).edit().putBoolean("dentro", on).apply()
    fun outside(c: Context) = p(c).getBoolean("fora", false)
    fun setOutside(c: Context, on: Boolean) {
        p(c).edit().putBoolean("fora", on).apply()
        com.santiovox.quilproduction.runtime.QuilTouchService.running?.syncKeys()
    }

    /** Abrir o Quil no modo console quando há um controle ligado. Numa TV já vem ligado: não há tela de toque. */
    fun console(c: Context) = p(c).getBoolean("console", c.packageManager.hasSystemFeature("android.software.leanback"))
    fun setConsole(c: Context, on: Boolean) = p(c).edit().putBoolean("console", on).apply()
    fun startsInConsole(c: Context) = console(c) && com.santiovox.quilproduction.pad.PadProfiles.connected().isNotEmpty()

    /** Uma tela do Quil está à frente (neste processo): ela mesma trata o botão, o serviço não. */
    @Volatile var quilOnTop = false
        private set

    fun follow(app: Application) = app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
        private val front = HashSet<Activity>()
        override fun onActivityResumed(a: Activity) { front += a; quilOnTop = true }
        override fun onActivityPaused(a: Activity) { front -= a; quilOnTop = front.isNotEmpty() }
        override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
        override fun onActivityStarted(a: Activity) = Unit
        override fun onActivityStopped(a: Activity) = Unit
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = Unit
    })
}

/**
 * Reconhece o pedido da Central: o botão Xbox/Guia/PS, ou Select + Start juntos por [HOLD_MS] (para controles cujo botão central o Android não
 * entrega). Select e Start sozinhos continuam sendo do jogo.
 */
class GuideGesture(private val later: (Long, Runnable) -> Unit = { ms, r -> main.postDelayed(r, ms) }, private val open: () -> Unit) {
    private var select = false
    private var start = false
    private var turn = 0

    /** true = a tecla era do gesto e não deve seguir para o app. */
    fun onKey(e: KeyEvent): Boolean = onKey(e.keyCode, e.action == KeyEvent.ACTION_DOWN, e.repeatCount)

    fun onKey(code: Int, down: Boolean, repeat: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_BUTTON_MODE -> { if (!down) open(); return true }
            KeyEvent.KEYCODE_BUTTON_SELECT -> select = down
            KeyEvent.KEYCODE_BUTTON_START -> start = down
            else -> return false
        }
        if (repeat > 0) return false
        val mine = ++turn // qualquer mudança em Select ou Start recomeça a contagem
        if (select && start) later(HOLD_MS) { if (mine == turn && select && start) { select = false; start = false; open() } }
        return false
    }

    companion object {
        /** Para uma janela por cima de [c] (diálogo ou menu), que não passa as teclas à atividade. null = não é do Quil ou o usuário devolveu o botão ao app. */
        fun over(c: Context): GuideGesture? {
            val a = generateSequence(c) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().firstOrNull() ?: return null
            val runner = a as? RunnerActivity
            if (runner != null && !ControllerPrefs.inside(a)) return null
            return GuideGesture { HubActivity.open(a, runner?.currentAppId) }
        }

        const val HOLD_MS = 600L
        private val main = Handler(Looper.getMainLooper())
    }
}

/**
 * Botões do controle nas telas nativas do Quil: A escolhe, B volta, L1/R1 andam entre os itens. As setas já vêm do Android.
 * B chama o Voltar do Android direto: com targetSdk 36 uma tecla KEYCODE_BACK entregue à atividade não faz mais nada (Android 16+).
 */
object GamepadKeys {
    fun isGamepad(source: Int) = source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD || source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK

    fun dispatch(activity: androidx.activity.ComponentActivity, e: KeyEvent, next: (KeyEvent) -> Boolean): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BUTTON_B || !isGamepad(e.source)) return next(remap(e))
        if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) activity.onBackPressedDispatcher.onBackPressed()
        return true
    }

    private fun remap(e: KeyEvent): KeyEvent {
        if (!isGamepad(e.source)) return e
        val (code, meta) = when (e.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER to 0
            KeyEvent.KEYCODE_BUTTON_L1 -> KeyEvent.KEYCODE_TAB to (KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
            KeyEvent.KEYCODE_BUTTON_R1 -> KeyEvent.KEYCODE_TAB to 0
            else -> return e
        }
        return KeyEvent(e.downTime, e.eventTime, e.action, code, e.repeatCount, meta, e.deviceId, e.scanCode, e.flags, InputDevice.SOURCE_KEYBOARD)
    }
}
