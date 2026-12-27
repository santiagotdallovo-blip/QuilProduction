package com.santiovox.quilproduction

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppPlace
import com.santiovox.quilproduction.ui.CentralActions
import com.santiovox.quilproduction.ui.ControlCenter
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.window.DesktopMode
import com.santiovox.quilproduction.window.GamepadKeys
import com.santiovox.quilproduction.window.GuideGesture

/**
 * Central do Quil (V5 M-03 e AD-06): abre por cima do app com o botão Xbox/Guia, Select + Start, a alça da borda ou o bloco das configurações rápidas.
 * Fundo translúcido: o app continua atrás, pausado, e B (ou o botão Xbox de novo) volta exatamente para ele.
 */
class HubActivity : ComponentActivity() {
    private val guide = GuideGesture { finish() }
    private var from by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT); enableEdgeToEdge(clear, clear)
        from = intent.getStringExtra(EXTRA_FROM)
        val act = CentralActions(close = ::finish, open = { id ->
            // aberto pela Central, o app ocupa a tela inteira também no DeX (a pessoa pode mudar isso em Ajustes > Controle)
            startActivity(RunnerActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(DesktopMode.EXTRA_FULL, true), if (DesktopMode.wants(this, game = false, central = true)) DesktopMode.options() else null); finish()
        }, quil = { route ->
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (route != null) putExtra(MainActivity.EXTRA_ROUTE, route) }); finish()
        })
        setContent { QuilTheme(central = true) { ControlCenter(from, act) } }
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); from = intent.getStringExtra(EXTRA_FROM) }

    @android.annotation.SuppressLint("RestrictedApi") // Activity.dispatchKeyEvent é público; a restrição é da sobrescrita do androidx
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = guide.onKey(event) || GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }

    companion object {
        private const val EXTRA_FROM = "from"
        fun intent(c: Context, fromApp: String? = null): Intent = Intent(c, HubActivity::class.java).putExtra(EXTRA_FROM, fromApp).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        fun open(c: Context, fromApp: String? = null) { runCatching { c.startActivity(intent(c, fromApp)) } }
    }
}

/** As fileiras da Central, na ordem em que aparecem. Pura (testada na JVM). */
internal fun hubRows(apps: List<AppEntity>, places: List<AppPlace>, from: String?): List<Pair<String, List<AppEntity>>> {
    val favorite = places.filter { it.favorite }.map { it.appId }.toSet()
    val recent = apps.filter { it.lastOpenedAt != null && it.id != from }.sortedByDescending { it.lastOpenedAt }.take(12)
    return listOf("Continuar" to recent, "Favoritos" to apps.filter { it.id in favorite }, "Todos os apps" to apps.sortedBy { it.name.lowercase() }).filter { it.second.isNotEmpty() }
}
