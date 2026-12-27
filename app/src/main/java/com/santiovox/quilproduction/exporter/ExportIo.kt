package com.santiovox.quilproduction.exporter

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.FileProvider
import com.santiovox.quilproduction.data.AppEntity
import com.santiovox.quilproduction.data.AppRepository
import java.io.File
import java.io.IOException
import java.io.OutputStream
import com.santiovox.quilproduction.runtime.wipe

/**
 * Entrega do app exportado: gravar no documento que o usuário escolheu (Salvar) ou abrir a folha de compartilhamento.
 * Em qualquer falha (cancelamento, falta de espaço no destino, cartão removido) não fica documento cortado: melhor nenhum
 * arquivo do que um arquivo parcial que parece válido.
 */
object ExportIo {
    const val DIR = "export"

    fun workDir(context: Context): File = File(context.cacheDir, DIR).apply { mkdirs() }

    /** Apaga as sobras de exportações anteriores (o cache do Quil não acumula pacotes). */
    fun clearWork(context: Context) {
        File(context.cacheDir, DIR).listFiles()?.forEach { it.wipe() }
    }

    /** Monta o arquivo no cache, já conferido; o chamador entrega e depois chama [clearWork]. */
    fun build(context: Context, repo: AppRepository, app: AppEntity, asZip: Boolean, cancelled: () -> Boolean): CleanExport.Result {
        clearWork(context)
        val plan = CleanExport.plan(repo, app, asZip)
        return CleanExport.build(repo, app, File(workDir(context), plan.fileName), cancelled = cancelled, asZip = asZip)
    }

    /**
     * Copia [src] para [dest]. Se a cópia falhar ou for cancelada, o documento parcial é apagado (para `file://` apaga o arquivo;
     * para documentos do seletor do Android, `DocumentsContract.deleteDocument`). Devolve os bytes gravados.
     */
    fun saveTo(context: Context, src: File, dest: Uri, cancelled: () -> Boolean = { false }): Long =
        writeOrDiscard(src, { context.contentResolver.openOutputStream(dest, "wt") }, { deleteQuietly(context, dest) }, cancelled)

    /** O núcleo de [saveTo], sem Android: abre o destino, copia e, em qualquer falha ou cancelamento, chama [discard] antes de repassar o erro. */
    internal fun writeOrDiscard(src: File, open: () -> OutputStream?, discard: () -> Unit, cancelled: () -> Boolean): Long {
        try {
            val out = open() ?: throw IOException("O destino não aceitou gravação.")
            return out.use { CleanExport.copyTo(src, it, cancelled) }
        } catch (t: Throwable) {
            runCatching { discard() }
            throw t
        }
    }

    internal fun deleteQuietly(context: Context, dest: Uri) {
        runCatching {
            if (dest.scheme == "file") dest.path?.let { File(it).delete() }
            else DocumentsContract.deleteDocument(context.contentResolver, dest)
        }
    }

    /** Endereço `content://` do arquivo montado (FileProvider; só `cache/export/` é exposta, ver `res/xml/file_paths.xml`). */
    fun uriFor(context: Context, file: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)

    /** Abre a folha de compartilhamento com o arquivo já montado em [file]. */
    fun share(context: Context, file: File, mime: String) {
        val uri = uriFor(context, file)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, file.name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        context.startActivity(Intent.createChooser(send, "Compartilhar ${file.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
