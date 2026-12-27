// O arnês isolate.js no Node isolado do Quil, para quando o WebView é antigo demais e não traz o motor JavaScript isolado (4.13.0).
// Entrada: uma linha JSON {source, parts: [[nome, tamanho]…], memoryMb} e os bytes das partes. Saída: K + o JSON do arnês, M (memória) ou E + o erro.
'use strict';
const fs = require('fs'), { Worker } = require('worker_threads');
const all = fs.readFileSync(0), cut = all.indexOf(10), head = JSON.parse(all.toString('utf8', 0, cut)), parts = {};
let at = cut + 1;
for (const [name, size] of head.parts) { parts[name] = new Uint8Array(all.subarray(at, at + size)); at += size; }
function end(text) {
  const b = Buffer.from(text); let off = 0;
  while (off < b.length) try { off += fs.writeSync(1, b, off, b.length - off); } catch (e) { if (e.code !== 'EAGAIN' && e.code !== 'EINTR') throw e; }
  process.exit(0);
}
// o programa fica num contexto sem nada do Node, como no motor do WebView; o limite de memória é o da linha de execução, e o de tempo é do Quil
const w = new Worker(`
  const { workerData: d, parentPort } = require('worker_threads'), vm = require('vm');
  const box = vm.createContext(Object.create(null));
  box.android = { consumeNamedDataAsArrayBuffer: (n) => { const p = d.parts[n]; delete d.parts[n]; return p ? Promise.resolve(p.buffer) : Promise.reject(new Error('sem ' + n)); } };
  Promise.resolve().then(() => vm.runInContext(d.source, box, { filename: 'programa.js' })).then((t) => parentPort.postMessage('K' + t), (e) => parentPort.postMessage('E' + (e && e.message !== undefined ? (e.name || 'Error') + ': ' + e.message : String(e))));
`, { eval: true, workerData: { source: head.source, parts }, resourceLimits: { maxOldGenerationSizeMb: head.memoryMb, maxYoungGenerationSizeMb: 16 } });
w.on('message', end);
w.on('error', (e) => end(e && e.code === 'ERR_WORKER_OUT_OF_MEMORY' ? 'M' : 'E' + (e && e.message)));
w.on('exit', () => end('EO programa terminou sem devolver nada'));
