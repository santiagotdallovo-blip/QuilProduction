"""Divide a imagem de disco em blocos de 256 KB comprimidos um a um (blocos só de zeros ficam de fora).

Uso: python3 -I empacotar.py <disco.img> <saida.pack> <saida.json>
O Android devolve um bloco por vez a partir do deslocamento anotado no índice.
"""
import gzip
import hashlib
import json
import sys

CHUNK = 256 * 1024


def main():
    source, pack_path, index_path = sys.argv[1:4]
    chunks, offset, total, digest = [], 0, 0, hashlib.sha256()
    with open(source, "rb") as disk, open(pack_path, "wb") as pack:
        while data := disk.read(CHUNK):
            total += len(data)
            if data.count(0) == len(data):
                chunks.append(None)
                continue
            packed = gzip.compress(data, compresslevel=9, mtime=0)
            pack.write(packed)
            digest.update(packed)
            chunks.append([offset, len(packed)])
            offset += len(packed)
    with open(index_path, "w") as out:
        json.dump({"formato": 1, "bloco": CHUNK, "tamanho": total, "sha256": digest.hexdigest(), "blocos": chunks}, out, separators=(",", ":"))
    used = sum(1 for c in chunks if c)
    print(f"disco {total / 1048576:.0f} MB, {used} de {len(chunks)} blocos com dados, pacote {offset / 1048576:.1f} MB")


if __name__ == "__main__":
    main()
