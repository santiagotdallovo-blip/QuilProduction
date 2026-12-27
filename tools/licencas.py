"""Monta o inventário de licenças que o app mostra em "Sobre" (assets/licencas/inventario.json).

Uso: python tools/licencas.py
Fontes: docs/DEPENDENCIAS.md (bibliotecas Android, de tools/deps.py), assets/linux/pacotes.json (máquina virtual), tools/linux-base/pacotes.lock.json
(Linux do Quil), tools/node/pacotes.lock.json (Node) e a lista de componentes embutidos abaixo. Os textos completos ficam em assets/licencas/*.txt.
O SBOM da entrega sai daqui: python tools/sbom.py. As fontes correspondentes, de tools/fontes.py.
"""
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS = ROOT / "app/src/main/assets"
OUT = ASSETS / "licencas"
TEXTS = {"Apache-2.0": "Apache-2.0.txt", "GPL-2.0": "GPL-2.0.txt", "GPL-3.0": "GPL-3.0.txt", "LGPL-2.1": "LGPL-2.1.txt", "LGPL-3.0": "LGPL-3.0.txt", "MPL-2.0": "MPL-2.0.txt",
         "v86": "v86-BSD-2-Clause.txt", "xterm": "xterm-MIT.txt", "fit": "xterm-addon-fit-MIT.txt", "llama": "llama.cpp-MIT.txt", "sqlcipher": "SQLCipher-BSD.txt",
         "psf": "Python-PSF-2.0.txt", "sqlite": "SQLite-dominio-publico.txt", "node": "Node.js-LICENSE.txt", "cares": "c-ares-MIT.txt",
         "zlib": "zlib.txt", "jsch": "JSch-BSD.txt", "musl": "musl-COPYRIGHT.txt", "archive": "libarchive-BSD.txt", "virgl": "virglrenderer-MIT.txt", "epoxy": "libepoxy-MIT.txt",
         "lucide": "Lucide-ISC.txt", "archivo": "Archivo-OFL.txt", "pako": "pako-MIT.txt", "toybox": "toybox-0BSD.txt", "mksh": "mksh-MirOS.txt",
         "react": "React-e-Tailwind-MIT.txt", "ruffle": "Ruffle-MIT.txt", "three": "three.js-MIT.txt"}


def lock(path, arch="x86_64"):
    d = json.loads((ROOT / path).read_text(encoding="utf-8"))[arch]
    return d["pacotes"] if isinstance(d, dict) else d


def base_version(name):
    return next(p["versao"] for p in lock("tools/linux-base/pacotes.lock.json") if p["nome"] == name)


def node_version():
    return next(p["versao"] for p in lock("tools/node/pacotes.lock.json") if p["nome"] == "nodejs")


def android_version(name):
    return next(x["versao"] for x in android_libraries() if x["nome"] == name)


def android_libraries():
    text = (ROOT / "docs/DEPENDENCIAS.md").read_text(encoding="utf-8")
    rows = re.findall(r"^\| `([\w.\-]+:[\w.\-]+)` \| ([\w.\-]+) \| ([^|]+?) \|$", text, re.M)  # 3 colunas: a tabela de POMs conferidos tem 4 e não entra de novo
    return [{"nome": n, "versao": v, "licenca": lic} for n, v, lic in rows]


def alpine(path):
    """Pacotes da Alpine de todas as arquiteturas, sem repetir; "fonte" é a receita (aports) na revisão exata que os compilou."""
    seen = {}
    for arch in json.loads((ROOT / path).read_text(encoding="utf-8")):
        for p in lock(path, arch):
            seen[(p["nome"], p["versao"])] = {"nome": p["nome"], "versao": p["versao"], "licenca": p["licenca"], "origem": p["origem"],
                                              "fonte": "https://gitlab.alpinelinux.org/alpine/aports/-/commit/" + p["commit"]}
    return [seen[k] for k in sorted(seen)]


