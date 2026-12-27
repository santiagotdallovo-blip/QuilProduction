// .quilpatch (V5 H13): gerador da skill. O MESMO arquivo tests/fixtures/quilpatch/correcao.quilpatch é aplicado pelo Kotlin
// (app/src/test/.../QuilPatchFormatTest.kt), então gerador e Quil concordam byte a byte no resultado.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { readTree, makePatch, applyPatch, toZip, diffLines, manifestOf } from '../scripts/make-quilpatch.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const F = path.join(root, 'tests/fixtures/quilpatch');

test('o patch da fixture é reproduzível e leva «antes» exatamente a «depois»', () => {
  const antes = readTree(path.join(F, 'antes'));
  const depois = readTree(path.join(F, 'depois'));
  const p = makePatch(antes, depois, { description: 'soma certa e botão zerar' });
  assert.deepEqual(fs.readFileSync(path.join(F, 'correcao.quilpatch')), toZip(p), 'regenere com: node scripts/make-quilpatch.mjs tests/fixtures/quilpatch/antes tests/fixtures/quilpatch/depois -o tests/fixtures/quilpatch/correcao.quilpatch --description "soma certa e botão zerar"');
  assert.deepEqual(p.manifest.operations.map((o) => `${o.op} ${o.path}`), ['put icone.bin', 'edit index.html', 'edit js/app.js', 'delete js/velho.js', 'edit quil.json']);
  const out = applyPatch(antes, p.manifest, p.files);
  assert.deepEqual([...out.keys()].sort(), [...depois.keys()].sort());
  for (const [k, v] of depois) assert.ok(out.get(k).equals(v), k);
});

test('base divergente e conflito são recusados, como no Quil', () => {
  const antes = readTree(path.join(F, 'antes'));
  const p = makePatch(antes, readTree(path.join(F, 'depois')));
  const mexido = new Map(antes);
  mexido.set('js/app.js', Buffer.from('outra coisa\n'));
  assert.throws(() => applyPatch(mexido, p.manifest, p.files), /base divergente: js\/app.js mudou/);
  const semArquivo = new Map(antes); semArquivo.delete('js/velho.js');
  assert.throws(() => applyPatch(semArquivo, p.manifest, p.files), /js\/velho.js não existe/);
});

test('o gerador recusa o que não é patch: id trocado, versão igual, nada mudou, sem manifesto', () => {
  const a = new Map([['quil.json', Buffer.from('{"id":"a","version":"1.0.0"}')]]);
  assert.throws(() => makePatch(a, new Map([['quil.json', Buffer.from('{"id":"b","version":"1.0.1"}')]])), /o id mudou/);
  assert.throws(() => makePatch(a, new Map([['quil.json', Buffer.from('{"id":"a","version":"1.0.0"}')], ['x', Buffer.from('1')]])), /aumente "version"/);
  assert.throws(() => manifestOf(new Map([['index.html', Buffer.from('<p>sem manifesto</p>')]])), /sem manifesto/);
  const html = (v, body) => new Map([['index.html', Buffer.from(`<script type="quil+json">{"id":"s","version":"${v}"}</script>\n${body}\n`)]]);
  const single = makePatch(html('1', 'a'), html('2', 'b'));
  assert.equal(single.manifest.operations[0].op, 'edit', 'app de arquivo único vira edit do index.html');
});

test('diffLines: casos de borda batem com a aplicação de baixo para cima', () => {
  const casos = [[[], ['a']], [['a'], []], [['a', 'b', 'c'], ['a', 'c']], [['a', 'b'], ['x', 'a', 'b', 'y']], [['1', '2', '3', '4', '5'], ['1', 'dois', '3', '5', '6']], [['', ''], ['']]];
  for (let r = 0; r < 300; r++) {
    const g = () => Array.from({ length: Math.floor(Math.random() * 8) }, () => 'abc'[Math.floor(Math.random() * 3)]);
    casos.push([g(), g()]);
  }
  for (const [a, b] of casos) {
    const work = a.slice();
    for (const h of diffLines(a, b).sort((x, y) => y.at - x.at)) {
      h.remove.forEach((l, k) => assert.equal(a[h.at - 1 + k], l));
      work.splice(h.at - 1, h.remove.length, ...h.add);
    }
    assert.deepEqual(work, b, JSON.stringify([a, b]));
  }
});
