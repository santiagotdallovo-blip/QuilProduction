// Disco do Linux do Quil: base somente leitura (blocos comprimidos no APK) + camada de escrita por app.
// Interface esperada pelo v86: byteLength, load(), get(), set(), get_buffer().

export const BLOCK = 4096;

/** Camada de escrita em memória (testes e modo descartável). */
export class MemoryOverlay {
    constructor() { this.blocks = new Map(); }
    has(i) { return this.blocks.has(i); }
    read(i) { return this.blocks.get(i); }
    write(i, data) { this.blocks.set(i, data.slice()); }
    flush() {}
    close() {}
    get usedBytes() { return this.blocks.size * BLOCK; }
}

/**
 * Camada persistente no OPFS (só em Worker): "dados" guarda os blocos em sequência e "mapa" guarda,
 * para cada posição, o número do bloco do disco (+1). O mapa é gravado depois do dado.
 */
export class OpfsOverlay {
    static async open(directory, blocks) {
        const dataFile = await directory.getFileHandle('dados', { create: true });
        const mapFile = await directory.getFileHandle('mapa', { create: true });
        const data = await dataFile.createSyncAccessHandle();
        let map;
        try { map = await mapFile.createSyncAccessHandle(); } catch (e) { data.close(); throw e; }
        return new OpfsOverlay(data, map, blocks);
    }

    constructor(data, map, blocks) {
        this.data = data;
        this.map = map;
        this.slots = new Map();
        const size = map.getSize();
        const entries = new Uint32Array(Math.floor(size / 4));
        map.read(new Uint8Array(entries.buffer), { at: 0 });
        const complete = Math.floor(data.getSize() / BLOCK);
        let count = 0;
        // entradas além do fim dos dados (queda no meio de uma gravação) são descartadas
        while (count < entries.length && count < complete && entries[count] > 0 && entries[count] <= blocks) {
            this.slots.set(entries[count] - 1, count);
            count++;
        }
        this.count = count;
    }

    has(i) { return this.slots.has(i); }

    read(i) {
        const out = new Uint8Array(BLOCK);
        this.data.read(out, { at: this.slots.get(i) * BLOCK });
        return out;
    }

    write(i, block) {
        let slot = this.slots.get(i);
        const fresh = slot === undefined;
        if (fresh) slot = this.count;
        const n = this.data.write(block, { at: slot * BLOCK });
        if (n !== BLOCK) throw new Error('quota_exceeded: sem espaço para o disco do Linux');
        if (fresh) {
            this.map.write(new Uint8Array(new Uint32Array([i + 1]).buffer), { at: slot * 4 });
            this.slots.set(i, slot);
            this.count++;
        }
    }

    flush() { this.data.flush(); this.map.flush(); }
    close() { try { this.flush(); } finally { this.data.close(); this.map.close(); } }
    get usedBytes() { return this.count * BLOCK; }
}

export class QuilDisk {
    /**
     * @param index índice do pacote ({bloco, tamanho, blocos})
     * @param readChunk (n) => Promise<Uint8Array> com o bloco n já descomprimido
     * @param overlay camada de escrita
     */
    constructor(index, readChunk, overlay, { cacheChunks = 96, onError } = {}) {
        this.byteLength = index.tamanho;
        this.chunkSize = index.bloco;
        this.present = index.blocos;
        this.readChunk = readChunk;
        this.overlay = overlay;
        this.cache = new Map();
        this.cacheChunks = cacheChunks;
        this.queue = Promise.resolve();
        this.onError = onError || (e => console.error('disco do Linux:', e));
        this.onload = undefined;
        this.onprogress = undefined;
    }

    load() { if (this.onload) this.onload(Object.create(null)); }
    get_buffer(done) { done(); }
    get_state() { throw new Error('salvar estado da máquina não é suportado com este disco'); }
    set_state() { throw new Error('restaurar estado da máquina não é suportado com este disco'); }

    async chunk(n) {
        let data = this.cache.get(n);
        if (data) {
            this.cache.delete(n);
            this.cache.set(n, data);
            return data;
        }
        data = this.present[n] ? await this.readChunk(n) : new Uint8Array(this.chunkSize);
        if (data.length !== this.chunkSize) throw new Error(`bloco ${n} com tamanho inesperado (${data.length})`);
        this.cache.set(n, data);
        if (this.cache.size > this.cacheChunks) this.cache.delete(this.cache.keys().next().value);
        return data;
    }

    async baseBlock(i) {
        const at = i * BLOCK;
        const data = await this.chunk(Math.floor(at / this.chunkSize));
        const start = at % this.chunkSize;
        return data.subarray(start, start + BLOCK);
    }

    enqueue(work) {
        this.queue = this.queue.then(work).catch(this.onError);
    }

    get(offset, length, done) {
        this.enqueue(async () => {
            const out = new Uint8Array(length);
            let pos = 0;
            while (pos < length) {
                const at = offset + pos;
                const i = Math.floor(at / BLOCK);
                const inner = at % BLOCK;
                const n = Math.min(BLOCK - inner, length - pos);
                const block = this.overlay.has(i) ? this.overlay.read(i) : await this.baseBlock(i);
                out.set(block.subarray(inner, inner + n), pos);
                pos += n;
            }
            done(out);
        });
    }

    get_and_cache(offset, length, done) { this.get(offset, length, done); }

    /** Leitura síncrona usada pelo v86 para descobrir a geometria: só responde o que já está em memória. */
    get_from_cache(offset, length) {
        const i = Math.floor(offset / BLOCK);
        const inner = offset % BLOCK;
        if (inner + length > BLOCK) return undefined;
        if (this.overlay.has(i)) return this.overlay.read(i).slice(inner, inner + length);
        const data = this.cache.get(Math.floor(offset / this.chunkSize));
        const start = offset % this.chunkSize;
        return data ? data.slice(start, start + length) : undefined;
    }

    set(offset, data, done) {
        const copy = data.slice();
        this.enqueue(async () => {
            let pos = 0;
            while (pos < copy.length) {
                const at = offset + pos;
                const i = Math.floor(at / BLOCK);
                const inner = at % BLOCK;
                const n = Math.min(BLOCK - inner, copy.length - pos);
                let block;
                if (n === BLOCK) {
                    block = copy.subarray(pos, pos + n);
                } else {
                    block = (this.overlay.has(i) ? this.overlay.read(i) : await this.baseBlock(i)).slice();
                    block.set(copy.subarray(pos, pos + n), inner);
                }
                this.overlay.write(i, block);
                pos += n;
            }
            done();
        });
    }

    async flush() {
        await this.queue;
        this.overlay.flush();
    }
}
