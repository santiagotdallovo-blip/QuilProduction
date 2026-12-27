// Nexus (V5 F01/F02, Quil 4.11.0): o SDK `Quil.nexus` montado como o app o monta, e os executores de ferramenta (tool-host.mjs e
// tool-host.py) rodando de verdade, em processos separados, contra uma ponte falsa que registra cada pedido.
// Sem rede e sem aparelho: o que depende do Android (processo isolado, permissão, diálogo) está em NexusTest (instrumentado).
//   node --test tools/sdk-tests/nexus.test.mjs
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { spawnSync } from 'node:child_process';
import { assemble, kotlinMethods } from '../sdk-check.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const assets = path.join(root, 'app/src/main/assets');
const nexusKt = path.join(root, 'app/src/main/java/com/santiovox/quilproduction/nexus');
const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-nexus-sdk-'));
process.on('exit', () => { try { fs.rmSync(tmp, { recursive: true, force: true }); } catch (e) { /* ok */ } });

// ------------------------------------------------------------------------------------------------ o SDK
/** O SDK montado, com uma ponte que responde por `reply(method, params)` e deixa o teste empurrar eventos. */
function sdk(reply) {
  const sent = [];
  const bridge = {
    postMessage(message) {
      const msg = JSON.parse(message);
      sent.push(msg);
      Promise.resolve().then(async () => {
        let r;
        try { r = await reply(msg.m, msg.p || {}, (ev, sid, d) => bridge.onmessage({ data: JSON.stringify({ ev, sid, d }) })); } catch (e) {
          bridge.onmessage({ data: JSON.stringify({ id: msg.id, ok: false, error: { code: e.code || 'error', message: e.message } }) });
          return;
        }
        bridge.onmessage({ data: JSON.stringify({ id: msg.id, ok: true, result: r === undefined ? {} : r }) });
      });
    },
  };
  const win = { addEventListener() {}, __quilNative: bridge };
  const quiet = { ...console, error() {} };
  const sandbox = { window: win, console: quiet, TextEncoder, TextDecoder, atob, btoa, URL, setTimeout, clearTimeout, document: { readyState: 'loading', addEventListener() {} }, HTMLAnchorElement: class {} }; // sem navigator, como a bateria do kit
  vm.createContext(sandbox);
  vm.runInContext(assemble(), sandbox, { filename: 'quil-sdk.js', timeout: 5000 });
  return { Quil: win.Quil, sent, push: (ev, sid, d) => bridge.onmessage({ data: JSON.stringify({ ev, sid, d }) }) };
}
// os objetos do SDK nascem noutro contexto (vm): compara-se o JSON, não os protótipos
const plain = (x) => JSON.parse(JSON.stringify(x));
const rejects = async (p, code) => { try { await p; } catch (e) { assert.equal(e.code, code, e.message); return e; } assert.fail(`esperava ${code}`); };

test('o SDK expõe exatamente as dez funções do Quil.nexus e a versão é a do app', () => {
  const { Quil } = sdk(() => ({}));
  assert.deepEqual(Object.keys(Quil.nexus).sort(), ['bindings', 'cancel', 'choose', 'exports', 'history', 'inspect', 'invoke', 'list', 'unbind', 'watch']);
  const gradle = fs.readFileSync(path.join(root, 'app/build.gradle.kts'), 'utf8');
  assert.equal(Quil.version, /versionName = "([\d.]+)"/.exec(gradle)[1]);
});

