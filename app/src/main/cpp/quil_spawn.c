/*
 * Inicia um programa num processo filho com descritores escolhidos (0, 1, 2 e os da ponte do Quil). O ProcessBuilder
 * do Java fecha todo descritor acima de 2, por isso isto existe. Usado nos processos isolados (shell, Python, Node) e,
 * desde a 4.5.0, no processo principal para o Termux interno (proot), com:
 *  - filtro seccomp opcional, montado ANTES do fork e instalado no filho antes do execve (vale para o programa e todos
 *    os descendentes, e o kernel o aplica mesmo que o proot seja enganado);
 *  - terminal real (PTY) opcional;
 *  - barreira por app (Landlock, V5 AD-24), por meio do guardião native/quilwall.
 *
 * Entre o fork e o execve o filho só faz chamadas de sistema diretas (dup2, close, setpgid/setsid, open, ioctl, prctl,
 * chdir, execve, _exit): nada de malloc nem de travas herdadas do processo pai.
 */
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/audit.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <poll.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#include "quil_child.h"

/* bits de `flags` (iguais em NativeSpawn.kt) */
#define FLAG_NO_INET 1 /* socket(AF_INET/AF_INET6) -> EACCES */
#define FLAG_HARDEN 2  /* openat2 e io_uring_setup -> ENOSYS (o proot não traduziria os caminhos deles) */
#define FLAG_NO_CONNECT 4 /* connect() -> EACCES (sem DNS pelo netd e sem falar com serviços locais por socket) */

/* Números novos são iguais nas quatro arquiteturas (a partir do 424). */
#define NR_IO_URING_SETUP 425
#define NR_OPENAT2 437

#if defined(__x86_64__)
#define NATIVE_ARCH AUDIT_ARCH_X86_64
#define NATIVE_SOCKET 41
#define NATIVE_CONNECT 42
#define NATIVE_SOCKETCALL (-1)
#define NATIVE_X32 1
#define COMPAT_ARCH AUDIT_ARCH_I386
#define COMPAT_SOCKET 359
#define COMPAT_CONNECT 362
#define COMPAT_SOCKETCALL 102
#elif defined(__aarch64__)
#define NATIVE_ARCH AUDIT_ARCH_AARCH64
#define NATIVE_SOCKET 198
#define NATIVE_CONNECT 203
#define NATIVE_SOCKETCALL (-1)
#define NATIVE_X32 0
#define COMPAT_ARCH AUDIT_ARCH_ARM
#define COMPAT_SOCKET 281
#define COMPAT_CONNECT 283
#define COMPAT_SOCKETCALL (-1)
#elif defined(__i386__)
#define NATIVE_ARCH AUDIT_ARCH_I386
#define NATIVE_SOCKET 359
#define NATIVE_CONNECT 362
#define NATIVE_SOCKETCALL 102
#define NATIVE_X32 0
#elif defined(__arm__)
#define NATIVE_ARCH AUDIT_ARCH_ARM
#define NATIVE_SOCKET 281
#define NATIVE_CONNECT 283
#define NATIVE_SOCKETCALL (-1)
#define NATIVE_X32 0
#else
#error "arquitetura sem filtro seccomp definido"
#endif

#define RET_ERRNO(e) (SECCOMP_RET_ERRNO | ((e) & SECCOMP_RET_DATA))
#define OFF_NR ((uint32_t) offsetof(struct seccomp_data, nr))
#define OFF_ARCH ((uint32_t) offsetof(struct seccomp_data, arch))
#define OFF_ARG0 ((uint32_t) offsetof(struct seccomp_data, args)) /* 32 bits de baixo (little-endian) */

static void emit(prog_t *p, uint16_t code, uint8_t jt, uint8_t jf, uint32_t k) {
    if (p->n < MAX_PROG) {
        struct sock_filter s = {code, jt, jf, k};
        p->f[p->n++] = s;
    } else {
        p->n = MAX_PROG + 1; /* marca estouro */
    }
}

#define LD(p, off) emit(p, BPF_LD | BPF_W | BPF_ABS, 0, 0, off)
#define JEQ(p, k, jt, jf) emit(p, BPF_JMP | BPF_JEQ | BPF_K, jt, jf, (uint32_t) (k))
#define RET(p, v) emit(p, BPF_RET | BPF_K, 0, 0, v)

