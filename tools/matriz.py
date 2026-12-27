#!/usr/bin/env python3
"""Confere a matriz canônica controle/IMPLEMENTATION-MATRIX.json e gera as vistas (MASTER COMANDO V5 OMEGA §01 item 3).

  python tools/matriz.py            confere e imprime o resumo (exit 1 se houver divergência)
  python tools/matriz.py --vista    também grava controle/MATRIZ-VISTA.md e o bloco gerado de controle/MASTER-REQUIREMENTS.md

A matriz é UMA só: este arquivo JSON. As tabelas dos .md são vistas geradas; não as edite à mão.
Regras conferidas:
  - ids únicos; estados só os da lista `states`; as 57 linhas do comando (M-01..M-24, M-H01..M-H25, M-F01..M-F08);
  - as 26 linhas do complemento de 22/12/2026 (AD-01..AD-26, kind "adendo"), com os mesmos campos e exigências das do comando;
  - linha do comando com todos os campos (ID, origem, build observado, cenário, esperado e medido, componente, responsável,
    dependências, API, risco, custo, estado, teste, evidência, bloqueio, correção, próximo passo e as quatro lacunas);
  - TESTADO EM EMULADOR / EM HARDWARE REAL / VALIDADO exigem teste e evidência; BLOQUEADO exige motivo, condição de
    desbloqueio e teste faltante; PARCIAL / PENDENTE / EM DESENVOLVIMENTO exigem próximo passo;
  - cada teste citado, arquivo de componente, link `legacy` e API citada existe de verdade.
"""
import importlib.util
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MATRIZ = ROOT / "controle" / "IMPLEMENTATION-MATRIX.json"
VISTA = ROOT / "controle" / "MATRIZ-VISTA.md"
MASTER_MD = ROOT / "controle" / "MASTER-REQUIREMENTS.md"
API = ROOT / "skill" / "quil-app-builder" / "scripts" / "api.json"
INI, FIM = "<!-- MATRIZ:INICIO -->", "<!-- MATRIZ:FIM -->"

_spec = importlib.util.spec_from_file_location("limites", ROOT / "tools" / "limites.py")
limites = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(limites)

HIST_OBR = ["id", "title", "state", "files", "evidence", "limits"]
MASTER_OBR = ["id", "kind", "master", "priority", "title", "origem", "legacy", "build_observado", "cenario", "esperado", "medido",
              "componente", "responsavel", "dependencias", "api", "risco", "custo", "state", "testes", "evidencia", "lacunas",
              "bloqueio", "correcao", "proximo"]
LACUNAS = ["ia", "usuario", "motor", "externo"]
TESTADOS = {"TESTADO EM EMULADOR", "TESTADO EM HARDWARE REAL", "VALIDADO"}
EXIGEM_PROXIMO = {"PARCIAL", "PENDENTE", "EM DESENVOLVIMENTO", "EXPERIMENTAL", "IMPLEMENTADO", "COMPILADO"}


def esperados():
    return (["M-%02d" % i for i in range(1, 25)] + ["M-H%02d" % i for i in range(1, 26)] + ["M-F%02d" % i for i in range(1, 9)])


