"""Prepara o Node.js embutido do Quil a partir dos pacotes oficiais da Alpine Linux (os mesmos que o Linux do Quil usa).

Uso: python tools/node/preparar.py [--atualizar]        (precisa do openssl do Git no PATH e do NDK)

  sem opções    baixa exatamente o que está em tools/node/pacotes.lock.json (nome, versão, SHA-256) e recusa o resto
  --atualizar   resolve de novo pelos índices de hoje e regrava o lock

Gera app/src/main/jniLibsNode/<abi>/ (o Android só instala e executa arquivos lib*.so vindos do APK):
  libquilnode.so       o programa `node`
  libnmusl.so          a libc e o carregador da Alpine (musl): é ele que o Quil inicia, com o node como argumento
  libn*.so             as bibliotecas, renomeadas para lib*.so com as referências corrigidas no próprio ELF (nomes nunca maiores)
  libnicudata<v>.so    os dados completos do ICU (todos os idiomas), que a Alpine publica como arquivo, virados biblioteca com o NDK
  libnchamadas.so      native/node/chamadas.c, compilado com o NDK
  libquilnodeboot.so   native/node/quil-boot.js (texto)
Cada pacote tem a assinatura da Alpine e o SHA-256 conferidos. Nada deles é executado aqui.
"""
import importlib.util, io, json, os, pathlib, re, struct, subprocess, sys, tarfile, tempfile

