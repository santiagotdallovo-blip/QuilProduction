"""Prepara o Termux interno do Quil a partir dos arquivos oficiais do projeto Termux (o app Termux NÃO é usado).

Uso: python tools/termux/preparar.py <pasta>
     <pasta>/termux-bootstrap/bootstrap-{aarch64,x86_64,arm,i686}.zip
       (release bootstrap-2026.11.29-r1+apt.android-7 de https://github.com/termux/termux-packages)
     <pasta>/termux-proot/<arch>/{proot_5.1.107.102,libtalloc_2.5.0,libandroid-shmem_0.7}_<arch>.deb
       (https://packages.termux.dev/apt/termux-main/)
     Todos conferidos pelo SHA-256 publicado (abaixo) antes de qualquer uso.

Gera app/src/main/jniLibsTermux/<abi>/ (o Android só instala e executa arquivos lib*.so vindos do APK):
  libquilproot.so          o executável `proot`
  libquilprootloader.so    o carregador do proot (libexec/proot/loader)
  libquilprootloader32.so  o carregador de 32 bits (só nas ABIs de 64 bits)
  libqtalloc.so            libtalloc.so.2 renomeada (SONAME e a referência no proot corrigidos no próprio ELF)
  libandroid-shmem.so      dependência do proot
  libquiltermuxboot.so     o zip do bootstrap, sem mudança (o Quil o lê de onde o Android o instalar)
O RUNPATH do Termux é apagado de todos os ELF. Nada dos pacotes é executado aqui.
"""
import hashlib
import io
import lzma
import struct
import sys
import tarfile
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
ABIS = {"aarch64": "arm64-v8a", "x86_64": "x86_64", "arm": "armeabi-v7a", "i686": "x86"}
BOOTSTRAP = {
    "aarch64": "a8f258ab7f34d004c58d82c816040c8829e274ca1d22bcb2dec4b0beaade5be1",
    "x86_64": "b7ac20e2076d36fb286f4f19ac2a9404bf9f9eb4395293f4c9c16cc0a8eb7096",
    "arm": "29ea01ddbe12cb4e64ecab2ba0b47e73bcffebc40b540ec8527c4e7ab624506d",
    "i686": "b34a84228de5cf7901447df9713a0f50c7f5fbf8d2b63d4967c49fa4e3b96011",
}
DEBS = {
    "aarch64": {"proot_5.1.107.102_aarch64.deb": "10a394b585c2fc2b2c8502544f4e5f1be581dc8bfff79e8ba62f16207423e030",
                "libtalloc_2.5.0_aarch64.deb": "556591f43bb773ad8777e1a29522640866a55f95dab71914418b94a8c58ad5a7",
                "libandroid-shmem_0.7_aarch64.deb": "0da3a24d558b93c92bcf8d611e0826a99ff96e396b148e6cdf33b47c47c57ff6"},
    "x86_64": {"proot_5.1.107.102_x86_64.deb": "2497064226c15971be8131c7facead94a06c225347796326a383c832dca57758",
               "libtalloc_2.5.0_x86_64.deb": "b8c6d95f20075dc1f9ec6573575b2444e8d526e48e0d8d6d5cf4e071e6e06530",
               "libandroid-shmem_0.7_x86_64.deb": "ffa9e4c87467b158b148d0ff92dda796aa038276c2075af3269cdcdb06f25797"},
    "arm": {"proot_5.1.107.102_arm.deb": "d6912a83e1a149b3403afc116109d2974b378af599599b0124a68b07b2ca0c78",
            "libtalloc_2.5.0_arm.deb": "98ace4f1fcbb04b75e859a12b689a9ae4ac91ff8fd34ab221e5359c95ba47f52",
            "libandroid-shmem_0.7_arm.deb": "5832fd11dca9be2a288dd8fbc2b2799b289c812c7a8764f1f8234c425aa64ce5"},
    "i686": {"proot_5.1.107.102_i686.deb": "4029156c3c51d41e95f36b342d4049b40aa7f202e896fac1534d37891623a9a2",
             "libtalloc_2.5.0_i686.deb": "7994c6c6ec74a117630f5e8e88273bd701c4e475e638b69826879a32916f5e64",
             "libandroid-shmem_0.7_i686.deb": "e9ccecee1aeed7dd70ac93bf44a6ba1bf6d4cb9559aabeb086acdc89accb4ba4"},
}
PREFIXO = "data/data/com.termux/files/usr/"
ARQUIVOS = {
    "bin/proot": "libquilproot.so",
    "libexec/proot/loader": "libquilprootloader.so",
    "libexec/proot/loader32": "libquilprootloader32.so",
    "lib/libtalloc.so.2": "libqtalloc.so",
    "lib/libandroid-shmem.so": "libandroid-shmem.so",
}
RENOMEAR = {"libtalloc.so.2": "libqtalloc.so"}
DT_NEEDED, DT_STRTAB, DT_STRSZ, DT_SONAME, DT_RPATH, DT_RUNPATH, DT_VERNEED, DT_VERNEEDNUM = 1, 5, 10, 14, 15, 29, 0x6FFFFFFE, 0x6FFFFFFF


