"""Inventário de dependências do APK de release, com a licença declarada no POM de cada artefato.

Uso:
  gradlew :app:dependencies --configuration releaseRuntimeClasspath --console=plain > deps.txt
  python tools/deps.py deps.txt docs/DEPENDENCIAS.md [--baixar]
--baixar busca no repositório público os POMs que o cache não tem e registra endereço, licença e SHA-256 em tools/pom_verificados.json.
"""
import collections
import datetime
import glob
import hashlib
import json
import os
import re
import sys
import urllib.request

# ElementTree basta aqui: só lê POMs do cache local do Gradle (os mesmos que o build já executa). O ElementTree do
# Python não busca entidades externas, e o expat atual limita expansão exponencial.
import xml.etree.ElementTree as ET

# Artefatos cujo POM não declara licença: conferida no repositório do projeto.
OVERRIDES = {("net.zetetic", "sqlcipher-android"): "BSD-3-Clause (zetetic.net/sqlcipher/license)", ("cz.adaptech.tesseract4android", "tesseract4android"): "Apache License 2.0 (LICENSE do repositório adaptech-cz/Tesseract4Android)"}

# POMs que o cache do Gradle não tem (artefatos androidx: o Gradle usa os metadados .module) e que foram baixados do repositório público de cada
# artefato e lidos à mão uma vez. A chave inclui a versão: outra versão não herda a conferência. Origem e SHA-256 de cada POM ficam no arquivo.
POM_VERIFICADOS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "pom_verificados.json")

LINE = re.compile(r"(?:\+|\x5c)--- ([\w.\-]+):([\w.\-]+)(?::([\w.\-]+))?(?: -> ([\w.\-]+))?(?: \((?:\*|c|n)\))?\s*$")


def repo(g):
    if g.startswith("org.mozilla."):
        return "https://maven.mozilla.org/maven2"
    return "https://dl.google.com/dl/android/maven2" if g.startswith(("androidx.", "com.google.android", "com.google.ar")) else "https://repo1.maven.org/maven2"


def fetch(g, a, v, depth=0):
    """Baixa o POM e devolve {licenca, pom, sha256[, pai]}; sem licença declarada, sobe para o pai. O arquivo é só lido como XML."""
    url = f"{repo(g)}/{g.replace('.', '/')}/{a}/{v}/{a}-{v}.pom"
    with urllib.request.urlopen(url, timeout=40) as r:
        data = r.read(2_000_000)
    tree = ET.fromstring(data)
    ns = tree.tag[: tree.tag.index("}") + 1] if tree.tag.startswith("{") else ""
    out = {"licenca": "; ".join(sorted({(x.findtext(ns + "name") or "").strip() for x in tree.iter(ns + "license")})), "pom": url, "sha256": hashlib.sha256(data).hexdigest()}
    parent = tree.find(ns + "parent")
    if not out["licenca"] and parent is not None and depth < 4:
        key = [(parent.findtext(ns + t) or "").strip() for t in ("groupId", "artifactId", "version")]
        up = fetch(*key, depth=depth + 1)
        out["licenca"] = up["licenca"]
        out["pai"] = {"artefato": ":".join(key), "pom": up["pom"], "sha256": up["sha256"]}
    return out


def licenses(root, g, a, v, seen=None):
    """Nomes de licença do POM; se o POM não declarar, sobe para o POM pai."""
    poms = glob.glob(os.path.join(root, g, a, v, "*", "*.pom"))
    if not poms:
        return None
    tree = ET.parse(poms[0]).getroot()
    ns = tree.tag[: tree.tag.index("}") + 1] if tree.tag.startswith("{") else ""
    found = [(x.findtext(ns + "name") or "").strip() for x in tree.iter(ns + "license")]
    if found:
        return found
    parent = tree.find(ns + "parent")
    seen = seen or set()
    if parent is not None:
        key = tuple((parent.findtext(ns + t) or "").strip() for t in ("groupId", "artifactId", "version"))
        if key not in seen:
            seen.add(key)
            return licenses(root, *key, seen=seen)
    return []


