# Verificações de consistência do que está instalado. Só leitura. $1 = id do app. Saída em seções "##nome" + "rc=N".
B="$HOME/quil/$1"; V="$B/venv/bin/python"; D="$B/node"
echo "##pip"
if [ -x "$V" ]; then "$V" -m pip --disable-pip-version-check check 2>&1 | head -n 60; echo "rc=${PIPESTATUS[0]}"; else echo "rc=skip"; fi
echo "##npm"
if [ -d "$D/node_modules" ] && command -v npm >/dev/null 2>&1; then npm ls --all --json --prefix "$D" 2>/dev/null | head -c 200000; echo; echo "rc=${PIPESTATUS[0]}"; else echo "rc=skip"; fi
echo "##dpkg"
if ! command -v apk >/dev/null 2>&1 && command -v dpkg >/dev/null 2>&1; then
  dpkg --audit 2>&1 | head -n 40
  echo "##apt"
  if command -v apt-get >/dev/null 2>&1; then apt-get check 2>&1 | grep -v -e '^WARNING' -e '^Reading package lists' -e '^Building dependency tree' -e '^Reading state information' | tail -n 20; echo "rc=${PIPESTATUS[0]}"; else echo "rc=skip"; fi
else echo "rc=skip"; fi
echo "##apk"
if command -v apk >/dev/null 2>&1; then apk fix --simulate 2>&1 | tail -n 30; echo "rc=${PIPESTATUS[0]}"; else echo "rc=skip"; fi
