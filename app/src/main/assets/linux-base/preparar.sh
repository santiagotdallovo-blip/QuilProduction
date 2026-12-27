#!/bin/sh
# Primeira vez do Linux do Quil neste app, sem internet: os programas de início e os caminhos que os apps antigos conhecem.
# $1 = pacotes de início; $2 = pacotes que o app tinha antes (depois de uma restauração), instalados se estiverem no APK.
set -e
ln -sfn /opt/quil/chave.rsa.pub /etc/apk/keys/quil-linux.rsa.pub
cp /opt/quil/repositorios.txt /etc/apk/repositories
apk add --no-progress --no-network --repositories-file /opt/quil/local.txt $1
# a linha de base: o inventário de dependências separa o que veio pronto do que o app instalou depois
awk '/^P:/{p=substr($0,3)} /^V:/{print p "\t" substr($0,3)}' $(ls /lib/apk/db/installed /usr/lib/apk/db/installed 2>/dev/null | head -n 1) > /etc/apk/quil-base.txt
for p in $2; do apk add --no-progress --no-network --repositories-file /opt/quil/local.txt "$p" || echo "falta: $p" >&2; done
mkdir -p /data/data/com.termux/files /data/data/com.termux/cache /etc/profile.d /usr/local/bin
ln -sfn /usr /data/data/com.termux/files/usr
ln -sfn /root /data/data/com.termux/files/home
for d in etc var tmp; do [ -e /usr/$d ] || ln -s /$d /usr/$d; done
for p in bash sh; do [ -e /usr/bin/$p ] || ln -s /bin/$p /usr/bin/$p; done
for p in pkg apt apt-get; do [ -e /usr/bin/$p ] || ln -s /opt/quil/bin/$p /usr/bin/$p; done
cat > /etc/profile.d/quil.sh <<'FIM'
case ":$PATH:" in *:/opt/quil/bin:*) ;; *) export PATH="$PATH:/opt/quil/bin" ;; esac
[ -n "$BASH_VERSION" ] && PS1='\[\e[36m\]\w\[\e[0m\] \$ '
FIM
command -v bash >/dev/null; command -v tcc >/dev/null; command -v make >/dev/null
