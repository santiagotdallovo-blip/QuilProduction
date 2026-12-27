// Testes da própria skill: node --test tests/
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import { validate, findCalls, API, checkLimitations, checkExports, LIMITATIONS_LIMITS } from '../scripts/validate.mjs';
import { signDir, verifyDir } from '../scripts/sign.mjs';
import { writeZip, readZip } from '../scripts/zip-lite.mjs';
import crypto from 'node:crypto';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'quil-skill-'));
/** Roda o validador como a CI e o usuário rodam: pela linha de comando, olhando o código de saída. */
const cli = (...args) => spawnSync(process.execPath, [path.join(root, 'scripts/validate.mjs'), ...args], { encoding: 'utf8' });
/** Cópia de templates/bundle numa pasta temporária (cada teste estraga a sua). */
const copyBundle = () => { const d = tmp(); fs.cpSync(path.join(root, 'templates/bundle'), d, { recursive: true }); return d; };
const bundleZip = (extra = [], mutate = (f) => f) => {
  const dir = path.join(root, 'templates/bundle');
  const files = fs.readdirSync(dir).map((n) => ({ name: n, data: fs.readFileSync(path.join(dir, n)) }));
  return writeZip(mutate([...files, ...extra]));
};

test('todos os modelos e exemplos passam sem erros', () => {
  const targets = [path.join(root, 'templates/single.html'), path.join(root, 'templates/bundle'),
    ...fs.readdirSync(path.join(root, 'examples')).map((f) => path.join(root, 'examples', f))];
  for (const t of targets) {
    const r = validate(t);
    assert.deepEqual(r.errors, [], `${t}: ${r.errors.join(' | ')}`);
  }
});

test('exemplos declaram as permissões que usam', () => {
  for (const f of fs.readdirSync(path.join(root, 'examples'))) {
    const r = validate(path.join(root, 'examples', f));
    assert.deepEqual(r.warnings.filter((w) => w.includes('não está declarada') || w.includes('nenhuma está declarada')), [], f);
  }
});

test('API inventada é recusada', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><meta name="viewport" content="x"><script>if(window.Quil){Quil.python.eval("1"); Quil.fs.readText("a"); Quil.bluetooth.pair("x")}</script>');
  const r = validate(d);
  assert.equal(r.errors.filter((e) => e.includes('não existe no SDK')).length, 2, r.errors.join('\n'));
});

test('manifesto inválido e permissão desconhecida são erros', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><meta name="viewport" content="x"><body></body>');
  fs.writeFileSync(path.join(d, 'quil.json'), JSON.stringify({ id: 'ID Ruim', name: '', version: '', permissions: ['root'], minQuil: 'abc', requires: { features: ['teletransporte'] } }));
  const r = validate(d);
  for (const part of ['id inválido', 'name inválido', 'version inválida', 'permissão desconhecida', 'minQuil', 'recurso desconhecido']) {
    assert.ok(r.errors.some((e) => e.includes(part)), `faltou: ${part} em ${r.errors}`);
  }
});

test('chave no arquivo e FTS5 são erros', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><meta name="viewport" content="x"><script>const k="sk-abcdefghijklmnopqrstuvwxyz"; const q="CREATE VIRTUAL TABLE x USING fts5(a)"</script>');
  const r = validate(d);
  assert.ok(r.errors.some((e) => e.includes('chave ou token')));
  assert.ok(r.errors.some((e) => e.includes('FTS5')));
});

test('runtime embutido sem declarar é erro; permissões das funções novas são avisadas', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><meta name="viewport" content="x"><script>if(window.Quil){Quil.pyodide.run("1"); Quil.vpn.start({}); Quil.ocr.recognize("a")}</script>');
  const r = validate(d);
  assert.ok(r.errors.some((e) => e.includes('"pyodide"')), r.errors.join('\n'));
  assert.ok(r.warnings.some((w) => w.includes('"vpn"')));
  assert.ok(!r.warnings.some((w) => w.includes('"termux"')));
});