def conferir():
    erros = []
    doc = json.loads(MATRIZ.read_text(encoding="utf-8"))
    estados = set(doc["states"])
    linhas = doc["requirements"]
    ids = [r["id"] for r in linhas]
    if len(ids) != len(set(ids)):
        erros.append("ids repetidos: %s" % sorted({i for i in ids if ids.count(i) > 1}))
    mestres = [r for r in linhas if r.get("kind") == "master"]
    if sorted(r["id"] for r in mestres) != sorted(esperados()):
        faltam = sorted(set(esperados()) - {r["id"] for r in mestres})
        sobram = sorted({r["id"] for r in mestres} - set(esperados()))
        erros.append("linhas do comando: faltam %s; sobram %s" % (faltam, sobram))
    adendo = sorted(r["id"] for r in linhas if r.get("kind") == "adendo")
    if adendo != ["AD-%02d" % i for i in range(1, 27)]:
        erros.append("complemento precisa ser exatamente AD-01..AD-26; há %s" % adendo)
    api = json.loads(API.read_text(encoding="utf-8"))
    nomes_api = set(api["namespaces"]) | set(api["methods"]) | set(api["functions"])
    conhecidos = set(ids)
    for r in linhas:
        i = r.get("id", "?")
        if r.get("state") not in estados:
            erros.append("%s: estado fora da lista (%s)" % (i, r.get("state")))
        if r.get("kind") not in ("master", "adendo", "historica"):
            erros.append("%s: kind precisa ser 'master', 'adendo' ou 'historica'" % i)
            continue
        if r["kind"] == "historica":
            for c in HIST_OBR:
                if c not in r:
                    erros.append("%s: falta o campo %s" % (i, c))
            continue
        for c in MASTER_OBR:
            if c not in r:
                erros.append("%s: falta o campo %s" % (i, c))
        if any(c not in r for c in MASTER_OBR):
            continue
        for c in ("title", "esperado", "medido", "cenario", "origem", "responsavel", "build_observado", "risco", "custo", "correcao"):
            if not str(r[c]).strip():
                erros.append("%s: campo %s vazio" % (i, c))
        if r["priority"] not in ("P0", "P1"):
            erros.append("%s: prioridade inválida" % i)
        for l in r["legacy"]:
            if l not in conhecidos:
                erros.append("%s: legacy %s não existe na matriz" % (i, l))
        for d in r["dependencias"]:
            if d not in conhecidos:
                erros.append("%s: dependência %s não existe na matriz" % (i, d))
        if sorted(r["lacunas"]) != sorted(LACUNAS):
            erros.append("%s: lacunas precisam ter %s" % (i, LACUNAS))
        b = r["bloqueio"]
        if b is not None and not (isinstance(b, dict) and all(str(b.get(k, "")).strip() for k in ("motivo", "desbloqueio", "teste_faltante"))):
            erros.append("%s: bloqueio precisa de motivo, desbloqueio e teste_faltante" % i)
        if r["state"] == "BLOQUEADO" and b is None:
            erros.append("%s: BLOQUEADO sem bloqueio (motivo, desbloqueio, teste faltante)" % i)
        if r["state"] in TESTADOS and (not r["testes"] or not r["evidencia"]):
            erros.append("%s: %s exige teste e evidência" % (i, r["state"]))
        if r["state"] in EXIGEM_PROXIMO and r["proximo"].strip() in ("", "—"):
            erros.append("%s: %s exige próximo passo" % (i, r["state"]))
        for t in r["testes"]:
            classe, _, metodo = t.partition("#")
            if not limites.achar_metodo(classe, metodo or None):
                erros.append("%s: teste não encontrado: %s" % (i, t))
        for f in r["componente"]:
            if not (ROOT / f).exists():
                erros.append("%s: componente inexistente: %s" % (i, f))
        for a in r["api"]:
            nome = a[len("Quil."):] if a.startswith("Quil.") else a
            if nome not in nomes_api and not any(f.startswith(nome + ".") for f in nomes_api):
                erros.append("%s: API fora do catálogo: %s" % (i, a))
    # ordem de execução de 18/12/2026 (controle/kit-v5-exec): achados N1–N5 da auditoria da 4.11 e os 25 apps de referência
    achados = doc.get("achados", [])
    if sorted(a.get("id") for a in achados) != ["N1", "N2", "N3", "N4", "N5"]:
        erros.append("achados precisam ser exatamente N1..N5")
    apps = doc.get("appsReferencia", [])
    if [a.get("n") for a in apps] != ["%02d" % i for i in range(1, 26)]:
        erros.append("appsReferencia precisa dos 25 cenários 01..25, em ordem")
    for a in achados + apps:
        i = a.get("id") or ("app " + str(a.get("n")))
        for c in ("state", "testes", "evidencia", "proximo"):
            if c not in a:
                erros.append("%s: falta o campo %s" % (i, c))
        if a.get("state") not in estados:
            erros.append("%s: estado fora da lista (%s)" % (i, a.get("state")))
        if a.get("state") in TESTADOS and (not a.get("testes") or not a.get("evidencia")):
            erros.append("%s: %s exige teste e evidência" % (i, a.get("state")))
        for t in a.get("testes", []):
            if t.startswith(("node:", "kit:")):
                continue
            classe, _, metodo = t.partition("#")
            if not limites.achar_metodo(classe, metodo or None):
                erros.append("%s: teste não encontrado: %s" % (i, t))
        for f in a.get("arquivos", []):
            if not (ROOT / f).exists():
                erros.append("%s: arquivo inexistente: %s" % (i, f))
    return doc, erros


def cel(s):
    return str(s).replace("|", "\\|").replace("\n", " ")


def contar(linhas):
    c = {}
    for r in linhas:
        c[r["state"]] = c.get(r["state"], 0) + 1
    return c


def resumo(c):
    return ", ".join("%s %d" % (k, v) for k, v in sorted(c.items(), key=lambda kv: -kv[1]))


