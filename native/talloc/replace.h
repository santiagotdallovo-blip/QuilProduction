/* O que o talloc.c espera do lib/replace do Samba, para o Android (API 26+). Só este arquivo é do Quil; talloc.c e talloc.h são os originais. */
#ifndef QUIL_REPLACE_H
#define QUIL_REPLACE_H
#include <errno.h>
#include <limits.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <unistd.h>
#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 5
#define TALLOC_BUILD_VERSION_RELEASE 0
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_VA_COPY 1
#define HAVE_SYS_AUXV_H 1
#define HAVE_GETAUXVAL 1
#define _PUBLIC_
#ifndef MIN
#define MIN(a, b) ((a) < (b) ? (a) : (b))
#endif
#ifndef MAX
#define MAX(a, b) ((a) > (b) ? (a) : (b))
#endif
/* a libc do Android não tem memset_explicit: a barreira impede o compilador de tirar a limpeza */
static inline void *memset_explicit(void *p, int c, size_t n) { memset(p, c, n); __asm__ __volatile__("" : : "r"(p) : "memory"); return p; }
#endif
