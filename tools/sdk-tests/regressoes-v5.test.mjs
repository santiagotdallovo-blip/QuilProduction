// V5 R1–R6 (controle/kit-v5 · Master §08): regressões da 4.9.0 com controles POSITIVOS e NEGATIVOS, rodadas contra as FONTES
// (o kit verifica o APK pronto com verificar.py; aqui a mesma lógica vale antes de compilar). Sem rede, sem aparelho.
//   node --test tools/sdk-tests/regressoes-v5.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { assemble } from '../sdk-check.mjs';
import { validate, exportsName, checkModelsUsage, modelLoadCalls, compareVersions, API } from '../../skill/quil-app-builder/scripts/validate.mjs';
import { writeZip } from '../../skill/quil-app-builder/scripts/zip-lite.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const skill = path.join(root, 'skill/quil-app-builder');
const bundle = path.join(skill, 'templates/bundle');
const tmpRoot = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-reg-'));
process.on('exit', () => { try { fs.rmSync(tmpRoot, { recursive: true, force: true }); } catch (e) { /* ok */ } });

/** Cópia do bundle com o manifesto ajustado (minQuil null = sem o campo) e, se pedido, um arquivo escrito ou acrescentado. */
function scenario(tag, { file, content, append = false, minQuil = '4.9.0', permissions = [] } = {}) {
  const d = fs.mkdtempSync(path.join(tmpRoot, `${tag}-`));
  fs.cpSync(bundle, d, { recursive: true });
  const qj = path.join(d, 'quil.json');
  const cfg = JSON.parse(fs.readFileSync(qj, 'utf8'));
  if (minQuil === null) delete cfg.minQuil; else cfg.minQuil = minQuil;
  cfg.permissions = permissions;
  fs.writeFileSync(qj, JSON.stringify(cfg));
  if (file) {
    const t = path.join(d, ...file.split('/'));
    fs.mkdirSync(path.dirname(t), { recursive: true });
    fs.writeFileSync(t, append ? fs.readFileSync(t, 'utf8') + '\n' + content : content);
  }
  return d;
}
const issues = (r) => [...r.errors, ...r.warnings].join('\n').toLowerCase();
const has = (r, re) => re.test(issues(r));
const listFiles = (d, base = d) => fs.readdirSync(d, { withFileTypes: true }).flatMap((e) => (e.isDirectory() ? listFiles(path.join(d, e.name), base)
  : [{ name: path.relative(base, path.join(d, e.name)).split(path.sep).join('/'), data: fs.readFileSync(path.join(d, e.name)) }]));
const toQuil = (d) => { const f = path.join(tmpRoot, `${path.basename(d)}.quil`); fs.writeFileSync(f, writeZip(listFiles(d))); return f; };
const sampleNnapi = 'async function inferir(){const m=await Quil.models.load("modelo.onnx",{accelerator:"nnapi"});return m.report()}';

// ------------------------------------------------------------------------------------------------ controles que já passavam
test('C01–C05 controles: bundle aceito; notas e relatório inválidos recusados; relatório vazio aceito', () => {
  assert.deepEqual(validate(scenario('control')).errors, []);
  assert.ok(validate(scenario('badnotes', { file: 'quil.development.json', content: '{invalid' })).errors.length);
  assert.ok(validate(scenario('syntax', { file: 'invalido.mjs', content: 'export const valor =' })).errors.length);
  assert.deepEqual(validate(scenario('report', { file: 'quil.limitations.json', content: '{"schemaVersion":1,"items":[]}' })).errors, []);
  assert.ok(validate(scenario('invalid', { file: 'quil.limitations.json', content: '{invalid' })).errors.length);
});