/* Bloco de uma arquitetura: termina sempre num RET. */
static void arch_block(prog_t *p, int flags, int x32, int sock_nr, int connect_nr, int socketcall_nr) {
    LD(p, OFF_NR);
    if (x32) {
        emit(p, BPF_JMP | BPF_JGE | BPF_K, 0, 1, 0x40000000u);
        RET(p, RET_ERRNO(ENOSYS));
    }
    if (flags & FLAG_HARDEN) {
        JEQ(p, NR_OPENAT2, 0, 1);
        RET(p, RET_ERRNO(ENOSYS));
        JEQ(p, NR_IO_URING_SETUP, 0, 1);
        RET(p, RET_ERRNO(ENOSYS));
    }
    if (flags & FLAG_NO_CONNECT) {
        if (socketcall_nr >= 0) {
            JEQ(p, socketcall_nr, 0, 4);
            LD(p, OFF_ARG0);
            JEQ(p, 3 /* SYS_CONNECT */, 0, 1);
            RET(p, RET_ERRNO(EACCES));
            LD(p, OFF_NR);
        }
        JEQ(p, connect_nr, 0, 1);
        RET(p, RET_ERRNO(EACCES));
    }
    if (flags & FLAG_NO_INET) {
        if (socketcall_nr >= 0) {
            /* socketcall não deixa ler o domínio (vem por ponteiro): sem rede, nenhum socket por esse caminho */
            JEQ(p, socketcall_nr, 0, 4);
            LD(p, OFF_ARG0);
            JEQ(p, 1 /* SYS_SOCKET */, 0, 1);
            RET(p, RET_ERRNO(EACCES));
            RET(p, SECCOMP_RET_ALLOW);
        }
        JEQ(p, sock_nr, 0, 6);
        LD(p, OFF_ARG0);
        JEQ(p, AF_INET, 3, 0);
        JEQ(p, AF_INET6, 2, 0);
        JEQ(p, 17 /* AF_PACKET */, 1, 0);
        RET(p, SECCOMP_RET_ALLOW);
        RET(p, RET_ERRNO(EACCES));
    }
    RET(p, SECCOMP_RET_ALLOW);
}

static void append(prog_t *dst, const prog_t *src) {
    for (int i = 0; i < src->n && i < MAX_PROG; i++) emit(dst, src->f[i].code, src->f[i].jt, src->f[i].jf, src->f[i].k);
}

/* Monta o programa inteiro. Devolve 0, ou -1 se não coube. */
static int build_filter(prog_t *out, int flags) {
    prog_t native = {.n = 0};
    arch_block(&native, flags, NATIVE_X32, NATIVE_SOCKET, NATIVE_CONNECT, NATIVE_SOCKETCALL);
    out->n = 0;
    LD(out, OFF_ARCH);
    if (native.n > 255) return -1;
    JEQ(out, NATIVE_ARCH, 0, (uint8_t) native.n);
    append(out, &native);
#ifdef COMPAT_ARCH
    prog_t compat = {.n = 0};
    arch_block(&compat, flags, 0, COMPAT_SOCKET, COMPAT_CONNECT, COMPAT_SOCKETCALL);
    if (compat.n > 255) return -1;
    JEQ(out, COMPAT_ARCH, 0, (uint8_t) compat.n);
    append(out, &compat);
#endif
    RET(out, SECCOMP_RET_ALLOW);
    return out->n > MAX_PROG ? -1 : 0;
}

static char **to_array(JNIEnv *env, jobjectArray arr) {
    jsize n = (*env)->GetArrayLength(env, arr);
    char **out = calloc((size_t) n + 1, sizeof(char *));
    for (jsize i = 0; i < n && out; i++) {
        jstring s = (jstring) (*env)->GetObjectArrayElement(env, arr, i);
        const char *c = (*env)->GetStringUTFChars(env, s, NULL);
        out[i] = strdup(c);
        (*env)->ReleaseStringUTFChars(env, s, c);
        (*env)->DeleteLocalRef(env, s);
    }
    return out;
}

static void free_array(char **a) {
    if (!a) return;
    for (char **p = a; *p; p++) free(*p);
    free(a);
}

static char *dup_string(JNIEnv *env, jstring s) {
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    char *r = strdup(c);
    (*env)->ReleaseStringUTFChars(env, s, c);
    return r;
}

#define NR_LANDLOCK_CREATE 444

