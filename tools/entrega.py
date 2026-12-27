"""Monta uma pasta NOVA de entrega a partir do APK de release já assinado. Nada é digitado: hashes, versão e certificado saem dos arquivos.

  python -X utf8 tools/entrega.py <apk> <pasta-nova-dentro-de-entrega> <texto-com-o-que-foi-provado.txt> [arquivos de teste...]

Recusa: pasta que já existe, certificado diferente do registrado em entrega/INFO-PUBLICACAO.txt, asset do APK diferente do fonte e fonte do app
mais novo que o APK. Não imprime nem lê senha (o pacote do fonte é conferido por tools/pacote_fonte.py).
"""
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import time
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SDK = Path(os.environ.get("ANDROID_HOME") or Path.home() / "AppData/Local/Android/Sdk")
GENERATED = {"assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"}


def sha(p: Path) -> str:
    h = hashlib.sha256()
    with p.open("rb") as f:
        while b := f.read(1 << 20):
            h.update(b)
    return h.hexdigest()


def tool(name: str) -> str:
    return str(sorted((SDK / "build-tools").glob(f"*/{name}"), key=lambda p: [int(x) for x in re.findall(r"\d+", p.parent.name)])[-1])


def run(*a) -> str:
    env = dict(os.environ)
    env.setdefault("JAVA_HOME", str(Path.home() / ".jdks/jbr-21.0.11"))
    r = subprocess.run(a, capture_output=True, text=True, encoding="utf-8", errors="replace", env=env)
    if r.returncode:
        sys.exit(f"ERRO em {Path(a[0]).name}: {r.stdout[-600:]}{r.stderr[-600:]}")
    return r.stdout


