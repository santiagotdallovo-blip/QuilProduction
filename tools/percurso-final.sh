#!/usr/bin/env bash
# AD-26: o percurso de referência num só programa, em dois ou três emuladores: importar, escolher o motor, rodar, ajustar, guardar, fechar, reabrir e
# continuar em outro aparelho; no terceiro (opcional), um aparelho que não abre apps explica o motivo. Só em emuladores de teste.
# Uso (Git Bash): tools/percurso-final.sh <porta-origem> <porta-destino> [porta-incompativel|-] [pasta-de-saída]
set -uo pipefail
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe}"; PKG=com.santiovox.quilproduction.debug; RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
A="emulator-$1"; B="emulator-$2"; C="${3:--}"; OUT="${4:-$(mktemp -d)}"; mkdir -p "$OUT"; R=0
fase() { timeout 900 "$ADB" -s "$1" shell am instrument -r -w -e fase "$2" -e class com.santiovox.quilproduction.ReferenceJourneyTest "$RUN" > "$OUT/percurso-$2.txt" 2>&1
  if grep -q "^OK (1 test)" "$OUT/percurso-$2.txt" && ! grep -q "STATUS_CODE: -[1234]" "$OUT/percurso-$2.txt"; then echo "ok    $2 ($1)"; else echo "FALHA $2 ($1)"; grep -a "stack=" -A3 "$OUT/percurso-$2.txt" | cut -c1-600 | head -8; R=1; fi
  "$ADB" -s "$1" logcat -d -s QuilTeste | grep -a "\[percurso\]" | cut -d: -f4- | tail -8; }
leva() { "$ADB" -s "$A" exec-out run-as $PKG cat "cache/$2" > "$OUT/$2" && "$ADB" -s "$1" push "$(cygpath -m "$OUT/$2")" "/data/local/tmp/$2" > /dev/null && "$ADB" -s "$1" shell "cat /data/local/tmp/$2 | run-as $PKG sh -c 'mkdir -p cache; cat > cache/$2'; rm /data/local/tmp/$2"; } # o exec-in do Android 9 não grava nada
fase "$A" sair; [ $R = 0 ] || exit 1
for f in percurso.quilcont percurso.json; do leva "$B" $f; [ "$C" = - ] || leva "emulator-$C" $f; done
fase "$B" chegar; [ "$C" = - ] || fase "emulator-$C" incompativel
[ $R = 0 ] && echo "percurso: OK (registros em $OUT)" || { echo "percurso: FALHOU"; exit 1; }
