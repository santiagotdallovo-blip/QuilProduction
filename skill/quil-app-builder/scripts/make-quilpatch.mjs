#!/usr/bin/env node
// Gera um .quilpatch (formato quilpatch/1, V5 H13) comparando a versão INSTALADA de um app com a versão corrigida.
// O Quil aplica o patch só se a base for exatamente a mesma (id do manifesto, versão e hash de cada arquivo tocado),
// confere o resultado como uma atualização normal e guarda uma cópia para o Desfazer. Formato: references/quilpatch.md.
//
//   node scripts/make-quilpatch.mjs <antes> <depois> -o correcao.quilpatch [--description "texto"] [--migration]
//
// <antes>/<depois>: pasta do pacote (com quil.json) ou o .html de arquivo único. Sem dependências (Node 18+).
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { writeZip } from './zip-lite.mjs';

export const FORMAT = 'quilpatch/1';
const MAX_DIFF_CELLS = 4_000_000;
const MAX_TEXT_BYTES = 8 * 1024 * 1024;

export const sha256 = (b) => crypto.createHash('sha256').update(b).digest('hex');

/** Arquivos de uma pasta (ou de um .html único, servido como index.html): Map caminho → Buffer. */
export function readTree(p) {
  const st = fs.statSync(p);
  if (st.isFile()) return new Map([['index.html', fs.readFileSync(p)]]);
  const out = new Map();
  const walk = (dir, rel) => {
    for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
      const r = rel ? `${rel}/${e.name}` : e.name;
      if (e.isDirectory()) walk(path.join(dir, e.name), r);
      else if (e.isFile()) out.set(r, fs.readFileSync(path.join(dir, e.name)));
    }
  };
  walk(p, '');
  return out;
}

