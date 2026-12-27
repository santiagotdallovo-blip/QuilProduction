package com.santiovox.quilproduction.runtime

import android.content.Context
import android.os.ParcelFileDescriptor
import com.santiovox.quilproduction.games.Compat
import java.io.File
import kotlin.concurrent.thread

/**
 * V5 AD-12: a GPU do aparelho para os programas do Linux do Quil.
 *
 * A Mesa da distribuição não conhece o driver do Android; ela manda os comandos OpenGL por um soquete (driver virpipe) e um servidor do Quil
 * (native/virglrenderer) os executa no OpenGL ES do aparelho. Há um servidor por app, com a barreira dele: só o sistema (leitura), os dispositivos da GPU
 * e a pasta do soquete, sem rede. Ele nasce com o primeiro programa que pede a GPU e termina com o último. Não troca nem instala driver nenhum.
 */
internal object LinuxGpu {
    const val PROGRAM = "libquilvirgl.so"
    private const val GUEST_SOCKET = "/run/gpu/s"
    private val DEVICES = listOf(
        "kgsl-3d0", "kgsl-2d0", "mali", "mali0", "dri", "pvr_sync", "pvrsrvkm", "nvmap", "nvhost-ctrl", "nvhost-ctrl-gpu", "nvhost-gpu", "ion", "dma_heap", "sw_sync", "xclipse",
        "udmabuf", "goldfish_pipe", "goldfish_pipe_dprctd", "qemu_pipe", "vport7p0", "vport7p1", "vport7p2", "vport7p3", "vport8p1", "goldfish_address_space", "goldfish_sync", "null", "zero", "random", "urandom", "ashmem",
    )

    private class Server(val pid: Int) { var users = 0; @Volatile var dead = false; @Volatile var draws = false }
    private val servers = HashMap<String, Server>()

    /** O que um programa recebe enquanto usa a GPU; [close] devolve. */
    class Lease(val env: Map<String, String>, private val end: () -> Unit) { private var done = false; @Synchronized fun close() { if (!done) { done = true; end() } } }

    fun available(c: Context) = File(TermuxInternal.libDir(c), PROGRAM).isFile
    val count get() = synchronized(this) { servers.size }

    /** Liga (ou reaproveita) o servidor deste app; null com o motivo em [why] se a GPU não puder ser usada: o programa roda no processador. */
    fun lease(c: Context, p: TermuxInternal.Paths, why: (String) -> Unit): Lease? {
        if (!available(c)) { why("este processador não tem o servidor gráfico do Quil"); return null }
        TermuxInternal.prepareShort(p)
        val dir = File(p.short, "run/gpu"); val key = dir.path
        val s = synchronized(this) {
            val s = servers[key]?.takeIf { !it.dead } ?: open(c, p, dir)?.also { servers[key] = it } ?: run { why("o servidor gráfico não abriu"); return null }
            s.users++; s
        }
        val end = { synchronized(this) { if (--s.users <= 0) { if (servers[key] === s) servers.remove(key); if (!s.dead) NativeSpawn.killGroup(s.pid) } } }
        val socket = File(dir, "s"); var i = 0
        while (!socket.exists() && !s.dead && i++ < 100) Thread.sleep(30)
        if (!socket.exists() || s.dead) { end(); why("o servidor gráfico fechou: " + log(p).takeLast(200)); return null }
        // Escutar não é desenhar: há driver em que o servidor abre o soquete e só falha ao criar o contexto. Sem esta conferência o programa ficaria sem imagem.
        if (!s.draws) { if (answers(socket)) s.draws = true else { end(); why("o driver de vídeo deste aparelho não aceitou o servidor gráfico: " + log(p).lineSequence().lastOrNull { it.isNotBlank() }.orEmpty().takeLast(200)); return null } }
        return Lease(mapOf("GALLIUM_DRIVER" to "virpipe", "VTEST_SOCKET_NAME" to GUEST_SOCKET, "LIBGL_ALWAYS_SOFTWARE" to "1", "QUIL_GPU" to "1")) { end() }
    }

    /** Cria um contexto na GPU e pede as capacidades dela (protocolo vtest): só quem desenha responde. */
    private fun answers(socket: File): Boolean = runCatching {
        android.net.LocalSocket().use { l ->
            l.connect(android.net.LocalSocketAddress(socket.path, android.net.LocalSocketAddress.Namespace.FILESYSTEM)); l.soTimeout = 10_000
            fun send(cmd: Int, data: ByteArray) = l.outputStream.write(java.nio.ByteBuffer.allocate(8 + data.size).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(data.size).putInt(cmd).put(data).array())
            send(8, "quil\u0000".toByteArray()); send(1, ByteArray(0))
            java.io.DataInputStream(l.inputStream).readFully(ByteArray(8)); true
        }
    }.getOrDefault(false)

    @androidx.annotation.VisibleForTesting fun stopAll() = synchronized(this) { servers.values.forEach { if (!it.dead) NativeSpawn.killGroup(it.pid) } }

    fun log(p: TermuxInternal.Paths): String = runCatching { File(p.short, "gpu.log").readText().trim() }.getOrDefault("")

    private fun open(c: Context, p: TermuxInternal.Paths, dir: File): Server? {
        dir.mkdirs(); File(dir, "s").delete()
        val prog = File(TermuxInternal.libDir(c), PROGRAM).path
        val args = arrayOf(prog, "--use-egl-surfaceless", "--use-gles", "--socket-path", File(dir, "s").path)
        val env = System.getenv().filterKeys { it.startsWith("ANDROID_") || it == "PATH" }.map { "${it.key}=${it.value}" }.toTypedArray()
        val readable = TermuxInternal.SYSTEM_DIRS + listOf("/linkerconfig", "/proc", "/sys", "/dev/__properties__", TermuxInternal.libDir(c).path)
        val dirs = if (!NativeSpawn.walled) null else (listOf(dir.path) + DEVICES.map { "/dev/$it" } /* o que não existe a barreira ignora; o Android nem sempre deixa perguntar */ + readable.map { "-$it" }).toTypedArray()
        val cmd = TermuxInternal.Cmd(prog, args, env, dir.path, NativeSpawn.HARDEN or NativeSpawn.NO_INET, dirs, File(TermuxInternal.libDir(c), NativeWall.PROGRAM).path)
        val none = ParcelFileDescriptor.open(File("/dev/null"), ParcelFileDescriptor.MODE_READ_ONLY)
        val out = ParcelFileDescriptor.open(File(p.short, "gpu.log"), ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY)
        val pid = try { cmd.start(intArrayOf(none.fd, out.fd, out.fd)) } finally { none.close(); out.close() }
        if (pid <= 0) return null
        val s = Server(pid)
        thread(name = "quil-gpu-wait-$pid", isDaemon = true) { NativeWall.waitFor(pid); s.dead = true; synchronized(this) { servers.entries.removeAll { it.value === s } } }
        return s
    }

    /** Muda quando o driver da GPU ou o Android mudam: o que foi medido e guardado com o driver antigo não vale para o novo. */
    val driverId: String by lazy {
        val d = Compat.gpu()
        java.security.MessageDigest.getInstance("SHA-256").digest("${d.optString("gpu")}|${d.optString("driver")}|${android.os.Build.VERSION.INCREMENTAL}".toByteArray()).take(6).joinToString("") { "%02x".format(it) }
    }
}