def corpo(doc):
    linhas = doc["requirements"]
    mestres = [r for r in linhas if r["kind"] == "master"]
    hist = [r for r in linhas if r["kind"] == "historica"]
    out = ["Build %s; matriz atualizada em %s. **Gerado por `tools/matriz.py` a partir de `IMPLEMENTATION-MATRIX.json`: não edite aqui.**" %
           (doc["build"], doc["updated"]), "", "Legenda dos estados: " + doc["esquema"]["estados"], "",
           "### Linhas do MASTER COMANDO V5 OMEGA (57) — resumo: " + resumo(contar(mestres)), "",
           "| ID | Pri. | Título | Estado | Testes | Próximo passo |", "|---|---|---|---|---|---|"]
    for r in mestres:
        out.append("| %s | %s | %s | **%s** | %d | %s |" % (r["id"], r["priority"], cel(r["title"]), r["state"], len(r["testes"]), cel(r["proximo"])))
    bl = [r for r in mestres if r["bloqueio"]]
    out += ["", "### Bloqueios (condição de desbloqueio e teste que falta)", "", "| ID | Motivo | Desbloqueio | Teste que falta |", "|---|---|---|---|"]
    for r in bl:
        b = r["bloqueio"]
        out.append("| %s %s | %s | %s | %s |" % (r["id"], cel(r["title"]), cel(b["motivo"]), cel(b["desbloqueio"]), cel(b["teste_faltante"])))
    ext = [r for r in mestres if r["lacunas"]["externo"] not in ("—", "")]
    out += ["", "### O que o Android, o provedor, a licença ou o aparelho restringe (e não foi verificado)", ""]
    for r in ext:
        out.append("- **%s %s**: %s" % (r["id"], cel(r["title"]), cel(r["lacunas"]["externo"])))
    ad = [r for r in linhas if r["kind"] == "adendo"]
    out += ["", "### Complemento de 22/12/2026 (AD-01 a AD-26) — resumo: " + resumo(contar(ad)), "",
            "| ID | Pri. | Título | Estado | Testes | Vinculado a | Próximo passo |", "|---|---|---|---|---|---|---|"]
    for r in ad:
        out.append("| %s | %s | %s | **%s** | %d | %s | %s |" % (r["id"], r["priority"], cel(r["title"]), r["state"], len(r["testes"]), ", ".join(r["legacy"]), cel(r["proximo"])))
    ach = doc.get("achados", [])
    out += ["", "### Achados N1–N5 da auditoria da 4.11.0 — resumo: " + resumo(contar(ach)), "",
            "| ID | Achado | Estado | Testes | Observado |", "|---|---|---|---|---|"]
    for a in ach:
        out.append("| %s | %s | **%s** | %d | %s |" % (a["id"], cel(a["requisito"]), a["state"], len(a["testes"]), cel(a.get("observado", ""))))
    apps = doc.get("appsReferencia", [])
    out += ["", "### Suíte dos 25 apps de referência — resumo: " + resumo(contar(apps)), "",
            "| Nº | Cenário | Arquivo | Estado | Próximo passo |", "|---|---|---|---|---|"]
    for a in apps:
        out.append("| %s | %s | %s | **%s** | %s |" % (a["n"], cel(a["caso"]), cel(", ".join(a.get("arquivos", [])) or "—"), a["state"], cel(a["proximo"])))
    out += ["", "### Linhas históricas (V4.5 e V5 por seção) — resumo: " + resumo(contar(hist)), "",
            "| ID | Estado | Título | Próxima ação / limites |", "|---|---|---|---|"]
    for r in hist:
        out.append("| %s | **%s** | %s | %s |" % (r["id"], r["state"], cel(r["title"]), cel(r.get("next") or r.get("limits") or "—")))
    return "\n".join(out)


def gerar_vistas(doc):
    cabecalho = "# Vista da matriz canônica — GERADA por tools/matriz.py\n\n"
    VISTA.write_text(cabecalho + corpo(doc) + "\n", encoding="utf-8", newline="\n")
    md = MASTER_MD.read_text(encoding="utf-8")
    if INI not in md or FIM not in md:
        raise SystemExit("MASTER-REQUIREMENTS.md precisa dos marcadores %s e %s" % (INI, FIM))
    antes = md.split(INI)[0]
    depois = md.split(FIM)[1]
    MASTER_MD.write_text(antes + INI + "\n" + corpo(doc) + "\n" + FIM + depois, encoding="utf-8", newline="\n")


def main():
    doc, erros = conferir()
    for e in erros:
        print("ERRO:", e)
    mestres = [r for r in doc["requirements"] if r.get("kind") == "master"]
    adendo = [r for r in doc["requirements"] if r.get("kind") == "adendo"]
    print("linhas: %d (%d do comando, %d do complemento, %d históricas); comando: %s; complemento: %s; achados: %s; apps de referência: %s; erros: %d" % (
        len(doc["requirements"]), len(mestres), len(adendo), len(doc["requirements"]) - len(mestres) - len(adendo), resumo(contar(mestres)), resumo(contar(adendo)),
        resumo(contar(doc.get("achados", []))), resumo(contar(doc.get("appsReferencia", []))), len(erros)))
    if "--vista" in sys.argv and not erros:
        gerar_vistas(doc)
        print("controle/MATRIZ-VISTA.md e o bloco de MASTER-REQUIREMENTS.md gravados")
    return 1 if erros else 0


if __name__ == "__main__":
    sys.exit(main())
