"""Respondedor WireGuard mínimo, SÓ para testar Quil.vpn no emulador (não é um servidor VPN de verdade: um par, sem
cookies, sem renovação de chaves). Faz o aperto de mão Noise IKpsk2 e responde a um pedido HTTP dentro do túnel
(TCP de uma conexão por vez). Implementado só com a biblioteca padrão; os primitivos são conferidos com os vetores das
RFCs 7748 e 8439 antes de abrir a porta.

Uso: python tools/vpn_teste.py [porta=51821] [arquivo-de-log]
"""
import base64
import hashlib
import hmac
import os
import socket
import struct
import sys
import time

P = 2**255 - 19


# ---------------------------------------------------------------- X25519 (RFC 7748)
def x25519(k: bytes, u: bytes) -> bytes:
    k = bytearray(k)
    k[0] &= 248
    k[31] &= 127
    k[31] |= 64
    k = int.from_bytes(k, "little")
    x1 = int.from_bytes(u, "little") & ((1 << 255) - 1)
    x2, z2, x3, z3, swap = 1, 0, x1, 1, 0
    for t in reversed(range(255)):
        kt = (k >> t) & 1
        swap ^= kt
        if swap:
            x2, x3, z2, z3 = x3, x2, z3, z2
        swap = kt
        a, b = (x2 + z2) % P, (x2 - z2) % P
        aa, bb = a * a % P, b * b % P
        e = (aa - bb) % P
        c, d = (x3 + z3) % P, (x3 - z3) % P
        da, cb = d * a % P, c * b % P
        x3 = (da + cb) ** 2 % P
        z3 = x1 * (da - cb) ** 2 % P
        x2 = aa * bb % P
        z2 = e * (aa + 121665 * e) % P
    if swap:
        x2, x3, z2, z3 = x3, x2, z3, z2
    return (x2 * pow(z2, P - 2, P) % P).to_bytes(32, "little")


BASE_POINT = (9).to_bytes(32, "little")


def keypair():
    priv = os.urandom(32)
    return priv, x25519(priv, BASE_POINT)


# ---------------------------------------------------------------- ChaCha20-Poly1305 (RFC 8439)
def _rotl(v, n):
    return ((v << n) & 0xFFFFFFFF) | (v >> (32 - n))


def _block(key, counter, nonce):
    state = [0x61707865, 0x3320646E, 0x79622D32, 0x6B206574, *struct.unpack("<8I", key), counter, *struct.unpack("<3I", nonce)]
    w = state[:]

    def qr(a, b, c, d):
        w[a] = (w[a] + w[b]) & 0xFFFFFFFF; w[d] = _rotl(w[d] ^ w[a], 16)
        w[c] = (w[c] + w[d]) & 0xFFFFFFFF; w[b] = _rotl(w[b] ^ w[c], 12)
        w[a] = (w[a] + w[b]) & 0xFFFFFFFF; w[d] = _rotl(w[d] ^ w[a], 8)
        w[c] = (w[c] + w[d]) & 0xFFFFFFFF; w[b] = _rotl(w[b] ^ w[c], 7)

    for _ in range(10):
        qr(0, 4, 8, 12); qr(1, 5, 9, 13); qr(2, 6, 10, 14); qr(3, 7, 11, 15)
        qr(0, 5, 10, 15); qr(1, 6, 11, 12); qr(2, 7, 8, 13); qr(3, 4, 9, 14)
    return struct.pack("<16I", *((w[i] + state[i]) & 0xFFFFFFFF for i in range(16)))


