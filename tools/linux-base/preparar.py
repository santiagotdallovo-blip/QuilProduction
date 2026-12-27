"""Monta o Linux próprio do Quil: a raiz oficial da Alpine e um repositório de pacotes nosso, para instalar tudo sem internet.

Uso: python tools/linux-base/preparar.py [--atualizar] [abi ...]        (precisa do openssl do Git no PATH)

  sem opções    baixa exatamente o que está em tools/linux-base/pacotes.lock.json (nome, versão, SHA-256) e recusa o resto
  --atualizar   resolve de novo pelos índices de hoje e regrava o lock (revise a diferença antes de entregar)

Gera, por arquitetura, app/src/main/linuxBase/<abi>/linux/<arch>.tar com:
  raiz.tar.gz            alpine-minirootfs, sem mudança nenhuma
  repo/<arch>/*.apk      os pacotes originais, com a assinatura da Alpine dentro de cada um
  repo/<arch>/APKINDEX.tar.gz   o índice deste repositório, assinado por uma chave nossa
  chave.rsa.pub          a parte pública dela (vai para /etc/apk/keys da raiz)
  lib/quilmem.so         tools/linux-base/quilmem.c, compilado com o NDK sem libc (vai em LD_PRELOAD)
  base.json              versão, pacotes instalados de início e a lista completa com licença, origem e commit do aports

A chave particular é criada na hora e jogada fora: índice, chave pública e pacotes viajam juntos dentro do APK (que tem a
assinatura do app), então não existe segredo para guardar nem para vazar. Nada dos pacotes é executado aqui.
"""
import base64, concurrent.futures, gzip, hashlib, io, json, os, pathlib, re, shutil, subprocess, sys, tarfile, tempfile, urllib.request

RAIZ = pathlib.Path(__file__).resolve().parents[2]
LOCK = pathlib.Path(__file__).with_name("pacotes.lock.json")
SERIE, VERSAO = "v3.25", "3.25.1"
SITE = f"https://dl-cdn.alpinelinux.org/alpine/{SERIE}"
ARQS = {"arm64-v8a": "aarch64", "armeabi-v7a": "armv7", "x86_64": "x86_64", "x86": "x86"}
CACHE = pathlib.Path(os.environ.get("QUIL_LINUX_CACHE") or RAIZ / "native/linux-base/cache")
# instalados na primeira vez: um shell completo e um compilador C, para trabalhar sem internet desde o começo
INICIO = ("bash coreutils findutils grep sed gawk tar gzip xz patch diffutils less nano curl ca-certificates file procps-ng "
          "ncurses zip unzip jq make tcc tcc-libs-static musl-dev").split()
# também vêm no APK e instalam sem internet quando forem pedidos
EXTRA = "python3 py3-pip git openssh sqlite rsync tmux lua5.4 bind-tools tree wget".split()


def busca(url, destino=None):
    if destino and destino.is_file(): return destino.read_bytes()
    for vez in range(4):
        try:
            with urllib.request.urlopen(url, timeout=60) as r: dados = r.read()
            break
        except Exception:
            if vez == 3: raise
    if destino:
        destino.parent.mkdir(parents=True, exist_ok=True)
        parte = destino.with_suffix(destino.suffix + ".parte"); parte.write_bytes(dados); parte.replace(destino)
    return dados


def indice(arq):
    pacotes = {}
    for repo in ("main", "community"):
        with tarfile.open(fileobj=io.BytesIO(busca(f"{SITE}/{repo}/{arq}/APKINDEX.tar.gz")), mode="r:gz") as t:
            texto = t.extractfile("APKINDEX").read().decode()
        for bloco in texto.split("\n\n"):
            d = {l[0]: l[2:] for l in bloco.split("\n") if len(l) > 1 and l[1] == ":"}
            if "P" in d and d["P"] not in pacotes: pacotes[d["P"]] = dict(d, repo=repo, bloco=bloco.strip("\n"))
    return pacotes


