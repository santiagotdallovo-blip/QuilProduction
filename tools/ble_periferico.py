"""Periférico BLE mínimo para testar Quil.bluetooth no emulador, SÓ com a biblioteca padrão.

Conecta à porta HCI do Bluetooth virtual do emulador (netsim/rootcanal; a porta está em %TEMP%\\netsim.ini, hci.port),
cria um controlador virtual, anuncia "QuilBLE" e responde ao GATT:
  serviço 180F (bateria): característica 2A19 (ler, notificar)
  serviço 12345678-1234-5678-1234-56789abcdef0: ...def1 (escrever) e ...def2 (notificar "eco:" + o que foi escrito)

Uso: python tools/ble_periferico.py [arquivo-de-log]
"""
import os
import socket
import struct
import sys
import time
import uuid

NAME = b"QuilBLE"
ADDRESS = bytes.fromhex("C0123456789A")[::-1]
CUSTOM = "12345678-1234-5678-1234-56789abcdef"


def u16(v):
    return struct.pack("<H", v)


def uid(text):
    return u16(int(text, 16)) if len(text) == 4 else uuid.UUID(text).bytes[::-1]


# handle -> (tipo, valor)
ATTRS = {}


def attr(handle, kind, value):
    ATTRS[handle] = [uid(kind), value]


attr(0x01, "2800", uid("180F"))
attr(0x02, "2803", bytes([0x12]) + u16(0x03) + uid("2A19"))
attr(0x03, "2A19", bytes([87]))
attr(0x04, "2902", b"\x00\x00")
attr(0x10, "2800", uid(CUSTOM + "0"))
attr(0x11, "2803", bytes([0x0C]) + u16(0x12) + uid(CUSTOM + "1"))
attr(0x12, CUSTOM + "1", b"")
attr(0x13, "2803", bytes([0x10]) + u16(0x14) + uid(CUSTOM + "2"))
attr(0x14, CUSTOM + "2", b"")
attr(0x15, "2902", b"\x00\x00")
SERVICE_END = {0x01: 0x04, 0x10: 0x15}


