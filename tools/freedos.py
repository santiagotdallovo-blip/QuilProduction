"""Extrai do disquete OFICIAL do FreeDOS 1.4 só o que o Quil embute para abrir programas de DOS (.com/.exe/.bat antigos).

Uso: python -I tools/freedos.py <FD14-FloppyEdition.zip> [--listar]
Origem: https://www.ibiblio.org/pub/micro/pc-stuff/freedos/files/distributions/1.4/FD14-FloppyEdition.zip
O SHA-256 do zip é conferido com o publicado em verify.txt do mesmo lugar. Nada do zip é executado aqui.
Saída: app/src/main/assets/runtimes/abridor/dos-{boot.bin, KERNEL.SYS, COMMAND.COM, FDAPM.COM, MEM.EXE, MORE.EXE, XCOPY.EXE, ATTRIB.COM}
"""
import hashlib
import struct
import sys
import zipfile
from pathlib import Path

SHA = "45b1fa7c52dd996c3bfa5e352ffcd410781b952a6ad629f15a4c9ec4bbaefc5a"
WANTED = ["KERNEL.SYS"] + ["FREEDOS/BIN/" + n for n in ("COMMAND.COM", "FDAPM.COM", "MEM.EXE", "MORE.EXE", "XCOPY.EXE", "ATTRIB.COM")]
OUT = Path(__file__).resolve().parent.parent / "app/src/main/assets/runtimes/abridor"


class Fat12:
    def __init__(self, img):
        self.img = img
        self.bps, self.spc, res, nf, rde, _, _, spf = struct.unpack_from("<HBHBHHBH", img, 11)
        self.root = (res + nf * spf) * self.bps
        self.data = self.root + rde * 32
        self.fat = img[res * self.bps:(res + spf) * self.bps]

    def next(self, c):
        o = c + c // 2
        v = self.fat[o] | self.fat[o + 1] << 8
        return v >> 4 if c & 1 else v & 0xFFF

    def read(self, c, size=None):
        out, seen, step = b"", set(), self.spc * self.bps
        while 2 <= c < 0xFF0 and c not in seen:
            seen.add(c)
            out += self.img[self.data + (c - 2) * step:self.data + (c - 1) * step]
            c = self.next(c)
        return out if size is None else out[:size]

    def walk(self, block=None, prefix=""):
        block = self.img[self.root:self.data] if block is None else block
        for i in range(0, len(block), 32):
            e = block[i:i + 32]
            if e[0] == 0:
                break
            if e[0] == 0xE5 or e[11] == 0x0F or e[11] & 8 or e[0] == 0x2E:
                continue
            base, ext = e[:8].decode("latin1").strip(), e[8:11].decode("latin1").strip()
            name = prefix + base + ("." + ext if ext else "")
            c, size = struct.unpack_from("<HI", e, 26)
            if e[11] & 0x10:
                yield from self.walk(self.read(c), name + "/")
            else:
                yield name, self.read(c, size)


def main():
    raw = Path(sys.argv[1]).read_bytes()
    if hashlib.sha256(raw).hexdigest() != SHA:
        sys.exit("SHA-256 do zip não confere com o publicado")
    img = zipfile.ZipFile(sys.argv[1]).read("144m/x86BOOT.img")
    files = dict(Fat12(img).walk())
    if "--listar" in sys.argv:
        for n, b in files.items():
            print(len(b), n)
        return
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "dos-boot.bin").write_bytes(img[:512])
    for w in WANTED:
        if w not in files:
            print("ausente:", w)
            continue
        (OUT / ("dos-" + w.rsplit("/", 1)[-1])).write_bytes(files[w])
    for f in sorted(OUT.glob("dos-*")):
        print(f.stat().st_size, hashlib.sha256(f.read_bytes()).hexdigest()[:16], f.name)


main()
