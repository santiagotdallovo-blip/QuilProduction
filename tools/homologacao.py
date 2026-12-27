#!/usr/bin/env python3
"""Relatório de homologação de um build (V5 AD-05 e AD-26).

Junta o que rodou, sem misturar os lugares: teste local (JVM), emulador, aparelho e serviço real. O que não rodou sai escrito.

  python tools/homologacao.py <versao> --jvm <pasta dos TEST-*.xml> [--rodada <ficha.json> <saida1.txt> [saida2.txt ...]]... [--fora <lista.txt>]

Cada --rodada é um lugar: a ficha exportada pelo Quil daquele aparelho (Painel > Conferir este aparelho > Exportar) e as saídas de
`am instrument -r` feitas nele. É a ficha que diz se é emulador ou aparelho; ninguém digita isso. --fora: linhas "caso | motivo" do que não rodou.
Grava controle/homologacao/<versao>/homologacao.json e .md. Sai com 1 se houver falha ou se as rodadas forem de APKs diferentes.
"""
import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def jvm(folder: Path):
    r = {"ok": 0, "falhas": [], "pulados": []}
    for f in sorted(folder.glob("TEST-*.xml")):
        for c in ET.parse(f).getroot().iter("testcase"):
            name = f"{c.get('classname', '').split('.')[-1]}.{c.get('name')}"
            if c.find("failure") is not None or c.find("error") is not None: r["falhas"].append(name)
            elif c.find("skipped") is not None: r["pulados"].append(name)
            else: r["ok"] += 1
    return r


def instrument(files):
    """O último resultado de cada teste vale: uma repetição depois da correção substitui a falha, e a repetição fica contada."""
    last, times = {}, {}
    for f in files:
        t = Path(f).read_text(encoding="utf-8", errors="replace").replace("\r", "")
        cur = {}
        for line in t.split("\n"):
            m = re.match(r"INSTRUMENTATION_STATUS: (class|test)=(.*)", line)
            if m: cur[m.group(1)] = m.group(2).strip(); continue
            m = re.match(r"INSTRUMENTATION_STATUS_CODE: (-?\d+)", line)
            if not m: continue
            code, name = int(m.group(1)), f"{cur.get('class', '').split('.')[-1]}.{cur.get('test', '')}"
            if code == 1: last[name] = "interrompido"; continue  # começou; se nada vier depois, o processo caiu no meio
            last[name] = {0: "ok", -3: "pulado", -4: "pulado"}.get(code, "falha"); times[name] = times.get(name, 0) + 1
    of = lambda s: sorted(k for k, v in last.items() if v == s)
    return {"ok": len(of("ok")), "falhas": of("falha") + of("interrompido"), "pulados": of("pulado"), "repetidos": sorted(k for k, n in times.items() if n > 1)}


def main():
    a = sys.argv[1:]
    if not a or not re.match(r"\d+\.\d+", a[0]): sys.exit(__doc__)
    version, a = a[0], a[1:]
    out = {"versao": version, "jvm": None, "rodadas": [], "fora": []}
    while a:
        k = a.pop(0); vals = []
        while a and not a[0].startswith("--"): vals.append(a.pop(0))
        if k == "--jvm": out["jvm"] = jvm(Path(vals[0]))
        elif k == "--rodada":
            s = json.loads(Path(vals[0]).read_text(encoding="utf-8")); p, q = s["profile"], s["quil"]
            by = {}
            for c in s["checks"]: by.setdefault(c["state"], []).append(c["title"])
            out["rodadas"].append({"onde": s["environment"], "aparelho": f"{p['device']['manufacturer']} {p['device']['model']}", "android": p["android"]["release"], "api": p["android"]["sdk"], "abi": q["abi"],
                                   "paginaKb": p["android"]["pageSize"] // 1024, "ramMb": s["ramMb"], "quil": q["version"], "apk": q["apkSha256"], "motores": s["engines"], "ficha": by, "testes": instrument(vals[1:])})
        elif k == "--fora": out["fora"] = [dict(zip(("caso", "motivo"), (x.strip() for x in l.split("|", 1)))) for l in Path(vals[0]).read_text(encoding="utf-8").splitlines() if "|" in l]
        else: sys.exit(f"opção desconhecida: {k}")
    apks = {r["apk"] for r in out["rodadas"]}; bad = len(apks) > 1 or bool((out["jvm"] or {}).get("falhas")) or any(r["testes"]["falhas"] or r["ficha"].get("falhou") for r in out["rodadas"])
    L = [f"# Homologação do Quil Production {version}", ""]
    if len(apks) > 1: L += ["**As rodadas usaram APKs diferentes: isto não homologa um build único.**", ""]
    if out["jvm"]: L += ["## Teste local (JVM, no computador)", "", f"{out['jvm']['ok']} passaram, {len(out['jvm']['falhas'])} falharam, {len(out['jvm']['pulados'])} pulados.", *[f"- FALHA {x}" for x in out["jvm"]["falhas"]], ""]
    for where, title in (("emulador", "Emulador"), ("aparelho com tradução de processador", "Aparelho com tradução de processador"), ("aparelho", "Aparelho de verdade")):
        rs = [r for r in out["rodadas"] if r["onde"] == where]; L += [f"## {title}", ""]
        if not rs: L += ["Nenhuma rodada.", ""]
        for r in rs:
            t = r["testes"]; m = ", ".join(f"{k} {v}" for k, v in r["motores"].items())
            L += [f"### {r['aparelho']}, Android {r['android']} (API {r['api']}), {r['abi']}, páginas de {r['paginaKb']} KB, {r['ramMb']} MB", "", f"Quil {r['quil']}, APK `{r['apk']}`", "", f"Motores: {m}", "",
                  f"Testes: {t['ok']} passaram, {len(t['falhas'])} falharam, {len(t['pulados'])} pulados" + (f"; {len(t['repetidos'])} precisaram de repetição" if t["repetidos"] else "") + ".",
                  *[f"- FALHA {x}" for x in t["falhas"]], *[f"- Pulado: {x}" for x in t["pulados"]], *[f"- Repetido: {x}" for x in t["repetidos"]], "",
                  "Ficha: " + "; ".join(f"{n}: {', '.join(r['ficha'][k])}" for k, n in (("ok", "funciona"), ("ausente", "não existe ali"), ("falhou", "FALHOU"), ("nao_executado", "não executado")) if r["ficha"].get(k)) + ".", ""]
    L += ["## Não executado", "", *([f"- {x['caso']}: {x['motivo']}" for x in out["fora"]] or ["Nada declarado."]), ""]
    d = ROOT / "controle" / "homologacao" / version; d.mkdir(parents=True, exist_ok=True)
    (d / "homologacao.json").write_text(json.dumps(out, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n"); (d / "homologacao.md").write_text("\n".join(L), encoding="utf-8", newline="\n")
    print(d / "homologacao.md"); sys.exit(1 if bad else 0)


if __name__ == "__main__":
    main()