test('findCalls ignora comentários', () => {
  assert.deepEqual(findCalls('// Quil.nada.aqui()\n/* Quil.x.y() */ Quil.fs.list("")'), ['fs.list']);
});

test('assinatura confere e detecta alteração', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><body></body>');
  fs.writeFileSync(path.join(d, 'quil.json'), JSON.stringify({ id: 'com.t.a', name: 'A', version: '1' }));
  const { privateKey } = crypto.generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  signDir(d, privateKey.export({ type: 'pkcs8', format: 'pem' }));
  assert.equal(verifyDir(d).files, 2);
  fs.appendFileSync(path.join(d, 'index.html'), '!');
  assert.throws(() => verifyDir(d), /diferente do assinado/);
});

test('api.json tem funções e permissões', () => {
  assert.ok(API.functions.length > 200);
  assert.ok(API.permissions.includes('termux'));
});

// ---------------------------------------------------------------------------------------------------------------
// V5 / 4.8: o validador valida DE VERDADE (regressões da seção 02-D da ordem de 17/12/2026)
// ---------------------------------------------------------------------------------------------------------------

test('Quil.login e Quil.linux.distro são funções com funções dentro: as duas formas valem, e um nome errado dentro delas é erro', () => {
  const run = (code) => {
    const d = copyBundle();
    fs.writeFileSync(path.join(d, 'extra.js'), code);
    return cli(d).stdout;
  };
  assert.doesNotMatch(run("async function f(){ await Quil.login(); Quil.login.on('change', f); await Quil.login.current(); await Quil.linux.distro('ubuntu'); await Quil.linux.distro.list(); }"), /não existe no SDK/);
  assert.match(run('Quil.login.sumiu();'), /Quil\.login\.sumiu\(\) não existe no SDK/);
});

test('regressão D1: quil.development.json quebrado reprova com saída 1 (antes passava com 0)', () => {
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'quil.development.json'), '{invalid');
  const r = cli(d);
  assert.equal(r.status, 1, r.stdout);
  assert.match(r.stdout, /quil\.development\.json: não é JSON válido/);
});

test('regressão D2: módulo ES com erro de sintaxe reprova com saída 1, mesmo sem ser importado', () => {
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'invalido.mjs'), 'export const valor = ');
  const r = cli(d);
  assert.equal(r.status, 1, r.stdout);
  assert.match(r.stdout, /invalido\.mjs: sintaxe: SyntaxError/);
  assert.match(r.stdout, /linha 1/);
});

test('o bundle de referência passa pela linha de comando com saída 0', () => {
  const r = cli(path.join(root, 'templates/bundle'));
  assert.equal(r.status, 0, r.stdout);
  assert.match(r.stdout, /^OK/m);
});

test('módulo importado com erro de sintaxe, import inexistente e nome solto sem importmap são erros', () => {
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'util.js'), 'export function f( {');
  fs.writeFileSync(path.join(d, 'app.js'), "import { f } from './util.js';\nimport './nao-existe.js';\nimport * as THREE from 'three';\nf();\n");
  const r = validate(d);
  assert.ok(r.errors.some((e) => e.startsWith('util.js: sintaxe')), r.errors.join('\n'));
  assert.ok(r.errors.some((e) => e.includes('«./nao-existe.js» não existe no pacote')), r.errors.join('\n'));
  assert.ok(r.errors.some((e) => e.includes('«three» não resolve')), r.errors.join('\n'));
});

test('importmap resolve nome solto; script em linha com import sem type=module é erro', () => {
  const d = copyBundle();
  const html = fs.readFileSync(path.join(d, 'index.html'), 'utf8');
  fs.writeFileSync(path.join(d, 'index.html'), html.replace('<script type="module" src="app.js"></script>',
    '<script type="importmap">{"imports":{"three":"./three.js"}}</script><script type="module" src="app.js"></script>'));
  fs.writeFileSync(path.join(d, 'three.js'), 'export const REVISION = 1;');
  fs.writeFileSync(path.join(d, 'app.js'), "import { REVISION } from 'three';\nconsole.log(REVISION);\n");
  assert.deepEqual(validate(d).errors, []);
  fs.writeFileSync(path.join(d, 'index.html'), html.replace('</body>', '<script>import x from "./three.js"; x();</script></body>'));
  assert.ok(validate(d).errors.some((e) => e.includes('usa import/export sem type="module"')));
});

