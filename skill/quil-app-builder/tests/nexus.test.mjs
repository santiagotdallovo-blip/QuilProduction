// Nexus (F01/F02) no validador da skill: os MESMOS casos que o Quil lê (app/src/test/.../NexusContractTest.kt consome o mesmo arquivo)
// e o pacote inteiro: contrato em quil.exports.json e/ou bloco inerte do HTML, entry, handler, runtime e duplicidade ambígua.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { validate, parseExports, checkExports, checkExportFiles, API, NEXUS_LIMITS } from '../scripts/validate.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'quil-nexus-'));
const fixture = JSON.parse(fs.readFileSync(path.join(root, 'tests/fixtures/nexus-contratos.json'), 'utf8'));

test('os casos compartilhados com o Kotlin: o validador JS e o NexusContractParser concordam em cada um', () => {
  assert.ok(fixture.cases.length > 30);
  for (const c of fixture.cases) {
    const r = parseExports(c.doc);
    assert.deepEqual(r.tools, c.validTools, `${c.name}: ferramentas aceitas`);
    assert.deepEqual(r.bad, c.badIndexes, `${c.name}: ferramentas recusadas`);
    assert.equal(r.fileProblems.length === 0, c.fileOk, `${c.name}: arquivo aceito`);
  }
});

test('os limites do JS são os do Kotlin: validador = tests/fixtures/nexus-limites.json (gerado do NexusLimits no build)', () => {
  // o fixture vem do Kotlin (tools/build-skill.py; o JVM NexusContractTest confere o Kotlin contra este mesmo arquivo): funciona
  // dentro e fora do repositório; arquivo ausente, campo a mais ou a menos e valor diferente reprovam
  const file = JSON.parse(fs.readFileSync(path.join(root, 'tests/fixtures/nexus-limites.json'), 'utf8'));
  assert.deepEqual(Object.keys(file.limits).sort(), ['entryBytes', 'fileBytes', 'schemaChars', 'schemaDepth', 'tools']);
  assert.deepEqual({ ...NEXUS_LIMITS }, file.limits);
  // os valores da referência 4.11.0 (62), conferidos também no DEX pela auditoria: mudar o limite é decisão, não acidente
  assert.deepEqual(file.limits, { fileBytes: 262144, tools: 64, schemaChars: 32768, schemaDepth: 16, entryBytes: 1000000 });
});

test('o validador aplica cada limite exatamente na fronteira (tools, esquema, profundidade, tamanho do arquivo)', () => {
  const L = NEXUS_LIMITS;
  const many = (n) => ({ schemaVersion: 1, tools: Array.from({ length: n }, (_, i) => tool({ id: `ferramenta.t${i}` })) });
  assert.equal(parseExports(many(L.tools)).fileProblems.length, 0, `${L.tools} ferramentas são aceitas`);
  assert.ok(parseExports(many(L.tools + 1)).fileProblems.some((p) => p.includes(String(L.tools))), `${L.tools + 1} ferramentas são apontadas`);
  const nest = (d) => { let s = { type: 'string' }; for (let i = 0; i < d; i++) s = { type: 'object', properties: { a: s } }; return s; };
  const deep = (d) => checkExports(JSON.parse(exportsDoc(tool({ inputSchema: nest(d) }))));
  assert.ok(!deep(L.schemaDepth - 1).some((p) => /profundidade/.test(p)), 'profundidade no limite é aceita');
  assert.ok(deep(L.schemaDepth + 1).some((p) => /profundidade/.test(p)), 'profundidade acima do limite é apontada');
  const big = (n) => checkExports(JSON.parse(exportsDoc(tool({ inputSchema: { type: 'object', description: 'x'.repeat(n) } }))));
  assert.ok(!big(L.schemaChars - 100).some((p) => /KiB/.test(p)), 'esquema abaixo do limite é aceito');
  assert.ok(big(L.schemaChars + 1).some((p) => /KiB/.test(p)), 'esquema acima do limite é apontado');
  const huge = bundle({ 'quil.exports.json': exportsDoc(tool({ description: 'y'.repeat(L.fileBytes) })), 'tools/ocr.mjs': OCR_MJS });
  assert.ok([...huge.errors, ...huge.warnings].some((p) => p.includes('quil.exports.json') && p.includes(`${L.fileBytes / 1024} KiB`)), 'arquivo acima do limite é apontado');
});