test('invoke: manda ferramenta, entrada, provedor e arquivos como handle (texto ou arquivo escolhido), com um callId aceito pelo Quil', async () => {
  const { Quil, sent } = sdk((m, p) => (m === 'nexus.invoke' ? { output: { text: 'olá' }, callId: p.callId, ms: 12 } : {}));
  const r = await Quil.nexus.invoke('imagem.ocr', { lang: 'por' }, { provider: 'app-a', files: { imagem: { handle: 'h_1', name: 'foto.png' }, outra: 'h_2' }, timeoutMs: 9000 });
  assert.equal(r.output.text, 'olá');
  const call = sent.find((s) => s.m === 'nexus.invoke').p;
  assert.equal(call.tool, 'imagem.ocr');
  assert.deepEqual(call.input, { lang: 'por' });
  assert.equal(call.provider, 'app-a');
  assert.deepEqual(call.files, { imagem: 'h_1', outra: 'h_2' });
  assert.equal(call.timeoutMs, 9000);
  // o Kotlin só aceita ids [A-Za-z0-9_-]{6,40}: o SDK gera dentro dessa regra, e o Kotlin tem a mesma regra escrita
  assert.match(call.callId, /^[A-Za-z0-9_-]{6,40}$/);
  assert.ok(/\[A-Za-z0-9_-\]\{6,40\}/.test(fs.readFileSync(path.join(nexusKt, 'NexusModule.kt'), 'utf8')), 'a regra do callId mudou no Kotlin');
  // sem entrada, vai {}
  await Quil.nexus.invoke('imagem.ocr');
  assert.deepEqual(sent.filter((s) => s.m === 'nexus.invoke')[1].p.input, {});
});

test('invoke: {path} abre o arquivo privado do próprio app, empresta só a esta chamada e fecha o handle no fim (também se a chamada falhar)', async () => {
  for (const fail of [false, true]) {
    const { Quil, sent } = sdk((m, p) => {
      if (m === 'fs.openRead') return { handle: 'h_' + p.path.replace(/\W/g, ''), name: 'a.png', size: 3, mime: 'image/png' };
      if (m === 'nexus.invoke') { if (fail) { const e = new Error('não escolhido'); e.code = 'not_chosen'; throw e; } return { output: {}, callId: p.callId }; }
      return {};
    });
    const run = Quil.nexus.invoke('imagem.ocr', {}, { files: { imagem: { path: 'fotos/a.png' }, outra: 'h_x' } });
    if (fail) await rejects(run, 'not_chosen'); else await run;
    await new Promise((r) => setTimeout(r, 10));
    assert.deepEqual(plain(sent.find((s) => s.m === 'fs.openRead').p), { path: 'fotos/a.png', scope: 'private' });
    assert.deepEqual(plain(sent.find((s) => s.m === 'nexus.invoke').p.files), { imagem: 'h_fotosapng', outra: 'h_x' });
    assert.deepEqual(plain(sent.filter((s) => s.m === 'files.close').map((s) => s.p)), [{ handle: 'h_fotosapng' }], 'só o handle aberto pelo SDK é fechado; o do app não');
  }
  // arquivo que não abre: o erro chega e nenhum handle fica aberto
  const { Quil, sent } = sdk((m, p) => { if (m === 'fs.openRead' && p.path === 'nao-existe.png') { const e = new Error('Arquivo não encontrado'); e.code = 'not_found'; throw e; } if (m === 'fs.openRead') return { handle: 'h_ok' }; return {}; });
  await rejects(Quil.nexus.invoke('imagem.ocr', {}, { files: { a: { path: 'ok.png' }, b: { path: 'nao-existe.png' } } }), 'not_found');
  await new Promise((r) => setTimeout(r, 10));
  assert.ok(!sent.some((s) => s.m === 'nexus.invoke'));
  assert.deepEqual(plain(sent.filter((s) => s.m === 'files.close').map((s) => s.p)), [{ handle: 'h_ok' }]);
});

test('invoke: o progresso chega ao onProgress, inclusive o que vem antes da resposta, e a escuta termina com a chamada', async () => {
  const seen = [];
  const { Quil, push } = sdk(async (m, p, emit) => {
    if (m !== 'nexus.invoke') return {};
    emit('nexus.progress', 'nx_' + p.callId, { callId: p.callId, fraction: 0.25, text: 'lendo' });
    emit('nexus.progress', 'nx_' + p.callId, { callId: p.callId, fraction: 1, text: 'fim' });
    return { output: {}, callId: p.callId };
  });
  const r = await Quil.nexus.invoke('imagem.ocr', {}, { callId: 'chamada-1', onProgress: (x) => seen.push(x) });
  assert.deepEqual(plain(seen), [{ fraction: 0.25, text: 'lendo' }, { fraction: 1, text: 'fim' }]);
  assert.equal(r.callId, 'chamada-1');
  push('nexus.progress', 'nx_chamada-1', { fraction: 0.5, text: 'tarde' }); // depois do fim ninguém escuta mais
  assert.equal(seen.length, 2);
  // um onProgress que lança não derruba a chamada
  const ok = await Quil.nexus.invoke('imagem.ocr', {}, { callId: 'chamada-2', onProgress: () => { throw new Error('bug do app'); } });
  assert.equal(ok.callId, 'chamada-2');
});

