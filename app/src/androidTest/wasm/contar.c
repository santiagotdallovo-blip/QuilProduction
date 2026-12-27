// Ferramenta Nexus wasm "função pura" (ABI quil-wasm/1): conta palavras do campo "texto" da entrada JSON.
// clang --target=wasm32 -O2 -nostdlib -Wl,--no-entry -o contar.wasm contar.c
__attribute__((import_module("quil"), import_name("progress"))) void progress(double fraction);
static unsigned char heap[1 << 16];
static unsigned long top = 0;
__attribute__((export_name("quil_alloc"))) void *quil_alloc(unsigned long n) { void *p = heap + top; top += (n + 7) & ~7UL; return p; }
static char out[128];
static int put(char *o, int i, const char *s) { while (*s) o[i++] = *s++; return i; }
static int num(char *o, int i, unsigned long v) { char t[24]; int k = 0; do { t[k++] = '0' + v % 10; v /= 10; } while (v); while (k) o[i++] = t[--k]; return i; }
__attribute__((export_name("contar"))) unsigned long long contar(const char *p, unsigned long n) {
  progress(0.5);
  unsigned long i = 0, words = 0, chars = 0;
  const char *key = "\"texto\"";
  for (; i + 7 <= n; i++) { int k = 0; while (k < 7 && p[i + k] == key[k]) k++; if (k == 7) { i += 7; break; } }
  while (i < n && p[i] != '"') i++;
  i++;
  int inword = 0;
  for (; i < n && p[i] != '"'; i++) {
    if (p[i] == '\\') { i++; continue; }
    if ((p[i] & 0xC0) != 0x80) chars++;
    if (p[i] == ' ') inword = 0; else if (!inword) { inword = 1; words++; }
  }
  int o = put(out, 0, "{\"palavras\":"); o = num(out, o, words); o = put(out, o, ",\"caracteres\":"); o = num(out, o, chars); o = put(out, o, "}");
  return ((unsigned long long)(unsigned long)out << 32) | (unsigned long long)o;
}
