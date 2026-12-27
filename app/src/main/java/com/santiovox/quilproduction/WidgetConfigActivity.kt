package com.santiovox.quilproduction

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.santiovox.quilproduction.runtime.WidgetStore
import com.santiovox.quilproduction.ui.QuilTheme
import com.santiovox.quilproduction.ui.WidgetConfigScreen

/** Aberta pela tela inicial ao pôr (ou reconfigurar) um widget do Quil. Exportada: o id que chega só vale se for de um widget do Quil. */
class WidgetConfigActivity : ComponentActivity() {
    private val guide = com.santiovox.quilproduction.window.GuideGesture { HubActivity.open(this) }

    @android.annotation.SuppressLint("RestrictedApi") // Activity.dispatchKeyEvent é público; a restrição é da sobrescrita do androidx
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean =
        guide.onKey(event) || com.santiovox.quilproduction.window.GamepadKeys.dispatch(this, event) { super.dispatchKeyEvent(it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)) // o QuilTheme acerta os ícones quando o tema é claro
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        val result = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
        setResult(RESULT_CANCELED, result)
        val ours = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.packageName == packageName
        if (!ours) return finish()
        setContent { QuilTheme { WidgetConfigScreen(id, onDone = { setResult(RESULT_OK, result); finish() }, onCancel = { finish() }) } }
        WidgetStore.render(this, id)
    }

    companion object {
        fun intent(c: Context, widget: Int): Intent = Intent(c, WidgetConfigActivity::class.java).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
