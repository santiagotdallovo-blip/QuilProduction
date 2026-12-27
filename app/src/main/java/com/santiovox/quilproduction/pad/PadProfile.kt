package com.santiovox.quilproduction.pad

import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import com.santiovox.quilproduction.runtime.VirtualHost
import org.json.JSONObject
import java.io.File

/** Um botão do controle, pela posição (o nome muda com o fabricante; a posição não). */
enum class PadButton(val key: Int, val xbox: String, val sony: String = xbox) {
    A(KeyEvent.KEYCODE_BUTTON_A, "A", "Xis"), B(KeyEvent.KEYCODE_BUTTON_B, "B", "Círculo"), X(KeyEvent.KEYCODE_BUTTON_X, "X", "Quadrado"), Y(KeyEvent.KEYCODE_BUTTON_Y, "Y", "Triângulo"),
    L1(KeyEvent.KEYCODE_BUTTON_L1, "LB", "L1"), R1(KeyEvent.KEYCODE_BUTTON_R1, "RB", "R1"), L2(KeyEvent.KEYCODE_BUTTON_L2, "LT", "L2"), R2(KeyEvent.KEYCODE_BUTTON_R2, "RT", "R2"),
    SELECT(KeyEvent.KEYCODE_BUTTON_SELECT, "Exibir", "Criar"), START(KeyEvent.KEYCODE_BUTTON_START, "Menu", "Opções"),
    L3(KeyEvent.KEYCODE_BUTTON_THUMBL, "Apertar a alavanca esquerda"), R3(KeyEvent.KEYCODE_BUTTON_THUMBR, "Apertar a alavanca direita"),
    UP(KeyEvent.KEYCODE_DPAD_UP, "Direcional para cima"), DOWN(KeyEvent.KEYCODE_DPAD_DOWN, "Direcional para baixo"), LEFT(KeyEvent.KEYCODE_DPAD_LEFT, "Direcional para a esquerda"), RIGHT(KeyEvent.KEYCODE_DPAD_RIGHT, "Direcional para a direita");

    companion object { fun of(code: Int) = entries.firstOrNull { it.key == code } }
}

/** De que família é o controle: só muda os nomes na tela. */
enum class PadKind(val label: String) {
    XBOX("Xbox"), PLAYSTATION("PlayStation"), NINTENDO("Nintendo"), GENERIC("genérico");

    /** No da Nintendo, A e B (e X e Y) ficam trocados de lugar em relação ao do Xbox. */
    fun name(b: PadButton): String = when (this) {
        PLAYSTATION -> b.sony
        NINTENDO -> when (b) { PadButton.A -> "B"; PadButton.B -> "A"; PadButton.X -> "Y"; PadButton.Y -> "X"; PadButton.L1 -> "L"; PadButton.R1 -> "R"; PadButton.L2 -> "ZL"; PadButton.R2 -> "ZR"; PadButton.SELECT -> "Menos"; PadButton.START -> "Mais"; else -> b.xbox }
        else -> b.xbox
    }

    companion object {
        fun of(vendor: Int, name: String): PadKind = when {
            vendor == 0x045e || "xbox" in name.lowercase() || "x-box" in name.lowercase() -> XBOX
            vendor == 0x054c || Regex("dualsense|dualshock|playstation|wireless controller").containsMatchIn(name.lowercase()) -> PLAYSTATION
            vendor == 0x057e || Regex("nintendo|joy-con|pro controller").containsMatchIn(name.lowercase()) -> NINTENDO
            else -> GENERIC
        }
        fun of(d: InputDevice) = of(d.vendorId, d.name)
    }
}

/** Uma tecla do teclado que um botão pode apertar. [scan] é o código físico: é dele que a página tira `KeyboardEvent.code`. */
class PadKey(val id: String, val label: String, val code: Int, val scan: Int)

object PadKeys {
    const val MOUSE1 = "mouse1"; const val MOUSE2 = "mouse2"; const val MOUSE3 = "mouse3"; const val WHEEL_UP = "roda+"; const val WHEEL_DOWN = "roda-"
    /** Clica se a seta do mouse está à vista; senão, aperta Enter no item com o foco. */
    const val OK = "ok"

