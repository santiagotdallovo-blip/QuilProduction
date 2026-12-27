#!/usr/bin/env python3
"""Confere controle/LIMITES.json (inventário L01–L53 do MASTER COMANDO V5 OMEGA §06) contra o código, o guia e o catálogo.

  python tools/limites.py            confere e imprime o resumo (exit 1 se houver divergência)
  python tools/limites.py --vista    também grava controle/LIMITES.md (vista gerada; o JSON é a fonte)

O que é conferido, linha a linha:
  - ids L01..L53 únicos, na ordem, com os campos obrigatórios e os valores de enumeração válidos;
  - constantes: o valor que está no código-fonte (Kotlin/JS) é o mesmo que o inventário declara;
  - docs: o texto citado de skill/quil-app-builder/references/limitations.md existe (o guia não diverge do inventário);
  - alternativas: cada `Quil.x` / `Quil.x.y` citado existe em skill/quil-app-builder/scripts/api.json;
  - testes: cada `Classe` ou `Classe#metodo` existe em app/src/test ou app/src/androidTest;
  - build e reavaliado: a versão do app/build.gradle.kts; versão nova sem reavaliação é erro (M-F08);
  - verificacao "teste" exige teste citado ou uma medição registrada no texto ("Medido").
Isto NÃO executa os limites: dizer que uma constante existe não é prová-la no limite. O campo `verificacao`
diz o que cada linha realmente tem (teste, código ou só o guia) e `lacuna` diz o que falta.
"""
import ast
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
JSON_PATH = ROOT / "controle" / "LIMITES.json"
GUIA = ROOT / "skill" / "quil-app-builder" / "references" / "limitations.md"
API = ROOT / "skill" / "quil-app-builder" / "scripts" / "api.json"
TESTES = [ROOT / "app" / "src" / "test", ROOT / "app" / "src" / "androidTest"]

ORIGENS = {"android", "produto", "hardware", "provedor", "licenca", "tecnica"}
VERIFICACOES = {"teste", "codigo", "documental"}
ESTADOS = {"confirmado", "divergente-corrigido", "historico"}
OBRIGATORIOS = ["id", "mestre", "tema", "afirmacao", "origem", "verificacao", "estado", "real", "testes",
                "alternativas", "constantes", "docs", "ajustavel", "lacuna", "impacto", "reavaliado"]
IMPACTOS = {"alto", "medio", "baixo"}
GRADLE = ROOT / "app" / "build.gradle.kts"


def avaliar(expr: str):
    """Aritmética inteira simples do Kotlin (3 * 60_000L, 512L shl 20): nada além de números e + - * / << ( )."""
    e = expr.strip().rstrip(";")
    e = re.sub(r"(?<=\d)_(?=\d)", "", e)
    e = re.sub(r"(?<=\d)[Ll]\b", "", e)
    e = re.sub(r"\bshl\b", "<<", e)
    arvore = ast.parse(e, mode="eval")

    def ev(n):
        if isinstance(n, ast.Expression):
            return ev(n.body)
        if isinstance(n, ast.Constant) and isinstance(n.value, int):
            return n.value
        if isinstance(n, ast.BinOp):
            a, b = ev(n.left), ev(n.right)
            if isinstance(n.op, ast.Add):
                return a + b
            if isinstance(n.op, ast.Sub):
                return a - b
            if isinstance(n.op, ast.Mult):
                return a * b
            if isinstance(n.op, ast.FloorDiv) or isinstance(n.op, ast.Div):
                return a // b
            if isinstance(n.op, ast.LShift):
                return a << b
        raise ValueError("expressão não suportada: " + expr)

    return ev(arvore)


def achar_constante(texto: str, nome: str):
    """Primeiro `nome[: Tipo] = expressão` cujo lado direito é aritmética inteira."""
    padrao = re.compile(r"\b" + re.escape(nome) + r"\b\s*(?::\s*[A-Za-z]+)?\s*=\s*([^\n,);]+)")
    for m in padrao.finditer(texto):
        try:
            return avaliar(m.group(1))
        except (ValueError, SyntaxError):
            continue
    return None


def achar_metodo(nome_classe: str, metodo):
    for base in TESTES:
        for arq in base.rglob(nome_classe + ".kt"):
            if metodo is None:
                return True
            txt = arq.read_text(encoding="utf-8")
            if re.search(r"fun\s+`?" + re.escape(metodo) + r"`?\s*\(", txt):
                return True
            return False
    return False


