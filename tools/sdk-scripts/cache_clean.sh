# Limpa depósito e caches do app. $1 = id, $2 = termux-internal | quil, $3 = lista (store,pip,npm,system)
# stdin (só com "store"): nomes de arquivos do depósito a MANTER, um por linha. Saída: JSON {"ok":true,"freedKiB":n}
B="$HOME/quil/$1"; V="$B/venv/bin/python"
KEEP="$B/keep.tmp"; cat >"$KEEP"
kb() { if [ -e "$1" ]; then du -sk "$1" 2>/dev/null | cut -f1; else echo 0; fi; }
total() { echo $(( $(kb "$B/store") + $(kb "$HOME/.cache/pip") + $(kb "$HOME/.npm") + $(kb /var/cache/apk) + $(kb "${PREFIX:-/nonexistent}/var/cache/apt") )); }
BEFORE=$(total)
for what in $(echo "$3" | tr ',' ' '); do
  case "$what" in
    pip) [ -x "$V" ] && "$V" -m pip cache purge >/dev/null 2>&1; rm -rf "$HOME/.cache/pip" ;;
    npm) command -v npm >/dev/null 2>&1 && npm cache clean --force >/dev/null 2>&1; rm -rf "$HOME/.npm/_cacache" "$HOME/.npm/_logs" ;;
    system) if command -v apk >/dev/null 2>&1; then rm -rf /var/cache/apk/* 2>/dev/null; else apt-get clean >/dev/null 2>&1; fi ;;
    store)
      if [ -d "$B/store/pip" ]; then
        for f in "$B/store/pip"/*; do
          [ -f "$f" ] || continue
          grep -qxF "$(basename "$f")" "$KEEP" || rm -f "$f"
        done
      fi ;;
  esac
done
rm -f "$KEEP"
AFTER=$(total)
printf '{"ok":true,"freedKiB":%s}\n' "$(( BEFORE > AFTER ? BEFORE - AFTER : 0 ))"
