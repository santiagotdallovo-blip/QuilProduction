"""Agente do Linux do Quil: executa comandos pedidos pelo app pela porta serial ttyS1.

Quadro (nos dois sentidos): b"\\xaaQ" + u32 tamanho_json + u32 tamanho_dados + json + dados (big-endian).
Pedidos: hello, exec, stdin, eof, kill, resize, stats, sync, http, poweroff.
Eventos: ready, ack, started, out, exit, stats, synced, response, error.
O agente confirma cada quadro recebido (ack com o total de bytes lidos) para o app controlar o fluxo.
"""
import fcntl
import json
import os
import pty
import selectors
import signal
import struct
import subprocess
import sys
import termios
import time

MAGIC = b"\xaaQ"
HEAD = struct.Struct(">2sII")
MAX_JSON = 256 * 1024
MAX_DATA = 64 * 1024
MAX_RESPONSE = 3 * 1024 * 1024
CHUNK = 16 * 1024
BACKLOG = 256 * 1024
BASE_ENV = {"PATH": "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "HOME": "/root",
            "LANG": "C.UTF-8", "TERM": "xterm-256color", "USER": "root", "SHELL": "/bin/bash"}


def open_serial(path):
    fd = os.open(path, os.O_RDWR | os.O_NOCTTY | os.O_NONBLOCK)
    attrs = termios.tcgetattr(fd)
    attrs[0] = 0
    attrs[1] = 0
    attrs[2] = termios.CS8 | termios.CREAD | termios.CLOCAL
    attrs[3] = 0
    attrs[4] = attrs[5] = termios.B115200
    attrs[6][termios.VMIN] = 1
    attrs[6][termios.VTIME] = 0
    termios.tcsetattr(fd, termios.TCSANOW, attrs)
    termios.tcflush(fd, termios.TCIOFLUSH)
    return fd


class Task:
    def __init__(self, ident, pid, popen, streams, stdin_fd, is_pty, timeout, command):
        self.id, self.pid, self.popen, self.streams, self.stdin_fd = ident, pid, popen, streams, stdin_fd
        self.is_pty, self.command = is_pty, command
        self.started = time.monotonic()
        self.deadline = self.started + timeout / 1000 if timeout else None
        self.pending = bytearray()
        self.want_eof = False
        self.code = None
        self.exited_at = None
        self.timed_out = False
        self.kill_at = None


