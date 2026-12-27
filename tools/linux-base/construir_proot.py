"""Compila o proot do Linux nativo do Quil a partir das fontes (native/proot, native/talloc) para as quatro arquiteturas.

Uso: python tools/linux-base/construir_proot.py [abi ...]        (precisa só do NDK do SDK)

Gera app/src/main/jniLibsBase/<abi>/ (o Android só instala e executa arquivos lib*.so vindos do APK):
  libquilproot.so          o executável, com o talloc dentro
  libquilprootloader.so    o carregador (estático, sem libc) que o proot põe no lugar de cada execve
  libquilprootloader32.so  o de 32 bits, nas ABIs de 64
  libquilwall.so           o guardião da barreira por app (native/quilwall, do próprio Quil; Landlock)
Nenhum binário pronto entra aqui: é o mesmo passo a passo do GNUmakefile do proot, sem precisar de make, awk nem git.
"""
import concurrent.futures, os, pathlib, re, subprocess, sys, tempfile
RAIZ = pathlib.Path(__file__).resolve().parents[2]
VERSAO = "5.1.107.105-quil"
SDK = pathlib.Path(os.environ.get("ANDROID_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
BIN = SDK / "ndk/29.0.14206865/toolchains/llvm/prebuilt" / ("windows-x86_64" if os.name == "nt" else "linux-x86_64") / "bin"
EXE = ".exe" if os.name == "nt" else ""
ALVO = {"arm64-v8a": ("aarch64-linux-android26", "armv7a-linux-androideabi26"), "x86_64": ("x86_64-linux-android26", "i686-linux-android26"),
        "armeabi-v7a": ("armv7a-linux-androideabi26", None), "x86": ("i686-linux-android26", None)}
FONTE = RAIZ / "native/proot/src"
TALLOC = RAIZ / "native/talloc"
def objetos():
    m = (FONTE / "GNUmakefile").read_text(encoding="utf-8")
    lista = re.search(r"OBJECTS \+= \\\n(.*?)\n\n", m, re.S).group(1)
    return [o.replace(".o", ".c") for o in re.findall(r"[\w/-]+\.o", lista)]
def roda(*a, entrada=None):
    r = subprocess.run([str(x) for x in a], input=entrada, capture_output=True, text=True)
    if r.returncode: raise SystemExit(" ".join(str(x) for x in a)[:400] + "\n" + r.stderr[-6000:])
    return r.stdout
def um(abi):
    alvo, alvo32 = ALVO[abi]; cc = BIN / f"clang{EXE}"
    comum = ["-O2", "-D_FILE_OFFSET_BITS=64", "-D_GNU_SOURCE", "-Wall", "-Wextra", "-Wno-unused-parameter", "-fdebug-prefix-map=" + str(RAIZ) + "=."]
    with tempfile.TemporaryDirectory(prefix="proot-") as tmp:
        t = pathlib.Path(tmp)
        (t / "build.h").write_text(f'#ifndef BUILD_H\n#define BUILD_H\n#undef VERSION\n#define VERSION "{VERSAO}"\n#define HAVE_PROCESS_VM\n#define HAVE_SECCOMP_FILTER\n#endif\n')
        (t / "loader").mkdir()
        def macros(a): return dict(re.findall(r"#define (\w+) +(.*)", roda(cc, "--target=" + a, "-E", "-dM", "-DNO_LIBC_HEADER", "-I", FONTE, FONTE / "arch.h")))
        def carregador(a, saida):
            m = macros(a); obj = []
            for f in ("loader.c", "assembly.S"):
                o = t / f"{saida}-{f}.o"; obj.append(o)
                roda(cc, "--target=" + a, *comum, "-fPIC", "-ffreestanding", "-fno-stack-protector", *m.get("LOADER_ARCH_CFLAGS", "").split(), "-I", t, "-I", FONTE, "-c", FONTE / "loader" / f, "-o", o)
            roda(cc, "--target=" + a, "-static", "-nostdlib", "-fuse-ld=lld", "-o", t / saida, *obj, f"-Wl,--build-id=none,-Ttext={m['LOADER_ADDRESS'].strip()},--rosegment,-z,noexecstack,-z,max-page-size=16384")
            return t / saida, m
        l64, m = carregador(alvo, "loader64")
        fontes = [FONTE / x for x in objetos()]
        if "HAS_POKEDATA_WORKAROUND" in m:
            sim = {n: int(v, 16) for v, n in re.findall(r"^\s*\d+: ([0-9a-f]+) .* (\w+)$", roda(BIN / f"llvm-readelf{EXE}", "-s", l64), re.M)}
            (t / "loader-info.c").write_text(f"#include <unistd.h>\nconst ssize_t offset_to_pokedata_workaround={sim['pokedata_workaround'] - sim['_start']};\n"); fontes.append(t / "loader-info.c")
        fontes.append(TALLOC / "talloc.c"); objs = []
        def compila(f):
            o = t / (re.sub(r"\W", "_", str(f.relative_to(RAIZ) if RAIZ in f.parents else f.name)) + ".o")
            # o caminho real do carregador vem de PROOT_LOADER; este nunca existe
            roda(cc, "--target=" + alvo, *comum, "-fPIE", "-include", "string.h", '-DPROOT_UNBUNDLE_LOADER="/quil"', "-I", t, "-I", FONTE, "-I", TALLOC, "-c", f, "-o", o); return o
        with concurrent.futures.ThreadPoolExecutor(3) as p: objs = list(p.map(compila, fontes))
        d = RAIZ / "app/src/main/jniLibsBase" / abi; d.mkdir(parents=True, exist_ok=True)
        final = d / "libquilproot.so"
        roda(cc, "--target=" + alvo, "-fuse-ld=lld", "-pie", "-o", final, *objs, "-Wl,--build-id=none,--rosegment,-z,noexecstack,-z,max-page-size=16384,--gc-sections")
        muro = d / "libquilwall.so"
        roda(cc, "--target=" + alvo, *comum, "-Werror", "-fPIE", "-pie", "-fuse-ld=lld", "-I", RAIZ / "app/src/main/cpp", "-o", muro, RAIZ / "native/quilwall/quilwall.c", "-Wl,--build-id=none,-z,noexecstack,-z,max-page-size=16384,--gc-sections")
        partes = [(l64, d / "libquilprootloader.so")]
        if alvo32: partes.append((carregador(alvo32, "loader32")[0], d / "libquilprootloader32.so"))
        for de, para in partes: para.write_bytes(de.read_bytes())
        for f in [final, muro] + [b for _, b in partes]: roda(BIN / f"llvm-strip{EXE}", "--strip-all", f)
        return abi, " ".join(f"{f.name}={f.stat().st_size}" for f in sorted(d.glob("libquil*.so")))
if __name__ == "__main__":
    with concurrent.futures.ThreadPoolExecutor(4) as p:
        for abi, texto in p.map(um, sys.argv[1:] or list(ALVO)): print(f"{abi}: {texto}")