test('a permissão nexus existe no catálogo da skill e o módulo está documentado', () => {
  assert.ok(API.permissions.includes('nexus'));
  for (const fn of ['list', 'inspect', 'choose', 'invoke', 'cancel', 'bindings', 'unbind', 'history', 'watch', 'exports']) assert.ok(API.functions.includes(`nexus.${fn}`), fn);
  assert.equal(API.since.functions['nexus.invoke'], '4.11.0');
  const doc = fs.readFileSync(path.join(root, 'references/modules/nexus.md'), 'utf8');
  for (const fn of ['list', 'choose', 'invoke', 'watch', 'exports']) assert.ok(doc.includes(`Quil.nexus.${fn}`), fn);
});

const tool = (extra = {}) => ({
  id: 'imagem.ocr', version: '1.2.0', description: 'Extrai texto de uma imagem emprestada.', entry: 'tools/ocr.mjs', handler: 'extract', runtime: 'node',
  inputSchema: { type: 'object', required: ['imagem'], properties: { imagem: { type: 'string' } }, additionalProperties: false },
  outputSchema: { type: 'object', required: ['text'], properties: { text: { type: 'string' } } },
  effects: ['read_granted_file'], network: false, timeoutMs: 15000, ...extra,
});
const exportsDoc = (...tools) => JSON.stringify({ schemaVersion: 1, tools });
const OCR_MJS = 'export async function extract(input, ctx) { return { text: String(input.imagem) }; }\n';
const manifest = (extra = {}) => JSON.stringify({ id: 'com.exemplo.leitor', name: 'Leitor', version: '1.0.0', permissions: [], ...extra });

/** Pacote em pasta com o que cada teste precisa; devolve o resultado do validador. */
function bundle(files, opts) {
  const dir = tmp();
  fs.cpSync(path.join(root, 'templates/bundle'), dir, { recursive: true });
  for (const [name, text] of Object.entries(files)) {
    fs.mkdirSync(path.dirname(path.join(dir, name)), { recursive: true });
    if (text === null) fs.rmSync(path.join(dir, name), { force: true }); else fs.writeFileSync(path.join(dir, name), text);
  }
  return validate(dir, opts);
}
const mentions = (r, what) => [...r.errors, ...r.warnings].filter((m) => m.includes(what));

test('pacote com quil.exports.json correto: sem erro nenhum de contrato', () => {
  const r = bundle({ 'quil.exports.json': exportsDoc(tool()), 'tools/ocr.mjs': OCR_MJS });
  assert.deepEqual(r.errors.filter((e) => e.includes('quil.exports')), []);
});

test('pacote: entry ausente, handler que não é exportado e runtime que não combina com a extensão são ERRO', () => {
  assert.ok(mentions(bundle({ 'quil.exports.json': exportsDoc(tool()) }), 'não existe no pacote').length > 0);
  assert.ok(bundle({ 'quil.exports.json': exportsDoc(tool()), 'tools/ocr.mjs': 'export function outra() {}' }).errors.some((e) => e.includes('handler «extract»')));
  assert.ok(bundle({ 'quil.exports.json': exportsDoc(tool({ runtime: 'python' })), 'tools/ocr.mjs': OCR_MJS }).errors.some((e) => e.includes('não combina com runtime')));
});

test('contrato em bloco inerte do HTML, com o código da ferramenta no próprio HTML (#id)', () => {
  const html = (contract, code) => `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<script type="quil+json">${manifest()}</script><style>body{padding:env(safe-area-inset-top)}</style></head><body><main>x</main>
<script type="application/quil-exports+json">${contract}</script>${code}</body></html>`;
  const single = (text) => { const f = path.join(tmp(), 'a.html'); fs.writeFileSync(f, text); return validate(f); };
  const ok = single(html(exportsDoc(tool({ entry: '#ocr' })), `<script type="application/quil-tool" id="ocr">${OCR_MJS}</script>`));
  assert.deepEqual(ok.errors, []);
  // o bloco da ferramenta não existe
  assert.ok(single(html(exportsDoc(tool({ entry: '#ocr' })), '')).errors.some((e) => e.includes('quil-tool')));
  // handler que o bloco não exporta
  assert.ok(single(html(exportsDoc(tool({ entry: '#ocr' })), '<script type="application/quil-tool" id="ocr">export function outra() {}</script>')).errors.some((e) => e.includes('handler')));
  // wasm e shell não cabem num bloco
  assert.ok(single(html(exportsDoc(tool({ entry: '#ocr', runtime: 'wasm' })), '<script type="application/quil-tool" id="ocr">x</script>')).errors.some((e) => e.includes('precisa de um arquivo')));
  // dois blocos diferentes: duplicidade ambígua
  const two = html(exportsDoc(tool()), '').replace('</body>', `<script type="application/quil-exports+json">${exportsDoc(tool({ version: '2.0.0' }))}</script></body>`);
  assert.ok(single(two).errors.some((e) => e.includes('duplicidade ambígua')));
});