def corrigir_elf(dados: bytearray) -> tuple:
    """Troca nomes de bibliotecas no .dynstr (sem mudar deslocamentos) e apaga RUNPATH/RPATH. ELF de 32 ou 64 bits."""
    if dados[:4] != b"\x7fELF" or dados[5] != 1:
        raise ValueError("não é ELF little-endian")
    bits64 = dados[4] == 2
    if bits64:
        phoff = struct.unpack_from("<Q", dados, 0x20)[0]
        phentsize, phnum = struct.unpack_from("<HH", dados, 0x36)
        phs = []
        for i in range(phnum):
            tipo, _, off, va, _, filesz, _, _ = struct.unpack_from("<IIQQQQQQ", dados, phoff + i * phentsize)
            phs.append((tipo, off, va, filesz))
        dyn_fmt, dyn_size = "<qQ", 16
    else:
        phoff = struct.unpack_from("<I", dados, 0x1C)[0]
        phentsize, phnum = struct.unpack_from("<HH", dados, 0x2A)
        phs = []
        for i in range(phnum):
            tipo, off, va, _, filesz, _, _, _ = struct.unpack_from("<IIIIIIII", dados, phoff + i * phentsize)
            phs.append((tipo, off, va, filesz))
        dyn_fmt, dyn_size = "<iI", 8
    dinamico = next((p for p in phs if p[0] == 2), None)
    if dinamico is None:
        return [], []  # estático (o carregador do proot): nada a corrigir

    def deslocamento(vaddr):
        for tipo, off, va, filesz in phs:
            if tipo == 1 and va <= vaddr < va + filesz:
                return vaddr - va + off
        raise ValueError(f"endereço fora dos segmentos: {vaddr:#x}")

    entradas, pos = [], dinamico[1]
    while True:
        tag, val = struct.unpack_from(dyn_fmt, dados, pos)
        pos += dyn_size
        if tag == 0:
            break
        entradas.append((tag, val))
    tab = dict((t, v) for t, v in entradas if t in (DT_STRTAB, DT_STRSZ, DT_VERNEED, DT_VERNEEDNUM))
    strtab = deslocamento(tab[DT_STRTAB])

    def ler(o):
        fim = dados.index(b"\0", strtab + o)
        return dados[strtab + o:fim].decode()

    def trocar(o, motivo, feitos):
        nome = ler(o)
        if nome in RENOMEAR:
            novo = RENOMEAR[nome].encode()
            assert len(novo) <= len(nome)
            dados[strtab + o:strtab + o + len(nome)] = novo + b"\0" * (len(nome) - len(novo))
            feitos.append(f"{motivo} {nome} -> {RENOMEAR[nome]}")

    feitos, needed = [], []
    for tag, val in entradas:
        if tag in (DT_NEEDED, DT_SONAME):
            trocar(val, "NEEDED" if tag == DT_NEEDED else "SONAME", feitos)
            if tag == DT_NEEDED:
                needed.append(ler(val))
        elif tag in (DT_RPATH, DT_RUNPATH):
            nome = ler(val)
            dados[strtab + val:strtab + val + len(nome)] = b"\0" * len(nome)
            feitos.append(f"RUNPATH {nome} apagado")
    if DT_VERNEED in tab:
        pos = deslocamento(tab[DT_VERNEED])
        for _ in range(tab[DT_VERNEEDNUM]):
            _, _, vn_file, _, vn_next = struct.unpack_from("<HHIII", dados, pos)
            trocar(vn_file, "VERNEED", feitos)
            if vn_next == 0:
                break
            pos += vn_next
    return feitos, needed


