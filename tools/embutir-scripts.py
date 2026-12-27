"""Embute os scripts de tools/sdk-scripts/ no SDK (assets/sdk/11-deps-scripts.js).

Os scripts do gerenciador de dependências (Python, Node e shell) vivem como arquivos de verdade, para serem lidos,
verificados e testados no PC; o SDK precisa deles como texto. Este programa gera o módulo que os traz (um objeto
DEPS_SCRIPTS com o texto de cada um). Nunca edite o arquivo gerado.

Uso: python tools/embutir-scripts.py [--check]     (--check só confere; sai com 1 se estiver desatualizado)
"""
import json
import sys
from pathlib import Path

RAIZ = Path(__file__).resolve().parent.parent
ORIGEM = RAIZ / "tools" / "sdk-scripts"
DESTINO = RAIZ / "app" / "src" / "main" / "assets" / "sdk" / "11-deps-scripts.js"


def gerar() -> str:
    linhas = [
        "  // ============================================================ scripts do gerenciador de dependências",
        "  // GERADO por tools/embutir-scripts.py a partir de tools/sdk-scripts/ — não edite aqui.",
        "  var DEPS_SCRIPTS = {",
    ]
    arquivos = sorted(p for p in ORIGEM.iterdir() if p.is_file() and p.suffix in (".sh", ".py", ".js"))
    for i, p in enumerate(arquivos):
        texto = p.read_bytes().decode("utf-8").replace("\r\n", "\n")
        virgula = "," if i < len(arquivos) - 1 else ""
        linhas.append("    %s: %s%s" % (json.dumps(p.name), json.dumps(texto, ensure_ascii=False), virgula))
    linhas.append("  };")
    return "\n".join(linhas) + "\n"


def main():
    novo = gerar()
    if "--check" in sys.argv:
        atual = DESTINO.read_bytes().decode("utf-8") if DESTINO.exists() else ""
        if atual != novo:
            print("11-deps-scripts.js desatualizado: rode python tools/embutir-scripts.py")
            sys.exit(1)
        print("11-deps-scripts.js em dia (%d scripts)" % novo.count('\n    "'))
        return
    DESTINO.write_bytes(novo.encode("utf-8"))
    print("gerado %s (%d bytes)" % (DESTINO.relative_to(RAIZ), len(novo.encode("utf-8"))))


if __name__ == "__main__":
    main()
