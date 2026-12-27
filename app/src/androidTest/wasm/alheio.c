// Importa uma função que o Quil não oferece: a ligação tem de falhar com mensagem clara.
__attribute__((import_module("env"), import_name("abrir_socket"))) int abrir_socket(int);
__attribute__((export_name("quil_alloc"))) void *quil_alloc(unsigned long n) { static char b[4096]; return b; }
__attribute__((export_name("usar"))) unsigned long long usar(const char *p, unsigned long n) { return (unsigned long long)abrir_socket(1); }
