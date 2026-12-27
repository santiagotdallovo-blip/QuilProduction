# Restaura a pasta npm do app a partir do lock (package.json + package-lock.json), com reversão.
# $1 = id, $2 = npm_precheck.js, $3 = 1 se offline, $4 = 1 se os scripts de instalação podem rodar.
# stdin: {"packageJson": {...}, "packageLock": {...}}
# Saída (uma linha): {"ok":bool,"rolledBack":bool,"result":{...}}. Em falha a pasta de antes volta como estava.
ID="$1"; PRE="$2"; OFFLINE="$3"; SCRIPTS="$4"
B="$HOME/quil/$ID"; D="$B/node"; PEND="$B/restore.npm.pending"; LOG="$B/restore.npm.log"
mkdir -p "$B"
IN="$B/restore.npm.in.json"; cat >"$IN"
trap 'rm -f "$IN" "$LOG"' EXIT
safe() { tr -c 'A-Za-z0-9 .,:;_/=@+()<>~#-' ' ' | tr -s ' ' | head -c 400; }
back() {
  if [ -d "$D.anterior" ]; then rm -rf "$D"; mv "$D.anterior" "$D"
  elif [ "$(cat "$PEND" 2>/dev/null)" = noprev ]; then rm -rf "$D"; fi
  rm -f "$PEND"
}
fail() { back; printf '{"ok":false,"rolledBack":true,"result":{"code":"%s","message":"%s","problems":%s}}\n' "$1" "$(printf '%s' "$2" | safe)" "${3:-[]}"; exit 0; }
command -v npm >/dev/null 2>&1 || { printf '{"ok":false,"rolledBack":false,"result":{"code":"manager_missing","message":"Node e npm nao instalados","problems":[]}}\n'; exit 0; }
[ -e "$PEND" ] && back
if [ -d "$D" ]; then echo swap >"$PEND"; rm -rf "$D.anterior"; mv "$D" "$D.anterior"; else echo noprev >"$PEND"; fi
mkdir -p "$D"
node -e 'const fs = require("fs"), p = require("path"); const i = JSON.parse(fs.readFileSync(process.argv[2], "utf8"));
fs.writeFileSync(p.join(process.argv[1], "package.json"), JSON.stringify(i.packageJson, null, 2));
fs.writeFileSync(p.join(process.argv[1], "package-lock.json"), JSON.stringify(i.packageLock, null, 2));' -- "$D" "$IN" 2>>"$LOG" || fail restore_failed "nao consegui gravar o lock"
if [ "$OFFLINE" = 1 ]; then
  # sem rede o npm só diz "ENOTCACHED"; antes de tocar em node_modules, separa arquivo ausente de hash errado
  CHECK=$(node -e "$PRE" -- "$(npm config get cache)" <"$D/package-lock.json" 2>>"$LOG") || fail restore_failed "a pre-checagem do cache falhou"
  case "$CHECK" in
    *'"problems":[]'*) ;;
    *) CODE=artifact_missing; case "$CHECK" in *hash_mismatch*) CODE=hash_mismatch ;; esac
       PROBS=$(printf '%s' "$CHECK" | node -e 'process.stdout.write(JSON.stringify(JSON.parse(require("fs").readFileSync(0, "utf8")).problems))')
       fail "$CODE" "o cache npm do app nao confere com o lock" "$PROBS" ;;
  esac
fi
FLAGS="--no-audit --no-fund --prefix $D"
[ "$OFFLINE" = 1 ] && FLAGS="$FLAGS --offline"
[ "$SCRIPTS" = 1 ] || FLAGS="$FLAGS --ignore-scripts"
if ! npm ci $FLAGS >"$LOG" 2>&1; then
  CODE=restore_failed
  grep -q EINTEGRITY "$LOG" && CODE=hash_mismatch
  grep -q ENOTCACHED "$LOG" && CODE=artifact_missing
  fail "$CODE" "o npm ci falhou: $(tail -c 300 "$LOG")"
fi
rm -rf "$D.anterior"; rm -f "$PEND"
printf '{"ok":true,"rolledBack":false,"result":{"ok":true}}\n'
