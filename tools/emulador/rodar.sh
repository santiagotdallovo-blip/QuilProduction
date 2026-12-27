#!/bin/bash
# Uso: rodar.sh <teste> [argsJSON] [timeoutSegundos] -> roda window.run(teste) no app aberto (bancada) e vai aceitando
# os diálogos de permissão enquanto espera. SEM_APROVAR=1 não toca em nada.
. "$(dirname "$0")/comum.sh"
here="$(cd "$(dirname "$0")" && pwd)"
name="$1"; args="${2:-null}"; secs="${3:-60}"
expr=$(mktemp)
printf "window.run('%s', %s)" "$name" "$args" > "$expr"
out=$(mktemp)
node "$(cygpath -w "$here/cdp.js")" "$(cygpath -w "$expr")" .invalid $((secs * 1000)) > "$out" 2>&1 &
pid=$!
while kill -0 $pid 2>/dev/null; do
  sleep 2
  if [ -z "$SEM_APROVAR" ] && kill -0 $pid 2>/dev/null; then
    # BOTOES="Fotografar|Ligar VPN" acrescenta rótulos a tocar além dos de permissão.
    IFS='|' read -r -a extra <<< "$BOTOES"
    bash "$here/aprovar.sh" 3 "${extra[@]}" >>"$out.toques" 2>&1
  fi
done
cat "$out"
[ -s "$out.toques" ] && sort "$out.toques" | uniq -c
rm -f "$expr" "$out" "$out.toques"
