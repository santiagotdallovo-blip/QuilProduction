package com.santiovox.quilproduction.pad

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sign

/**
 * Transforma botões e alavancas em teclado e mouse. Pura, sem Android: recebe o que o controle fez e diz à [Sink] o que apertar. Uma tecla pedida por
 * duas fontes (o direcional e a alavanca) só sobe quando as duas soltam, e [release] solta tudo o que ficou apertado (controle desligado, app pausado).
 */
class PadTranslator(private val out: Sink) {
    interface Sink { fun key(id: String, down: Boolean, repeat: Int = 0); fun mouse(button: Int, down: Boolean); fun wheel(steps: Float) }

    var profile = PadProfile(); private set
    var kind = AppKind.APP; private set
    /** A seta do mouse está à vista? Decide se [PadKeys.OK] clica ou aperta Enter. */
    var pointing: () -> Boolean = { false }
    private val held = LinkedHashMap<String, MutableSet<String>>() // tecla -> fontes que a seguram
    private val sources = HashMap<String, String>() // fonte -> tecla que ela apertou (o perfil pode mudar no meio)
    private var lx = 0f; private var ly = 0f; private var rx = 0f; private var ry = 0f
    private var gx = 0f; private var gy = 0f

    fun use(p: PadProfile, k: AppKind) { if (p == profile && k == kind) return; release(); profile = p; kind = k }

    private fun press(source: String, id: String?, down: Boolean, repeat: Int = 0) {
        if (!down) { val was = sources.remove(source) ?: return; val h = held[was] ?: return; h -= source; if (h.isEmpty()) { held -= was; send(was, false) }; return }
        if (sources[source] != null) { if (repeat > 0) sources[source]?.takeIf { PadKeys.of(it) != null }?.let { out.key(it, true, repeat) }; return }
        var key = id ?: return; if (key == PadKeys.OK) key = if (pointing()) PadKeys.MOUSE1 else "Enter"
        sources[source] = key; val h = held.getOrPut(key) { LinkedHashSet() }; h += source; if (h.size == 1) send(key, true)
    }

    private fun send(key: String, down: Boolean) = when (key) {
        PadKeys.MOUSE1 -> out.mouse(0, down); PadKeys.MOUSE2 -> out.mouse(2, down); PadKeys.MOUSE3 -> out.mouse(1, down)
        PadKeys.WHEEL_UP -> if (down) out.wheel(-1f) else Unit; PadKeys.WHEEL_DOWN -> if (down) out.wheel(1f) else Unit
        else -> out.key(key, down)
    }

    fun button(b: PadButton, down: Boolean, repeat: Int = 0, from: String = "botao") {
        if (b == PadButton.L2 && profile.gyro == GyroUse.HOLD) { if (down) aiming += from else aiming -= from }
        press("$from:${b.name}", profile.key(b, kind), down, repeat)
    }
    private val aiming = HashSet<String>()
    /** O giroscópio move o mouse agora? */
    val gyroOn get() = when (profile.gyro) { GyroUse.ALWAYS -> true; GyroUse.HOLD -> aiming.isNotEmpty(); GyroUse.OFF -> false }

    /** Alavancas e direcional de -1 a 1, gatilhos de 0 a 1. */
    fun axes(leftX: Float, leftY: Float, rightX: Float, rightY: Float, hatX: Float, hatY: Float, leftT: Float, rightT: Float, from: String = "eixo") {
        val (a, b) = shaped(leftX, leftY); lx = a; ly = b; val (c, d) = shaped(rightX, rightY); rx = c; ry = d
        stick("esq", profile.left(kind), lx, ly, from); stick("dir", profile.right(kind), rx, ry, from)
        edge("$from:LEFT", PadButton.LEFT, hatX < -0.5f, from); edge("$from:RIGHT", PadButton.RIGHT, hatX > 0.5f, from); edge("$from:UP", PadButton.UP, hatY < -0.5f, from); edge("$from:DOWN", PadButton.DOWN, hatY > 0.5f, from)
        edge("$from:L2", PadButton.L2, leftT > if ("$from:L2" in on) 0.25f else 0.4f, from); edge("$from:R2", PadButton.R2, rightT > if ("$from:R2" in on) 0.25f else 0.4f, from)
    }
    private val on = HashSet<String>()
    private fun edge(k: String, b: PadButton, now: Boolean, from: String) { if (now == k in on) return; if (now) on += k else on -= k; button(b, now, 0, from) }

    /** Tira a zona morta sem degrau: logo depois dela o valor começa em zero. */
    internal fun shaped(x: Float, y: Float): Pair<Float, Float> { val m = hypot(x, y); val z = profile.dead / 100f; if (m <= z || m == 0f) return 0f to 0f; val k = ((m - z) / (1 - z)).coerceAtMost(1f) / m; return x * k to y * k }

    private fun stick(n: String, use: StickUse, x: Float, y: Float, from: String) {
        val k = when (use) { StickUse.ARROWS -> ARROW; StickUse.WASD -> LETTERS; else -> null }
        listOf(-x, x, -y, y).forEachIndexed { i, v -> val s = "$from:$n$i"; press(s, k?.get(i), k != null && v > if (s in sources) 0.35f else 0.5f) }
    }

    /** Quanto a seta anda em [ms], em fração da menor dimensão da tela; e quanto a página rola, em passos. */
    class Step(val dx: Float, val dy: Float, val wheel: Float)
    fun step(ms: Long): Step {
        var x = 0f; var y = 0f; var w = 0f; val t = ms.coerceIn(0, 64) / 1000f
        fun curve(v: Float) = sign(v) * abs(v) * (0.35f + 0.65f * abs(v)) // fino perto do centro, rápido no fim
        for ((use, sx, sy) in listOf(Triple(profile.left(kind), lx, ly), Triple(profile.right(kind), rx, ry))) when (use) {
            StickUse.MOUSE -> { x += curve(sx) * SPEED * t; y += curve(sy) * SPEED * t }; StickUse.WHEEL -> w += curve(sy) * 14f * t; else -> Unit
        }
        if (gyroOn) { x += gx * GYRO; y += gy * GYRO }; gx = 0f; gy = 0f
        val s = profile.speed / 100f; return Step(x * s, y * s, w)
    }
    val moving get() = (profile.left(kind).let { it == StickUse.MOUSE || it == StickUse.WHEEL } && (lx != 0f || ly != 0f)) || (profile.right(kind).let { it == StickUse.MOUSE || it == StickUse.WHEEL } && (rx != 0f || ry != 0f)) || (gyroOn && (gx != 0f || gy != 0f))

    /** Giro medido (rad/s) durante [seconds], já na orientação da tela: à direita e para baixo são positivos. */
    fun gyro(right: Float, down: Float, seconds: Float) { if (abs(right) > 0.02f) gx += right * seconds; if (abs(down) > 0.02f) gy += down * seconds }

    fun release() { sources.clear(); on.clear(); aiming.clear(); lx = 0f; ly = 0f; rx = 0f; ry = 0f; gx = 0f; gy = 0f; val l = held.keys.toList(); held.clear(); l.forEach { send(it, false) } }
    val pressed: Set<String> get() = held.keys

    private companion object {
        val ARROW = listOf("ArrowLeft", "ArrowRight", "ArrowUp", "ArrowDown"); val LETTERS = listOf("KeyA", "KeyD", "KeyW", "KeyS")
        /** Telas por segundo com a alavanca no fim; telas por radiano no giroscópio. */
        const val SPEED = 1.4f; const val GYRO = 0.9f
    }
}
