"""SBOM do APK em CycloneDX 1.6, com prova de que nada ficou de fora.

Uso: python tools/sbom.py <app.apk> <saida.json>
Junta assets/licencas/inventario.json (tools/licencas.py) com o que está de fato no APK: cada biblioteca .so de lib/<abi>/ e cada pasta de assets precisa
pertencer a um componente conhecido (OWNERS). Se aparecer algo sem dono, o programa falha: é sinal de componente novo sem licença registrada.
"""
import hashlib
import json
import re
import sys
import uuid
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SPDX = {"The Apache Software License, Version 2.0": "Apache-2.0", "The Apache License, Version 2.0": "Apache-2.0", "Apache License, Version 2.0": "Apache-2.0", "Apache 2.0": "Apache-2.0",
        "MIT License": "MIT", "The MIT License": "MIT", "The Mozilla Public License, v. 2.0": "MPL-2.0", "GPL-2.0": "GPL-2.0-only", "LGPL-2.1": "LGPL-2.1-only", "LGPL-3.0": "LGPL-3.0-only"}
SIMPLE = {"Apache-2.0", "MIT", "MPL-2.0", "GPL-2.0-only", "GPL-2.0-or-later", "GPL-3.0-only", "GPL-3.0-or-later", "LGPL-2.1-only", "LGPL-2.1-or-later", "LGPL-3.0-only", "LGPL-3.0-or-later",
          "BSD-2-Clause", "BSD-3-Clause", "ISC", "Zlib", "0BSD", "PSF-2.0", "X11", "curl", "blessing", "OFL-1.1", "MirOS", "bzip2-1.0.6", "Info-ZIP"}
