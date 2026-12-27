"""Intermediário TCP que derruba as primeiras conexões depois de N bytes: uso `python rede_que_cai.py <escuta> <destino> <bytes> [<bytes>...]`.
Só em 127.0.0.1. Serve para provar a retomada de uma transferência numa rede que cai (tools/dois-aparelhos.sh)."""
import socket
import sys
import threading

listen, target, cuts = int(sys.argv[1]), int(sys.argv[2]), [int(x) for x in sys.argv[3:]]


def pump(a, b, limit, name):
    n = 0
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            n += len(d)
            if limit and n > limit:
                print(f"conexão {name}: derrubada depois de {n} bytes", flush=True)
                break
            b.sendall(d)
    except OSError:
        pass
    for s in (a, b):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        s.close()


server = socket.create_server(("127.0.0.1", listen))
count = 0
while True:
    c, _ = server.accept()
    try:
        t = socket.create_connection(("127.0.0.1", target), timeout=10)
        t.settimeout(None)
    except OSError as e:
        print("destino recusou:", e, flush=True)
        c.close()
        continue
    limit = cuts[count] if count < len(cuts) else 0
    count += 1
    print(f"conexão {count}: aberta", flush=True)
    threading.Thread(target=pump, args=(c, t, 0, count), daemon=True).start()
    threading.Thread(target=pump, args=(t, c, limit, count), daemon=True).start()
