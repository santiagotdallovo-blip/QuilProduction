package com.santiovox.quilproduction.runtime

import android.os.ParcelFileDescriptor
import android.system.OsConstants

/**
 * V5 AD-24: a barreira do kernel em volta dos programas nativos de um app.
 *
 * O proot mostra a cada app só o Linux dele, mas é tradução de caminhos, não proteção. Aqui o Landlock (Linux 5.19 ou mais novo) faz o próprio kernel
 * recusar tudo o que não está nas pastas do app, mesmo a um programa que contorne o proot. A barreira é por app, não por execução: um guardião
 * (native/quilwall) se fecha dentro dela e inicia os programas, que por isso se enxergam entre si (ps, kill, X11, Wine) e não alcançam os de fora. Ele
 * nasce no primeiro programa e termina com o último.
 */
internal object NativeWall {
    const val PROGRAM = "libquilwall.so"
    private class Guard(val key: String, val pid: Int, val socket: ParcelFileDescriptor) { var users = 0; @Volatile var closed = false }
    private val guards = HashMap<String, Guard>()
    private val byPid = HashMap<Int, Guard>()

    /** O que a pessoa precisa saber sobre os programas do Linux neste aparelho, numa frase (Ajustes, Início, Detalhes e confirmações usam a mesma). */
    val inWords: String get() = if (NativeSpawn.walled) "Neste aparelho, o próprio Android impede cada programa de abrir os arquivos dos outros apps e do Quil."
        else "Este aparelho não tem a proteção do sistema para isso (exige Linux 5.19): um programa mal-intencionado poderia ler os dados de todos os apps do Quil."

    /** Inicia pelo guardião destas pastas; [start] recebe o soquete e devolve o pid ou -errno. */
    fun start(prog: String, dirs: Array<String>, start: (Int) -> Int): Int {
        val key = dirs.sorted().joinToString("\n")
        var last = -OsConstants.EPIPE
        repeat(2) { // o Android pode encerrar o guardião para liberar memória: abre outro
            val g = synchronized(this) { (guards[key] ?: open(prog, key, dirs).let { (guard, e) -> guard ?: return e }.also { guards[key] = it }).also { it.users++ } }
            val pid = synchronized(g) { start(g.socket.fd) }
            synchronized(this) { if (pid > 0 && pid !in byPid) { byPid[pid] = g; return pid } }
            last = if (pid > 0) -OsConstants.EPIPE else pid
            if (last == -OsConstants.EPIPE) synchronized(this) { if (guards[key] === g) guards.remove(key) }
            leave(g)
            if (last != -OsConstants.EPIPE) return last
        }
        return last
    }

    private fun open(prog: String, key: String, dirs: Array<String>): Pair<Guard?, Int> {
        val out = IntArray(1); val pid = NativeSpawn.openWall(prog, arrayOf(prog, NativeSpawn.barrier.toString(), *dirs), out)
        return if (pid > 0) Guard(key, pid, ParcelFileDescriptor.adoptFd(out[0])) to 0 else null to pid
    }

    /** Espera o programa e, se era o último do app, fecha a barreira. */
    fun waitFor(pid: Int): Int {
        val code = NativeSpawn.waitFor(pid)
        synchronized(this) { byPid.remove(pid) }?.let(::leave)
        return code
    }

    private fun leave(g: Guard) {
        synchronized(this) { if (--g.users > 0 || g.closed) return; g.closed = true; if (guards[g.key] === g) guards.remove(g.key) }
        runCatching { g.socket.close() }
        NativeSpawn.waitFor(g.pid)
    }

    /** Barreiras abertas agora (para os testes e o diagnóstico). */
    val count get() = synchronized(this) { guards.size }
}
