# Depósito de rodas (wheels) do app: guarda, mede (sha256), confere e restaura. Roda dentro do venv do app:
#   "$V/bin/python" -I -c "<este texto>" lock|check|fetch|install     (a pasta do depósito vem de QUIL_STORE)
# JSON no stdin: {"offline": false, "entries": [{"name", "version", "file", "sha256"}]}
# lock   : acha (ou baixa, se não for offline) a roda de cada name==version e devolve arquivo, sha256 e tags.
# check  : confere que cada arquivo existe, tem o sha256 do lock e uma etiqueta compatível com este Python.
# fetch  : baixa do índice o que falta no depósito, exigindo o sha256 do lock (pip --require-hashes). Não vai à rede em offline.
# install: check (+ fetch se não for offline) e instala só do depósito: sem índice, sem dependências, só rodas, com hashes.
import hashlib
import json
import os
import subprocess
import sys

from pip._vendor.packaging.tags import sys_tags
from pip._vendor.packaging.utils import canonicalize_name, parse_wheel_filename
from pip._vendor.packaging.version import Version

mode = sys.argv[1]
req = json.load(sys.stdin)
store = os.environ["QUIL_STORE"]
os.makedirs(store, exist_ok=True)
entries = req.get("entries", [])
offline = bool(req.get("offline"))
SUPPORTED = [str(t) for t in sys_tags()]
RANK = {t: i for i, t in enumerate(SUPPORTED)}


def out(obj):
    print(json.dumps(obj, separators=(",", ":")))


def sha256_of(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def scan():
    found = {}
    for fn in sorted(os.listdir(store)):
        if not fn.endswith(".whl"):
            continue
        try:
            n, v, _build, tags = parse_wheel_filename(fn)
        except Exception:
            continue
        found.setdefault((str(n), str(v)), []).append((fn, sorted(str(t) for t in tags)))
    return found


def best(candidates):
    # a roda que o pip escolheria: a de melhor etiqueta aceita por este interpretador
    ranked = []
    for fn, tags in candidates:
        ranks = [RANK[t] for t in tags if t in RANK]
        if ranks:
            ranked.append((min(ranks), fn, tags))
    ranked.sort()
    return (ranked[0][1], ranked[0][2]) if ranked else None


def pip(*args):
    return subprocess.run([sys.executable, "-m", "pip", "--disable-pip-version-check"] + list(args),
                          stdin=subprocess.DEVNULL, capture_output=True, text=True)


def requirements(items):
    return "".join("%s==%s --hash=sha256:%s\n" % (e["name"], e["version"], e["sha256"]) for e in items)


def with_requirements(name, items, fn):
    path = os.path.join(store, name)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(requirements(items))
    try:
        return fn(path)
    finally:
        os.remove(path)


def check_all(items):
    found = []
    for e in items:
        fn = e.get("file") or ""
        path = os.path.join(store, os.path.basename(fn))
        base = {"name": e["name"], "version": e["version"], "file": fn}
        if not fn or not os.path.isfile(path):
            found.append(dict(base, code="artifact_missing", detail="arquivo ausente do depósito do app"))
            continue
        actual = sha256_of(path)
        if actual != e.get("sha256"):
            found.append(dict(base, code="hash_mismatch", expected=e.get("sha256"), actual=actual))
            continue
        try:
            tags = sorted(str(t) for t in parse_wheel_filename(os.path.basename(fn))[3])
        except Exception:
            tags = []
        if not any(t in RANK for t in tags):
            found.append(dict(base, code="abi_mismatch", expected=",".join(tags[:3]) or "?", actual=",".join(SUPPORTED[:2]),
                              detail="este Python (%s…) não aceita as etiquetas da roda (%s)" % (SUPPORTED[0], ",".join(tags[:3]) or "?")))
    return found


def fetch_missing(items):
    # baixa só o que falta, exigindo o sha256 do lock: o pip recusa e apaga o que não bater
    missing = [e for e in items if not os.path.isfile(os.path.join(store, os.path.basename(e.get("file") or "-")))]
    if not missing:
        return []
    run = with_requirements(".fetch-requirements.txt", missing,
                            lambda p: pip("download", "--no-deps", "--only-binary=:all:", "--require-hashes", "-d", store, "-r", p))
    if run.returncode == 0:
        return []
    text = run.stdout + run.stderr
    code = "hash_mismatch" if "DO NOT MATCH THE HASHES" in text.upper() else "artifact_missing"
    return [{"code": code, "name": e["name"], "version": e["version"], "file": e.get("file"), "detail": text.strip()[-300:]} for e in missing]


def restore():
    problems = check_all(entries)
    if problems and not offline and all(p["code"] == "artifact_missing" for p in problems):
        problems = fetch_missing(entries) or check_all(entries)
    if problems:
        code = [c for c in ("hash_mismatch", "abi_mismatch", "artifact_missing") if any(p["code"] == c for p in problems)][0]
        out({"mode": mode, "ok": False, "code": code, "message": "o depósito do app não confere com o lock", "problems": problems})
        return
    if mode == "fetch" or not entries:
        out({"mode": mode, "ok": True, "installed": 0})
        return
    run = with_requirements(".install-requirements.txt", entries,
                            lambda p: pip("install", "--no-index", "--find-links", store, "--no-deps", "--require-hashes",
                                          "--only-binary=:all:", "-r", p))
    if run.returncode != 0:
        text = (run.stdout + run.stderr).strip()
        errors = "\n".join(l.strip() for l in text.splitlines() if l.startswith("ERROR"))
        out({"mode": mode, "ok": False, "code": "restore_failed", "message": "o pip recusou a instalação",
             "problems": [{"code": "restore_failed", "detail": (errors or text)[-400:]}]})
        return
    out({"mode": mode, "ok": True, "installed": len(entries)})


def lock():
    index = scan()
    results, problems = [], []
    for e in entries:
        name, version = e["name"], e["version"]
        key = (str(canonicalize_name(name)), str(Version(version)))
        pick = best(index.get(key, []))
        run = None
        if pick is None and not offline:
            run = pip("download", "--no-deps", "--only-binary=:all:", "-d", store, "%s==%s" % (name, version))
            index = scan()
            pick = best(index.get(key, []))
        if pick is None:
            detail = (run.stdout + run.stderr).strip()[-300:] if run else "sem roda no depósito (modo offline ou só existe código-fonte)"
            problems.append({"code": "artifact_missing", "name": name, "version": version, "detail": detail})
            continue
        fn, tags = pick
        results.append({"name": name, "version": version, "file": fn, "sha256": sha256_of(os.path.join(store, fn)),
                        "tags": tags, "pure": all(t.endswith("-none-any") for t in tags)})
    out({"mode": mode, "results": results, "problems": problems})


if mode == "check":
    out({"mode": mode, "results": [], "problems": check_all(entries)})
elif mode in ("fetch", "install"):
    restore()
elif mode == "lock":
    lock()
else:
    out({"mode": mode, "ok": False, "code": "bad_args", "message": "modo desconhecido", "problems": []})
