// Worker do Linux do Quil: roda a máquina virtual fora da tela do app. Conversa com o SDK por mensagens.
import { V86 } from './libv86.mjs';
import { MemoryOverlay, OpfsOverlay, QuilDisk } from './disk.js';
import { installNetwork } from './network.js';
import { createVm } from './vm.js';

const BASE = new URL('./', import.meta.url).href;
const DATA_DISK_BYTES = 2 * 1024 * 1024 * 1024;
const FLUSH_MS = 3000;

let vm = null;
let overlays = [];
let disks = [];
let flushTimer = null;
let uninstallNetwork = null;
const tasks = new Map();
const links = new Map(); // conexões de rede em andamento: cid -> {events, resolve, reject, acks}
const lookups = new Map();
let nextLink = 1;

const post = (message, transfer) => self.postMessage(message, transfer || []);

async function load(name) {
    const r = await fetch(BASE + name);
    if (!r.ok) throw new Error(`não foi possível carregar ${name} (${r.status})`);
    return r.arrayBuffer();
}

// ---------- rede: quem abre as conexões é a página, pelas APIs do Quil (com as permissões do app) ----------
const backend = {
    resolve: name => new Promise((resolve, reject) => {
        const cid = nextLink++;
        lookups.set(cid, { resolve, reject });
        post({ t: 'net.resolve', cid, name });
    }),
    connect: (host, port, events) => new Promise((resolve, reject) => {
        const cid = nextLink++;
        links.set(cid, { events, resolve, reject, acks: [] });
        post({ t: 'net.connect', cid, host, port });
    }),
};

function linkHandle(cid) {
    return {
        write: bytes => new Promise((resolve, reject) => {
            const link = links.get(cid);
            if (!link) return reject(new Error('conexão encerrada'));
            link.acks.push({ resolve, reject });
            const copy = bytes.slice();
            post({ t: 'net.send', cid, data: copy }, [copy.buffer]);
        }),
        close: () => { if (links.delete(cid)) post({ t: 'net.close', cid }); },
    };
}

function onNetwork(m) {
    if (m.t === 'net.resolved') {
        const pending = lookups.get(m.cid);
        if (!pending) return;
        lookups.delete(m.cid);
        if (m.error) pending.reject(Object.assign(new Error(m.error), { code: m.code })); else pending.resolve(m.addresses);
        return;
    }
    const link = links.get(m.cid);
    if (!link) return;
    if (m.t === 'net.connected') link.resolve(linkHandle(m.cid));
    else if (m.t === 'net.data') link.events.onData(m.data);
    else if (m.t === 'net.sent') link.acks.shift()?.resolve();
    else if (m.t === 'net.closed') {
        links.delete(m.cid);
        const error = new Error(m.error || 'conexão encerrada');
        link.reject(error);
        link.acks.forEach(a => a.reject(error));
        link.events.onClose();
    }
}

// ---------- discos ----------
async function openOverlay(directory, blocks) {
    const overlay = await OpfsOverlay.open(directory, blocks);
    overlays.push(overlay);
    return overlay;
}

// O pacote do disco (44 MB comprimidos) vem de uma vez; cada bloco é descomprimido quando o Linux pede.
// Medido no WebView: pedir bloco a bloco custava cerca de 30 ms cada e dobrava o tempo de inicialização.
function chunkReader(index, pack) {
    return async n => {
        const [offset, length] = index.blocos[n];
        const stream = new Blob([new Uint8Array(pack, offset, length)]).stream().pipeThrough(new DecompressionStream('gzip'));
        return new Uint8Array(await new Response(stream).arrayBuffer());
    };
}

async function createDisks(index, persist, pack) {
    const dataIndex = { tamanho: DATA_DISK_BYTES, bloco: index.bloco, blocos: [] };
    const readChunk = chunkReader(index, pack);
    let system, data, replaced = false;
    if (persist) {
        const root = await (await navigator.storage.getDirectory()).getDirectoryHandle('quil-linux', { create: true });
        const wanted = 'sistema-' + index.sha256.slice(0, 16);
        // imagem base nova: o disco de sistema antigo não combina mais com ela (o disco de dados é mantido)
        for await (const name of root.keys()) {
            if (name.startsWith('sistema-') && name !== wanted) { await root.removeEntry(name, { recursive: true }); replaced = true; }
        }
        system = await openOverlay(await root.getDirectoryHandle(wanted, { create: true }), index.tamanho / 4096);
        data = await openOverlay(await root.getDirectoryHandle('dados', { create: true }), DATA_DISK_BYTES / 4096);
    } else {
        system = new MemoryOverlay();
        data = new MemoryOverlay();
        overlays.push(system, data);
    }
    const onError = e => post({ t: 'fail', message: 'disco do Linux: ' + e.message });
    disks = [
        new QuilDisk(index, readChunk, system, { onError }),
        new QuilDisk(dataIndex, readChunk, data, { cacheChunks: 4, onError }),
    ];
    return { replaced };
}

