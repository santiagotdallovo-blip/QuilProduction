"""Fontes correspondentes dos componentes GPL, LGPL e MPL que vão compilados no APK (AD-07).

Uso: python -I tools/fontes.py <pasta de saída>      (rodar de novo só baixa o que falta)
Quem recebe o APK recebe junto como refazer cada peça livre, sem depender de os servidores de hoje continuarem no ar:
  alpine/<pacote>-<revisão>/   a receita oficial (aports, com os patches) na revisão exata que compilou o pacote e cada fonte que ela cita, conferida pelo
                               SHA-512 da própria receita. Vale para o Linux do Quil, a máquina virtual e o Node.
  outros/                      Boxedwine, Wine, js-dos, FreeDOS e o sistema de arquivos do Tiny Core que o Boxedwine traz, com as bibliotecas LGPL que ele inclui.
As fontes que o Quil modificou (PRoot, talloc, virglrenderer, libepoxy, libarchive, eSpeak NG, mksh e toybox) já estão em native/ do código-fonte do app.
Nada do que é baixado roda aqui: os arquivos só são gravados e conferidos.
"""
import concurrent.futures
import hashlib
import io
import json
import re
import sys
import tarfile
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
COPYLEFT = re.compile(r"GPL|MPL|EPL|CDDL|custom", re.I)
APORTS = "https://gitlab.alpinelinux.org/alpine/aports/-/archive/{c}/a.tar.gz?path={r}/{o}"
DIST = "https://distfiles.alpinelinux.org/distfiles/{b}/{f}"
TC = "http://tinycorelinux.net/15.x/x86/"
OLD = "http://tinycorelinux.net/{v}.x/x86/tcz/src/{p}"  # alguns pacotes do Tiny Core 15 foram compilados em edições anteriores
GST = "https://gstreamer.freedesktop.org/src/{n}/{n}-1.16.2.tar.xz"
GNU = "https://ftp.gnu.org/gnu/"
OTHERS = {
    "boxedwine": [("Boxedwine-f64bb0bc.tar.gz", "https://codeload.github.com/danoon2/Boxedwine/tar.gz/f64bb0bcf24df3cba50a2fce06ee60f9c9631622")],
    "wine": [("wine-11.0.tar.xz", "https://dl.winehq.org/wine/source/11.0/wine-11.0.tar.xz")],
    "js-dos": [("js-dos-8.5.4.tar.gz", "https://codeload.github.com/caiiiycuk/js-dos/tar.gz/refs/tags/v8.5.4")],
    "tinycore": [(f, TC + "release/src/" + p + f) for p, f in [
        ("busybox/", "busybox-1.36.1.tar.bz2"), ("busybox/", "busybox-1.36.1_config_nosuid"), ("busybox/", "busybox-1.36.1_config_suid"), ("busybox/", "compile_busybox"),
        ("busybox/", "busybox-1.27.1-wget-make-default-timeout-configurable.patch"), ("busybox/", "busybox-1.29.3_root_path.patch"), ("busybox/", "busybox-1.33.0_modprobe.patch"),
        ("busybox/", "busybox-1.33.0_tc_depmod.patch"), ("toolchain/", "compile_tc15_x86"), ("toolchain/", "glibc-2.38.tar.xz"), ("toolchain/", "glibc-2.38-fhs-1.patch"),
        ("toolchain/", "glibc-2.38-upstream_fixes-3.patch"), ("toolchain/", "e2fsprogs-1.47.0.tar.gz"), ("toolchain/", "util-linux-2.39.2.tar.xz"), ("toolchain/", "gcc-13.2.0.tar.xz"),
        ("toolchain/", "gmp-6.3.0.tar.xz"), ("kernel/", "linux-6.6.8-patched.txz"), ("kernel/", "config-6.6.8-tinycore")]],
    "freedos": [(n + ".zip", "https://www.ibiblio.org/pub/micro/pc-stuff/freedos/files/repositories/1.4/base/" + n + ".zip") for n in ("kernel", "freecom", "fdapm", "mem", "more", "xcopy", "attrib")],
    # bibliotecas LGPL/GPL que vêm dentro do sistema de arquivos do Boxedwine; a versão é a escrita no próprio arquivo .so (ou a do seu número)
    "boxedwine-bibliotecas": [(u.rsplit("/", 1)[1], u) for u in [
        "https://ffmpeg.org/releases/ffmpeg-4.4.6.tar.xz", *[GST.format(n=n) for n in ("gstreamer", "gst-plugins-base", "gst-plugins-good", "gst-libav")],
        TC + "tcz/src/glib2/glib-2.78.4.tar.xz", TC + "tcz/src/glib2/glib-skip_warnings-1.patch", TC + "tcz/src/glib2/compile_glib2",
        TC + "tcz/src/alsa/alsa-lib-1.2.11.tar.bz2", TC + "tcz/src/alsa/alsa-lib-1.1.3_gid.patch", TC + "tcz/src/alsa/compile_alsa-lib",
        "https://www.gnupg.org/ftp/gcrypt/gnutls/v3.6/gnutls-3.6.12.tar.xz", GNU + "nettle/nettle-3.4.1.tar.gz", GNU + "libunistring/libunistring-0.9.10.tar.xz",
        GNU + "libtasn1/libtasn1-4.13.tar.gz", GNU + "libtool/libtool-2.4.6.tar.xz", OLD.format(v=10, p="libidn2/libidn2-2.0.4.tar.lz"), OLD.format(v=10, p="libidn2/compile_libidn2"),
        OLD.format(v=10, p="lzo/lzo-2.10.tar.gz"), OLD.format(v=10, p="lzo/compile_lzo"), OLD.format(v=14, p="mpg123/mpg123-1.31.3.tar.bz2"), OLD.format(v=14, p="mpg123/build-mpg123.sh"),
        OLD.format(v=12, p="udev/udev-174.tar.xz"), OLD.format(v=12, p="udev/compile_udev"), "https://download.savannah.nongnu.org/releases/acl/acl-2.2.53.tar.gz",
        "https://download.savannah.nongnu.org/releases/attr/attr-2.4.48.tar.gz", "https://downloads.sourceforge.net/linux-diag/sysfsutils-2.1.0.tar.gz"]],
}


