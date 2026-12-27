"""Ponte do Python nativo com o Quil.

O Python roda num processo isolado do Android: sem rede, sem arquivos graváveis e sem acesso a nada do Quil. Os
arquivos do app e a internet passam por aqui; o Quil confere a identidade do app e as permissões dele em cada pedido.

    import quil
    quil.write_text('relatorio.txt', 'ok')          # pasta privada do app (a mesma de Quil.fs)
    print(quil.read_text('relatorio.txt'))
    r = quil.fetch('https://example.com/dados.json') # exige a permissão de rede do app
    print(r.status, r.json())
"""
import json
import os
import threading

__all__ = ["QuilError", "Response", "call", "read_bytes", "read_text", "write_bytes", "write_text", "append_text",
           "listdir", "exists", "stat", "mkdir", "remove", "fetch"]

_SAIDA = int(os.environ.get("QUIL_BROKER_OUT", "-1"))
_ENTRADA = int(os.environ.get("QUIL_BROKER_IN", "-1"))
_trava = threading.Lock()
_leitor = None
_seq = 0


class QuilError(Exception):
    """Recusa do Quil: `code` é o mesmo código de erro do SDK JavaScript (permission_denied, not_found...)."""

    def __init__(self, code, message):
        super().__init__(f"{code}: {message}")
        self.code = code
        self.message = message


def _ler_exato(n):
    partes = []
    while n > 0:
        bloco = _leitor.read(n)
        if not bloco:
            raise QuilError("bridge_closed", "o Quil fechou a ponte")
        partes.append(bloco)
        n -= len(bloco)
    return b"".join(partes)


def call(metodo, params=None, dados=None):
    """Pedido cru ao Quil. Devolve (resultado, bytes)."""
    global _leitor, _seq
    if _SAIDA < 0 or _ENTRADA < 0:
        raise QuilError("bridge_unavailable", "este Python não está rodando dentro do Quil")
    dados = bytes(dados) if dados is not None else b""
    with _trava:
        if _leitor is None:
            _leitor = open(_ENTRADA, "rb", buffering=65536, closefd=False)
        _seq += 1
        cabecalho = json.dumps({"id": _seq, "m": metodo, "p": params or {}, "bytes": len(dados)}).encode() + b"\n"
        os.write(_SAIDA, cabecalho)
        enviado = 0
        while enviado < len(dados):
            enviado += os.write(_SAIDA, dados[enviado:enviado + 1048576])
        linha = _leitor.readline()
        if not linha:
            raise QuilError("bridge_closed", "o Quil fechou a ponte")
        resposta = json.loads(linha)
        corpo = _ler_exato(resposta.get("bytes", 0))
    if not resposta.get("ok"):
        erro = resposta.get("error") or {}
        raise QuilError(erro.get("code", "error"), erro.get("message", ""))
    return resposta.get("result") or {}, corpo


def read_bytes(caminho):
    return call("fs.read", {"path": caminho})[1]


def read_text(caminho, encoding="utf-8"):
    return read_bytes(caminho).decode(encoding)


def write_bytes(caminho, dados):
    call("fs.write", {"path": caminho}, dados)


def write_text(caminho, texto, encoding="utf-8"):
    write_bytes(caminho, texto.encode(encoding))


def append_text(caminho, texto, encoding="utf-8"):
    call("fs.write", {"path": caminho, "append": True}, texto.encode(encoding))


def listdir(caminho=""):
    """[{name, isDir, size, mtime}] da pasta privada do app."""
    return call("fs.list", {"path": caminho})[0].get("entries", [])


def stat(caminho):
    return call("fs.stat", {"path": caminho})[0]


def exists(caminho):
    return bool(stat(caminho).get("exists"))


def mkdir(caminho):
    call("fs.mkdir", {"path": caminho})


def remove(caminho):
    call("fs.remove", {"path": caminho})


class Response:
    def __init__(self, resultado, corpo):
        self.status = resultado.get("status", 0)
        self.status_text = resultado.get("statusText", "")
        self.url = resultado.get("url", "")
        self.headers = resultado.get("headers", {})
        self.content = corpo

    @property
    def ok(self):
        return 200 <= self.status < 300

    @property
    def text(self):
        return self.content.decode("utf-8", "replace")

    def json(self):
        return json.loads(self.content)

    def __repr__(self):
        return f"<quil.Response {self.status} {self.url}>"


def fetch(url, method="GET", headers=None, body=None, timeout=30.0):
    """HTTP pela rede do Quil (sem CORS), com as permissões de rede do app. `body`: str, bytes ou None."""
    if isinstance(body, str):
        body = body.encode("utf-8")
    params = {"url": url, "method": method, "headers": headers or {}, "timeout": int(timeout * 1000), "hasBody": body is not None}
    resultado, corpo = call("http.fetch", params, body)
    return Response(resultado, corpo)
