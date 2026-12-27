package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.view.WindowManager
import androidx.activity.ComponentDialog
import androidx.compose.ui.platform.ComposeView
import androidx.core.view.WindowCompat
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.ui.FeedbackForm
import com.santiovox.quilproduction.ui.QuilTheme
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Formulário nativo de feedback (o mesmo no app em execução e nas telas do Quil). Quem escreve é o usuário: o app só
 * sugere o texto inicial. Devolve null se o usuário cancelar.
 */
object FeedbackDialog {
    /** [canCapture]: oferece anexar a captura da tela do app (desmarcado: só com o consentimento do usuário). */
    suspend fun show(activity: Activity, appName: String, prefill: FeedbackInput = FeedbackInput(), canCapture: Boolean = false): FeedbackInput? =
        suspendCancellableCoroutine { cont ->
            val dialog = ComponentDialog(activity, com.santiovox.quilproduction.R.style.Theme_Quil_Folha); var answer: FeedbackInput? = null
            dialog.window?.apply {
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT); setDimAmount(0.55f); WindowCompat.setDecorFitsSystemWindows(this, false)
                setTitle("Feedback para «$appName»") // o leitor de tela diz o nome da janela
            }
            dialog.setContentView(ComposeView(activity).apply {
                // sobre um app, escuro como os outros diálogos dele; nas telas do Quil, o tema escolhido
                setContent { QuilTheme(over = activity is RunnerActivity) { FeedbackForm(appName, prefill, canCapture, { dialog.dismiss() }) { answer = it; dialog.dismiss() } } }
            })
            val guide = com.santiovox.quilproduction.window.GuideGesture.over(activity); dialog.setOnKeyListener { _, _, e -> guide?.onKey(e) == true }
            dialog.setOnDismissListener { if (cont.isActive) cont.resume(answer) }
            cont.invokeOnCancellation { activity.runOnUiThread { dialog.dismiss() } }
            dialog.show()
        }
}
