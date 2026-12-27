# Executor de ferramentas do Nexus (V5 F02) para o Python nativo.
# Roda DENTRO do processo isolado: sem rede, sem disco gravável e sem nada do Quil. Tudo o que a ferramenta recebe ou faz passa
# pela ponte (quil.call), e o Quil confere permissões, prazo e revogação a cada pedido. Este arquivo não decide nada.
#
# A ferramenta é um módulo que define a função `handler` do contrato:  def handler(input, ctx) -> JSON   (ou só `input`)
#   ctx.call                        {id, tool, version, consumer: {name}}
#   ctx.progress(fraction, text)    avisa o chamador (fraction de 0 a 1)
#   ctx.file(handle)                arquivo emprestado NESTA chamada: .name .size .mime .read(offset, length) .read_all()
#   ctx.ocr(handle_ou_caminho, lang="por", psm=None, words=False)
#   ctx.invoke(tool, input, provider=None, files=None)   chama a ferramenta de OUTRO app (exige a permissão nexus)
import inspect
import json
import re
import sys

import quil

_CHUNK = 512 * 1024


class _Arquivo:
    def __init__(self, handle):
        self._handle = handle
        info = quil.call("file.info", {"handle": handle})[0]
        self.name = info["name"]
        self.size = info["size"]
        self.mime = info["mime"]

    def read(self, offset=0, length=_CHUNK):
        return quil.call("file.read", {"handle": self._handle, "offset": offset, "length": min(length, _CHUNK)})[1]

    def read_all(self):
        partes = []
        off = 0
        while off < self.size:
            b = self.read(off, _CHUNK)
            if not b:
                break
            partes.append(b)
            off += len(b)
        return b"".join(partes)


class _Ctx:
    def __init__(self, call):
        self.call = call
        self.quil = quil

    def progress(self, fraction, text=""):
        try:
            f = min(1.0, max(0.0, float(fraction)))
        except (TypeError, ValueError):
            f = 0.0
        quil.call("tool.progress", {"fraction": f, "text": str(text)[:200]})

    def file(self, handle):
        return _Arquivo(handle)

    def ocr(self, source, lang="por", psm=None, words=False):
        p = {"lang": lang, "psm": psm, "words": bool(words)}
        if re.fullmatch(r"nxh_[0-9a-f]+", str(source)):
            p["handle"] = str(source)
        else:
            p["path"] = str(source)
        return quil.call("ocr.recognize", p)[0]

    def invoke(self, tool, input=None, provider=None, files=None, timeout_ms=None):
        p = {"tool": str(tool), "input": {} if input is None else input, "provider": provider, "files": files, "timeoutMs": timeout_ms}
        return quil.call("nexus.invoke", p)[0]


def _main():
    meta, source = quil.call("tool.source")
    entrada = json.loads(quil.call("tool.input")[1].decode("utf-8"))
    ns = {"__name__": "quil_tool", "__file__": "tool.py"}
    exec(compile(source.decode("utf-8"), "tool.py", "exec"), ns)
    fn = ns.get(meta["handler"])
    if not callable(fn):
        raise RuntimeError("o módulo não define a função «%s»" % meta["handler"])
    ctx = _Ctx(meta.get("call") or {})
    try:
        params = inspect.signature(fn).parameters.values()
        wants_ctx = any(p.kind == p.VAR_POSITIONAL for p in params) or len([p for p in params if p.kind in (p.POSITIONAL_ONLY, p.POSITIONAL_OR_KEYWORD)]) >= 2
    except (TypeError, ValueError):
        wants_ctx = True
    out = fn(entrada, ctx) if wants_ctx else fn(entrada)
    if inspect.iscoroutine(out):
        import asyncio
        out = asyncio.run(out)
    quil.call("tool.result", {}, json.dumps(None if out is None else out, ensure_ascii=False).encode("utf-8"))


try:
    _main()
except BaseException as e:  # noqa: BLE001 - qualquer falha da ferramenta vira um erro claro para o chamador
    codigo = getattr(e, "code", "")
    try:
        quil.call("tool.error", {"code": codigo if isinstance(codigo, str) and re.fullmatch(r"[A-Za-z0-9_.-]{1,40}", codigo) else "", "message": ("%s" % e)[:1000]})
    except BaseException:  # noqa: BLE001 - a ponte já foi fechada (chamada cancelada)
        pass
    sys.exit(1)
