"""Monta à mão um módulo WebAssembly WASI para testar o runtime isolado do Quil (sem compilador).

O programa: lê o stdin; escreve "ola: " + stdin no stdout; cria saida.txt com o stdin; lê entrada.txt e escreve no
stdout; termina com proc_exit(3). Uso: python tools/wasi_minimo.py   (imprime base64)
"""
import base64

I32, I64 = 0x7F, 0x7E


def u(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        out.append(b | (0x80 if n else 0))
        if not n:
            return bytes(out)


def s(n):
    out = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        done = (n == 0 and not b & 0x40) or (n == -1 and b & 0x40)
        out.append(b | (0 if done else 0x80))
        if done:
            return bytes(out)


def vec(items):
    return u(len(items)) + b"".join(items)


def name(text):
    return u(len(text.encode())) + text.encode()


def section(i, body):
    return bytes([i]) + u(len(body)) + body


def ftype(params, results):
    return b"\x60" + vec([bytes([p]) for p in params]) + vec([bytes([r]) for r in results])


def const(v):
    return b"\x41" + s(v)


def const64(v):
    return b"\x42" + s(v)


def store(addr, value_code):
    return const(addr) + value_code + b"\x36\x02\x00"


def load(addr):
    return const(addr) + b"\x28\x02\x00"


def call(i, *args):
    return b"".join(args) + b"\x10" + u(i)


def module():
    types = [
        ftype([I32] * 4, [I32]),                                    # 0: fd_read / fd_write
        ftype([I32, I32, I32, I32, I32, I64, I64, I32, I32], [I32]),  # 1: path_open
        ftype([I32], [I32]),                                        # 2: fd_close
        ftype([I32], []),                                           # 3: proc_exit
        ftype([], []),                                              # 4: _start
    ]
    wasi = "wasi_snapshot_preview1"
    imports = [name(wasi) + name(n) + b"\x00" + u(t) for n, t in
               (("fd_read", 0), ("fd_write", 0), ("path_open", 1), ("fd_close", 2), ("proc_exit", 3))]
    FD_READ, FD_WRITE, PATH_OPEN, FD_CLOSE, PROC_EXIT = range(5)
    drop = b"\x1a"
    body = b"".join([
        store(500, const(256)), store(504, const(200)),
        call(FD_READ, const(0), const(500), const(1), const(600)), drop,
        store(508, const(16)), store(512, const(5)), store(516, const(256)), store(520, load(600)),
        call(FD_WRITE, const(1), const(508), const(2), const(608)), drop,
        call(PATH_OPEN, const(3), const(0), const(32), const(9), const(1), const64(-1), const64(-1), const(0), const(604)), drop,
        call(FD_WRITE, load(604), const(516), const(1), const(608)), drop,
        call(FD_CLOSE, load(604)), drop,
        call(PATH_OPEN, const(3), const(0), const(48), const(11), const(0), const64(-1), const64(-1), const(0), const(604)), drop,
        store(524, const(700)), store(528, const(200)),
        call(FD_READ, load(604), const(524), const(1), const(612)), drop,
        store(532, const(700)), store(536, load(612)),
        call(FD_WRITE, const(1), const(532), const(1), const(608)), drop,
        call(PROC_EXIT, const(3)),
        b"\x0b",
    ])
    func_body = vec([]) + body
    data = [b"\x00" + const(addr) + b"\x0b" + name(text) for addr, text in ((16, "ola: "), (32, "saida.txt"), (48, "entrada.txt"))]
    return b"\x00asm\x01\x00\x00\x00" + b"".join([
        section(1, vec(types)),
        section(2, vec(imports)),
        section(3, vec([u(4)])),
        section(5, vec([b"\x00" + u(1)])),
        section(7, vec([name("memory") + b"\x02\x00", name("_start") + b"\x00" + u(5)])),
        section(10, vec([u(len(func_body)) + func_body])),
        section(11, vec(data)),
    ])


if __name__ == "__main__":
    print(base64.b64encode(module()).decode())
