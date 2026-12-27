/* O que um programa ARM64 enxerga do processador: /proc/cpuinfo, /sys e getauxval. Depois carrega o ONNX Runtime. */
#include <dlfcn.h>
#include <stdio.h>
#include <string.h>
#include <sys/auxv.h>

static void mostra(const char *caminho, int linhas) {
    FILE *f = fopen(caminho, "r");
    if (!f) { printf("%s: nao abriu\n", caminho); return; }
    char l[256];
    int n = 0, processadores = 0, arm = 0;
    while (fgets(l, sizeof l, f)) {
        if (!strncmp(l, "processor", 9)) processadores++;
        if (strstr(l, "CPU implementer") || strstr(l, "CPU part")) arm++;
        if (n++ < linhas) printf("  %s", l);
    }
    fclose(f);
    printf("%s: %d linhas, %d 'processor', %d campos ARM\n", caminho, n, processadores, arm);
}

int main(int argc, char **argv) {
    mostra("/proc/cpuinfo", 6);
    mostra("/sys/devices/system/cpu/possible", 1);
    mostra("/sys/devices/system/cpu/present", 1);
    printf("AT_HWCAP=0x%lx AT_HWCAP2=0x%lx\n", getauxval(AT_HWCAP), getauxval(AT_HWCAP2));
    if (argc > 1) {
        printf("carregando %s ...\n", argv[1]);
        fflush(stdout);
        void *h = dlopen(argv[1], RTLD_NOW);
        printf("dlopen: %s\n", h ? "ok" : dlerror());
    }
    return 0;
}
