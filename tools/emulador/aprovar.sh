#!/bin/bash
# Aceita, por N segundos, os diálogos do Quil e do Android NO EMULADOR DE TESTE (permissões e confirmações).
# Uso: aprovar.sh 60 ["Texto extra" ...]
. "$(dirname "$0")/comum.sh"
secs="${1:-60}"; shift || true
botoes=("Permitir sempre" "While using the app" "Allow all the time" "Allow" "ALLOW" "Apagar" "Instalar" "Aceitar" "$@")
end=$(( $(date +%s) + secs ))
while [ "$(date +%s)" -lt "$end" ]; do
  xml=$(tela)
  for t in "${botoes[@]}"; do
    b=$(echo "$xml" | grep -o "text=\"$t\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' ')
    if [ -n "$b" ]; then set -- $b; timeout 15 "$ADB" shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); echo "aceito: $t"; break; fi
  done
done
