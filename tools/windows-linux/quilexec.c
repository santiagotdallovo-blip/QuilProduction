/* quilexec.so — usada com LD_PRELOAD pelo Wine dentro do Linux do Quil (domínio público / CC0, feita para o Quil).
 *
 * O Android (SELinux, `execmod`) não deixa um app tornar executável uma página de arquivo que ele alterou na memória. O Wine faz isso com toda DLL: mapeia
 * o arquivo, corrige os endereços e só então pede PROT_EXEC. Aqui, quando o pedido é recusado, o trecho é copiado para memória anônima (que pode ser
 * executável, como a de qualquer JIT) e posto no mesmo endereço de uma vez só, sem instante em que outra linha veja o trecho vazio.
 * Nenhuma proteção é retirada: o conteúdo é o mesmo e a permissão final é exatamente a que o programa pediu.
 *
 * Sem cabeçalhos nem libc na compilação: serve em qualquer distribuição glibc ou musl da mesma arquitetura. Gerar: python tools/windows-linux/gerar.py */
typedef unsigned long ul;
extern int *__errno_location(void);
enum { P_READ = 1, P_WRITE = 2, P_EXEC = 4, ACCES = 13 };
#if defined(__x86_64__)
enum { N_MMAP = 9, N_MPROTECT = 10, N_MUNMAP = 11, N_MREMAP = 25 };
static long sys(long n, ul a, ul b, ul c, ul d, ul e, ul f) {
    long r; register ul r10 __asm__("r10") = d, r8 __asm__("r8") = e, r9 __asm__("r9") = f;
    __asm__ volatile("syscall" : "=a"(r) : "a"(n), "D"(a), "S"(b), "d"(c), "r"(r10), "r"(r8), "r"(r9) : "rcx", "r11", "memory");
    return r;
}
static void copy(void *to, const void *from, ul n) { __asm__ volatile("rep movsb" : "+D"(to), "+S"(from), "+c"(n) : : "memory"); }
static void flush(ul a, ul b) { (void)a; (void)b; }
#elif defined(__aarch64__)
enum { N_MMAP = 222, N_MPROTECT = 226, N_MUNMAP = 215, N_MREMAP = 216 };
static long sys(long n, ul a, ul b, ul c, ul d, ul e, ul f) {
    register long x8 __asm__("x8") = n; register ul x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c, x3 __asm__("x3") = d, x4 __asm__("x4") = e, x5 __asm__("x5") = f;
    __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5) : "memory");
    return (long)x0;
}
static void copy(void *to, const void *from, ul n) { ul *t = to; const ul *f = from; for (n /= 16; n; n--) { __asm__ volatile("ldp x9, x10, [%1], #16\n stp x9, x10, [%0], #16" : "+r"(t), "+r"(f) : : "x9", "x10", "memory"); } }
static void flush(ul a, ul b) { __builtin___clear_cache((char *)a, (char *)b); }
#endif
static int fail(long r) { *__errno_location() = (int)-r; return -1; }

__attribute__((visibility("default"))) int mprotect(void *addr, ul len, int prot) {
    long r = sys(N_MPROTECT, (ul)addr, len, prot, 0, 0, 0);
    if (r == 0) return 0;
    if (r != -ACCES || !(prot & P_EXEC) || !len) return fail(r);
    ul at = (ul)addr, size = (len + 4095) & ~4095UL; /* em páginas de 16 KB o endereço já vem alinhado e o tamanho sobe abaixo */
#if defined(__aarch64__)
    size = (len + 16383) & ~16383UL;
    if (sys(N_MPROTECT, at, size, P_READ | P_WRITE, 0, 0, 0) != 0) size = (len + 4095) & ~4095UL;
#endif
    if (sys(N_MPROTECT, at, size, P_READ | P_WRITE, 0, 0, 0) != 0) return fail(r);
    long tmp = sys(N_MMAP, 0, size, P_READ | P_WRITE, 0x22 /* PRIVATE | ANONYMOUS */, (ul)-1, 0);
    if (tmp < 0 && tmp > -4096) return fail(tmp);
    copy((void *)tmp, addr, size);
    long m = sys(N_MREMAP, tmp, size, size, 3 /* MAYMOVE | FIXED */, at, 0);
    if (m < 0 && m > -4096) { sys(N_MUNMAP, tmp, size, 0, 0, 0, 0); return fail(m); }
    r = sys(N_MPROTECT, at, size, prot, 0, 0, 0);
    if (r != 0) return fail(r);
    flush(at, at + size);
    return 0;
}
