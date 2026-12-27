import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

BASE = "e31938d995cd1ac5dfa5b4d87fe21a363d6b510e5b39178cbd0e848c5923854e"
args = argparse.ArgumentParser(description="Regressões locais do Quil. Use só APKs de procedência confiável.")
args.add_argument("apk", type=Path)
args.add_argument("--confiavel", action="store_true", help="Executar os scripts do próprio build revisado pelo desenvolvedor")
opt = args.parse_args()
digest = hashlib.sha256()
with opt.apk.open("rb") as f:
    for block in iter(lambda: f.read(1024 * 1024), b""):
        digest.update(block)
print("APK", opt.apk.name, digest.hexdigest(), flush=True)
if digest.hexdigest() != BASE and not opt.confiavel:
    args.error("Este APK difere da referência. Revise o código e use --confiavel somente com um build seu e confiável.")
if not shutil.which("node"):
    args.error("Node.js não localizado.")
def invoke(command):
    r = subprocess.run(command, capture_output=True, encoding="utf-8", errors="replace", timeout=90)
    if r.returncode:
        raise RuntimeError((r.stderr or r.stdout)[-1200:])
    return r.stdout
results = []
def check(label, ok):
    results.append(bool(ok))
    print("OK    " if ok else "FALHA ", label)
def write(file, data):
    file.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
def evaluate(folder):
    return json.loads(invoke(["node", str(Path(__file__).with_name("adaptador.mjs")), str(work), str(folder)]))
with tempfile.TemporaryDirectory(prefix="quil-reg-") as tmp:
    work = Path(tmp)
    with zipfile.ZipFile(opt.apk) as z:
        for name in z.namelist():
            if name == "assets/quil-sdk.js" or re.fullmatch(r"assets/sdk/[\w.-]+\.js", name) or name == "assets/skill/quil-app-builder.zip":
                z.extract(name, work)
        catalog = json.loads(z.read("assets/sdk-catalog.json"))
    with zipfile.ZipFile(work / "assets/skill/quil-app-builder.zip") as z:
        for name in z.namelist():
            if name.startswith("quil-app-builder/") and ".." not in name.split("/") and "\\" not in name:
                z.extract(name, work)
    skill = work / "quil-app-builder"
    bundle = skill / "templates/bundle"
    def scenario(tag, filename=None, content=None, version="4.9.0", permissions=()):
        folder = work / tag
        shutil.copytree(bundle, folder)
        file = folder / "quil.json"
        config = json.loads(file.read_text(encoding="utf-8"))
        config.update(minQuil=version, permissions=list(permissions))
        write(file, config)
        if filename:
            target = folder / filename
            if filename == "app.js":
                content = target.read_text(encoding="utf-8") + "\n" + content
            target.write_text(content, encoding="utf-8")
        return folder
    def issues(r):
        return "\n".join(r["errors"] + r["warnings"]).lower()
    def clean(r):
        return not r["errors"]
    def matches(r, pattern):
        return bool(re.search(pattern, issues(r), re.I))
    r = evaluate(scenario("control"))
    check("C01 Bundle de controle aceito", clean(r))
    check("C02 Notas JSON inválidas recusadas", bool(evaluate(scenario("badnotes", "quil.development.json", "{invalid"))["errors"]))
    check("C03 Módulo ES incompleto recusado", bool(evaluate(scenario("syntax", "invalido.mjs", "export const valor ="))["errors"]))
    check("C04 Relatório vazio válido aceito", clean(evaluate(scenario("report", "quil.limitations.json", '{"schemaVersion":1,"items":[]}'))))
    check("C05 Relatório inválido recusado", bool(evaluate(scenario("invalid", "quil.limitations.json", "{invalid"))["errors"]))
    check("R1 Saídas _meta e Y preservadas na ponte simulada", r["tensors"])
    sample = 'async function inferir(){const m=await Quil.models.load("modelo.onnx",{accelerator:"nnapi"});return m.report()}'
    r = evaluate(scenario("perm", "app.js", sample))
    check("R2a NNAPI sem permissão sinalizado", matches(r, "accelerator|permiss.*nnapi|nnapi.*permiss"))
    r = evaluate(scenario("version", "app.js", sample, "3.0.0", ["accelerator"]))
    check("R2b Versão mínima insuficiente sinalizada", matches(r, r"minquil|4\.9\.0|versão mínima"))
    r = evaluate(scenario("correct", "app.js", sample, "4.9.0", ["accelerator"]))
    check("C06 NNAPI com versão e permissão válidas aceito", clean(r) and not matches(r, "accelerator.*(não está declarada|ausente)"))
    cpu = evaluate(scenario("cpu", "app.js", 'async function inferir(){return Quil.models.load("modelo.onnx",{accelerator:"cpu"})}'))
    check("C07 CPU sem accelerator aceita", clean(cpu) and not matches(cpu, "accelerator.*(não está declarada|ausente)"))
    single = (skill / "templates/single.html").read_text(encoding="utf-8")
    embedded = re.search(r"""<script[^>]*type=["']quil\+json["'][^>]*>(.*?)</script>""", single, re.I | re.S)
    check("R3a Modelo HTML pede imersão", embedded and json.loads(embedded.group(1)).get("display") == "immersive")
    check("R3b Modelo multifile pede imersão", json.loads((bundle / "quil.json").read_text(encoding="utf-8")).get("display") == "immersive")
    tool = dict(id="imagem.ocr", version="1.2.0", description="OCR local", entry="tools/ausente.mjs", handler="extract", runtime="js", inputSchema={"type":"object"}, outputSchema={"type":"object"}, effects=[], network=False, timeoutMs=15000)
    provider = scenario("provider", "quil.exports.json", json.dumps(dict(schemaVersion=1, tools=[tool])))
    def checkentry(r):
        return bool(r["errors"]) and matches(r, r"ausente\.mjs|entry|entrada|módulo.*inexistente")
    check("R4a Ferramenta ausente recusada na pasta", checkentry(evaluate(provider)))
    archive = work / "provider.quil"
    with zipfile.ZipFile(archive, "w", zipfile.ZIP_DEFLATED) as z:
        for path in provider.rglob("*"):
            if path.is_file():
                z.write(path, path.relative_to(provider).as_posix())
    check("R4b Ferramenta ausente recusada no pacote", checkentry(evaluate(archive)))
    (provider / "tools").mkdir(exist_ok=True)
    (provider / tool["entry"]).write_text("export function extract(){return {text:'ok'}}", encoding="utf-8")
    check("C08 Ferramenta com módulo e handler aceita", clean(evaluate(provider)))
    schema = json.loads((skill / "schemas/quil.schema.json").read_text(encoding="utf-8"))
    check("R5 Esquema declara created, display e zoom", {"created","display","zoom"} <= set(schema.get("properties",{})))
    api = json.loads((skill / "scripts/api.json").read_text(encoding="utf-8"))
    check("C09 Conjuntos de nomes dos dois catálogos coincidem", all(set(catalog[k])==set(api[k]) for k in ("functions","methods")))
    print("CONFERIR R6  packages.confirm =",catalog.get("methods",{}).get("packages.confirm")," | models.load =", catalog.get("methods",{}).get("models.load"))
    print("RESULTADO", sum(results), "de", len(results), "verificações passaram. Sem execução Android ou ONNX real.")
sys.exit(0 if all(results) else 1)
