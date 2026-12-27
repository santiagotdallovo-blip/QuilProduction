package com.santiovox.quilproduction

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** V5 M-21: a seção "SDK e migração" abre na tela de Detalhes de um app real, com o relatório e sem derrubar a tela. */
@RunWith(AndroidJUnit4::class)
class SdkSectionUiTest {
    private val quil = QuilHarness()
    private val ctx = quil.context
    private val ua get() = quil.instrumentation.uiAutomation

    private class Node(val text: String, val desc: String, val bounds: Rect)

    private fun shell(cmd: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(ua.executeShellCommand(cmd)).use { String(it.readBytes()) }

    private fun dump(): List<Node> {
        val info = ua.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) { info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS; ua.serviceInfo = info }
        val out = ArrayList<Node>()
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 60) return
            out += Node(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(), Rect().also { n.getBoundsInScreen(it) })
            for (i in 0 until n.childCount) walk(n.getChild(i), d + 1)
        }
        runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).filter { it.packageName?.toString() == ctx.packageName }.forEach { walk(it, 0) }
        return out
    }

    private fun find(n: AccessibilityNodeInfo, ok: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? =
        if (ok(n)) n else (0 until n.childCount).firstNotNullOfOrNull { i -> n.getChild(i)?.let { find(it, ok) } }

    /** Rola a MAIOR área rolável da janela (a página; as linhas horizontais menores ficam de fora) pela ação de acessibilidade. */
    private fun scrollForward(): Boolean {
        val candidates = ArrayList<AccessibilityNodeInfo>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isScrollable && n.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD.toInt() }) candidates += n
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).filter { it.packageName?.toString() == ctx.packageName }.forEach { walk(it) }
        val page = candidates.maxByOrNull { n -> Rect().also { n.getBoundsInScreen(it) }.let { it.width().toLong() * it.height() } } ?: return false
        return page.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
    }

    private fun wait(what: String, timeoutMs: Long = 45_000, scroll: Boolean = false, pred: (Node) -> Boolean): Node {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var last = emptyList<Node>()
        var tries = 0
        while (SystemClock.elapsedRealtime() < end) {
            last = dump()
            last.firstOrNull(pred)?.let { return it }
            if (scroll) { tries++; scrollForward(); SystemClock.sleep(900) } // espera a animação da rolagem acabar antes de ler a tela
            SystemClock.sleep(400)
        }
        quil.instrumentation.uiAutomation.takeScreenshot()?.let { bmp -> File(ctx.getExternalFilesDir(null), "sdk_falha.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
        throw AssertionError("Não achei: $what; vi: " + last.filter { it.text.isNotBlank() }.joinToString(" | ") { it.text.take(60) }.take(3000))
    }

    @After
    fun tearDown() {
        shell("wm size reset")
        quil.cleanUp()
    }

    @Test
    fun detailsShowsTheSdkReportOfARealInstalledApp() {
        val app = quil.install("SdkUi")
        shell("wm size 1080x7200") // tela alta: a página inteira cabe sem rolar; o tamanho original volta no tearDown
        ctx.getSharedPreferences("boas_vindas", android.content.Context.MODE_PRIVATE).edit().putInt("fechada", BuildConfig.VERSION_CODE).commit()
        shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard")
        val tv = ctx.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK) // a TV ignora o tamanho pedido: lá é preciso rolar
        ctx.startActivity(Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_ROUTE, "details/${app.id}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val screen = TestScreen(); screen.tap("Ferramentas e SDK")
        wait("título da seção", scroll = tv) { it.text == "SDK e migração" }
        wait("o que o app pede", scroll = tv) { it.text == "O app não diz (minQuil). Este é o Quil ${com.santiovox.quilproduction.runtime.BridgeMethods.SDK_VERSION}." }
        wait("funções em uso", scroll = tv) { it.text == "Funções do Quil em uso" }; wait("nenhuma função", scroll = tv) { it.text.startsWith("Nenhuma") }
        wait("limites da análise", scroll = tv) { it.text == "Não analisado: ver" }; screen.tap("Não analisado: ver"); screen.see("Esconder o que não foi analisado")
        assertTrue(app.id.isNotEmpty())
    }
}
