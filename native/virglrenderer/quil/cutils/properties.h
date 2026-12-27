/* cabeçalho da plataforma ausente do NDK: a mesma função sobre a API pública */
#pragma once
#include <sys/system_properties.h>
#include <string.h>
#define PROPERTY_KEY_MAX 32
#define PROPERTY_VALUE_MAX PROP_VALUE_MAX
static inline int property_get(const char *key, char *value, const char *def)
{
   int n = __system_property_get(key, value);
   if (n <= 0 && def) { strncpy(value, def, PROP_VALUE_MAX - 1); value[PROP_VALUE_MAX - 1] = 0; n = (int)strlen(value); }
   return n;
}
