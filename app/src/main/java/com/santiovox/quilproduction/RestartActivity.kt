package com.santiovox.quilproduction

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Process

/**
 * Reinicia o Quil: vive num processo só dela, encerra os outros e abre o destino. Um alarme não serve: com targetSdk 36 o Android 16 recusa
 * a abertura ("Background activity launch blocked", medido em 22/12/2026) e o Quil só voltava quando o sistema recriava a tela que sobrou.
 */
class RestartActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val me = Process.myPid()
        getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.filter { it.uid == Process.myUid() && it.pid != me }
            ?.forEach { Process.killProcess(it.pid) }
        val appId = intent.getStringExtra(EXTRA_APP)
        val target = if (appId != null) RunnerActivity.intent(this, appId) else Intent(this, MainActivity::class.java)
        startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
        Runtime.getRuntime().exit(0)
    }

    companion object {
        const val PROCESS_SUFFIX = ":reinicio"
        private const val EXTRA_APP = "appId"

        /** Chame com uma tela do Quil à vista. [appId]: volta direto neste app; sem ele, volta na Central. */
        fun restart(c: Context, appId: String? = null) {
            c.startActivity(Intent(c, RestartActivity::class.java).putExtra(EXTRA_APP, appId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
