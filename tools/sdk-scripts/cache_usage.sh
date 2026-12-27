# Quanto o app guarda em depósito e caches (KiB). $1 = id, $2 = termux-internal | quil
B="$HOME/quil/$1"; V="$B/venv/bin/python"
kb() { if [ -e "$1" ]; then du -sk "$1" 2>/dev/null | cut -f1; else echo 0; fi; }
PIPC="$HOME/.cache/pip"; [ -x "$V" ] && PIPC=$("$V" -m pip cache dir 2>/dev/null || echo "$HOME/.cache/pip")
NPMC="$HOME/.npm"; command -v npm >/dev/null 2>&1 && NPMC=$(npm config get cache 2>/dev/null || echo "$HOME/.npm")
if command -v apk >/dev/null 2>&1; then SYS=/var/cache/apk; else SYS="${PREFIX:-/data/data/com.termux/files/usr}/var/cache/apt"; fi
printf '{"storeKiB":%s,"pipCacheKiB":%s,"npmCacheKiB":%s,"systemCacheKiB":%s,"venvKiB":%s,"nodeKiB":%s}\n' \
  "$(kb "$B/store")" "$(kb "$PIPC")" "$(kb "$NPMC")" "$(kb "$SYS")" "$(kb "$B/venv")" "$(kb "$B/node")"
