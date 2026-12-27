# Restaura o ambiente pip do app a partir do depósito de rodas, com reversão.
# $1 = id, $2 = pip_store.py. stdin: {"offline": bool, "entries": [{"name","version","file","sha256"}]}
# Saída (uma linha): {"ok":bool,"rolledBack":bool,"result":{...}}. Em falha o ambiente de antes volta como estava.
ID="$1"; SRC="$2"
B="$HOME/quil/$ID"; V="$B/venv"; S="$B/store/pip"; PEND="$B/restore.pip.pending"; LOG="$B/restore.pip.log"
mkdir -p "$S"
IN="$B/restore.pip.in.json"; cat >"$IN"
trap 'rm -f "$IN" "$LOG"' EXIT
safe() { tr -c 'A-Za-z0-9 .,:;_/=@+()<>~#-' ' ' | tr -s ' ' | head -c 400; }
# desfaz uma restauração que não terminou (falha ou queda): só mexe se a troca já aconteceu
back() {
  if [ -d "$V.anterior" ]; then rm -rf "$V"; mv "$V.anterior" "$V"
  elif [ "$(cat "$PEND" 2>/dev/null)" = noprev ]; then rm -rf "$V"; fi
  rm -f "$PEND"
}
fail() { back; printf '{"ok":false,"rolledBack":true,"result":{"code":"%s","message":"%s","problems":[]}}\n' "$1" "$(printf '%s' "$2" | safe)"; exit 0; }
BASE=$(command -v python3 || command -v python) || { printf '{"ok":false,"rolledBack":false,"result":{"code":"manager_missing","message":"Python nao instalado","problems":[]}}\n'; exit 0; }
[ -e "$PEND" ] && back
if [ -d "$V" ]; then echo swap >"$PEND"; rm -rf "$V.anterior"; mv "$V" "$V.anterior"; else echo noprev >"$PEND"; fi
"$BASE" -m venv "$V" >"$LOG" 2>&1 || fail restore_failed "nao consegui criar o ambiente: $(tail -c 200 "$LOG")"
export QUIL_STORE="$S"
OUT=$("$V/bin/python" -I -c "$SRC" install <"$IN" 2>>"$LOG") || fail restore_failed "falha ao restaurar: $(tail -c 200 "$LOG")"
case "$OUT" in
  *'"ok":true'*) rm -rf "$V.anterior"; rm -f "$PEND"; printf '{"ok":true,"rolledBack":false,"result":%s}\n' "$OUT" ;;
  *) back; printf '{"ok":false,"rolledBack":true,"result":%s}\n' "$OUT" ;;
esac
