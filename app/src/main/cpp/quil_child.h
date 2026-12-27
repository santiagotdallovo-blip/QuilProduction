/*
 * O que o filho faz entre o fork e o exec: usado pelo Quil (quil_spawn.c) e pelo guardião da barreira por app (native/quilwall/quilwall.c).
 * Só chamadas permitidas depois de um fork (async-signal-safe).
 */
#ifndef QUIL_CHILD_H
#define QUIL_CHILD_H
#include <errno.h>
#include <fcntl.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <stdint.h>
#include <stdlib.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/syscall.h>
#include <termios.h>
#include <unistd.h>

#define MAX_FDS 8
#define MAX_PROG 96

typedef struct {
    struct sock_filter f[MAX_PROG];
    int n;
} prog_t;

/* No filho: fecha todos os descritores a partir de [from]. */
static void close_from(int from) {
    long max = sysconf(_SC_OPEN_MAX);
    if (max < 0 || max > 65536) max = 65536;
    for (int fd = from; fd < max; fd++) close(fd);
}

/* No filho: instala o filtro já montado. */
static void install_filter(const prog_t *prog, int flags) {
    if (!flags) return;
    struct sock_fprog fprog = {.len = (unsigned short) prog->n, .filter = (struct sock_filter *) prog->f};
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) _exit(126);
    if (prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &fprog, 0, 0) != 0) _exit(126);
}

/* Programa com descritores: fds[i] vira o descritor i; o processo ganha um grupo próprio. Não volta. */
static void child_exec(const char *path, char **argv, char **envp, const char *cwd, const int *fds, int nfds, prog_t *prog, int flags) {
    setpgid(0, 0);
    /* primeiro tira todos de 0..MAX_FDS (podem se sobrepor), depois coloca cada um no lugar */
    int tmp[MAX_FDS];
    for (int i = 0; i < nfds; i++) {
        tmp[i] = fcntl(fds[i], F_DUPFD, 64);
        if (tmp[i] < 0) _exit(127);
    }
    for (int i = 0; i < nfds; i++) {
        if (dup2(tmp[i], i) < 0) _exit(127);
    }
    /* nada além dos descritores pedidos chega ao programa */
    close_from(nfds);
    if (chdir(cwd) != 0) _exit(127);
    install_filter(prog, flags);
    execve(path, argv, envp);
    _exit(127);
}

/* Programa num terminal: sessão própria, com o lado escravo [pty] como terminal de controle. Não volta. */
static void child_exec_pty(const char *path, char **argv, char **envp, const char *cwd, const char *pty, prog_t *prog, int flags) {
    if (setsid() < 0) _exit(127);
    int slave = open(pty, O_RDWR);
    if (slave < 0) _exit(127);
    ioctl(slave, TIOCSCTTY, 0);
    if (dup2(slave, 0) < 0 || dup2(slave, 1) < 0 || dup2(slave, 2) < 0) _exit(127);
    close_from(3);
    if (chdir(cwd) != 0) _exit(127);
    install_filter(prog, flags);
    execve(path, argv, envp);
    _exit(127);
}

/* Pedido ao guardião: cabeçalho (com os descritores), o filtro e os textos, cada um terminado em zero: programa, pasta, terminal, argv, envp. */
#define WALL_MAGIC 0x5157414cu
struct wall_request { uint32_t magic, bytes, argc, envc, nfds, filters; int32_t flags, pty; };
#endif
