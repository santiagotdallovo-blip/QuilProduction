# Descreve o motor Linux do app (entra no lock para as checagens de ABI). $1 = id do app, $2 = termux-internal | quil
# Saída: um JSON de uma linha. Só valores simples (letras, números, . _ + -).
clean() { tr -cd 'A-Za-z0-9._+-' | head -c 40; }
KIND="$2"
if command -v apk >/dev/null 2>&1; then
  ARCH=$(apk --print-arch 2>/dev/null | clean); LIBC=musl; OS=linux
else
  ARCH=$(dpkg --print-architecture 2>/dev/null | clean); LIBC=bionic; OS=android
fi
V="$HOME/quil/$1/venv/bin/python"
[ -x "$V" ] || V=$(command -v python3 || command -v python || true)
PYABI=""; PYVER=""; PYPLAT=""
if [ -n "$V" ]; then
  PYABI=$("$V" -c 'import sys; print("cp%d%d" % sys.version_info[:2])' 2>/dev/null | clean)
  PYVER=$("$V" -c 'import sys; print("%d.%d.%d" % sys.version_info[:3])' 2>/dev/null | clean)
  PYPLAT=$("$V" -c 'import sysconfig; print(sysconfig.get_platform())' 2>/dev/null | clean)
fi
NODEV=""; NODEPLAT=""; NODEARCH=""
if command -v node >/dev/null 2>&1; then
  NODEV=$(node -p 'process.version' 2>/dev/null | clean)
  NODEPLAT=$(node -p 'process.platform' 2>/dev/null | clean)
  NODEARCH=$(node -p 'process.arch' 2>/dev/null | clean)
fi
printf '{"kind":"%s","os":"%s","libc":"%s","arch":"%s","machine":"%s","python":"%s","pythonAbi":"%s","pythonPlatform":"%s","node":"%s","nodePlatform":"%s","nodeArch":"%s"}\n' \
  "$KIND" "$OS" "$LIBC" "$ARCH" "$(uname -m | clean)" "$PYVER" "$PYABI" "$PYPLAT" "$NODEV" "$NODEPLAT" "$NODEARCH"
