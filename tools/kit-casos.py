"""Roda os casos N1/N2/N3/N5 do kit de execução da V5 (controle/kit-v5-exec/verificacao/casos.mjs) contra os FONTES atuais,
sem precisar de APK: monta numa pasta temporária a mesma estrutura que regressao.py extrai do APK (assets/quil-sdk.js,
assets/sdk/*.js e quil-app-builder/), e chama o casos.mjs original sem alteração.

  python -I tools/kit-casos.py            # casos do kit
  python -I tools/kit-casos.py --suite    # também a suíte node da skill copiada para fora do repositório (N4)
"""
import shutil, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
KIT = ROOT / "controle/kit-v5-exec/verificacao"
with tempfile.TemporaryDirectory(prefix="quil-casos-") as td:
    work = Path(td)
    (work / "assets/sdk").mkdir(parents=True)
    shutil.copy2(ROOT / "app/src/main/assets/quil-sdk.js", work / "assets/quil-sdk.js")
    for f in (ROOT / "app/src/main/assets/sdk").glob("*.js"):
        shutil.copy2(f, work / "assets/sdk" / f.name)
    shutil.copytree(ROOT / "skill/quil-app-builder", work / "quil-app-builder",
                    ignore=shutil.ignore_patterns("node_modules"))
    r = subprocess.run(["node", str(KIT / "casos.mjs"), str(work)], cwd=work)
    code = r.returncode
    if "--suite" in sys.argv:
        tests = sorted(str(p) for p in (work / "quil-app-builder/tests").glob("*.mjs"))
        s = subprocess.run(["node", "--test", "--test-reporter=tap", *tests], cwd=work / "quil-app-builder",
                           capture_output=True, text=True, encoding="utf-8", errors="replace")
        tail = [l for l in s.stdout.splitlines() if l.startswith(("# pass", "# fail", "# skipped", "# todo", "# cancelled", "not ok"))]
        print("\n".join(tail))
        code = code or s.returncode
    sys.exit(code)
