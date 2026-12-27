#!/usr/bin/env python3
"""Empacota uma pasta de app do Quil em um .quil (zip determinístico).

Uso:  python pack.py pasta-do-app saida.quil
Valide antes com:  node validate.mjs pasta-do-app
Para assinar:      node sign.mjs sign pasta-do-app --key chave.pem   (antes de empacotar)
"""
import os
import sys
import zipfile

IGNORED_NAMES = {".ds_store", "thumbs.db"}
MAX_FILE = 2 * 1024 ** 3


def files(root):
    for base, dirs, names in os.walk(root):
        dirs[:] = sorted(d for d in dirs if d != "__MACOSX")
        for name in sorted(names):
            if name.lower() in IGNORED_NAMES:
                continue
            path = os.path.join(base, name)
            if os.path.islink(path):
                raise SystemExit(f"links simbólicos não são permitidos: {path}")
            yield path, os.path.relpath(path, root).replace(os.sep, "/")


def pack(root, out):
    if not os.path.isdir(root):
        raise SystemExit(f"não é uma pasta: {root}")
    out_abs = os.path.abspath(out)
    count = total = 0
    with zipfile.ZipFile(out, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for path, rel in files(root):
            if os.path.abspath(path) == out_abs:
                continue
            size = os.path.getsize(path)
            if size > MAX_FILE:
                raise SystemExit(f"arquivo grande demais: {rel}")
            info = zipfile.ZipInfo(rel, date_time=(2020, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.flag_bits |= 0x800  # nomes em UTF-8
            with open(path, "rb") as f:
                z.writestr(info, f.read())
            count += 1
            total += size
    if count == 0:
        os.remove(out)
        raise SystemExit("a pasta está vazia")
    print(f"{out}: {count} arquivo(s), {total} bytes -> {os.path.getsize(out)} bytes")


if __name__ == "__main__":
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    pack(sys.argv[1], sys.argv[2])
