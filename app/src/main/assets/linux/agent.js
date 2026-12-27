// Cliente do agente do Linux (porta serial ttyS1). Ver tools/linux/guest/agente.py.

const MAGIC0 = 0xaa;
const MAGIC1 = 0x51;
const FRAME_DATA = 8 * 1024;
const WINDOW = 24 * 1024;

export class AgentClient {
    /** @param write (Uint8Array) => void — envia bytes para a porta serial do convidado */
    constructor(write) {
        this.write = write;
        this.buffer = new Uint8Array(64 * 1024);
        this.length = 0;
        this.sent = 0;
        this.acked = 0;
        this.outQueue = [];
        this.tasks = new Map();
        this.waiting = new Map();
        this.nextId = 1;
        this.encoder = new TextEncoder();
        this.decoder = new TextDecoder();
        this.ready = new Promise((resolve, reject) => { this.onReady = resolve; this.onFail = reject; });
        this.ready.catch(() => {});
        this.booted = false;
    }

    // ---------- recepção ----------
    receiveByte(byte) {
        if (this.length === 0 && byte !== MAGIC0) return;
        if (this.length === 1 && byte !== MAGIC1) { this.length = byte === MAGIC0 ? 1 : 0; return; }
        if (this.length === this.buffer.length) {
            const bigger = new Uint8Array(this.buffer.length * 2);
            bigger.set(this.buffer);
            this.buffer = bigger;
        }
        this.buffer[this.length++] = byte;
        if (this.length === 10) {
            const view = new DataView(this.buffer.buffer);
            const json = view.getUint32(2);
            const data = view.getUint32(6);
            if (json > 4 * 1024 * 1024 || data > 4 * 1024 * 1024) { this.length = 0; return; }
            this.expected = 10 + json + data;
            this.jsonLength = json;
        }
        if (this.length >= 10 && this.length === this.expected) {
            const head = this.decoder.decode(this.buffer.subarray(10, 10 + this.jsonLength));
            const data = this.buffer.slice(10 + this.jsonLength, this.expected);
            this.length = 0;
            let message;
            try { message = JSON.parse(head); } catch { return; }
            this.dispatch(message, data);
        }
    }

    dispatch(m, data) {
        if (m.ev === 'boot') {
            this.booted = true;
            this.sent = 0;
            this.acked = 0;
            this.request('hello').then(this.onReady, this.onFail);
            return;
        }
        if (m.ev === 'ack') { this.acked = m.n; this.pump(); return; }
        if (m.rid !== undefined && this.waiting.has(m.rid)) {
            const pending = this.waiting.get(m.rid);
            this.waiting.delete(m.rid);
            if (m.ev === 'error') pending.reject(new Error(m.message)); else pending.resolve({ ...m, data });
            return;
        }
        const task = this.tasks.get(m.id);
        if (!task) return;
        if (m.ev === 'started') task.pid = m.pid;
        else if (m.ev === 'out') task.onOutput(m.s, data);
        else if (m.ev === 'exit') { this.tasks.delete(m.id); task.resolve(m); }
        else if (m.ev === 'error') { this.tasks.delete(m.id); task.reject(new Error(m.message)); }
    }

    // ---------- envio com controle de fluxo ----------
    frame(head, data = new Uint8Array(0)) {
        const json = this.encoder.encode(JSON.stringify(head));
        const out = new Uint8Array(10 + json.length + data.length);
        out[0] = MAGIC0;
        out[1] = MAGIC1;
        const view = new DataView(out.buffer);
        view.setUint32(2, json.length);
        view.setUint32(6, data.length);
        out.set(json, 10);
        out.set(data, 10 + json.length);
        this.outQueue.push(out);
        this.pump();
    }

    pump() {
        while (this.outQueue.length) {
            const next = this.outQueue[0];
            const inFlight = this.sent - this.acked;
            if (inFlight > 0 && inFlight + next.length > WINDOW) return;
            this.outQueue.shift();
            this.sent += next.length;
            this.write(next);
        }
    }

    request(op, extra = {}, data) {
        const rid = this.nextId++;
        return new Promise((resolve, reject) => {
            this.waiting.set(rid, { resolve, reject });
            this.frame({ op, rid, ...extra }, data);
        });
    }

    /**
     * Executa um comando. Devolve {id, done, write, end, kill, resize}.
     * options: {cmd|argv, cwd, env, timeout, stdin(Uint8Array), keepStdin, pty, cols, rows}
     */
    exec(options, onOutput = () => {}) {
        const id = this.nextId++;
        let resolve, reject;
        const done = new Promise((a, b) => { resolve = a; reject = b; });
        this.tasks.set(id, { resolve, reject, onOutput });
        const { stdin, ...head } = options;
        const input = stdin || new Uint8Array(0);
        const rest = input.length > FRAME_DATA;
        this.frame({ ...head, op: 'exec', id, keepStdin: rest || !!options.keepStdin }, rest ? new Uint8Array(0) : input);
        const write = bytes => {
            for (let at = 0; at < bytes.length; at += FRAME_DATA) {
                this.frame({ op: 'stdin', id }, bytes.subarray(at, at + FRAME_DATA));
            }
        };
        const end = () => this.frame({ op: 'eof', id });
        if (rest) { write(input); if (!options.keepStdin) end(); }
        return {
            id,
            done,
            write,
            end,
            kill: (signal = 15, force = true) => { if (this.tasks.has(id)) this.frame({ op: 'kill', id, signal, force }); },
            resize: (cols, rows) => { if (this.tasks.has(id)) this.frame({ op: 'resize', id, cols, rows }); },
        };
    }

    /** Encerra tudo que espera resposta (máquina parada). */
    fail(reason) {
        const error = new Error(reason);
        this.onFail(error);
        for (const t of this.tasks.values()) t.reject(error);
        for (const w of this.waiting.values()) w.reject(error);
        this.tasks.clear();
        this.waiting.clear();
        this.outQueue.length = 0;
    }
}