test('invoke: AbortSignal cancela no Quil; sinal já abortado nem chega à ponte; o erro do Quil chega com o código', async () => {
  let release;
  const gate = new Promise((r) => { release = r; });
  const { Quil, sent } = sdk(async (m, p) => {
    if (m === 'nexus.invoke') { await gate; const e = new Error('Chamada cancelada'); e.code = 'cancelled'; throw e; }
    return { cancelled: true };
  });
  const ctl = new AbortController();
  const pending = Quil.nexus.invoke('imagem.ocr', {}, { callId: 'abortar-1', signal: ctl.signal });
  await new Promise((r) => setTimeout(r, 20));
  ctl.abort();
  await new Promise((r) => setTimeout(r, 20));
  assert.deepEqual(plain(sent.filter((s) => s.m === 'nexus.cancel').map((s) => s.p)), [{ callId: 'abortar-1' }]);
  release();
  await rejects(pending, 'cancelled');
  const before = sent.length;
  const done = new AbortController();
  done.abort();
  await rejects(Quil.nexus.invoke('imagem.ocr', {}, { signal: done.signal }), 'cancelled');
  assert.equal(sent.length, before, 'um sinal já abortado não pode chamar a ponte');
});

test('os códigos de erro do Nexus chegam ao app como QuilError.code (not_chosen, revoked, permission_denied...)', async () => {
  for (const code of ['not_chosen', 'revoked', 'provider_gone', 'permission_denied', 'bad_input', 'cycle', 'network_blocked']) {
    const { Quil } = sdk(() => { const e = new Error('mensagem de ' + code); e.code = code; throw e; });
    const e = await rejects(Quil.nexus.invoke('imagem.ocr'), code);
    assert.equal(e.name, 'QuilError');
  }
});

test('list, inspect, choose, cancel, bindings, unbind e history repassam os parâmetros e devolvem só o que importa', async () => {
  const { Quil, sent } = sdk((m) => ({
    'nexus.list': { revision: 'abc', generatedAt: 1, tools: [{ id: 'imagem.ocr', ready: true }] },
    'nexus.inspect': { tool: 'imagem.ocr', providers: [], binding: null },
    'nexus.choose': { provider: { id: 'a', name: 'A', version: '1.0.0' }, remembered: true },
    'nexus.cancel': { cancelled: true },
    'nexus.bindings': { bindings: [{ tool: 'imagem.ocr' }] },
    'nexus.unbind': { removed: true },
    'nexus.history': { calls: [{ id: 'x', ok: true }] },
    'nexus.exports': { declares: true, enabled: true, tools: [], problems: [], revision: 'r' },
  }[m]));
  assert.equal((await Quil.nexus.list({ tool: 'imagem.ocr', onlyReady: true, schemas: true })).tools[0].id, 'imagem.ocr');
  assert.deepEqual(plain(sent.find((s) => s.m === 'nexus.list').p), { tool: 'imagem.ocr', onlyReady: true, schemas: true });
  await Quil.nexus.list();
  assert.deepEqual(plain(sent.filter((s) => s.m === 'nexus.list')[1].p), { onlyReady: false, schemas: false });
  assert.equal((await Quil.nexus.inspect('imagem.ocr', { provider: 'a' })).tool, 'imagem.ocr');
  assert.equal((await Quil.nexus.choose('imagem.ocr')).remembered, true);
  assert.equal(await Quil.nexus.cancel('x'), true);
  assert.equal((await Quil.nexus.bindings()).length, 1);
  assert.equal(await Quil.nexus.unbind('imagem.ocr'), true);
  assert.equal((await Quil.nexus.history({ tool: 'imagem.ocr', limit: 5 }))[0].id, 'x');
  assert.deepEqual(plain(sent.find((s) => s.m === 'nexus.history').p), { tool: 'imagem.ocr', limit: 5 });
  assert.equal((await Quil.nexus.exports()).declares, true);
});

