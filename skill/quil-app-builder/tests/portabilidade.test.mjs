// V5 N4: a suíte roda com o pacote da skill sozinho (sem o repositório do Quil) e detecta divergência preparada numa CÓPIA.
// Cada caso copia o pacote para uma pasta temporária, altera um arquivo e roda tests/nexus.test.mjs nela: a cópia intacta passa,
// a cópia com o limite alterado no fixture ou no validador reprova. Nenhum caso é pulado; arquivo ausente também reprova.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

// o node:test marca o processo filho com NODE_TEST_CONTEXT; um `node --test` lançado daqui herdaria a marca e falaria o
// protocolo interno em vez do TAP: a suíte filha precisa rodar como uma execução independente
function childEnv() {
  const env = { ...process.env };
  delete env.NODE_TEST_CONTEXT;
  return env;
}

function copyAndRun(change) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-portatil-'));
  try {
    const pkg = path.join(dir, 'quil-app-builder');
    fs.cpSync(root, pkg, { recursive: true, filter: (src) => !src.includes('node_modules') });
    change(pkg);
    const r = spawnSync(process.execPath, ['--test', '--test-reporter=tap', path.join(pkg, 'tests', 'nexus.test.mjs')], { cwd: pkg, encoding: 'utf8', timeout: 120000, env: childEnv() });
    const out = (r.stdout || '') + (r.stderr || '');
    const count = (k) => Number((new RegExp(`^# ${k} (\\d+)`, 'm').exec(out) || [])[1] || 0);
    return { code: r.status, pass: count('pass'), fail: count('fail'), skipped: count('skipped') + count('todo'), out };
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
}
const edit = (file, fn) => (pkg) => { const f = path.join(pkg, file); fs.writeFileSync(f, fn(fs.readFileSync(f, 'utf8'))); };

test('cópia intacta do pacote, fora do repositório: os testes do Nexus passam sem pular nenhum', () => {
  const r = copyAndRun(() => {});
  assert.equal(r.code, 0, r.out.slice(-2000));
  assert.ok(r.pass >= 10, `só ${r.pass} testes passaram`);
  assert.equal(r.fail, 0);
  assert.equal(r.skipped, 0);
});

test('divergência preparada no fixture gerado do Kotlin (tools 64 -> 63) é detectada', () => {
  const r = copyAndRun(edit('tests/fixtures/nexus-limites.json', (t) => t.replace('"tools": 64', '"tools": 63')));
  assert.notEqual(r.code, 0);
  assert.ok(r.fail >= 1, r.out.slice(-1500));
});

test('divergência preparada na constante do validador (schemaDepth 16 -> 17) é detectada', () => {
  const r = copyAndRun(edit('scripts/validate.mjs', (t) => t.replace('"schemaDepth": 16', '"schemaDepth": 17')));
  assert.notEqual(r.code, 0);
  assert.ok(r.fail >= 1, r.out.slice(-1500));
});

test('fixture de limites ausente reprova (nunca é sucesso por arquivo ausente)', () => {
  const r = copyAndRun((pkg) => fs.rmSync(path.join(pkg, 'tests/fixtures/nexus-limites.json')));
  assert.notEqual(r.code, 0);
  assert.ok(r.fail >= 1);
});
