"""Gera os programas de Windows usados nos testes (nenhum binário de terceiros): python tools/windows-teste/gerar.py <pasta-de-saída>.
Usa o clang, o lld e o llvm-dlltool do NDK. O programa .NET usa o csc que vem no Windows."""
import glob
import os
import pathlib
import re
import subprocess
import sys

here = pathlib.Path(__file__).resolve().parent
out = pathlib.Path(sys.argv[1]).resolve()
out.mkdir(parents=True, exist_ok=True)
ndk = sorted(glob.glob(os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\ndk\*\toolchains\llvm\prebuilt\windows-x86_64\bin")))[-1]
tool = lambda n: os.path.join(ndk, n + ".exe")
run = lambda *a: subprocess.run([str(x) for x in a], check=True)
DLLS = {"kernel32": "GetStdHandle:4 WriteFile:20 ReadFile:20 CreateFileA:28 CloseHandle:4 GetCurrentDirectoryA:8 GetCommandLineA:0 ExitProcess:4 GetModuleHandleA:4",
        "user32": "BeginPaint:8 EndPaint:8 FillRect:12 InvalidateRect:12 SetFocus:4 PostQuitMessage:4 DefWindowProcA:16 LoadCursorA:8 RegisterClassA:4 CreateWindowExA:48 GetMessageA:16 TranslateMessage:4 DispatchMessageA:4",
        "gdi32": "CreateSolidBrush:4 DeleteObject:4 TextOutA:20"}
tmp = out / "tmp"
tmp.mkdir(exist_ok=True)
for bits, target, machine in ((32, "i686-pc-windows-msvc", "i386"), (64, "x86_64-pc-windows-msvc", "i386:x86-64")):
    libs = []
    for dll, names in DLLS.items():
        d = tmp / f"{dll}{bits}.def"
        d.write_text(f"LIBRARY {dll}.dll\nEXPORTS\n" + "\n".join(n.split(":")[0] + ("@" + n.split(":")[1] if bits == 32 else "") for n in names.split()) + "\n")
        libs.append(tmp / f"{dll}{bits}.lib")
        run(tool("llvm-dlltool"), "-m", machine, "-d", d, "-l", libs[-1], *(["-k"] if bits == 32 else []))
    for src, sub in (("ola", "console"), ("janela", "windows")):
        obj = tmp / f"{src}{bits}.obj"
        run(tool("clang"), f"--target={target}", "-c", "-Os", "-ffreestanding", "-fno-stack-protector", "-mno-stack-arg-probe", "-I", here / "fontes", here / "fontes" / f"{src}.c", "-o", obj)
        run(tool("ld.lld"), "-flavor", "link", "/nologo", "/nodefaultlib", "/entry:start", f"/subsystem:{sub},5.1" if bits == 32 else f"/subsystem:{sub}", "/safeseh:no", "/Brepro", f"/out:{out / f'{src}{bits}.exe'}", obj, *libs)
csc = pathlib.Path(r"C:\Windows\Microsoft.NET\Framework\v4.0.30319\csc.exe")
if csc.is_file():
    run(csc, "/nologo", "/optimize+", f"/out:{out / 'ola-net.exe'}", here / "fontes" / "ola.cs")
# instalador MSI de 64 bits (Python até o 3.12, que traz a msilib): põe a janela64.exe em C:\\Program Files\\Quil Teste e um atalho no menu Iniciar
try:
    import msilib
    from msilib import schema, sequence
    alvo = out / "instala64.msi"
    alvo.unlink(missing_ok=True)
    db = msilib.init_database(str(alvo), schema, "Quil Teste", "{8B0A5B0E-6B0C-4B52-9B1B-51E0C7D5A064}", "1.0.0", "Quil")
    msilib.add_tables(db, sequence)
    si = db.GetSummaryInformation(20)
    si.SetProperty(msilib.PID_TEMPLATE, "x64;1033")
    si.SetProperty(msilib.PID_PAGECOUNT, 200)
    si.Persist()
    cab = msilib.CAB("arquivos")
    raiz = msilib.Directory(db, cab, None, str(out), "TARGETDIR", "SourceDir")
    pf = msilib.Directory(db, cab, raiz, ".", "ProgramFiles64Folder", ".")
    pasta = msilib.Directory(db, cab, pf, ".", "INSTALLDIR", "QUILTE~1|Quil Teste")
    menu = msilib.Directory(db, cab, raiz, ".", "ProgramMenuFolder", ".")
    f = msilib.Feature(db, "Tudo", "Tudo", "Tudo", 1, directory="INSTALLDIR")
    f.set_current()
    pasta.start_component("Programa", f, 256, keyfile="janela64.exe")  # 256 = componente de 64 bits
    arq = pasta.add_file("janela64.exe")
    msilib.add_data(db, "Shortcut", [("Atalho", "ProgramMenuFolder", "Janela|Janela do Quil", "Programa", f"[#{arq}]", None, None, None, None, None, None, "INSTALLDIR")])
    cab.commit(db)
    db.Commit()
    del db, si
except ImportError:
    print("sem msilib: o instala64.msi não foi gerado (use o Python 3.12)")
for f in tmp.iterdir():
    f.unlink()
tmp.rmdir()
for f in sorted([*out.glob("*.exe"), *out.glob("*.msi")]):
    print(f.name, f.stat().st_size)
