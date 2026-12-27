package com.santiovox.quilproduction.games

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import com.santiovox.quilproduction.runtime.wipe

/**
 * Capas dos jogos: memória, depois disco (`cache/capas`, que o Android pode limpar), depois rede. Poucos downloads por vez, e só do que está na tela:
 * quem pede é o cartão, e o pedido morre com ele quando a lista rola.
 */
class Covers(context: Context) {
    private val dir = File(context.cacheDir, "capas")
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 8).coerceIn(16L shl 20, 96L shl 20).toInt()) { override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount }
    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).callTimeout(40, TimeUnit.SECONDS).followRedirects(false).build()
    private val network = Semaphore(5)
    private val decode = Semaphore(3)
    private val failed = ConcurrentHashMap<String, Long>()
    private fun file(url: String) = File(dir, MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) })

    fun peek(url: String, width: Int): Bitmap? = memory.get("$width $url")

    /** null = sem capa agora (sem rede, ou a loja não tem): o cartão mostra o nome. */
    suspend fun get(url: String, width: Int): Bitmap? {
        if (!url.startsWith("https://")) return null
        peek(url, width)?.let { return it }
        return withContext(Dispatchers.IO) {
            val f = file(url)
            if (!f.isFile) {
                if (System.currentTimeMillis() - (failed[url] ?: 0) < 5 * 60_000) return@withContext null
                network.withPermit { if (!f.isFile && !fetch(url, f)) { failed[url] = System.currentTimeMillis(); return@withContext null } }
            }
            decode.withPermit {
                peek(url, width) ?: run {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeFile(f.path, o)
                    if (o.outWidth <= 0) { f.delete(); failed[url] = System.currentTimeMillis(); return@run null }
                    o.inJustDecodeBounds = false; o.inSampleSize = 1; while (o.outWidth / (o.inSampleSize * 2) >= width) o.inSampleSize *= 2
                    runCatching { BitmapFactory.decodeFile(f.path, o) }.getOrNull()?.also { memory.put("$width $url", it) }
                }
            }
        }
    }

    private fun fetch(url: String, to: File): Boolean = runCatching {
        http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return false
            dir.mkdirs(); val t = File(dir, to.name + "." + System.nanoTime()); val body = r.body ?: return false
            if (body.contentLength() > MAX) return false
            t.writeBytes(body.byteStream().use { it.readNBytesCompat(MAX) }); if (t.renameTo(to)) { trim(); true } else { t.delete(); false }
        }
    }.getOrDefault(false)

    private var sinceTrim = 0
    @Synchronized private fun trim() {
        if (++sinceTrim < 60) return; sinceTrim = 0
        var total = 0L; dir.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { total += it.length(); if (total > LIMIT) it.delete() }
    }

    fun clear() { memory.evictAll(); dir.wipe(); failed.clear() }
    fun size(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0

    companion object { private const val MAX = 6 * 1024 * 1024; private const val LIMIT = 400L * 1024 * 1024 }
}