test('importmap quebrado é erro', () => {
  const d = copyBundle();
  const html = fs.readFileSync(path.join(d, 'index.html'), 'utf8');
  fs.writeFileSync(path.join(d, 'index.html'), html.replace('</body>', '<script type="importmap">{"imports":</script></body>'));
  assert.ok(validate(d).errors.some((e) => e.includes('importmap')));
});

test('exemplo incompleto (comentário quil:example ou pasta examples/) só avisa; módulo de produção reprova', () => {
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'rascunho.mjs'), '// quil:example — esboço, falta terminar\nexport const x = ');
  fs.mkdirSync(path.join(d, 'examples'));
  fs.writeFileSync(path.join(d, 'examples', 'incompleto.mjs'), 'export const y = ');
  const r = validate(d);
  assert.deepEqual(r.errors, [], r.errors.join('\n'));
  assert.equal(r.warnings.filter((w) => w.includes('arquivo de exemplo incompleto')).length, 2, r.warnings.join('\n'));
  fs.writeFileSync(path.join(d, 'producao.mjs'), 'export const z = ');
  assert.equal(cli(d).status, 1);
});

test('--legacy: arquivo solto que ninguém carrega e metadado opcional ilegível viram avisos; o que o navegador carrega continua erro', () => {
  const d = tmp();
  fs.writeFileSync(path.join(d, 'index.html'), '<!doctype html><meta name="viewport" content="x"><title>Site 1999</title><script src="site.js"></script>');
  fs.writeFileSync(path.join(d, 'site.js'), 'var a = 1;');
  fs.writeFileSync(path.join(d, 'solto.js'), 'function quebrado( {');
  fs.writeFileSync(path.join(d, 'quil.development.json'), 'isto não é json');
  assert.equal(cli(d).status, 1);
  const legacy = cli(d, '--legacy');
  assert.equal(legacy.status, 0, legacy.stdout);
  assert.match(legacy.stdout, /AVISO: solto\.js: sintaxe/);
  assert.match(legacy.stdout, /ignorado e nunca executado/);
  fs.writeFileSync(path.join(d, 'site.js'), 'var a = ;');
  assert.equal(cli(d, '--legacy').status, 1, 'o script que a página carrega e está quebrado continua sendo erro');
});

test('pacote .quil final: passa íntegro e conta os arquivos', () => {
  const d = tmp();
  const f = path.join(d, 'app.quil');
  fs.writeFileSync(f, bundleZip());
  const r = validate(f);
  assert.deepEqual(r.errors, [], r.errors.join('\n'));
  assert.equal(r.artifact.files, 5);
  assert.equal(cli(f).status, 0);
});

test('pacote .quil: caminho que sai da pasta, nome repetido na caixa, CRC e zip cortado são recusados', () => {
  const d = tmp();
  const attempts = {
    'sair da própria pasta': bundleZip([{ name: '../fora.txt', data: 'x' }]),
    'caminho absoluto': bundleZip([{ name: '/etc/passwd', data: 'x' }]),
    'repete': bundleZip([{ name: 'INDEX.HTML', data: '<!doctype html>' }]),
  };
  for (const [part, buf] of Object.entries(attempts)) {
    const f = path.join(d, `${crypto.randomBytes(3).toString('hex')}.quil`);
    fs.writeFileSync(f, buf);
    const r = validate(f);
    assert.ok(r.errors.some((e) => e.includes(part)), `${part}: ${r.errors.join(' | ')}`);
  }
  const good = bundleZip();
  const corrupt = Buffer.from(good);
  const entry = readZip(good).find((e) => e.name === 'app.js');
  corrupt[entry.offset + 30 + Buffer.byteLength('app.js') + 3] ^= 0xff; // um byte do conteúdo
  const f1 = path.join(d, 'corrompido.quil'); fs.writeFileSync(f1, corrupt);
  assert.ok(validate(f1).errors.some((e) => e.includes('CRC')), validate(f1).errors.join('|'));
  const f2 = path.join(d, 'cortado.quil'); fs.writeFileSync(f2, good.subarray(0, good.length - 30));
  assert.ok(validate(f2).errors.some((e) => e.includes('pacote cortado.quil') || e.includes('zip')), validate(f2).errors.join('|'));
  const f3 = path.join(d, 'nao-e-zip.quil'); fs.writeFileSync(f3, 'texto qualquer que não é um zip, com mais de vinte e dois bytes');
  assert.ok(validate(f3).errors.some((e) => e.includes('não é um zip')));
});