async function start({ memoryMb, network, persist }) {
    if (vm) throw Object.assign(new Error('a máquina já está ligada'), { code: 'linux_running' });
    const started = performance.now();
    post({ t: 'state', state: 'loading' });
    const index = JSON.parse(new TextDecoder().decode(await load('base.json')));
    const [bios, vgaBios, kernel, initrd, wasm, pack] = await Promise.all(
        ['seabios.bin', 'vgabios.bin', 'vmlinuz-virt', 'initramfs-virt', 'v86.wasm', 'base.pack'].map(load));
    let disk;
    try {
        disk = await createDisks(index, persist, pack);
    } catch (e) {
        if (e && e.name === 'NoModificationAllowedError') {
            throw Object.assign(new Error('o disco do Linux está em uso por outra janela deste app'), { code: 'linux_busy' });
        }
        throw e;
    }
    if (network) uninstallNetwork = installNetwork(backend, self);
    post({ t: 'state', state: 'booting' });
    vm = createVm(V86, {
        wasm: async imports => (await WebAssembly.instantiate(wasm, imports)).instance.exports,
        bios, vgaBios, kernel, initrd,
        disk: disks[0], dataDisk: disks[1],
        memoryMb, network,
        onConsole: bytes => post({ t: 'console', data: bytes }),
    });
    let timer;
    const info = await Promise.race([
        vm.agent.ready,
        new Promise((_, reject) => { timer = setTimeout(() => reject(Object.assign(new Error('o Linux não respondeu em 4 minutos'), { code: 'timeout' })), 240000); }),
    ]).finally(() => clearTimeout(timer));
    flushTimer = setInterval(() => { disks.forEach(d => d.flush().catch(e => post({ t: 'fail', message: e.message }))); }, FLUSH_MS);
    post({ t: 'state', state: 'running' });
    return {
        kernel: info.kernel, alpine: info.alpine, python: info.python, memoryMb, network, persist,
        bootMs: Math.round(performance.now() - started), systemReplaced: disk.replaced,
    };
}

async function stop() {
    clearInterval(flushTimer);
    const machine = vm;
    let clean = false;
    // pede ao Linux para desligar direito (grava a lista de pacotes e desmonta os discos)
    if (machine && machine.agent.booted) clean = await machine.powerOff().catch(() => false);
    vm = null;
    uninstallNetwork?.();
    uninstallNetwork = null;
    if (machine) await machine.destroy().catch(() => {});
    for (const disk of disks) await Promise.race([disk.flush().catch(() => {}), new Promise(r => setTimeout(r, 3000))]);
    for (const overlay of overlays) { try { overlay.close(); } catch { /* já fechado */ } }
    overlays = [];
    disks = [];
    tasks.clear();
    links.clear();
    post({ t: 'state', state: 'stopped' });
    return { stopped: true, clean };
}

async function reset({ data }) {
    if (vm) throw Object.assign(new Error('desligue a máquina antes de apagar o disco'), { code: 'linux_running' });
    const root = await (await navigator.storage.getDirectory()).getDirectoryHandle('quil-linux', { create: true });
    const removed = [];
    const names = [];
    for await (const name of root.keys()) names.push(name);
    for (const name of names) {
        if (name.startsWith('sistema-') || (data && name === 'dados')) { await root.removeEntry(name, { recursive: true }); removed.push(name); }
    }
    return { removed };
}

function need() {
    if (!vm) throw Object.assign(new Error('a máquina está desligada'), { code: 'linux_stopped' });
    return vm;
}

const operations = {
    start,
    stop,
    reset,
    exec: ({ task, options, stdin }) => {
        const handle = need().agent.exec({ ...options, stdin }, (stream, data) => post({ t: 'out', task, s: stream, data }, [data.buffer]));
        tasks.set(task, handle);
        handle.done.then(
            info => { tasks.delete(task); post({ t: 'exit', task, info }); },
            error => { tasks.delete(task); post({ t: 'exit', task, error: error.message }); });
        return { task };
    },
    stdin: ({ task, data }) => { tasks.get(task)?.write(data); return {}; },
    eof: ({ task }) => { tasks.get(task)?.end(); return {}; },
    kill: ({ task, signal }) => { tasks.get(task)?.kill(signal || 15, true); return {}; },
    resize: ({ task, cols, rows }) => { tasks.get(task)?.resize(cols, rows); return {}; },
    request: async ({ op, args, data }) => {
        const r = await need().agent.request(op, args, data);
        const out = { ...r };
        if (!out.data?.length) delete out.data;
        return out;
    },
    write: async ({ path, data }) => need().writeFile(path, data),
    read: async ({ path, max }) => ({ data: await need().readFile(path, max) }),
    console: ({ data }) => { need().consoleSend(data); return {}; },
    usage: () => ({ system: disks[0]?.overlay.usedBytes ?? 0, data: disks[1]?.overlay.usedBytes ?? 0 }),
};

self.onmessage = async event => {
    const m = event.data;
    if (m.t && m.t.startsWith('net.')) { onNetwork(m); return; }
    try {
        const operation = operations[m.op];
        if (!operation) throw new Error('operação desconhecida: ' + m.op);
        const result = await operation(m.args || {});
        post({ t: 'reply', id: m.id, ok: true, result });
    } catch (e) {
        if (m.op === 'start' && e.code !== 'linux_running') await stop().catch(() => {});
        post({ t: 'reply', id: m.id, ok: false, error: String((e && e.message) || e), code: (e && e.code) || 'linux_error' });
    }
};
post({ t: 'state', state: 'ready' });