def _chacha(key, counter, nonce, data):
    out = bytearray()
    for i in range(0, len(data), 64):
        stream = _block(key, counter + i // 64, nonce)
        out += bytes(a ^ b for a, b in zip(data[i:i + 64], stream))
    return bytes(out)


def _poly1305(key, msg):
    r = int.from_bytes(key[:16], "little") & 0x0FFFFFFC0FFFFFFC0FFFFFFC0FFFFFFF
    s = int.from_bytes(key[16:], "little")
    acc, p = 0, (1 << 130) - 5
    for i in range(0, len(msg), 16):
        acc = (acc + int.from_bytes(msg[i:i + 16] + b"\x01", "little")) * r % p
    return ((acc + s) & ((1 << 128) - 1)).to_bytes(16, "little")


def _tag(key, nonce, cipher, ad):
    pad = lambda b: b + b"\x00" * (-len(b) % 16)
    data = pad(ad) + pad(cipher) + struct.pack("<QQ", len(ad), len(cipher))
    return _poly1305(_block(key, 0, nonce)[:32], data)


def seal(key, counter, plain, ad=b""):
    nonce = b"\x00" * 4 + struct.pack("<Q", counter)
    cipher = _chacha(key, 1, nonce, plain)
    return cipher + _tag(key, nonce, cipher, ad)


def open_(key, counter, data, ad=b""):
    nonce = b"\x00" * 4 + struct.pack("<Q", counter)
    cipher, tag = data[:-16], data[-16:]
    if not hmac.compare_digest(tag, _tag(key, nonce, cipher, ad)):
        raise ValueError("autenticação falhou")
    return _chacha(key, 1, nonce, cipher)


def self_test():
    k = bytes.fromhex("a546e36bf0527c9d3b16154b82465edd62144c0ac1fc5a18506a2244ba449ac4")
    u = bytes.fromhex("e6db6867583030db3594c1a424b15f7c726624ec26b3353b10a903a6d0ab1c4c")
    assert x25519(k, u).hex() == "c3da55379de9c6908e94ea4df28d084f32eccf03491c71f754b4075577a28552", "X25519"
    key = bytes(range(0x80, 0xA0))
    nonce = bytes.fromhex("070000004041424344454647")
    ad = bytes.fromhex("50515253c0c1c2c3c4c5c6c7")
    plain = b"Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it."
    cipher = _chacha(key, 1, nonce, plain)
    assert _tag(key, nonce, cipher, ad).hex() == "1ae10b594f09e26a7e902ecbd0600691", "Poly1305"
    assert cipher[:16].hex() == "d31a8d34648e60db7b86afbc53ef7ec2", "ChaCha20"


# ---------------------------------------------------------------- WireGuard
CONSTRUCTION = b"Noise_IKpsk2_25519_ChaChaPoly_BLAKE2s"
IDENTIFIER = b"WireGuard v1 zx2c4 Jason@zx2c4.com"


def H(x):
    return hashlib.blake2s(x).digest()


def HM(k, x):
    return hmac.new(k, x, hashlib.blake2s).digest()


def kdf(c, data, n):
    t0 = HM(c, data)
    out, prev = [], b""
    for i in range(1, n + 1):
        prev = HM(t0, prev + bytes([i]))
        out.append(prev)
    return out


def checksum(data):
    if len(data) % 2:
        data += b"\x00"
    s = sum(struct.unpack(f">{len(data) // 2}H", data))
    while s >> 16:
        s = (s & 0xFFFF) + (s >> 16)
    return ~s & 0xFFFF


def tcp_packet(src, dst, sport, dport, seq, ack, flags, payload=b""):
    options = b"\x02\x04\x04\xb0" if flags & 0x02 else b""  # MSS 1200 no SYN
    offset = (20 + len(options)) // 4
    tcp = struct.pack(">HHIIBBHHH", sport, dport, seq & 0xFFFFFFFF, ack & 0xFFFFFFFF, offset << 4, flags, 65535, 0, 0) + options + payload
    pseudo = src + dst + struct.pack(">BBH", 0, 6, len(tcp))
    tcp = tcp[:16] + struct.pack(">H", checksum(pseudo + tcp)) + tcp[18:]
    ip = struct.pack(">BBHHHBBH4s4s", 0x45, 0, 20 + len(tcp), 1, 0x4000, 64, 6, 0, src, dst)
    ip = ip[:10] + struct.pack(">H", checksum(ip)) + ip[12:]
    return ip + tcp


def main():
    self_test()
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 51821
    log = open(sys.argv[2], "a", encoding="utf-8") if len(sys.argv) > 2 else sys.stdout

    def say(*a):
        print(time.strftime("%H:%M:%S"), *a, file=log, flush=True)

    priv, pub = keypair()
    say("primitivos conferidos com as RFCs")
    say("CHAVE_PUBLICA=" + base64.b64encode(pub).decode())
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind(("127.0.0.1", port))
    session = None
    while True:
        data, addr = sock.recvfrom(4096)
        kind = data[0]
        if kind == 1 and len(data) == 148:
            try:
                mac_key = H(b"mac1----" + pub)
                if hashlib.blake2s(data[:116], key=mac_key, digest_size=16).digest() != data[116:132]:
                    raise ValueError("mac1 inválido")
                sender = data[4:8]
                e_i, enc_static, enc_time = data[8:40], data[40:88], data[88:116]
                c = H(CONSTRUCTION)
                h = H(H(c + IDENTIFIER) + pub)
                c = kdf(c, e_i, 1)[0]
                h = H(h + e_i)
                c, k = kdf(c, x25519(priv, e_i), 2)
                s_i = open_(k, 0, enc_static, h)
                h = H(h + enc_static)
                c, k = kdf(c, x25519(priv, s_i), 2)
                open_(k, 0, enc_time, h)
                h = H(h + enc_time)
                e_priv, e_pub = keypair()
                c = kdf(c, e_pub, 1)[0]
                h = H(h + e_pub)
                c = kdf(c, x25519(e_priv, e_i), 1)[0]
                c = kdf(c, x25519(e_priv, s_i), 1)[0]
                c, t, k = kdf(c, b"\x00" * 32, 3)
                h = H(h + t)
                empty = seal(k, 0, b"", h)
                mine = os.urandom(4)
                msg = struct.pack("<I", 2) + mine + sender + e_pub + empty
                msg += hashlib.blake2s(msg, key=H(b"mac1----" + s_i), digest_size=16).digest() + b"\x00" * 16
                recv_key, send_key = kdf(c, b"", 2)
                session = {"peer": sender, "recv": recv_key, "send": send_key, "n": 0, "tcp": {}}
                sock.sendto(msg, addr)
                say("APERTO_DE_MAO ok; chave do cliente", base64.b64encode(s_i).decode())
            except Exception as ex:  # noqa: BLE001 (registro do teste)
                say("aperto de mão recusado:", ex)
        elif kind == 4 and session:
            counter = struct.unpack("<Q", data[8:16])[0]
            try:
                packet = open_(session["recv"], counter, data[16:])
            except ValueError as ex:
                say("pacote recusado:", ex)
                continue
            if not packet:
                say("keepalive")
                continue

            def send(ip):
                ip += b"\x00" * (-len(ip) % 16)
                out = struct.pack("<I", 4) + session["peer"] + struct.pack("<Q", session["n"]) + seal(session["send"], session["n"], ip)
                session["n"] += 1
                sock.sendto(out, addr)

            if packet[0] >> 4 != 4 or packet[9] != 6:
                say("pacote não TCP/IPv4 recebido")
                continue
            ihl = (packet[0] & 15) * 4
            total = struct.unpack(">H", packet[2:4])[0]
            src, dst = packet[12:16], packet[16:20]
            seg = packet[ihl:total]
            sport, dport, seq, ack = struct.unpack(">HHII", seg[:12])
            flags = seg[13]
            payload = seg[(seg[12] >> 4) * 4:]
            if flags & 0x02:
                say(f"TCP SYN {socket.inet_ntoa(src)}:{sport} -> {socket.inet_ntoa(dst)}:{dport}")
                send(tcp_packet(dst, src, dport, sport, 1000, seq + 1, 0x12))
            elif payload and sport not in session["tcp"]:
                say("HTTP recebido pelo túnel:", payload.split(b"\r\n")[0].decode(errors="replace"))
                body = b"resposta-de-dentro-do-tunel"
                reply = b"HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: %d\r\nConnection: close\r\n\r\n%s" % (len(body), body)
                session["tcp"][sport] = True
                send(tcp_packet(dst, src, dport, sport, 1001, seq + len(payload), 0x19, reply))  # FIN, PSH, ACK
            elif flags & 0x01:
                send(tcp_packet(dst, src, dport, sport, ack, seq + len(payload) + 1, 0x10))
        else:
            say("mensagem ignorada, tipo", kind, "tamanho", len(data))


if __name__ == "__main__":
    main()