test('pacote .quil dentro de uma pasta única avisa; link simbólico no zip avisa', () => {
  const d = tmp();
  const f = path.join(d, 'pasta.quil');
  fs.writeFileSync(f, bundleZip([], (files) => files.map((x) => ({ ...x, name: 'meu-app/' + x.name }))));
  const r = validate(f);
  assert.deepEqual(r.errors, [], r.errors.join('\n'));
  assert.ok(r.warnings.some((w) => w.includes('pasta única')));
  const g = path.join(d, 'link.quil');
  fs.writeFileSync(g, bundleZip([{ name: 'atalho', data: 'app.js', mode: 0o120777 }]));
  assert.ok(validate(g).warnings.some((w) => w.includes('link simbólico')));
});

test('relatório de limitações das IAs: válido, vazio, repetido, grande e malformado', () => {
  const item = { id: 'ar-anchors', feature: 'ar.anchors', summary: 'Não achei âncoras 3D na API.', impact: 'O objeto não fica fixo.', evidence: 'O catálogo lista ar.status e ar.measure.', kind: 'sdk_gap', confidence: 'reported' };
  const ok = { schemaVersion: 1, appVersion: '1.1.0', targetSdkQuil: '4.8.0', items: [item] };
  assert.deepEqual(checkLimitations(ok), []);
  assert.deepEqual(checkLimitations({ schemaVersion: 1, items: [] }), []); // lista vazia é aceita
  assert.ok(checkLimitations({ ...ok, items: [item, item] }).some((p) => p.includes('repetido')));
  assert.ok(checkLimitations({ ...ok, items: [{ ...item, summary: 'x'.repeat(LIMITATIONS_LIMITS.summary + 1) }] }).some((p) => p.includes('summary')));
  assert.ok(checkLimitations({ ...ok, items: [{ ...item, kind: 'magia' }] }).some((p) => p.includes('kind')));
  assert.ok(checkLimitations({ ...ok, items: [{ ...item, confidence: 'certeza' }] }).some((p) => p.includes('confidence')));
  assert.ok(checkLimitations({ ...ok, items: Array.from({ length: 101 }, (_, i) => ({ ...item, id: `i${i}` })) }).some((p) => p.includes('máximo 100')));
  assert.ok(checkLimitations(ok, LIMITATIONS_LIMITS.bytes + 1).some((p) => p.includes('não o indexa')));
  assert.ok(checkLimitations({ schemaVersion: 2, items: [] }).some((p) => p.includes('schemaVersion')));
  assert.ok(checkLimitations([]).length > 0);
  // no pacote e no HTML
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'quil.limitations.json'), JSON.stringify({ ...ok, items: [{ ...item, kind: 'magia' }] }));
  assert.equal(cli(d).status, 1);
  fs.writeFileSync(path.join(d, 'quil.limitations.json'), JSON.stringify(ok));
  assert.equal(cli(d).status, 0);
  const single = path.join(tmp(), 'a.html');
  fs.writeFileSync(single, `<!doctype html><meta name="viewport" content="x"><script type="application/quil-limitations+json">${JSON.stringify({ schemaVersion: 1, items: [{ id: 'x' }] })}</script>`);
  assert.ok(validate(single).errors.some((e) => e.includes('limitações')));
});

