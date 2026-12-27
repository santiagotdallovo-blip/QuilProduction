# Assinaturas que o ecossistema oferece. Só leitura (a rede só serve para o npm buscar as chaves do registro). $1 = id do app.
# Saída em seções "##nome" + "rc=N". Sempre termina com código 0: o resultado está nas seções.
D="$HOME/quil/$1/node"
echo "##npm"
if [ -f "$D/package-lock.json" ] && [ -d "$D/node_modules" ] && command -v npm >/dev/null 2>&1; then
  out=$(cd "$D" && npm audit signatures --no-fund 2>&1); rc=$?
  printf '%s\n' "$out" | head -n 40
  echo "rc=$rc"
else echo "rc=skip"; fi
echo "##apt"
P="${PREFIX:-/data/data/com.termux/files/usr}"
if ! command -v apk >/dev/null 2>&1 && command -v apt-get >/dev/null 2>&1 && [ -d "$P/var/lib/apt/lists" ]; then
  echo "inrelease=$(ls "$P"/var/lib/apt/lists/*InRelease 2>/dev/null | wc -l | tr -d ' ')"
  echo "insecure=$(grep -rhEi 'trusted=yes|allow-insecure|AllowUnauthenticated' "$P/etc/apt" 2>/dev/null | wc -l | tr -d ' ')"
  echo "keys=$(ls "$P"/etc/apt/trusted.gpg.d "$P"/etc/apt/keyrings 2>/dev/null | grep -c . | tr -d ' ')"
  echo "rc=0"
else echo "rc=skip"; fi
echo "##apk"
if command -v apk >/dev/null 2>&1; then
  echo "keys=$(ls /etc/apk/keys 2>/dev/null | wc -l | tr -d ' ')"
  echo "untrusted=$(grep -rhEi 'allow-untrusted' /etc/apk 2>/dev/null | wc -l | tr -d ' ')"
  echo "rc=0"
else echo "rc=skip"; fi
exit 0
