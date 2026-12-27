package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import java.io.Closeable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Vagas dos serviços isolados no Android 8 e 9: uma sessão por vaga, livre só depois que o processo morreu. */
class SlotPool<T> {
    private val busy = HashSet<T>()

    private val lock = Object()

    /** A primeira vaga livre; sem nenhuma, espera até [waitMs] por uma que esteja acabando de fechar. */
    fun take(candidates: List<T>, waitMs: Long = 0): T? = synchronized(lock) {
        val until = System.nanoTime() + waitMs * 1_000_000
        var slot = candidates.firstOrNull { busy.add(it) }
        while (slot == null) {
            val left = (until - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            lock.wait(left)
            slot = candidates.firstOrNull { busy.add(it) }
        }
        slot
    }

    fun free(slot: T) = synchronized(lock) { busy.remove(slot); lock.notifyAll() }
}

/**
 * Liga um processo isolado EXCLUSIVO de uma sessão, em qualquer Android suportado.
 *
 *  - Android 10+ (API 29): `bindIsolatedService` cria uma instância (um processo) por [instance].
 *  - Android 8 e 9: não existe instância nomeada e um `bindService` comum DIVIDIRIA o mesmo processo entre apps. Há
 *    então vários serviços iguais (um processo cada); a vaga só volta a ficar livre quando o processo anterior morre
 *    (cada serviço isolado se encerra ao ser destruído). Sem vaga: erro `busy`, nunca processo compartilhado.
 */
class IsolatedBinding private constructor(private val context: Context, private val connection: ServiceConnection) {
    private var onUnbind: () -> Unit = {}
    private var done = false

    fun unbind() {
        if (done) return
        done = true
        (connection as? SlotConnection)?.leaving() // antes de soltar: o processo pode morrer antes de unbindService voltar
        runCatching { context.unbindService(connection) }
        onUnbind()
    }

    companion object {
        private val slots = SlotPool<Class<out Service>>()
        private const val RELEASE_MS = 3_000L

        /** Só para os testes de aparelho: usa as vagas do Android 8 e 9 também num Android mais novo. */
        @Volatile
        var forceSlotsForTesting = false

        /**
         * Cria na thread principal uma sessão que liga um processo isolado. Quem acabou de terminar ainda ocupa a vaga por um instante, e a thread principal
         * não pode esperar por ela dentro de [bind]: a espera fica aqui, fora dela. Quem pediu e desistiu no meio não deixa a sessão aberta.
         */
        suspend fun <T : Closeable> open(create: () -> T): T {
            val until = SystemClock.elapsedRealtime() + RELEASE_MS + 1_000
            while (true) {
                var made: T? = null
                try {
                    return withContext(Dispatchers.Main.immediate) { create().also { made = it } }
                } catch (e: CancellationException) {
                    made?.close(); throw e
                } catch (e: BridgeException) {
                    if (e.code != "busy" || SystemClock.elapsedRealtime() > until) throw e
                }
                delay(40)
            }
        }

        /** [services]: o serviço principal primeiro; os demais só são usados no Android 8 e 9. Null: o Android recusou. */
        fun bind(context: Context, services: List<Class<out Service>>, instance: String, connection: ServiceConnection): IsolatedBinding? {
            if (Build.VERSION.SDK_INT >= 29 && !forceSlotsForTesting) {
                // o Android só aceita letras, números, «_» e «.» no nome da instância
                val ok = context.bindIsolatedService(
                    Intent(context, services.first()), Context.BIND_AUTO_CREATE, instance.replace('-', '_'), context.mainExecutor, connection,
                )
                return if (ok) IsolatedBinding(context, connection) else null
            }
            // quem acabou de cancelar ou de terminar ainda ocupa a vaga por um instante (ver [SlotConnection.unbound]): fora da tela, espera por ela
            val slot = slots.take(services, if (Looper.myLooper() == Looper.getMainLooper()) 0 else RELEASE_MS + 1_000)
                ?: throw BridgeException("busy", "No Android 8 e 9 cabem até ${services.size} processos isolados deste tipo ao mesmo tempo")
            val watched = SlotConnection(connection) { slots.free(slot) }
            val ok = context.bindService(Intent(context, slot), watched, Context.BIND_AUTO_CREATE)
            if (!ok) {
                runCatching { context.unbindService(watched) }
                slots.free(slot)
                return null
            }
            return IsolatedBinding(context, watched).also { it.onUnbind = watched::unbound }
        }
    }

    /** Repassa os avisos e libera a vaga quando a ligação acabou E o processo morreu. */
    private class SlotConnection(private val target: ServiceConnection, private val free: () -> Unit) : ServiceConnection {
        private val main = Handler(Looper.getMainLooper())
        private var binder: IBinder? = null
        private var unbound = false
        private var freed = false

        @Synchronized
        private fun release() {
            if (freed) return
            freed = true
            free()
        }

        @Synchronized
        fun leaving() { unbound = true }

        @Synchronized
        fun unbound() {
            unbound = true
            val alive = binder
            // Nunca conectou: nenhum dado entrou no processo; um pequeno prazo para o Android terminar de criá-lo e destruí-lo.
            if (alive == null || !alive.isBinderAlive) main.postDelayed(::release, RELEASE_MS)
        }

        @Synchronized
        private fun died(dead: IBinder) {
            if (binder === dead) binder = null
            // Ligado ainda: o Android recria o serviço num processo novo, e a vaga continua desta sessão.
            if (unbound) release()
        }

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            if (service != null) {
                synchronized(this) { binder = service }
                runCatching { service.linkToDeath({ died(service) }, 0) }
            }
            target.onServiceConnected(name, service)
        }

        override fun onServiceDisconnected(name: ComponentName?) = target.onServiceDisconnected(name)
        override fun onBindingDied(name: ComponentName?) = target.onBindingDied(name)
        // o Android só chama a partir do 9 (API 28); a condição é para o verificador
        override fun onNullBinding(name: ComponentName?) {
            if (Build.VERSION.SDK_INT >= 28) target.onNullBinding(name)
        }
    }
}

// Cópias dos serviços isolados para o Android 8 e 9 (ver [IsolatedBinding]).
class ShellSandboxSlot2 : ShellSandboxService()
class ShellSandboxSlot3 : ShellSandboxService()
class ShellSandboxSlot4 : ShellSandboxService()
class OnnxSandboxSlot2 : OnnxSandboxService()
class LlmSandboxSlot2 : LlmSandboxService()
class GpuSandboxSlot2 : GpuSandboxService()
class RuntimeSandboxSlot2 : RuntimeSandboxService()
class ArchiveSandboxSlot2 : ArchiveSandboxService()
class VoiceSandboxSlot2 : VoiceSandboxService()
/** Só do leitor de tela (`QuilTtsService`). */
class VoiceSandboxReader : VoiceSandboxService()
