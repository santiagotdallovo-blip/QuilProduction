package com.santiovox.quilproduction.runtime

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.RunnerActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * O texto da página de um app aberto, esteja ele no processo principal ou no selado (apps sem rede). O pedido entre os dois processos é um aviso interno
 * do Android, que só o próprio Quil envia e recebe.
 */
object PageText {
    private const val MAX = 200_000

    private fun action(c: Context) = c.packageName + ".LER_PAGINA"

    /** No processo selado, ao nascer: responde ao principal. */
    fun answerHere(c: Context) {
        ContextCompat.registerReceiver(c, object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) {
                val id = i.getStringExtra("app") ?: return; if (!RunnerActivity.isLive(id)) return
                val r = goAsync()
                CoroutineScope(Dispatchers.Main).launch {
                    try { withTimeoutOrNull(4_000) { RunnerActivity.pageText(id) }?.let { r.setResult(Activity.RESULT_OK, it.take(MAX), null) } } finally { r.finish() }
                }
            }
        }, IntentFilter(action(c)), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** null = o app não está aberto, ou a página ainda não respondeu. */
    suspend fun of(c: Context, appId: String): String? = withContext(Dispatchers.Main) {
        if (RunnerActivity.isLive(appId)) return@withContext RunnerActivity.pageText(appId)
        val got = CompletableDeferred<String?>()
        c.applicationContext.sendOrderedBroadcast(Intent(action(c)).setPackage(c.packageName).addFlags(Intent.FLAG_RECEIVER_FOREGROUND).putExtra("app", appId), null, object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) { got.complete(if (resultCode == Activity.RESULT_OK) resultData else null) }
        }, null, Activity.RESULT_CANCELED, null, null)
        withTimeoutOrNull(5_000) { got.await() }
    }
}
