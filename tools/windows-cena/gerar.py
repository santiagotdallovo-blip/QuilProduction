"""Compila a cena de referência do Direct3D e do OpenGL: python tools/windows-cena/gerar.py <include do mingw-w64> [saída.exe]

Usa o clang, o lld e o llvm-dlltool do NDK. Os cabeçalhos vêm do pacote mingw-w64-common da Debian (só para compilar; nada deles vai no programa)."""
import glob, os, pathlib, subprocess, sys, tempfile
RAIZ = pathlib.Path(__file__).resolve().parents[2]; AQUI = pathlib.Path(__file__).resolve().parent
inc = pathlib.Path(sys.argv[1]); out = pathlib.Path(sys.argv[2]) if len(sys.argv) > 2 else RAIZ / "app/src/main/assets/runtimes/windows/linux/cena3d.exe"
ndk = sorted(glob.glob(os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\ndk\*\toolchains\llvm\prebuilt\windows-x86_64\bin")))[-1]
f = lambda n: os.path.join(ndk, n + ".exe")
DLLS = {"kernel32": "GetStdHandle ReadFile WriteFile CreateFileA CloseHandle GetCommandLineA ExitProcess GetModuleHandleA LoadLibraryA GetProcAddress QueryPerformanceCounter QueryPerformanceFrequency Sleep WideCharToMultiByte lstrcpynA lstrcatA lstrlenA CreateEventA WaitForSingleObject",
        "user32": "DefWindowProcA RegisterClassA CreateWindowExA AdjustWindowRect PeekMessageA TranslateMessage DispatchMessageA LoadCursorA GetDC", "msvcrt": "sprintf sin cos atoi strcmp"}
with tempfile.TemporaryDirectory(prefix="cena-") as tmp:
    t = pathlib.Path(tmp); libs = []
    for dll, names in DLLS.items():
        (t / f"{dll}.def").write_text(f"LIBRARY {dll}.dll\nEXPORTS\n" + "\n".join(names.split()) + "\n"); libs.append(t / f"{dll}.lib")
        subprocess.run([f("llvm-dlltool"), "-m", "i386:x86-64", "-d", t / f"{dll}.def", "-l", libs[-1]], check=True)
    subprocess.run([f("clang"), "--target=x86_64-w64-mingw32", "-c", "-O2", "-ffreestanding", "-fno-builtin", "-fno-stack-protector", "-mno-stack-arg-probe", "-nostdinc", "-isystem", inc, "-isystem", str(next(pathlib.Path(ndk).parent.glob("lib/clang/*/include"))),
                    "-Wall", "-Wno-incompatible-pointer-types", "-Wno-pragma-pack", "-Wno-unused-variable", AQUI / "cena3d.c", "-o", t / "cena3d.o"], check=True)
    out.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run([f("ld.lld"), "-flavor", "link", "/nologo", "/nodefaultlib", "/entry:start", "/subsystem:console", "/Brepro", "/stack:1048576", f"/out:{out}", t / "cena3d.o", *libs], check=True)
print(out.name, out.stat().st_size)
