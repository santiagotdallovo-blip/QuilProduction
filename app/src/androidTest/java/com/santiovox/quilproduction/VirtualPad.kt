package com.santiovox.quilproduction

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.pad.PadProfiles
import java.io.Closeable

/** Um controle Xbox 360 criado no núcleo do Android pelo comando `uinput` (Android 12+): chega ao Quil como um de verdade, e [close] o "desliga". */
class VirtualPad(private val name: String = "Controle de teste") : Closeable {
    private val pipes = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("uinput -")
    private val out = ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])
    private fun send(s: String) { out.write((s + "\n").toByteArray()); out.flush() }

    init {
        val sticks = listOf(0, 1, 3, 4).joinToString(",") { """{"code":$it,"info":{"value":0,"minimum":-32768,"maximum":32767,"fuzz":0,"flat":128,"resolution":0}}""" }
        val triggers = listOf(2, 5).joinToString(",") { """{"code":$it,"info":{"value":0,"minimum":0,"maximum":255,"fuzz":0,"flat":0,"resolution":0}}""" }; val hat = listOf(16, 17).joinToString(",") { """{"code":$it,"info":{"value":0,"minimum":-1,"maximum":1,"fuzz":0,"flat":0,"resolution":0}}""" }
        send("""{"id":1,"command":"register","name":"$name","vid":1118,"pid":654,"bus":"usb","configuration":[{"type":100,"data":[1,3]},{"type":101,"data":[304,305,307,308,310,311,314,315,316,317,318]},{"type":103,"data":[0,1,2,3,4,5,16,17]}],"abs_info":[$sticks,$triggers,$hat]}""")
        val end = System.currentTimeMillis() + 10_000; while (PadProfiles.connected().none { it.name == name }) { check(System.currentTimeMillis() < end) { "o controle virtual não apareceu" }; Thread.sleep(100) }
        Thread.sleep(500) // o Android ainda monta o mapa de teclas dele
    }

    private fun event(type: Int, code: Int, value: Int) { send("""{"id":1,"command":"inject","events":[$type,$code,$value,0,0,0]}"""); Thread.sleep(60) }
    fun down(button: Int) = event(1, button, 1); fun up(button: Int) = event(1, button, 0)
    fun press(button: Int, ms: Long = 60) { down(button); Thread.sleep(ms); up(button) }
    fun axis(code: Int, value: Int) = event(3, code, value)
    fun dpad(x: Int, y: Int) { if (x != 0) { axis(16, x); axis(16, 0) } else { axis(17, y); axis(17, 0) } }
    override fun close() { runCatching { out.close() }; runCatching { pipes[0].close() } }

    companion object { const val A = 304; const val B = 305; const val X = 307; const val Y = 308; const val L1 = 310; const val R1 = 311; const val SELECT = 314; const val START = 315; const val MODE = 316; const val RT = 5; const val LX = 0; const val RX = 3 }
}

/** Teclas de um aparelho comum (um fone com botões), criadas no núcleo do Android como as do controle acima. O modelo é inventado de propósito: vale o mapa genérico do Android. */
class VirtualKeys(name: String, codes: List<Int>) : Closeable {
    private val pipes = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("uinput -")
    private val out = ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])
    private fun send(s: String) { out.write((s + "\n").toByteArray()); out.flush() }

    init {
        send("""{"id":2,"command":"register","name":"$name","vid":4660,"pid":22136,"bus":"bluetooth","configuration":[{"type":100,"data":[1]},{"type":101,"data":$codes}]}""")
        val end = System.currentTimeMillis() + 10_000; while (android.view.InputDevice.getDeviceIds().none { android.view.InputDevice.getDevice(it)?.name == name }) { check(System.currentTimeMillis() < end) { "$name não apareceu" }; Thread.sleep(100) }
        Thread.sleep(500)
    }

    fun press(code: Int) { for (v in 1 downTo 0) { send("""{"id":2,"command":"inject","events":[1,$code,$v,0,0,0]}"""); Thread.sleep(80) } }
    override fun close() { runCatching { out.close() }; runCatching { pipes[0].close() } }

    companion object { const val PLAY = 200; const val PAUSE = 201 }
}

/** Um mouse USB de verdade para o Android. O evento de botão que o Chromium espera (ACTION_BUTTON_PRESS) só um aparelho produz: o clique injetado por software não o traz. */
class VirtualMouse(name: String = "Mouse de teste") : Closeable {
    private val pipes = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommandRw("uinput -")
    private val out = ParcelFileDescriptor.AutoCloseOutputStream(pipes[1])
    private fun send(s: String) { out.write((s + "\n").toByteArray()); out.flush() }
    private fun event(vararg e: Int) { send("""{"id":3,"command":"inject","events":[${e.joinToString(",")},0,0,0]}"""); Thread.sleep(40) }

    init {
        send("""{"id":3,"command":"register","name":"$name","vid":4660,"pid":22137,"bus":"usb","configuration":[{"type":100,"data":[1,2]},{"type":101,"data":[272,273,274]},{"type":102,"data":[0,1,8]}]}""")
        val end = System.currentTimeMillis() + 10_000; while (android.view.InputDevice.getDeviceIds().none { android.view.InputDevice.getDevice(it)?.name == name }) { check(System.currentTimeMillis() < end) { "$name não apareceu" }; Thread.sleep(100) }
        Thread.sleep(500)
    }

    fun move(dx: Int, dy: Int) = event(2, 0, dx, 2, 1, dy)
    fun wheel(n: Int) = event(2, 8, n)
    fun click(button: Int) { event(1, button, 1); Thread.sleep(60); event(1, button, 0) }
    /** Encosta no canto de cima e desce em passos curtos até [there]: o Android acelera o cursor, então a posição só se sabe olhando. */
    fun seek(there: () -> Boolean): Boolean { repeat(10) { move(-500, -500) }; repeat(150) { if (there()) return true; move(6, 9) }; return there() }
    override fun close() { runCatching { out.close() }; runCatching { pipes[0].close() } }

    companion object { const val LEFT = 272; const val RIGHT = 273 }
}
