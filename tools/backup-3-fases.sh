#!/usr/bin/env bash
# V5 §70 / fluxo V: backup integral e restauração em INSTALAÇÃO LIMPA no emulador (BackupTest em três fases).
# Uso (Git Bash): tools/backup-3-fases.sh [pasta-de-saída]. Precisa do app debug e do APK de teste instalados.
# Apaga os dados do app debug (pm clear) entre as fases: rode só no emulador de teste.
set -euo pipefail
ADB="${ADB:-$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe}"
PKG=com.santiovox.quilproduction.debug
RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
OUT="${1:-$(mktemp -d)}"
mkdir -p "$OUT"
fase() { "$ADB" shell am instrument -w -e fase "$1" -e class com.santiovox.quilproduction.BackupTest "$RUN" | tee "$OUT/fase-$1.txt"; grep -q "^OK (1 test)" "$OUT/fase-$1.txt"; }
"$ADB" shell pm clear $PKG >/dev/null   # começa limpo: uma rodada anterior interrompida não contamina esta
fase exportar
for f in teste.quilbackup teste-ids.json; do "$ADB" exec-out run-as $PKG cat "cache/$f" > "$OUT/$f"; done
test -s "$OUT/teste.quilbackup"
"$ADB" shell pm clear $PKG
for f in teste.quilbackup teste-ids.json; do "$ADB" exec-in run-as $PKG sh -c "mkdir -p cache && cat > cache/$f" < "$OUT/$f"; done
fase preparar
fase conferir
echo "backup em 3 fases: OK (registros em $OUT)"
