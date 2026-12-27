// Discos para a máquina x86 (v86) do Quil: um disquete de arranque do FreeDOS e um disco C: com os arquivos do usuário.
// Sem DOM: roda igual na página e no teste em Node (tools/abridor/testar.mjs).

const SECTOR = 512;
const enc = text => Uint8Array.from(text, c => c.charCodeAt(0) & 255);

/** Nomes no formato 8.3 do DOS, sem repetir dentro da mesma pasta: "Meu Jogo.exe" -> "MEUJOGO.EXE", "relatorio final.txt" -> "RELATO~1.TXT". */
export function shortNames(names) {
    const used = new Set();
    const out = new Map();
    const clean = s => s.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toUpperCase().replace(/[^A-Z0-9_\-~!#$%&'(){}@^`]/g, '');
    for (const name of names) {
        const dot = name.lastIndexOf('.');
        const rawBase = dot > 0 ? name.slice(0, dot) : name;
        const ext = clean(dot > 0 ? name.slice(dot + 1) : '').slice(0, 3);
        const base = clean(rawBase) || 'ARQ';
        let candidate = base.slice(0, 8);
        const lossless = base.length <= 8 && base === rawBase.toUpperCase();
        for (let n = 1; used.has(candidate + '.' + ext) || (!lossless && base.length > 8 && n === 1); n++) {
            const tail = '~' + n;
            candidate = base.slice(0, 8 - tail.length) + tail;
            if (!used.has(candidate + '.' + ext)) break;
        }
        used.add(candidate + '.' + ext);
        out.set(name, ext ? candidate + '.' + ext : candidate);
    }
    return out;
}

/** Árvore a partir de {caminho: Uint8Array}. */
function tree(files) {
    const root = { dirs: new Map(), files: new Map() };
    for (const [path, data] of Object.entries(files)) {
        const parts = path.split('/').filter(Boolean);
        const leaf = parts.pop();
        if (!leaf) continue;
        let at = root;
        for (const p of parts) {
            if (!at.dirs.has(p)) at.dirs.set(p, { dirs: new Map(), files: new Map() });
            at = at.dirs.get(p);
        }
        at.files.set(leaf, data);
    }
    return root;
}

/** Grava um volume FAT12/FAT16 em [img] a partir do setor [start]. Devolve {caminho original: caminho 8.3 com \}. */
function writeVolume(img, start, g, files, bootSector) {
    const at = start * SECTOR;
    const view = new DataView(img.buffer, img.byteOffset);
    img.set(bootSector || new Uint8Array(SECTOR), at);
    // BPB
    if (!bootSector) { img.set([0xeb, 0x3c, 0x90], at); img.set(enc('QUIL    '), at + 3); }
    view.setUint16(at + 11, SECTOR, true); img[at + 13] = g.perCluster; view.setUint16(at + 14, g.reserved, true); img[at + 16] = 2;
    view.setUint16(at + 17, g.rootEntries, true); view.setUint16(at + 19, g.sectors < 65536 ? g.sectors : 0, true); img[at + 21] = g.media;
    view.setUint16(at + 22, g.fatSectors, true); view.setUint16(at + 24, g.perTrack, true); view.setUint16(at + 26, g.heads, true);
    view.setUint32(at + 28, start, true); view.setUint32(at + 32, g.sectors < 65536 ? 0 : g.sectors, true);
    img[at + 36] = g.media === 0xf8 ? 0x80 : 0; img[at + 38] = 0x29; view.setUint32(at + 39, 0x20261221, true);
    img.set(enc('QUIL       '), at + 43); img.set(enc(g.bits === 12 ? 'FAT12   ' : 'FAT16   '), at + 54); img[at + 510] = 0x55; img[at + 511] = 0xaa;

    const fatAt = at + g.reserved * SECTOR;
    const rootAt = fatAt + 2 * g.fatSectors * SECTOR;
    const dataAt = rootAt + g.rootEntries * 32;
    const clusterBytes = g.perCluster * SECTOR;
    const clusters = Math.floor((g.sectors - g.reserved - 2 * g.fatSectors - g.rootEntries / 16) / g.perCluster);
    let next = 2;
    const setFat = (n, v) => {
        for (let copy = 0; copy < 2; copy++) {
            const f = fatAt + copy * g.fatSectors * SECTOR;
            if (g.bits === 16) { view.setUint16(f + n * 2, v, true); continue; }
            const o = f + n + (n >> 1);
            const old = view.getUint16(o, true);
            view.setUint16(o, n & 1 ? (old & 0xf) | ((v & 0xfff) << 4) : (old & 0xf000) | (v & 0xfff), true);
        }
    };
    const end = g.bits === 16 ? 0xffff : 0xfff;
    setFat(0, (end & ~0xff) | g.media); setFat(1, end);
    const allocate = bytes => {
        const count = Math.max(1, Math.ceil(bytes / clusterBytes));
        if (next + count > clusters + 2) throw Object.assign(new Error('os arquivos não cabem no disco'), { code: 'too_large' });
        const first = next;
        for (let i = 0; i < count; i++) setFat(first + i, i === count - 1 ? end : first + i + 1);
        next += count;
        return first;
    };
    const offset = cluster => dataAt + (cluster - 2) * clusterBytes;
    const entry = (o, name, attr, cluster, size) => {
        const dot = name.lastIndexOf('.');
        const base = name[0] === '.' ? name : (dot > 0 ? name.slice(0, dot) : name), ext = name[0] === '.' ? '' : (dot > 0 ? name.slice(dot + 1) : '');
        img.set(enc(base.padEnd(8).slice(0, 8) + ext.padEnd(3).slice(0, 3)), o);
        img[o + 11] = attr;
        view.setUint16(o + 22, 0x6000, true); view.setUint16(o + 24, ((2026 - 1980) << 9) | (12 << 5) | 21, true);
        view.setUint16(o + 26, cluster, true); view.setUint32(o + 28, size, true);
    };
    const map = {};
    const fill = (node, dirAt, capacity, parent, self, longPath, dosPath) => {
        const names = shortNames([...node.dirs.keys(), ...node.files.keys()]);
        if (names.size + (self ? 2 : 0) > capacity) throw Object.assign(new Error('arquivos demais numa pasta'), { code: 'too_large' });
        let o = dirAt;
        if (self) { entry(o, '.', 0x10, self, 0); o += 32; entry(o, '..', 0x10, parent, 0); o += 32; }
        for (const [name, child] of node.dirs) {
            const count = child.dirs.size + child.files.size + 2;
            const cluster = allocate(count * 32);
            const real = Math.max(1, Math.ceil(count * 32 / clusterBytes)) * clusterBytes / 32;
            entry(o, names.get(name), 0x10, cluster, 0); o += 32;
            fill(child, offset(cluster), real, self || 0, cluster, longPath + name + '/', dosPath + names.get(name) + '\\');
        }
        for (const [name, data] of node.files) {
            const cluster = data.length ? allocate(data.length) : 0;
            if (cluster) img.set(data, offset(cluster));
            entry(o, names.get(name), 0x20, cluster, data.length); o += 32;
            map[longPath + name] = dosPath + names.get(name);
        }
    };
    fill(tree(files), rootAt, g.rootEntries, 0, 0, '', '\\');
    return map;
}

/** Disquete de 1,44 MB que arranca o FreeDOS. [boot] = setor de arranque original; [files] = KERNEL.SYS, COMMAND.COM... */
export function floppy(boot, files) {
    const img = new Uint8Array(2880 * SECTOR);
    const g = { bits: 12, sectors: 2880, perCluster: 1, reserved: 1, fatSectors: 9, rootEntries: 224, media: 0xf0, perTrack: 18, heads: 2 };
    writeVolume(img, 0, g, files, boot);
    return img;
}

/** Disco rígido (MBR + uma partição FAT16) com os arquivos do usuário. Devolve {image, map}. */
export function hardDisk(files, freeBytes = 32 * 1024 * 1024) {
    const HEADS = 16, TRACK = 63;
    const total = Object.values(files).reduce((n, d) => n + d.length + 4096, 0) + freeBytes;
    const cylinders = Math.min(1023, Math.max(41, Math.ceil(total * 1.05 / SECTOR / (HEADS * TRACK))));
    const diskSectors = cylinders * HEADS * TRACK;
    if (total > diskSectors * SECTOR) throw Object.assign(new Error('mais de 500 MB: grande demais para o DOS'), { code: 'too_large' });
    const start = TRACK;
    const sectors = diskSectors - start;
    let perCluster = 1;
    while (sectors / perCluster > 65000) perCluster *= 2;
    const fatSectors = Math.ceil((sectors / perCluster + 2) * 2 / SECTOR);
    const image = new Uint8Array(diskSectors * SECTOR);
    const view = new DataView(image.buffer);
    const chs = lba => { const c = Math.floor(lba / (HEADS * TRACK)), h = Math.floor(lba / TRACK) % HEADS, s = lba % TRACK + 1; return [h, s | ((c >> 2) & 0xc0), c & 255]; };
    image.set([0x80, ...chs(start), sectors < 65536 ? 4 : 6, ...chs(diskSectors - 1)], 446);
    view.setUint32(454, start, true); view.setUint32(458, sectors, true); image[510] = 0x55; image[511] = 0xaa;
    const g = { bits: 16, sectors, perCluster, reserved: 1, fatSectors, rootEntries: 512, media: 0xf8, perTrack: TRACK, heads: HEADS };
    const map = writeVolume(image, start, g, files, null);
    return { image, map };
}

/** Comandos do arranque: entra na pasta do programa e o executa. [command] já em 8.3, ex.: "\\JOGO\\JOGO.EXE". */
export function startup(command, args = '') {
    const slash = command.lastIndexOf('\\');
    const dir = command.slice(0, slash) || '\\';
    const exe = command.slice(slash + 1);
    const lines = ['@echo off', 'set PATH=A:\\;C:\\', 'set TEMP=C:\\', 'set COMSPEC=A:\\COMMAND.COM', 'C:'];
    if (exe) lines.push('cd ' + dir, 'cls', (/\.bat$/i.test(exe) ? 'call ' : '') + exe + (args ? ' ' + args : ''));
    return enc(lines.join('\r\n') + '\r\n');
}

export function bootFiles(system, command, args) {
    return Object.assign({}, system, {
        'FDCONFIG.SYS': enc('LASTDRIVE=Z\r\nBUFFERS=20\r\nFILES=40\r\nDOS=HIGH\r\nSHELL=A:\\COMMAND.COM A:\\ /E:1024 /P=A:\\INICIO.BAT\r\n'),
        'INICIO.BAT': startup(command, args),
    });
}

export const text = enc;