RAIZ = pathlib.Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("linuxbase", RAIZ / "tools/linux-base/preparar.py")
base = importlib.util.module_from_spec(spec); spec.loader.exec_module(base)
LOCK = pathlib.Path(__file__).with_name("pacotes.lock.json")
ABIS = {"arm64-v8a": "aarch64", "x86_64": "x86_64"}
PEDIDOS = ["nodejs", "icu-data-full", "musl"]
NDK = pathlib.Path(os.environ.get("ANDROID_NDK_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk/ndk/29.0.14206865")
DT_NEEDED, DT_STRTAB, DT_SONAME, DT_RPATH, DT_RUNPATH = 1, 5, 14, 15, 29


def novo_nome(nome):
    """libz.so.1 -> libnz1.so; o prefixo n evita bater com outras bibliotecas do APK. A libc fica como está: o carregador a reconhece."""
    m = re.fullmatch(r"lib([^/]+?)\.so((?:\.\d+)*)", nome)
    if not m or nome.startswith("libc.musl"): return None
    novo = f"libn{m[1]}{m[2].replace('.', '')}.so"
    return novo if len(novo) <= len(nome) else f"lib{m[1]}{m[2].replace('.', '')}.so"


def dinamico(dados):
    if dados[:6] != b"\x7fELF\x02\x01": raise SystemExit("não é ELF de 64 bits little-endian")
    phoff = struct.unpack_from("<Q", dados, 0x20)[0]; tam, n = struct.unpack_from("<HH", dados, 0x36)
    phs = [struct.unpack_from("<IIQQQQQQ", dados, phoff + i * tam) for i in range(n)]
    onde = lambda va: next(va - p[3] + p[2] for p in phs if p[0] == 1 and p[3] <= va < p[3] + p[5])
    pos, ent = next(p[2] for p in phs if p[0] == 2), []
    while True:
        t, v = struct.unpack_from("<qQ", dados, pos); pos += 16
        if t == 0: break
        ent.append((t, v))
    return ent, onde(dict(ent)[DT_STRTAB]), [p[7] for p in phs if p[0] == 1]


def corrige(dados):
    ent, tab, _ = dinamico(dados); precisa = []
    def ler(o): return dados[tab + o:dados.index(b"\0", tab + o)].decode()
    for t, v in ent:
        nome = ler(v) if t in (DT_NEEDED, DT_SONAME, DT_RPATH, DT_RUNPATH) else ""
        if t in (DT_NEEDED, DT_SONAME):
            novo = novo_nome(nome) or nome
            dados[tab + v:tab + v + len(nome)] = novo.encode() + b"\0" * (len(nome) - len(novo))
            if t == DT_NEEDED: precisa.append(novo)
        elif t in (DT_RPATH, DT_RUNPATH): dados[tab + v:tab + v + len(nome)] = b"\0" * len(nome)
    return precisa


def arquivos(apk):
    """Arquivos regulares de um .apk (três gzip seguidos), com os links de biblioteca resolvidos; nada vai para o disco."""
    fim, links = {}, {}
    with tarfile.open(fileobj=io.BytesIO(apk), mode="r:gz", ignore_zeros=True) as t:
        for m in t:
            if m.isfile(): fim[m.name] = t.extractfile(m).read()
            elif m.issym(): links[m.name] = m.linkname
    return fim, links


def icu(dados, versao, arq, destino):
    """O icudt<v>l.dat como biblioteca: o mesmo conteúdo, no símbolo em que o ICU procura os dados embutidos."""
    alvo = {"aarch64": "aarch64-linux-android26", "x86_64": "x86_64-linux-android26"}[arq]
    with tempfile.TemporaryDirectory() as tmp:
        t = pathlib.Path(tmp); (t / "d.dat").write_bytes(dados); s = f"icudt{versao}_dat"
        (t / "d.S").write_text(f'.section .rodata\n.balign 16\n.globl {s}\n.type {s}, %object\n{s}:\n.incbin "d.dat"\n.size {s}, . - {s}\n.section .note.GNU-stack,"",%progbits\n')
        clang = next((NDK / "toolchains/llvm/prebuilt").glob("*/bin/clang.exe"), None) or next((NDK / "toolchains/llvm/prebuilt").glob("*/bin/clang"))
        r = subprocess.run([str(clang), f"--target={alvo}", "-shared", "-nostdlib", "-Wl,-z,max-page-size=16384", "-Wl,--build-id=none", f"-Wl,-soname,{destino.name}", "-o", str(destino), "d.S"], cwd=tmp, capture_output=True, text=True)
        if r.returncode: raise SystemExit(r.stderr)


def chamadas(arq, destino):
    """native/node/chamadas.c: deixa a libc da Alpine rodar dentro do filtro de chamadas do Android."""
    clang = next((NDK / "toolchains/llvm/prebuilt").glob("*/bin/clang.exe"), None) or next((NDK / "toolchains/llvm/prebuilt").glob("*/bin/clang"))
    r = subprocess.run([str(clang), f"--target={arq}-linux-android26", "-O2", "-Wall", "-Wextra", "-fPIC", "-fno-stack-protector", "-fno-builtin", "-shared", "-nostdlib", "-fvisibility=hidden",
                        "-Wl,-z,max-page-size=16384", "-Wl,-z,undefs", "-Wl,--build-id=none", "-Wl,--strip-all", f"-Wl,-soname,{destino.name}", "-o", str(destino), str(RAIZ / "native/node/chamadas.c")], capture_output=True, text=True)
    if r.returncode or r.stderr.strip(): raise SystemExit(r.stderr)


def main():
    atualizar = "--atualizar" in sys.argv[1:]
    lock = {} if atualizar else json.loads(LOCK.read_text(encoding="utf-8"))
    for abi, arq in ABIS.items():
        raiz = base.busca(f"{base.SITE}/releases/{arq}/alpine-minirootfs-{base.VERSAO}-{arq}.tar.gz", base.CACHE / f"alpine-minirootfs-{base.VERSAO}-{arq}.tar.gz")
        with tarfile.open(fileobj=io.BytesIO(raiz), mode="r:gz") as t:
            chaves = {pathlib.PurePosixPath(m.name).name: t.extractfile(m).read() for m in t.getmembers() if m.isfile() and m.name.endswith(".rsa.pub")}
        if atualizar:
            fim = base.resolve(base.indice(arq), PEDIDOS, [])
            lock[arq] = [{"nome": n, "versao": d["V"], "repo": d["repo"], "licenca": d.get("L", ""), "origem": d.get("o", n), "commit": d.get("c", ""), "site": d.get("U", ""), "C": d["C"]} for n, d in sorted(fim.items())]
        tudo, links = {}, {}
        for p in lock[arq]:
            arquivo = f"{p['nome']}-{p['versao']}.apk"
            dados = base.busca(f"{base.SITE}/{p['repo']}/{arq}/{arquivo}", base.CACHE / arq / arquivo); h = base.hashlib.sha256(dados).hexdigest()
            if p.setdefault("sha256", h) != h: raise SystemExit(f"{arquivo} ({arq}) não confere com o lock")
            if base.assinado_pela_alpine(dados, chaves) != p["C"]: raise SystemExit(f"{arquivo} ({arq}) não é o do índice")
            p["bytes"] = len(dados); f, l = arquivos(dados); tudo.update(f); links.update(l)
        def acha(nome):
            for pasta in ("usr/lib/", "lib/"):
                n = pasta + nome
                for _ in range(5): n = links[n] if links.get(n, "").startswith("usr/") else (n.rsplit("/", 1)[0] + "/" + links[n] if n in links else n)
                if n in tudo: return bytearray(tudo[n])
            raise SystemExit(f"biblioteca ausente: {nome}")
        saida = RAIZ / "app/src/main/jniLibsNode" / abi; saida.mkdir(parents=True, exist_ok=True)
        for f in saida.iterdir(): f.unlink()
        dat = next(n for n in tudo if re.search(r"/icudt\d+l\.dat$", n)); versao = re.search(r"icudt(\d+)l", dat)[1]
        originais = {}
        def poe(destino, dados):
            ent, tab, _ = dinamico(dados)
            for t, v in ent:
                if t == DT_NEEDED: nome = dados[tab + v:dados.index(b"\0", tab + v)].decode(); originais[novo_nome(nome) or nome] = nome
            falta = corrige(dados); (saida / destino).write_bytes(dados); return falta
        fila, feitos = poe("libquilnode.so", bytearray(tudo["usr/bin/node"])), {"libquilnode.so"}
        while fila:
            n = fila.pop()
            if n in feitos or n.startswith("libc.musl"): continue
            feitos.add(n)
            if n.startswith("libnicudata"): icu(tudo[dat], versao, arq, saida / n)
            else: fila += poe(n, acha(originais[n]))
        (saida / "libnmusl.so").write_bytes(tudo[f"lib/ld-musl-{arq}.so.1"] if f"lib/ld-musl-{arq}.so.1" in tudo else tudo[f"usr/lib/ld-musl-{arq}.so.1"])
        chamadas(arq, saida / "libnchamadas.so")
        (saida / "libquilnodeboot.so").write_bytes((RAIZ / "native/node/quil-boot.js").read_bytes())
        node = next(p for p in lock[arq] if p["nome"] == "nodejs")
        print(f"{abi}: node {node['versao']}, {len(feitos)} arquivos, ICU {versao}, {sum(f.stat().st_size for f in saida.iterdir()) / 1e6:.1f} MB; alinhamento mínimo",
              min(a for f in saida.iterdir() if f.name != "libquilnodeboot.so" for a in dinamico(bytearray(f.read_bytes()))[2]))
    if atualizar: LOCK.write_text(json.dumps(lock, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
