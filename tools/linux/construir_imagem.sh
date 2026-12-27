#!/bin/bash
# Constrói a imagem do Linux interno do Quil (Alpine x86, para o emulador v86) dentro do WSL, como root.
#
# Uso: construir_imagem.sh <pasta-de-downloads> <pasta-de-saida>
#   <pasta-de-downloads> precisa ter alpine-minirootfs/ e alpine-tool/apk-tools-static-*.apk (já baixados).
#   Saída: vmlinuz-virt, initramfs-virt, base.pack, base.json, pacotes.json
#
# Segurança: o apk.static é conferido pela assinatura oficial antes de rodar; os pacotes são conferidos pelo
# próprio apk com as chaves do minirootfs oficial.
set -euo pipefail

DL=$(readlink -f "$1")
OUT=$(readlink -f "$2")
HERE=$(dirname "$(readlink -f "$0")")
W=/root/quil-linux
ALPINE=https://dl-cdn.alpinelinux.org/alpine/v3.24
DISK_SIZE=3G
PACKAGES="alpine-base bash coreutils python3 git curl openssh-client-default jq ca-certificates e2fsprogs linux-virt"

[ "$(id -u)" = 0 ] || { echo "rode como root"; exit 1; }
umount -R "$W/rootfs/proc" "$W/rootfs/dev" 2>/dev/null || true
rm -rf "$W/rootfs" "$W/keys" "$W/stage"
mkdir -p "$W"/{rootfs,keys,stage,cache} "$OUT"

MINI=$(ls "$DL"/alpine-minirootfs/alpine-minirootfs-*-x86.tar.gz)
tar -xzf "$MINI" -C "$W/rootfs"
cp "$W"/rootfs/usr/share/apk/keys/*.rsa.pub "$W/keys/" 2>/dev/null || true
cp "$W"/rootfs/etc/apk/keys/*.rsa.pub "$W/keys/" 2>/dev/null || true

TOOL=$(ls "$DL"/alpine-tool/apk-tools-static-*.apk)
python3 -I "$HERE/verificar_apk.py" "$TOOL" "$W/keys" sbin/apk.static "$W/stage/apk.static"
chmod 755 "$W/stage/apk.static"

printf '%s/main\n%s/community\n' "$ALPINE" "$ALPINE" > "$W/rootfs/etc/apk/repositories"
mount -t proc proc "$W/rootfs/proc"
mount --rbind /dev "$W/rootfs/dev"
mount --make-rslave "$W/rootfs/dev"
cp /etc/resolv.conf "$W/stage/resolv.conf"
cp /etc/resolv.conf "$W/rootfs/etc/resolv.conf"
trap 'umount -R "$W/rootfs/proc" 2>/dev/null || true; umount -R "$W/rootfs/dev" 2>/dev/null || true' EXIT

"$W/stage/apk.static" --arch x86 --root "$W/rootfs" --cache-dir "$W/cache" --no-progress add $PACKAGES

KVER=$(ls "$W/rootfs/lib/modules")
echo "kernel $KVER"

# Poda de módulos que a máquina virtual não tem (reduz o APK)
M="$W/rootfs/lib/modules/$KVER/kernel"
for d in drivers/gpu drivers/infiniband drivers/media drivers/net/wireless drivers/staging drivers/hv drivers/xen sound \
         drivers/net/ethernet/mellanox drivers/net/ethernet/intel drivers/net/ethernet/broadcom drivers/iio drivers/isdn \
         drivers/scsi/mpi3mr drivers/scsi/qla2xxx drivers/scsi/lpfc drivers/accel; do
    rm -rf "${M:?}/$d"
done
chroot "$W/rootfs" /sbin/depmod "$KVER"

# Sistema inicial próprio: busybox + só os módulos do disco, na ordem das dependências
I="$W/stage/initrd"
mkdir -p "$I"/{bin,lib,m,proc,dev,newroot}
cp "$W/rootfs/bin/busybox" "$I/bin/busybox"
cp "$W/rootfs/lib/ld-musl-i386.so.1" "$I/lib/"
install -m 755 "$HERE/guest/init" "$I/init"
for mod in ata_piix ata_generic sd_mod ext4 crc32c_generic; do
    chroot "$W/rootfs" /sbin/modprobe -S "$KVER" --show-depends "$mod" 2>/dev/null || true
done | awk '$1=="insmod" && !seen[$2]++ {print $2}' > "$W/stage/modulos.txt"
[ -s "$W/stage/modulos.txt" ] || { echo "ERRO: nenhum modulo para o sistema inicial"; exit 1; }
: > "$I/modules.order"
while read -r f; do
    name=$(basename "$f"); name=${name%.gz}
    case "$f" in
        *.gz) gzip -dc "$W/rootfs$f" > "$I/m/$name" ;;
        *) cp "$W/rootfs$f" "$I/m/$name" ;;
    esac
    echo "$name" >> "$I/modules.order"
done < "$W/stage/modulos.txt"
echo $(cat "$I/modules.order")
python3 -I "$HERE/gerar_cpio.py" "$I" "$W/stage/initramfs-quil"

# Configuração do Linux do Quil
install -d "$W/rootfs/etc/quil" "$W/rootfs/mnt/quil" "$W/rootfs/mnt/dados"
install -m 755 "$HERE/guest/rcS" "$HERE/guest/console" "$HERE/guest/agente.sh" "$HERE/guest/desligar" "$W/rootfs/etc/quil/"
install -m 644 "$HERE/guest/agente.py" "$W/rootfs/etc/quil/agente.py"
install -m 644 "$HERE/guest/inittab" "$W/rootfs/etc/inittab"
install -m 644 "$HERE/guest/profile.sh" "$W/rootfs/etc/profile.d/quil.sh"
echo quil > "$W/rootfs/etc/hostname"
printf '127.0.0.1 localhost quil\n::1 localhost\n' > "$W/rootfs/etc/hosts"
printf '/dev/sda / ext4 rw,noatime 0 0\n' > "$W/rootfs/etc/fstab"
sed -i 's#^root:x:0:0:root:/root:/bin/sh#root:x:0:0:root:/root:/bin/bash#' "$W/rootfs/etc/passwd"
chroot "$W/rootfs" /usr/bin/python3 -I -m py_compile /etc/quil/agente.py

[ -e "$W/rootfs/usr/bin/python" ] || ln -s python3 "$W/rootfs/usr/bin/python"

# Inventário de licenças (obrigação das licenças dos pacotes)
python3 -I "$HERE/inventario.py" "$W/rootfs/lib/apk/db/installed" "$OUT/pacotes.json"

cp "$W/rootfs/boot/vmlinuz-virt" "$OUT/vmlinuz-virt"
cp "$W/stage/initramfs-quil" "$OUT/initramfs-virt"
umount -R "$W/rootfs/proc"
umount -R "$W/rootfs/dev"
trap - EXIT
rm -rf "$W/rootfs/boot"/* "$W/rootfs/var/cache/apk"/* "$W/rootfs/etc/resolv.conf"
du -sh "$W/rootfs"

rm -f "$W/stage/disk.img"
mkfs.ext4 -q -F -L quilroot -J size=32 -E lazy_itable_init=0,lazy_journal_init=0 -d "$W/rootfs" "$W/stage/disk.img" "$DISK_SIZE"
python3 -I "$HERE/empacotar.py" "$W/stage/disk.img" "$OUT/base.pack" "$OUT/base.json"
rm -f "$W/stage/disk.img"
du -sh "$W/cache"
ls -l "$OUT"
