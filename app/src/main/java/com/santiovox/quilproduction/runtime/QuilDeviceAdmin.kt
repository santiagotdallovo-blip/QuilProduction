package com.santiovox.quilproduction.runtime

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Administrador do aparelho com UMA política: bloquear a tela (`res/xml/quil_device_admin.xml`, `<force-lock/>`). O
 * usuário ativa na tela do Android; o Quil nunca ativa sozinho. Sem apagar dados, sem senha, sem câmera.
 */
class QuilDeviceAdmin : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence =
        "Os apps do Quil com a permissão \"Bloquear a tela\" deixarão de bloquear o aparelho."
}

/** `Quil.lockscreen.lock()`: o pedido de bloqueio de verdade (DevicePolicyManager.lockNow). */
object ScreenLock {
    fun component(c: Context) = ComponentName(c, QuilDeviceAdmin::class.java)

    /** Este aparelho tem administradores (TVs e alguns relógios não têm a tela para ativar). */
    fun supported(c: Context) = c.packageManager.hasSystemFeature(PackageManager.FEATURE_DEVICE_ADMIN)

    fun active(c: Context): Boolean =
        runCatching { c.getSystemService(DevicePolicyManager::class.java).isAdminActive(component(c)) }.getOrDefault(false)

    /** A tela do Android que pede a ativação (mostra a única política). */
    fun activationIntent(c: Context): Intent = Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
        .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(c))
        .putExtra(
            DevicePolicyManager.EXTRA_ADD_EXPLANATION,
            "Só para os apps do Quil com a permissão \"Bloquear a tela\" poderem apagar e bloquear a tela, como o botão liga/desliga. " +
                "O Quil não apaga dados nem muda a senha. Você desativa na Central de permissões do Quil.",
        )

    fun lockNow(c: Context) = c.getSystemService(DevicePolicyManager::class.java).lockNow()

    /** O próprio Quil deixa de ser administrador (sem isso, o Android não deixa desinstalar sem desativar antes). */
    fun deactivate(c: Context) {
        if (active(c)) c.getSystemService(DevicePolicyManager::class.java).removeActiveAdmin(component(c))
    }
}
