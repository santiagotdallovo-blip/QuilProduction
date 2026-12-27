package com.santiovox.quilproduction

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.santiovox.quilproduction.runtime.Morph
import com.santiovox.quilproduction.runtime.VirtualHost
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * O app escolhido como interface do Quil ([Morph]). Durante a experiência, uma faixa nativa conta o tempo e pergunta; depois, um vigia
 * devolve a interface original se a página não ficar pronta, cair ou for removida.
 */
class ShellActivity : RunnerActivity() {
    override val isHome: Boolean = true
    private var current: String? = null
    private var trial by mutableStateOf(false)
    private var isReady by mutableStateOf(false)
    private var left = false

    override fun resolveAppId(intent: Intent?): String? = Morph.effective(this)?.takeIf { VirtualHost.isValidId(it) }.also { if (current == null) { current = it; trial = it != null && Morph.trial() == it } }

    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        // permissão retirada ou app removido com a interface na tela: sai agora, sem esperar a pessoa mexer. Trocar por outra é assunto de quem abriu a outra.
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { Morph.changes.collect { if (current != null && current != Morph.active(this@ShellActivity) && current != Morph.trial()) leave() } } }
    }

    override fun onNoApp() = leave()

    override fun onStart() {
        super.onStart()
        // a interface mudou enquanto esta tela estava atrás (restaurada, removida ou trocada)
        if (current != Morph.effective(this)) { leave(); return }
        if (!isReady) lifecycleScope.launch { delay(Morph.READY_MS); if (!isReady) fail("ela não respondeu em ${Morph.READY_MS / 1000} segundos") }
    }

    fun ready() { isReady = true }

    fun fail(why: String) {
        if (left) return
        lifecycleScope.launch {
            val app = current?.let { container.repository.get(it) }
            if (left) return@launch
            current?.let { Morph.failed(this@ShellActivity, it, app?.name.orEmpty(), why) }
            leave()
        }
    }

    private fun leave() {
        if (left) return
        left = true
        if (Morph.trial() == current) Morph.cancelTrial()
        finish()
        // volta para a de antes: outra interface em uso, a que começou a ser experimentada, ou a original
        startActivity(if (Morph.effective(this) != null) Morph.shell(this) else Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (current != Morph.effective(this)) leave()
    }

    override fun onMainFrameError(description: String) { super.onMainFrameError(description); fail("ela não abriu ($description)") }

    override fun onRenderProcessGone(crashed: Boolean) { super.onRenderProcessGone(crashed); if (crashed) fail("a página dela travou") }

    @Composable
    override fun Cover() { if (trial) TrialBar() }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun TrialBar() {
        var seconds by remember { mutableIntStateOf(Morph.TRIAL_SECONDS) }
        // só conta com a interface na tela: quem foi experimentar o Importar não perde a vez
        LaunchedEffect(isReady) {
            if (isReady) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (trial && seconds > 0) { delay(1_000); seconds-- }; if (trial && seconds <= 0) leave() }
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp), contentAlignment = Alignment.BottomCenter) {
            Surface(shape = MaterialTheme.shapes.large, tonalElevation = 6.dp, shadowElevation = 8.dp, modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Usar esta interface no Quil?", style = MaterialTheme.typography.titleMedium)
                    Text(if (isReady) "Sem resposta, a de antes volta em $seconds s." else "Abrindo…", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { if (seconds % 10 == 0) liveRegion = LiveRegionMode.Polite })
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(enabled = isReady, onClick = { current?.let { id -> lifecycleScope.launch { container.repository.get(id)?.let { Morph.keep(this@ShellActivity, it); trial = false } } } }) { Text("Usar esta") }
                        OutlinedButton(onClick = { leave() }) { Text("Voltar à de antes") }
                    }
                }
            }
        }
    }
}
