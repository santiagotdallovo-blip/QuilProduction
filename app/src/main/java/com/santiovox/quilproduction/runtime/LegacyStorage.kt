package com.santiovox.quilproduction.runtime

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import java.io.File

/**
 * Arquivos públicos (Download, Pictures...) no Android 8 e 9, que não têm o MediaStore com pasta relativa: exigem a
 * permissão antiga de armazenamento (declarada só até o Android 9) e gravam direto na pasta, avisando a galeria.
 * No Android 10+ nada disto é usado.
 */
object LegacyStorage {
    private val needed get() = Build.VERSION.SDK_INT < 29

    /** Pede a permissão (só no Android 8 e 9). */
    suspend fun ensure(ctx: BridgeContext) {
        if (!needed) return
        if (!ctx.services.host.requestPermissions(listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), true)) {
            throw BridgeException("android_permission_denied", "No Android 8 e 9, salvar fora do app exige a permissão de armazenamento")
        }
    }

    fun check(context: Context) {
        if (needed && context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            throw BridgeException("android_permission_denied", "No Android 8 e 9, salvar fora do app exige a permissão de armazenamento")
        }
    }

    /** Cria (vazio, para reservar o nome) um arquivo novo em [relativeDir] da memória compartilhada, sem sobrescrever. */
    @Suppress("DEPRECATION")
    fun reserve(relativeDir: String, name: String): File {
        val dir = File(Environment.getExternalStorageDirectory(), relativeDir)
        if (!dir.isDirectory && !dir.mkdirs()) throw java.io.IOException("Não foi possível criar a pasta $relativeDir")
        return unused(dir, name) { it.createNewFile() }
    }

    /** "foto.jpg", "foto (1).jpg"... o primeiro que [claim] conseguir criar. */
    fun unused(dir: File, name: String, claim: (File) -> Boolean): File {
        val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        val base = name.substring(0, dot)
        val extension = name.substring(dot)
        for (i in 0..999) {
            val candidate = File(dir, if (i == 0) name else "$base ($i)$extension")
            if (claim(candidate)) return candidate
        }
        throw java.io.IOException("Nomes demais iguais a $name")
    }

    fun scan(context: Context, file: File, mime: String?) {
        MediaScannerConnection.scanFile(context, arrayOf(file.path), mime?.let { arrayOf(it) }, null)
    }

    fun copyToPublic(context: Context, source: File, relativeDir: String, name: String, mime: String): String {
        check(context)
        val target = reserve(relativeDir, name)
        try {
            source.inputStream().use { i -> target.outputStream().use { i.copyTo(it) } }
        } catch (e: Exception) {
            target.delete()
            throw e
        }
        scan(context, target, mime)
        return "$relativeDir/${target.name}"
    }
}
