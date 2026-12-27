/*
 * Quil: carregada antes das outras no Python (LD_PRELOAD) e no Node (--preload do musl), só onde o Android nega o shell do sistema a
 * processos isolados (Android 14; ver quil.h). Quando abrir um programa de /system/bin falha por isso, abre o equivalente que vem no APK.
 * Onde o sistema permite, nada muda: a primeira tentativa é sempre a do próprio programa.
 */
#include <errno.h>
#include <stddef.h>
#include "quil.h"

extern void *dlsym(void *, const char *);
extern char **environ;
#define PUBLICA __attribute__((visibility("default")))
#ifdef QUIL_MUSL
extern int *__errno_location(void);
#undef errno
#define errno (*__errno_location())
#endif

static int (*abre)(const char *, char *const *, char *const *);
static int (*procura)(const char *, char *const *);

/* antes de o programa começar: depois de um fork não se chama dlsym */
__attribute__((constructor)) static void comeca(void) {
    abre = dlsym((void *) -1L /* RTLD_NEXT em 64 bits */, "execve");
    procura = dlsym((void *) -1L, "execvp");
}

static int reserva(const char *nome, char *const *args, char *const *amb) {
    int e = errno;
    if (e == EACCES || e == ENOENT) {
        const char *own = quil_own(nome);
        if (own) abre(own, args, amb);
        errno = e;
    }
    return -1;
}

PUBLICA int execve(const char *nome, char *const args[], char *const amb[]) {
    abre(nome, args, amb);
    return reserva(nome, args, amb);
}
PUBLICA int execv(const char *nome, char *const args[]) { return execve(nome, args, environ); }
PUBLICA int execvp(const char *nome, char *const args[]) {
    procura(nome, args);
    return reserva(nome, args, environ);
}
