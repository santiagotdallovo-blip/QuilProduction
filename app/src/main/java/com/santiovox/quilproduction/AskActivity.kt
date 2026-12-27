package com.santiovox.quilproduction

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.santiovox.quilproduction.agent.RemoteAsk
import com.santiovox.quilproduction.ui.AlertDialog
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.ui.ToolChoiceDialog
import com.santiovox.quilproduction.ui.deliberate
import com.santiovox.quilproduction.ui.firstFocus
import com.santiovox.quilproduction.ui.rememberDeliberate
import com.santiovox.quilproduction.window.GamepadKeys
import kotlinx.coroutines.launch

/** A pergunta de um programa ligado por MCP ([RemoteAsk]). Fecha sozinha quando respondida, cancelada do outro lado ou vencida. */
class AskActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT); enableEdgeToEdge(clear, clear)
        // fora do Compose: com esta tela já coberta pelo app que a resposta abriu, o Compose para, e ela só se fecharia quando a próxima pergunta a trouxesse de volta
        lifecycleScope.launch { RemoteAsk.current.collect { if (it == null) finish() } }
        setContent {
            val now by RemoteAsk.current.collectAsState()
            QuilTheme {
                val q = now
                if (q == null) Unit
                else if (q.choice != null) ToolChoiceDialog(q.choice)
                else {
                    val sure = rememberDeliberate(q)
                    AlertDialog(
                        onDismissRequest = { q.answer.complete(false) },
                        title = { Text(q.title) },
                        text = { Column(Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState())) { Text(q.text) } },
                        confirmButton = { TextButton({ sure { q.answer.complete(true) } }, Modifier.deliberate(sure)) { Text(q.yes) } },
                        dismissButton = { TextButton({ q.answer.complete(false) }, Modifier.firstFocus(q)) { Text("Não permitir") } },
                    )
                }
            }
        }
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }
}
