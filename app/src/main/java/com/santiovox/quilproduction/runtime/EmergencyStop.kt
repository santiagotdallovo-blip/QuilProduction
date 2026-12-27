package com.santiovox.quilproduction.runtime

import android.app.ActivityManager
import android.content.Context
import com.santiovox.quilproduction.RunnerActivity
import com.santiovox.quilproduction.container
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Parada de emergência (V5 AD-24): encerra na hora tudo que um app tem em andamento, sem pedir licença a ele e sem apagar nada. A ordem importa: primeiro
 * os programas (que podem estar gravando ou usando a rede), depois o que os mantém vivos, por último a janela.
 */
object EmergencyStop {
    /** Quantos programas foram encerrados. */
    suspend fun stop(c: Context, appId: String): Int = withContext(Dispatchers.IO) {
        var n = 0
        fun step(f: () -> Unit) { runCatching(f) }
        step { n += ProcessRegistry.killApp(appId) }
        step { n += TermuxInternal.stopApp(appId) }
        step { TouchRunner.stopApp(appId, "stopped") }
        step { ScreenRecordService.stopForApp(appId, "stopped") }
        step { VpnController.downAsync(c, appId) }
        step { VoiceQueue.stop(appId) }
        step { OverlayController.closeApp(c, appId) }
        step { c.container.keeper.releaseApp(appId) }
        withContext(Dispatchers.Main) {
            c.getSystemService(ActivityManager::class.java).appTasks.filter { runCatching { it.taskInfo?.baseIntent?.data?.toString() }.getOrNull() == "quil://app/$appId" }.forEach { it.finishAndRemoveTask() }
        }
        // a página ainda pode ter pedido algo enquanto fechava: confere e passa outra vez
        val end = android.os.SystemClock.elapsedRealtime() + 4_000
        while (RunnerActivity.isLive(appId) && android.os.SystemClock.elapsedRealtime() < end) delay(50)
        step { n += ProcessRegistry.killApp(appId) }; step { n += TermuxInternal.stopApp(appId) }; step { c.container.keeper.releaseApp(appId) }
        c.container.audit.log(appId, "emergencia", "parada pela pessoa: $n programas encerrados")
        n
    }
}
