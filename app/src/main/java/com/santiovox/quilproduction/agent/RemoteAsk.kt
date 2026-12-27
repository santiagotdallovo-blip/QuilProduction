package com.santiovox.quilproduction.agent

import android.app.ActivityManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.santiovox.quilproduction.AskActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.nexus.Choice
import com.santiovox.quilproduction.nexus.ChoiceRequest
import com.santiovox.quilproduction.ui.ToolChoiceRequest
import com.santiovox.quilproduction.window.ControllerPrefs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * O sim de quem está com o aparelho, para um pedido que chegou de fora. Uma pergunta por vez, na frente do que estiver aberto; com o Quil atrás de
 * outro app, uma notificação leva até ela. Sem resposta em dois minutos vale "não".
 */
object RemoteAsk {
    class Question(val who: String, val title: String, val text: String, val yes: String, /** Em vez de sim ou não: qual app atende. */ val choice: ToolChoiceRequest? = null, val answer: CompletableDeferred<Boolean> = CompletableDeferred())

    const val WAIT_MS = 120_000L
    private const val CHANNEL = "quil_pedidos"
    private const val NOTICE = 0x51AC
    private val turn = Mutex()
    val current = MutableStateFlow<Question?>(null)

    suspend fun confirm(c: Context, who: String, title: String, text: String, yes: String = "Permitir"): Boolean = Question(who, title, text, yes).let { q -> ask(c, q) { q.answer.await() } }

    suspend fun choose(c: Context, who: String, req: ChoiceRequest): Choice? = ToolChoiceRequest(req, CompletableDeferred()).let { r -> ask(c, Question(who, "usar «${req.toolId}»", "", "", r)) { Answer(r.answer.await()) }.choice }

    private class Answer(val choice: Choice?)

    private suspend fun <T : Any> ask(c: Context, q: Question, answer: suspend () -> T): T = turn.withLock {
        val nm = c.getSystemService(NotificationManager::class.java); current.value = q
        try {
            show(c, q, nm)
            withTimeoutOrNull(WAIT_MS) { answer() } ?: throw AgentException("no_answer", "Ninguém respondeu no aparelho em ${WAIT_MS / 60_000} minutos.")
        } finally { current.value = null; nm.cancel(NOTICE) }
    }

    /** Há uma tela do Quil à frente, neste processo ou no selado (onde rodam os apps sem rede)? */
    private fun inFront(c: Context) = ControllerPrefs.quilOnTop || c.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty().any { it.uid == Process.myUid() && it.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND }

    private fun show(c: Context, q: Question, nm: NotificationManager) {
        val i = Intent(c, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        if (inFront(c) || Settings.canDrawOverlays(c)) { if (runCatching { c.startActivity(i) }.isSuccess) return }
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Pedidos de fora", NotificationManager.IMPORTANCE_HIGH).apply { description = "Um programa que você autorizou quer fazer algo que precisa do seu sim." })
        if (!nm.areNotificationsEnabled() || nm.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) throw AgentException("no_screen", "O pedido precisa do sim da pessoa, mas o Quil não está à frente e as notificações dele estão desligadas. Abra o Quil no aparelho e peça de novo.")
        nm.notify(NOTICE, NotificationCompat.Builder(c, CHANNEL).setSmallIcon(R.drawable.ic_stat_quil).setContentTitle("${q.who}: ${q.title}").setContentText("Toque para ver e responder.").setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setTimeoutAfter(WAIT_MS).setContentIntent(PendingIntent.getActivity(c, NOTICE, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }
}
