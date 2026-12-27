"""Põe os dados do eSpeak NG em app/src/main/assets/voz, em minúsculas, com o indice.txt que substitui a varredura de pastas.
Uso: python tools/quilkit/vozes.py <pasta espeak-ng-data gerada pelo espeak-ng-cli>. Ver FONTES.txt para gerar a pasta."""
import pathlib, re, shutil, sys
raiz = pathlib.Path(__file__).resolve().parents[2]; de = pathlib.Path(sys.argv[1]); para = raiz / "app/src/main/assets/voz"; dados = para / "espeak-ng-data"
if dados.is_dir(): shutil.rmtree(dados)
dados.mkdir(parents=True)
for f in de.iterdir():
    if f.is_file() and f.name != "phondata-manifest": shutil.copyfile(f, dados / f.name.lower())
linhas, vistos = [], set()
for f in sorted((de / "lang").rglob("*")):
    if not f.is_file(): continue
    rel = f.relative_to(de / "lang").as_posix(); baixo = rel.lower(); assert baixo not in vistos, baixo; vistos.add(baixo)
    t = f.read_text("utf-8"); alvo = dados / "lang" / baixo; alvo.parent.mkdir(parents=True, exist_ok=True); alvo.write_text(t, "utf-8", newline="\n")
    nome = re.search(r"^name\s+(.+?)\s*$", t, re.M); idiomas = [(int(p or 5), l.lower()) for l, p in re.findall(r"^language\s+(\S+)(?:[ \t]+(\d+))?", t, re.M)]
    if "mbrola" in t or not idiomas or not nome: continue
    dic = re.search(r"^dictionary\s+(\S+)", t, re.M); d = (dic.group(1) if dic else idiomas[0][1].split("-")[0]).lower()
    if not (de / f"{d}_dict").is_file(): print("sem dicionario:", rel, d); continue
    # o idioma do próprio arquivo vem primeiro; os outros, pela prioridade
    linhas.append((min(p for p, _ in idiomas), baixo, nome.group(1).replace("_", " "), [l for _, l in [idiomas[0]] + sorted(idiomas[1:])]))
v = de / "voices/!v"; (dados / "voices/v").mkdir(parents=True); timbres = []
for f in sorted(v.iterdir()):
    n = f.name.lower(); assert n not in vistos; (dados / "voices/v" / n).write_text(f.read_text("utf-8"), "utf-8", newline="\n"); timbres.append(n)
with open(para / "indice.txt", "w", encoding="utf-8", newline="\n") as o:
    for p, a, n, l in sorted(linhas, key=lambda x: x[2]): o.write(f"v\t{a}\t{n}\t{' '.join(l)}\n")
    for t in timbres: o.write(f"t\t{t}\n")
print(len(linhas), "vozes,", len(timbres), "timbres,", sum(f.stat().st_size for f in para.rglob("*") if f.is_file()), "bytes")