# quem responde por cada arquivo do APK: (expressão, nome do componente no inventário ou "Quil")
OWNERS = [(re.compile(p), n) for p, n in [
    (r"lib/lib(quil_llm|llama|ggml.*|quilggmlvk)\.so", "llama.cpp e ggml (modelos de linguagem)"),
    (r"lib/libquil(accel|spawn|wall|vk|python|nodeboot)\.so", "Quil"),
    (r"lib/libquilarchive\.so", "libarchive (RAR, 7z e outros; fontes em native/libarchive)"),
    (r"lib/libquilsh\.so", "mksh (shell do Android; modificado, fontes em native/shell)"),
    (r"lib/libquiltoybox\.so", "toybox (comandos do Android; modificado, fontes em native/shell)"),
    (r"lib/lib(quilexec|nexec)\.so", "Quil"),
    (r"lib/libquilvoz\.so", "eSpeak NG (voz offline; fontes em native/espeak-ng)"),
    (r"lib/libquilproot(loader|loader32)?\.so", "PRoot (modificado; fontes em native/proot)"),
    (r"lib/libquilvirgl\.so", "virglrenderer (OpenGL do Linux na GPU; modificado, fontes em native/virglrenderer)"),
    (r"lib/libquilnode\.so", "Node.js (nativo, 64 bits; compilação da Alpine)"),
    (r"lib/libnchamadas\.so", "Quil"),
    (r"lib/libnmusl\.so", "musl (biblioteca C do Node e do Linux do Quil)"),
    (r"lib/libn(ada|brotli|cares|crypto|ffi|gcc|hdr|icu|llhttp|nghttp|simd|sqlite3|ssl|stdc|z|zstd)[a-z0-9_+]*\.so", "node"),
    (r"lib/libn(sqlite30|ssl3|crypto3)\.so", "node"),
    (r"lib/lib(python3\.14|pyx_.*|quilpystd|crypto_python|ssl_python|sqlite3_python)\.so", "CPython (Python nativo, 64 bits)"),
    (r"lib/lib(xul|mozglue|moz.*|gkcodecs|lgpllibs|nss3|nssckbi|softokn3|freebl3|plugin-container|crashhelper|crashtools|EGL_angle|GLESv2_angle|clearkey)\.so", "GeckoView (motor da Mozilla)"),
    (r"lib/libonnxruntime.*\.so", "android:com.microsoft.onnxruntime:onnxruntime-android"),
    (r"lib/lib(tesseract|leptonica|jpeg|pngx)\.so", "android:cz.adaptech.tesseract4android:tesseract4android"),
    (r"lib/libsqlcipher\.so", "SQLCipher (banco cifrado, Zetetic)"),
    (r"lib/libwg-go\.so", "wireguard-go (VPN, dentro de com.wireguard.android:tunnel)"),
    (r"lib/libarcore_sdk_.*\.so", "android:com.google.ar:core"),
    (r"lib/lib(image_processing_util_jni|surface_util_jni)\.so", "android:androidx.camera:camera-core"),
    (r"lib/libandroidx\.graphics\.path\.so", "android:androidx.graphics:graphics-path"),
    (r"lib/libc\+\+_shared\.so", "libc++ do LLVM (NDK r29)"),
    (r"assets/(sdk|quil-sdk\.js|sdk-catalog\.json|nexus|porta|runtime|agent|abridor|forge|gecko|novidades\.json|skill|licencas|linux-base|dexopt)(/.*)?", "Quil"),
    (r"assets/(omni\.ja|geckoview.*|chrome.*|defaults.*|resources.*)", "GeckoView (motor da Mozilla)"),
    (r"assets/runtimes/windows/linux/novnc/.*", "noVNC (tela dos programas do Linux)"),
    (r"assets/runtimes/windows/(linux/.*|linux\.js|casca\.js|windows\.js|tela\.html)", "Quil"),
    (r"assets/runtimes/windows/wine\.zip", "Wine (dentro do Boxedwine)"),
    (r"assets/runtimes/windows/.*", "Boxedwine (programas de Windows de 16 e 32 bits)"),
    (r"assets/runtimes/dos/dos\.js", "Quil"),
    (r"assets/runtimes/dos/.*", "js-dos (DOSBox e DOSBox-X em WebAssembly)"),
    (r"assets/runtimes/abridor/dos-.*", "FreeDOS: núcleo (KERNEL.SYS)"),
    (r"assets/runtimes/abridor/.*", "Quil"),
    (r"assets/runtimes/ruffle/.*", "Ruffle (Flash em WebAssembly)"),
    (r"assets/runtimes/pyodide/.*", "Pyodide (CPython em WebAssembly)"),
    (r"assets/runtimes/three/.*", "three.js (3D, realidade aumentada)"),
    (r"assets/runtimes/typescript/.*", "TypeScript"),
    (r"assets/runtimes/react/.*", "React e ReactDOM"),
    (r"assets/linux/(aarch64|x86_64|armv7|x86)\.tar", "base"),
    (r"assets/linux/(base\.pack|vmlinuz-virt|initramfs-virt|base\.json|pacotes\.json)", "linux"),
    (r"assets/linux/(v86\.wasm|libv86\.mjs)", "v86 (emulador x86 do Linux interno)"),
    (r"assets/linux/seabios\.bin", "SeaBIOS (BIOS da máquina virtual)"),
    (r"assets/linux/vgabios\.bin", "VGABIOS (vídeo da máquina virtual)"),
    (r"assets/linux/(xterm\..*|addon-fit\.js)", "xterm.js"),
    (r"assets/linux/[a-z]+\.js", "Quil"),
    (r"assets/voz/.*", "eSpeak NG (voz offline; fontes em native/espeak-ng)"),
    (r"assets/modelos/.*", "MobileNetV2 (modelo da medição de IA, 1,0 e quantizado)"),
    (r"assets/tessdata/.*", "Dados de OCR Tesseract (por, eng)"),
]]


def licence(text):
    parts = [SPDX.get(p.strip(), p.strip()) for p in text.split(";")]
    return [{"license": {"id": p} if p in SIMPLE else {"name": p}} for p in dict.fromkeys(parts)]


