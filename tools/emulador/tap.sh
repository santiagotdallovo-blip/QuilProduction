#!/bin/bash
# Uso: tap.sh "Texto" -> toca no centro do primeiro elemento com esse texto (ou content-desc). Sai 1 se não achar.
. "$(dirname "$0")/comum.sh"
xml=$(tela)
for attr in text content-desc; do
  b=$(echo "$xml" | grep -o "$attr=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" | head -1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]*' | tr '\n' ' ')
  [ -n "$b" ] && break
done
[ -z "$b" ] && exit 1
set -- $b
x=$(( ($1 + $3) / 2 )); y=$(( ($2 + $4) / 2 ))
timeout 15 "$ADB" shell input tap $x $y
echo "tap $x $y"