test('quil.exports.json: ferramentas de um app para outros apps', () => {
  const tool = { id: 'imagem.ocr', version: '1.2.0', description: 'Extrai texto de uma imagem local.', entry: 'tools/ocr.mjs', handler: 'extract', runtime: 'js',
    inputSchema: { type: 'object' }, outputSchema: { type: 'object' }, effects: ['read_granted_image'], network: false, timeoutMs: 15000 };
  assert.deepEqual(checkExports({ schemaVersion: 1, tools: [tool] }), []);
  assert.ok(checkExports({ schemaVersion: 1, tools: [{ ...tool, version: 'um' }] }).some((p) => p.includes('versionamento semântico')));
  assert.ok(checkExports({ schemaVersion: 1, tools: [{ ...tool, runtime: 'cobol' }] }).some((p) => p.includes('runtime')));
  assert.ok(checkExports({ schemaVersion: 1, tools: [tool, tool] }).some((p) => p.includes('repetido')));
  assert.ok(checkExports({ schemaVersion: 1, tools: [{ ...tool, entry: '../x.mjs' }] }).some((p) => p.includes('entry')));
  assert.ok(checkExports({ schemaVersion: 1, tools: [{ ...tool, timeoutMs: 1 }] }).some((p) => p.includes('timeoutMs')));
});
// ---------------------------------------------------------------- política de tela (V5 item 18)

const tela = (html) => { const f = path.join(tmp(), 'a.html'); fs.writeFileSync(f, html); return validate(f).warnings.filter((w) => w.includes('tela:')); };
const BOM_HTML = (head, body = '<main><h1>Oi</h1></main>') => `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8">${head}<title>t</title></head><body>${body}</body></html>`;
const VP = '<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">';
const SAFE = '<style>body{min-height:100vh;min-height:100dvh;padding:max(16px,env(safe-area-inset-top))}:focus-visible{outline:3px solid #7aa2ff}</style>';

test('tela: os modelos e os exemplos já cumprem a política (sem nenhum aviso de tela)', () => {
  const targets = [path.join(root, 'templates/single.html'), path.join(root, 'templates/bundle'),
    ...fs.readdirSync(path.join(root, 'examples')).map((f) => path.join(root, 'examples', f))];
  for (const t of targets) assert.deepEqual(validate(t).warnings.filter((w) => w.includes('tela:')), [], t);
});

test('tela: um app que cumpre a política não recebe aviso; a mesma página sem a política recebe um por falha', () => {
  assert.deepEqual(tela(BOM_HTML(VP + SAFE)), []);
  const ruim = tela(`<!doctype html><html><head><meta name="viewport" content="width=1280, user-scalable=no"><style>
    .app{width:900px;min-width:800px;height:100vh} button{outline:none}</style></head><body><img src="a.png"><div tabindex="3" width="1024">x</div></body></html>`);
  const junto = ruim.join('\n');
  for (const trecho of ['largura em pixels', 'initial-scale=1', 'trava a ampliação', 'falta lang', 'sem <main>', 'width de 900px', 'min-width de 800px', 'vh sozinho', 'outline: none', 'sem alt', 'tabindex positivo', 'atributo width=1024']) {
    assert.ok(junto.includes(trecho), `faltou o aviso «${trecho}» em:\n${junto}`);
  }
});

test('tela: @media (min-width), max-width e width em % não são layout rígido', () => {
  const ok = tela(BOM_HTML(VP + '<style>@media (min-width: 700px){.a{display:grid}} .b{max-width:1200px;width:100%} .c{min-width:0} body{min-height:100dvh;padding:env(safe-area-inset-top)}</style>'));
  assert.deepEqual(ok, []);
});

