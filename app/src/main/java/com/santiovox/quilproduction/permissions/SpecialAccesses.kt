package com.santiovox.quilproduction.permissions

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import com.santiovox.quilproduction.runtime.QuilNotificationListener
import com.santiovox.quilproduction.runtime.AccessibilityLock
import com.santiovox.quilproduction.runtime.ScreenLock

/**
 * Acessos especiais do Android dados ao QUIL (a primeira camada da Central de permissões). O usuário os liga numa tela de
 * Configurações; nenhum é concedido sozinho. Cada um só é usado por recursos que exigem também a permissão do Quil
 * correspondente para o app (a segunda camada).
 */
object SpecialAccesses {
    class Info(val kind: SpecialAccess, val id: String, val title: String, val purpose: String, val minSdk: Int = 26)

    val all = listOf(
        Info(SpecialAccess.ALL_FILES, "allFiles", "Acesso a todos os arquivos", "Apps com \"Todos os arquivos do aparelho\" (storage.all).", 30),
        Info(SpecialAccess.OVERLAY, "overlay", "Exibir sobre outros apps", "Janela flutuante dos apps (overlay)."),
        Info(SpecialAccess.NOTIFICATION_LISTENER, "notificationListener", "Acesso a notificações",
            "Ler notificações de outros apps (notifications.read) e controlar a mídia que está tocando (controlcenter)."),
        Info(SpecialAccess.USAGE_STATS, "usageStats", "Acesso ao uso", "Apps usados recentemente e tempo de uso (apps.usage)."),
        Info(SpecialAccess.WRITE_SETTINGS, "writeSettings", "Alterar configurações do sistema", "Brilho da tela pela central de controle (controlcenter)."),
        Info(SpecialAccess.DND, "dnd", "Acesso a \"Não perturbe\"", "Ligar e desligar o Não Perturbe pela central de controle (controlcenter)."),
        Info(SpecialAccess.BATTERY, "battery", "Sem otimização de bateria",
            "Apps em segundo plano, servidores e o Linux nativo param menos (o Android economiza menos bateria com o Quil)."),
        Info(SpecialAccess.EXACT_ALARM, "exactAlarm", "Alarmes e lembretes exatos", "Agendamentos na hora certa (schedule).", 31),
        Info(SpecialAccess.DEVICE_ADMIN, "deviceAdmin", "Administrador do aparelho (só bloquear a tela)",
            "Bloquear a tela na hora (lockscreen.lock). Única política pedida: bloquear; o Quil não apaga dados nem muda a senha. " +
                "Enquanto ligado, desinstalar o Quil exige desligar antes (o Android oferece). Depois deste bloqueio o Android " +
                "pede o PIN ou a senha (a digital só volta a valer depois; medido)."),
        Info(SpecialAccess.ACCESSIBILITY_LOCK, "accessibilityLock", "Acessibilidade (só bloquear a tela)",
            "Bloquear a tela como o botão liga/desliga (lockscreen.lock), sem forçar o PIN. O serviço do Quil não recebe eventos " +
                "nem lê a tela.", 28),
        Info(SpecialAccess.TOUCH_SERVICE, "touchService", "Acessibilidade (toques fora do Quil)",
            "Executar, em outros apps, roteiros que você inicia num painel do Quil (touch.outside), e abrir a Central pelo botão Xbox fora do Quil, se você " +
                "ligar essa opção. No Android 13 ou mais novo, antes de ligar: Informações do app Quil → ⋮ → Permitir configurações restritas."),
    )

    fun info(kind: SpecialAccess) = all.first { it.kind == kind }

    fun fromId(id: String): SpecialAccess? = all.firstOrNull { it.id == id }?.kind

    /** Existe nesta versão do Android? */
    fun supported(kind: SpecialAccess) = Build.VERSION.SDK_INT >= info(kind).minSdk

    /** Existe neste aparelho (o administrador não existe em TVs e alguns aparelhos sem a tela de ativação). */
    fun supported(c: Context, kind: SpecialAccess) = supported(kind) && (kind != SpecialAccess.DEVICE_ADMIN || ScreenLock.supported(c))