def ler_deb(caminho: Path) -> dict:
    """Arquivos regulares do data.tar do .deb (links simbólicos resolvidos), sem extrair nada em disco."""
    dados = caminho.read_bytes()
    assert dados[:8] == b"!<arch>\n"
    pos = 8
    while pos < len(dados):
        cab = dados[pos:pos + 60]
        nome = cab[:16].decode().strip().rstrip("/")
        tamanho = int(cab[48:58].decode().strip())
        conteudo = dados[pos + 60:pos + 60 + tamanho]
        pos += 60 + tamanho + (tamanho % 2)
        if nome.startswith("data.tar"):
            bruto = lzma.decompress(conteudo) if nome.endswith(".xz") else conteudo
            arquivos, links = {}, {}
            with tarfile.open(fileobj=io.BytesIO(bruto)) as t:
                for m in t.getmembers():
                    caminho_m = m.name.removeprefix("./")
                    if m.isfile():
                        arquivos[caminho_m] = t.extractfile(m).read()
                    elif m.issym():
                        links[caminho_m] = str(Path(caminho_m).parent / m.linkname).replace("\\", "/")
            for link, alvo in links.items():
                for _ in range(5):
                    alvo = links.get(alvo, alvo)
                if alvo in arquivos:
                    arquivos[link] = arquivos[alvo]
            return arquivos
    raise ValueError(f"{caminho.name}: sem data.tar")


def conferido(arquivo: Path, esperado: str) -> bytes:
    dados = arquivo.read_bytes()
    if hashlib.sha256(dados).hexdigest() != esperado:
        sys.exit(f"SHA-256 diferente em {arquivo.name}")
    return dados


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    pasta = Path(sys.argv[1])
    for arch, abi in ABIS.items():
        conteudo = {}
        for nome, esperado in DEBS[arch].items():
            arquivo = pasta / "termux-proot" / arch / nome
            if not arquivo.is_file():
                sys.exit(f"falta {arquivo}")
            conferido(arquivo, esperado)
            conteudo.update(ler_deb(arquivo))
        boot = pasta / "termux-bootstrap" / f"bootstrap-{arch}.zip"
        zipdados = conferido(boot, BOOTSTRAP[arch])
        saida = RAIZ / "app/src/main/jniLibsTermux" / abi
        if saida.exists():
            for f in saida.iterdir():
                f.unlink()
        saida.mkdir(parents=True, exist_ok=True)
        for origem, destino in ARQUIVOS.items():
            caminho = PREFIXO + origem
            if caminho not in conteudo:
                if origem.endswith("loader32"):
                    continue  # só existe nas ABIs de 64 bits
                sys.exit(f"{arch}: falta {origem}")
            dados = bytearray(conteudo[caminho])
            feitos, needed = corrigir_elf(dados)
            (saida / destino).write_bytes(dados)
            print(f"{abi} {destino}: {len(dados)} B; NEEDED {needed}; " + "; ".join(feitos))
        (saida / "libquiltermuxboot.so").write_bytes(zipdados)
        print(f"{abi} libquiltermuxboot.so: {len(zipdados) / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
