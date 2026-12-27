// Teste no computador: arranca o FreeDOS no v86 do Quil com um disco feito por abridor/dos.js e confere a tela.
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
const A = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../app/src/main/assets');
const dos = await import(pathToFileURL(path.join(A, 'runtimes/abridor/dos.js')).href);
const { V86 } = await import(pathToFileURL(path.join(A, 'linux/libv86.mjs')).href);
const ab = f => { const b = fs.readFileSync(path.join(A, f)); return b.buffer.slice(b.byteOffset, b.byteOffset + b.length); };
const u8 = f => new Uint8Array(ab(f));
const system = Object.fromEntries(['KERNEL.SYS', 'COMMAND.COM', 'FDAPM.COM', 'MEM.EXE', 'MORE.EXE', 'XCOPY.EXE', 'ATTRIB.COM'].map(n => [n, u8('runtimes/abridor/dos-' + n)]));
// programa .COM mínimo: mov ah,9 / mov dx,msg / int 21h / ret  (imprime o texto)
const com = msg => { const t = dos.text(msg + '\r\n$'); return Uint8Array.from([0xb4, 9, 0xba, 8, 1, 0xcd, 0x21, 0xc3, ...t]); };
const { image, map } = dos.hardDisk({
    'Meu Programa/programa de teste.com': com('OLA DO PROGRAMA DOS'),
    'Meu Programa/leia-me final.txt': dos.text('texto do arquivo\r\n'),
    'Meu Programa/rodar.bat': dos.text('@echo off\r\ndir /b\r\ntype LEIA-M~1.TXT\r\nPROGRA~1.COM\r\nMEM\r\necho gravado> saida.txt\r\ntype saida.txt\r\necho FIM-OK\r\n'),
});
console.log(map);
const fda = dos.floppy(u8('runtimes/abridor/dos-boot.bin'), dos.bootFiles(system, map['Meu Programa/rodar.bat']));
const wasm = ab('linux/v86.wasm');
const vm = new V86({
    wasm_fn: async i => (await WebAssembly.instantiate(wasm, i)).instance.exports,
    memory_size: 32 << 20, vga_memory_size: 2 << 20, bios: { buffer: ab('linux/seabios.bin') }, vga_bios: { buffer: ab('linux/vgabios.bin') },
    fda: { buffer: fda.buffer }, hda: { buffer: image.buffer }, boot_order: 0x321, autostart: true, disable_speaker: true, acpi: false,
});
const rows = []; const rowOf = r => rows[r] || (rows[r] = Array(80).fill(' ')); const all = new Set();
vm.add_listener('screen-put-char', ([r, c, ch]) => { rowOf(r)[c] = String.fromCharCode(ch); });
const t0 = Date.now();
while (Date.now() - t0 < 60000) {
    await new Promise(r => setTimeout(r, 500));
    const s = rows.map(r => (r || []).join('').trimEnd()).join('\n');
    if (s.includes('FIM-OK')) break;
}
const s = rows.slice(0, 25).map(r => (r || []).join('').trimEnd()).join('\n');
console.log(s); console.log('ms', Date.now() - t0);
const ok = ['OLA DO PROGRAMA DOS', 'texto do arquivo', 'gravado', 'FIM-OK'].every(x => s.includes(x));
console.log(ok ? 'OK' : 'FALHOU'); process.exit(ok ? 0 : 1);