test('arquivo e bloco com conteúdo diferente: nenhum é aceito (duplicidade ambígua)', () => {
  const idx = fs.readFileSync(path.join(root, 'templates/bundle/index.html'), 'utf8').replace('</body>', `<script type="application/quil-exports+json">${exportsDoc(tool({ version: '9.0.0' }))}</script></body>`);
  const r = bundle({ 'index.html': idx, 'quil.exports.json': exportsDoc(tool()), 'tools/ocr.mjs': OCR_MJS });
  assert.ok(r.errors.some((e) => e.includes('duplicidade ambígua')), r.errors.join('\n'));
  // iguais (mesmo conteúdo, formatação diferente): aceitos
  const same = idx.replace('"version":"9.0.0"', '"version":"1.2.0"');
  assert.ok(!bundle({ 'index.html': same, 'quil.exports.json': JSON.stringify(JSON.parse(exportsDoc(tool())), null, 2), 'tools/ocr.mjs': OCR_MJS }).errors.some((e) => e.includes('duplicidade')));
});

test('avisos: permissão citada e não declarada, wasm fora da ABI e rede sem permissão de rede', () => {
  const r = bundle({ 'quil.exports.json': exportsDoc(tool({ permissions: ['network.internet'], network: true, runtime: 'node' })), 'tools/ocr.mjs': OCR_MJS });
  assert.ok(r.warnings.some((w) => w.includes('permissions cita «network.internet»')), r.warnings.join('\n'));
  assert.ok(r.warnings.some((w) => w.includes('network é true')));
  const w = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-nexus-'));
  fs.cpSync(path.join(root, 'templates/bundle'), w, { recursive: true });
  const wasm = Buffer.from([0, 0x61, 0x73, 0x6d, 1, 0, 0, 0]);
  fs.mkdirSync(path.join(w, 'tools'));
  fs.writeFileSync(path.join(w, 'tools/ocr.wasm'), wasm);
  fs.writeFileSync(path.join(w, 'quil.exports.json'), exportsDoc(tool({ runtime: 'wasm', entry: 'tools/ocr.wasm' })));
  const rw = validate(w);
  // 4.12.0: wasm roda; um módulo vazio não exporta o que a ABI quil-wasm/1 pede, e isso é ERRO com o motivo
  assert.ok(rw.errors.some((m) => m.includes('não exporta memory')), rw.errors.join('\n'));
  assert.ok(rw.errors.some((m) => m.includes('quil_alloc')));
  assert.ok(!rw.warnings.some((m) => m.includes('ainda não executa ferramentas wasm')));
});

/** Módulo wasm mínimo e VÁLIDO escrito à mão: exporta memory e as funções pedidas (todas () -> i32 0), importa o que for pedido. */
function wasmModule({ exports = [], imports = [] } = {}) {
  const str = (s) => [s.length, ...Buffer.from(s)];
  const sec = (id, body) => [id, body.length, ...body];
  const type = sec(1, [1, 0x60, 0, 1, 0x7f]);
  const imp = sec(2, [imports.length, ...imports.flatMap(([m, n]) => [...str(m), ...str(n), 0, 0])]);
  const fns = exports.filter((e) => e !== 'memory');
  const func = sec(3, [fns.length, ...fns.map(() => 0)]);
  const mem = sec(5, [1, 0, 1]);
  const exp = sec(7, [exports.length, ...exports.flatMap((e) => (e === 'memory' ? [...str(e), 2, 0] : [...str(e), 0, imports.length + fns.indexOf(e)]))]);
  const code = sec(10, [fns.length, ...fns.flatMap(() => [4, 0, 0x41, 0, 0x0b])]);
  return Buffer.from([0, 0x61, 0x73, 0x6d, 1, 0, 0, 0, ...type, ...(imports.length ? imp : []), ...func, ...mem, ...exp, ...code]);
}