# baixados pelo aparelho quando a pessoa abre o primeiro programa de Windows de 64 bits: não vão no APK, mas a pessoa precisa saber de quem são
ON_DEMAND = [
    ("Debian trixie (raiz mínima e pacotes)", "13", "a de cada pacote (/usr/share/doc/<pacote>/copyright)", "https://deb.debian.org/debian/"),
    ("Wine (Debian, 64 bits; 32 bits só se o programa pedir)", "10.0~repack-6", "LGPL-2.1-or-later", "https://sources.debian.org/src/wine/"),
    ("DXVK (Debian)", "da Debian trixie", "Zlib", "https://sources.debian.org/src/dxvk/"),
    ("VKD3D-Proton", "3.2", "LGPL-2.1", "https://github.com/HansKristian-Work/vkd3d-proton"),
    ("Mesa (Debian)", "da Debian trixie", "MIT", "https://sources.debian.org/src/mesa/"),
    ("PulseAudio, TigerVNC, socat, zstd (Debian)", "da Debian trixie", "LGPL-2.1+, GPL-2.0+, GPL-2.0, BSD-3-Clause", "https://sources.debian.org/"),
    ("Box64 (Debian, só ARM64)", "da Debian trixie", "MIT", "https://sources.debian.org/src/box64/"),
    ("Wine Mono (programas .NET)", "9.4.0", "MIT, LGPL-2.1, MPL e outras", "https://github.com/wine-mono/wine-mono"),
]


