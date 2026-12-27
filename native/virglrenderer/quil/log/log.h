/* o NDK chama este cabeçalho da plataforma de android/log.h */
#pragma once
#include <android/log.h>
#ifndef LOG_PRI
#define LOG_PRI(p, tag, ...) __android_log_print(p, tag, __VA_ARGS__)
#endif