// ------------------------------------------------------------------------------------------------ R1: tensor chamado _meta
/** O SDK montado como o app monta, com uma ponte que responde a models.load e models.run. */
function sdkWith(outputs) {
  const bridge = {
    postMessage(message) {
      const { m, id } = JSON.parse(message);
      const result = m === 'models.load' ? { sid: 'abc', inputs: [], outputs: [], accelerator: { effective: 'cpu' } }
        : m === 'models.run' ? { outputs, ms: 8, runMs: 4 } : {};
      this.onmessage({ data: JSON.stringify({ id, ok: true, result }) });
    },
  };
  const win = { addEventListener() {}, __quilNative: bridge };
  const sandbox = { window: win, console, TextEncoder, TextDecoder, atob, btoa, URL, setTimeout, clearTimeout, document: { readyState: 'loading', addEventListener() {} }, HTMLAnchorElement: class {} }; // sem navigator, como a bateria do kit
  vm.createContext(sandbox);
  vm.runInContext(assemble(), sandbox, { filename: 'quil-sdk.js', timeout: 5000 });
  return win.Quil;
}
const b64 = (arr) => Buffer.from(new Uint8Array(arr.buffer, arr.byteOffset, arr.byteLength)).toString('base64');
const run = async (outputs) => { const Quil = sdkWith(outputs); const m = await Quil.models.load('modelo.onnx', { accelerator: 'cpu' }); return { Quil, out: await m.run({ X: { path: 'x.raw', dims: [1], type: 'float32' } }) }; };

test('R1 saídas _meta e Y chegam por arquivo: o tensor do modelo não é sobrescrito pelos tempos', async () => {
  const { Quil, out } = await run([{ name: '_meta', dims: [1], type: 'float32', path: 'tensor.raw' }, { name: 'Y', dims: [1], type: 'float32', path: 'y.raw' }]);
  assert.equal(out._meta.path, 'tensor.raw');
  assert.equal(out.Y.path, 'y.raw');
  assert.deepEqual(Object.keys(out).sort(), ['Y', '_meta']);
  assert.deepEqual(JSON.parse(JSON.stringify(Quil.models.timing(out))), { ms: 8, runMs: 4 }, 'os tempos saem por models.timing');
});

test('R1 saídas _meta e Y chegam em memória, com os valores certos', async () => {
  const { Quil, out } = await run([{ name: '_meta', dims: [2], type: 'float32', b64: b64(new Float32Array([7, 9])) }, { name: 'Y', dims: [1], type: 'float32', b64: b64(new Float32Array([3.5])) }]);
  assert.deepEqual(Array.from(out._meta.data), [7, 9]);
  assert.deepEqual(Array.from(out.Y.data), [3.5]);
  assert.equal(Quil.models.timing(out).runMs, 4);
});

test('R1 controle positivo: sem saída _meta, `_meta` continua trazendo os tempos (compatibilidade), não enumerável', async () => {
  const { Quil, out } = await run([{ name: 'Y', dims: [1], type: 'float32', path: 'y.raw' }]);
  assert.deepEqual(JSON.parse(JSON.stringify(out._meta)), { ms: 8, runMs: 4 });
  assert.deepEqual(Object.keys(out), ['Y']);
  assert.equal(Quil.models.timing({}), null, 'objeto que não veio de run() não tem tempos');
  assert.equal(Quil.models.timing(null), null);
});

test('R1 negativo: um tensor chamado __proto__ vira saída comum e não troca o protótipo', async () => {
  const { out } = await run([{ name: '__proto__', dims: [1], type: 'float32', path: 'p.raw' }, { name: 'Y', dims: [1], type: 'float32', path: 'y.raw' }]);
  assert.ok(Object.prototype.hasOwnProperty.call(out, '__proto__'));
  assert.equal(out.Y.path, 'y.raw');
  assert.equal(Object.getOwnPropertyDescriptor(out, '__proto__').value.path, 'p.raw');
});

// ------------------------------------------------------------------------------------------------ R2: NNAPI, permissão, versão mínima
test('R2a nnapi explícito sem a permissão accelerator é ERRO (e o texto diz o remédio)', () => {
  const r = validate(scenario('perm', { file: 'app.js', content: sampleNnapi, append: true }));
  assert.ok(r.errors.some((e) => /exige a permissão "accelerator"/.test(e) && /auto/.test(e)), r.errors.join('|'));
});

