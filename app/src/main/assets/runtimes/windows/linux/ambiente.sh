# Ambiente comum do Wine no motor do Quil (lido por preparar.sh e abrir.sh).
Q=/opt/quil
ARQ=$(dpkg --print-architecture)
export XDG_RUNTIME_DIR=/run/user/0 LD_PRELOAD= WINEDEBUG="${WINEDEBUG:-fixme-all}" WINEARCH=win64
export WINELOADER=/usr/lib/wine/wine64 WINESERVER=/usr/lib/wine/wineserver64
diz() { printf '@quil %s\n' "$*"; }
# num aparelho ARM64 os binários x86-64 do Wine passam pelo Box64, que traduz o código e usa as bibliotecas nativas
if [ "$ARQ" = arm64 ]; then W="box64 $WINELOADER"; export BOX64_NOBANNER=1 BOX64_LOG=0; else W=$WINELOADER; fi
wine() { LD_PRELOAD=$Q/quilexec.so $W "$@"; }
# tela <numero> <LxA> <profundidade> <socket>: a tela virtual, só por socket de arquivo (nenhuma porta de rede é aberta)
tela() {
    mkdir -p /tmp/.X11-unix; chmod 1777 /tmp/.X11-unix 2>/dev/null
    rm -f "$4" "/tmp/.X11-unix/X$1" "/tmp/.X$1-lock"
    Xtigervnc ":$1" -geometry "$2" -depth "$3" -rfbport -1 -rfbunixpath "$4" -SecurityTypes None -FrameRate "$([ "${QUADROS:-0}" -gt 0 ] && [ "$QUADROS" -lt 60 ] && echo "$QUADROS" || echo 60)" -nolisten tcp -nolisten local -ac -s 0 -AlwaysShared >/tmp/quil-tela.log 2>&1 &
    TELA=$!; export DISPLAY=":$1"
    i=0; while [ ! -S "$4" ]; do i=$((i+1)); [ $i -gt 100 ] && { diz erro "a tela virtual não abriu: $(tail -n 2 /tmp/quil-tela.log | tr '\n' ' ')"; exit 90; }; kill -0 $TELA 2>/dev/null || { diz erro "a tela virtual fechou: $(tail -n 2 /tmp/quil-tela.log | tr '\n' ' ')"; exit 90; }; sleep 0.1; done
}
# graficos <cpu|gpu> <wine|dxvk> <wine|dxvk>: quem faz o OpenGL (e o WineD3D, que o usa), o Direct3D 8/9 e o Direct3D 10/11/12 do Windows em $WINEPREFIX. O 12 acompanha
# o 11 porque os dois dividem a mesma dxgi.dll. O que o Vulkan e o OpenGL compilam fica guardado por versão do driver: mudou o driver, o cache antigo é apagado.
graficos() {
    export LIBGL_ALWAYS_SOFTWARE=1; if [ "$1" = gpu ] && [ "${QUIL_GPU:-}" = 1 ]; then export GALLIUM_DRIVER=virpipe VTEST_SOCKET_NAME=/run/gpu/s
        # no OpenGL ES a gravação em textura sRGB não se desliga: sem esta extensão o Wine guarda as cores numa textura comum e o Direct3D 9 não sai lavado
        export MESA_EXTENSION_OVERRIDE=-GL_EXT_texture_sRGB_decode
    else unset GALLIUM_DRIVER VTEST_SOCKET_NAME MESA_EXTENSION_OVERRIDE; fi
    S=$WINEPREFIX/drive_c/windows/system32; N=""
    for f in d3d8 d3d9 d3d10core d3d11 dxgi d3d12 d3d12core; do
        case $f in d3d8|d3d9) q=$2;; *) q=$3;; esac; case $f in d3d12*) de=$Q/vkd3d;; *) de=/usr/lib/dxvk/wine64;; esac; x=""
        [ $q = dxvk ] && for i in $de/$f.dll $de/$f.dll.so; do [ -f $i ] && x=$i; done
        if [ -n "$x" ]; then N="$N,$f"; else x=/usr/lib/x86_64-linux-gnu/wine/x86_64-windows/$f.dll; fi; [ -f $x ] && ln -sf $x $S/$f.dll
    done
    export WINEDLLOVERRIDES="${DLLS:-winemenubuilder.exe=d;mscoree=;mshtml=}${N:+;${N#,}=n}"
    A=/root/cache-grafico/${QUIL_GPU_ID:-x}; [ -d $A ] || { rm -rf /root/cache-grafico; mkdir -p $A; }
    # o limite do perfil de desempenho: o DXVK segura o próprio jogo; o VKD3D-Proton segura o que mostra (e o jogo, se a sincronia vertical dele estiver ligada); nos outros só a tela é segurada
    [ "${QUADROS:-0}" -gt 0 ] && export DXVK_FRAME_RATE=$QUADROS VKD3D_FRAME_RATE=$QUADROS
    export MESA_SHADER_CACHE_DIR=$A DXVK_STATE_CACHE_PATH=$A VKD3D_SHADER_CACHE_PATH=$A DXVK_LOG_LEVEL=none VKD3D_DEBUG=none VKD3D_SHADER_DEBUG=none
}
# som: o PulseAudio recebe o som do Wine e o entrega por um soquete de arquivo (nenhuma porta de rede); o quilsom leva até a página
som() {
    command -v pulseaudio >/dev/null || return 0
    mkdir -p $XDG_RUNTIME_DIR; rm -f /tmp/quil-pa /tmp/quil.som
    pulseaudio -n --daemonize=no --use-pid-file=no --exit-idle-time=-1 --disable-shm=yes --log-level=error -L "module-native-protocol-unix socket=/tmp/quil-pa auth-anonymous=1" -L "module-null-sink sink_name=quil rate=48000 format=s16le channels=2" \
        -L "module-simple-protocol-unix socket=/tmp/quil.som record=true playback=false source=quil.monitor rate=48000 format=s16le channels=2" >/dev/null 2>&1 &
    PULSO=$!; export PULSE_SERVER=unix:/tmp/quil-pa PULSE_LATENCY_MSEC=40
    i=0; while [ ! -S /tmp/quil.som ] && [ $i -lt 50 ]; do i=$((i+1)); sleep 0.1; done; [ -S /tmp/quil.som ] && diz som
}