/** id e versão do manifesto: quil.json do pacote ou o bloco <script type="quil+json"> do index.html. */
export function manifestOf(tree) {
  let raw = tree.get('quil.json')?.toString('utf8');
  if (raw == null) {
    const html = tree.get('index.html')?.toString('utf8') ?? '';
    raw = /<script[^>]*type\s*=\s*["'](?:application\/)?quil\+json["'][^>]*>([\s\S]*?)<\/script>/i.exec(html)?.[1];
  }
  if (raw == null) throw new Error('sem manifesto (quil.json ou bloco quil+json): o patch precisa do id e da versão');
  const m = JSON.parse(raw);
  if (!m.id || !m.version) throw new Error('o manifesto precisa de "id" e "version"');
  return { id: String(m.id), version: String(m.version) };
}

const utf8 = (b) => {
  if (b.length > MAX_TEXT_BYTES) return null;
  const s = b.toString('utf8');
  return Buffer.from(s, 'utf8').equals(b) ? s : null;
};

/**
 * Trechos que levam `a` (linhas) a `b`: [{at, remove, add}], `at` = linha (1 = primeira) do ORIGINAL. Corta o começo e o
 * fim iguais e usa LCS no miolo; miolo grande demais vira um trecho só (correto, só menos enxuto).
 */
export function diffLines(a, b) {
  let pre = 0;
  while (pre < a.length && pre < b.length && a[pre] === b[pre]) pre++;
  let suf = 0;
  while (suf < a.length - pre && suf < b.length - pre && a[a.length - 1 - suf] === b[b.length - 1 - suf]) suf++;
  const A = a.slice(pre, a.length - suf);
  const B = b.slice(pre, b.length - suf);
  if (A.length === 0 && B.length === 0) return [];
  if (A.length * B.length > MAX_DIFF_CELLS || A.length === 0 || B.length === 0) return [{ at: pre + 1, remove: A, add: B }];
  const n = A.length, m = B.length;
  const L = Array.from({ length: n + 1 }, () => new Int32Array(m + 1));
  for (let i = n - 1; i >= 0; i--) for (let j = m - 1; j >= 0; j--) L[i][j] = A[i] === B[j] ? L[i + 1][j + 1] + 1 : Math.max(L[i + 1][j], L[i][j + 1]);
  const hunks = [];
  let i = 0, j = 0, cur = null;
  const flush = () => { if (cur) { hunks.push(cur); cur = null; } };
  while (i < n || j < m) {
    if (i < n && j < m && A[i] === B[j]) { flush(); i++; j++; continue; }
    if (!cur) cur = { at: pre + i + 1, remove: [], add: [] };
    if (j < m && (i === n || L[i][j + 1] >= L[i + 1][j])) cur.add.push(B[j++]);
    else cur.remove.push(A[i++]);
  }
  flush();
  return hunks;
}

/** Monta o patch na memória: {manifest, files: Map caminho → Buffer}. */
export function makePatch(before, after, { description = '', migration = false } = {}) {
  const from = manifestOf(before);
  const to = manifestOf(after);
  if (from.id !== to.id) throw new Error(`o id mudou (${from.id} → ${to.id}): isso é outro app, não um patch`);
  if (from.version === to.version) throw new Error(`a versão continua ${to.version}: aumente "version" no manifesto da correção`);
  const operations = [];
  const files = new Map();
  for (const p of [...new Set([...before.keys(), ...after.keys()])].sort()) {
    const old = before.get(p), neu = after.get(p);
    if (old && neu && old.equals(neu)) continue;
    if (old && !neu) { operations.push({ op: 'delete', path: p, sha256: sha256(old) }); continue; }
    const ot = old && utf8(old), nt = neu && utf8(neu);
    if (old && ot != null && nt != null) {
      operations.push({ op: 'edit', path: p, sha256: sha256(old), result: sha256(neu), hunks: diffLines(ot.split('\n'), nt.split('\n')) });
    } else {
      operations.push({ op: 'put', path: p, sha256: old ? sha256(old) : null, result: sha256(neu) });
      files.set(p, neu);
    }
  }
  if (operations.length === 0) throw new Error('nada mudou');
  const manifest = { format: FORMAT, app: { id: from.id, fromVersion: from.version, toVersion: to.version }, description, operations, data: { migration } };
  return { manifest, files };
}

/** Aplica como o Quil aplica (para conferir antes de entregar): devolve a nova árvore ou lança com o motivo. */
export function applyPatch(tree, manifest, files) {
  const out = new Map(tree);
  for (const op of manifest.operations) {
    const cur = tree.get(op.path);
    if (op.op !== 'put' || op.sha256) {
      if (!cur) throw new Error(`base divergente: ${op.path} não existe`);
      if (sha256(cur) !== op.sha256) throw new Error(`base divergente: ${op.path} mudou`);
    } else if (cur) throw new Error(`base divergente: ${op.path} já existe`);
    if (op.op === 'delete') { out.delete(op.path); continue; }
    if (op.op === 'put') { out.set(op.path, files.get(op.path)); continue; }
    const lines = cur.toString('utf8').split('\n');
    const work = lines.slice();
    for (const h of [...op.hunks].sort((x, y) => y.at - x.at)) {
      const s = h.at - 1;
      h.remove.forEach((l, k) => { if (lines[s + k] !== l) throw new Error(`conflito em ${op.path}, linha ${s + k + 1}`); });
      work.splice(s, h.remove.length, ...h.add);
    }
    const res = Buffer.from(work.join('\n'), 'utf8');
    if (op.result && sha256(res) !== op.result) throw new Error(`o resultado de ${op.path} não confere`);
    out.set(op.path, res);
  }
  return out;
}

export function toZip({ manifest, files }) {
  return writeZip([
    { name: 'quilpatch.json', data: JSON.stringify(manifest, null, 1) },
    ...[...files].map(([p, data]) => ({ name: `files/${p}`, data })),
  ]);
}

function main(argv) {
  const args = [];
  let out = null, description = '', migration = false;
  for (let i = 0; i < argv.length; i++) {
    if (argv[i] === '-o' || argv[i] === '--out') out = argv[++i];
    else if (argv[i] === '--description') description = argv[++i] ?? '';
    else if (argv[i] === '--migration') migration = true;
    else args.push(argv[i]);
  }
  if (args.length !== 2 || !out) {
    console.error('uso: node scripts/make-quilpatch.mjs <antes> <depois> -o correcao.quilpatch [--description "texto"] [--migration]');
    process.exit(2);
  }
  const before = readTree(args[0]);
  const after = readTree(args[1]);
  const patch = makePatch(before, after, { description, migration });
  const check = applyPatch(before, patch.manifest, patch.files);
  for (const [p, b] of after) if (!check.get(p)?.equals(b)) throw new Error(`autoconferência falhou em ${p}`);
  if ([...check.keys()].some((p) => !after.has(p))) throw new Error('autoconferência falhou: sobrou arquivo');
  fs.writeFileSync(out, toZip(patch));
  const m = patch.manifest;
  console.log(`${out}: ${m.app.id} ${m.app.fromVersion} → ${m.app.toVersion}, ${m.operations.length} operação(ões): ` +
    m.operations.map((o) => `${o.op} ${o.path}`).join(', '));
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  try { main(process.argv.slice(2)); } catch (e) { console.error(`erro: ${e.message}`); process.exit(1); }
}
