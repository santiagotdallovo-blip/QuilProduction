/* Programa de console do Windows para os testes do Quil: escreve, lê o ambiente, grava um arquivo e devolve um código. Sem biblioteca C. */
#include "win.h"
static void out(const char *s) { DWORD n; int l = 0; while (s[l]) l++; WriteFile(GetStdHandle(-11), s, l, &n, 0); }
static void num(unsigned v) { char b[12]; int i = 11; b[11] = 0; do { b[--i] = '0' + v % 10; v /= 10; } while (v); out(b + i); }
void start(void) {
    char dir[260]; DWORD n; HANDLE f;
    out("QUIL-OLA "); out(sizeof(void *) == 8 ? "x64" : "x86"); out("\r\n");
    out("linha: "); out(GetCommandLineA()); out("\r\n");
    GetCurrentDirectoryA(260, dir); out("pasta: "); out(dir); out("\r\n");
    { unsigned i, p = 0, c = 0; for (i = 2; c < 2000; i++) { unsigned d; for (d = 2; d * d <= i; d++) if (i % d == 0) break; if (d * d > i) { p = i; c++; } } out("primo 2000: "); num(p); out("\r\n"); }
    f = CreateFileA("resultado.txt", 0x40000000, 0, 0, 2, 0x80, 0);
    if (f != (HANDLE)-1) { WriteFile(f, "gravado pelo programa\r\n", 23, &n, 0); CloseHandle(f); out("arquivo gravado\r\n"); } else out("nao gravou\r\n");
    ExitProcess(7);
}