/* A versão que este kernel oferece e o Android deixa usar; 0 = nenhuma. Pergunta num filho: um filtro antigo do Android mataria quem chamasse. */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_landlockVersion(JNIEnv *env, jclass cls) {
    (void) env; (void) cls;
    pid_t pid = fork();
    if (pid == 0) {
        signal(SIGSYS, SIG_DFL);
        long v = syscall(NR_LANDLOCK_CREATE, NULL, 0, 1 /* só a versão */);
        _exit(v > 0 && v < 100 ? (int) v : 0);
    }
    int st = 0;
    if (pid < 0) return 0;
    while (waitpid(pid, &st, 0) < 0) if (errno != EINTR) return 0;
    return WIFEXITED(st) ? WEXITSTATUS(st) : 0;
}

/*
 * Barreira por app (V5 AD-24). O proot traduz caminhos, mas não é barreira: um programa que o contorne alcançaria os arquivos de todos os apps do Quil,
 * que são do mesmo usuário do Android. O guardião (native/quilwall/quilwall.c) é um processo pequeno que se restringe pelo Landlock às pastas de um app e
 * inicia, já lá dentro, os programas dele. Todos ficam no mesmo cercado: enxergam-se entre si (ps, kill, X11, Wine) e não alcançam nada de fora.
 */
static int write_all(int fd, const void *p, size_t n) {
    const char *c = p;
    while (n > 0) {
        ssize_t w = send(fd, c, n, MSG_NOSIGNAL);
        if (w < 0 && errno == EINTR) continue;
        if (w <= 0) return -1;
        c += w; n -= (size_t) w;
    }
    return 0;
}

static int read_int(int fd, int timeout_ms, int32_t *out) {
    struct pollfd pf = {.fd = fd, .events = POLLIN};
    int r;
    while ((r = poll(&pf, 1, timeout_ms)) < 0 && errno == EINTR) {}
    if (r <= 0) return -1;
    while ((r = (int) recv(fd, out, sizeof(*out), MSG_WAITALL)) < 0 && errno == EINTR) {}
    return r == sizeof(*out) ? 0 : -1;
}

/* Devolve o pid (um filho do Quil, como num fork comum), -errno do início, ou -EPIPE se o guardião se foi. */
static int ask_wall(int sock, const char *path, const char *cwd, const char *pty_name, char **argv, char **envp, const int *fds, int nfds, prog_t *prog, int flags, int pty) {
    struct wall_request h = {.magic = WALL_MAGIC, .nfds = (uint32_t) nfds, .filters = flags ? (uint32_t) prog->n : 0, .flags = flags, .pty = pty};
    size_t size = strlen(path) + strlen(cwd) + strlen(pty_name) + 3;
    for (char **p = argv; *p; p++) { size += strlen(*p) + 1; h.argc++; }
    for (char **p = envp; *p; p++) { size += strlen(*p) + 1; h.envc++; }
    size += h.filters * sizeof(struct sock_filter);
    if (size > 8 * 1024 * 1024) return -E2BIG;
    h.bytes = (uint32_t) size;
    char *b = malloc(size), *c = b;
    if (!b) return -ENOMEM;
    memcpy(c, prog->f, h.filters * sizeof(struct sock_filter)); c += h.filters * sizeof(struct sock_filter);
#define PUT(s) do { size_t l = strlen(s) + 1; memcpy(c, s, l); c += l; } while (0)
    PUT(path); PUT(cwd); PUT(pty_name);
    for (char **p = argv; *p; p++) PUT(*p);
    for (char **p = envp; *p; p++) PUT(*p);
#undef PUT
    struct iovec v = {.iov_base = &h, .iov_len = sizeof(h)};
    union { char b[CMSG_SPACE(sizeof(int) * MAX_FDS)]; struct cmsghdr align; } u;
    struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1};
    if (nfds > 0) {
        memset(&u, 0, sizeof(u));
        m.msg_control = u.b; m.msg_controllen = CMSG_SPACE(sizeof(int) * (size_t) nfds);
        struct cmsghdr *k = CMSG_FIRSTHDR(&m);
        k->cmsg_level = SOL_SOCKET; k->cmsg_type = SCM_RIGHTS; k->cmsg_len = CMSG_LEN(sizeof(int) * (size_t) nfds);
        memcpy(CMSG_DATA(k), fds, sizeof(int) * (size_t) nfds);
    }
    ssize_t w;
    while ((w = sendmsg(sock, &m, MSG_NOSIGNAL)) < 0 && errno == EINTR) {}
    int ok = w == sizeof(h) && write_all(sock, b, size) == 0;
    free(b);
    int32_t pid = 0;
    if (!ok || read_int(sock, 20000, &pid) != 0) return -EPIPE;
    if (pid <= 0) return pid < 0 ? pid : -EPIPE;
    /* o número vem de um processo menos confiável: só vale se for mesmo um filho nosso */
    siginfo_t si;
    return waitid(P_PID, (id_t) pid, &si, WEXITED | WNOHANG | WNOWAIT) == 0 ? pid : -EPIPE;
}

