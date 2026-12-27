# Inventário do ambiente Python do app. Roda como: "$V/bin/python" -I -c "<este texto>"
# Só lê metadados já instalados (importlib.metadata): não executa código dos pacotes e não usa a rede.
import json
import sys
import sysconfig
from importlib import metadata

BASE = {"pip", "setuptools", "wheel"}  # chegam com o venv (ensurepip): fazem parte da receita, não do app


def license_of(md):
    expr = (md.get("License-Expression") or "").strip()
    if expr:
        return expr
    text = (md.get("License") or "").strip()
    if text and len(text) <= 100 and "\n" not in text:
        return text
    found = []
    for c in md.get_all("Classifier") or []:
        if c.startswith("License ::"):
            last = c.split("::")[-1].strip()
            if last != "OSI Approved" and last not in found:
                found.append(last)
    return " OR ".join(found)


packages = []
for d in metadata.distributions():
    md = d.metadata
    name = md.get("Name")
    if not name:
        continue
    wheel = d.read_text("WHEEL") or ""
    tags = [ln.split(":", 1)[1].strip() for ln in wheel.splitlines() if ln.startswith("Tag:")]
    try:
        files = [str(f) for f in (d.files or [])]
    except Exception:
        files = []
    raw = d.read_text("direct_url.json")
    try:
        url = json.loads(raw).get("url") if raw else None
    except Exception:
        url = None
    packages.append({
        "name": name,
        "version": d.version,
        "license": license_of(md),
        "requires": list(d.requires or []),
        "tags": tags,
        "pure": bool(tags) and all(t.endswith("-none-any") for t in tags),
        "direct": any(f.endswith("/REQUESTED") for f in files),
        "installer": (d.read_text("INSTALLER") or "").strip(),
        "url": url,
        "base": name.lower() in BASE,
    })
packages.sort(key=lambda p: p["name"].lower())
print(json.dumps({
    "python": "%d.%d.%d" % sys.version_info[:3],
    "abi": "cp%d%d" % sys.version_info[:2],
    "platform": sysconfig.get_platform(),
    "packages": packages,
}, separators=(",", ":")))
