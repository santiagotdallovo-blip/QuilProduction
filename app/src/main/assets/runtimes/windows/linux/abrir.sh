#!/bin/sh
# abrir.sh (depois de ambiente.sh, no mesmo texto): põe o programa e o Windows dele no lugar, liga a tela e roda. Variáveis: CHAVE PRINCIPAL ORIGEM MODELO TELA CORES MODO (texto|janela|console)
# TIPO (exe|bat|msi) WINVER GL (cpu|gpu) D9 e DX (wine|dxvk) SOM (1|0) INSTALADO (o programa que um instalador deixou, a partir de C:) APAGADOS (uma linha por arquivo); os argumentos do programa vêm em "$@".
set -u
C=/root/programas/$CHAVE; G=/dados/programas/$CHAVE; P=$C/prefixo
# "Começar do zero" apaga os dados guardados: a cópia de trabalho vai junto
[ -f "$C/guardou" ] && [ ! -d "$G" ] && { chmod -R u+w "$C" 2>/dev/null; rm -rf "$C"; }
mkdir -p "$C"; diz arquivos
if [ "$(cat "$C/origem" 2>/dev/null)" != "$ORIGEM" ]; then rm -rf "$C/programa"; mkdir -p "$C/programa"; cp -a /app/arquivo/. "$C/programa/" || { diz erro "não coube no aparelho"; exit 92; }; chmod -R u+rwX "$C/programa"; echo "$ORIGEM" >"$C/origem"; fi
[ -d "$G/programa" ] && cp -a "$G/programa/." "$C/programa/"
V="$MODELO $(cat $Q/$MODELO/.versao)"
if [ "$(cat "$P/.modelo" 2>/dev/null)" != "$V" ]; then chmod -R u+w "$P" 2>/dev/null; rm -rf "$P"; cp -a "$Q/$MODELO" "$P"; chmod -R u+rwX "$P" 2>/dev/null; echo "$V" >"$P/.modelo"; fi
[ -d "$G/linux" ] && cp -a "$G/linux/." "$P/"
[ -n "${APAGADOS:-}" ] && printf '%s\n' "$APAGADOS" | while IFS= read -r f; do case "$f" in *..*) ;; programa/*) rm -f "$C/$f";; linux/*) rm -f "$P/${f#linux/}";; esac; done
# o programa vê a pasta dele em D:\ e não vê o resto do Linux (não há Z:)
rm -f "$P/dosdevices/"*; ln -s ../drive_c "$P/dosdevices/c:"; ln -s ../../programa "$P/dosdevices/d:"
export WINEPREFIX=$P; case "$MODELO" in *net) DLLS="winemenubuilder.exe=d;mshtml=";; esac
graficos "${GL:-cpu}" "${D9:-wine}" "${DX:-wine}"
printf '\n[Software\\\\Wine] 1\n"Version"="%s"\n\n[Software\\\\Wine\\\\Explorer\\\\Desktops] 1\n"Default"="%s"\n' "$WINVER" "$TELA" >>"$P/user.reg"
PULSO=""; [ "${SOM:-0}" = 1 ] && som
tela 7 "$TELA" "$CORES" /tmp/quil.vnc; diz tela
if [ -n "${INSTALADO:-}" ] && [ -f "$P/drive_c/$INSTALADO" ]; then TIPO=exe; cd "$P/drive_c/$(dirname "$INSTALADO")" || exit 93; L="C:\\$(printf %s "$INSTALADO" | tr / '\\')"
else INSTALADO=""; cd "$C/programa/$(dirname "$PRINCIPAL")" || exit 93; L="D:\\$(printf %s "$PRINCIPAL" | tr / '\\')"; fi
touch "$C/marca" "$C/abriu"; (cd "$C" && find programa -type f | LC_ALL=C sort) >"$C/lista"
trap 'kill $TELA $PULSO 2>/dev/null' EXIT
case "$TIPO" in
    msi) wine msiexec /i "$L" "$@";;
    bat) if [ "$MODO" = console ]; then wine wineconsole cmd /c "$L" "$@"; else wine cmd /c "$L" "$@"; fi;;
    *) if [ "$MODO" = console ]; then wine wineconsole "$L" "$@"; else wine "$L" "$@"; fi;;
esac
R=$?
# um lançador que abre o jogo e sai: espera o que ele deixou aberto
sleep 0.3
while ps -eo args= 2>/dev/null | grep -i '\.exe' | grep -viE 'grep|services\.exe|winedevice\.exe|plugplay\.exe|svchost\.exe|explorer\.exe|rpcss\.exe|conhost\.exe|tabtip\.exe|wineboot\.exe|start\.exe|abrir\.sh' | grep -q .; do diz ainda; sleep 1; done
LD_PRELOAD=$Q/quilexec.so ${W%wine64}wineserver64 -k; LD_PRELOAD=$Q/quilexec.so ${W%wine64}wineserver64 -w
# era um instalador? Os atalhos e os programas que apareceram no Windows desde que ele abriu
if [ -z "$INSTALADO" ]; then cd "$P/drive_c"
    find . -path ./windows -prune -o -type f -iname '*.lnk' -cnewer "$C/abriu" -print | while IFS= read -r f; do a=$(tr -d '\0' <"$f" | grep -aoiE 'C:\\[^<>|"?*:]+\.exe' | head -n 1); [ -n "$a" ] && diz "atalho $(basename "$f" | sed 's/\.[lL][nN][kK]$//')|$(printf %s "${a#?:?}" | tr '\\' /)"; done
    find . -path ./windows -prune -o -type f -iname '*.exe' -cnewer "$C/abriu" -print | head -n 40 | sed 's/^\.\//@quil instalado /'
fi
diz fim $R
