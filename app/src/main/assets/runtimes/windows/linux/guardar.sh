#!/bin/sh
# guardar.sh: leva para os dados do app (/dados, que entra nas cópias de segurança) o que o programa gravou desde a última vez; escreve os apagados.
set -u
C=/root/programas/$CHAVE; G=/dados/programas/$CHAVE
[ -f "$C/marca" ] || exit 0
mkdir -p "$G"; touch "$C/marca.nova"; cd "$C" || exit 1
find programa -type f -cnewer marca ! -name '*.tmp' -print0 | xargs -0 -r cp -a --parents -t "$G" || exit 94
if [ -d prefixo ]; then
    cd prefixo; mkdir -p "$G/linux"
    find . -type f -cnewer ../marca ! -path './drive_c/windows/temp/*' ! -path '*/Temp/*' ! -name '*.tmp' ! -name '.modelo' ! -name '.update-timestamp' -print0 | xargs -0 -r cp -a --parents -t "$G/linux" || exit 94
    cd ..
fi
find programa -type f | LC_ALL=C sort >lista.nova; LC_ALL=C comm -23 lista lista.nova | sed 's/^/apagado /'; LC_ALL=C comm -13 lista lista.nova | sed 's/^/novo /'
mv lista.nova lista; mv marca.nova marca; touch guardou