    /** Desligar pelo próprio Quil (só o administrador: os outros o Android desliga na tela dele). */
    fun canTurnOff(kind: SpecialAccess) = kind == SpecialAccess.DEVICE_ADMIN || kind == SpecialAccess.ACCESSIBILITY_LOCK || kind == SpecialAccess.TOUCH_SERVICE

    fun turnOff(c: Context, kind: SpecialAccess) {
        if (kind == SpecialAccess.DEVICE_ADMIN) ScreenLock.deactivate(c)
        if (kind == SpecialAccess.ACCESSIBILITY_LOCK) AccessibilityLock.turnOff()
        if (kind == SpecialAccess.TOUCH_SERVICE) com.santiovox.quilproduction.runtime.QuilTouchService.turnOff()
    }

    @Suppress("DEPRECATION")
    fun granted(c: Context, kind: SpecialAccess): Boolean = when (kind) {
        SpecialAccess.ALL_FILES -> Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()
        SpecialAccess.OVERLAY -> Settings.canDrawOverlays(c)
        // A lista em Settings.Secure (NotificationManagerCompat) não chega a apps no Android 17 (medido): API oficial no 8.1+.
        SpecialAccess.NOTIFICATION_LISTENER -> if (Build.VERSION.SDK_INT >= 27) {
            c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(ComponentName(c, QuilNotificationListener::class.java))
        } else c.packageName in NotificationManagerCompat.getEnabledListenerPackages(c)
        SpecialAccess.USAGE_STATS -> {
            val ops = c.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
            else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
            mode == AppOpsManager.MODE_ALLOWED
        }
        SpecialAccess.WRITE_SETTINGS -> Settings.System.canWrite(c)
        SpecialAccess.DND -> c.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        SpecialAccess.BATTERY -> c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
        SpecialAccess.EXACT_ALARM -> Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        SpecialAccess.DEVICE_ADMIN -> ScreenLock.active(c)
        SpecialAccess.ACCESSIBILITY_LOCK -> AccessibilityLock.active(c)
        SpecialAccess.TOUCH_SERVICE -> com.santiovox.quilproduction.runtime.QuilTouchService.running != null
    }

    /** A tela de Configurações do Android onde o usuário liga o acesso, ou null se não existe nesta versão. */
    fun intent(c: Context, kind: SpecialAccess): Intent? {
        if (!supported(c, kind)) return null
        val pkg = Uri.parse("package:${c.packageName}")
        return when (kind) {
            SpecialAccess.ALL_FILES -> if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg) else null
            SpecialAccess.OVERLAY -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg)
            SpecialAccess.NOTIFICATION_LISTENER -> if (Build.VERSION.SDK_INT >= 30) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(c, QuilNotificationListener::class.java).flattenToString())
            } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            SpecialAccess.USAGE_STATS -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).apply { if (Build.VERSION.SDK_INT >= 29) data = pkg }
            SpecialAccess.WRITE_SETTINGS -> Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg)
            SpecialAccess.DND -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            // pede direto (diálogo do Android); a distribuição é por APK direto, decisão do proprietário
            SpecialAccess.BATTERY -> @Suppress("BatteryLife") Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg)
            SpecialAccess.EXACT_ALARM -> if (Build.VERSION.SDK_INT >= 31) Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg) else null
            SpecialAccess.DEVICE_ADMIN -> ScreenLock.activationIntent(c)
            SpecialAccess.ACCESSIBILITY_LOCK, SpecialAccess.TOUCH_SERVICE -> AccessibilityLock.settingsIntent()
        }
    }

    /** Abre a tela; se a específica não abrir, tenta os detalhes do app. Devolve false se nada abriu. */
    fun open(c: Context, kind: SpecialAccess): Boolean {
        val i = intent(c, kind) ?: return false
        val flags = Intent.FLAG_ACTIVITY_NEW_TASK
        return runCatching { c.startActivity(i.addFlags(flags)); true }.getOrElse {
            runCatching {
                c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}")).addFlags(flags))
                true
            }.getOrDefault(false)
        }
    }
}