/* Abre o guardião [prog] de um app. Devolve o pid; out[0] recebe o soquete. -errno se não deu (nunca roda nada sem a barreira). */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_openWall(JNIEnv *env, jclass cls, jstring prog, jobjectArray args, jintArray out) {
    (void) cls;
    int s[2];
    if (socketpair(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0, s) != 0) return -errno;
    char *path = dup_string(env, prog), **a = to_array(env, args);
    char *none[] = {NULL};
    prog_t empty = {.n = 0};
    int fds[1] = {s[1]};
    pid_t pid = path && a ? fork() : -1;
    if (pid == 0) child_exec(path, a, none, "/", fds, 1, &empty, 0);
    int err = pid < 0 ? errno : 0;
    free(path); free_array(a); close(s[1]);
    int32_t ready = -ECHILD;
    if (pid > 0 && read_int(s[0], 10000, &ready) != 0) ready = -ECHILD;
    if (pid < 0 || ready != 0) {
        close(s[0]);
        if (pid > 0) { kill(pid, SIGKILL); while (waitpid(pid, NULL, 0) < 0 && errno == EINTR) {} }
        return pid < 0 ? -(err ? err : ENOMEM) : ready < 0 ? ready : -ECHILD;
    }
    jint fd = s[0];
    (*env)->SetIntArrayRegion(env, out, 0, 1, &fd);
    return pid;
}

static jint do_spawn(JNIEnv *env, jstring path, jobjectArray argv, jobjectArray envp, jintArray fds, jstring cwd, jint flags, jint wall) {
    jsize nfds = (*env)->GetArrayLength(env, fds);
    if (nfds > MAX_FDS) return -EINVAL;
    jint map[MAX_FDS];
    (*env)->GetIntArrayRegion(env, fds, 0, nfds, map);
    prog_t prog;
    if (flags && build_filter(&prog, flags) != 0) return -E2BIG;
    char *prog_path = dup_string(env, path), *wd = dup_string(env, cwd);
    char **a = to_array(env, argv), **e = to_array(env, envp);
    if (!prog_path || !wd || !a || !e) {
        free(prog_path); free(wd); free_array(a); free_array(e);
        return -ENOMEM;
    }
    if (wall >= 0) {
        int r = ask_wall(wall, prog_path, wd, "", a, e, map, nfds, &prog, flags, 0);
        free(prog_path); free(wd); free_array(a); free_array(e);
        return r;
    }
    pid_t pid = fork();
    if (pid == 0) child_exec(prog_path, a, e, wd, map, nfds, &prog, flags);
    int err = errno;
    free(prog_path); free(wd); free_array(a); free_array(e);
    return pid > 0 ? pid : -err;
}

/* Devolve o pid, ou -errno. fds[i] vira o descritor i no filho; o processo ganha um grupo próprio. */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_spawn(JNIEnv *env, jclass cls, jstring path, jobjectArray argv,
                                                           jobjectArray envp, jintArray fds, jstring cwd) {
    (void) cls;
    return do_spawn(env, path, argv, envp, fds, cwd, 0, -1);
}

/* Igual a spawn, com o filtro seccomp de [flags] e, com [wall] >= 0, pelo guardião da barreira do app (o soquete de openWall). */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_spawnFiltered(JNIEnv *env, jclass cls, jstring path,
                                                                   jobjectArray argv, jobjectArray envp, jintArray fds,
                                                                   jstring cwd, jint flags, jint wall) {
    (void) cls;
    return do_spawn(env, path, argv, envp, fds, cwd, flags, wall);
}

