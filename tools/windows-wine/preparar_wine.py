# Prepara o wine.zip que o Quil embarca a partir do pacote oficial do Boxedwine 26R2 (TinyCore15Wine11.0-web.zip).
# Uso: python -I preparar_wine.py <oficial.zip> <relidos.txt> <saida.zip>
#  1. guarda SEM compressão os arquivos que o Wine relê muitas vezes (lista em relidos.txt): cada releitura descompactava o arquivo desde o começo
#  2. não liga serviços que um programa sozinho não usa (registro do Windows): Eventlog, PlugPlay e winebth
# Nada mais muda: os outros arquivos são copiados como estão.
import re, sys, zipfile
oficial, lista, saida = sys.argv[1:4]
relidos = set(l.strip() for l in open(lista, encoding='utf-8') if l.strip() and not l.startswith('#'))
DESLIGAR = ('Eventlog', 'PlugPlay', 'winebth')
src = zipfile.ZipFile(oficial); n = 0
with zipfile.ZipFile(saida, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as out:
    for i in src.infolist():
        d = src.read(i)
        if i.filename.endswith('/.wine/system.reg'):
            t = d.decode('latin-1')
            for s in DESLIGAR:
                t, k = re.subn(r'(\[System\\\\ControlSet001\\\\Services\\\\' + s + r'\][^\[]*?"Start"=dword:)\d{8}', r'\g<1>00000004', t)
                assert k == 1, s
            d = t.encode('latin-1')
        c = zipfile.ZipInfo(i.filename, i.date_time); c.external_attr = i.external_attr; c.create_system = i.create_system; c.extra = b''
        c.compress_type = zipfile.ZIP_STORED if i.filename in relidos or i.file_size == 0 else zipfile.ZIP_DEFLATED
        n += i.filename in relidos; out.writestr(c, d)
assert n == len(relidos), (n, len(relidos)); print(n, 'arquivos sem compressão')
