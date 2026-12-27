// Ferramenta Nexus wasm "comando WASI" (handler _start): lê a entrada JSON, tenta abrir um arquivo (o Quil nega: sem disco)
// e escreve {"bytes":N,"abrirArquivo":errno}. clang --target=wasm32 -O2 -nostdlib -Wl,--entry=_start -o eco.wasm eco.c
typedef struct { void *buf; unsigned long len; } iov;
__attribute__((import_module("wasi_snapshot_preview1"), import_name("fd_read"))) int fd_read(int, iov *, int, unsigned long *);
__attribute__((import_module("wasi_snapshot_preview1"), import_name("fd_write"))) int fd_write(int, iov *, int, unsigned long *);
__attribute__((import_module("wasi_snapshot_preview1"), import_name("path_open"))) int path_open(int, int, const char *, unsigned long, int, unsigned long long, unsigned long long, int, int *);
__attribute__((import_module("wasi_snapshot_preview1"), import_name("proc_exit"))) void proc_exit(int);
static char in[65536];
static char out[128];
static int num(char *o, int i, unsigned long v) { char t[24]; int k = 0; do { t[k++] = '0' + v % 10; v /= 10; } while (v); while (k) o[i++] = t[--k]; return i; }
static int put(char *o, int i, const char *s) { while (*s) o[i++] = *s++; return i; }
void _start(void) {
  unsigned long total = 0, got = 0;
  do { iov v = { in + total, sizeof in - total }; if (fd_read(0, &v, 1, &got)) proc_exit(2); total += got; } while (got && total < sizeof in);
  int fd = -1;
  int e = path_open(3, 0, "/etc/hosts", 10, 0, 0, 0, 0, &fd);
  int o = put(out, 0, "{\"bytes\":"); o = num(out, o, total); o = put(out, o, ",\"abrirArquivo\":"); o = num(out, o, (unsigned long)e); o = put(out, o, "}\n");
  iov w = { out, (unsigned long)o };
  unsigned long n;
  fd_write(1, &w, 1, &n);
  if (in[0] != '{') proc_exit(3);
}
