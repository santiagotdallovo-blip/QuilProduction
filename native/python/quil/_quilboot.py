"""Quil: roda o código do app como __main__.

O código chega por um descritor próprio (QUIL_CODE_FD), não pela linha de comando: no Android, processos isolados
enxergam a linha de comando uns dos outros.
"""
import json
import linecache
import os
import sys
import traceback

NOME = "<quil>"


def run():
    fd = int(os.environ.pop("QUIL_CODE_FD", "-1"))
    if fd < 0:
        sys.exit("Quil: código ausente")
    with open(fd, "rb", closefd=True) as f:
        codigo = f.read().decode("utf-8")
    sys.argv = [NOME] + [str(a) for a in json.loads(os.environ.pop("QUIL_ARGS", "[]"))]
    linecache.cache[NOME] = (len(codigo), None, codigo.splitlines(True), NOME)
    principal = sys.modules["__main__"].__dict__
    for chave in [k for k in principal if k not in ("__builtins__", "__name__", "__doc__")]:
        del principal[chave]
    principal["__file__"] = NOME
    try:
        exec(compile(codigo, NOME, "exec"), principal)
    except SystemExit:
        raise
    except BaseException as e:
        # o traceback começa no código do app (sem as linhas deste inicializador)
        tb = e.__traceback__
        while tb is not None and tb.tb_frame.f_code.co_filename != NOME:
            tb = tb.tb_next
        traceback.print_exception(type(e), e, tb)
        sys.stderr.flush()
        sys.exit(1)
