#!/bin/bash
# Uso: abrir.sh "Nome do app" -> reinicia o Quil e toca no card do app (rolando a grade se preciso).
. "$(dirname "$0")/comum.sh"
timeout 15 "$ADB" shell am force-stop $PKG
timeout 20 "$ADB" shell am start -n $PKG/com.santiovox.quilproduction.MainActivity >/dev/null
sleep 5
for i in 1 2 3 4 5 6; do
  bash "$(dirname "$0")/tap.sh" "$1" && { sleep 4; exit 0; }
  timeout 15 "$ADB" shell input swipe 500 1800 500 900 400
  sleep 2
done
echo "app não encontrado: $1"; exit 1
