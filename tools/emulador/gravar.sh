#!/bin/bash
# Uso: gravar.sh <teste> [argsJSON] -> roda um teste que grava a tela, passando pelo consentimento do Android
# ("Share one app" -> "Share entire screen" -> "Share screen") no emulador em inglês.
. "$(dirname "$0")/comum.sh"
here="$(cd "$(dirname "$0")" && pwd)"
out=$(mktemp)
SEM_APROVAR=1 bash "$here/rodar.sh" "$1" "${2:-null}" 90 > "$out" 2>&1 &
pid=$!
for i in $(seq 1 20); do
  sleep 2
  bash "$here/tap.sh" "Permitir sempre" >/dev/null && continue
  bash "$here/tap.sh" "While using the app" >/dev/null && continue
  if tela | grep -q 'text="Share screen"'; then bash "$here/tap.sh" "Share screen" >/dev/null; break; fi
  bash "$here/tap.sh" "Share entire screen" >/dev/null && continue
  bash "$here/tap.sh" "Share one app" >/dev/null && continue
done
wait $pid
cat "$out"; rm -f "$out"