def get(url, limit=400 << 20):
    req = urllib.request.Request(url, headers={"User-Agent": "fontes-correspondentes"})
    with urllib.request.urlopen(req, timeout=120) as r:
        data = r.read(limit + 1)
    if len(data) > limit: raise ValueError("maior que o limite: " + url)
    return data


def fetch(url, tries=3):
    for n in range(tries):
        try: return get(url)
        except urllib.error.HTTPError as e:
            if e.code == 404 or n == tries - 1: raise
        except (OSError, ValueError):
            if n == tries - 1: raise


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(data)


def safe(name):
    if not re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9._+~@%-]*", name): raise ValueError("nome de arquivo inesperado: " + name)
    return name


def alpine(out, origin, commit):
    """Grava a receita e as fontes de um pacote. Devolve [(arquivo, bytes, sha256)]."""
    folder = out / "alpine" / f"{safe(origin)}-{commit[:12]}"
    recipe = None
    for repo in ("main", "community"):
        try: data = fetch(APORTS.format(c=commit, r=repo, o=origin))
        except urllib.error.HTTPError: continue
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as t:
            files = {m.name.split("/")[-1]: t.extractfile(m).read() for m in t.getmembers() if m.isfile()}
        if "APKBUILD" in files: recipe = files; break
    if recipe is None: raise LookupError("a receita não foi encontrada")
    done = []
    for name, data in recipe.items():
        write(folder / "receita" / safe(name), data)
    sums = re.search(r'sha512sums="([^"]*)"', recipe["APKBUILD"].decode("utf-8", "replace"))
    for line in (sums.group(1).strip().splitlines() if sums else []):
        want, name = line.split()
        if name in recipe:
            if hashlib.sha512(recipe[name]).hexdigest() != want: raise ValueError(f"{name} da receita não confere")
            continue
        if (folder / safe(name)).is_file() and hashlib.sha512((folder / name).read_bytes()).hexdigest() == want:
            data = (folder / name).read_bytes(); done.append((f"{folder.relative_to(out).as_posix()}/{name}", len(data), hashlib.sha256(data).hexdigest())); continue
        for branch in ("v3.25", "v3.24", "edge", "v3.23"):
            try: data = fetch(DIST.format(b=branch, f=urllib.request.quote(safe(name)))); break
            except urllib.error.HTTPError: continue
        else: raise LookupError(f"{name} não está no arquivo da Alpine")
        if hashlib.sha512(data).hexdigest() != want: raise ValueError(f"{name} não confere com o SHA-512 da receita")
        write(folder / name, data); done.append((f"{folder.relative_to(out).as_posix()}/{name}", len(data), hashlib.sha256(data).hexdigest()))
    return done


def main():
    out = Path(sys.argv[1])
    inv = json.loads((ROOT / "app/src/main/assets/licencas/inventario.json").read_text(encoding="utf-8"))
    jobs = {}
    for key in ("base", "linux", "node"):
        for p in inv[key]:
            if COPYLEFT.search(p["licenca"]): jobs.setdefault(("alpine", p["origem"], p["fonte"].rsplit("/", 1)[1]), set()).add(f"{p['nome']} {p['versao']} ({p['licenca']})")
    for group, files in OTHERS.items():
        for name, url in files: jobs[("outros", group, name, url)] = {group}

    def run(job):
        if job[0] == "alpine": return alpine(out, job[1], job[2])
        rel = f"outros/{job[1]}/{job[2]}"; data = (out / rel).read_bytes() if (out / rel).is_file() else fetch(job[3]); write(out / rel, data)
        return [(rel, len(data), hashlib.sha256(data).hexdigest())]

    rows, failures = [], []
    with concurrent.futures.ThreadPoolExecutor(6) as pool:
        running = {pool.submit(run, j): j for j in jobs}
        for f in concurrent.futures.as_completed(running):
            j = running[f]
            try: rows += f.result(); print("ok", j[1], flush=True)
            except Exception as e: failures.append((j, e)); print("FALTA", j[1], j[2], type(e).__name__, e, flush=True)
    rows.sort()
    text = ["Fontes correspondentes dos componentes livres do Quil Production", "", "tamanho  sha256  arquivo", *[f"{b}  {h}  {n}" for n, b, h in rows], "",
            "Pacotes da Alpine e a receita que os compilou:", *sorted(f"  {'; '.join(sorted(v))} -> alpine/{k[1]}-{k[2][:12]}" for k, v in jobs.items() if k[0] == "alpine"), ""]
    if failures: text += ["Não baixados nesta rodada:", *[f"  {j[1]} {j[2]}: {e}" for j, e in failures], ""]
    write(out / "RELACAO.txt", "\n".join(text).encode("utf-8"))
    print(f"{len(rows)} arquivos, {sum(b for _, b, _ in rows) / 1048576:.0f} MB; faltaram {len(failures)}")
    sys.exit(1 if failures else 0)


if __name__ == "__main__":
    main()