def nome_de(dep): return re.split(r"[=<>~]", dep)[0]


def resolve(pacotes, pedidos, ja):
    """Fecho das dependências. `ja` = o que a raiz já traz (também entra no repositório, para o apk poder reinstalar)."""
    quem = {}
    for n, d in pacotes.items():
        for p in d.get("p", "").split(): quem.setdefault(nome_de(p), []).append(n)
    fim, fila = {}, list(pedidos) + list(ja)
    while fila:
        dep = fila.pop()
        if dep.startswith("!"): continue
        n = nome_de(dep)
        if n not in pacotes:
            if any(x in fim for x in quem.get(n, [])): continue
            opcoes = sorted(quem.get(n, []), key=lambda x: (x not in ja, -int(pacotes[x].get("k", "0")), len(x), x))
            if not opcoes: raise SystemExit(f"dependência sem dono: {dep}")
            n = opcoes[0]
        if n in fim: continue
        fim[n] = pacotes[n]; fila += pacotes[n].get("D", "").split()
    # pacotes que o apk instala sozinho quando os dois lados existem (ex.: idiomas, integrações): só os que já entraram
    return fim


def controle(apk):
    """Confere a corrente da Alpine: [assinatura][controle][dados] são três gzip seguidos; C: do índice é o SHA-1 do controle."""
    import zlib
    partes, resto = [], apk
    while resto and len(partes) < 3:
        z = zlib.decompressobj(31); corpo = z.decompress(resto)
        partes.append((resto[: len(resto) - len(z.unused_data)], corpo)); resto = z.unused_data
    if len(partes) != 3 or resto: raise SystemExit("pacote fora do formato")
    info = tarfile.open(fileobj=io.BytesIO(partes[1][1])).extractfile(".PKGINFO").read().decode()
    dados = re.search(r"^datahash = ([0-9a-f]{64})$", info, re.M)
    if not dados or hashlib.sha256(partes[2][0]).hexdigest() != dados.group(1): raise SystemExit("dados do pacote não conferem")
    assinatura = tarfile.open(fileobj=io.BytesIO(partes[0][1] + b"\0" * 1024))
    m = assinatura.getmembers()[0]
    return partes[1][0], m.name, assinatura.extractfile(m).read()


def assinado_pela_alpine(apk, chaves):
    bruto, nome, assinatura = controle(apk)
    m = re.fullmatch(r"\.SIGN\.(RSA|RSA256)\.(.+\.rsa\.pub)", nome)
    if not m or m.group(2) not in chaves: raise SystemExit(f"assinatura desconhecida: {nome}")
    with tempfile.TemporaryDirectory() as tmp:
        t = pathlib.Path(tmp); (t / "c").write_bytes(bruto); (t / "s").write_bytes(assinatura); (t / "k").write_bytes(chaves[m.group(2)])
        r = subprocess.run(["openssl", "dgst", "-sha256" if m.group(1) == "RSA256" else "-sha1", "-verify", str(t / "k"), "-signature", str(t / "s"), str(t / "c")], capture_output=True)
        if r.returncode: raise SystemExit(f"assinatura da Alpine não confere: {nome}")
    return "Q1" + base64.b64encode(hashlib.sha1(bruto).digest()).decode()


def tar_de(itens):
    """tar reproduzível: mesma entrada, mesmos bytes."""
    saida = io.BytesIO()
    with tarfile.open(fileobj=saida, mode="w", format=tarfile.USTAR_FORMAT) as t:
        for nome, dados in itens:
            i = tarfile.TarInfo(nome); i.size = len(dados); i.mode = 0o644; t.addfile(i, io.BytesIO(dados))
    return saida.getvalue()


