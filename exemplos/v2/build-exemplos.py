#!/usr/bin/env python3
"""Gera os arquivos binários dos exemplos V2 e empacota cada pasta em um .quil (zip).
Uso: python build-exemplos.py   (dentro da pasta exemplos/v2)"""
import os
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))

# add.wasm mínimo: exporta add(i32, i32) -> i32 (montado à mão, sem toolchain)
WASM = bytes([0, 0x61, 0x73, 0x6D, 1, 0, 0, 0,
              1, 7, 1, 0x60, 2, 0x7F, 0x7F, 1, 0x7F,
              3, 2, 1, 0,
              7, 7, 1, 3, 0x61, 0x64, 0x64, 0, 0,
              0x0A, 9, 1, 7, 0, 0x20, 0, 0x20, 1, 0x6A, 0x0B])


def pack(folder: str) -> None:
    src = os.path.join(HERE, folder)
    out = os.path.join(HERE, folder + '.quil')
    with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED) as z:
        for root, _, files in os.walk(src):
            for f in sorted(files):
                p = os.path.join(root, f)
                z.write(p, os.path.relpath(p, src).replace(os.sep, '/'))
    print(out, os.path.getsize(out), 'bytes')


if __name__ == '__main__':
    assets = os.path.join(HERE, 'assets-bundle')
    with open(os.path.join(assets, 'add.wasm'), 'wb') as f:
        f.write(WASM)
    with open(os.path.join(assets, 'big.bin'), 'wb') as f:
        f.write(bytes((i & 255) for i in range(1048576)))
    for folder in ('assets-bundle', 'crm-servidor'):
        if os.path.isdir(os.path.join(HERE, folder)):
            pack(folder)
