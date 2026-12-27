// Todo exemplo JavaScript dos guias precisa COMPILAR no contexto em que o texto o apresenta (nada é executado).
// O contexto vem da linha de abertura do bloco:
//   ```js            corpo de uma função assíncrona (o padrão: dá para usar await e return)
//   ```js module     módulo ES (import/export)
//   ```js script     script clássico (sem await no topo)
//   ```js fragment   trecho que não compila sozinho; precisa abrir com "// fragmento: <motivo>" e há um teto de quantos
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const MAX_FRAGMENTS = 8;

function markdownFiles(dir) {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) return e.name === 'node_modules' ? [] : markdownFiles(p);
    return e.name.endsWith('.md') ? [p] : [];
  });
}

/** Blocos ```lang info ... ``` com a linha onde o código começa. */
export function codeBlocks(text) {
  const out = [];
  for (const m of text.matchAll(/^```([A-Za-z0-9_+-]*)[ \t]*([^\n]*)\n([\s\S]*?)^```[ \t]*$/gm)) {
    out.push({ lang: m[1].toLowerCase(), info: m[2].trim().toLowerCase(), code: m[3], line: text.slice(0, m.index).split('\n').length + 1 });
  }
  return out;
}

function moduleError(code) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-doc-'));
  try {
    const f = path.join(dir, 'm.mjs');
    fs.writeFileSync(f, code);
    const r = spawnSync(process.execPath, ['--check', f], { encoding: 'utf8' });
    return r.status === 0 ? null : ((r.stderr || '').split(/\r?\n/).find((l) => /Error:/.test(l)) || 'erro').trim();
  } finally { fs.rmSync(dir, { recursive: true, force: true }); }
}

const compile = {
  '': (c) => { try { new vm.Script(`(async function () {${c}\n})`); return null; } catch (e) { return e.message; } },
  async: (c) => compile[''](c),
  script: (c) => { try { new vm.Script(c); return null; } catch (e) { return e.message; } },
  module: moduleError,
};

test('todo exemplo JavaScript dos guias compila no contexto declarado', () => {
  let total = 0;
  const bad = [];
  const fragments = [];
  for (const file of markdownFiles(root)) {
    const rel = path.relative(root, file).replaceAll('\\', '/');
    for (const b of codeBlocks(fs.readFileSync(file, 'utf8'))) {
      if (!['js', 'javascript', 'mjs'].includes(b.lang)) continue;
      total++;
      const ctx = b.lang === 'mjs' ? 'module' : b.info.split(/\s+/)[0];
      if (ctx === 'fragment') {
        fragments.push(`${rel}:${b.line}`);
        if (!/^\s*\/\/ fragmento: \S/.test(b.code)) bad.push(`${rel}:${b.line}: bloco "fragment" sem a primeira linha "// fragmento: <motivo>"`);
        continue;
      }
      if (!(ctx in compile)) { bad.push(`${rel}:${b.line}: contexto desconhecido "${ctx}" (use async, module, script ou fragment)`); continue; }
      const problem = compile[ctx](b.code);
      if (problem) bad.push(`${rel}:${b.line}: [${ctx || 'async'}] ${problem}`);
    }
  }
  assert.ok(total >= 90, `poucos blocos JavaScript lidos (${total}): o teste não está olhando para os guias`);
  assert.ok(fragments.length <= MAX_FRAGMENTS, `trechos "fragment" demais (${fragments.length} > ${MAX_FRAGMENTS}): ${fragments.join(', ')}`);
  assert.deepEqual(bad, []);
});

test('o leitor de blocos entende contextos e recusa erro de aspas', () => {
  const md = '# t\n```js\nconst a = await x();\n```\n```js module\nimport a from "./a.js";\n```\n```js\nconst q = \'is-number\'; node -e "require(\'a\')"\n```\n';
  const blocks = codeBlocks(md);
  assert.equal(blocks.length, 3);
  assert.equal(compile[''](blocks[0].code), null);
  assert.equal(blocks[1].info, 'module');
  assert.equal(compile.module(blocks[1].code), null);
  assert.ok(compile[''](blocks[2].code), 'o exemplo com aspas misturadas deveria falhar');
});
