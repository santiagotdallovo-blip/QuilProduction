package com.santiovox.quilproduction

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V5 §06 — independência do app Termux, conferida no código-fonte (o teste roda com a pasta do módulo `app/`).
 * Sem `<queries>` para `com.termux` o Android 11+ nem deixa o Quil saber se o Termux está instalado; sem a permissão
 * RUN_COMMAND, o Quil não consegue pedir nada a ele. Se alguém religar esse caminho, este teste falha.
 */
class TermuxIndependenceTest {
    private val main = File("src/main")

    @Test
    fun manifestHasNoTermuxPermissionQueryOrReceiver() {
        val manifest = File(main, "AndroidManifest.xml").readText()
        assertTrue("manifesto cita com.termux", "com.termux" !in manifest)
        assertTrue("manifesto pede RUN_COMMAND", "RUN_COMMAND" !in manifest)
        assertTrue("receptor de resultados do Termux", "TermuxResultReceiver" !in manifest)
    }

    @Test
    fun sourceNeverCallsTheTermuxApp() {
        val forbidden = listOf(
            "com.termux.RUN_COMMAND", "RunCommandService", "com.termux.permission", "termux.properties",
            "getLaunchIntentForPackage(\"com.termux\"", "getPackageInfo(\"com.termux\"", "com.termux.api", "com.termux.tasker",
        )
        val hits = main.walkTopDown()
            .filter { it.isFile && it.extension in setOf("kt", "java", "js", "xml") && "assets${File.separator}linux" !in it.path }
            .filter { it.name != "typescript.js" }
            .flatMap { f -> f.readText().let { text -> forbidden.filter { it in text }.map { "${f.path}: $it" } } }
            .toList()
        assertTrue("o Quil ainda fala com o app Termux:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    /** V5 §09: só a tela Ajustes liga o modo de código confiável; nenhum método da ponte, runtime ou agente. */
    @Test
    fun trustedModeIsOnlyTurnedOnByTheSettingsScreen() {
        val allowed = setOf("TrustedMode.kt", "SettingsScreen.kt")
        val callers = File(main, "java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowed && "TrustedMode.setEnabledByUser" in it.readText() }
            .map { it.path }.toList()
        assertTrue("só Ajustes pode ligar o modo de código confiável: $callers", callers.isEmpty())
        val js = File(main, "assets/sdk").walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText() } + File(main, "assets/quil-sdk.js").readText()
        assertTrue("o SDK não pode ter método que ligue o modo", "trusted.enable" !in js && "trustedMode.set" !in js)
    }

    /** Os programas da Alpine para x86_64 só abrem com páginas de 4 KB; nos outros processadores (e em ARM64 com 16 KB) nada muda. */
    @Test
    fun alpineIsAbsentOnlyOnX64WithBigPages() {
        val fits = { abi: String?, kb: Long -> com.santiovox.quilproduction.runtime.LinuxBase.fits(abi, kb * 1024) }
        assertTrue(fits("x86_64", 4) && fits("arm64-v8a", 4) && fits("arm64-v8a", 16) && fits("armeabi-v7a", 4) && fits("x86", 4))
        assertTrue("x86_64 com 16 KB não carrega os programas da Alpine", !fits("x86_64", 16))
    }

    /** O WebView anterior ao 125 cai sozinho em x86_64 com páginas de 16 KB: ali, e só ali, os apps abrem no GeckoView. */
    @Test
    fun aWebViewThatFallsAloneIsNotUsed() {
        val falls = { version: String?, abi: String, kb: Long -> com.santiovox.quilproduction.runtime.WebViewFactory.fallsAlone(version, abi, kb * 1024) }
        assertTrue(falls("124.0.6367.219", "x86_64", 16)); assertTrue(falls(null, "x86_64", 16))
        assertFalse(falls("125.0.6422.3", "x86_64", 16)); assertFalse(falls("145.0.7632.5", "x86_64", 16))
        assertFalse(falls("124.0.6367.219", "x86_64", 4)); assertFalse(falls("124.0.6367.219", "arm64-v8a", 16)); assertFalse(falls("69.0.3497.100", "x86", 4))
    }
}
