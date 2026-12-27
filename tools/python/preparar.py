"""Prepara o CPython nativo do Quil a partir dos pacotes oficiais de python.org para Android.

Uso: python tools/python/preparar.py <python-3.14.10-aarch64-linux-android.tar.gz> <python-3.14.10-x86_64-linux-android.tar.gz>

Gera (e substitui):
  app/src/main/jniLibsPython/<abi>/   bibliotecas que o Android instala na pasta executável do app:
      libpython3.14.so, libssl_python.so, libcrypto_python.so, libsqlite3_python.so
      libpyx_<módulo>.so               módulos nativos da biblioteca padrão (renomeados: o Android só instala lib*.so)
      libquilpystd.so                  a biblioteca padrão num ZIP SEM compressão (o zipimport não precisa de zlib;
                                       o APK comprime o arquivo inteiro), mais native/python/quil/*.py
  native/python/<abi>/include/        cabeçalhos para compilar o lançador (app/src/main/cpp/quil_python.c)

Nada aqui é baixado: os pacotes precisam ser os publicados (o SHA-256 é conferido).
"""
import hashlib
import io
import shutil
import sys
import tarfile
import zipfile
from pathlib import Path

RAIZ = Path(__file__).resolve().parents[2]
VERSAO = "3.14.10"
PACOTES = {
    "arm64-v8a": ("aarch64-linux-android", "423c80b957330cf0ebb92b9b20f2294c292144a441bdb0ceb8c69d14928e569b"),
    "x86_64": ("x86_64-linux-android", "6ebda1fc3f28efc5861cad397254e8ce5d81ba4f83a3cb6a0c124c3826a0e14c"),
}
BIBLIOTECAS = ["libpython3.14.so", "libssl_python.so", "libcrypto_python.so", "libsqlite3_python.so"]
# testes, interface gráfica e instaladores não servem num processo sem tela e sem disco gravável
FORA_DA_STDLIB = {"test", "idlelib", "tkinter", "turtledemo", "ensurepip", "lib-dynload", "site-packages", "venv", "__pycache__"}
MODULOS_FORA = ("_test", "xx", "_ctypes_test", "_xxtestfuzz", "_remote_debugging")
DATA_FIXA = (2026, 1, 1, 0, 0, 0)


def conferir(caminho: Path, esperado: str):
    h = hashlib.sha256(caminho.read_bytes()).hexdigest()
    if h != esperado:
        sys.exit(f"SHA-256 diferente em {caminho.name}: {h}")


def preparar(abi: str, pacote: Path):
    triplet, sha = PACOTES[abi]
    if triplet not in pacote.name:
        sys.exit(f"{pacote.name} não é o pacote {triplet}")
    conferir(pacote, sha)
    saida = RAIZ / "app/src/main/jniLibsPython" / abi
    cabecalhos = RAIZ / "native/python" / abi / "include"
    shutil.rmtree(saida, ignore_errors=True)
    shutil.rmtree(cabecalhos, ignore_errors=True)
    saida.mkdir(parents=True)
    stdlib = {}
    modulos = 0
    with tarfile.open(pacote, "r:gz") as tar:
        for m in tar.getmembers():
            if not m.isfile():
                continue
            nome = m.name.removeprefix("./")
            partes = nome.split("/")
            dados = lambda: tar.extractfile(m).read()
            if nome.startswith("prefix/lib/") and len(partes) == 3 and partes[2] in BIBLIOTECAS:
                (saida / partes[2]).write_bytes(dados())
            elif nome.startswith("prefix/include/python3.14/"):
                alvo = cabecalhos / "/".join(partes[2:])
                alvo.parent.mkdir(parents=True, exist_ok=True)
                alvo.write_bytes(dados())
            elif nome.startswith("prefix/lib/python3.14/lib-dynload/") and nome.endswith(".so"):
                modulo = partes[-1].split(".")[0]
                if not modulo.startswith(MODULOS_FORA):
                    (saida / f"libpyx_{modulo}.so").write_bytes(dados())
                    modulos += 1
            elif nome.startswith("prefix/lib/python3.14/"):
                relativo = partes[3:]
                if relativo and not (set(relativo[:-1]) & FORA_DA_STDLIB) and relativo[0] not in FORA_DA_STDLIB \
                        and not relativo[0].startswith("config-") and not nome.endswith((".pyc", ".exe")):
                    stdlib["/".join(relativo)] = dados()
    for arquivo in sorted((RAIZ / "native/python/quil").glob("*.py")):
        stdlib[arquivo.name] = arquivo.read_bytes()
    faltando = [b for b in BIBLIOTECAS if not (saida / b).is_file()]
    if faltando or "os.py" not in stdlib or "encodings/__init__.py" not in stdlib:
        sys.exit(f"pacote incompleto: {faltando}")
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_STORED) as z:
        for nome in sorted(stdlib):
            info = zipfile.ZipInfo(nome, DATA_FIXA)
            info.compress_type = zipfile.ZIP_STORED
            z.writestr(info, stdlib[nome])
    (saida / "libquilpystd.so").write_bytes(buf.getvalue())
    total = sum(f.stat().st_size for f in saida.iterdir())
    print(f"{abi}: {len(BIBLIOTECAS)} bibliotecas, {modulos} módulos nativos, {len(stdlib)} arquivos da stdlib "
          f"({len(buf.getvalue()) / 1e6:.1f} MB), total {total / 1e6:.1f} MB")


def main():
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    pacotes = [Path(p) for p in sys.argv[1:]]
    for abi in PACOTES:
        preparar(abi, next(p for p in pacotes if PACOTES[abi][0] in p.name))


if __name__ == "__main__":
    main()
