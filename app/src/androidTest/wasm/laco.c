// Ferramenta que nunca termina: o prazo do contrato (timeoutMs) tem de encerrar o processo.
static char out[4];
__attribute__((export_name("quil_alloc"))) void *quil_alloc(unsigned long n) { static char b[4096]; return b; }
__attribute__((export_name("girar"))) unsigned long long girar(const char *p, unsigned long n) { volatile unsigned long i = 0; for (;;) i++; return 0; }
