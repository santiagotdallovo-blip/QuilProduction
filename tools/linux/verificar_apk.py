"""Verifica um pacote .apk (Alpine, formato v2) com as chaves oficiais e extrai um arquivo dele.

Uso: python3 -I verificar_apk.py <pacote.apk> <pasta-de-chaves> <caminho-dentro-do-pacote> <saida>
Confere a assinatura RSA do bloco de controle e o datahash (sha256) do bloco de dados.
"""
import hashlib
import io
import subprocess
import sys
import tarfile
import tempfile
import zlib
from pathlib import Path


def gzip_members(data: bytes):
    while data:
        d = zlib.decompressobj(31)
        plain = d.decompress(data) + d.flush()
        used = len(data) - len(d.unused_data)
        yield data[:used], plain
        data = d.unused_data


def tar_files(plain: bytes):
    with tarfile.open(fileobj=io.BytesIO(plain), mode="r:", ignore_zeros=True) as t:
        return {m.name: t.extractfile(m).read() for m in t if m.isfile()}


def main():
    package, keys, wanted, out = sys.argv[1], Path(sys.argv[2]), sys.argv[3], sys.argv[4]
    (sig_raw, sig_plain), (ctl_raw, ctl_plain), (data_raw, data_plain) = list(gzip_members(Path(package).read_bytes()))[:3]
    sig_files = tar_files(sig_plain)
    name, signature = next((n, v) for n, v in sig_files.items() if n.startswith(".SIGN."))
    algo = "-sha256" if name.startswith(".SIGN.RSA256.") else "-sha1"
    key = keys / name.split(".", 3)[3]
    if not key.is_file():
        sys.exit(f"ERRO: chave desconhecida {key.name}")
    with tempfile.NamedTemporaryFile() as s:
        s.write(signature)
        s.flush()
        r = subprocess.run(["openssl", "dgst", algo, "-verify", str(key), "-signature", s.name], input=ctl_raw, capture_output=True)
    if r.returncode != 0:
        sys.exit("ERRO: assinatura invalida")
    info = tar_files(ctl_plain)[".PKGINFO"].decode()
    datahash = next(l.split("=", 1)[1].strip() for l in info.splitlines() if l.startswith("datahash"))
    if hashlib.sha256(data_raw).hexdigest() != datahash:
        sys.exit("ERRO: datahash nao confere")
    Path(out).write_bytes(tar_files(data_plain)[wanted])
    print(f"ok: assinatura {key.name} e datahash conferidos; extraido {wanted}")


if __name__ == "__main__":
    main()