def conferir():
    erros, avisos = [], []
    doc = json.loads(JSON_PATH.read_text(encoding="utf-8"))
    linhas = doc["limites"]
    esperados = ["L%02d" % i for i in range(1, 54)]
    if [r["id"] for r in linhas] != esperados:
        erros.append("os ids precisam ser L01..L53, únicos e em ordem (há %d linhas)" % len(linhas))
    guia = GUIA.read_text(encoding="utf-8")
    g = GRADLE.read_text(encoding="utf-8")
    build = "%s (%s)" % (re.search(r'versionName\s*=\s*"([^"]+)"', g).group(1), re.search(r"versionCode\s*=\s*(\d+)", g).group(1))
    if doc.get("build") != build:
        erros.append("o inventário é da versão %s e o app está na %s: releia os limites contra o código e atualize build e reavaliado" % (doc.get("build"), build))
    api = json.loads(API.read_text(encoding="utf-8"))
    nomes_api = set(api["namespaces"]) | set(api["methods"]) | set(api["functions"])
    cache = {}

    def fonte(rel):
        if rel not in cache:
            p = ROOT / rel
            cache[rel] = p.read_text(encoding="utf-8") if p.is_file() else None
        return cache[rel]

    for r in linhas:
        i = r.get("id", "?")
        for campo in OBRIGATORIOS:
            if campo not in r:
                erros.append("%s: falta o campo %s" % (i, campo))
        if r.get("origem") not in ORIGENS:
            erros.append("%s: origem inválida (%s)" % (i, r.get("origem")))
        if r.get("verificacao") not in VERIFICACOES:
            erros.append("%s: verificacao inválida (%s)" % (i, r.get("verificacao")))
        if r.get("impacto") not in IMPACTOS:
            erros.append("%s: impacto inválido (%s)" % (i, r.get("impacto")))
        if r.get("reavaliado") != build:
            erros.append("%s: reavaliado na %s; falta reler na %s" % (i, r.get("reavaliado"), build))
        if r.get("estado") not in ESTADOS:
            erros.append("%s: estado inválido (%s)" % (i, r.get("estado")))
        if r.get("verificacao") == "teste" and not r.get("testes") and "Medido" not in r.get("real", ""):
            erros.append("%s: verificacao 'teste' sem teste citado e sem medição registrada" % i)
        for t in r.get("testes", []):
            classe, _, metodo = t.partition("#")
            if not achar_metodo(classe, metodo or None):
                erros.append("%s: teste não encontrado: %s" % (i, t))
        for a in r.get("alternativas", []):
            nome = a[len("Quil."):] if a.startswith("Quil.") else a
            if nome not in nomes_api and not any(f.startswith(nome + ".") for f in nomes_api):
                erros.append("%s: a alternativa %s não existe no catálogo (api.json)" % (i, a))
        for d in r.get("docs", []):
            if d not in guia:
                erros.append("%s: o guia limitations.md não contém: %r" % (i, d))
        for c in r.get("constantes", []):
            texto = fonte(c["arquivo"])
            if texto is None:
                erros.append("%s: arquivo não encontrado: %s" % (i, c["arquivo"]))
            elif "nome" in c:
                v = achar_constante(texto, c["nome"])
                if v is None:
                    erros.append("%s: constante %s não encontrada em %s" % (i, c["nome"], c["arquivo"]))
                elif v != c["valor"]:
                    erros.append("%s: %s vale %s no código e o inventário diz %s (%s)" % (i, c["nome"], v, c["valor"], c["arquivo"]))
            else:
                m = re.search(c["regex"], texto, re.S)
                if not m:
                    erros.append("%s: padrão não encontrado em %s: %s" % (i, c["arquivo"], c["regex"]))
                else:
                    try:
                        vs = [avaliar(g) for g in m.groups()]
                    except (ValueError, SyntaxError):
                        vs = None
                    if vs != c["valores"]:
                        erros.append("%s: %s vale %s no código e o inventário diz %s" % (i, c["arquivo"], vs, c["valores"]))
        if r.get("verificacao") == "codigo" and r.get("constantes") and not r.get("testes"):
            avisos.append("%s: constante localizada, sem teste no limite" % i)
    return doc, erros, avisos


def vista(doc):
    out = ["# Inventário de restrições (L01–L53) — GERADO por tools/limites.py a partir de LIMITES.json", "",
           "Build %s, atualizado em %s. **Não edite este arquivo**: edite `controle/LIMITES.json` e rode `python tools/limites.py --vista`." %
           (doc["build"], doc["atualizado"]), "",
           "Origem: " + doc["legenda"]["origem"] + ". Verificação: " + doc["legenda"]["verificacao"] + ".", "",
           "| ID | Mestre | Tema | Origem | Verificação | Estado | O que existe | Testes | Lacuna |", "|---|---|---|---|---|---|---|---|---|"]

    def cel(s):
        return str(s).replace("|", "\\|").replace("\n", " ")

    for r in doc["limites"]:
        out.append("| %s | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            r["id"], r["mestre"], cel(r["tema"]), r["origem"], r["verificacao"], r["estado"], cel(r["real"]),
            cel(", ".join(r["testes"]) or "—"), cel(r["lacuna"] or "—")))
    por_ver = {}
    for r in doc["limites"]:
        por_ver[r["verificacao"]] = por_ver.get(r["verificacao"], 0) + 1
    out += ["", "Resumo: " + ", ".join("%s %d" % (k, v) for k, v in sorted(por_ver.items())) + "."]
    (ROOT / "controle" / "LIMITES.md").write_text("\n".join(out) + "\n", encoding="utf-8", newline="\n")


def main():
    doc, erros, avisos = conferir()
    for e in erros:
        print("ERRO:", e)
    por_ver = {}
    for r in doc["limites"]:
        por_ver[r["verificacao"]] = por_ver.get(r["verificacao"], 0) + 1
    print("linhas: %d; verificação: %s; avisos (constante sem teste no limite): %d; erros: %d" % (
        len(doc["limites"]), ", ".join("%s %d" % (k, v) for k, v in sorted(por_ver.items())), len(avisos), len(erros)))
    if "--vista" in sys.argv and not erros:
        vista(doc)
        print("controle/LIMITES.md gravado")
    return 1 if erros else 0


if __name__ == "__main__":
    sys.exit(main())
