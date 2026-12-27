"""Compacta o código-fonte para entrega, SEM a chave de assinatura, as senhas e as saídas de build.

Uso: python tools/pacote_fonte.py entrega/QuilProduction-vX-codigo-fonte.zip
Falha se algum arquivo proibido entrar ou se o conteúdo tiver as senhas do keystore.properties.
"""
import re
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SKIP_DIRS = {".gradle", ".kotlin", ".idea", ".cxx", "build", "entrega", "keystore", "_backup-quil", "__pycache__", ".git"}
SOURCE_BUILD = "native/libarchive/build/"  # pasta chamada "build" que é código-fonte da biblioteca (módulos do CMake): sem ela o pacote não compila
SKIP_FILES = {"keystore.properties", "local.properties"}
SECRET_SUFFIXES = {".jks", ".keystore", ".p12", ".pem", ".apk", ".aab"}


def secrets():
    props = ROOT / "keystore.properties"
    if not props.is_file():
        return []
    values = re.findall(r"^(?:storePassword|keyPassword)\s*=\s*(.+?)\s*$", props.read_text(encoding="utf-8-sig"), re.M)
    return [v.encode() for v in values if len(v) >= 6]


def wanted(path: Path) -> bool:
    rel = path.relative_to(ROOT)
    if rel.name in SKIP_FILES or (any(part in SKIP_DIRS for part in rel.parts[:-1]) and not rel.as_posix().startswith(SOURCE_BUILD)):
        return False
    return path.suffix.lower() not in SECRET_SUFFIXES


def main():
    out = ROOT / sys.argv[1]
    passwords = secrets()
    files = sorted(p for p in ROOT.rglob("*") if p.is_file() and wanted(p))
    for f in files:
        data = f.read_bytes()
        if any(p in data for p in passwords):
            sys.exit(f"ERRO: uma senha do keystore aparece em {f.relative_to(ROOT)}; nada foi gravado")
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for f in files:
            z.write(f, "QuilProduction/" + f.relative_to(ROOT).as_posix())
    with zipfile.ZipFile(out) as z:
        names = z.namelist()
        assert z.testzip() is None
    if f"QuilProduction/{SOURCE_BUILD}cmake/config.h.in" not in names:
        out.unlink()
        sys.exit("ERRO: faltou parte do fonte da libarchive")
    bad = [n for n in names if re.search(r"keystore\.properties|local\.properties|\.jks$|\.keystore$|(^|/)keystore/", n)]
    if bad:
        out.unlink()
        sys.exit(f"ERRO: arquivos proibidos no pacote: {bad}")
    print(f"{len(names)} arquivos, {out.stat().st_size / 1048576:.1f} MB; senhas conferidas: {len(passwords)}; nenhum arquivo proibido")


if __name__ == "__main__":
    main()
