/*
 * Quil: o Node da Alpine (musl) dentro do filtro de chamadas do Android.
 *
 * O Android manda SIGSYS quando um app usa uma chamada de sistema fora da lista dele, e o padrão do sinal é encerrar o processo. A libc da
 * Alpine, feita para o Linux comum, usa algumas dessas (as antigas, no x86_64: stat, access, poll...). Esta biblioteca, carregada antes das
 * outras (--preload), atende o sinal: refaz a chamada pela equivalente nova, que o Android aceita, ou devolve ENOSYS, e a libc segue pelo
 * caminho de reserva. Ela não abre nada que o filtro proíba: toda chamada refeita passa pelo mesmo filtro.
 *
 * Compilada por tools/node/preparar.py com o NDK, sem libc: as chamadas são diretas e o dlsym é o do próprio musl.
 */
#define _GNU_SOURCE
#include <asm/unistd.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stddef.h>
#include <ucontext.h>

extern void *dlsym(void *, const char *);

static long chama(long n, long a, long b, long c, long d, long e, long f) {
#if defined(__x86_64__)
    long r; register long r10 __asm__("r10") = d; register long r8 __asm__("r8") = e; register long r9 __asm__("r9") = f;
    __asm__ volatile("syscall" : "=a"(r) : "a"(n), "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory");
    return r;
#elif defined(__aarch64__)
    register long x8 __asm__("x8") = n; register long x0 __asm__("x0") = a; register long x1 __asm__("x1") = b; register long x2 __asm__("x2") = c;
    register long x3 __asm__("x3") = d; register long x4 __asm__("x4") = e; register long x5 __asm__("x5") = f;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory", "cc");
    return x0;
#endif
}

/* A mesma operação pela chamada nova; -ENOSYS quando não há. */
static long refaz(long n, const long *a) {
#if defined(__x86_64__)
    switch (n) {
        case __NR_open: return chama(__NR_openat, AT_FDCWD, a[0], a[1], a[2], 0, 0);
        case __NR_creat: return chama(__NR_openat, AT_FDCWD, a[0], O_CREAT | O_WRONLY | O_TRUNC, a[1], 0, 0);
        case __NR_stat: return chama(__NR_newfstatat, AT_FDCWD, a[0], a[1], 0, 0, 0);
        case __NR_lstat: return chama(__NR_newfstatat, AT_FDCWD, a[0], a[1], AT_SYMLINK_NOFOLLOW, 0, 0);
        case __NR_access: return chama(__NR_faccessat, AT_FDCWD, a[0], a[1], 0, 0, 0);
        case __NR_readlink: return chama(__NR_readlinkat, AT_FDCWD, a[0], a[1], a[2], 0, 0);
        case __NR_unlink: return chama(__NR_unlinkat, AT_FDCWD, a[0], 0, 0, 0, 0);
        case __NR_rmdir: return chama(__NR_unlinkat, AT_FDCWD, a[0], AT_REMOVEDIR, 0, 0, 0);
        case __NR_mkdir: return chama(__NR_mkdirat, AT_FDCWD, a[0], a[1], 0, 0, 0);
        case __NR_rename: return chama(__NR_renameat, AT_FDCWD, a[0], AT_FDCWD, a[1], 0, 0);
        case __NR_symlink: return chama(__NR_symlinkat, a[0], AT_FDCWD, a[1], 0, 0, 0);
        case __NR_link: return chama(__NR_linkat, AT_FDCWD, a[0], AT_FDCWD, a[1], 0, 0);
        case __NR_chmod: return chama(__NR_fchmodat, AT_FDCWD, a[0], a[1], 0, 0, 0);
        case __NR_chown: return chama(__NR_fchownat, AT_FDCWD, a[0], a[1], a[2], 0, 0);
        case __NR_pipe: return chama(__NR_pipe2, a[0], 0, 0, 0, 0, 0);
        case __NR_dup2: return a[0] == a[1] ? (chama(__NR_fcntl, a[0], F_GETFD, 0, 0, 0, 0) < 0 ? -EBADF : a[1]) : chama(__NR_dup3, a[0], a[1], 0, 0, 0, 0);
        case __NR_epoll_create: return chama(__NR_epoll_create1, 0, 0, 0, 0, 0, 0);
        case __NR_epoll_wait: return chama(__NR_epoll_pwait, a[0], a[1], a[2], a[3], 0, 8);
        case __NR_eventfd: return chama(__NR_eventfd2, a[0], 0, 0, 0, 0, 0);
        case __NR_inotify_init: return chama(__NR_inotify_init1, 0, 0, 0, 0, 0, 0);
        case __NR_getdents: return -ENOSYS;
        case __NR_poll: {
            long t[2] = {(int) a[2] / 1000, (long) ((int) a[2] % 1000) * 1000000};
            return chama(__NR_ppoll, a[0], a[1], (int) a[2] < 0 ? 0 : (long) t, 0, 8, 0);
        }
        case __NR_select: {
            long *v = (long *) a[4], t[2] = {0, 0};
            if (v) { t[0] = v[0]; t[1] = v[1] * 1000; }
            return chama(__NR_pselect6, a[0], a[1], a[2], a[3], v ? (long) t : 0, 0);
        }
        case __NR_time: {
            long t[2]; chama(__NR_clock_gettime, 0, (long) t, 0, 0, 0, 0);
            if (a[0]) *(long *) a[0] = t[0];
            return t[0];
        }
        case __NR_fork: case __NR_vfork: return chama(__NR_clone, SIGCHLD, 0, 0, 0, 0, 0);
        default: break;
    }
#endif
    (void) a; (void) n;
    return -ENOSYS;
}