    private val special = listOf(
        PadKey("Enter", "Enter", KeyEvent.KEYCODE_ENTER, 28), PadKey("Space", "Espaço", KeyEvent.KEYCODE_SPACE, 57), PadKey("Escape", "Esc", KeyEvent.KEYCODE_ESCAPE, 1), PadKey("Tab", "Tab", KeyEvent.KEYCODE_TAB, 15),
        PadKey("ArrowUp", "Seta para cima", KeyEvent.KEYCODE_DPAD_UP, 103), PadKey("ArrowDown", "Seta para baixo", KeyEvent.KEYCODE_DPAD_DOWN, 108), PadKey("ArrowLeft", "Seta para a esquerda", KeyEvent.KEYCODE_DPAD_LEFT, 105), PadKey("ArrowRight", "Seta para a direita", KeyEvent.KEYCODE_DPAD_RIGHT, 106),
        PadKey("ShiftLeft", "Shift", KeyEvent.KEYCODE_SHIFT_LEFT, 42), PadKey("ControlLeft", "Ctrl", KeyEvent.KEYCODE_CTRL_LEFT, 29), PadKey("AltLeft", "Alt", KeyEvent.KEYCODE_ALT_LEFT, 56), PadKey("Backspace", "Apagar", KeyEvent.KEYCODE_DEL, 14),
        PadKey("Delete", "Delete", KeyEvent.KEYCODE_FORWARD_DEL, 111), PadKey("Home", "Home", KeyEvent.KEYCODE_MOVE_HOME, 102), PadKey("End", "End", KeyEvent.KEYCODE_MOVE_END, 107), PadKey("PageUp", "Page Up", KeyEvent.KEYCODE_PAGE_UP, 104), PadKey("PageDown", "Page Down", KeyEvent.KEYCODE_PAGE_DOWN, 109),
    )
    private val letterScan = mapOf('Q' to 16, 'W' to 17, 'E' to 18, 'R' to 19, 'T' to 20, 'Y' to 21, 'U' to 22, 'I' to 23, 'O' to 24, 'P' to 25, 'A' to 30, 'S' to 31, 'D' to 32, 'F' to 33, 'G' to 34, 'H' to 35, 'J' to 36, 'K' to 37, 'L' to 38, 'Z' to 44, 'X' to 45, 'C' to 46, 'V' to 47, 'B' to 48, 'N' to 49, 'M' to 50)
    val all: List<PadKey> = special + ('A'..'Z').map { PadKey("Key$it", "$it", KeyEvent.KEYCODE_A + (it - 'A'), letterScan.getValue(it)) } +
        (0..9).map { PadKey("Digit$it", "$it", KeyEvent.KEYCODE_0 + it, if (it == 0) 11 else it + 1) } + (1..12).map { PadKey("F$it", "F$it", KeyEvent.KEYCODE_F1 + it - 1, if (it <= 10) 58 + it else 76 + it) }
    private val byId = all.associateBy { it.id }
    val pointer = linkedMapOf(MOUSE1 to "Clique esquerdo", MOUSE2 to "Clique direito", MOUSE3 to "Clique do meio", WHEEL_UP to "Rolar para cima", WHEEL_DOWN to "Rolar para baixo", OK to "Clicar ou Enter")

    fun of(id: String): PadKey? = byId[id]
    fun known(id: String) = id in byId || id in pointer
    fun label(id: String?): String = when { id == null -> "Nada"; else -> pointer[id] ?: byId[id]?.label ?: id }
}

enum class StickUse(val id: String, val label: String) { NONE("nada", "Nada"), ARROWS("setas", "Setas"), WASD("wasd", "W, A, S e D"), MOUSE("mouse", "Mouse"), WHEEL("rolar", "Rolar a página"); companion object { fun of(s: String?) = entries.firstOrNull { it.id == s } } }
enum class GyroUse(val id: String, val label: String) { OFF("nao", "Desligado"), HOLD("segurando", "Com o gatilho esquerdo apertado"), ALWAYS("sempre", "Sempre"); companion object { fun of(s: String?) = entries.firstOrNull { it.id == s } } }

/** Quem recebe o controle: o app, ou o Quil, que o transforma em teclado e mouse. Automático: o app, se ele mostra que entende controle. */
enum class PadMode(val id: String, val label: String, val note: String) {
    AUTO("auto", "Automático", "O app recebe o controle se souber usá-lo. Se não, vira teclado e mouse."), APP("app", "O app recebe o controle", "Os botões chegam ao app sem mudar nada."), KEYS("teclas", "Vira teclado e mouse", "Para jogos e programas que não entendem controle.");
    companion object { fun of(s: String?) = entries.firstOrNull { it.id == s } }
}

