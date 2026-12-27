package com.santiovox.quilproduction.runtime

import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Processos nativos que o Quil iniciou em nome dos apps e que ainda estão vivos (hoje: os do Termux interno). É a base da
 * tela Processos e Execução e de quem precisa encerrar tudo de um app (revogação, remoção).
 */
object ProcessRegistry {
    class Entry(
        val id: String,
        val appId: String,
        val kind: String,
        val label: String,
        val pid: Int,
        val startedAt: Long,
        /** Iniciado com rede (o filtro do sistema não muda depois: revogar a internet exige encerrar). */
        val network: Boolean,
        /** Nome do serviço, se for um serviço em segundo plano. */
        val service: String?,
        private val killer: () -> Unit,
    ) {
        fun kill() = runCatching { killer() }

        fun json(): JSONObject = JSONObject()
            .put("id", id).put("appId", appId).put("kind", kind).put("label", label).put("pid", pid)
            .put("startedAt", startedAt).put("network", network).put("service", service ?: JSONObject.NULL)
    }

    private val entries = ConcurrentHashMap<String, Entry>()
    private val seq = AtomicLong()

    fun add(appId: String, kind: String, label: String, pid: Int, network: Boolean, service: String?, killer: () -> Unit): Entry {
        val e = Entry("p${seq.incrementAndGet()}", appId, kind, label.take(200), pid, System.currentTimeMillis(), network, service, killer)
        entries[e.id] = e
        return e
    }

    fun remove(id: String) {
        entries.remove(id)
    }

    fun get(id: String): Entry? = entries[id]

    fun list(appId: String? = null): List<Entry> =
        ArrayList(entries.values).filter { appId == null || it.appId == appId }.sortedBy { it.startedAt }

    class Usage(val cpuMs: Long, val rssBytes: Long, val processes: Int)

    /**
     * Consumo do grupo de processos [pgid] (o programa e tudo o que ele iniciou no mesmo grupo), lido de /proc: só
     * processos do próprio Quil são visíveis (o Android esconde os de outros usuários). null se nada foi achado.
     */
    fun groupUsage(pgid: Int): Usage? {
        if (pgid <= 0) return null
        val hz = 100L // USER_HZ do Linux no Android
        val page = runCatching { android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE) }.getOrDefault(4096L)
        var cpu = 0L
        var rss = 0L
        var n = 0
        java.io.File("/proc").listFiles()?.forEach { d ->
            if (d.name.firstOrNull()?.isDigit() != true) return@forEach
            val stat = runCatching { java.io.File(d, "stat").readText() }.getOrNull() ?: return@forEach
            // campos depois do nome entre parênteses: estado(3) ppid(4) pgrp(5) ... utime(14) stime(15) ... rss(24)
            val f = stat.substringAfterLast(") ").split(' ')
            if (f.size < 22 || f[2].toIntOrNull() != pgid) return@forEach
            cpu += (f[11].toLongOrNull() ?: 0) + (f[12].toLongOrNull() ?: 0)
            rss += (f[21].toLongOrNull() ?: 0) * page
            n++
        }
        return if (n == 0) null else Usage(cpu * 1000 / hz, rss, n)
    }

    /** Encerra os processos do app que passam em [filter]. Devolve quantos. */
    fun killApp(appId: String, filter: (Entry) -> Boolean = { true }): Int {
        val hit = list(appId).filter(filter)
        hit.forEach { it.kill() }
        return hit.size
    }
}
