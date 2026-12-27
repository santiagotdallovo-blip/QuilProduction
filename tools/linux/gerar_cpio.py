"""Empacota uma pasta como initramfs (formato cpio "newc" + gzip), com dono root e o nó /dev/console.

Uso: python3 -I gerar_cpio.py <pasta> <saida.gz>
"""
import gzip
import os
import stat
import sys


def entry(name, mode, data=b"", rdev=(0, 0), ino=0):
    encoded = name.encode() + b"\0"
    fields = [ino, mode, 0, 0, 1, 0, len(data), 0, 0, rdev[0], rdev[1], len(encoded), 0]
    head = b"070701" + b"".join(b"%08X" % f for f in fields) + encoded
    head += b"\0" * (-len(head) % 4)
    return head + data + b"\0" * (-len(data) % 4)


def main():
    root, out = sys.argv[1], sys.argv[2]
    names = []
    for current, dirs, files in os.walk(root):
        for name in dirs + files:
            names.append(os.path.relpath(os.path.join(current, name), root).replace(os.sep, "/"))
    blocks, ino = [], 1
    for name in sorted(names):
        path = os.path.join(root, name)
        info = os.lstat(path)
        if stat.S_ISLNK(info.st_mode):
            data = os.readlink(path).encode()
        elif stat.S_ISREG(info.st_mode):
            with open(path, "rb") as f:
                data = f.read()
        else:
            data = b""
        blocks.append(entry(name, info.st_mode, data, ino=ino))
        ino += 1
    blocks.append(entry("dev/console", stat.S_IFCHR | 0o600, rdev=(5, 1), ino=ino))
    blocks.append(entry("TRAILER!!!", 0))
    raw = b"".join(blocks)
    raw += b"\0" * (-len(raw) % 512)
    with open(out, "wb") as f:
        f.write(gzip.compress(raw, compresslevel=9, mtime=0))
    print(f"initramfs: {len(names)} entradas, {len(raw) / 1048576:.1f} MB ({os.path.getsize(out) / 1048576:.1f} MB comprimido)")


if __name__ == "__main__":
    main()
