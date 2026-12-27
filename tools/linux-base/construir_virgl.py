"""Compila o servidor gráfico do Linux do Quil: virglrenderer + libepoxy (native/virglrenderer, native/libepoxy), para as quatro arquiteturas.

Uso: python tools/linux-base/construir_virgl.py [abi ...]        (precisa só do NDK do SDK e do Python)

Gera app/src/main/jniLibsBase/<abi>/libquilvirgl.so, um executável: recebe os comandos OpenGL dos programas do Linux por um soquete e os executa na GPU do aparelho
com o OpenGL ES do próprio Android. As modificações estão em native/virglrenderer/QUIL-MODIFICACOES.txt."""
import concurrent.futures, pathlib, re, subprocess, sys, tempfile
sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
from construir_proot import ALVO, BIN, EXE, RAIZ, roda
V = RAIZ / "native/virglrenderer"; E = RAIZ / "native/libepoxy"; Q = V / "quil"
def lista(arquivo, nome):
    t = (V / arquivo).read_text(encoding="utf-8"); m = re.search(re.escape(nome) + r" ?= ?(?:files\(|\[)(.*?)[\])]\n", t, re.S)
    return [V / pathlib.Path(arquivo).parent / f for f in re.findall(r"'([\w/.-]+\.c)'", m.group(1))]
FONTES = [Q / "u_format_table.c", V / "src/mesa/util/anon_file.c", V / "vtest/vtest_main.c"]
for a, n in (("src/mesa/meson.build", "files_mesa"), ("src/gallium/meson.build", "sources_libgallium"), ("src/meson.build", "\nvirgl_sources"), ("src/meson.build", "\nvrend_sources"),
             ("src/meson.build", "\nvirglrenderer_sources"), ("src/meson.build", "\nvrend_winsys_egl_sources"), ("vtest/meson.build", "vtest_sources")): FONTES += lista(a, n)
INC = [Q, V / "src", V / "src/vrend", V / "src/venus", V / "src/drm", V / "src/mesa", V / "src/mesa/compat", V / "src/mesa/pipe", V / "src/mesa/util", V / "src/gallium/include", V / "src/gallium/auxiliary", V / "src/gallium/auxiliary/util", V / "vtest", E / "include"]
def um(abi):
    alvo = ALVO[abi][0]; cc = BIN / f"clang{EXE}"; comum = ["-O2", "-DNDEBUG", "-fPIE", "-fvisibility=hidden", "-ffunction-sections", "-fdata-sections", "-fdebug-prefix-map=" + str(RAIZ) + "=."]
    with tempfile.TemporaryDirectory(prefix="virgl-") as tmp:
        t = pathlib.Path(tmp); (t / "epoxy").mkdir()
        for x in ("gl", "egl"):
            for a, d in (("--header", t / "epoxy"), ("--source", t)): roda(sys.executable, "-I", E / "src/gen_dispatch.py", a, "--no-source" if a == "--header" else "--no-header", f"--outputdir={d}", E / f"registry/{x}.xml")
        epoxy = [E / "src/dispatch_common.c", E / "src/dispatch_egl.c", t / "gl_generated_dispatch.c", t / "egl_generated_dispatch.c"]
        def compila(f):
            o = t / (re.sub(r"\W", "_", str(f.relative_to(RAIZ) if RAIZ in f.parents else f.name)) + ".o")
            extra = ["-I", Q / "epoxy-config", "-I", t, "-I", E / "include", "-I", E / "src", "-Wno-everything"] if f in epoxy else ["-std=gnu11", "-include", Q / "config.h", *[x for i in INC for x in ("-I", i)], "-I", t, "-Wno-everything", "-ferror-limit=8", "-Werror=implicit-function-declaration", "-Werror=int-conversion"]
            roda(cc, "--target=" + alvo, *comum, *extra, "-c", f, "-o", o); return o
        with concurrent.futures.ThreadPoolExecutor(3) as p: objs = list(p.map(compila, FONTES + epoxy))
        d = RAIZ / "app/src/main/jniLibsBase" / abi; d.mkdir(parents=True, exist_ok=True); final = d / "libquilvirgl.so"
        roda(cc, "--target=" + alvo, "-fuse-ld=lld", "-pie", "-o", final, *objs, "-lm", "-ldl", "-llog", "-Wl,--build-id=none,-z,noexecstack,-z,max-page-size=16384,--gc-sections")
        if "--simbolos" not in sys.argv: roda(BIN / f"llvm-strip{EXE}", "--strip-all", final)
        return abi, final.stat().st_size
if __name__ == "__main__":
    for abi in [a for a in sys.argv[1:] if a in ALVO] or list(ALVO): print(*um(abi))
