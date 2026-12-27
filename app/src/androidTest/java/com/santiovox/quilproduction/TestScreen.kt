package com.santiovox.quilproduction

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry

/** A tela do Quil vista e operada como a pessoa faz: lê o que o leitor de tela lê, toca, digita e usa os botões de um controle. */
class TestScreen {
    class Node(val text: String, val desc: String, val bounds: Rect, val focused: Boolean, val raw: AccessibilityNodeInfo) { val label get() = text.ifBlank { desc } }

    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ua get() = inst.uiAutomation

    fun nodes(): List<Node> {
        val info = ua.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) { info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS; ua.serviceInfo = info }
        val out = ArrayList<Node>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            out += Node(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(), Rect().also { n.getBoundsInScreen(it) }, n.isFocused, n)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        val mine = inst.targetContext.packageName
        fun List<AccessibilityNodeInfo>.quil() = filter { it.packageName?.toString() == mine }
        // no Android 9 a lista de janelas às vezes fica velha e só traz as do sistema: a janela ativa responde assim mesmo
        val roots = runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).quil().ifEmpty { listOfNotNull(ua.fresh().rootInActiveWindow).quil() }
        roots.forEach { walk(it, 0) }
        return out
    }

    /** O que o Android diz que está aberto: sem isso, "tela vazia" não conta se faltou a janela, a raiz ou o conteúdo. */
    private fun windows(): String = runCatching { ua.windows.joinToString { "${it.type}/${it.title}/${it.root?.packageName}/${it.root?.childCount}" } }.getOrElse { it.toString() } + "; ativa: " + runCatching { ua.rootInActiveWindow?.let { "${it.packageName}/${it.childCount}" } }.getOrNull()

    fun texts(): List<String> = nodes().flatMap { listOf(it.text, it.desc) }.filter { it.isNotBlank() }

    fun find(what: String): Node? = nodes().let { all -> all.firstOrNull { it.text == what || it.desc == what } ?: all.firstOrNull { it.text.contains(what, true) || it.desc.contains(what, true) } }

    fun see(what: String, timeoutMs: Long = 15_000): Node {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (true) {
            find(what)?.let { return it }
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("Não apareceu na tela: «$what». Na tela: " + texts().distinct().joinToString(" | ").take(1200).ifEmpty { "nada (janelas: ${windows()})" })
            SystemClock.sleep(150)
        }
    }

    fun gone(what: String, timeoutMs: Long = 10_000) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (find(what) != null) { if (SystemClock.elapsedRealtime() > end) throw AssertionError("Continua na tela: «$what»"); SystemClock.sleep(150) }
    }

    fun shell(cmd: String): String = ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }

    /** Espera a animação acabar: tocar onde o item estava acerta outro. */
    private fun still(what: String, timeoutMs: Long): Rect { var b = see(what, timeoutMs).bounds; var same = 0; repeat(24) { SystemClock.sleep(120); val n = see(what, timeoutMs).bounds; same = if (n == b && !n.isEmpty) same + 1 else 0; if (same == 2) return n; b = n }; return b }

    /** Rola a tela até o item aparecer inteiro e toca nele. Com [exact], só vale o texto igual: "X" não é "Controle Xbox". */
    fun reach(what: String, exact: Boolean = false) {
        fun there() = if (!exact) runCatching { see(what, 1_200) }.getOrNull() else { val end = SystemClock.elapsedRealtime() + 1_200; var n: Node? = null; while (n == null && SystemClock.elapsedRealtime() < end) { n = nodes().firstOrNull { it.text == what || it.desc == what }; if (n == null) SystemClock.sleep(150) }; n }
        see("", 15_000); val size = inst.targetContext.resources.displayMetrics
        repeat(12) { if (there()?.bounds?.let { it.height() > 20 && it.bottom < size.heightPixels * 0.9 } == true) { tap(what); return }; shell("input swipe ${size.widthPixels / 2} ${size.heightPixels * 7 / 10} ${size.widthPixels / 2} ${size.heightPixels * 4 / 10} 300"); SystemClock.sleep(700) } // no Android 12 a leitura da tela chega atrasada enquanto a lista ainda desliza
        tap(what)
    }

    fun tap(what: String, timeoutMs: Long = 15_000) { val b = still(what, timeoutMs); shell("input tap ${b.centerX()} ${b.centerY()}"); inst.waitForIdleSync() }

    /** Toca em algo fora do Quil (a gaveta de notificações). */
    fun tapAnywhere(what: String) {
        nodes() // liga a leitura de todas as janelas
        fun hunt(n: AccessibilityNodeInfo?): Rect? { if (n == null) return null; if (n.text?.contains(what) == true || n.contentDescription?.contains(what) == true) return Rect().also { n.getBoundsInScreen(it) }; for (i in 0 until n.childCount) hunt(n.getChild(i))?.let { return it }; return null }
        val end = SystemClock.elapsedRealtime() + 10_000
        fun now() = ua.fresh().windows.firstNotNullOfOrNull { hunt(it.root) }
        while (true) { now()?.let { SystemClock.sleep(300); if (now() == it) { shell("input tap ${it.centerX()} ${it.centerY()}"); return } }; // a gaveta ainda pode estar descendo
            if (SystemClock.elapsedRealtime() > end) throw AssertionError("Não apareceu em nenhuma janela: «$what»"); SystemClock.sleep(200) }
    }

    /** Escreve no campo que está com o foco. */
    fun type(text: String) {
        val end = SystemClock.elapsedRealtime() + 8000
        while (true) {
            val f = nodes().firstOrNull { it.raw.isEditable && it.focused } ?: nodes().firstOrNull { it.raw.isEditable }
            if (f != null && f.raw.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })) return
            check(SystemClock.elapsedRealtime() < end) { "nenhum campo de texto na tela" }; SystemClock.sleep(150)
        }
    }

    /** Aperta e solta um botão de controle (ou uma tecla). */
    fun pad(key: Int) {
        val t = SystemClock.uptimeMillis()
        for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) ua.injectInputEvent(KeyEvent(t, SystemClock.uptimeMillis(), a, key, 0, 0, android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, KeyEvent.FLAG_FROM_SYSTEM, InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_DPAD), true)
        inst.waitForIdleSync(); SystemClock.sleep(80)
    }

    /** O que está com o foco, como o leitor de tela diria: o próprio rótulo ou o primeiro texto de dentro. */
    fun focused(): String {
        val f = nodes().filter { it.focused }.minByOrNull { it.bounds.width().toLong() * it.bounds.height() } ?: return ""
        if (f.label.isNotBlank()) return f.label
        fun inside(n: AccessibilityNodeInfo?): String? { if (n == null) return null; (n.text ?: n.contentDescription)?.toString()?.takeIf { it.isNotBlank() }?.let { return it }; for (i in 0 until n.childCount) inside(n.getChild(i))?.let { return it }; return null }
        return inside(f.raw).orEmpty()
    }
}
