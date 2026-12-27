"""Quil: os módulos nativos do Python (zlib, _ssl, _sqlite3...) vêm na pasta de bibliotecas do app.

O Android só instala bibliotecas nativas com nome lib*.so e só deixa executar o que veio no APK, então cada
`<módulo>.cpython-314-<arquitetura>.so` foi renomeado para `libpyx_<módulo>.so`. Este localizador os encontra.
"""
import os
import sys
from importlib.machinery import ExtensionFileLoader, PathFinder
from importlib.util import spec_from_file_location

_PASTA = os.environ.get("QUIL_PYEXT", "")


class _ModulosNativosDoQuil:
    @staticmethod
    def find_spec(nome, caminho=None, alvo=None):
        if not _PASTA or "." in nome:
            return None
        arquivo = os.path.join(_PASTA, "libpyx_" + nome + ".so")
        if not os.path.exists(arquivo):
            return None
        return spec_from_file_location(nome, arquivo, loader=ExtensionFileLoader(nome, arquivo))

    @staticmethod
    def invalidate_caches():
        pass


if _PASTA:
    _posicao = next((i for i, f in enumerate(sys.meta_path) if f is PathFinder), len(sys.meta_path))
    sys.meta_path.insert(_posicao, _ModulosNativosDoQuil)