EMBEDDED = [
    # nome, versão, licença, endereço do código-fonte, texto incluído
    ("v86 (emulador x86 do Linux interno)", "0.5.494", "BSD-2-Clause", "https://github.com/copy/v86", "v86"),
    ("SeaBIOS (BIOS da máquina virtual)", "do repositório v86 cc37f35", "LGPL-3.0", "https://git.seabios.org/seabios.git", "LGPL-3.0"),
    ("VGABIOS (vídeo da máquina virtual)", "do repositório v86 cc37f35", "LGPL-2.1", "https://git.savannah.nongnu.org/cgit/vgabios.git", "LGPL-2.1"),
    ("Linux (núcleo, pacote linux-virt do Alpine)", "ver lista do Linux", "GPL-2.0-only", "https://www.kernel.org/", "GPL-2.0"),
    ("xterm.js", "6.0.0", "MIT", "https://github.com/xtermjs/xterm.js", "xterm"),
    ("@xterm/addon-fit", "0.11.0", "MIT", "https://github.com/xtermjs/xterm.js", "fit"),
    ("Pyodide (CPython em WebAssembly)", "314.0.8", "MPL-2.0 (CPython: PSF-2.0)", "https://github.com/pyodide/pyodide", "MPL-2.0"),
    ("SQLCipher (banco cifrado, Zetetic)", "4.20.0", "BSD-3-Clause (SQLCipher Community)", "https://www.zetetic.net/sqlcipher/license/", "sqlcipher"),
    ("TypeScript", "6.0.3", "Apache-2.0", "https://github.com/microsoft/TypeScript", "Apache-2.0"),
    ("llama.cpp e ggml (modelos de linguagem)", "1.1.0", "MIT", "https://github.com/ggml-org/llama.cpp", "llama"),
    ("CPython (Python nativo, 64 bits)", "3.14.10", "PSF-2.0", "https://www.python.org/downloads/source/", "psf"),
    ("OpenSSL (dentro do Python nativo)", "3.5.9", "Apache-2.0", "https://github.com/openssl/openssl", "Apache-2.0"),
    ("SQLite (dentro do Python nativo)", "3.53.4", "domínio público", "https://sqlite.org/copyright.html", "sqlite"),
    ("Dados de OCR Tesseract (por, eng)", "tessdata_fast", "Apache-2.0", "https://github.com/tesseract-ocr/tessdata_fast", "Apache-2.0"),
    # 4.13.0: Node e Linux nativos próprios, sem nada do Termux
    ("Node.js (nativo, 64 bits; compilação da Alpine)", node_version(), "MIT (componentes: ver o texto)", "https://github.com/nodejs/node", "node"),
    ("musl (biblioteca C do Node e do Linux do Quil)", base_version("musl"), "MIT", "https://musl.libc.org/", "musl"),
    ("PRoot (modificado; fontes em native/proot)", "5.1.107.105", "GPL-2.0-or-later", "https://github.com/termux/proot", "GPL-2.0"),
    ("talloc (dentro do PRoot; fontes em native/talloc)", "2.5.0", "LGPL-3.0-or-later", "https://talloc.samba.org/", "LGPL-3.0"),
    ("virglrenderer (OpenGL do Linux na GPU; modificado, fontes em native/virglrenderer)", "1.3.0", "MIT", "https://gitlab.freedesktop.org/virgl/virglrenderer", "virgl"),
    ("libepoxy (fontes em native/libepoxy)", "1.5.10", "MIT", "https://github.com/anholt/libepoxy", "epoxy"),
    # 4.13.0: motores de programas, arquivos e voz
    ("Boxedwine (programas de Windows de 16 e 32 bits)", "26.1.1 (26R2, f64bb0b)", "GPL-2.0-or-later", "https://github.com/danoon2/Boxedwine", "GPL-2.0"),
    ("Wine (dentro do Boxedwine)", "11.0", "LGPL-2.1-or-later", "https://gitlab.winehq.org/wine/wine", "LGPL-2.1"),
    ("Tiny Core Linux (sistema de arquivos do Boxedwine)", "15", "GPL-2.0 e a de cada pacote", "http://tinycorelinux.net/15.x/x86/release/src/", "GPL-2.0"),
    ("js-dos (DOSBox e DOSBox-X em WebAssembly)", "8.5.4", "GPL-2.0", "https://github.com/caiiiycuk/js-dos", "GPL-2.0"),
    ("GeckoView (motor da Mozilla)", android_version("org.mozilla.geckoview:geckoview-omni"), "MPL-2.0", "https://hg.mozilla.org/releases/mozilla-release", "MPL-2.0"),
    ("libarchive (RAR, 7z e outros; fontes em native/libarchive)", "3.8.11", "BSD-2-Clause", "https://github.com/libarchive/libarchive", "archive"),
    ("eSpeak NG (voz offline; fontes em native/espeak-ng)", "1.52.0", "GPL-3.0-or-later", "https://github.com/espeak-ng/espeak-ng", "GPL-3.0"),
    ("mksh (shell do Android; modificado, fontes em native/shell)", "R59c, AOSP android14-release", "MirOS AND Unicode-DFS-2016", "https://android.googlesource.com/platform/external/mksh", "mksh"),
    ("toybox (comandos do Android; modificado, fontes em native/shell)", "0.8.9 (d45ee3a), AOSP android14-release", "0BSD", "https://android.googlesource.com/platform/external/toybox", "toybox"),
    ("noVNC (tela dos programas do Linux)", "1.7.0", "MPL-2.0", "https://github.com/novnc/noVNC", "MPL-2.0"),
    ("pako (dentro do noVNC)", "2.1.0", "MIT AND Zlib", "https://github.com/nodeca/pako", "pako"),
    ("MobileNetV2 (modelo da medição de IA, 1,0 e quantizado)", "ONNX Model Zoo, opset 12", "Apache-2.0", "https://github.com/onnx/models", "Apache-2.0"),
    ("Archivo (fonte da interface)", "variável", "OFL-1.1", "https://github.com/Omnibus-Type/Archivo", "archivo"),
    ("libc++ do LLVM (NDK r29)", "29.0.14206865", "Apache-2.0 WITH LLVM-exception", "https://github.com/llvm/llvm-project", "Apache-2.0"),
    ("wireguard-go (VPN, dentro de com.wireguard.android:tunnel)", "da versão 1.0.20260102", "MIT", "https://git.zx2c4.com/wireguard-go/", None),
    ("Lucide (ícones)", "1.96.0", "ISC", "https://github.com/lucide-icons/lucide", "lucide"),
    # V5 Fase 2 (4.7.0): computação na GPU
    ("shaderc + glslang + SPIRV-Tools (compilador GLSL do Vulkan, do NDK r29)", "shaderc 2022.3 ndk-r28b", "Apache-2.0 (glslang: BSD-3-Clause/MIT/Apache-2.0 por arquivo)",
     "https://github.com/google/shaderc", "Apache-2.0"),
    ("Vulkan-Headers (vulkan.hpp, no backend Vulkan do llama.cpp)", "vulkan-sdk-1.4.363.0", "Apache-2.0 OR MIT", "https://github.com/KhronosGroup/Vulkan-Headers", "Apache-2.0"),
    ("SPIRV-Headers", "vulkan-sdk-1.4.363.0", "MIT (Khronos)", "https://github.com/KhronosGroup/SPIRV-Headers", None),
    # 4.12.0: importar qualquer arquivo e sites antigos
    ("Ruffle (Flash em WebAssembly)", "0.8.0", "MIT OR Apache-2.0", "https://github.com/ruffle-rs/ruffle", "ruffle"),
    ("React e ReactDOM", "18.3.1", "MIT", "https://github.com/facebook/react", "react"),
    ("Tailwind CSS (versão do navegador)", "4.3.5", "MIT", "https://github.com/tailwindlabs/tailwindcss", "react"),
    ("three.js (3D, realidade aumentada)", "0.188.0", "MIT", "https://github.com/mrdoob/three.js", "three"),
    ("FreeDOS: núcleo (KERNEL.SYS)", "distribuição FreeDOS 1.4", "GPL-2.0-or-later", "https://github.com/FDOS/kernel", "GPL-2.0"),
    ("FreeDOS: FreeCOM (COMMAND.COM)", "distribuição FreeDOS 1.4", "GPL-2.0-or-later", "https://github.com/FDOS/freecom", "GPL-2.0"),
    ("FreeDOS: utilitários (FDAPM, MEM, MORE, XCOPY, ATTRIB)", "distribuição FreeDOS 1.4", "GPL-2.0-or-later",
     "https://www.ibiblio.org/pub/micro/pc-stuff/freedos/files/distributions/1.4/", "GPL-2.0"),
    ("OpenCL-Headers (só cabeçalhos; o driver é do fabricante)", "v2026.05.29", "Apache-2.0", "https://github.com/KhronosGroup/OpenCL-Headers", "Apache-2.0"),
]


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    missing = [f for f in set(TEXTS.values()) if not (OUT / f).is_file()]
    if missing:
        raise SystemExit("faltam textos de licença em assets/licencas: " + ", ".join(sorted(missing)))
    linux = json.loads((ASSETS / "linux/pacotes.json").read_text(encoding="utf-8"))
    base, node = alpine("tools/linux-base/pacotes.lock.json"), alpine("tools/node/pacotes.lock.json")
    inventory = {
        "embutidos": [{"nome": n, "versao": v, "licenca": lic, "fonte": src, "texto": TEXTS[t] if t else None}
                      for n, v, lic, src, t in EMBEDDED],
        "android": android_libraries(),
        "linux": linux,
        "base": base,
        "node": node,
        "baixados": [{"nome": n, "versao": v, "licenca": lic, "fonte": src} for n, v, lic, src in ON_DEMAND],
        "textos": [{"nome": k.replace("v86", "BSD-2-Clause (v86)").replace("xterm", "MIT (xterm.js)").replace("fit", "MIT (addon-fit)").replace("llama", "MIT (llama.cpp)").replace("sqlcipher", "BSD (SQLCipher)").replace("react", "MIT (React, Tailwind)").replace("ruffle", "MIT (Ruffle)").replace("three", "MIT (three.js)").replace("musl", "MIT (musl)").replace("archivo", "OFL-1.1 (Archivo)").replace("archive", "BSD-2-Clause (libarchive)").replace("virgl", "MIT (virglrenderer)").replace("epoxy", "MIT (libepoxy)").replace("lucide", "ISC (Lucide)").replace("pako", "MIT (pako)"), "arquivo": f}
                   for k, f in TEXTS.items()],
    }
    (OUT / "inventario.json").write_text(json.dumps(inventory, ensure_ascii=False, separators=(",", ":")), encoding="utf-8", newline="\n")
    print(f"{len(inventory['embutidos'])} embutidos, {len(inventory['android'])} bibliotecas Android, {len(linux)} pacotes da máquina virtual, {len(base)} do Linux do Quil, {len(node)} do Node")


if __name__ == "__main__":
    main()
