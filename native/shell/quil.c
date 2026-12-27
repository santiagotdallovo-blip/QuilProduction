#include "quil.h"
#include <string.h>
#include <unistd.h>
#include "generated/config.h"

#define NEWTOY(nome, opcoes, sinais) #nome,
#define OLDTOY(nome, de, sinais) #nome,
static const char *const toys[] = {
#include "generated/newtoys.h"
	0};

const char *quil_own(const char *nome)
{
	static char dir[512];
	const char *so = 0, *b = nome;
	char *fim;
	int i;

	if (!nome || !*nome) return 0;
	if (strchr(nome, '/')) {
		if (!strncmp(nome, "/system/bin/", 12)) b = nome + 12;
		else if (!strcmp(nome, "/bin/sh")) b = nome + 5;
		else return 0;
	}
	if (!strcmp(b, "sh")) so = "libquilsh.so";
	else for (i = 0; toys[i]; i++) if (!strcmp(b, toys[i])) { so = "libquiltoybox.so"; break; }
	if (!so) return 0;
	/* os dois ficam na mesma pasta: a das bibliotecas do app */
	i = readlink("/proc/self/exe", dir, sizeof(dir) - 32);
	if (i <= 0) return 0;
	dir[i] = 0;
	if (!(fim = strrchr(dir, '/'))) return 0;
	strcpy(fim + 1, so);
	return dir;
}
