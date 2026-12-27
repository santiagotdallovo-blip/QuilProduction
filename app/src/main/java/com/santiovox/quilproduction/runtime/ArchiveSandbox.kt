package com.santiovox.quilproduction.runtime

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/** O libarchive (código C que lê um arquivo vindo de fora) só é carregado dentro de [ArchiveSandboxService]. */
internal object NativeArchive {
    init { System.loadLibrary("quilarchive") }

    @JvmStatic external fun run(fds: IntArray, out: Int, mode: Int, password: String?, only: IntArray?)
}

/**
 * Lê RAR, RAR5, CAB, LHA, ISO e afins num processo ISOLADO do Android: sem permissões, sem dados e sem rede. Recebe os
 * arquivos já abertos (um por volume) e devolve, por um pipe, os nomes e os bytes. Quem decide o que gravar, e onde, é o Quil.
 */
open class ArchiveSandboxService : Service() {
    private val work = Executors.newSingleThreadExecutor()

    private val messenger by lazy {
        Messenger(Handler(Looper.getMainLooper()) { msg ->
            val b = msg.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
            @Suppress("DEPRECATION") val files = b.getParcelableArrayList<ParcelFileDescriptor>("in").orEmpty()
            @Suppress("DEPRECATION") val out = b.getParcelable<ParcelFileDescriptor>("out")
            val mode = b.getInt("mode"); val password = b.getString("password"); val only = b.getIntArray("only")
            if (out != null) work.execute {
                try { NativeArchive.run(IntArray(files.size) { files[it].fd }, out.fd, mode, password, only) } catch (_: Throwable) { } finally { runCatching { out.close() }; files.forEach { runCatching { it.close() } } }
            }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

/** Lado do Quil do [ArchiveSandboxService]: um processo por leitura, morto no fim, no erro, no cancelamento ou se parar de responder. */
object Libarchive {
    const val LIST = 0
    const val EXTRACT = 1
    const val CHECK = 2
    private const val STALL_MS = 90_000L

    class Entry(val index: Int, val name: String, val type: Char, val encrypted: Boolean, val size: Long, val time: Long) { val isDir get() = type == 'd'; val isFile get() = type == 'f' }

    /** O que o leitor conta, na ordem do arquivo. [data] com `size` 0 é só andamento (modo [CHECK]). */
    interface Reader {
        fun format(name: String, encrypted: Boolean) {}
        fun entry(e: Entry) {}
        fun data(offset: Long, bytes: ByteArray, size: Int) {}
        fun end() {}
    }

    /** [volumes]: o arquivo, ou todas as partes dele em ordem. [only]: índices das entradas a ler; null, todas. Bloqueia; chamar fora da tela. */
    fun read(context: Context, volumes: List<File>, mode: Int, password: String? = null, only: List<Int>? = null, keepGoing: () -> Boolean = { true }, reader: Reader) {
        check(Looper.myLooper() != Looper.getMainLooper())
        RarShape.check(volumes)
        val ready = CountDownLatch(1); var service: Messenger? = null
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) { service = binder?.let { Messenger(it) }; ready.countDown() }
            override fun onServiceDisconnected(name: ComponentName?) { service = null; ready.countDown() }
        }
        val binding = IsolatedBinding.bind(context.applicationContext, listOf(ArchiveSandboxService::class.java, ArchiveSandboxSlot2::class.java), "arquivo-" + UUID.randomUUID(), connection)
            ?: throw BridgeException("unavailable", "O Android não criou o processo isolado")
        val beat = AtomicLong(System.nanoTime()); var stopped = ""
        val watch = thread(isDaemon = true, name = "arquivo-vigia") {
            // o pipe só acorda com dados: quem percebe o cancelamento e a parada é esta linha, que mata o processo e com isso fecha o pipe
            try { while (true) { Thread.sleep(200); if (!keepGoing()) stopped = "cancelled" else if ((System.nanoTime() - beat.get()) / 1_000_000 > STALL_MS) stopped = "timeout"; if (stopped.isNotEmpty()) { binding.unbind(); ready.countDown(); break } } } catch (_: InterruptedException) { }
        }
        try {
            if (!ready.await(20, TimeUnit.SECONDS)) throw BridgeException("unavailable", "O processo isolado não respondeu")
            stop(stopped)?.let { throw it } // cancelado antes de o processo abrir (aparelho lento): responde já, sem esperar os 20 s
            val (from, to) = ParcelFileDescriptor.createPipe()
            val files = ArrayList<ParcelFileDescriptor>()
            try {
                volumes.forEach { files += ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
                (service ?: throw stop(stopped) ?: BridgeException("sandbox_error", "O leitor de arquivos terminou")).send(Message.obtain().apply {
                    data = Bundle().apply { putParcelableArrayList("in", files); putParcelable("out", to); putInt("mode", mode); putString("password", password); putIntArray("only", only?.sorted()?.toIntArray()) }
                })
            } catch (e: Throwable) { from.close(); throw e } finally { to.close(); files.forEach { runCatching { it.close() } } }
            DataInputStream(BufferedInputStream(ParcelFileDescriptor.AutoCloseInputStream(from), 256 * 1024)).use { parse(it, beat, if (mode == EXTRACT) Whole(reader) else reader) }
        } catch (e: EOFException) {
            throw stop(stopped) ?: BridgeException("sandbox_error", "O leitor parou no meio: o arquivo está danificado ou pede memória demais")
        } catch (e: IOException) {
            throw stop(stopped) ?: e
        } catch (e: android.os.RemoteException) {
            throw stop(stopped) ?: BridgeException("sandbox_error", "O leitor de arquivos terminou")
        } finally { watch.interrupt(); binding.unbind() }
        if (!keepGoing()) throw BridgeException("cancelled", "Cancelado")
    }

    /** Um arquivo que entregou menos do que prometeu está cortado, mesmo que o formato não acuse. */
    private class Whole(private val to: Reader) : Reader by to {
        private var name = ""; private var size = -1L; private var got = 0L
        override fun entry(e: Entry) { name = e.name; size = if (e.isFile) e.size else -1; got = 0; to.entry(e) }
        override fun data(offset: Long, bytes: ByteArray, size: Int) { got = maxOf(got, offset + size); to.data(offset, bytes, size) }
        override fun end() { if (size > got) throw BridgeException("bad_archive", "«$name» está incompleto dentro do arquivo"); to.end() }
    }

    private fun stop(why: String): BridgeException? = when (why) { "cancelled" -> BridgeException("cancelled", "Cancelado"); "timeout" -> BridgeException("timeout", "O leitor parou de responder: o arquivo pode estar danificado"); else -> null }

    /** O outro lado é código que leu dados desconhecidos: tamanhos e ordem dos quadros são conferidos como se fossem hostis. */
    internal fun parse(i: DataInputStream, beat: AtomicLong, reader: Reader) {
        fun text(): String { val n = i.readInt(); if (n !in 0..8192) throw IOException("quadro inválido"); return String(ByteArray(n).also { i.readFully(it) }, Charsets.UTF_8) }
        var buf = ByteArray(64 * 1024); var last = -1; var open = false
        while (true) {
            beat.set(System.nanoTime())
            when (i.readUnsignedByte().toChar()) {
                'F' -> reader.format(text(), i.readInt() == 1)
                'E' -> { val index = i.readInt(); if (index <= last) throw IOException("quadro inválido"); last = index; val type = i.readUnsignedByte().toChar(); val enc = i.readInt() == 1; val size = i.readLong(); val time = i.readLong(); open = type == 'f'; reader.entry(Entry(index, text(), type, enc, size, time)) }
                'D' -> { val at = i.readLong(); val n = i.readInt(); if (!open || at < 0 || n !in 0..(64 shl 20)) throw IOException("quadro inválido"); if (n > buf.size) buf = ByteArray(n); i.readFully(buf, 0, n); reader.data(at, buf, n) }
                'e' -> { if (!open) throw IOException("quadro inválido"); open = false; reader.end() }
                'X' -> throw explain(text())
                'Z' -> return
                else -> throw IOException("quadro inválido")
            }
        }
    }

    internal fun explain(m: String): BridgeException = when {
        "assphrase" in m || "ncrypt" in m || "password" in m.lowercase() -> if ("RAR" in m || "rar" in m) BridgeException("unsupported_encryption", "RAR com senha: o leitor livre (libarchive) não abre RAR cifrado. Descompacte-o num programa de RAR e importe o resultado.") else BridgeException("password", "Senha ausente ou incorreta")
        "Unrecognized" in m -> BridgeException("bad_archive", "O conteúdo não é um arquivo compactado que o Quil conheça")
        "CRC" in m || "hecksum" in m || "runcated" in m || "damaged" in m || "nvalid" in m || "orrupt" in m || "Can't" in m -> BridgeException("bad_archive", "Arquivo danificado ou incompleto (${m.take(160)})")
        else -> BridgeException("bad_archive", m.take(200))
    }
}
