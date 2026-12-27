package com.santiovox.quilproduction

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.UiAutomation
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.santiovox.quilproduction.ui.WelcomePolicy
import com.santiovox.quilproduction.ui.WelcomeStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * V5 M-23 no aparelho, pela interface de verdade (árvore de acessibilidade + toques do sistema): o card aparece na tela
 * inicial, não tira o resto do caminho, sobrevive à rotação, fecha para a versão, não volta ao reabrir o Quil, e a Ajuda
 * mostra o mesmo conteúdo depois de fechado. A instalação de depuração é sempre uma ATUALIZAÇÃO, então o aparelho dá
 * "novidades"; o texto de "bem-vindo" (instalação nova) é coberto só pela política, na JVM.
 */
@RunWith(AndroidJUnit4::class)
class WelcomeFlowTest {
    private val quil = QuilHarness()
    private val ctx = quil.context
    private val ua get() = quil.instrumentation.uiAutomation
    private val versionCode = BuildConfig.VERSION_CODE

    private class Node(val text: String, val desc: String, val bounds: Rect)

    private fun shell(cmd: String): String {
        val pfd: ParcelFileDescriptor = ua.executeShellCommand(cmd)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { String(it.readBytes()) }
    }

    private fun dump(): List<Node> {
        val info = ua.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ua.serviceInfo = info
        }
        val out = ArrayList<Node>()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 60) return
            out += Node(n.text?.toString().orEmpty(), n.contentDescription?.toString().orEmpty(), Rect().also { n.getBoundsInScreen(it) })
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        val roots = runCatching { ua.fresh().windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(ua.fresh().rootInActiveWindow) }
        roots.filter { it.packageName?.toString() == ctx.packageName }.forEach { walk(it, 0) }
        return out
    }

    private fun waitNode(what: String, timeoutMs: Long = 20_000, pred: (Node) -> Boolean): Node {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        var last: List<Node> = emptyList()
        while (SystemClock.elapsedRealtime() < end) {
            last = dump()
            last.firstOrNull(pred)?.let { return it }
            SystemClock.sleep(400)
        }
        throw AssertionError("Não achei na tela: $what; vi: " + last.filter { it.text.isNotBlank() || it.desc.isNotBlank() }.joinToString(" | ") { "${it.text}/${it.desc}" }.take(900))
    }

    /** O mesmo, rolando o Início: numa tela baixa o cartão divide a altura com avisos e com "Continuar" e fica abaixo da dobra. */
    private fun reachNode(what: String, pred: (Node) -> Boolean): Node {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? = if (n == null) null else if (n.actionList.contains(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN)) n else (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        runCatching { return waitNode(what, 6_000, pred) }
        repeat(6) { find(ua.fresh().rootInActiveWindow)?.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.id); SystemClock.sleep(700); dump().firstOrNull(pred)?.let { return it } }
        return waitNode(what, 1_000, pred)
    }

    private fun waitGone(what: String, timeoutMs: Long = 10_000, pred: (Node) -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (dump().none(pred)) return
            SystemClock.sleep(400)
        }
        throw AssertionError("Ainda está na tela: $what")
    }

    private fun tap(n: Node) {
        shell("input tap ${n.bounds.centerX()} ${n.bounds.centerY()}")
    }

    private fun scrollMenu() {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isScrollable) return n
            return (0 until n.childCount).firstNotNullOfOrNull { find(n.getChild(it)) }
        }
        fun has(n: AccessibilityNodeInfo?, text: String): Boolean = n != null && (n.text?.toString() == text || (0 until n.childCount).any { has(n.getChild(it), text) })
        repeat(4) {
            if (dump().any { it.text == "Ajuda e novidades" }) return
            find(ua.fresh().windows.mapNotNull { it.root }.firstOrNull { has(it, "Processos e Execução") || has(it, "Telas iniciais") })
                ?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            SystemClock.sleep(600)
        }
    }

    private fun launchHome() {
        ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    }

    /** O botão de importar da tela inicial: o "Importar" (flutuante, ou na barra em tela larga) ou, sem apps, o "Importar um app" do estado vazio. */
    private fun isImport(n: Node) = n.desc == "Importar" || n.text == "Importar" || n.text == "Importar um app"

    private fun cardTitle(n: Node) = n.text.startsWith("Novidades do Quil") || n.text.startsWith("Bem-vindo ao")

    @Before
    fun setUp() {
        ctx.getSharedPreferences("boas_vindas", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        shell("input keyevent KEYCODE_WAKEUP")
        shell("wm dismiss-keyguard")
    }

    @After
    fun tearDown() {
        ua.setRotation(UiAutomation.ROTATION_UNFREEZE)
        ctx.getSharedPreferences("boas_vindas", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        quil.cleanUp()
    }

    @Test
    fun cardAppearsOnHomeStaysOutOfTheWayAndSurvivesRotationUntilDismissed() {
        // instalação limpa (primeira instalação == última atualização) dá "Bem-vindo"; o `installDebug` do Gradle é uma ATUALIZAÇÃO e dá "Novidades"
        val fresh = WelcomeStore.freshInstall(ctx)
        val expected = if (fresh) WelcomePolicy.Kind.FIRST_RUN else WelcomePolicy.Kind.WHATS_NEW
        assertEquals(expected, WelcomeStore.kind(ctx))
        launchHome()
        val title = reachNode("título do card") { cardTitle(it) }
        assertTrue(title.text, title.text.contains(BuildConfig.VERSION_NAME.substringBefore("-")))
        assertTrue("o título tem de combinar com o tipo de instalação ($fresh): ${title.text}", title.text.startsWith(if (fresh) "Bem-vindo ao" else "Novidades do Quil"))
        if (fresh) waitNode("botão Importar um app do card") { it.text == "Importar um app" }
        android.util.Log.i("QuilTeste", "boas-vindas: instalacaoLimpa=$fresh título='${title.text}'")
        // o resto da tela inicial continua ali e utilizável: o card não é uma janela por cima nem uma tela no caminho
        waitNode("botão Importar") { isImport(it) }
        reachNode("Ajustes no card") { it.text == "Ajustes" }

        // rotação: nada em memória a perder, o card continua e o Importar também
        ua.setRotation(UiAutomation.ROTATION_FREEZE_90)
        reachNode("card depois de girar") { cardTitle(it) }
        waitNode("Importar depois de girar") { isImport(it) }
        ua.setRotation(UiAutomation.ROTATION_FREEZE_0)
        reachNode("card ao voltar") { cardTitle(it) }

        // outra tela do Quil aberta por cima (app, widget, notificação) NÃO mostra o card
        val app = quil.install("SemCard")
        quil.open(app)
        waitGone("card dentro do app") { cardTitle(it) }

        // fechar vale para esta versão e persiste
        launchHome()
        tap(reachNode("Fechar") { it.desc == "Fechar" })
        waitGone("card depois de fechar") { cardTitle(it) }
        assertEquals(versionCode, WelcomeStore(ctx).dismissedVersionCode())
        assertEquals(WelcomePolicy.Kind.NONE, WelcomeStore.kind(ctx))

        // reabrir o Quil (processo novo da atividade) e girar: continua fechado
        launchHome()
        waitNode("tela inicial") { it.text == "Quil Production" }
        ua.setRotation(UiAutomation.ROTATION_FREEZE_90)
        waitNode("tela inicial girada") { it.text == "Quil Production" }
        SystemClock.sleep(1500) // dá tempo de um card indevido aparecer
        assertFalse("o card voltou", dump().any { cardTitle(it) })
        ua.setRotation(UiAutomation.ROTATION_UNFREEZE)
    }

    @Test
    fun helpShowsTheSameContentAfterTheCardWasDismissedAndNewVersionReopensTheCard() {
        WelcomeStore(ctx).dismiss(versionCode)
        launchHome()
        waitNode("tela inicial") { isImport(it) }
        assertFalse(dump().any { cardTitle(it) })
        // ⋮ > Ajuda e novidades
        tap(waitNode("menu") { it.desc == "Mais opções" })
        waitNode("menu aberto") { it.text == "Nova pasta" }
        if (dump().none { it.text == "Ajuda e novidades" }) scrollMenu() // tela baixa (TV, paisagem): o menu rola
        tap(waitNode("item Ajuda e novidades") { it.text == "Ajuda e novidades" })
        waitNode("título da Ajuda") { it.text == "Ajuda e novidades" && it.bounds.top < 400 }
        waitNode("novidades da versão") { it.text.startsWith("O que há de novo na ${BuildConfig.VERSION_NAME.substringBefore("-")}") }
        waitNode("recurso: importar") { it.text == "Importar um app" }

        // uma versão mais nova que a fechada reabre o card (uma vez)
        WelcomeStore(ctx).dismiss(versionCode - 1)
        launchHome()
        reachNode("card da versão nova") { cardTitle(it) }
        // ver tudo leva à Ajuda
        tap(reachNode("Ver tudo") { it.text == "Ver tudo" })
        waitNode("Ajuda aberta pelo card") { it.text.startsWith("O que há de novo na") }
    }
}
