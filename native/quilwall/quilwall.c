/*
 * Guardião da barreira por app do Quil Production (V5 AD-24).
 *
 * Uso: quilwall <versão do Landlock> <pasta>...   com o soquete do Quil no descritor 0. Uma pasta com "-" na frente (-/pasta) é só para ler e executar.
 *
 * Restringe a si mesmo às pastas dadas e fica esperando pedidos (quil_child.h). Cada programa nasce daqui, então já nasce dentro da barreira, no mesmo
 * cercado dos outros programas do app; mas é filho do Quil (CLONE_PARENT), que espera por ele e o encerra como a qualquer outro. Termina quando o Quil
 * fecha o soquete ou morre. Não lê nada além do soquete e não abre nenhum arquivo depois de restrito.
 */
#include <sched.h>
#include <signal.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include "quil_child.h"

/* Números novos são iguais nas quatro arquiteturas (a partir do 424). */
#define NR_LANDLOCK_CREATE 444
#define NR_LANDLOCK_ADD 445
#define NR_LANDLOCK_RESTRICT 446
#define LL_EXECUTE (1ULL << 0)
#define LL_WRITE_FILE (1ULL << 1)
#define LL_READ_FILE (1ULL << 2)
#define LL_READ_DIR (1ULL << 3)
#define LL_ALL_V2 ((1ULL << 14) - 1)
#define LL_TRUNCATE (1ULL << 14)
#define LL_IOCTL_DEV (1ULL << 15)
#define LL_SCOPE_ABSTRACT_UNIX 1ULL
#define LL_SCOPE_SIGNAL 2ULL
struct ll_ruleset { uint64_t fs, net, scoped; };
struct ll_path { uint64_t access; int32_t fd; } __attribute__((packed));

static int restrict_to(int version, char **dirs) {
    if (version < 2) return -ENOSYS;
    /* todo direito que o kernel conhece fica negado fora das pastas; um kernel antigo recusaria os campos e bits que não conhece */
    struct ll_ruleset r = {.fs = LL_ALL_V2 | (version >= 3 ? LL_TRUNCATE : 0) | (version >= 5 ? LL_IOCTL_DEV : 0), .net = 0,
                           .scoped = version >= 6 ? LL_SCOPE_ABSTRACT_UNIX | LL_SCOPE_SIGNAL : 0};
    int fd = (int) syscall(NR_LANDLOCK_CREATE, &r, version >= 6 ? sizeof(r) : version >= 4 ? 16 : 8, 0);
    if (fd < 0) return -errno;
    for (; *dirs; dirs++) {
        int only = **dirs == '-', p = open(*dirs + only, O_PATH | O_CLOEXEC);
        if (p < 0) continue; /* não existe neste aparelho */
        struct stat st;
        struct ll_path a = {.access = only ? LL_EXECUTE | LL_READ_FILE | LL_READ_DIR : r.fs, .fd = p};
        const uint64_t file = LL_EXECUTE | LL_WRITE_FILE | LL_READ_FILE | LL_TRUNCATE | LL_IOCTL_DEV;
        int known = fstat(p, &st) == 0; /* há dispositivo em que o Android não deixa o app perguntar o que é: tenta como pasta e, se não for, como arquivo */
        if (known && !S_ISDIR(st.st_mode)) a.access &= file;
        long e = syscall(NR_LANDLOCK_ADD, fd, 1 /* caminho */, &a, 0);
        if (e != 0 && errno == EINVAL && !known) { a.access &= file; e = syscall(NR_LANDLOCK_ADD, fd, 1, &a, 0); }
        if (e != 0) return -errno;
        close(p);
    }
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0 || syscall(NR_LANDLOCK_RESTRICT, fd, 0) != 0) return -errno;
    close(fd);
    return 0;
}

