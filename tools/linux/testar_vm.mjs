// Testa o Linux do Quil no computador (Node), com os mesmos módulos que rodam no app.
//
// Uso: node tools/linux/testar_vm.mjs <pasta-do-pacote-v86> <pasta-da-imagem> <roteiro.json> [memoriaMB]
//   roteiro: [{"nome": "...", "cmd": "...", "espera": "regex opcional", "timeout": ms}]
import fs from 'node:fs';
import net from 'node:net';
import dns from 'node:dns/promises';
import zlib from 'node:zlib';
import path from 'node:path';
import { pathToFileURL, fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const assets = path.resolve(here, '../../app/src/main/assets/linux');
const load = name => import(pathToFileURL(path.join(assets, name)).href);
const [v86Dir, imageDir, scriptFile, memory = '256'] = process.argv.slice(2);
const { V86 } = await import(pathToFileURL(path.join(v86Dir, 'build/libv86.mjs')).href);
const { QuilDisk, MemoryOverlay } = await load('disk.js');
const { installNetwork } = await load('network.js');
const { createVm } = await load('vm.js');

const index = JSON.parse(fs.readFileSync(path.join(imageDir, 'base.json'), 'utf8'));
const pack = fs.openSync(path.join(imageDir, 'base.pack'), 'r');
const readChunk = async n => {
    const [offset, size] = index.blocos[n];
    const raw = Buffer.alloc(size);
    fs.readSync(pack, raw, 0, size, offset);
    return new Uint8Array(zlib.gunzipSync(raw));
};
const arrayBuffer = file => { const b = fs.readFileSync(file); return b.buffer.slice(b.byteOffset, b.byteOffset + b.length); };
const wasmBytes = fs.readFileSync(path.join(v86Dir, 'build/v86.wasm'));
const traffic = { connections: [], names: [], received: 0 };

installNetwork({
    resolve: async name => { traffic.names.push(name); return (await dns.resolve4(name)); },
    connect: (host, port, events) => new Promise((resolve, reject) => {
        traffic.connections.push(`${host}:${port}`);
        const socket = net.connect({ host, port });
        socket.once('error', reject);
        socket.once('connect', () => {
            socket.on('data', d => { traffic.received += d.length; events.onData(new Uint8Array(d)); });
            socket.on('close', () => events.onClose());
            socket.on('error', () => events.onClose());
            resolve({ write: bytes => new Promise(done => socket.write(bytes, done)), close: () => socket.destroy() });
        });
    }),
});

const overlay = new MemoryOverlay();
const disk = new QuilDisk(index, readChunk, overlay);
const dataOverlay = new MemoryOverlay();
const dataDisk = new QuilDisk({ tamanho: 2 * 1024 ** 3, bloco: index.bloco, blocos: [] }, readChunk, dataOverlay, { cacheChunks: 4 });
let consoleText = '';
const started = Date.now();
const vm = createVm(V86, {
    wasm: async imports => (await WebAssembly.instantiate(wasmBytes, imports)).instance.exports,
    bios: arrayBuffer(process.env.BIOS_DIR + '/seabios.bin'),
    vgaBios: arrayBuffer(process.env.BIOS_DIR + '/vgabios.bin'),
    kernel: arrayBuffer(path.join(imageDir, 'vmlinuz-virt')),
    initrd: arrayBuffer(path.join(imageDir, 'initramfs-virt')),
    disk,
    dataDisk,
    memoryMb: Number(memory),
    network: true,
    onConsole: bytes => { consoleText += Buffer.from(bytes).toString(); },
});

const boot = setTimeout(() => {
    console.log('TEMPO ESGOTADO no boot. Console:\n' + consoleText.slice(-3000));
    process.exit(1);
}, 240_000);
const ready = await vm.agent.ready;
clearTimeout(boot);
console.log(`agente pronto em ${((Date.now() - started) / 1000).toFixed(1)} s: ${JSON.stringify({ kernel: ready.kernel, alpine: ready.alpine, python: ready.python })}`);

let failures = 0;
for (const step of JSON.parse(fs.readFileSync(scriptFile, 'utf8'))) {
    const t = Date.now();
    let result;
    if (step.arquivo) {
        try {
            const data = new Uint8Array(step.arquivo).map((_, i) => (i * 31 + 7) & 255);
            await vm.writeFile('/root/ida-e-volta.bin', data);
            const back = await vm.readFile('/root/ida-e-volta.bin');
            const same = back.length === data.length && back.every((v, i) => v === data[i]);
            result = { code: same ? 0 : 1, out: `${back.length} bytes ${same ? 'iguais' : 'DIFERENTES'}` };
        } catch (e) { result = { code: 1, out: e.message }; }
    } else if (step.http) {
        try {
            const r = await vm.agent.request('http', step.http);
            result = { code: 0, out: `${r.status} ${Buffer.from(r.data).toString()}` };
        } catch (e) { result = { code: 1, out: e.message }; }
    } else {
        const out = [];
        const task = vm.agent.exec({ cmd: step.cmd, timeout: step.timeout || 120000, pty: !!step.pty, stdin: step.stdin ? new TextEncoder().encode(step.stdin) : undefined },
            (stream, data) => out.push(Buffer.from(data)));
        const exit = await task.done;
        result = { code: exit.code, out: Buffer.concat(out).toString(), timedOut: exit.timedOut };
    }
    const expected = step.espera ? new RegExp(step.espera).test(result.out) : true;
    const ok = expected && result.code === (step.codigo ?? 0);
    if (!ok) failures++;
    console.log(`${ok ? 'OK   ' : 'FALHA'} ${step.nome} [${((Date.now() - t) / 1000).toFixed(1)} s, saida ${result.code}${result.timedOut ? ', tempo esgotado' : ''}]`);
    const text = result.out.trim();
    if (text) console.log('      ' + (ok ? text.slice(0, 300) : text.slice(-1500)).replace(/\n/g, '\n      '));
}
const stats = await vm.agent.request('stats');
console.log(`memoria livre ${(stats.memory.available / 1048576).toFixed(0)} de ${(stats.memory.total / 1048576).toFixed(0)} MB; disco livre ${(stats.disk.free / 1048576).toFixed(0)} MB; gravado na camada ${(overlay.usedBytes / 1048576).toFixed(1)} MB`);
console.log(`rede: ${traffic.names.length} consultas DNS, ${traffic.connections.length} conexoes, ${(traffic.received / 1048576).toFixed(1)} MB recebidos`);
console.log(failures ? `${failures} FALHA(S)` : 'TODOS OS PASSOS PASSARAM');
if (process.env.MOSTRAR_CONSOLE) console.log(consoleText.slice(-2000));
const t0 = Date.now();
const clean = await vm.powerOff();
console.log(`desligamento ${clean ? 'limpo' : 'SEM confirmacao'} em ${((Date.now() - t0) / 1000).toFixed(1)} s`);
await disk.flush(); await dataDisk.flush();
await vm.destroy();
// religa com os mesmos discos: não pode precisar recuperar o sistema de arquivos
const t1 = Date.now();
const again = createVm(V86, {
    wasm: async imports => (await WebAssembly.instantiate(wasmBytes, imports)).instance.exports,
    bios: arrayBuffer(process.env.BIOS_DIR + '/seabios.bin'), vgaBios: arrayBuffer(process.env.BIOS_DIR + '/vgabios.bin'),
    kernel: arrayBuffer(path.join(imageDir, 'vmlinuz-virt')), initrd: arrayBuffer(path.join(imageDir, 'initramfs-virt')),
    disk: new QuilDisk(index, readChunk, overlay), dataDisk: new QuilDisk({ tamanho: 2 * 1024 ** 3, bloco: index.bloco, blocos: [] }, readChunk, dataOverlay),
    memoryMb: Number(memory), network: false,
});
await again.agent.ready;
const recovery = await again.run(['/bin/sh', '-c', "dmesg | grep -ci 'recovery'; cat /run/boot.log | tail -3"]);
const dirty = Number(recovery.stdout.split('\n')[0]) > 0;
console.log(`religou em ${((Date.now() - t1) / 1000).toFixed(1)} s; recuperacao de disco: ${dirty ? 'SIM' : 'nao'}`);
console.log('      ' + recovery.stdout.trim().split(String.fromCharCode(10)).join(' | '));
if (dirty) failures++;
await again.destroy();
process.exit(failures ? 1 : 0);