/*
 * Programa num terminal real: o filho abre uma sessão própria com o lado escravo do PTY como terminal de controle.
 * Devolve o pid (ou -errno); out[0] recebe o lado mestre (com FD_CLOEXEC), que o chamador passa a possuir.
 */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_spawnPty(JNIEnv *env, jclass cls, jstring path,
                                                              jobjectArray argv, jobjectArray envp, jstring cwd,
                                                              jint flags, jint wall, jint rows, jint cols, jintArray out) {
    (void) cls;
    prog_t prog;
    if (flags && build_filter(&prog, flags) != 0) return -E2BIG;
    int master = posix_openpt(O_RDWR | O_NOCTTY);
    if (master < 0) return -errno;
    fcntl(master, F_SETFD, FD_CLOEXEC);
    char name[128];
    if (grantpt(master) != 0 || unlockpt(master) != 0 || ptsname_r(master, name, sizeof(name)) != 0) {
        int err = errno;
        close(master);
        return -err;
    }
    struct termios t;
    if (tcgetattr(master, &t) == 0) {
        t.c_iflag |= IUTF8;
        tcsetattr(master, TCSANOW, &t);
    }
    struct winsize ws = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
    ioctl(master, TIOCSWINSZ, &ws);
    char *prog_path = dup_string(env, path), *wd = dup_string(env, cwd);
    char **a = to_array(env, argv), **e = to_array(env, envp);
    if (!prog_path || !wd || !a || !e) {
        free(prog_path); free(wd); free_array(a); free_array(e);
        close(master);
        return -ENOMEM;
    }
    pid_t pid;
    if (wall >= 0) {
        int r = ask_wall(wall, prog_path, wd, name, a, e, NULL, 0, &prog, flags, 1);
        errno = r < 0 ? -r : 0;
        pid = r < 0 ? -1 : r;
    } else pid = fork();
    if (pid == 0) child_exec_pty(prog_path, a, e, wd, name, &prog, flags);
    int err = errno;
    free(prog_path); free(wd); free_array(a); free_array(e);
    if (pid < 0) {
        close(master);
        return -err;
    }
    jint m = master;
    (*env)->SetIntArrayRegion(env, out, 0, 1, &m);
    return pid;
}

/* Novo tamanho do terminal (o kernel manda SIGWINCH ao grupo em primeiro plano). */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_setWindowSize(JNIEnv *env, jclass cls, jint fd, jint rows, jint cols) {
    (void) env; (void) cls;
    struct winsize ws = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
    return ioctl(fd, TIOCSWINSZ, &ws) == 0 ? 0 : -errno;
}

/* Espera o fim: código de saída, ou 128 + sinal. */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_waitFor(JNIEnv *env, jclass cls, jint pid) {
    (void) env; (void) cls;
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) return -errno;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

/* Mata o grupo inteiro (o programa e o que ele tiver iniciado). */
JNIEXPORT void JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_killGroup(JNIEnv *env, jclass cls, jint pid) {
    (void) env; (void) cls;
    if (pid <= 0) return;
    kill(-pid, SIGKILL);
    kill(pid, SIGKILL);
}

/* Sinal ao grupo (SIGINT, SIGTERM...): para "Ctrl+C" fora do terminal e encerramento educado. */
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_signalGroup(JNIEnv *env, jclass cls, jint pid, jint sig) {
    (void) env; (void) cls;
    if (pid <= 0 || sig <= 0 || sig >= 64) return -EINVAL;
    return kill(-pid, sig) == 0 ? 0 : -errno;
}

/*
 * V5 §54 — sela o PRÓPRIO processo (todas as threads, com TSYNC), sem volta: usado no processo dos apps sem permissão
 * de rede. Com NO_INET + NO_CONNECT o kernel recusa socket(AF_INET/AF_INET6/AF_PACKET) e connect(), então nem o
 * WebRTC/WebSocket do Chromium (que abre os soquetes dentro deste processo) nem a resolução de nomes pelo netd
 * (connect no socket local dnsproxyd) conseguem sair. Devolve 0, ou -errno.
 */
#ifndef SECCOMP_SET_MODE_FILTER
#define SECCOMP_SET_MODE_FILTER 1
#endif
#ifndef SECCOMP_FILTER_FLAG_TSYNC
#define SECCOMP_FILTER_FLAG_TSYNC 1
#endif
JNIEXPORT jint JNICALL
Java_com_santiovox_quilproduction_runtime_NativeSpawn_sealProcess(JNIEnv *env, jclass cls, jint flags) {
    (void) env; (void) cls;
    prog_t prog;
    if (build_filter(&prog, flags) != 0) return -E2BIG;
    struct sock_fprog fprog = {.len = (unsigned short) prog.n, .filter = prog.f};
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) return -errno;
    long r = syscall(__NR_seccomp, SECCOMP_SET_MODE_FILTER, SECCOMP_FILTER_FLAG_TSYNC, &fprog);
    if (r < 0) return -errno;
    if (r > 0) return -EAGAIN; /* uma thread não pôde ser sincronizada (r é o id dela) */
    return 0;
}