test('wasm (ABI quil-wasm/1): função pura e comando WASI aceitos; export faltando e importação alheia são ERRO', () => {
  const pkg = (bytes, handler) => {
    const w = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-nexus-'));
    fs.cpSync(path.join(root, 'templates/bundle'), w, { recursive: true });
    fs.mkdirSync(path.join(w, 'tools'));
    fs.writeFileSync(path.join(w, 'tools/t.wasm'), bytes);
    fs.writeFileSync(path.join(w, 'quil.exports.json'), exportsDoc(tool({ runtime: 'wasm', entry: 'tools/t.wasm', handler })));
    return validate(w).errors.filter((e) => e.includes('quil.exports'));
  };
  assert.deepEqual(pkg(wasmModule({ exports: ['memory', 'quil_alloc', 'contar'], imports: [['quil', 'progress']] }), 'contar'), []);
  assert.deepEqual(pkg(wasmModule({ exports: ['memory', '_start'], imports: [['wasi_snapshot_preview1', 'fd_write']] }), '_start'), []);
  assert.ok(pkg(wasmModule({ exports: ['memory', 'contar'] }), 'contar').some((e) => e.includes('quil_alloc')));
  assert.ok(pkg(wasmModule({ exports: ['memory', 'quil_alloc'] }), 'contar').some((e) => e.includes('handler «contar»')));
  assert.ok(pkg(wasmModule({ exports: ['memory', 'quil_alloc', 'contar'], imports: [['env', 'abrir_socket']] }), 'contar').some((e) => e.includes('env.abrir_socket')));
});

test('shell: script no pacote aceito sem aviso; rede pedida e script grande demais são ERRO', () => {
  const pkg = (script, extra = {}) => {
    const w = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-nexus-'));
    fs.cpSync(path.join(root, 'templates/bundle'), w, { recursive: true });
    fs.mkdirSync(path.join(w, 'tools'));
    fs.writeFileSync(path.join(w, 'tools/t.sh'), script);
    fs.writeFileSync(path.join(w, 'quil.exports.json'), exportsDoc(tool({ runtime: 'shell', entry: 'tools/t.sh', handler: 'main', ...extra })));
    return validate(w);
  };
  const ok = pkg('read -r x; echo "{\\"ok\\":true}"\n');
  assert.deepEqual(ok.errors.filter((e) => e.includes('quil.exports')), []);
  assert.ok(!ok.warnings.some((w) => w.includes('shell')), ok.warnings.join('\n'));
  assert.ok(pkg('echo {}\n', { network: true }).errors.some((e) => e.includes('rodam sem rede')));
  assert.ok(pkg('#' + 'x'.repeat(120001) + '\n').errors.some((e) => e.includes('120 mil bytes')));
});

test('ferramenta que usa $ref, pattern grande ou profundidade demais é recusada pelo contrato', () => {
  assert.ok(checkExports(JSON.parse(exportsDoc(tool({ inputSchema: { $ref: '#/x' } })))).some((p) => p.includes('$ref')));
  let deep = { type: 'string' };
  for (let i = 0; i < 20; i++) deep = { type: 'object', properties: { a: deep } };
  assert.ok(checkExports(JSON.parse(exportsDoc(tool({ inputSchema: deep })))).some((p) => p.includes('profundidade')));
  assert.ok(checkExports(JSON.parse(exportsDoc(tool({ inputSchema: { type: 'object', description: 'x'.repeat(NEXUS_LIMITS.schemaChars) } })))).some((p) => p.includes('KiB')));
});

test('o consumidor do exemplo valida sem erro e usa só funções que existem', () => {
  for (const f of ['nexus-leitor.html', 'nexus-consumidor.html']) {
    const r = validate(path.join(root, 'examples', f));
    assert.deepEqual(r.errors, [], `${f}: ${r.errors.join(' | ')}`);
  }
});

test('checkExportFiles sem pacote não quebra com entradas estranhas', () => {
  assert.deepEqual(checkExportFiles(null, new Set(), () => null, null), []);
  assert.deepEqual(checkExportFiles({ tools: [null, 3, {}] }, new Set(), () => null, null), []);
});