class Agent:
    def __init__(self, serial):
        self.serial = serial
        self.sel = selectors.DefaultSelector()
        self.inbox = bytearray()
        self.outbox = bytearray()
        self.received = 0
        self.acked = 0
        self.tasks = {}
        self.paused = False
        self.replies = []
        self.wake_read, self.wake_write = os.pipe()
        self.sel.register(self.wake_read, selectors.EVENT_READ, ("wake", None))
        self.sel.register(serial, selectors.EVENT_READ, ("serial", None))

    # ---------- envio ----------
    def send(self, head, data=b""):
        body = json.dumps(head, separators=(",", ":")).encode()
        self.outbox += HEAD.pack(MAGIC, len(body), len(data)) + body + data
        self.flush()

    def flush(self):
        while self.outbox:
            try:
                n = os.write(self.serial, self.outbox[:4096])
            except BlockingIOError:
                break
            del self.outbox[:n]
        events = selectors.EVENT_READ | (selectors.EVENT_WRITE if self.outbox else 0)
        self.sel.modify(self.serial, events, ("serial", None))
        full = len(self.outbox) > BACKLOG
        if full != self.paused:
            self.paused = full
            for task in self.tasks.values():
                for fd, stream in task.streams.items():
                    if full:
                        self.unwatch(fd)
                    else:
                        self.watch(fd, ("out", (task, stream)))

    def watch(self, fd, data, events=selectors.EVENT_READ):
        try:
            self.sel.register(fd, events, data)
        except KeyError:
            self.sel.modify(fd, events, data)

    def unwatch(self, fd):
        try:
            self.sel.unregister(fd)
        except (KeyError, ValueError):
            pass

    # ---------- recepção ----------
    def read_serial(self):
        try:
            data = os.read(self.serial, 65536)
        except BlockingIOError:
            return
        self.received += len(data)
        self.inbox += data
        while len(self.inbox) >= HEAD.size:
            start = self.inbox.find(MAGIC)
            if start < 0:
                del self.inbox[:-1]
                break
            if start:
                del self.inbox[:start]
                continue
            _, jlen, dlen = HEAD.unpack_from(self.inbox)
            if jlen > MAX_JSON or dlen > MAX_DATA:
                del self.inbox[:2]
                continue
            total = HEAD.size + jlen + dlen
            if len(self.inbox) < total:
                break
            raw = bytes(self.inbox[HEAD.size:HEAD.size + jlen])
            data = bytes(self.inbox[HEAD.size + jlen:total])
            del self.inbox[:total]
            self.handle_raw(raw, data)
        if self.received - self.acked >= 4096 or not self.inbox:
            self.acked = self.received
            self.send({"ev": "ack", "n": self.received})

    def handle_raw(self, raw, data):
        message = {}
        try:
            message = json.loads(raw)
            getattr(self, "op_" + message["op"])(message, data)
        except Exception as e:  # um pedido ruim não derruba o agente
            self.send({"ev": "error", "id": message.get("id"), "rid": message.get("rid"), "message": f"{type(e).__name__}: {e}"})

    # ---------- operações ----------
    def op_hello(self, m, _):
        release = open("/etc/alpine-release").read().strip()
        self.send({"ev": "ready", "rid": m.get("rid"), "version": 1, "kernel": os.uname().release, "alpine": release,
                   "python": "%d.%d.%d" % sys.version_info[:3]})

    def op_exec(self, m, data):
        ident = m["id"]
        if ident in self.tasks:
            raise ValueError("id em uso")
        env = dict(BASE_ENV)
        env.update({str(k): str(v) for k, v in (m.get("env") or {}).items()})
        argv = [str(a) for a in m["argv"]] if m.get("argv") else ["/bin/bash", "-c", str(m["cmd"])]
        cwd = m.get("cwd") or "/root"
        if not os.path.isdir(cwd):
            raise FileNotFoundError(f"diretorio inexistente: {cwd}")
        command = " ".join(argv)[:200]
        timeout = int(m.get("timeout") or 0)
        if m.get("pty"):
            pid, fd = pty.fork()
            if pid == 0:
                try:
                    os.chdir(cwd)
                    os.execvpe(argv[0], argv, env)
                except Exception as e:
                    os.write(2, f"nao foi possivel executar: {e}\r\n".encode())
                    os._exit(127)
            os.set_blocking(fd, False)
            task = Task(ident, pid, None, {fd: 1}, fd, True, timeout, command)
            self.set_size(fd, m.get("cols", 80), m.get("rows", 24))
        else:
            try:
                p = subprocess.Popen(argv, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                     cwd=cwd, env=env, start_new_session=True)
            except FileNotFoundError:
                self.send({"ev": "exit", "id": ident, "code": 127, "signal": None, "ms": 0, "timedOut": False,
                           "message": f"comando nao encontrado: {argv[0]}"})
                return
            streams = {p.stdout.fileno(): 1, p.stderr.fileno(): 2}
            for fd in list(streams) + [p.stdin.fileno()]:
                os.set_blocking(fd, False)
            task = Task(ident, p.pid, p, streams, p.stdin.fileno(), False, timeout, command)
        self.tasks[ident] = task
        if not self.paused:
            for fd, stream in task.streams.items():
                self.watch(fd, ("out", (task, stream)))
        self.send({"ev": "started", "id": ident, "pid": task.pid})
        task.pending += data
        task.want_eof = not task.is_pty and not m.get("keepStdin")
        self.feed(task)

    def op_stdin(self, m, data):
        task = self.tasks[m["id"]]
        task.pending += data
        self.feed(task)

    def op_eof(self, m, _):
        task = self.tasks[m["id"]]
        if task.is_pty:
            task.pending += b"\x04"
        else:
            task.want_eof = True
        self.feed(task)

    def op_kill(self, m, _):
        task = self.tasks.get(m["id"])
        if task:
            self.signal_task(task, int(m.get("signal") or signal.SIGTERM))
            if m.get("force"):
                task.kill_at = time.monotonic() + 1.5

    def op_resize(self, m, _):
        task = self.tasks[m["id"]]
        if task.is_pty:
            self.set_size(task.stdin_fd, m["cols"], m["rows"])

    def op_stats(self, m, _):
        mem = {}
        for line in open("/proc/meminfo"):
            key, value = line.split(":", 1)
            mem[key] = int(value.split()[0]) * 1024
        procs = []
        for entry in os.listdir("/proc"):
            if not entry.isdigit():
                continue
            try:
                stat = open(f"/proc/{entry}/stat").read()
                cmdline = open(f"/proc/{entry}/cmdline", "rb").read().replace(b"\0", b" ").decode(errors="replace").strip()
            except OSError:
                continue
            name = stat[stat.index("(") + 1:stat.rindex(")")]
            fields = stat[stat.rindex(")") + 2:].split()
            if not cmdline:
                continue
            ticks = os.sysconf("SC_CLK_TCK")
            procs.append({"pid": int(entry), "ppid": int(fields[1]), "state": fields[0], "name": name, "cmd": cmdline[:200],
                          "cpuMs": (int(fields[11]) + int(fields[12])) * 1000 // ticks,
                          "rss": int(fields[21]) * os.sysconf("SC_PAGE_SIZE")})
        disk = os.statvfs("/")
        self.send({"ev": "stats", "rid": m.get("rid"),
                   "memory": {"total": mem.get("MemTotal"), "available": mem.get("MemAvailable")},
                   "disk": {"total": disk.f_blocks * disk.f_frsize, "free": disk.f_bavail * disk.f_frsize},
                   "load": [float(x) for x in open("/proc/loadavg").read().split()[:3]],
                   "uptime": float(open("/proc/uptime").read().split()[0]),
                   "tasks": [{"id": t.id, "pid": t.pid, "cmd": t.command, "pty": t.is_pty} for t in self.tasks.values()],
                   "processes": procs[:200]})

    def op_http(self, m, data):
        """Pedido HTTP a um servidor que roda dentro do Linux (127.0.0.1)."""
        # importados só no primeiro uso: no emulador, cada módulo a mais atrasa a inicialização
        import http.client
        import threading

        def work():
            try:
                connection = http.client.HTTPConnection("127.0.0.1", int(m["port"]), timeout=int(m.get("timeout") or 30000) / 1000)
                try:
                    connection.request(str(m.get("method") or "GET"), str(m.get("path") or "/"), body=data or None,
                                       headers={str(k): str(v) for k, v in (m.get("headers") or {}).items()})
                    r = connection.getresponse()
                    body = r.read(MAX_RESPONSE + 1)
                    if len(body) > MAX_RESPONSE:
                        raise ValueError("resposta maior que 3 MB")
                    self.replies.append(({"ev": "response", "rid": m.get("rid"), "status": r.status, "headers": dict(r.getheaders())}, body))
                finally:
                    connection.close()
            except Exception as e:
                self.replies.append(({"ev": "error", "rid": m.get("rid"), "message": f"{type(e).__name__}: {e}"}, b""))
            os.write(self.wake_write, b"x")
        threading.Thread(target=work, daemon=True).start()

    def op_sync(self, m, _):
        os.sync()
        self.send({"ev": "synced", "rid": m.get("rid")})

    def op_poweroff(self, m, _):
        os.sync()
        self.send({"ev": "synced", "rid": m.get("rid")})
        subprocess.Popen(["/sbin/poweroff"])

    # ---------- processos ----------
    @staticmethod
    def set_size(fd, cols, rows):
        size = struct.pack("HHHH", max(1, min(int(rows), 500)), max(1, min(int(cols), 500)), 0, 0)
        fcntl.ioctl(fd, termios.TIOCSWINSZ, size)

    @staticmethod
    def signal_task(task, sig):
        try:
            os.killpg(task.pid, sig)
        except ProcessLookupError:
            pass

    def feed(self, task):
        if task.stdin_fd is None:
            task.pending.clear()
            return
        while task.pending:
            try:
                n = os.write(task.stdin_fd, task.pending[:4096])
            except BlockingIOError:
                self.watch(task.stdin_fd, ("in", task), selectors.EVENT_WRITE if not task.is_pty else selectors.EVENT_READ | selectors.EVENT_WRITE)
                return
            except OSError:
                task.pending.clear()
                break
            del task.pending[:n]
        if task.is_pty:
            if task.stdin_fd in task.streams:
                if self.paused:
                    self.unwatch(task.stdin_fd)
                else:
                    self.watch(task.stdin_fd, ("out", (task, 1)))
        else:
            self.unwatch(task.stdin_fd)
            if task.want_eof:
                try:
                    task.popen.stdin.close()
                except OSError:
                    pass
                task.stdin_fd = None

    def read_output(self, task, fd, stream):
        try:
            data = os.read(fd, CHUNK)
        except BlockingIOError:
            return
        except OSError:
            data = b""
        if data:
            self.send({"ev": "out", "id": task.id, "s": stream}, data)
        else:
            self.close_stream(task, fd)

    def close_stream(self, task, fd):
        self.unwatch(fd)
        task.streams.pop(fd, None)
        if task.is_pty:
            task.stdin_fd = None
        try:
            if task.popen is None:
                os.close(fd)
        except OSError:
            pass

    def poll_tasks(self):
        now = time.monotonic()
        for task in list(self.tasks.values()):
            if task.deadline and now > task.deadline and task.code is None:
                task.timed_out = True
                task.deadline = None
                self.signal_task(task, signal.SIGTERM)
                task.kill_at = now + 1.5
            if task.kill_at and now > task.kill_at:
                task.kill_at = None
                self.signal_task(task, signal.SIGKILL)
            if task.code is None:
                if task.popen is not None:
                    task.code = task.popen.poll()
                else:
                    pid, status = os.waitpid(task.pid, os.WNOHANG)
                    if pid:
                        task.code = os.waitstatus_to_exitcode(status)
                if task.code is not None:
                    task.exited_at = now
            if task.code is None:
                continue
            # um filho em segundo plano pode segurar a saída aberta: espera um pouco e encerra a leitura
            if task.streams and (now - task.exited_at < 0.4 or self.paused):
                continue
            for fd in list(task.streams):
                self.close_stream(task, fd)
            if task.popen is not None:
                if task.stdin_fd is not None:
                    self.unwatch(task.stdin_fd)
                for pipe in (task.popen.stdin, task.popen.stdout, task.popen.stderr):
                    try:
                        pipe.close()
                    except OSError:
                        pass
            del self.tasks[task.id]
            code = task.code
            self.send({"ev": "exit", "id": task.id, "code": code if code >= 0 else 128 - code,
                       "signal": -code if code < 0 else None, "ms": int((now - task.started) * 1000), "timedOut": task.timed_out})

    def run(self):
        with open("/proc/uptime") as up:
            print("agente pronto em", up.read().split()[0], flush=True)
        self.send({"ev": "boot"})
        while True:
            for key, events in self.sel.select(0.05 if self.tasks else 1.0):
                kind, data = key.data
                if kind == "wake":
                    os.read(self.wake_read, 4096)
                    while self.replies:
                        self.send(*self.replies.pop(0))
                elif kind == "serial":
                    if events & selectors.EVENT_READ:
                        self.read_serial()
                    if events & selectors.EVENT_WRITE:
                        self.flush()
                elif kind == "out":
                    task, stream = data
                    if events & selectors.EVENT_WRITE:
                        self.feed(task)
                    if events & selectors.EVENT_READ and key.fd in task.streams:
                        self.read_output(task, key.fd, stream)
                elif kind == "in":
                    if events & selectors.EVENT_READ and data.is_pty and key.fd in data.streams:
                        self.read_output(data, key.fd, 1)
                    if events & selectors.EVENT_WRITE:
                        self.feed(data)
            self.poll_tasks()


if __name__ == "__main__":
    signal.signal(signal.SIGPIPE, signal.SIG_IGN)
    Agent(open_serial(sys.argv[1])).run()