def main(tree_file, out_file, baixar=False):
    text = open(tree_file, encoding="utf-8-sig").read()
    coords = {}
    for line in text.splitlines():
        m = LINE.search(line)
        if not m:
            continue
        g, a, v, to = m.groups()
        version = to or v
        if version:
            coords[(g, a)] = version
    if not coords:
        sys.exit("nenhuma dependência encontrada no arquivo")
    root = os.path.expanduser("~/.gradle/caches/modules-2/files-2.1")
    verificados = {}
    if os.path.exists(POM_VERIFICADOS):
        verificados = json.load(open(POM_VERIFICADOS, encoding="utf-8")).get("artefatos", {})
    if baixar:
        novos = {}
        for (g, a), v in sorted(coords.items()):
            if (g, a) not in OVERRIDES and f"{g}:{a}:{v}" not in verificados and licenses(root, g, a, v) is None:
                novos[f"{g}:{a}:{v}"] = fetch(g, a, v)
        if novos:
            doc = json.load(open(POM_VERIFICADOS, encoding="utf-8"))
            doc["artefatos"] = verificados = dict(sorted({**verificados, **novos}.items()))
            doc["verificado_em"] = datetime.date.today().isoformat()
            with open(POM_VERIFICADOS, "w", encoding="utf-8", newline="\n") as f:
                json.dump(doc, f, ensure_ascii=False, indent=1)
            print(len(novos), "POMs baixados e registrados")
    rows = []
    fora_do_cache = []
    for (g, a), v in sorted(coords.items()):
        found = licenses(root, g, a, v)
        if (g, a) in OVERRIDES:
            label = OVERRIDES[(g, a)]
        elif found is None and f"{g}:{a}:{v}" in verificados:
            ent = verificados[f"{g}:{a}:{v}"]
            label = ent["licenca"]
            fora_do_cache.append((g, a, v, ent))
        elif found is None:
            label = "(POM não está no cache: conferir)"
        else:
            label = "; ".join(sorted(set(found))) or "(não declarada no POM: conferir)"
        rows.append((g, a, v, label))
    count = collections.Counter(r[3] for r in rows)
    out = [
        "# Dependências do APK de release",
        "",
        "Gerado por `tools/deps.py` a partir de `:app:dependencies --configuration releaseRuntimeClasspath`.",
        "A licença é a declarada no POM de cada artefato (ou no POM pai) presente no cache do Gradle; para os artefatos que o cache não tem, é a do POM",
        "baixado do repositório público e registrado em `tools/pom_verificados.json` (seção ao fim da tabela).",
        "Artefatos só de plataforma/BOM aparecem porque participam da resolução de versões.",
        "",
        f"**Total:** {len(rows)} artefatos.",
        "",
        "| Licença declarada | Artefatos |",
        "|---|---|",
    ]
    out += [f"| {k} | {n} |" for k, n in count.most_common()]
    out += ["", "| Artefato | Versão | Licença |", "|---|---|---|"]
    out += [f"| `{g}:{a}` | {v} | {lic} |" for g, a, v, lic in rows]
    if fora_do_cache:
        out += [
            "",
            "### POMs conferidos fora do cache do Gradle",
            "",
            "O Gradle resolve estes artefatos pelos metadados `.module` e não guarda o POM. Cada POM foi baixado do repositório público do",
            "artefato (Google Maven para `androidx.*`, Maven Central para o resto), lido e registrado em `tools/pom_verificados.json` com o",
            "endereço e o SHA-256. A licença é a que o POM declara (no `listenablefuture`, a do POM pai).",
            "",
            "| Artefato | Versão | POM | SHA-256 do POM |",
            "|---|---|---|---|",
        ]
        for g, a, v, ent in fora_do_cache:
            origem = ent["pom"] + (f" (licença do POM pai {ent['pai']['artefato']})" if "pai" in ent else "")
            out.append(f"| `{g}:{a}` | {v} | {origem} | `{ent['sha256']}` |")
    out += [
        "",
        "## Componentes embutidos fora do Gradle",
        "",
        "Lista completa, com licença, origem e texto: `app/src/main/assets/licencas/inventario.json` (gerada por",
        "`tools/licencas.py`) e a tela **Sobre** do app. O SBOM CycloneDX da entrega sai de `tools/sbom.py`; as fontes correspondentes dos",
        "componentes GPL, LGPL e MPL, de `tools/fontes.py`. **A telemetria que o ONNX Runtime traz ligada foi desativada** (o provedor",
        "automático é removido do manifesto).",
        "",
        "## Só em testes (não vão no APK)",
        "",
        "`junit:junit:4.13.2`, `com.squareup.okhttp3:mockwebserver:4.12.0`, `org.json:json:20250107`, "
        "`androidx.test:runner:1.7.0`, `androidx.test:rules:1.7.0`, `androidx.test.ext:junit:1.3.0`.",
        "",
    ]
    open(out_file, "w", encoding="utf-8", newline="\n").write("\n".join(out))
    print(len(rows), "artefatos;", dict(count))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], "--baixar" in sys.argv)