test('R2b nnapi e report() com minQuil menor que 4.9.0 é ERRO; sem minQuil, aviso', () => {
  const r = validate(scenario('version', { file: 'app.js', content: sampleNnapi, append: true, minQuil: '3.0.0', permissions: ['accelerator'] }));
  assert.ok(r.errors.some((e) => /minQuil": "3\.0\.0"/.test(e) && /4\.9\.0/.test(e)), r.errors.join('|'));
  const none = validate(scenario('nomin', { file: 'app.js', content: sampleNnapi, append: true, minQuil: null, permissions: ['accelerator'] }));
  assert.deepEqual(none.errors.filter((e) => /minQuil/.test(e)), []);
  assert.ok(none.warnings.some((w) => /não declara minQuil/.test(w) && /4\.9\.0/.test(w)), none.warnings.join('|'));
  const low = validate(scenario('report-only', { file: 'app.js', content: 'async function f(){const m=await Quil.models.load("a.onnx");return m.report()}', append: true, minQuil: '4.8.0' }));
  assert.ok(low.errors.some((e) => /report\(\)/.test(e)), 'report() sozinho já exige 4.9.0: ' + low.errors.join('|'));
});

test('C06 nnapi com permissão e versão corretas é aceito, sem aviso de accelerator ausente', () => {
  const r = validate(scenario('correct', { file: 'app.js', content: sampleNnapi, append: true, permissions: ['accelerator'] }));
  assert.deepEqual(r.errors, []);
  assert.equal(has(r, /accelerator.*(não está declarada|ausente)/), false);
});

test('C07 cpu, xnnpack e auto NÃO exigem a permissão accelerator', () => {
  for (const mode of ['cpu', 'xnnpack', 'auto']) {
    const r = validate(scenario(`m-${mode}`, { file: 'app.js', content: `async function inferir(){return Quil.models.load("modelo.onnx",{accelerator:"${mode}"})}`, append: true }));
    assert.deepEqual(r.errors, [], `${mode}: ${r.errors.join('|')}`);
    assert.equal(has(r, /accelerator.*(não está declarada|ausente)/), false, mode);
  }
  assert.deepEqual(validate(scenario('sem-opcao', { file: 'app.js', content: 'async function f(){return Quil.models.load("a.onnx")}', append: true, minQuil: '3.5.0' })).errors, []);
});

test('R2 negativo: valor desconhecido de accelerator, npuOnly fora do nnapi e valor calculado', () => {
  const bad = validate(scenario('bad-acc', { file: 'app.js', content: 'Quil.models.load("a.onnx",{accelerator:"gpu"})', append: true }));
  assert.ok(bad.errors.some((e) => /«gpu» não existe/.test(e)), bad.errors.join('|'));
  const npu = validate(scenario('npu-cpu', { file: 'app.js', content: 'Quil.models.load("a.onnx",{accelerator:"xnnpack", npuOnly:true})', append: true }));
  assert.ok(npu.errors.some((e) => /npuOnly só vale/.test(e) && /bad_args/.test(e)), npu.errors.join('|'));
  const dyn = validate(scenario('dyn', { file: 'app.js', content: 'const modo = Math.random() > 0.5 ? "nnapi" : "cpu"; Quil.models.load("a.onnx",{accelerator: modo})', append: true }));
  assert.deepEqual(dyn.errors, []);
  assert.ok(dyn.warnings.some((w) => /calculado/.test(w)), dyn.warnings.join('|'));
  assert.deepEqual(modelLoadCalls('Quil.models.load("x(.onnx", { accelerator: "auto" /* ) */ }); // Quil.models.load("y")'), ['"x(.onnx", { accelerator: "auto"   }']);
});

test('R2 negativo: Quil.errors.report() não é a sessão do modelo, e comentário não conta', () => {
  assert.deepEqual(checkModelsUsage('Quil.errors.report(e); Quil.models.load("a.onnx")', { minQuil: '3.5.0' }), []);
  assert.deepEqual(checkModelsUsage('// Quil.models.load("a",{accelerator:"nnapi"})\nQuil.fs.list()', { minQuil: '3.0.0' }), []);
});

// ------------------------------------------------------------------------------------------------ R3: modelos imersivos
const inlineManifest = (html) => JSON.parse(/<script[^>]*type=["']quil\+json["'][^>]*>([\s\S]*?)<\/script>/i.exec(html)[1]);

test('R3 os modelos oficiais (HTML único e bundle) e todos os exemplos declaram display "immersive"', () => {
  assert.equal(inlineManifest(fs.readFileSync(path.join(skill, 'templates/single.html'), 'utf8')).display, 'immersive');
  assert.equal(JSON.parse(fs.readFileSync(path.join(bundle, 'quil.json'), 'utf8')).display, 'immersive');
  const examples = fs.readdirSync(path.join(skill, 'examples'));
  assert.ok(examples.length >= 7);
  for (const f of examples) assert.equal(inlineManifest(fs.readFileSync(path.join(skill, 'examples', f), 'utf8')).display, 'immersive', f);
});

test('R3 negativo: valor de display inválido é avisado; a instrução de criação manda declarar immersive', () => {
  const d = scenario('disp');
  const qj = path.join(d, 'quil.json');
  fs.writeFileSync(qj, JSON.stringify({ ...JSON.parse(fs.readFileSync(qj, 'utf8')), display: 'fullscreen' }));
  assert.ok(validate(d).warnings.some((w) => /"display" deve ser/.test(w)));
  assert.match(fs.readFileSync(path.join(root, 'tools/fragmentos/instrucao-criacao.md'), 'utf8'), /"display": "immersive"/);
});

// ------------------------------------------------------------------------------------------------ R4: quil.exports.json x arquivos
const tool = { id: 'imagem.ocr', version: '1.2.0', description: 'OCR local', entry: 'tools/ausente.mjs', handler: 'extract', runtime: 'js', inputSchema: { type: 'object' }, outputSchema: { type: 'object' }, effects: [], network: false, timeoutMs: 15000 };
const provider = (tag, t = tool, files = {}) => {
  const d = scenario(tag, { file: 'quil.exports.json', content: JSON.stringify({ schemaVersion: 1, tools: [t] }) });
  for (const [rel, data] of Object.entries(files)) { fs.mkdirSync(path.dirname(path.join(d, rel)), { recursive: true }); fs.writeFileSync(path.join(d, rel), data); }
  return d;
};

test('R4a/R4b ferramenta com entry ausente é recusada na pasta E no pacote .quil', () => {
  const d = provider('provider');
  for (const target of [d, toQuil(d)]) {
    const r = validate(target);
    assert.ok(r.errors.some((e) => /tools\[0\]\.entry «tools\/ausente\.mjs» não existe/.test(e) && /imagem\.ocr/.test(e)), r.errors.join('|'));
  }
});

test('C08 ferramenta com módulo e handler exportado é aceita (pasta e pacote)', () => {
  const d = provider('ok', tool, { 'tools/ausente.mjs': "export function extract(){return {text:'ok'}}" });
  assert.deepEqual(validate(d).errors, []);
  assert.deepEqual(validate(toQuil(d)).errors, []);
});

test('R4 handler ausente, runtime incompatível, wasm falso, esquema malformado e rede sem permissão', () => {
  const noHandler = validate(provider('nohandler', tool, { 'tools/ausente.mjs': 'export function outra(){}' }));
  assert.ok(noHandler.errors.some((e) => /handler «extract» não é exportado/.test(e)), noHandler.errors.join('|'));
  const wrongRuntime = validate(provider('rt', { ...tool, runtime: 'python' }, { 'tools/ausente.mjs': 'export function extract(){}' }));
  assert.ok(wrongRuntime.errors.some((e) => /não combina com runtime "python"/.test(e)), wrongRuntime.errors.join('|'));
  const fakeWasm = validate(provider('wasm', { ...tool, runtime: 'wasm', entry: 'tools/m.wasm' }, { 'tools/m.wasm': 'não sou wasm de verdade' }));
  assert.ok(fakeWasm.errors.some((e) => /não é um módulo WebAssembly/.test(e)), fakeWasm.errors.join('|'));
  // 4.12.0 (ABI quil-wasm/1): só o cabeçalho não basta; o módulo precisa exportar memory, quil_alloc e o handler
  const headerOnly = validate(provider('wasm-vazio', { ...tool, runtime: 'wasm', entry: 'tools/m.wasm' }, { 'tools/m.wasm': Buffer.from([0, 0x61, 0x73, 0x6d, 1, 0, 0, 0]) }));
  assert.ok(headerOnly.errors.some((e) => /não exporta memory/.test(e)) && headerOnly.errors.some((e) => /quil_alloc/.test(e)), headerOnly.errors.join('|'));
  // módulo mínimo válido: tipo () -> i32, duas funções (quil_alloc, extract), memória de 1 página e os três exports
  const str = (t) => [t.length, ...Buffer.from(t)];
  const sec = (id, body) => [id, body.length, ...body];
  const real = Buffer.from([0, 0x61, 0x73, 0x6d, 1, 0, 0, 0, ...sec(1, [1, 0x60, 0, 1, 0x7f]), ...sec(3, [2, 0, 0]), ...sec(5, [1, 0, 1]),
    ...sec(7, [3, ...str('memory'), 2, 0, ...str('quil_alloc'), 0, 0, ...str('extract'), 0, 1]), ...sec(10, [2, 4, 0, 0x41, 0, 0x0b, 4, 0, 0x41, 0, 0x0b])]);
  const goodWasm = validate(provider('wasm-ok', { ...tool, runtime: 'wasm', entry: 'tools/m.wasm' }, { 'tools/m.wasm': real }));
  assert.deepEqual(goodWasm.errors, []);
  const py = validate(provider('py', { ...tool, runtime: 'python', entry: 'tools/o.py' }, { 'tools/o.py': 'def extract(x):\n    return x\n' }));
  assert.deepEqual(py.errors, []);
  const badSchema = validate(provider('schema', { ...tool, inputSchema: { type: 'texto', properties: { a: {} }, required: ['b'] } }, { 'tools/ausente.mjs': 'export function extract(){}' }));
  assert.ok(badSchema.errors.some((e) => /inputSchema\.type/.test(e)) && badSchema.errors.some((e) => /required cita «b»/.test(e)), badSchema.errors.join('|'));
  const net = validate(provider('net', { ...tool, network: true }, { 'tools/ausente.mjs': 'export function extract(){}' }));
  assert.ok(net.warnings.some((w) => /network é true/.test(w)), net.warnings.join('|'));
});

test('R4 formas de exportar reconhecidas (ES e CommonJS) e recusadas (só importar, comentário, outro nome)', () => {
  for (const code of ['export function extract(){}', 'export async function extract(){}', 'export const extract = () => 1', 'const f=()=>1; export { f as extract }',
    'export { extract, outra }', 'exports.extract = function(){}', 'module.exports = { extract }', 'module.exports.extract = () => 1']) assert.ok(exportsName(code, 'extract'), code);
  for (const code of ['function extract(){}', '// export function extract(){}', 'export function extractor(){}', 'const f=1; export { extract as outra }', "import { extract } from './x.mjs'", 'export default function extract(){}']) assert.equal(exportsName(code, 'extract'), false, code);
});

// ------------------------------------------------------------------------------------------------ R5: schema, guia e validador em sincronia
test('R5 o schema do manifesto declara created, display e zoom com os mesmos valores do validador e do guia', () => {
  const schema = JSON.parse(fs.readFileSync(path.join(skill, 'schemas/quil.schema.json'), 'utf8'));
  assert.ok(!/Quil 3/.test(schema.title), schema.title);
  assert.deepEqual(schema.properties.display.enum, ['standard', 'immersive']);
  assert.deepEqual(schema.properties.zoom.enum, ['fixed', 'page']);
  const re = new RegExp(schema.properties.created.pattern);
  assert.ok(re.test('2026-03-01T12:00:00Z') && re.test('2026-03-01T09:00-03:00') && !re.test('2026-03-01') && !re.test('2026-03-01T12:00:00'));
  const guide = fs.readFileSync(path.join(skill, 'references/manifest.md'), 'utf8');
  const table = guide.split('| Campo |')[1].split('\n').slice(2).map((l) => /^\|\s*`([^`]+)`/.exec(l)).filter(Boolean).map((m) => m[1].split('.')[0].split(' / ')[0]);
  assert.deepEqual([...new Set(table)].sort(), Object.keys(schema.properties).sort(), 'campos do guia (manifest.md) x schema');
});

test('R5 exemplos válidos de ferramentas e o relatório vazio passam pelo validador', () => {
  assert.deepEqual(validate(provider('ex', tool, { 'tools/ausente.mjs': 'export function extract(){}' })).errors, []);
  assert.deepEqual(validate(scenario('empty-report', { file: 'quil.limitations.json', content: '{"schemaVersion":1,"items":[]}' })).errors, []);
});

// ------------------------------------------------------------------------------------------------ R6: versão de entrada por API e por opção
test('R6 o catálogo registra a versão EXATA (não "4.0.0 ou mais novo") por método, função e opção', () => {
  const cat = JSON.parse(fs.readFileSync(path.join(root, 'app/src/main/assets/sdk-catalog.json'), 'utf8'));
  assert.equal(cat.sinceExact, true);
  assert.equal(cat.methods['models.report'], '4.9.0');
  assert.equal(cat.methods['accounts.connect'], '4.7.0');
  assert.equal(cat.methods['packages.confirm'], '4.8.0', 'a 4.9.0 dizia 4.0.0 (o piso agrupado); o fonte da 4.8.0 é que o traz');
  assert.equal(cat.methods['models.load'], '3.5.0');
  const at400 = Object.values(cat.methods).filter((v) => v === '4.0.0').length;
  assert.ok(at400 < 30, `só os métodos que de fato entraram na 4.0.0 ficam em 4.0.0 (eram 118 agrupados): ${at400}`);
  assert.equal(cat.optionsSince['models.load#accelerator'], '4.9.0');
  assert.equal(cat.optionsSince['manifest#display'], '4.8.0');
  assert.equal(cat.functionsSince['models.timing'], '4.10.0');
  assert.equal(cat.functionsSince['packages.verify'], '4.8.0');
  assert.deepEqual(API.since.options, cat.optionsSince);
  assert.deepEqual(API.since.functions, cat.functionsSince);
  for (const f of Object.keys(cat.functionsSince)) assert.ok(cat.functions.includes(f), `função inexistente na tabela: ${f}`);
});

test('R6 minQuil abaixo da versão de entrada de uma função é avisado; função testada antes do uso não é', () => {
  const sem = validate(scenario('since-low', { file: 'app.js', content: 'Quil.accounts.connect({provider:"x"})', append: true, minQuil: '3.0.0' }));
  assert.ok(sem.warnings.some((w) => /minQuil": "3\.0\.0"/.test(w) && /Quil\.accounts\.connect\(\) \(4\.7\.0\)/.test(w)), sem.warnings.join('|'));
  const guarded = validate(scenario('since-guard', { file: 'app.js', content: 'if (Quil.accounts) { Quil.accounts.connect({provider:"x"}) }', append: true, minQuil: '3.0.0' }));
  assert.equal(guarded.warnings.some((w) => /sem testar se existe/.test(w)), false, guarded.warnings.join('|'));
  const ok = validate(scenario('since-ok', { file: 'app.js', content: 'Quil.accounts.connect({provider:"x"})', append: true, minQuil: '4.7.0' }));
  assert.equal(ok.warnings.some((w) => /sem testar se existe/.test(w)), false);
  const exact = validate(scenario('since-exact', { file: 'app.js', content: 'Quil.packages.verify({id:1})', append: true, minQuil: '4.7.9' }));
  assert.ok(exact.warnings.some((w) => /Quil\.packages\.verify\(\) \(4\.8\.0\)/.test(w)), 'a versão 4.8.0 exata, não "4.0.0 ou mais nova": ' + exact.warnings.join('|'));
});

test('R6 compareVersions compara número a número (4.10.0 > 4.9.0)', () => {
  assert.equal(compareVersions('4.10.0', '4.9.0'), 1);
  assert.equal(compareVersions('4.9.0', '4.10.0'), -1);
  assert.equal(compareVersions('4.9', '4.9.0'), 0);
  assert.equal(compareVersions('3.5.0', '4.0.0'), -1);
});