static void barrada(int sinal, siginfo_t *info, void *contexto) {
    ucontext_t *u = contexto; int antes = 0; (void) sinal; (void) antes;
#if defined(__x86_64__)
    greg_t *g = u->uc_mcontext.gregs;
    long a[6] = {g[REG_RDI], g[REG_RSI], g[REG_RDX], g[REG_R10], g[REG_R8], g[REG_R9]};
    g[REG_RAX] = refaz(info->si_syscall, a);
#elif defined(__aarch64__)
    unsigned long long *g = u->uc_mcontext.regs;
    long a[6] = {(long) g[0], (long) g[1], (long) g[2], (long) g[3], (long) g[4], (long) g[5]};
    g[0] = (unsigned long long) refaz(info->si_syscall, a);
#endif
}

#if defined(__x86_64__)
__attribute__((naked)) static void volta(void) { __asm__("mov $15, %eax\n syscall"); }
#endif

struct acao { void *trata; unsigned long marcas; void (*restaura)(void); unsigned long mascara; };

/* O Node devolve todos os sinais ao padrão quando começa ("o processo pai pode ter mexido"): este fica. */
__attribute__((visibility("default"))) int sigaction(int sinal, const struct sigaction *nova, struct sigaction *velha) {
    static int (*real)(int, const struct sigaction *, struct sigaction *);
    if (sinal == SIGSYS && nova) return 0;
    if (!real) real = dlsym((void *) -1L /* RTLD_NEXT */, "sigaction");
    return real(sinal, nova, velha);
}

/* O processo filho faz o mesmo com signal(), e ainda usa chamadas antigas (dup2, open) antes de virar o outro programa. */
__attribute__((visibility("default"))) void (*signal(int sinal, void (*nova)(int)))(int) {
    static void (*(*real)(int, void (*)(int)))(int); static void (*padrao)(int);
    if (sinal == SIGSYS) return padrao;
    if (!real) real = dlsym((void *) -1L, "signal");
    return real(sinal, nova);
}

#if defined(__x86_64__)
/*
 * O fork do musl bloqueia todos os sinais e só então usa a chamada antiga: com o SIGSYS bloqueado o tratador não roda e o Android encerra o
 * processo inteiro. Aqui o filho nasce pela chamada nova. Quem usa fork no Node (uv_spawn) só troca de programa em seguida, por isso o que o
 * musl arrumaria no filho (o número da thread, as travas) não faz falta.
 */
__attribute__((visibility("default"))) int fork(void) {
    static int *(*erro)(void); long r = chama(__NR_clone, SIGCHLD, 0, 0, 0, 0, 0);
    if (r >= 0) return (int) r;
    if (!erro) erro = dlsym((void *) -1L, "__errno_location");
    *erro() = (int) -r; return -1;
}
#endif

__attribute__((constructor)) static void comeca(void) {
    struct acao s = {(void *) barrada, SA_SIGINFO | SA_NODEFER | SA_RESTART, 0, 0};
#if defined(__x86_64__)
    s.marcas |= 0x04000000 /* SA_RESTORER */; s.restaura = volta;
#endif
    chama(__NR_rt_sigaction, SIGSYS, (long) &s, 0, 8, 0, 0);
}
