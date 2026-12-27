"""Confere se as bibliotecas nativas de 64 bits de um APK suportam páginas de memória de 16 KB.

  python tools/alinhamento16k.py app.apk

Lê o alinhamento dos segmentos PT_LOAD de cada .so (precisa ser >= 16384 em arm64-v8a e x86_64).
Sai com código 1 se alguma biblioteca de 64 bits não estiver alinhada.
"""
import struct
import sys
import zipfile


def load_align(data):
    if data[:4] != b"\x7fELF" or data[4] != 2:  # só ELF64
        return None
    end = "<" if data[5] == 1 else ">"
    e_phoff = struct.unpack_from(end + "Q", data, 0x20)[0]
    e_phentsize, e_phnum = struct.unpack_from(end + "HH", data, 0x36)
    aligns = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from(end + "I", data, off)[0]
        if p_type == 1:
            aligns.append(struct.unpack_from(end + "Q", data, off + 0x30)[0])
    return min(aligns) if aligns else None


def main(path):
    bad, other, total, sizes = [], [], 0, {}
    with zipfile.ZipFile(path) as z:
        for info in z.infolist():
            if not info.filename.startswith("lib/") or not info.filename.endswith(".so"):
                continue
            abi = info.filename.split("/")[1]
            sizes[abi] = sizes.get(abi, [0, 0])
            sizes[abi][0] += info.compress_size
            sizes[abi][1] += info.file_size
            if abi not in ("arm64-v8a", "x86_64"):
                continue
            data = z.read(info)
            # não são bibliotecas de 64 bits: pacote de dados com nome .so (o Android só extrai lib*.so) e o carregador de 32 bits do proot
            if data[:2] == b"PK" or data[:5] == b"\x7fELF\x01" or info.filename.endswith("/libquilnodeboot.so"):
                other.append(info.filename); continue
            total += 1
            align = load_align(data)
            ok = align is not None and align >= 16384
            if not ok:
                bad.append((info.filename, align))
    for abi, (c, u) in sorted(sizes.items()):
        print(f"{abi:12} comprimido {c / 1048576:6.1f} MB  instalado {u / 1048576:6.1f} MB")
    print(f"{total} bibliotecas de 64 bits; sem alinhamento de 16 KB: {len(bad)}")
    if other:
        print(f"{len(other)} arquivos com nome .so que não são bibliotecas de 64 bits (dados ou 32 bits): " + ", ".join(sorted({n.split('/')[-1] for n in other})))
    for name, align in bad:
        print("  ", name, align)
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
