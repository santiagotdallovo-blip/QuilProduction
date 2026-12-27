"""Põe nos assets o three.js (motor 3D) que o Quil embute, a partir do .tgz oficial do registry.npmjs.org.

Uso: python -I -X utf8 tools/three_embutido.py <three-0.188.0.tgz>
Confere o SHA-512 publicado pelo npm antes de ler qualquer coisa. Copia o motor (WebGL e WebGPU) e os complementos (`examples/jsm`), trocando os
imports `three`, `three/webgpu`, `three/tsl` e `three/addons/` pelo endereço do runtime: assim funcionam com ou sem mapa de importação e sempre com a
mesma cópia do motor.
"""
import base64, hashlib, io, pathlib, re, shutil, sys, tarfile

SHA512 = 'GaivmqgAanchd5Jcw3qV2BY6HwWjkJsYDIuG7MHFNAiVFqrJJjgUtZR+wfCNNIfoWb7pFGcI5nywzfeyvCamYg=='
OUT = pathlib.Path(__file__).resolve().parent.parent / 'app/src/main/assets/runtimes/three'
URL = '/_quil/runtime/three/'
SKIP = ('examples/jsm/inspector/', 'examples/jsm/transpiler/', 'examples/jsm/libs/chevrotain')
NAMES = {'three': 'three.module.js', 'three/webgpu': 'three.webgpu.js', 'three/tsl': 'three.tsl.js'}


def rewrite(text):
    def one(m):
        name = m.group(3)
        target = NAMES.get(name) or ('jsm/' + name[len('three/addons/'):] if name.startswith('three/addons/') else None)
        return f"{m.group(1)}{m.group(2)}{URL}{target}{m.group(2)}" if target else m.group(0)
    return re.sub(r"""(\bfrom\s*|\bimport\s*\(?\s*)(['"])(three(?:/[\w./-]+)?)\2""", one, text)


def main():
    raw = pathlib.Path(sys.argv[1]).read_bytes()
    if base64.b64encode(hashlib.sha512(raw).digest()).decode() != SHA512:
        raise SystemExit('SHA-512 não confere com o publicado')
    if OUT.is_dir():
        shutil.rmtree(OUT)
    n = size = 0
    with tarfile.open(fileobj=io.BytesIO(raw)) as t:
        for m in t:
            name = m.name.removeprefix('package/')
            if not m.isfile() or name.startswith(SKIP) or '..' in name:
                continue
            if name == 'LICENSE':
                dest = 'LICENSE.txt'
            elif name.startswith('build/') and name.endswith('.js'):
                dest = name[len('build/'):]
            elif name.startswith('examples/jsm/'):
                dest = name[len('examples/'):]
            else:
                continue
            data = t.extractfile(m).read()
            if dest.endswith('.js'):
                data = rewrite(data.decode('utf-8')).encode('utf-8')
            p = OUT / dest
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(data)
            n += 1; size += len(data)
    left = [str(p.relative_to(OUT)) for p in OUT.rglob('*.js') if re.search(r"""\b(from|import)\s*\(?\s*['"]three['"/]""", p.read_text(encoding='utf-8'))]
    print(n, 'arquivos,', size, 'bytes; imports não trocados:', left[:5])


main()
