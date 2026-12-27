package com.santiovox.quilproduction.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.santiovox.quilproduction.MainActivity
import com.santiovox.quilproduction.R
import com.santiovox.quilproduction.container

/**
 * Apps que pediram para continuar rodando em segundo plano (permissão `background`).
 *
 * O que isto faz DE VERDADE: mantém o processo do Quil prioritário (serviço em primeiro plano) para o
 * Android não matar o app quando você sai dele; o JavaScript continua, com a limitação do Chromium para
 * páginas ocultas (temporizadores desacelerados). Por padrão, fechar o app (voltar ou tirar dos recentes) o
 * termina; com `afterClose`, confirmado pelo usuário, a sessão fica guardada ([RetainedSessions]) e segue rodando numa
 * janela fora da tela ([OffscreenWindow]).
 * Sempre há uma notificação fixa com o botão Parar. O Android ainda pode encerrar o processo; reiniciar o aparelho
 * encerra tudo.
 *
 * Thread-safe (@Synchronized): servidores e canais fecham em threads de E/S (Dispatchers.IO) e o app chama da principal.
 */
class BackgroundKeeper(private val context: Context) {
    private val active = LinkedHashMap<String, String>() // appId -> nome
    private val retaining = HashSet<String>() // apps autorizados a rodar depois de fechados

    /** Chamado (em qualquer thread) com os apps que deixaram de poder rodar depois de fechados. */
    @Volatile
    var onStopRetaining: ((Set<String>) -> Unit)? = null

    @Synchronized
    fun isActive(appId: String) = appId in active

    @Synchronized
    fun retains(appId: String) = appId in retaining

    /** A notificação (com o botão Parar) vai aparecer? Sem ela o usuário não veria nem pararia um app fechado. */
    fun notificationVisible(): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(KeepAliveService.CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Liga ou desliga "rodar depois de fechado". Só vale junto com o segundo plano do app ([acquire] com a chave dele). */
    @Synchronized
    fun setRetaining(appId: String, on: Boolean) {
        val changed = if (on) appId in active && retaining.add(appId) else retaining.remove(appId)
        if (!changed) return
        if (!on) onStopRetaining?.invoke(setOf(appId))
        runCatching { sync() }
    }

    private fun stopRetaining(ids: Collection<String>) {
        val gone = ids.filter { retaining.remove(it) }.toSet()
        if (gone.isNotEmpty()) onStopRetaining?.invoke(gone)
    }

    /** Há algo mantendo este app vivo (keepAlive, servidor...)? Chaves: "<appId>" ou "<appId>:<motivo>". */
    @Synchronized
    fun isActiveForApp(appId: String) = active.keys.any { it == appId || it.startsWith("$appId:") }
    @Synchronized
    fun names(): List<String> = active.entries.map { (key, name) -> if (key in retaining) "$name (roda mesmo fechado)" else name }

    /** O que mantém o Quil vivo agora: (chave, nome, roda fechado). Para a tela Processos e Execução. */
    class Hold(val key: String, val appId: String, val name: String, val retained: Boolean)

    @Synchronized
    fun holds(): List<Hold> = active.entries.map { (key, name) ->
        val appId = key.substringBefore(':')
        Hold(key, appId, name, appId in retaining)
    }

    /** Devolve false se o Android não deixou iniciar o serviço (app não está em primeiro plano). */
    @Synchronized
    fun acquire(appId: String, name: String): Boolean {
        val had = appId in active
        active[appId] = name
        return try {
            sync()
            true
        } catch (e: Exception) {
            if (!had) active.remove(appId)
            false
        }
    }

    @Synchronized
    fun release(appId: String) {
        stopRetaining(listOf(appId))
        if (active.remove(appId) != null) runCatching { sync() }
    }

    /** Solta tudo o que este app mantinha (keepAlive e servidores). [keepOverlay]: a página fechou, mas uma ilha com `persist` continua na tela. */
    @Synchronized
    fun releaseApp(appId: String, keepOverlay: Boolean = false) {
        stopRetaining(listOf(appId))
        val keys = active.keys.filter { (it == appId || it.startsWith("$appId:")) && !(keepOverlay && it == "$appId:overlay") }
        if (keys.isEmpty()) return
        keys.forEach { active.remove(it) }
        runCatching { sync() }
    }

    /** Solta só os downloads deste app (permissão `background` revogada). */
    @Synchronized
    fun releaseDownloads(appId: String) {
        val keys = active.keys.filter { it.startsWith("$appId:dl:") }
        if (keys.isEmpty()) return
        keys.forEach { active.remove(it) }
        runCatching { sync() }
    }

    /** A pessoa tocou em Parar: além dos apps, o que o próprio Quil mantinha aberto (o servidor MCP) se encerra. */
    @Volatile
    var onReleaseAll: (() -> Unit)? = null

    fun releaseAll() {
        synchronized(this) {
            stopRetaining(retaining.toList())
            active.clear()
            runCatching { sync() }
        }
        onReleaseAll?.let { it(); onReleaseAll = null }
    }

    private var starting = 0 // pedidos de início que o Android ainda não entregou ao serviço

    private fun sync() {
        val intent = Intent(context, KeepAliveService::class.java)
        // parar um serviço que ainda não se apresentou derruba o processo inteiro: quem está para nascer vê que não há mais nada e se encerra sozinho
        if (active.isEmpty()) { if (starting == 0) context.stopService(intent) } else { ContextCompat.startForegroundService(context, intent); starting++ }
    }

    /** O serviço já está em primeiro plano. Devolve true se não sobrou nada para manter vivo. */
    @Synchronized
    internal fun arrived(asked: Boolean): Boolean { if (asked && starting > 0) starting--; return active.isEmpty() }
}

class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    // Mantém a CPU acordada enquanto um app pediu segundo plano ou abriu servidor (senão o Doze derruba as conexões com a tela apagada).
    private var wake: PowerManager.WakeLock? = null

