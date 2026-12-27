// Rede do Linux: o v86 fala o protocolo WISP por um WebSocket e resolve nomes por DoH.
// Aqui os dois são atendidos dentro do próprio app, usando só as conexões que o Quil autoriza.

export const WISP_URL = 'wisp://quil.interno/';
export const DNS_HOST = 'quil.interno';

const CONNECT = 1, DATA = 2, CONTINUE = 3, CLOSE = 4;
const BUFFER = 64;

/**
 * @param backend {
 *   connect(host, port, {onData(Uint8Array), onClose()}) => Promise<{write(Uint8Array): Promise|void, close()}>,
 *   resolve(name) => Promise<string[]>   // endereços IPv4
 * }
 * @returns função que desfaz a instalação
 */
export function installNetwork(backend, scope = globalThis) {
    const RealSocket = scope.WebSocket;
    const realFetch = scope.fetch;
    const open = new Set();

    class WispSocket {
        constructor() {
            this.readyState = 0;
            this.binaryType = 'arraybuffer';
            this.streams = new Map();
            open.add(this);
            queueMicrotask(() => {
                if (this.readyState !== 0) return;
                this.readyState = 1;
                this.onopen?.({});
                this.deliver(CONTINUE, 0, u32(BUFFER));
            });
        }

        deliver(type, stream, payload) {
            if (this.readyState !== 1) return;
            const frame = new Uint8Array(5 + payload.length);
            frame[0] = type;
            new DataView(frame.buffer).setUint32(1, stream, true);
            frame.set(payload, 5);
            this.onmessage?.({ data: frame.buffer });
        }

        send(bytes) {
            const frame = new Uint8Array(bytes).slice();
            const view = new DataView(frame.buffer);
            const type = frame[0];
            const id = view.getUint32(1, true);
            if (type === CONNECT) {
                const port = view.getUint16(6, true);
                const host = new TextDecoder().decode(frame.subarray(8));
                const stream = { chain: null, packets: 0 };
                this.streams.set(id, stream);
                if (frame[5] !== 1) { this.end(id, 0x41); return; }
                stream.chain = backend.connect(host, port, {
                    onData: data => { if (this.streams.get(id) === stream) this.deliver(DATA, id, data); },
                    onClose: () => { if (this.streams.get(id) === stream) this.end(id, 0x02); },
                }).then(conn => {
                    if (this.streams.get(id) !== stream) conn.close();
                    return conn;
                });
                stream.chain.catch(() => { if (this.streams.get(id) === stream) this.end(id, 0x42); });
            } else if (type === DATA) {
                const stream = this.streams.get(id);
                if (!stream) return;
                const payload = frame.subarray(5);
                // gravações em ordem; o crédito (CONTINUE) só volta depois de gravado
                stream.chain = stream.chain.then(async conn => {
                    await conn.write(payload);
                    if (++stream.packets % (BUFFER / 2) === 0 && this.streams.get(id) === stream) {
                        queueMicrotask(() => this.deliver(CONTINUE, id, u32(BUFFER)));
                    }
                    return conn;
                });
                stream.chain.catch(() => { if (this.streams.get(id) === stream) this.end(id, 0x03); });
            } else if (type === CLOSE) {
                this.drop(id);
            }
        }

        drop(id) {
            const stream = this.streams.get(id);
            if (!stream) return;
            this.streams.delete(id);
            stream.chain?.then(c => c.close()).catch(() => {});
        }

        end(id, reason) {
            this.drop(id);
            queueMicrotask(() => this.deliver(CLOSE, id, new Uint8Array([reason])));
        }

        close() {
            for (const id of [...this.streams.keys()]) this.drop(id);
            this.readyState = 3;
            open.delete(this);
        }
    }

    scope.WebSocket = new Proxy(RealSocket || function () {}, {
        construct(target, args) {
            return String(args[0]) === WISP_URL.replace('wisp://', 'ws://') ? new WispSocket() : new target(...args);
        },
    });

    scope.fetch = async (input, init) => {
        if (String(input) !== `https://${DNS_HOST}/dns-query`) return realFetch.call(scope, input, init);
        const answer = await answerDns(new Uint8Array(init.body), backend.resolve);
        return new Response(answer, { headers: { 'content-type': 'application/dns-message' } });
    };

    return () => {
        for (const s of [...open]) s.close();
        scope.WebSocket = RealSocket;
        scope.fetch = realFetch;
    };
}

function u32(n) {
    const b = new Uint8Array(4);
    new DataView(b.buffer).setUint32(0, n, true);
    return b;
}

/** Responde uma consulta DNS (um nome, tipo A). Outros tipos recebem resposta vazia. */
export async function answerDns(query, resolve) {
    const labels = [];
    let at = 12;
    while (at < query.length && query[at] !== 0) {
        const n = query[at];
        if (n > 63) break;
        labels.push(String.fromCharCode(...query.subarray(at + 1, at + 1 + n)));
        at += n + 1;
    }
    const end = at + 5; // zero final + tipo + classe
    const type = (query[at + 1] << 8) | query[at + 2];
    let addresses = [];
    let code = 0;
    if (type === 1) {
        try {
            addresses = (await resolve(labels.join('.'))).filter(a => /^\d{1,3}(\.\d{1,3}){3}$/.test(a)).slice(0, 8);
            if (!addresses.length) code = 3;
        } catch (e) {
            code = e && e.code === 'permission_denied' ? 5 : 3;
        }
    }
    const question = query.subarray(12, end);
    const out = new Uint8Array(12 + question.length + addresses.length * 16);
    out.set(query.subarray(0, 2), 0);
    out[2] = 0x81;
    out[3] = 0x80 | code;
    out[5] = 1;
    out[7] = addresses.length;
    out.set(question, 12);
    let w = 12 + question.length;
    for (const address of addresses) {
        out.set([0xc0, 0x0c, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, ...address.split('.').map(Number)], w);
        w += 16;
    }
    return out;
}
