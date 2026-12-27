#!/usr/bin/env bash
# AD-03: leva apps, pessoas e o backup integral de um emulador para OUTRO, com a rede derrubada no meio. Só em emuladores de teste: apaga os
# dados do app debug nos dois (pm clear). Uso (Git Bash): tools/dois-aparelhos.sh <porta-origem> <porta-destino> [pasta-de-saída]
set -uo pipefail
export MSYS_NO_PATHCONV=1
ADB="${ADB:-$(cygpath -u "$LOCALAPPDATA")/Android/Sdk/platform-tools/adb.exe}"; PKG=com.santiovox.quilproduction.debug; RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
A="emulator-$1"; B="emulator-$2"; OUT="${3:-$(mktemp -d)}"; mkdir -p "$OUT"; HERE="$(cd "$(dirname "$0")" && pwd)"
fase() { local d=$1 c=$2 f=$3; shift 3; timeout 200 "$ADB" -s "$d" shell am instrument -w -e fase "$f" "$@" -e class "com.santiovox.quilproduction.$c" "$RUN" > "$OUT/$c-$f.txt" 2>&1; if grep -q "^OK (1 test)" "$OUT/$c-$f.txt"; then echo "ok    $c $f"; else echo "FALHA $c $f"; sed -n 1,14p "$OUT/$c-$f.txt" | cut -c1-600; return 1; fi; }
leva() { "$ADB" -s "$A" exec-out run-as $PKG cat "cache/$1" > "$OUT/$1"; "$ADB" -s "$B" push "$(cygpath -m "$OUT/$1")" "/data/local/tmp/$1" > /dev/null && "$ADB" -s "$B" shell "cat /data/local/tmp/$1 | run-as $PKG sh -c 'mkdir -p cache; cat > cache/$1'; rm /data/local/tmp/$1"; } # o exec-in do Android 9 não grava nada
for d in "$A" "$B"; do "$ADB" -s "$d" shell pm clear $PKG > /dev/null; "$ADB" -s "$d" shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null; done
# 1) um app com duas pessoas, pela rede, com quedas
fase "$A" TwoDevicesTest enviar & ENVIA=$!
for i in $(seq 90); do J=$("$ADB" -s "$A" exec-out run-as $PKG cat cache/dois.json 2>/dev/null); kill -0 $ENVIA 2>/dev/null || break; case "$J" in *'"code"'*'}') break;; esac; sleep 1; done
PORTA=$(printf %s "$J" | sed -n 's/.*"port":\([0-9]*\).*/\1/p'); echo "porta de quem envia: ${PORTA:-nenhuma}"
leva dois.json
"$ADB" -s "$A" forward tcp:45871 tcp:"$PORTA" > /dev/null # o túnel do adb entra pelo 127.0.0.1 do aparelho; quem recebe usa a rede do emulador
python "$(cygpath -w "$HERE/rede_que_cai.py")" 45872 45871 3000000 9000000 > "$OUT/rede.txt" 2>&1 & REDE=$!
fase "$B" TwoDevicesTest receber -e porta 45872; R=$?
[ $R = 0 ] || "$ADB" -s "$A" shell am force-stop $PKG
wait $ENVIA; E=$?; kill $REDE 2>/dev/null; "$ADB" -s "$A" forward --remove tcp:45871 > /dev/null; cat "$OUT/rede.txt"
# 2) o backup integral, com Nexus, agente e agenda, na instalação limpa do outro aparelho
fase "$A" BackupTest exportar && { for f in teste.quilbackup teste-ids.json; do leva $f; done; fase "$B" BackupTest preparar && fase "$B" BackupTest conferir; }; K=$?
[ $R = 0 ] && [ $E = 0 ] && [ $K = 0 ] && echo "dois aparelhos: OK (registros em $OUT)" || { echo "dois aparelhos: FALHOU"; exit 1; }