    private fun syncWakeLock(active: Boolean) {
        if (active) {
            val w = wake ?: (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Quil:segundo-plano").apply { setReferenceCounted(false) }.also { wake = it }
            w.acquire(8 * 60 * 60 * 1000L) // teto de 8 h por segurança; cada chamada renova
        } else {
            wake?.takeIf { it.isHeld }?.release()
        }
    }

    override fun onDestroy() {
        syncWakeLock(false)
        super.onDestroy()
    }

    // Falso positivo do lint (verificado): ele acusa esta chamada quando QUALQUER outro <service> do manifesto
    // não declara foregroundServiceType (ex.: o shell isolado e o MIDI de teste, que nunca viram primeiro plano).
    // Este serviço declara specialUse no manifesto.
    @android.annotation.SuppressLint("ForegroundServiceType")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val keeper = container.keeper
        if (intent?.action == ACTION_STOP) { OverlayController.closeAll(this); keeper.releaseAll() }
        val names = keeper.names()
        syncWakeLock(names.isNotEmpty())

        // Quem chamou startForegroundService exige startForeground em seguida, mesmo se formos encerrar.
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Apps em segundo plano", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(
            this, 0, Intent(this, KeepAliveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_quil)
            .setContentTitle("Quil em segundo plano")
            .setContentText(if (names.isEmpty()) "Encerrando…" else names.joinToString(", "))
            .setContentIntent(open)
            .addAction(0, "Parar", stop)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
        if (keeper.arrived(intent != null && intent.action != ACTION_STOP)) stopSelf(startId)
        return START_NOT_STICKY
    }

    companion object {
        const val ACTION_STOP = "com.santiovox.quilproduction.STOP_KEEP_ALIVE"
        internal const val CHANNEL = "quil_background"
        private const val NOTIFICATION_ID = 7001
    }
}