/** Um ponto de partida para as teclas. */
enum class PadPreset(val id: String, val label: String, val keys: Map<PadButton, String>, val left: StickUse, val right: StickUse) {
    BROWSE("navegar", "Usar um app comum", arrows() + mapOf(PadButton.A to PadKeys.OK, PadButton.B to "Escape", PadButton.X to PadKeys.MOUSE2, PadButton.Y to "Space", PadButton.L1 to "PageUp", PadButton.R1 to "PageDown", PadButton.R2 to PadKeys.MOUSE1, PadButton.START to "Enter", PadButton.SELECT to "Tab"), StickUse.MOUSE, StickUse.WHEEL),
    ARROWS("setas", "Jogo de setas", arrows() + mapOf(PadButton.A to "Space", PadButton.B to "Escape", PadButton.X to "ControlLeft", PadButton.Y to "ShiftLeft", PadButton.L1 to "KeyZ", PadButton.R1 to "KeyX", PadButton.L2 to PadKeys.MOUSE2, PadButton.R2 to PadKeys.MOUSE1, PadButton.START to "Enter", PadButton.SELECT to "Tab", PadButton.L3 to "AltLeft"), StickUse.ARROWS, StickUse.MOUSE),
    WASD("wasd", "Jogo em primeira pessoa", arrows() + mapOf(PadButton.A to "Space", PadButton.B to "ControlLeft", PadButton.X to "KeyR", PadButton.Y to "KeyE", PadButton.L1 to "KeyQ", PadButton.R1 to "KeyF", PadButton.L2 to PadKeys.MOUSE2, PadButton.R2 to PadKeys.MOUSE1, PadButton.START to "Escape", PadButton.SELECT to "Tab", PadButton.L3 to "ShiftLeft", PadButton.R3 to PadKeys.MOUSE3), StickUse.WASD, StickUse.MOUSE),
    POINT("mouse", "Jogo de mouse", arrows() + mapOf(PadButton.A to PadKeys.MOUSE1, PadButton.B to PadKeys.MOUSE2, PadButton.X to "Enter", PadButton.Y to "Space", PadButton.L1 to PadKeys.WHEEL_UP, PadButton.R1 to PadKeys.WHEEL_DOWN, PadButton.L2 to "ShiftLeft", PadButton.R2 to PadKeys.MOUSE1, PadButton.START to "Escape", PadButton.SELECT to "Tab"), StickUse.MOUSE, StickUse.ARROWS);
    companion object { fun of(s: String?) = entries.firstOrNull { it.id == s } }
}
private fun arrows() = mapOf(PadButton.UP to "ArrowUp", PadButton.DOWN to "ArrowDown", PadButton.LEFT to "ArrowLeft", PadButton.RIGHT to "ArrowRight")

/** Como o controle funciona num app. [preset] null = o que combina com o tipo do app; [keys] guarda só o que a pessoa trocou ("" = nada). */
data class PadProfile(
    val mode: PadMode = PadMode.AUTO, val preset: PadPreset? = null, val keys: Map<PadButton, String> = emptyMap(), val left: StickUse? = null, val right: StickUse? = null,
    /** Zona morta e velocidade do mouse, em %. */
    val dead: Int = 15, val speed: Int = 100, val gyro: GyroUse = GyroUse.OFF,
    /** Controles na tela: mostrar sempre; [fallback] = mostrar quando o controle desligar. Tamanho e opacidade em %. [full]: também a alavanca direita, o direcional, L3 e R3. */
    val touch: Boolean = false, val fallback: Boolean = true, val size: Int = 100, val alpha: Int = 55, val haptic: Boolean = true, val full: Boolean = false,
) {
    fun base(kind: AppKind) = preset ?: kind.preset
    fun key(b: PadButton, kind: AppKind): String? = (keys[b] ?: base(kind).keys[b])?.ifEmpty { null }
    fun left(kind: AppKind) = left ?: base(kind).left
    fun right(kind: AppKind) = right ?: base(kind).right

    fun json(): JSONObject = JSONObject().put("modo", mode.id).put("zona", dead).put("velocidade", speed).put("giro", gyro.id).put("tela", touch).put("reserva", fallback).put("tamanho", size).put("opacidade", alpha).put("vibrar", haptic).put("completo", full).apply {
        preset?.let { put("base", it.id) }; left?.let { put("esquerda", it.id) }; right?.let { put("direita", it.id) }
        if (keys.isNotEmpty()) put("teclas", JSONObject().apply { keys.forEach { (b, k) -> put(b.name, k) } })
    }

    companion object {
        val DEAD = 5..40; val SPEED = 25..300; val SIZE = 70..150; val ALPHA = 20..100
        /** O arquivo pode vir de uma cópia de segurança: o que não é conhecido volta ao padrão. */
        fun of(o: JSONObject): PadProfile {
            val d = PadProfile(); fun int(k: String, r: IntRange, def: Int) = o.optInt(k, def).let { if (it in r) it else def }
            val keys = o.optJSONObject("teclas")?.let { t -> t.keys().asSequence().mapNotNull { n -> val b = PadButton.entries.firstOrNull { it.name == n }; val v = t.optString(n); if (b != null && (v.isEmpty() || PadKeys.known(v))) b to v else null }.toMap() }.orEmpty()
            return PadProfile(PadMode.of(o.optString("modo")) ?: d.mode, PadPreset.of(o.optString("base")), keys, StickUse.of(o.optString("esquerda")), StickUse.of(o.optString("direita")), int("zona", DEAD, d.dead), int("velocidade", SPEED, d.speed),
                GyroUse.of(o.optString("giro")) ?: d.gyro, o.optBoolean("tela", d.touch), o.optBoolean("reserva", d.fallback), int("tamanho", SIZE, d.size), int("opacidade", ALPHA, d.alpha), o.optBoolean("vibrar", d.haptic), o.optBoolean("completo", d.full))
        }
    }
}

