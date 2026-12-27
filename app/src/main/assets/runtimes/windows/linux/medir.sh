#!/bin/sh
# medir.sh <versão> [1 = mede de novo]: roda a cena de referência (cena3d.exe) em cada caminho gráfico e anota em /opt/quil/video o tempo por quadro, para o automático escolher por medida.
# Primeira linha: driver da GPU e versão do motor (mudou, mede de novo). Depois: <api> <caminho> <mediana ms> <p95 ms> <1 = abriu e a imagem confere>.
set -u
. /opt/quil/ambiente.sh; export WINEDEBUG=-all; VERSAO=$1
exec 9>$Q/trava; flock 9
ID="${QUIL_GPU_ID:-?} $VERSAO"; [ "${2:-0}" = 1 ] || [ "$(head -n 1 $Q/video 2>/dev/null)" != "$ID" ] || { diz pronto; exit 0; }
limpa() { [ -d /root/medir ] && { chmod -R u+w /root/medir; rm -rf /root/medir; }; }
limpa; cp -a $Q/modelo /root/medir; chmod -R u+rwX /root/medir 2>/dev/null; mkdir -p /root/medir/drive_c/cena; cd /root/medir/drive_c/cena || exit 92; cp $Q/cena3d.exe .; export WINEPREFIX=/root/medir
tela 5 1280x720 24 /tmp/quil-medir.vnc; trap 'kill $TELA 2>/dev/null; cd /; limpa' EXIT; echo "$ID" >$Q/video.novo
LD_PRELOAD=$Q/quilexec.so ${W%wine64}wineserver64 -p60 # o mesmo Windows serve a todas as medidas: só a primeira espera ele ligar
for c in gl:cpu gl:gpu d3d9:cpu d3d9:dxvk d3d9:gpu d3d11:cpu d3d11:dxvk d3d11:gpu d3d12:cpu d3d12:dxvk; do
    api=${c%%:*}; via=${c#*:}; [ $via = gpu ] && [ "${QUIL_GPU:-}" != 1 ] && continue; diz medindo $api $via
    case $via in dxvk) graficos cpu dxvk dxvk;; *) graficos $via wine wine;; esac
    R=$(LD_PRELOAD=$Q/quilexec.so timeout 30 $W 'C:\cena\cena3d.exe' $api 60 - mudo 1280x720 'C:\cena\ref' 2>/dev/null | tr -d '\r'); m() { printf %s "$R" | sed -n "s/.*\"$1\":\([-0-9.]*\).*/\1/p"; }
    case "$R" in *'"ok":true'*) echo "$api $via $(m mediana) $(m p95) $(awk "BEGIN {d = $(m difere); print (d >= 0 && d < 8)}")";; *) echo "$api $via 0 0 0";; esac >>$Q/video.novo
done
LD_PRELOAD=$Q/quilexec.so timeout 10 ${W%wine64}wineserver64 -k; mv $Q/video.novo $Q/video; diz pronto