def assina(indice_gz, nome_chave, particular):
    r = subprocess.run(["openssl", "dgst", "-sha256", "-sign", str(particular)], input=indice_gz, capture_output=True)
    if r.returncode: raise SystemExit(r.stderr.decode())
    corpo = tar_de([(f".SIGN.RSA256.{nome_chave}", r.stdout)])
    fim = corpo.rstrip(b"\0"); fim += b"\0" * (-len(fim) % 512)  # sem o fecho do tar: o apk emenda os dois
    return gzip.compress(fim, 9, mtime=0) + indice_gz


def quilmem(abi):
    ndk = pathlib.Path(os.environ.get("ANDROID_NDK_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk/ndk/29.0.14206865") / "toolchains/llvm/prebuilt"
    clang = next(ndk.glob("*/bin/clang.exe"), None) or next(ndk.glob("*/bin/clang"))
    alvo = {"arm64-v8a": "aarch64-linux-android26", "armeabi-v7a": "armv7a-linux-androideabi26", "x86_64": "x86_64-linux-android26", "x86": "i686-linux-android26"}[abi]
    # -lc: o "libc.so" que ela pede é a própria musl (sem isso, um programa que não usa a libc, como o go, não teria de onde tirar as funções)
    with tempfile.TemporaryDirectory() as tmp:
        s = pathlib.Path(tmp) / "quilmem.so"
        r = subprocess.run([str(clang), f"--target={alvo}", "-Os", "-Wall", "-Wextra", "-fPIC", "-fno-stack-protector", "-fno-builtin", "-shared", "-nostdlib", "-fvisibility=hidden", "-Wl,-z,max-page-size=16384",
                            "-Wl,-z,undefs", "-Wl,--build-id=none", "-Wl,--strip-all", "-Wl,--hash-style=both", "-Wl,-soname,quilmem.so", "-o", str(s), str(pathlib.Path(__file__).with_name("quilmem.c")), "-lc"], capture_output=True, text=True)
        if r.returncode or r.stderr.strip(): raise SystemExit(r.stderr)
        return s.read_bytes()


def monta(abi, lock, atualizar, nome_chave, publica, particular):
    arq = ARQS[abi]
    mini = f"alpine-minirootfs-{VERSAO}-{arq}.tar.gz"
    raiz = busca(f"{SITE}/releases/{arq}/{mini}", CACHE / mini)
    sha = hashlib.sha256(raiz).hexdigest()
    with tarfile.open(fileobj=io.BytesIO(raiz), mode="r:gz") as t:
        chaves = {pathlib.PurePosixPath(m.name).name: t.extractfile(m).read() for m in t if m.isfile() and "/etc/apk/keys/" in "/" + m.name.lstrip("./")}
        # as chaves de cada arquitetura ficam em usr/share/apk/keys/<arch>
        t2 = tarfile.open(fileobj=io.BytesIO(raiz), mode="r:gz")
        chaves.update({pathlib.PurePosixPath(m.name).name: t2.extractfile(m).read() for m in t2 if m.isfile() and "usr/share/apk/keys/" in m.name})
        banco = next(tarfile.open(fileobj=io.BytesIO(raiz), mode="r:gz").extractfile(n).read().decode() for n in t.getnames() if n.endswith("apk/db/installed"))
    da_raiz = re.findall(r"^P:(.+)$", banco, re.M)
    if atualizar:
        publicado = busca(f"{SITE}/releases/{arq}/{mini}.sha256").decode().split()[0]
        if publicado != sha: raise SystemExit(f"{mini} não confere com o SHA-256 publicado")
        todos = indice(arq); fim = resolve(todos, INICIO + EXTRA, da_raiz)
        lista = [{"nome": n, "versao": d["V"], "repo": d["repo"], "licenca": d.get("L", ""), "origem": d.get("o", n), "commit": d.get("c", ""), "site": d.get("U", ""), "bloco": d["bloco"]} for n, d in sorted(fim.items())]
        fixo = {"raiz": sha, "pacotes": lista}
    else:
        fixo = lock[arq]
        if fixo["raiz"] != sha: raise SystemExit(f"{mini} mudou: esperado {fixo['raiz']}")
    def baixa(p):
        arquivo = f"{p['nome']}-{p['versao']}.apk"
        dados = busca(f"{SITE}/{p['repo']}/{arq}/{arquivo}", CACHE / arq / arquivo)
        h = hashlib.sha256(dados).hexdigest()
        if p.setdefault("sha256", h) != h: raise SystemExit(f"{arquivo} ({arq}) não confere com o lock")
        c = re.search(r"^C:(.+)$", p["bloco"], re.M).group(1)
        if assinado_pela_alpine(dados, chaves) != c: raise SystemExit(f"{arquivo} ({arq}) não é o do índice")
        p["bytes"] = len(dados)
        return arquivo, dados
    with concurrent.futures.ThreadPoolExecutor(6) as p: arquivos = list(p.map(baixa, fixo["pacotes"]))
    texto = "\n\n".join(p["bloco"] for p in fixo["pacotes"]) + "\n\n"
    ind = assina(gzip.compress(tar_de([("DESCRIPTION", f"Quil Production {SERIE} {arq}\n".encode()), ("APKINDEX", texto.encode())]), 9, mtime=0), nome_chave, particular)
    mem = quilmem(abi)
    marca = hashlib.sha256((sha + texto).encode() + mem).hexdigest()[:10]
    base = {"versao": f"alpine-{VERSAO}-{marca}", "serie": SERIE, "arch": arq, "raizSha256": sha, "inicio": INICIO, "extra": EXTRA,
            "chave": nome_chave, "site": SITE, "pacotes": [{k: v for k, v in p.items() if k != "bloco"} for p in fixo["pacotes"]]}
    itens = [("base.json", json.dumps(base, ensure_ascii=False, separators=(",", ":")).encode()), ("chave.rsa.pub", publica), ("raiz.tar.gz", raiz), ("lib/quilmem.so", mem),
             (f"repo/{arq}/APKINDEX.tar.gz", ind)] + [(f"repo/{arq}/{n}", d) for n, d in arquivos]
    destino = RAIZ / "app/src/main/linuxBase" / abi / "linux" / f"{arq}.tar"
    destino.parent.mkdir(parents=True, exist_ok=True)
    destino.write_bytes(tar_de(itens))
    return arq, fixo, f"{base['versao']}: {len(arquivos)} pacotes, {destino.stat().st_size / 1e6:.1f} MB"


def principal():
    atualizar = "--atualizar" in sys.argv; abis = [a for a in sys.argv[1:] if not a.startswith("-")] or list(ARQS)
    lock = json.loads(LOCK.read_text(encoding="utf-8")) if LOCK.is_file() else {}
    if not lock and not atualizar: raise SystemExit("sem pacotes.lock.json: rode com --atualizar")
    if not shutil.which("openssl"): raise SystemExit("falta o openssl (vem com o Git para Windows, em usr/bin ou mingw64/bin)")
    with tempfile.TemporaryDirectory(prefix="quil-chave-") as tmp:
        t = pathlib.Path(tmp); particular = t / "k.pem"
        subprocess.run(["openssl", "genrsa", "-out", str(particular), "3072"], check=True, capture_output=True)
        publica = subprocess.run(["openssl", "rsa", "-in", str(particular), "-pubout"], check=True, capture_output=True).stdout.replace(b"\r\n", b"\n")
        nome_chave = "quil-linux.rsa.pub"  # nome fixo: na raiz ele é um link para a chave do APK em uso
        with concurrent.futures.ThreadPoolExecutor(2) as p:
            for arq, fixo, texto in p.map(lambda a: monta(a, lock, atualizar, nome_chave, publica, particular), abis):
                lock[arq] = fixo; print(f"{arq}: {texto}")
    if atualizar: LOCK.write_bytes((json.dumps(lock, ensure_ascii=False, indent=1) + "\n").encode())


if __name__ == "__main__": principal()