/** O tipo do app decide o ponto de partida; [keys] = o motor dele não entende controle. */
enum class AppKind(val preset: PadPreset, val keys: Boolean) { APP(PadPreset.BROWSE, false), GAME(PadPreset.ARROWS, false), PROGRAM(PadPreset.ARROWS, true);
    companion object { fun of(runtimes: Set<String>, game: Boolean) = when { "windows" in runtimes || "dos" in runtimes -> PROGRAM; game -> GAME; else -> APP } }
}

/** Um arquivo por app, e não SharedPreferences: o app sem rede roda noutro processo e precisa ver a mudança feita nos ajustes. */
object PadProfiles {
    private fun file(c: Context, appId: String): File { require(VirtualHost.isValidId(appId)) { "id de app inválido" }; return File(c.filesDir, "controles/$appId.json") }
    fun stamp(c: Context, appId: String): Long = file(c, appId).lastModified()
    fun own(c: Context, appId: String) = file(c, appId).isFile
    fun load(c: Context, appId: String): PadProfile = runCatching { PadProfile.of(JSONObject(file(c, appId).readText())) }.getOrDefault(PadProfile())
    fun save(c: Context, appId: String, p: PadProfile) { val f = file(c, appId); if (p == PadProfile()) { f.delete(); return }; f.parentFile!!.mkdirs(); val t = File(f.path + ".tmp"); t.writeText(p.json().toString()); check(t.renameTo(f)) { "não foi possível guardar o controle" } }
    fun forget(c: Context, appId: String) { file(c, appId).delete() }

    class Pad(val id: Int, val name: String, val kind: PadKind, val vibrates: Boolean)
    /** Os controles ligados agora. */
    fun connected(): List<Pad> = InputDevice.getDeviceIds().toList().mapNotNull(InputDevice::getDevice).filter(::isPad).map { Pad(it.id, it.name, PadKind.of(it), vibrates(it)) }
    /** Teclados e controles remotos de TV também dizem ter direcional: só conta quem tem os botões A e B ou uma alavanca. */
    fun isPad(d: InputDevice): Boolean = !d.isVirtual && ((d.supportsSource(InputDevice.SOURCE_GAMEPAD) && d.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B).all { it }) || d.supportsSource(InputDevice.SOURCE_JOYSTICK))
    @Suppress("DEPRECATION") private fun vibrates(d: InputDevice) = if (android.os.Build.VERSION.SDK_INT >= 31) d.vibratorManager.vibratorIds.isNotEmpty() else d.vibrator.hasVibrator()
}

/** O teste dos botões, enquanto está aberto, recebe tudo o que o controle manda, no lugar das telas do Quil. */
object PadTester {
    @Volatile var key: ((KeyEvent) -> Boolean)? = null; @Volatile var motion: ((android.view.MotionEvent) -> Boolean)? = null
    /** Engole o que sobrou dos botões [held] até cada um subir. */
    fun letGo(held: Set<PadButton>) {
        val left = held.toMutableSet(); if (left.isEmpty()) return
        var me: ((KeyEvent) -> Boolean)? = null
        me = { e -> val b = PadButton.of(e.keyCode); if (b == null || b !in left || e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) false else { if (e.action == KeyEvent.ACTION_UP) { left -= b; if (left.isEmpty() && key === me) key = null }; true } }
        key = me
    }
}
