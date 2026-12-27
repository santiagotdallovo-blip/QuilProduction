#!/usr/bin/env python3
"""Aciona gestos de toque de verdade no emulador, a pedido dos testes instrumentados.

Por que existe: Instrumentation.sendPointerSync e `input tap` entram direto no despachante do Android e NÃO passam pelo filtro de
acessibilidade (medido: com o TalkBack ligado, o "duplo toque" injetado chegou à página como dois toques comuns). Escrever em
/dev/input é negado ao usuário shell (SELinux). O console do emulador (`adb emu event send`) injeta no dispositivo virtual de toque,
no nível do kernel, e o TalkBack enxerga como um dedo de verdade (exploração por toque e duplo toque para ativar).

Como funciona: o teste escreve no logcat, com a etiqueta QuilGesto, linhas "tap X Y id=N", "double X Y id=N", "triple X Y id=N" ou "explore X Y id=N" (pixels da tela atual, em retrato; N único por pedido)
e espera o efeito; este programa lê essas linhas e injeta o gesto. Sem este programa rodando, os testes que dependem dele são IGNORADOS
(assumeTrue), não falham.

Uso:  python tools/gesto_emulador.py [--serial emulator-5554]      (Ctrl+C encerra)
      adb shell am instrument -w -e gestosDoHost true -e class ... com.santiovox.quilproduction.debug.test/androidx.test.runner.AndroidJUnitRunner
"""
import argparse
import os
import re
import subprocess
import sys
import time

ADB = os.path.join(os.environ.get("LOCALAPPDATA", ""), "Android", "Sdk", "platform-tools", "adb.exe")
if not os.path.exists(ADB):
    ADB = "adb"
RAW_MAX = 32767  # ABS_MT_POSITION_X/Y do toque virtual do emulador (getevent -pl)


def adb(serial, *args, check=False):
    return subprocess.run([ADB, "-s", serial, *args], capture_output=True, text=True, check=check)


def screen_size(serial):
    out = adb(serial, "shell", "wm", "size").stdout
    found = re.findall(r"(\d+)x(\d+)", out)
    if not found:
        sys.exit("não consegui ler o tamanho da tela: " + out)
    w, h = found[-1]  # "Override size" vem depois de "Physical size" quando existe
    return int(w), int(h)


class Finger:
    def __init__(self, serial, width, height):
        self.serial, self.w, self.h, self.next_id = serial, width, height, 500

    def send(self, *events):
        r = adb(self.serial, "emu", "event", "send", *events)
        if "OK" not in r.stdout:
            print("console recusou:", r.stdout.strip(), r.stderr.strip(), flush=True)

    def tap(self, x, y):
        rx, ry = int(x * RAW_MAX / self.w), int(y * RAW_MAX / self.h)
        tid = self.next_id
        self.next_id += 1
        # descer e subir no mesmo envio: o toque dura poucos milissegundos, bem abaixo do tempo de "toque" do sistema
        self.send("EV_ABS:ABS_MT_SLOT:0", f"EV_ABS:ABS_MT_TRACKING_ID:{tid}", f"EV_ABS:ABS_MT_POSITION_X:{rx}",
                  f"EV_ABS:ABS_MT_POSITION_Y:{ry}", "EV_ABS:ABS_MT_PRESSURE:300", "EV_SYN:0:0",
                  "EV_ABS:ABS_MT_SLOT:0", "EV_ABS:ABS_MT_TRACKING_ID:-1", "EV_SYN:0:0")

    def explore(self, x, y):
        """Dedo pousado por cerca de um segundo, como quem explora a tela com o TalkBack (um toque de milissegundos não move o foco dele)."""
        tid = self.next_id
        self.next_id += 1
        for k in range(8):
            first = ["EV_ABS:ABS_MT_SLOT:0", f"EV_ABS:ABS_MT_TRACKING_ID:{tid}"] if k == 0 else []
            self.send(*first, f"EV_ABS:ABS_MT_POSITION_X:{int((x + k * 2) * RAW_MAX / self.w)}",
                      f"EV_ABS:ABS_MT_POSITION_Y:{int(y * RAW_MAX / self.h)}", "EV_ABS:ABS_MT_PRESSURE:300", "EV_SYN:0:0")
            time.sleep(0.12)
        self.send("EV_ABS:ABS_MT_SLOT:0", "EV_ABS:ABS_MT_TRACKING_ID:-1", "EV_SYN:0:0")

    def double(self, x, y):
        self.tap(x, y)
        time.sleep(0.05)
        self.tap(x, y)

    def triple(self, x, y):
        """Três toques seguidos: é o gesto que liga e desliga a lupa do Android (ampliação de tela)."""
        for k in range(3):
            if k:
                time.sleep(0.05)
            self.tap(x, y)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default="emulator-5554")
    args = ap.parse_args()
    w, h = screen_size(args.serial)
    finger = Finger(args.serial, w, h)
    adb(args.serial, "logcat", "-c")
    print(f"pronto: tela {w}x{h}, aguardando pedidos em {args.serial} (logcat QuilGesto)", flush=True)
    # -v raw: só a mensagem, sem etiqueta nem pid (o formato "brief" traz "I/QuilGesto( 4618): ...")
    proc = subprocess.Popen([ADB, "-s", args.serial, "logcat", "-v", "raw", "QuilGesto:I", "*:S"],
                            stdout=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
    seen = set()
    pattern = re.compile(r"^(tap|double|triple|explore)\s+(\d+)\s+(\d+)\s+id=(\d+)")
    try:
        for line in proc.stdout:
            m = pattern.search(line)
            if not m:
                continue
            kind, x, y, ident = m.group(1), int(m.group(2)), int(m.group(3)), m.group(4)
            if ident in seen:
                continue
            seen.add(ident)
            t0 = time.time()
            {"tap": finger.tap, "double": finger.double, "triple": finger.triple, "explore": finger.explore}[kind](x, y)
            print(f"{kind} {x},{y} (pedido {ident}) em {int((time.time() - t0) * 1000)} ms", flush=True)
    except KeyboardInterrupt:
        pass
    finally:
        proc.terminate()


if __name__ == "__main__":
    main()