test('tela: áreas seguras só valem com viewport-fit=cover, e cover sem env() deixa o conteúdo atrás do recorte', () => {
  assert.ok(tela(BOM_HTML(VP)).some((w) => w.includes('viewport-fit=cover sem env(safe-area-inset')));
  assert.ok(tela(BOM_HTML('<meta name="viewport" content="width=device-width, initial-scale=1"><style>body{padding:env(safe-area-inset-top)}</style>')).some((w) => w.includes('sem viewport-fit=cover')));
  assert.deepEqual(tela(BOM_HTML(VP + '<style>body{padding:env(safe-area-inset-top)}</style>')), []);
});

test('tela: outline:none com :focus-visible no lugar é aceito; vh junto de dvh também', () => {
  assert.deepEqual(tela(BOM_HTML(VP + '<style>body{min-height:100vh;min-height:100dvh;padding:env(safe-area-inset-top)} a{outline:none} a:focus-visible{outline:2px solid red}</style>')), []);
});

test('tela: o CSS de um pacote também é lido (arquivo style.css ao lado do index.html)', () => {
  const d = copyBundle();
  fs.writeFileSync(path.join(d, 'style.css'), 'body{width:1200px}');
  assert.ok(validate(d).warnings.some((w) => w.includes('width de 1200px')));
});

test('created: data e hora com fuso passam; o resto vira aviso (o Quil ignora e mostra "desconhecida")', () => {
  const run = (created) => {
    const f = path.join(tmp(), 'a.html');
    fs.writeFileSync(f, `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><script type="quil+json">${JSON.stringify({ id: 'app.datas', name: 'Datas', version: '1.0.0', created })}</script><style>body{padding:env(safe-area-inset-top)}</style></head><body><main>x</main></body></html>`);
    return validate(f);
  };
  const avisos = (c) => run(c).warnings.filter((w) => w.includes('"created"'));
  for (const bom of [undefined, '2026-03-01T12:00:00Z', '2026-03-01T09:00:00-03:00', '2026-03-01T12:00Z', '2026-03-01T12:00:00.250+00:00']) {
    assert.deepEqual(avisos(bom), [], String(bom));
    assert.deepEqual(run(bom).errors, [], String(bom));
  }
  for (const ruim of ['2026-03-01', '2026-03-01T12:00:00', '01/03/2026', 12345, 'ontem']) {
    assert.equal(avisos(ruim).length, 1, String(ruim));
    assert.deepEqual(run(ruim).errors, [], 'nunca recusa o app');
  }
  assert.ok(avisos('1980-01-01T00:00:00Z')[0].includes('1990'));
  assert.ok(avisos('2999-01-01T00:00:00Z')[0].includes('futuro'));
});

test('display e zoom: valores conhecidos passam; o resto vira aviso e nunca recusa o app (o Quil ignora e usa o padrão)', () => {
  const run = (extra) => {
    const f = path.join(tmp(), 'a.html');
    fs.writeFileSync(f, `<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover"><script type="quil+json">${JSON.stringify({ id: 'com.exemplo.janela', name: 'Janela', version: '1.0.0', ...extra })}</script></head><body><main><p>oi</p></main></body></html>`);
    return validate(f);
  };
  const avisos = (extra, campo) => run(extra).warnings.filter((w) => w.includes(`"${campo}"`));
  for (const bom of [{}, { display: 'standard' }, { display: 'immersive' }, { display: 'Immersive' }, { zoom: 'fixed' }, { zoom: 'page' }]) {
    assert.deepEqual(avisos(bom, 'display'), [], JSON.stringify(bom));
    assert.deepEqual(avisos(bom, 'zoom'), [], JSON.stringify(bom));
    assert.deepEqual(run(bom).errors, [], JSON.stringify(bom));
  }
  for (const [extra, campo] of [[{ display: 'fullscreen' }, 'display'], [{ display: true }, 'display'], [{ display: 3 }, 'display'], [{ zoom: 'free' }, 'zoom'], [{ zoom: 2 }, 'zoom']]) {
    assert.equal(avisos(extra, campo).length, 1, JSON.stringify(extra));
    assert.deepEqual(run(extra).errors, [], 'nunca recusa o app');
  }
});