test('watch: recebe as mudanças do catálogo e stop fecha o fluxo', async () => {
  const got = [];
  const { Quil, sent, push } = sdk((m) => (m === 'nexus.watch' ? { sid: 'w1', revision: 'r0' } : {}));
  const w = await Quil.nexus.watch((e) => got.push(e));
  assert.equal(w.revision, 'r0');
  push('nexus.catalog', 'w1', { revision: 'r1', changes: [{ kind: 'removed', app: 'Leitor', tool: 'imagem.ocr' }] });
  push('outro.evento', 'w1', { ignorado: true });
  assert.deepEqual(plain(got), [{ revision: 'r1', changes: [{ kind: 'removed', app: 'Leitor', tool: 'imagem.ocr' }] }]);
  await w.stop();
  assert.ok(sent.some((s) => s.m === 'stream.close' && s.p.sid === 'w1'));
});

test('cada método nexus.* do SDK existe no Kotlin, e só nexus.exports dispensa a permissão', () => {
  const kotlin = kotlinMethods().filter((m) => m.startsWith('nexus.'));
  const { Quil } = sdk(() => ({}));
  assert.deepEqual(kotlin.sort(), Object.keys(Quil.nexus).map((k) => `nexus.${k}`).sort());
  const src = fs.readFileSync(path.join(nexusKt, 'NexusModule.kt'), 'utf8');
  const free = [...src.matchAll(/m\["(nexus\.\w+)"\]\s*=\s*BridgeMethod\s*\{/g)].map((m) => m[1]);
  assert.deepEqual(free, ['nexus.exports']);
  const guarded = [...src.matchAll(/m\["(nexus\.\w+)"\]\s*=\s*BridgeMethod\(QuilPermission\.NEXUS\)/g)].map((m) => m[1]);
  assert.equal(guarded.length, 9);
});

// ------------------------------------------------------------------------------------------------ o executor em Node
/** Roda tool-host.mjs num processo Node de verdade; `quil.call` falso é síncrono e devolve [resultado, Buffer], como o do Quil. */
function runNode({ source, esm = true, handler = 'extract', input = {}, files = {}, ocr = { text: 'olá', confidence: 91 } }) {
  const harness = path.join(tmp, `h-${Math.random().toString(36).slice(2)}.mjs`);
  const cfg = { source, esm, handler, input, files: Object.fromEntries(Object.entries(files).map(([k, v]) => [k, Buffer.from(v).toString('base64')])), ocr };
  fs.writeFileSync(harness, `
const cfg = JSON.parse(process.env.NX);
const calls = [];
const none = Buffer.alloc(0);
globalThis.quil = { call(method, params, data) {
  calls.push({ method, params, data: data === undefined ? undefined : Buffer.from(data).toString('utf8') });
  switch (method) {
    case 'tool.source': return [{ handler: cfg.handler, esm: cfg.esm, runtime: 'node', call: { id: 'c1', tool: 'imagem.ocr', version: '1.0.0', consumer: { name: 'Texto da Foto' } } }, Buffer.from(cfg.source)];
    case 'tool.input': return [{}, Buffer.from(JSON.stringify(cfg.input))];
    case 'file.info': { const b = Buffer.from(cfg.files[params.handle] || '', 'base64'); return [{ name: params.handle + '.png', size: b.length, mime: 'image/png' }, none]; }
    case 'file.read': { const b = Buffer.from(cfg.files[params.handle] || '', 'base64').subarray(params.offset, params.offset + params.length); return [{ size: b.length }, b]; }
    case 'ocr.recognize': return [cfg.ocr, none];
    case 'nexus.invoke': return [{ output: { aninhado: true } }, none];
    default: return [{}, none];
  }
} };
process.on('exit', () => { process.stdout.write('\\n@@' + JSON.stringify({ calls, code: process.exitCode || 0 })); });
await import(${JSON.stringify(pathToFileURL(path.join(assets, 'nexus/tool-host.mjs')).href)});
`);
  const r = spawnSync(process.execPath, [harness], { encoding: 'utf8', env: { ...process.env, NX: JSON.stringify(cfg) }, timeout: 20000 });
  const tail = (r.stdout || '').split('\n@@')[1];
  assert.ok(tail, `sem relatório do executor: ${r.stderr}`);
  const rep = JSON.parse(tail);
  return { ...rep, stderr: r.stderr, result: (() => { const c = rep.calls.find((x) => x.method === 'tool.result'); return c ? JSON.parse(c.data) : undefined; })(), error: rep.calls.find((x) => x.method === 'tool.error')?.params };
}
const has = (rep, method) => rep.calls.filter((c) => c.method === method);

test('executor Node: módulo ESM com ctx.progress, ctx.file e ctx.ocr devolve o resultado por tool.result', () => {
  const rep = runNode({
    source: `export async function extract(input, ctx) {
      ctx.progress(0.1, 'lendo');
      const f = ctx.file(input.imagem);
      const bytes = f.readAll();
      const r = await ctx.ocr(input.imagem, { lang: 'por' });
      ctx.progress(7, 'x'.repeat(500));
      return { text: r.text, tamanho: f.size, nome: f.name, lidos: bytes.length, tipo: f.mime, consumidor: ctx.call.consumer.name };
    }`,
    input: { imagem: 'nxh_ab12' }, files: { nxh_ab12: 'abcdefghij' },
  });
  assert.equal(rep.code, 0, rep.stderr);
  assert.deepEqual(rep.result, { text: 'olá', tamanho: 10, nome: 'nxh_ab12.png', lidos: 10, tipo: 'image/png', consumidor: 'Texto da Foto' });
  const prog = has(rep, 'tool.progress').map((c) => c.params);
  assert.deepEqual(prog[0], { fraction: 0.1, text: 'lendo' });
  assert.equal(prog[1].fraction, 1, 'a fração é limitada a 0..1');
  assert.equal(prog[1].text.length, 200, 'o texto é cortado em 200');
  assert.deepEqual(has(rep, 'ocr.recognize')[0].params, { lang: 'por', words: false, handle: 'nxh_ab12' });
});

test('executor Node: ctx.ocr com um caminho privado do provedor manda path, não handle; ctx.invoke chama nexus.invoke', () => {
  const rep = runNode({
    source: `export function extract(input, ctx) { const a = ctx.ocr('dados/modelo.png', { lang: 'eng', psm: 6, words: true }); const b = ctx.invoke('texto.traduzir', { texto: a.text }, { provider: 'app-x' }); return { a, b }; }`,
  });
  assert.equal(rep.code, 0, rep.stderr);
  assert.deepEqual(has(rep, 'ocr.recognize')[0].params, { lang: 'eng', psm: 6, words: true, path: 'dados/modelo.png' });
  assert.deepEqual(has(rep, 'nexus.invoke')[0].params, { tool: 'texto.traduzir', input: { texto: 'olá' }, provider: 'app-x' });
  assert.deepEqual(rep.result.b, { output: { aninhado: true } }, 'ctx.invoke devolve o mesmo objeto que Quil.nexus.invoke');
});

test('executor Node: módulo CommonJS (exports.handler, module.exports e exports.default.handler) roda sem import()', () => {
  for (const source of [
    `exports.extract = async (input) => ({ ok: input.n + 1 });`,
    `module.exports = { extract(input) { return { ok: input.n + 1 }; } };`,
    `module.exports.default = { extract: (input) => ({ ok: input.n + 1 }) };`,
  ]) {
    const rep = runNode({ source, esm: false, input: { n: 41 } });
    assert.equal(rep.code, 0, rep.stderr);
    assert.deepEqual(rep.result, { ok: 42 });
  }
});

test('executor Node: handler ausente, exceção, código de erro próprio e retorno undefined', () => {
  let rep = runNode({ source: `export function outra() {}` });
  assert.equal(rep.code, 1);
  assert.match(rep.error.message, /não exporta a função «extract»/);
  rep = runNode({ source: `export function extract() { throw new Error('imagem corrompida'); }` });
  assert.equal(rep.code, 1);
  assert.deepEqual(rep.error, { code: '', message: 'imagem corrompida' });
  rep = runNode({ source: `export async function extract() { const e = new Error('sem espaço'); e.code = 'no_space'; throw e; }` });
  assert.equal(rep.error.code, 'no_space');
  rep = runNode({ source: `export async function extract() { const e = new Error('x'); e.code = 'tem espaço e é grande demais'; throw e; }` });
  assert.equal(rep.error.code, '', 'um code fora do padrão não passa');
  rep = runNode({ source: `export function extract() { }` });
  assert.equal(rep.code, 0);
  assert.equal(rep.result, null, 'um handler sem retorno devolve null (o Quil valida contra o outputSchema)');
  rep = runNode({ source: `export function extract( {` });
  assert.equal(rep.code, 1, 'um módulo com erro de sintaxe vira erro claro, não silêncio');
  assert.ok(rep.error && rep.error.message.length > 0);
});

test('executor Node: ctx.file lê em pedaços de até 512 KiB e termina mesmo se o arquivo encolher', () => {
  const big = Buffer.alloc(1300 * 1024, 7);
  const rep = runNode({
    source: `export function extract(input, ctx) { const f = ctx.file('g1'); const all = f.readAll(); return { n: all.length, soma: all[0] + all[all.length - 1] }; }`,
    files: { g1: big },
  });
  assert.equal(rep.code, 0, rep.stderr);
  assert.deepEqual(rep.result, { n: big.length, soma: 14 });
  const reads = has(rep, 'file.read').map((c) => c.params.length);
  assert.ok(reads.length >= 3 && reads.every((n) => n <= 512 * 1024), `pedidos ${reads}`);
});

// ------------------------------------------------------------------------------------------------ o executor em Python
const python = (() => { for (const bin of process.platform === 'win32' ? ['python', 'py'] : ['python3', 'python']) { const r = spawnSync(bin, ['-c', 'import sys;print(sys.version_info[0])'], { encoding: 'utf8' }); if (r.status === 0 && r.stdout.trim() === '3') return bin; } return null; })();

function runPython({ source, handler = 'extract', input = {}, files = {} }) {
  const dir = fs.mkdtempSync(path.join(tmp, 'py-'));
  fs.writeFileSync(path.join(dir, 'quil.py'), `
import base64, json, os, sys
cfg = json.loads(os.environ["NX"])
calls = []
def call(method, params=None, data=None):
    calls.append({"method": method, "params": params, "data": None if data is None else bytes(data).decode("utf-8")})
    if method == "tool.source":
        return ({"handler": cfg["handler"], "esm": False, "runtime": "python", "call": {"id": "c1", "tool": "imagem.ocr", "version": "1.0.0", "consumer": {"name": "Texto da Foto"}}}, cfg["source"].encode("utf-8"))
    if method == "tool.input":
        return ({}, json.dumps(cfg["input"]).encode("utf-8"))
    if method == "file.info":
        b = base64.b64decode(cfg["files"].get(params["handle"], ""))
        return ({"name": params["handle"] + ".png", "size": len(b), "mime": "image/png"}, b"")
    if method == "file.read":
        b = base64.b64decode(cfg["files"].get(params["handle"], ""))[params["offset"]:params["offset"] + params["length"]]
        return ({"size": len(b)}, b)
    if method == "ocr.recognize":
        return ({"text": "olá", "confidence": 91}, b"")
    return ({}, b"")
import atexit
atexit.register(lambda: sys.stdout.write("\\n@@" + json.dumps({"calls": calls})))
`);
  fs.writeFileSync(path.join(dir, 'run.py'), `
import runpy, sys
try:
    runpy.run_path(${JSON.stringify(path.join(assets, 'nexus/tool-host.py'))}, run_name="__main__")
except SystemExit as e:
    sys.stdout.write("\\n##" + str(e.code))
`);
  const cfg = { source, handler, input, files: Object.fromEntries(Object.entries(files).map(([k, v]) => [k, Buffer.from(v).toString('base64')])) };
  const r = spawnSync(python, [path.join(dir, 'run.py')], { encoding: 'utf8', env: { ...process.env, NX: JSON.stringify(cfg), PYTHONIOENCODING: 'utf-8' }, timeout: 30000 });
  const out = r.stdout || '';
  const tail = out.split('\n@@')[1];
  assert.ok(tail, `sem relatório do executor Python: ${r.stderr}`);
  const rep = JSON.parse(tail.split('\n##')[0]);
  const exit = /\n##([^\n]*)/.exec(out);
  return { ...rep, exitCode: exit ? exit[1].trim() : '0', stderr: r.stderr,
    result: (() => { const c = rep.calls.find((x) => x.method === 'tool.result'); return c ? JSON.parse(c.data) : undefined; })(),
    error: rep.calls.find((x) => x.method === 'tool.error')?.params };
}

test('executor Python: handler com (input, ctx), com só (input), async e erros com código', { skip: python ? false : 'python3 não encontrado neste computador' }, () => {
  let rep = runPython({
    source: `def extract(input, ctx):\n    ctx.progress(2, "x" * 300)\n    f = ctx.file(input["imagem"])\n    r = ctx.ocr(input["imagem"], lang="por")\n    return {"text": r["text"], "n": len(f.read_all()), "nome": f.name, "quem": ctx.call["consumer"]["name"]}\n`,
    input: { imagem: 'nxh_9f' }, files: { nxh_9f: 'abcdef' },
  });
  assert.equal(rep.exitCode, '0', rep.stderr);
  assert.deepEqual(rep.result, { text: 'olá', n: 6, nome: 'nxh_9f.png', quem: 'Texto da Foto' });
  const prog = rep.calls.find((c) => c.method === 'tool.progress').params;
  assert.equal(prog.fraction, 1);
  assert.equal(prog.text.length, 200);
  assert.deepEqual(rep.calls.find((c) => c.method === 'ocr.recognize').params, { lang: 'por', psm: null, words: false, handle: 'nxh_9f' });
  rep = runPython({ source: `def extract(input):\n    return {"dobro": input["n"] * 2}\n`, input: { n: 4 } });
  assert.deepEqual(rep.result, { dobro: 8 });
  rep = runPython({ source: `import asyncio\nasync def extract(input, ctx):\n    await asyncio.sleep(0)\n    return {"ok": True}\n` });
  assert.deepEqual(rep.result, { ok: true });
  rep = runPython({ source: `def extract(input, ctx):\n    e = RuntimeError("imagem corrompida")\n    e.code = "bad_image"\n    raise e\n` });
  assert.equal(rep.exitCode, '1');
  assert.deepEqual(rep.error, { code: 'bad_image', message: 'imagem corrompida' });
  rep = runPython({ source: `def outra(input, ctx):\n    return 1\n` });
  assert.equal(rep.exitCode, '1');
  assert.match(rep.error.message, /não define a função «extract»/);
  rep = runPython({ source: `def extract(input, ctx):\n    return None\n` });
  assert.equal(rep.result, null);
});

// ------------------------------------------------------------------------------------------------ Kotlin e SDK dizem a mesma coisa
test('o Kotlin conhece cada chamada que os executores fazem à ponte', () => {
  const kt = fs.readFileSync(path.join(nexusKt, 'AndroidToolRunner.kt'), 'utf8');
  const used = new Set();
  for (const f of ['tool-host.mjs', 'tool-host.py']) {
    const text = fs.readFileSync(path.join(assets, 'nexus', f), 'utf8');
    for (const m of text.matchAll(/(?:bridge|quil\.call)\(\s*["']([a-z]+\.[a-z]+)["']/g)) used.add(m[1]);
  }
  assert.ok(used.size >= 8, [...used].join(','));
  for (const method of used) assert.ok(kt.includes(`"${method}"`), `AndroidToolRunner.kt não trata «${method}»`);
});
