"""Gera um .swf mínimo (AS1/2, sem áudio) que pinta a tela de vermelho e escreve no traço: prova que o motor Flash executa.

Uso: python -I tools/abridor/swf_minimo.py <saida.swf>
Escrito à mão a partir da especificação pública do SWF (SetBackgroundColor, DefineShape, PlaceObject2, DoAction, ShowFrame).
"""
import struct, sys


class Bits:
    def __init__(self): self.b = []
    def u(self, v, n): self.b += [(v >> i) & 1 for i in range(n - 1, -1, -1)]; return self
    def s(self, v, n): return self.u(v & ((1 << n) - 1), n)
    def out(self):
        b = self.b + [0] * (-len(self.b) % 8)
        return bytes(int(''.join(map(str, b[i:i + 8])), 2) for i in range(0, len(b), 8))


def rect(x0, x1, y0, y1):
    n = 16
    return Bits().u(n, 5).s(x0, n).s(x1, n).s(y0, n).s(y1, n).out()


def tag(code, body):
    return struct.pack('<H', code << 6 | min(len(body), 63)) + (struct.pack('<I', len(body)) if len(body) >= 63 else b'') + body


W, H = 200 * 20, 100 * 20
shape = struct.pack('<H', 1) + rect(0, W, 0, H) + bytes([1, 0, 0, 160, 0, 0])  # um preenchimento sólido verde (0,160,0), sem linhas
b = Bits().u(1, 4).u(0, 4)
b.u(0, 1).u(0b00011, 5).u(0 + 1, 5).s(0, 1).s(0, 1).u(1, 1)  # move para 0,0 e escolhe o preenchimento 0 = 1
for dx, dy in ((W, 0), (0, H), (-W, 0), (0, -H)):
    n = 14
    b.u(1, 1).u(1, 1).u(n - 2, 4).u(0, 1).u(1 if dx == 0 else 0, 1).s(dy if dx == 0 else dx, n)
b.u(0, 6)
shape += b'\x00' + b.out() if False else b.out()
# a lista de estilos de linha (0) vem depois dos preenchimentos
shape = struct.pack('<H', 1) + rect(0, W, 0, H) + bytes([1, 0x00, 0, 160, 0]) + bytes([0]) + b.out()
place = bytes([0b00000110]) + struct.pack('<HH', 1, 1) + Bits().u(0, 1).u(0, 1).u(0, 5).out()
trace = b'quil-flash-ok\0'
action = bytes([0x96]) + struct.pack('<H', len(trace) + 1) + b'\0' + trace + bytes([0x26, 0])
body = rect(0, W, 0, H) + struct.pack('<HH', 12 << 8, 1) + tag(9, bytes([255, 0, 0])) + tag(2, shape) + tag(26, place) + tag(12, action) + tag(1, b'') + tag(0, b'')
data = b'FWS' + bytes([6]) + struct.pack('<I', len(body) + 8) + body
open(sys.argv[1], 'wb').write(data)
print(len(data))
