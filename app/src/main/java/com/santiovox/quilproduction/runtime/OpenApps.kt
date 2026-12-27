package com.santiovox.quilproduction.runtime

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.channels.OverlappingFileLockException

/**
 * Quais apps estão com uma página viva, inclusive no processo selado e em segundo plano. Cada sessão segura uma trava de arquivo: o Android a solta
 * sozinho se o processo morrer, então um app nunca fica "aberto" para sempre.
 */
object OpenApps {
    private class Held(val file: RandomAccessFile, val channel: FileChannel, var count: Int)
    private val held = HashMap<String, Held>()
    private fun file(c: Context, appId: String) = File(c.noBackupFilesDir, "abertos/$appId").apply { parentFile?.mkdirs() }

    @Synchronized fun enter(c: Context, appId: String) {
        held[appId]?.let { it.count++; return }
        runCatching { val f = RandomAccessFile(file(c, appId), "rw"); f.channel.lock(0, 1, true); held[appId] = Held(f, f.channel, 1) }
    }

    @Synchronized fun leave(appId: String) {
        val h = held[appId] ?: return
        if (--h.count == 0) { held.remove(appId); runCatching { h.file.close() } }
    }

    @Synchronized fun isOpen(c: Context, appId: String): Boolean {
        if (appId in held) return true
        val f = file(c, appId); if (!f.isFile) return false
        return try { RandomAccessFile(f, "rw").use { val l = it.channel.tryLock(0, 1, false); l?.release(); l == null } } catch (_: OverlappingFileLockException) { true }
    }
}
