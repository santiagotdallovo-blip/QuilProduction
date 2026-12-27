#!/bin/sh
# preparar.sh <versão> <modelo|modelo-net> <1 = com programas de 32 bits>: instala o Wine na base do motor e cria o Windows modelo, do qual cada app recebe uma cópia.
# Pode ser interrompido e repetido: cada etapa pronta deixa a sua marca. Roda com internet; os programas da pessoa, não.
set -u
VERSAO=$1; MODELO=$2; B32=${3:-0}; export DEBIAN_FRONTEND=noninteractive; mkdir -p /opt/quil
exec 9>/opt/quil/trava; flock 9
. /opt/quil/ambiente.sh
falha() { diz erro "$*"; exit 91; }
[ -f $Q/bits32 ] && B32=1; [ "$B32" = 1 ] && VERSAO="$VERSAO+32" # uma vez com 32 bits, sempre com 32 bits
[ "$(cat $Q/$MODELO/.versao 2>/dev/null)" = "$VERSAO" ] && { diz pronto; exit 0; }

if [ ! -f $Q/pacotes-2 ]; then
    diz pacotes; X=""
    [ "$ARQ" = arm64 ] && { dpkg --add-architecture amd64; X=":amd64"; }
    apt-get -q update >$Q/instalar.log 2>&1 || falha "não foi possível ler a lista de pacotes da Debian: $(tail -n 2 $Q/instalar.log)"
    P="wine64$X tigervnc-standalone-server socat curl ca-certificates mesa-vulkan-drivers$X libgl1-mesa-dri$X dxvk-wine64$X fonts-wine pulseaudio zstd"; [ "$ARQ" = arm64 ] && P="$P box64 libgl1 libglx-mesa0 libgl1-mesa-dri libvulkan1 mesa-vulkan-drivers libpulse0"
    # o andamento sai linha a linha para a pessoa ver que está vivo
    apt-get install -y -q --no-install-recommends -o APT::Status-Fd=8 $P 8>&1 >>$Q/instalar.log 2>&1 | while IFS=: read -r tipo pacote pct resto; do case "$tipo" in dlstatus|pmstatus) printf '@quil pct %s %s\n' "$tipo" "${pct%%.*}";; esac; done
    [ -x "$WINELOADER" ] && command -v Xtigervnc >/dev/null && command -v socat >/dev/null || falha "a instalação do Wine não terminou: $(tail -n 3 $Q/instalar.log)"
    dpkg --configure -a >>$Q/instalar.log 2>&1; apt-get clean; rm -rf /var/lib/apt/lists/* /usr/share/doc/* /usr/share/man/*; touch $Q/pacotes-2
fi

# Direct3D 12 pelo VKD3D-Proton (LGPL-2.1), direto de quem o publica e conferido pelo resumo. Sem ele, o Direct3D 12 fica com o vkd3d do próprio Wine.
if [ ! -f $Q/vkd3d/d3d12core.dll ]; then
    diz direct3d; Z=3.2; H=48c7bec7ce0846d045d97998a66a9d1a34bc7643ef6dae75a3cb81e810d08d9b; mkdir -p $Q/vkd3d
    curl -fsSL --retry 3 --max-time 600 -o /tmp/vkd3d.zst "https://github.com/HansKristian-Work/vkd3d-proton/releases/download/v$Z/vkd3d-proton-$Z.tar.zst" && [ "$(sha256sum </tmp/vkd3d.zst | cut -c1-64)" = $H ] && zstd -dqc /tmp/vkd3d.zst | tar -xf - -C $Q/vkd3d --strip-components=2 vkd3d-proton-$Z/x64 || echo "VKD3D-Proton não baixou" >>$Q/instalar.log
    rm -f /tmp/vkd3d.zst
fi
DLL=/usr/lib/x86_64-linux-gnu/wine/x86_64-windows; DLL32=/usr/lib/x86_64-linux-gnu/wine/i386-windows
# Programas de 32 bits: o Wine os executa dentro do processo de 64 bits (wow64) e só precisa das DLLs de 32, que vêm do pacote i386 da própria Debian (nada do resto dele)
if [ "$B32" = 1 ] && [ ! -f $Q/bits32 ]; then
    diz bits32; dpkg --add-architecture i386; mkdir -p /var/cache/quil32; cd /var/cache/quil32 || falha "sem lugar para baixar"
    { apt-get -q update && apt-get -q download libwine:i386; } >>$Q/instalar.log 2>&1 || falha "não foi possível baixar a parte de 32 bits do Wine: $(tail -n 2 $Q/instalar.log)"
    chmod u+w $DLL32 2>/dev/null; dpkg-deb --fsys-tarfile libwine_*_i386.deb | tar -xf - -C $DLL32 --strip-components=6 --wildcards './usr/lib/i386-linux-gnu/wine/i386-windows/*' || falha "a parte de 32 bits do Wine não abriu (falta espaço?)"
    [ -f $DLL32/kernel32.dll ] || falha "o pacote de 32 bits do Wine veio diferente do esperado"
    cd /; rm -rf /var/cache/quil32 /var/lib/apt/lists/*; dpkg --remove-architecture i386; touch $Q/bits32
fi
# ligar <pasta do Windows modelo> <pasta do Wine>: troca por links os arquivos iguais, comparados de uma vez pelo resumo
ligar() {
    (cd "$2" && sha256sum -- * 2>/dev/null) | LC_ALL=C sort >/tmp/quil-wine; (cd "$1" && find . -maxdepth 1 -type f -printf '%f\n' | xargs -d '\n' -r sha256sum --) | LC_ALL=C sort >/tmp/quil-modelo
    LC_ALL=C comm -12 /tmp/quil-wine /tmp/quil-modelo | cut -c67- | grep -viE '^(msvc|vcruntime|ucrtbase|concrt|mfc|atl|gdiplus|riched20)' | sed "s|^|$2/|" | xargs -d '\n' -r ln -sf -t "$1"
}
if [ "$(cat $Q/modelo/.versao 2>/dev/null)" != "$VERSAO" ]; then
    diz windows; N=$Q/modelo.novo; chmod -R u+w $N $Q/modelo 2>/dev/null; rm -rf $N; mkdir -p $N; tela 6 800x600 24 /tmp/quil-preparo.vnc
    export WINEPREFIX=$N WINEDLLOVERRIDES="winemenubuilder.exe=d;mscoree=;mshtml="
    wine wineboot.exe -i >>$Q/instalar.log 2>&1
    # serviços que nenhum programa usa aqui e que atrasam cada abertura
    { echo 'Windows Registry Editor Version 5.00'; for s in winebth PlugPlay Eventlog Spooler; do printf '\n[HKEY_LOCAL_MACHINE\\System\\CurrentControlSet\\Services\\%s]\n"Start"=dword:00000004\n' $s; done; printf '\n[HKEY_CURRENT_USER\\Software\\Wine\\Explorer]\n"Desktop"="Default"\n'; } >$N/drive_c/quil.reg
    wine regedit.exe /S 'C:\quil.reg' >>$Q/instalar.log 2>&1; rm -f $N/drive_c/quil.reg
    LD_PRELOAD=$Q/quilexec.so ${W%wine64}wineserver64 -w; kill $TELA
    [ -f $N/system.reg ] && [ -f $N/user.reg ] && [ -e $N/drive_c/windows/system32/kernel32.dll ] || falha "o Wine não criou o Windows: $(tail -n 3 $Q/instalar.log)"
    [ "$B32" = 0 ] || [ -e $N/drive_c/windows/syswow64/kernel32.dll ] || falha "o Wine não criou a parte de 32 bits do Windows"
    # as DLLs do Wine são cópias exatas das instaladas: viram links e cada app gasta poucos MB. As que instaladores costumam trocar continuam cópias.
    ligar $N/drive_c/windows/system32 $DLL; [ "$B32" = 1 ] && ligar $N/drive_c/windows/syswow64 $DLL32
    chmod -R a-w $DLL $DLL32 # um instalador que troque uma DLL grava na cópia do app, nunca na de todos
    rm -rf $N/drive_c/users/*/Temp/* $N/drive_c/windows/temp/*; rm -f $N/dosdevices/z:; echo "$VERSAO" >$N/.versao; rm -rf $Q/modelo; mv $N $Q/modelo
fi

if [ "$MODELO" = modelo-net ]; then
    diz net; N=$Q/modelo-net.novo; chmod -R u+w $N 2>/dev/null; rm -rf $N; cp -a $Q/modelo $N
    # o nome e o resumo SHA-256 do Mono certo estão dentro do appwiz.cpl do próprio Wine, que veio assinado pela Debian
    T=$(tr -d '\0' <$DLL/appwiz.cpl | grep -aoE 'wine-mono-[0-9.]+-x86\.msi|[0-9a-f]{64}'); A=$(echo "$T" | grep msi | head -n 1); H=$(echo "$T" | grep -A1 msi | grep -v msi | head -n 1); V=$(echo "$A" | sed 's/wine-mono-\(.*\)-x86.msi/\1/')
    [ -n "$A" ] && [ ${#H} = 64 ] || falha "não achei a versão do Mono que este Wine pede"
    M=/var/cache/$A; [ -f $M ] && [ "$(sha256sum <$M | cut -c1-64)" = "$H" ] || { curl -fsSL --retry 3 --max-time 1200 -o $M "https://dl.winehq.org/wine/wine-mono/$V/$A" || falha "não foi possível baixar o .NET do Wine (dl.winehq.org)"; }
    [ "$(sha256sum <$M | cut -c1-64)" = "$H" ] || { rm -f $M; falha "o .NET baixado não confere com o resumo publicado e foi apagado"; }
    diz netinstala; tela 6 800x600 24 /tmp/quil-preparo.vnc; export WINEPREFIX=$N WINEDLLOVERRIDES="winemenubuilder.exe=d;mshtml="
    ln -sf $M $N/drive_c/mono.msi; wine msiexec /i 'C:\mono.msi' /qn >>$Q/instalar.log 2>&1 # o modelo não tem o Z: (a raiz do Linux)
    LD_PRELOAD=$Q/quilexec.so ${W%wine64}wineserver64 -w; kill $TELA
    [ -d $N/drive_c/windows/mono/mono-2.0 ] || falha "o .NET do Wine não instalou: $(tail -n 3 $Q/instalar.log)"
    rm -rf $Q/mono; mv $N/drive_c/windows/mono $Q/mono; ln -s $Q/mono $N/drive_c/windows/mono; rm -f $M $N/drive_c/mono.msi $N/dosdevices/z:; chmod -R a-w $Q/mono
    echo "$VERSAO" >$N/.versao; rm -rf $Q/modelo-net; mv $N $Q/modelo-net
fi
diz pronto
