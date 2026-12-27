// O motor isolado no Node (WebView antigo demais): o mesmo arnês, com o mesmo contrato do motor do WebView.
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
const at = (f) => fileURLToPath(new URL('../../app/src/main/assets/runtime/' + f, import.meta.url)), arnes = readFileSync(at('isolate.js'), 'utf8');
function roda(req, parts = {}, { memoryMb = 64, timeout = 20000 } = {}) {
  const head = { source: 'const __req = ' + JSON.stringify(req) + ';\n' + arnes, memoryMb, parts: Object.entries(parts).map(([n, b]) => [n, b.length]) };
  return spawnSync(process.execPath, [at('isolate-node.js')], { input: Buffer.concat([Buffer.from(JSON.stringify(head) + '\n'), ...Object.values(parts).map((b) => Buffer.from(b))]), timeout, maxBuffer: 64e6 });
}
const saida = (r) => r.stdout.toString(), certo = (r) => { const t = saida(r); assert.equal(t[0], 'K', t + r.stderr); return JSON.parse(t.slice(1)); };
const script = (code, input = null) => ({ kind: 'script', code, input });
// (module (func (export "add") (param i32 i32) (result i32) local.get 0 local.get 1 i32.add))
const SOMA = [0, 97, 115, 109, 1, 0, 0, 0, 1, 7, 1, 96, 2, 127, 127, 1, 127, 3, 2, 1, 0, 7, 7, 1, 3, 97, 100, 100, 0, 0, 10, 9, 1, 7, 0, 32, 0, 32, 1, 106, 11];

test('script: entrada, saída e console', () => {
  const r = certo(roda(script("console.log('olá', input.n); return { dobro: input.n * 2, texto: 'ação' }", { n: 21 })));
  assert.deepEqual(r.result, { dobro: 42, texto: 'ação' }); assert.equal(r.stdout, 'olá 21\n');
});
test('o programa não vê nada do Node nem relógio de espera', () => {
  assert.equal(certo(roda(script("return [typeof process, typeof require, typeof setTimeout, typeof fetch, typeof Buffer].join()"))).result, 'undefined,undefined,undefined,undefined,undefined');
});
test('erro, memória e laço sem fim terminam cada um com o seu motivo', () => {
  assert.match(saida(roda(script("throw new TypeError('quebrou')"))), /^ETypeError: quebrou/);
  assert.equal(saida(roda(script('const a = []; for (;;) a.push(new Array(1e5).fill(Math.random()));'), {}, { memoryMb: 32 })), 'M');
  assert.equal(roda(script('for (;;);'), {}, { timeout: 1500 }).error?.code, 'ETIMEDOUT');
});
test('WebAssembly: função exportada, com os dados na ordem', () => {
  assert.equal(certo(roda({ kind: 'wasm', args: [], env: {}, files: ['a.txt'], hasStdin: true, fn: 'add', fnArgs: [2, 40] }, { wasm: SOMA, f0: [1, 2, 3], stdin: [4], random: new Uint8Array(64) })).result, 42);
});
