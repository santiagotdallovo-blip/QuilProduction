package com.santiovox.quilproduction.runtime

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference

/**
 * Serviço de acessibilidade MÍNIMO do Quil (V5 §26/§27), só para bloquear a tela como o botão liga/desliga.
 *
 * Por quê (K15, medido no Android 17): o bloqueio pelo administrador do aparelho (`lockNow`) marca
 * `strongAuthRequired=0x2` e a digital deixa de desbloquear até o PIN; o bloqueio do botão liga/desliga e
 * `GLOBAL_ACTION_LOCK_SCREEN` não exigem o PIN. Este serviço não recebe eventos, não lê o conteúdo das janelas
 * (`canRetrieveWindowContent=false`) e não executa nada além de [lock]. Só o usuário o liga, na tela de acessibilidade
 * do Android; o Quil pode desligá-lo sozinho ([turnOff]).
 */
class QuilAccessibilityService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = WeakReference(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        super.onDestroy()
    }

    companion object {
        @Volatile
        internal var instance: WeakReference<QuilAccessibilityService>? = null
    }
}

object AccessibilityLock {
    /** GLOBAL_ACTION_LOCK_SCREEN existe a partir do Android 9. */
    fun supported(): Boolean = Build.VERSION.SDK_INT >= 28

    fun component(c: Context) = ComponentName(c, QuilAccessibilityService::class.java)

    /** Ligado pelo usuário nas configurações de acessibilidade (e conectado). */
    fun active(c: Context): Boolean {
        val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        val me = component(c)
        val listed = enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        return listed && QuilAccessibilityService.instance?.get() != null
    }

    fun settingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    /** Bloqueia como o botão liga/desliga. false se o serviço não está ligado. */
    fun lock(): Boolean {
        if (!supported()) return false
        val s = QuilAccessibilityService.instance?.get() ?: return false
        return s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    }

    fun turnOff() {
        QuilAccessibilityService.instance?.get()?.disableSelf()
    }
}
