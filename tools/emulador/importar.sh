#!/bin/bash
# Uso: importar.sh <arquivo-local> [mime] -> envia para Download e abre no Quil (VIEW com content:// do MediaStore),
# depois toca em Instalar ou Atualizar.
. "$(dirname "$0")/comum.sh"
f="$1"; name=$(basename "$f")
mime="${2:-$([[ "$name" == *.html ]] && echo text/html || echo application/octet-stream)}"
timeout 15 "$ADB" shell am force-stop $PKG
timeout 60 "$ADB" push "$f" "/sdcard/Download/$name" >/dev/null || exit 1
timeout 20 "$ADB" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Download/$name" >/dev/null 2>&1
sleep 2
id=$(timeout 30 "$ADB" shell content query --uri content://media/external/file --projection _id --where "_display_name=\'$name\'" 2>/dev/null | tr -d '\r' | sed -n 's/.*_id=\([0-9]*\).*/\1/p' | tail -1)
[ -z "$id" ] && { echo "sem id no MediaStore"; exit 1; }
timeout 20 "$ADB" shell am start -a android.intent.action.VIEW -d "content://media/external/file/$id" -t "$mime" --grant-read-uri-permission -n "$PKG/com.santiovox.quilproduction.MainActivity" >/dev/null
sleep 4
for t in "Atualizar" "Instalar" "Abrir o instalado"; do bash "$(dirname "$0")/tap.sh" "$t" && { echo "importado ($t)"; exit 0; }; done
echo "tela de importação não reconhecida"; tela | grep -o 'text="[^"]\+"' | head -20; exit 1
