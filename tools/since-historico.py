#!/usr/bin/env python3
"""Versão EXATA em que cada função do SDK e cada método nativo entrou (V5 R6 / M-21 / K48).

Lê, SÓ PARA LEITURA, os zips de fonte de cada versão em entrega/ (QuilProduction-vX.Y.Z-codigo-fonte.zip), monta o SDK
como o app monta (núcleo + assets/sdk/*.js) e compara os conjuntos de nomes. A primeira versão que traz o nome é a versão
de entrada. Escreve tools/since-methods.txt e tools/since-functions.txt (que tools/build-skill.py lê).

  python tools/since-historico.py            # regrava os dois arquivos
  python tools/since-historico.py --check    # falha se algum estiver diferente do que a história dá

Limites assumidos (escritos no cabeçalho dos arquivos): só valem os zips que existem (2.0.0, 3.5.0 e 4.0.0 a 4.9.0; não há zip
da 3.0.0); nome que sumiu e voltou conta pela primeira vez; renomeação conta como função nova. Funções que já existiam na 3.5.0
não entram em since-functions.txt (a precisão antes da 4.0.0 vem de tools/v2-methods.txt, v30 e v35 para os métodos).
Sem os zips (outra máquina) o script avisa e sai sem alterar nada.
"""
import json
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENTREGA = ROOT / "entrega"
VERSOES = ["2.0.0", "3.5.0", "4.0.0", "4.1.0", "4.2.0", "4.3.0", "4.4.0", "4.5.0", "4.5.1", "4.6.0", "4.7.0", "4.8.0", "4.9.0"]
PREFIXO = "QuilProduction/app/src/main/assets/"


def montar(zip_path):
    """SDK montado como tools/sdk-check.mjs assemble(): núcleo com /*@modules*/ trocado pelos módulos em ordem."""
    with zipfile.ZipFile(zip_path) as z:
        nomes = z.namelist()
        core = z.read(PREFIXO + "quil-sdk.js").decode("utf-8")
        mods = sorted(n for n in nomes if n.startswith(PREFIXO + "sdk/") and n.endswith(".js"))
        corpo = "\n".join(z.read(n).decode("utf-8") for n in mods)
    if "/*@modules*/" in core:
        return core.replace("/*@modules*/", corpo)
    return core + "\n" + corpo  # 2.0.0: sem módulos separados


def colher():
    achadas = {}
    with tempfile.TemporaryDirectory(prefix="quil-since-") as tmp:
        for v in VERSOES:
            zp = ENTREGA / f"QuilProduction-v{v}-codigo-fonte.zip"
            if zp.exists():
                (Path(tmp) / f"v{v}.js").write_text(montar(zp), encoding="utf-8")
                achadas[v] = True
        if not achadas:
            return None
        r = subprocess.run(["node", str(ROOT / "tools/since-historico.mjs"), tmp], capture_output=True, text=True, encoding="utf-8", check=True)
        return json.loads(r.stdout)


def primeira_versao(historia):
    """nome -> primeira versão em que aparece, para funções e métodos."""
    ordem = [v for v in VERSOES if v in historia]
    out = {"functions": {}, "methods": {}}
    for tipo in out:
        for v in ordem:
            for nome in historia[v][tipo]:
                out[tipo].setdefault(nome, v)
    return out, ordem


def linhas_arquivo(cabecalho, itens):
    return "\n".join(cabecalho + [f"{n} {v}" for n, v in sorted(itens.items())]) + "\n"


def main():
    check = "--check" in sys.argv
    historia = colher()
    if historia is None:
        print("sem os zips de fonte em entrega/: nada a fazer")
        return 0
    erros = {v: h["erro"] for v, h in historia.items() if h.get("erro")}
    if erros:
        print("AVISO: SDK que não carregou no ambiente falso:", erros)
    primeira, ordem = primeira_versao(historia)
    atual = json.loads((ROOT / "skill/quil-app-builder/scripts/api.json").read_text(encoding="utf-8"))
    nomes = lambda f: {l for l in (ROOT / f).read_text(encoding="utf-8").splitlines() if l and not l.startswith("#")}
    antigos = nomes("tools/v2-methods.txt") | nomes("tools/v30-methods.txt") | nomes("tools/v35-methods.txt")

    # métodos que a árvore atual tem e que não estão nas listas antigas: versão de entrada exata (4.0.0 a 4.9.0)
    metodos = {m: primeira["methods"].get(m, "?") for m in atual["methods"] if m not in antigos}
    sem_historia = sorted(m for m, v in metodos.items() if v == "?")
    if sem_historia:
        print("métodos sem história nos zips (ficam fora da tabela):", ", ".join(sem_historia))
    metodos = {m: v for m, v in metodos.items() if v != "?"}
    # funções que não existiam na 3.5.0
    base35 = set(historia["3.5.0"]["functions"]) if "3.5.0" in historia else set()
    funcoes = {f: primeira["functions"].get(f, "?") for f in atual["functions"] if f not in base35}
    funcoes = {f: v for f, v in funcoes.items() if v != "?" and v not in ("2.0.0", "3.5.0")}

    cab_m = ["# Versão de ENTRADA exata de cada método nativo que não vem das listas v2/v30/v35 (V5 R6). GERADO por tools/since-historico.py:",
             "# não edite à mão. Fonte: os zips de fonte de cada versão em entrega/ (2.0.0, 3.5.0, 4.0.0 a 4.9.0; não há zip da 3.0.0).",
             "# Formato: <método> <versão>. Métodos novos depois da 4.9.0 entram aqui à mão (junto com o aumento de versão) até haver outro zip."]
    cab_f = ["# Versão de ENTRADA exata das funções públicas do SDK que não existiam na 3.5.0 (V5 R6). GERADO por tools/since-historico.py:",
             "# não edite à mão. Função nova depois da 4.9.0 entra aqui à mão, junto com o aumento de versão, até haver outro zip.",
             "# Formato: <função> <versão>. Função ausente daqui existia na 3.5.0 ou antes: nenhum mínimo conhecido além disso."]
    novos = {"tools/since-methods.txt": linhas_arquivo(cab_m, metodos), "tools/since-functions.txt": linhas_arquivo(cab_f, funcoes)}
    # entradas escritas à mão para versões ainda sem zip (> 4.9.0) sobrevivem: ficam no fim, depois de "# manual"
    for rel in novos:
        p = ROOT / rel
        if p.exists():
            texto_atual = p.read_text(encoding="utf-8")
            if "# manual" in texto_atual:
                novos[rel] += "# manual" + texto_atual.split("# manual", 1)[1]
    mudou = []
    for rel, texto in novos.items():
        p = ROOT / rel
        if not p.exists() or p.read_text(encoding="utf-8") != texto:
            mudou.append(rel)
            if not check:
                p.write_text(texto, encoding="utf-8", newline="\n")
    cont = {}
    for v in metodos.values():
        cont[v] = cont.get(v, 0) + 1
    print("métodos por versão de entrada:", dict(sorted(cont.items())))
    cont = {}
    for v in funcoes.values():
        cont[v] = cont.get(v, 0) + 1
    print("funções por versão de entrada:", dict(sorted(cont.items())))
    if check and mudou:
        print("DESATUALIZADO (rode python tools/since-historico.py):", ", ".join(mudou))
        return 1
    print(("verificado" if check else "gerado") + f": {len(metodos)} métodos, {len(funcoes)} funções; alterados: {len(mudou)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
