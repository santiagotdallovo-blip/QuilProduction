"""Compila libquilarchive.so (libarchive) e libquilvoz.so (eSpeak NG) para as quatro arquiteturas e copia para app/src/main/jniLibsKit.
Uso: python tools/quilkit/construir.py [abi ...]   (sem argumentos: as quatro, em paralelo). Precisa do NDK e do CMake do SDK."""
import concurrent.futures, os, pathlib, shutil, subprocess, sys
raiz = pathlib.Path(__file__).resolve().parents[2]
sdk = pathlib.Path(os.environ.get("ANDROID_HOME") or pathlib.Path(os.environ["LOCALAPPDATA"]) / "Android/Sdk")
ndk = sdk / "ndk/29.0.14206865"
cm = sdk / "cmake/3.31.6/bin"
saida = pathlib.Path(os.environ.get("QUIL_KIT_BUILD") or raiz / "native/quilkit/build")
def um(abi):
    b = saida / abi
    r = subprocess.run([str(cm / "cmake"), "-G", "Ninja", f"-DCMAKE_MAKE_PROGRAM={cm / 'ninja'}", f"-DCMAKE_TOOLCHAIN_FILE={ndk / 'build/cmake/android.toolchain.cmake'}", f"-DANDROID_ABI={abi}", "-DANDROID_PLATFORM=android-26", "-DANDROID_STL=c++_static",
                        "-DCMAKE_BUILD_TYPE=MinSizeRel", "-S", str(raiz / "native/quilkit"), "-B", str(b)], capture_output=True, text=True)
    if r.returncode == 0:
        alvos = ["quilarchive", "quilvoz"] + (["espeak-ng-cli"] if abi == "x86_64" else [])
        r = subprocess.run([str(cm / "cmake"), "--build", str(b), "-j", "4", "--target", *alvos], capture_output=True, text=True)
    if r.returncode: return abi, (r.stdout[-3500:] + r.stderr[-2500:])
    d = raiz / "app/src/main/jniLibsKit" / abi
    d.mkdir(parents=True, exist_ok=True)
    for n in ("libquilarchive.so", "libquilvoz.so"): shutil.copy2(b / n, d / n)
    return abi, "ok " + " ".join(f"{n.name}={n.stat().st_size}" for n in sorted(d.iterdir()))
abis = sys.argv[1:] or ["arm64-v8a", "armeabi-v7a", "x86_64", "x86"]
ruim = 0
with concurrent.futures.ThreadPoolExecutor(4) as p:
    for abi, t in p.map(um, abis):
        print(f"== {abi}: {t}"); ruim |= not t.startswith("ok")
sys.exit(ruim)
