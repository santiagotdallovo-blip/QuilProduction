package com.santiovox.quilproduction.runtime

import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * "Por onde o app foi aberto" (toque num widget). Só o Quil entrega essas ações: a tela que roda os apps não é
 * exportada. Se o app ainda não está ouvindo, a ação fica guardada até ele perguntar.
 */
object LaunchActions {
    private val pending = ConcurrentHashMap<String, String>()
    private val listeners = ConcurrentHashMap<String, CopyOnWriteArrayList<(String) -> Unit>>()

    fun deliver(appId: String, action: String) {
        val current = listeners[appId]
        if (current.isNullOrEmpty()) pending[appId] = action.take(60) else current.forEach { it(action.take(60)) }
    }

    /** Devolve e esquece a ação pendente. */
    fun take(appId: String): String? = pending.remove(appId)

    fun listen(appId: String, fn: (String) -> Unit): Closeable {
        listeners.getOrPut(appId) { CopyOnWriteArrayList() }.add(fn)
        return Closeable { listeners[appId]?.remove(fn) }
    }

    fun forget(appId: String) {
        pending.remove(appId)
        listeners.remove(appId)
    }
}