static int all(int write_side, char *p, size_t n) {
    while (n > 0) {
        ssize_t r = write_side ? send(0, p, n, MSG_NOSIGNAL) : recv(0, p, n, 0);
        if (r < 0 && errno == EINTR) continue;
        if (r <= 0) return -1;
        p += r; n -= (size_t) r;
    }
    return 0;
}

static int answer(int32_t v) { return all(1, (char *) &v, sizeof(v)); }

/* O próximo texto do pedido, ou NULL se ele acabou antes. */
static char *next(char **at, char *end) {
    char *s = *at, *z = s < end ? memchr(s, 0, (size_t) (end - s)) : NULL;
    if (!z) return NULL;
    *at = z + 1;
    return s;
}

static int serve(void) {
    struct wall_request h;
    int fds[MAX_FDS], nfds = 0;
    union { char b[CMSG_SPACE(sizeof(int) * MAX_FDS)]; struct cmsghdr align; } u;
    struct iovec v = {.iov_base = &h, .iov_len = sizeof(h)};
    struct msghdr m = {.msg_iov = &v, .msg_iovlen = 1, .msg_control = u.b, .msg_controllen = sizeof(u.b)};
    ssize_t r;
    while ((r = recvmsg(0, &m, MSG_CMSG_CLOEXEC)) < 0 && errno == EINTR) {}
    if (r <= 0) return -1;
    for (struct cmsghdr *k = CMSG_FIRSTHDR(&m); k; k = CMSG_NXTHDR(&m, k)) if (k->cmsg_level == SOL_SOCKET && k->cmsg_type == SCM_RIGHTS) {
        nfds = (int) ((k->cmsg_len - CMSG_LEN(0)) / sizeof(int));
        memcpy(fds, CMSG_DATA(k), sizeof(int) * (size_t) nfds);
    }
    if ((size_t) r < sizeof(h) && all(0, (char *) &h + r, sizeof(h) - (size_t) r) != 0) return -1;
    if (h.magic != WALL_MAGIC || h.bytes > 8 * 1024 * 1024 || h.filters > MAX_PROG || h.argc > h.bytes || h.envc > h.bytes || (int) h.nfds != nfds) return -1;
    char *b = malloc(h.bytes ? h.bytes : 1), **list = calloc((size_t) h.argc + h.envc + 2, sizeof(char *));
    if (!b || !list || all(0, b, h.bytes) != 0) return -1;
    prog_t prog = {.n = (int) h.filters};
    size_t f = h.filters * sizeof(struct sock_filter);
    if (f > h.bytes) return -1;
    memcpy(prog.f, b, f);
    char *at = b + f, *end = b + h.bytes, **argv = list, **envp = list + h.argc + 1;
    char *path = next(&at, end), *cwd = next(&at, end), *pty = next(&at, end);
    int ok = path && cwd && pty;
    for (uint32_t i = 0; ok && i < h.argc; i++) ok = (argv[i] = next(&at, end)) != NULL;
    for (uint32_t i = 0; ok && i < h.envc; i++) ok = (envp[i] = next(&at, end)) != NULL;
    if (!ok) return -1;
    long pid = syscall(__NR_clone, CLONE_PARENT | SIGCHLD, 0, 0, 0, 0);
    if (pid == 0) {
        if (h.pty) child_exec_pty(path, argv, envp, cwd, pty, &prog, h.flags);
        else child_exec(path, argv, envp, cwd, fds, nfds, &prog, h.flags);
    }
    int32_t out = pid > 0 ? (int32_t) pid : -errno;
    for (int i = 0; i < nfds; i++) close(fds[i]);
    free(b); free(list);
    return answer(out);
}

int main(int argc, char **argv) {
    if (argc < 3) return 2;
    /* os programas do app não podem ler nem comandar o guardião pela depuração */
    prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);
    int e = restrict_to(atoi(argv[1]), argv + 2);
    if (answer(e) != 0 || e != 0) return 3;
    while (serve() == 0) {}
    return 0;
}
