"""Gera a quilexec.so e o quilsom para amd64 e arm64 com o clang do NDK: python tools/windows-linux/gerar.py"""
import glob
import os
import pathlib
import subprocess

here = pathlib.Path(__file__).resolve().parent
out = here.parents[1] / "app/src/main/assets/runtimes/windows/linux"
out.mkdir(parents=True, exist_ok=True)
ndk = sorted(glob.glob(os.path.expandvars(r"%LOCALAPPDATA%\Android\Sdk\ndk\*\toolchains\llvm\prebuilt\windows-x86_64\bin")))[-1]
for arch, target in (("amd64", "x86_64-linux-gnu"), ("arm64", "aarch64-linux-gnu")):
    f = out / f"quilexec-{arch}.so"
    subprocess.run([os.path.join(ndk, "clang.exe"), f"--target={target}", "-shared", "-nostdlib", "-fPIC", "-O2", "-fno-stack-protector", "-fno-builtin", "-fuse-ld=lld", "-mno-outline-atomics" if arch == "arm64" else "-mno-red-zone",
                    "-Wall", "-Wl,-soname,quilexec.so", "-Wl,--build-id=none", "-Wl,-s", "-Wl,-z,max-page-size=16384", "-o", str(f), str(here / "quilexec.c")], check=True)
    print(f.name, f.stat().st_size)
    f = out / f"quilsom-{arch}"
    subprocess.run([os.path.join(ndk, "clang.exe"), f"--target={target}", "-static", "-nostdlib", "-O2", "-fno-stack-protector", "-fno-builtin", "-fuse-ld=lld", "-Wall", "-Wl,--build-id=none", "-Wl,-s",
                    "-Wl,-z,max-page-size=16384", "-o", str(f), str(here / "quilsom.c")], check=True)
    print(f.name, f.stat().st_size)
