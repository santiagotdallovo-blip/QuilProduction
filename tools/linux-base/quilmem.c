/*
 * Quil: memória executável que o Android nega por engano.
 *
 * Java, Mono e outros geradores de código pedem uma página comum e depois a tornam executável (mprotect). O Android proíbe isso só na pilha,
 * mas o kernel junta mapeamentos vizinhos iguais: quando a página nasce encostada na pilha da thread, os dois viram um só, e a recusa cai na
 * página também (medido: 13 de 40 partidas do OpenJDK na Alpine, cuja libc não marca as pilhas). Dar um nome ao pedaço o separa da pilha.
 *
 * Vai em LD_PRELOAD no Linux do Quil. Só age quando o mprotect volta com EACCES; a decisão continua sendo do Android.
 */
#include <asm/unistd.h>
#include <errno.h>
#include <stddef.h>
extern long syscall(long, ...);
extern int *__errno_location(void);
#define PROT_EXEC 4
#define PR_SET_VMA 0x53564d41

__attribute__((visibility("default"))) int mprotect(void *p, size_t n, int prot) {
    long r = syscall(__NR_mprotect, p, n, prot);
    if (r < 0 && *__errno_location() == EACCES && (prot & PROT_EXEC)) {
        if (syscall(__NR_prctl, PR_SET_VMA, 0L, p, n, "codigo") == 0) r = syscall(__NR_mprotect, p, n, prot);
        else *__errno_location() = EACCES;
    }
    return (int) r;
}