def main():
    apk, out, notes = Path(sys.argv[1]).resolve(), ROOT / "entrega" / sys.argv[2], Path(sys.argv[3])
    if out.exists():
        sys.exit(f"ERRO: {out} já existe; entrega antiga nunca é sobrescrita")
    badging = run(tool("aapt2.exe"), "dump", "badging", str(apk))
    pkg, code, name = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging).groups()
    minsdk, target = (re.search(rf"{k}:'(\d+)'", badging).group(1) for k in ("minSdkVersion", "targetSdkVersion"))
    abis = re.search(r"native-code: (.+)", badging).group(1).replace("'", "")
    if "application-debuggable" in badging or pkg != "com.santiovox.quilproduction":
        sys.exit(f"ERRO: não é o APK de release ({pkg})")
    signed = run(tool("apksigner.bat"), "verify", "--verbose", "--print-certs", str(apk))
    cert = re.search(r"certificate SHA-256 digest: ([0-9a-f]{64})", signed).group(1)
    info = re.sub(r"[^0-9a-f]", "", (ROOT / "entrega/INFO-PUBLICACAO.txt").read_text(encoding="utf-8-sig").lower())
    if cert not in info:
        sys.exit("ERRO: certificado diferente do registrado em entrega/INFO-PUBLICACAO.txt: não atualizaria por cima")

    # o APK é deste fonte? assets iguais byte a byte (os das bibliotecas aparecem à parte) e nada do app mexido depois dele
    base = ROOT / "app/src/main/assets"
    with zipfile.ZipFile(apk) as z:
        packed = {i.filename: i.CRC for i in z.infolist() if i.filename.startswith("assets/") and not i.is_dir()}
        source = {"assets/" + f.relative_to(base).as_posix(): zipfile.crc32(f.read_bytes()) for f in base.rglob("*") if f.is_file()}
        diff = sorted(k for k in source if packed.get(k) != source[k])
        extra = sorted(set(packed) - set(source))
        skill, full = z.read("assets/skill/quil-app-builder.zip"), z.read("assets/skill/completa.md")
        libs = sorted({n.split("/")[1] for n in z.namelist() if n.startswith("lib/")})
    if diff:
        sys.exit(f"ERRO: {len(diff)} assets do APK diferem do fonte: {diff[:8]}")
    tracked = [f for d in ("app/src/main", "native") for f in (ROOT / d).rglob("*") if f.is_file() and "__pycache__" not in f.parts and not f.relative_to(ROOT).as_posix().startswith("native/quilkit/build/")]
    tracked += [ROOT / f for f in ("app/build.gradle.kts", "build.gradle.kts", "settings.gradle.kts", "gradle.properties")]
    late = [f.relative_to(ROOT).as_posix() for f in tracked if f.stat().st_mtime > apk.stat().st_mtime]
    if late:
        sys.exit(f"ERRO: {len(late)} arquivos do app são mais novos que o APK: {late[:8]}")
    lines = sorted(f"{f.relative_to(ROOT).as_posix()}\t{sha(f)}" for f in tracked)
    finger = hashlib.sha256("\n".join(lines).encode()).hexdigest()

    label = f"v{name}-{code}"
    (out / "teste").mkdir(parents=True)
    made = [out / f"QuilProduction-{label}-NAO-LIBERADO.apk", out / f"QuilProduction-v{name}-codigo-fonte.zip", out / f"quil-app-builder-v{name}.skill", out / f"quil-skill-v{name}.txt"]
    shutil.copy2(apk, made[0])
    made[2].write_bytes(skill)
    made[3].write_bytes(full)
    print(run(sys.executable, "-X", "utf8", str(ROOT / "tools/pacote_fonte.py"), str(made[1].relative_to(ROOT))).strip())
    (out / "teste/apk-assinatura.txt").write_text(re.sub(r"(?m)^WARNING: META-INF.*\n", "", signed), encoding="utf-8")
    for t in map(Path, sys.argv[4:]):
        shutil.copy2(t, out / "teste" / t.name)
    if sha(made[0]) != sha(apk):
        sys.exit("ERRO: a cópia do APK não confere")

    rows = json.loads((ROOT / "controle/IMPLEMENTATION-MATRIX.json").read_text(encoding="utf-8"))
    text = [
        f"Quil Production — RELAÇÃO DA ENTREGA {name} (versionCode {code}) — NÃO LIBERADO",
        f"Gerado em {time.strftime('%Y-%m-%d %H:%M')} por tools/entrega.py a partir dos próprios arquivos (hashes calculados, não digitados).",
        "Nada foi enviado a nenhuma loja nem serviço externo.", "",
        "1. IDENTIDADE",
        f"  applicationId: {pkg} | versionCode: {code} | versionName: {name} | minSdk: {minsdk} | targetSdk: {target}",
        f"  Arquiteturas: {abis}",
        f"  Certificado (SHA-256): {cert}",
        "  IGUAL ao registrado em entrega\\INFO-PUBLICACAO.txt: SIM (atualiza por cima das versões anteriores)", "",
        "2. ARQUIVOS",
        *[f"  {f.name:<55} {f.stat().st_size:>12} bytes  SHA-256 {sha(f)}" for f in made],
        "  O .skill e o .txt foram extraídos do próprio APK (assets/skill).", "",
        "3. APK x FONTE",
        f"  Assets do fonte: {len(source)}, todos iguais no APK (CRC32). Só no APK (vindos das bibliotecas ou do build): {len(extra)}",
        *[f"    {e}" for e in extra[:40]],
        f"  Bibliotecas nativas em: {', '.join(libs)}",
        f"  Impressão digital do fonte (SHA-256 de 'caminho<TAB>hash' ordenado; {len(lines)} arquivos): {finger}",
        "  Arquivos do app mais novos que o APK: nenhum", "",
        "4. O QUE FOI PROVADO E O QUE FALTA",
        *["  " + l if l else "" for l in notes.read_text(encoding="utf-8").rstrip().split("\n")],
    ]
    (out / "RELACAO.txt").write_text("\n".join(text) + "\n", encoding="utf-8")
    print(f"{len(rows) if isinstance(rows, list) else len(rows.get('items', rows))} linhas na matriz")
    print("\n".join(text[:22]))


if __name__ == "__main__":
    main()
