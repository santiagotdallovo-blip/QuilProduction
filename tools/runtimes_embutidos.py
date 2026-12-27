"""Põe nos assets os motores da web que o Quil embute: Ruffle (Flash), React 18 e o Tailwind para navegador.

Uso: python -I -X utf8 tools/runtimes_embutidos.py <pasta com os .tgz baixados do registry.npmjs.org>
Confere o SHA-512 publicado pelo npm antes de ler qualquer coisa e extrai só os arquivos da lista (nunca executa nada do pacote).
"""
import base64, hashlib, io, pathlib, sys, tarfile

ROOT = pathlib.Path(__file__).resolve().parent.parent / 'app/src/main/assets/runtimes'
PACKS = {
    'react-18.3.1.tgz': 'wS+hAgJShR0KhEvPJArfuPVN1+Hz1t0Y6n5jLrGQbkb4urgPE/0Rve+1kMB1v/oWgHgm4WIcV+i7F2pTVj+2iQ==',
    'react-dom-18.3.1.tgz': '5m4nQKp+rZRb09LNH59GM4BxTh9251/ylbKIbpe7TpGxfJ+9kv6BLkLBXIjjspbgbnIBNqlI23tRnTWT0snUIw==',
    'tailwind-browser-4.3.5.tgz': 'jm+efl1BzNaCMLSd1gSApQjaXYbuiwUtJLVPA2JVEZqN1MluOlZLR2LVnWvokY9B6Di1uJKq4SGMS/rupr0kbg==',
    'ruffle-0.8.0.tgz': None,  # conferido na chamada: ver RUFFLE_SHA512
}
RUFFLE_SHA512 = sys.argv[2] if len(sys.argv) > 2 else None


def members(folder, name):
    hits = [p for p in folder.rglob(name)]
    if len(hits) != 1:
        raise SystemExit(f'{name}: esperado 1 arquivo, achei {len(hits)}')
    raw = hits[0].read_bytes()
    want = PACKS[name] or RUFFLE_SHA512
    got = base64.b64encode(hashlib.sha512(raw).digest()).decode()
    if not want or got != want:
        raise SystemExit(f'{name}: SHA-512 não confere ({got})')
    out = {}
    with tarfile.open(fileobj=io.BytesIO(raw)) as t:
        for m in t:
            if m.isfile():
                out[m.name.removeprefix('package/')] = t.extractfile(m).read()
    return out


def main():
    folder = pathlib.Path(sys.argv[1])
    react, dom, tw = (members(folder, n) for n in ('react-18.3.1.tgz', 'react-dom-18.3.1.tgz', 'tailwind-browser-4.3.5.tgz'))
    ruffle = members(folder, 'ruffle-0.8.0.tgz')
    out = ROOT / 'react'
    out.mkdir(parents=True, exist_ok=True)
    (out / 'react.js').write_bytes(react['umd/react.production.min.js'] + b'\n;\n' + dom['umd/react-dom.production.min.js'])
    (out / 'tailwind.js').write_bytes(tw['dist/index.global.js'])
    lic = b'React e ReactDOM 18.3.1\n\n' + react['LICENSE'] + b'\n\nTailwind CSS (navegador) 4.3.5\n\n' + tw.get('LICENSE', b'MIT License. Copyright (c) Tailwind Labs, Inc. https://github.com/tailwindlabs/tailwindcss/blob/main/LICENSE\n')
    (out / 'LICENSE.txt').write_bytes(lic.replace(b'\r\n', b'\n'))
    out = ROOT / 'ruffle'
    out.mkdir(parents=True, exist_ok=True)
    for old in out.iterdir():
        old.unlink()
    for name, data in ruffle.items():
        if name == 'ruffle.js' or name.endswith('.wasm') or name.startswith('LICENSE') or name.startswith('core.ruffle') and name.endswith('.js'):
            (out / name).write_bytes(data)
    for f in sorted(list((ROOT / 'react').iterdir()) + list(out.iterdir())):
        print(f.relative_to(ROOT), f.stat().st_size)


main()
