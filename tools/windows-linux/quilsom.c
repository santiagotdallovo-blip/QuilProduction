/*
 * quilsom <soquete>: lê o som do programa (48 kHz, estéreo, 16 bits) do PulseAudio e escreve na saída, em blocos de 10 ms. Em silêncio não escreve nada:
 * o Quil só gasta processador e bateria com som quando há som. Sem biblioteca nenhuma, para servir a qualquer distribuição.
 */
#if defined(__x86_64__)
enum { N_READ = 0, N_WRITE = 1, N_SOCKET = 41, N_CONNECT = 42, N_EXIT = 60, N_SLEEP = 35 };
static long sys(long n, long a, long b, long c) { long r; __asm__ volatile("syscall" : "=a"(r) : "a"(n), "D"(a), "S"(b), "d"(c) : "rcx", "r11", "memory"); return r; }
__asm__(".globl _start\n_start:\n mov %rsp,%rdi\n and $-16,%rsp\n call principal\n");
#else
enum { N_READ = 63, N_WRITE = 64, N_SOCKET = 198, N_CONNECT = 203, N_EXIT = 93, N_SLEEP = 101 };
static long sys(long n, long a, long b, long c) { register long x8 __asm__("x8") = n, x0 __asm__("x0") = a, x1 __asm__("x1") = b, x2 __asm__("x2") = c; __asm__ volatile("svc 0" : "+r"(x0) : "r"(x8), "r"(x1), "r"(x2) : "memory"); return x0; }
__asm__(".globl _start\n_start:\n mov x0, sp\n bl principal\n");
#endif
enum { BLOCO = 1920, FIM = 30 }; /* o silêncio curto entre dois sons passa inteiro: 300 ms */
static short b[BLOCO / 2];
__attribute__((used)) void principal(long *p) {
    struct { unsigned short f; char c[108]; } a = {.f = 1}; const char *s = p[0] > 1 ? (char *) p[2] : ""; int n = 0, quieto = FIM; long fd = -1;
    while (s[n] && n < 107) { a.c[n] = s[n]; n++; }
    for (int i = 0; i < 100; i++) { fd = sys(N_SOCKET, 1, 1, 0); if (fd >= 0 && sys(N_CONNECT, fd, (long) &a, 2 + n + 1) == 0) break; fd = -1; long t[2] = {0, 50000000}; sys(N_SLEEP, (long) t, 0, 0); }
    if (fd < 0) sys(N_EXIT, 1, 0, 0);
    for (;;) {
        long tem = 0, r; while (tem < BLOCO) { r = sys(N_READ, fd, (long) b + tem, BLOCO - tem); if (r == -4) continue; if (r <= 0) sys(N_EXIT, 0, 0, 0); tem += r; }
        int som = 0; for (int i = 0; i < BLOCO / 2; i++) if (b[i] > 2 || b[i] < -2) { som = 1; break; }
        if (som) quieto = 0; else if (quieto >= FIM) continue; else quieto++;
        for (long foi = 0; foi < BLOCO; foi += r) { r = sys(N_WRITE, 1, (long) b + foi, BLOCO - foi); if (r == -4) r = 0; else if (r <= 0) sys(N_EXIT, 0, 0, 0); }
    }
}