class Peripheral:
    def __init__(self, port, log):
        self.log = log
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=None)
        self.buffer = b""
        self.pending = b""
        self.mtu = 23
        self.max_acl = 27
        self.handle = None

    def say(self, *a):
        print(time.strftime("%H:%M:%S"), *a, file=self.log, flush=True)

    def read(self, n):
        while len(self.buffer) < n:
            chunk = self.sock.recv(4096)
            if not chunk:
                raise SystemExit("controlador virtual desconectou")
            self.buffer += chunk
        out, self.buffer = self.buffer[:n], self.buffer[n:]
        return out

    def packet(self):
        kind = self.read(1)[0]
        if kind == 4:
            code, length = self.read(2)
            return "event", code, self.read(length)
        if kind == 2:
            header = self.read(4)
            handle, length = struct.unpack("<HH", header)
            return "acl", handle, self.read(length)
        raise SystemExit(f"pacote HCI inesperado: {kind}")

    def command(self, opcode, params=b""):
        self.sock.sendall(bytes([1]) + u16(opcode) + bytes([len(params)]) + params)
        while True:
            kind, code, data = self.packet()
            if kind == "event" and code == 0x0E and data[1:3] == u16(opcode):
                if data[3] != 0:
                    raise SystemExit(f"comando {opcode:#06x} falhou: status {data[3]}")
                return data[4:]
            self.dispatch(kind, code, data)

    def advertise(self):
        self.command(0x200A, b"\x01")
        self.say("anunciando", NAME.decode())

    def start(self):
        self.command(0x0C03)
        self.command(0x0C01, bytes.fromhex("ffffffffffffff3f"))
        self.command(0x2001, bytes.fromhex("ffff000000000000"))
        size = self.command(0x2002)
        self.max_acl = struct.unpack("<H", size[:2])[0] or 27
        self.command(0x2005, ADDRESS)
        self.command(0x2006, struct.pack("<HHBBB6sBB", 0xA0, 0xA0, 0, 1, 0, b"\x00" * 6, 7, 0))
        adv = bytes([2, 1, 6]) + bytes([3, 3]) + u16(0x180F) + bytes([len(NAME) + 1, 9]) + NAME
        self.command(0x2008, bytes([len(adv)]) + adv.ljust(31, b"\x00"))
        self.advertise()
        while True:
            self.dispatch(*self.packet())

    def dispatch(self, kind, code, data):
        if kind == "event":
            if code == 0x3E and data[0] in (0x01, 0x0A) and data[1] == 0:
                self.handle = struct.unpack("<H", data[2:4])[0]
                self.mtu = 23
                self.say("CONECTADO")
            elif code == 0x05:
                self.handle = None
                self.say("DESCONECTADO")
                ATTRS[0x04][1] = ATTRS[0x15][1] = b"\x00\x00"
                self.advertise()
            return
        flags = (code >> 12) & 3
        self.pending = (self.pending + data) if flags == 1 else data
        if len(self.pending) < 4:
            return
        length, channel = struct.unpack("<HH", self.pending[:4])
        if len(self.pending) < 4 + length:
            return
        payload, self.pending = self.pending[4:4 + length], b""
        if channel == 4:
            self.att(payload)

    def send(self, payload):
        frame = struct.pack("<HH", len(payload), 4) + payload
        first = True
        while frame:
            part, frame = frame[:self.max_acl], frame[self.max_acl:]
            header = (self.handle & 0x0FFF) | ((0 if first else 1) << 12)
            self.sock.sendall(bytes([2]) + struct.pack("<HH", header, len(part)) + part)
            first = False

    def error(self, op, handle, code):
        self.send(bytes([1, op]) + u16(handle) + bytes([code]))

    def listing(self, op, reply, start, items):
        """Resposta de descoberta: só itens do mesmo tamanho, respeitando o MTU."""
        if not items:
            return self.error(op, start, 0x0A)
        size = len(items[0])
        chosen = b""
        for item in items:
            if len(item) != size or len(chosen) + size > self.mtu - 2:
                break
            chosen += item
        self.send(bytes([reply, size]) + chosen)

    def write(self, handle, value):
        if handle not in (0x04, 0x12, 0x15):
            return False
        ATTRS[handle][1] = value
        self.say(f"ESCRITA em {handle:#04x}: {value.hex()} {value.decode(errors='ignore') if handle == 0x12 else ''}")
        return True

    def notify(self, handle, value):
        self.send(bytes([0x1B]) + u16(handle) + value[:self.mtu - 3])

    def att(self, p):
        op = p[0]
        if op == 0x02:
            self.mtu = max(23, min(247, struct.unpack("<H", p[1:3])[0]))
            self.send(bytes([3]) + u16(247))
            self.say("MTU", self.mtu)
        elif op in (0x10, 0x08):
            start, end = struct.unpack("<HH", p[1:5])
            kind = p[5:]
            found = [(h, v) for h, (t, v) in sorted(ATTRS.items()) if start <= h <= end and t == kind]
            if op == 0x10:
                items = [u16(h) + u16(SERVICE_END[h]) + v for h, v in found if kind == uid("2800")]
                self.listing(op, 0x11, start, items)
            else:
                self.listing(op, 0x09, start, [u16(h) + v for h, v in found])
        elif op == 0x04:
            start, end = struct.unpack("<HH", p[1:5])
            found = [(h, t) for h, (t, _) in sorted(ATTRS.items()) if start <= h <= end]
            if not found:
                return self.error(op, start, 0x0A)
            size = len(found[0][1])
            out = b""
            for h, t in found:
                if len(t) != size or len(out) + 2 + size > self.mtu - 2:
                    break
                out += u16(h) + t
            self.send(bytes([5, 1 if size == 2 else 2]) + out)
        elif op in (0x0A, 0x0C):
            handle = struct.unpack("<H", p[1:3])[0]
            if handle not in ATTRS:
                return self.error(op, handle, 0x01)
            offset = struct.unpack("<H", p[3:5])[0] if op == 0x0C else 0
            self.send(bytes([op + 1]) + ATTRS[handle][1][offset:offset + self.mtu - 1])
        elif op in (0x12, 0x52):
            handle = struct.unpack("<H", p[1:3])[0]
            ok = self.write(handle, p[3:])
            if op == 0x12:
                if ok:
                    self.send(b"\x13")
                else:
                    return self.error(op, handle, 0x03)
            if handle == 0x04 and p[3:] == b"\x01\x00":
                self.notify(0x03, bytes([86]))
            if handle == 0x12 and ATTRS[0x15][1] == b"\x01\x00":
                self.notify(0x14, b"eco:" + p[3:])
        elif op != 0x1E:  # confirmação de indicação: ignorar
            handle = struct.unpack("<H", p[1:3])[0] if len(p) >= 3 else 0
            self.error(op, handle, 0x06)


def main():
    log = open(sys.argv[1], "a", encoding="utf-8") if len(sys.argv) > 1 else sys.stdout
    ini = os.path.join(os.environ.get("TEMP", "/tmp"), "netsim.ini")
    with open(ini, encoding="utf-8") as f:
        port = int(dict(line.strip().split("=", 1) for line in f if "=" in line)["hci.port"])
    Peripheral(port, log).start()


if __name__ == "__main__":
    main()
