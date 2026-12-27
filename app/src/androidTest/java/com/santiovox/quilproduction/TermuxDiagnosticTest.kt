package com.santiovox.quilproduction

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.santiovox.quilproduction.runtime.LinuxBase
import com.santiovox.quilproduction.runtime.LinuxDistro
import com.santiovox.quilproduction.runtime.TermuxInternal
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Diagnóstico manual (não faz asserções): instala o Linux do Quil num id fixo, deixa a árvore no lugar para inspeção
 * por `adb shell run-as` e registra a saída de alguns programas no logcat (etiqueta TermuxDiag). Rodar só de propósito:
 * `-e class com.santiovox.quilproduction.TermuxDiagnosticTest`.
 */
@RunWith(AndroidJUnit4::class)
class TermuxDiagnosticTest {
    @Test
    fun diagnostico() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "tdiagnosticoaaaa"
        val args = InstrumentationRegistry.getArguments()
        val script = args.getString("script64")?.let { String(android.util.Base64.decode(it, android.util.Base64.DEFAULT)) }
            ?: args.getString("script")
            ?: "grep --version | head -n 1; echo abc | grep b; echo \"grep=\$?\"; echo abc | grep -F b; echo \"grepF=\$?\"; " +
            "sed --version | head -n 1; awk --version | head -n 1; ls --version | head -n 1; echo fim"
        val network = args.getString("network") == "true"
        TermuxInternal.flagsOverride = args.getString("flags")?.toIntOrNull()
        val times = args.getString("times")?.toIntOrNull() ?: 1
        runBlocking {
            TermuxInternal.ensureInstalled(ctx, id)
            repeat(times) { n ->
                val r = TermuxInternal.runCapture(
                    ctx, id, listOf("/bin/bash", "-c", script), LinuxDistro.HOME, emptyMap(), network, null, 600_000, "diag", distro = LinuxBase.NAME,
                )
                Log.i("TermuxDiag", "[$n] rede=$network código ${r.code}\n--- saída ---\n${String(r.stdout)}\n--- erro ---\n${String(r.stderr)}")
            }
        }
    }
}
