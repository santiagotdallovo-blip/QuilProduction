/* Quil: o Android 14 nega a processos isolados o /system/bin/sh e o toybox do sistema (sepolicy: shell_exec e
 * toolbox_exec tiram isolated_app_all; o 12, o 13, o 15 e o 17 permitem). Estes dois programas do AOSP vao no APK e
 * so entram quando o sistema nega o dele. Um comando que a busca normal nao achou, ou que o sistema nega, cai aqui. */
#ifndef QUIL_H
#define QUIL_H
/* caminho do programa do Quil que atende [nome] ("sh", "ls", "/system/bin/ls"...), ou NULL se nao ha */
const char *quil_own(const char *nome);
#endif
