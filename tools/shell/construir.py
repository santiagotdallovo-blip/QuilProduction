"""Compila o shell do Android (mksh -> libquilsh.so) e o toybox (libquiltoybox.so) de native/shell para as quatro arquiteturas e copia para
app/src/main/jniLibsKit. Para Node e Python
(64 bits) compila também native/shell/gancho.c: libquilexec.so (bionic) e libnexec.so (musl, ao lado do Node). Só entram em uso onde o Android nega o shell do sistema a processos isolados (Android 14); ver native/shell/quil.h.
Uso: python tools/shell/construir.py [abi ...]   (sem argumentos: as quatro). Precisa do NDK do SDK. As listas de arquivos e opções vêm dos Android.bp do AOSP."""
import concurrent.futures, os, pathlib, re, subprocess, sys, tempfile
raiz = pathlib.Path(__file__).resolve().parents[2]
sdk = pathlib.Path(os.environ.get("ANDROID_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
bin_ = sdk / "ndk/29.0.14206865/toolchains/llvm/prebuilt/windows-x86_64/bin"
fonte = raiz / "native/shell"
API = 30  # os programas só rodam do Android 14 em diante; 30 basta para o que eles chamam
ALVO = {"arm64-v8a": "aarch64-linux-android", "armeabi-v7a": "armv7a-linux-androideabi", "x86_64": "x86_64-linux-android", "x86": "i686-linux-android"}
FORA = {"getenforce", "load_policy", "restorecon", "runcon", "setenforce", "chcon"}  # precisam da libselinux


def sem_comentario(t):
    return re.sub(r"(?m)//.*$", "", re.sub(r"/\*.*?\*/", "", t, flags=re.S))


def lista(t, nome):
    m = re.search(nome + r"\s*[:=]\s*\[(.*?)\n\s*\]", t, re.S)
    return [x.replace('\\"', '"') for x in re.findall(r'"((?:[^"\\]|\\.)*)"', m[1])]


mk = sem_comentario((fonte / "mksh/Android.bp").read_text(encoding="utf-8"))
tb = sem_comentario((fonte / "toybox/Android.bp").read_text(encoding="utf-8"))
mk_src = [fonte / "mksh" / s for s in lista(mk, "srcs")]
mk_flags = [f for f in lista(mk, "cflags") if f != "-Werror"]
tb_src = [fonte / "toybox" / s for n in ("all_srcs", "linux_srcs", "device_srcs") for s in lista(tb, n) if pathlib.PurePath(s).stem not in FORA]
tb_flags = [f for f in lista(tb, "cflags") if f != "-Werror" and "VENDOR" not in f] + ['-DTOYBOX_VENDOR="-quil"']


def um(abi):
    cc = [str(bin_ / "clang.exe"), f"--target={ALVO[abi]}{API}"]
    # -fPIE/-pie: o Android só roda executável independente de posição; páginas de 16 KB também em 64 bits
    comum = ["-Os", "-fPIE", "-ffunction-sections", "-fdata-sections", "-fstack-protector-strong", "-D_FORTIFY_SOURCE=2", "-w", f"-I{fonte}"]
    liga = ["-pie", "-Wl,--gc-sections", "-Wl,-z,max-page-size=16384", "-Wl,-z,relro,-z,now", "-Wl,--build-id=none", "-s"]
    d = raiz / "app/src/main/jniLibsKit" / abi
    d.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        for so, src, flags, inc, libs in (
            ("libquilsh.so", mk_src + [fonte / "quil.c"], mk_flags, [f"-I{fonte / 'mksh/src'}", f"-I{fonte / 'toybox'}"], []),
            ("libquiltoybox.so", tb_src + [fonte / "quil.c"], tb_flags, [f"-I{fonte / 'toybox'}"], ["-lz", "-llog", "-lm"]),
        ):
            objs = []
            for i, s in enumerate(src):
                o = pathlib.Path(tmp) / f"{so}-{i}.o"
                r = subprocess.run(cc + comum + flags + inc + ["-c", str(s), "-o", str(o)], capture_output=True, text=True)
                if r.returncode:
                    return abi, f"{s.name}: {r.stderr[-1800:]}"
                objs.append(str(o))
            resp = pathlib.Path(tmp) / "liga.txt"
            resp.write_text("\n".join('"' + o.replace("\\", "/") + '"' for o in objs), encoding="utf-8")
            r = subprocess.run(cc + liga + [f"@{resp}", *libs, "-o", str(d / so)], capture_output=True, text=True)
            if r.returncode:
                return abi, r.stderr[-3000:]
    feitos = [d / "libquilsh.so", d / "libquiltoybox.so"]
    if abi in ("arm64-v8a", "x86_64"):
        src = [str(fonte / "gancho.c"), str(fonte / "quil.c")]
        base = ["-Os", "-fPIC", "-shared", "-fvisibility=hidden", "-Wall", "-Wextra", f"-I{fonte}", f"-I{fonte / 'toybox'}", "-Wl,-z,max-page-size=16384", "-Wl,--build-id=none", "-s"]
        musl = raiz / "app/src/main/jniLibsNode" / abi / "libnexec.so"
        for destino, extra in ((d / "libquilexec.so", ["-Wl,-soname,libquilexec.so"]),
                               (musl, ["-DQUIL_MUSL", "-nostdlib", "-fno-builtin", "-fno-stack-protector", "-Wl,-z,undefs", "-Wl,-soname,libnexec.so"])):
            # API 26: da 30 em diante o NDK grava as relocações num formato do Android que a musl não lê
            r = subprocess.run([cc[0], f"--target={ALVO[abi]}26"] + base + extra + src + ["-o", str(destino)], capture_output=True, text=True)
            if r.returncode or r.stderr.strip():
                return abi, r.stderr[-3000:]
            feitos.append(destino)
    return abi, "ok " + " ".join(f"{n.name}={n.stat().st_size}" for n in feitos)


ruim = 0
with concurrent.futures.ThreadPoolExecutor(2) as p:
    for abi, t in p.map(um, sys.argv[1:] or list(ALVO)):
        print(f"== {abi}: {t}")
        ruim |= not t.startswith("ok")
sys.exit(ruim)