def main(apk, out):
    inv = json.loads((ROOT / "app/src/main/assets/licencas/inventario.json").read_text(encoding="utf-8"))
    gradle = (ROOT / "app/build.gradle.kts").read_text(encoding="utf-8")
    version = re.search(r'versionName = "([^"]+)"', gradle).group(1)
    components, known = [], {"Quil", "node", "base", "linux"}

    def add(ref, name, ver, lic, purl=None, source=None, group=None, scope="required"):
        c = {"type": "library", "bom-ref": ref, "name": name, "version": ver, "licenses": licence(lic), "scope": scope}
        if group: c["group"] = group
        if purl: c["purl"] = purl
        if source: c["externalReferences"] = [{"type": "vcs" if "git" in source or "aports" in source else "website", "url": source}]
        components.append(c)

    for x in inv["embutidos"]:
        known.add(x["nome"]); add("embutido:" + x["nome"], x["nome"], x["versao"], x["licenca"], source=x["fonte"])
    for x in inv["android"]:
        g, a = x["nome"].split(":"); known.add("android:" + x["nome"])
        add("android:" + x["nome"], a, x["versao"], x["licenca"], f"pkg:maven/{g}/{a}@{x['versao']}", group=g)
    for key in ("linux", "base", "node"):
        for x in inv[key]:
            add(f"{key}:{x['nome']}@{x['versao']}", x["nome"], x["versao"], x["licenca"], f"pkg:apk/alpine/{x['nome']}@{x['versao']}", x["fonte"])
    for x in inv["baixados"]:
        add("baixado:" + x["nome"], x["nome"], x["versao"], x["licenca"], source=x["fonte"], scope="optional")

    owned, orphan = {}, []
    with zipfile.ZipFile(apk) as z:
        for i in z.infolist():
            path = re.sub(r"^lib/[^/]+/", "lib/", i.filename)
            if not path.startswith(("lib/", "assets/")) or i.is_dir(): continue
            who = next((n for r, n in OWNERS if r.fullmatch(path)), None)
            if who is None: orphan.append(i.filename); continue
            if who not in known: sys.exit(f"tools/sbom.py: o componente '{who}' ({i.filename}) não está no inventário de licenças")
            owned.setdefault(who, set()).add(path if path.startswith("lib/") else "/".join(path.split("/")[:4]))
    if orphan:
        sys.exit("arquivos do APK sem componente registrado:\n  " + "\n  ".join(orphan[:40]) + f"\n({len(orphan)} no total)")
    for c in components:
        files = owned.get(c["name"]) or owned.get(c["bom-ref"])
        if files: c["properties"] = [{"name": "quil:arquivos", "value": ", ".join(sorted(files)[:60])}]

    digest = hashlib.sha256(Path(apk).read_bytes()).hexdigest()
    doc = {"bomFormat": "CycloneDX", "specVersion": "1.6", "serialNumber": "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, digest)), "version": 1,
           "metadata": {"component": {"type": "application", "bom-ref": "quil", "name": "Quil Production", "version": version, "hashes": [{"alg": "SHA-256", "content": digest}]},
                        "tools": {"components": [{"type": "application", "name": "tools/sbom.py"}]}},
           "components": sorted(components, key=lambda c: c["bom-ref"]),
           "dependencies": [{"ref": "quil", "dependsOn": sorted(c["bom-ref"] for c in components)}]}
    refs = [c["bom-ref"] for c in components]
    if len(refs) != len(set(refs)): sys.exit("componentes repetidos: " + ", ".join(sorted({r for r in refs if refs.count(r) > 1})))
    Path(out).write_text(json.dumps(doc, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    print(f"{len(components)} componentes; {sum(len(v) for v in owned.values())} grupos de arquivos do APK com dono; nenhum sem dono")


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
