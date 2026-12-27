package com.santiovox.quilproduction.runtime

/**
 * fork + execve com descritores escolhidos (app/src/main/cpp/quil_spawn.c). Nos processos isolados (shell, Python,
 * Node) o programa herda o UID isolado de quem o inicia; no processo principal (Termux interno) herda o UID do Quil, por
 * isso lá ele sempre vai com o filtro seccomp ([HARDEN] e, sem rede, [NO_INET]).
 */
object NativeSpawn {
    init {
        System.loadLibrary("quilspawn")
    }

    /** socket(AF_INET/AF_INET6) devolve EACCES (o programa e todos os descendentes). */
    const val NO_INET = 1

    /** openat2 e io_uring_setup devolvem ENOSYS (o proot não traduziria os caminhos deles). */
    const val HARDEN = 2

    /** connect() devolve EACCES (sem DNS pelo netd e sem falar com serviços locais por socket). */
    const val NO_CONNECT = 4

    /** Sela o próprio processo (todas as threads), sem volta. Devolve 0, ou -errno. V5 §54, ver [NetSeal]. */
    @JvmStatic
    external fun sealProcess(flags: Int): Int

    /** [fds] na ordem em que o filho os recebe (0, 1, 2, ...). Devolve o pid, ou -errno. */
    @JvmStatic
    external fun spawn(path: String, argv: Array<String>, envp: Array<String>, fds: IntArray, cwd: String): Int

    /** [spawn] com o filtro seccomp de [flags]; com [wall] >= 0, pelo guardião da barreira do app (ver [NativeWall]). */
    @JvmStatic
    external fun spawnFiltered(path: String, argv: Array<String>, envp: Array<String>, fds: IntArray, cwd: String, flags: Int, wall: Int): Int

    /**
     * V5 AD-24: a versão do Landlock que este kernel oferece e o Android deixa o app usar. A partir da 2 (Linux 5.19), cada programa nativo só enxerga as
     * pastas do próprio app, por ordem do kernel; antes disso só há o proot, que não é barreira. 0 = não há.
     */
    val barrier: Int by lazy { runCatching { landlockVersion() }.getOrDefault(0) }
    const val BARRIER_MIN = 2
    val walled get() = barrier >= BARRIER_MIN
    @JvmStatic
    private external fun landlockVersion(): Int
    @JvmStatic
    external fun openWall(prog: String, args: Array<String>, out: IntArray): Int

    /** Num terminal real (sessão própria). [masterOut][0] recebe o lado mestre do PTY. Devolve o pid, ou -errno. */
    @JvmStatic
    external fun spawnPty(
        path: String, argv: Array<String>, envp: Array<String>, cwd: String, flags: Int, wall: Int, rows: Int, cols: Int, masterOut: IntArray,
    ): Int

    @JvmStatic
    external fun setWindowSize(fd: Int, rows: Int, cols: Int): Int

    /** Bloqueia até o fim: código de saída, ou 128 + sinal. */
    @JvmStatic
    external fun waitFor(pid: Int): Int

    /** SIGKILL no grupo do processo (ele e o que ele iniciou). */
    @JvmStatic
    external fun killGroup(pid: Int)

    /** Sinal ao grupo. 0 ou -errno. */
    @JvmStatic
    external fun signalGroup(pid: Int, sig: Int): Int
}
