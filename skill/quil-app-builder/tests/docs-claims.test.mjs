// Afirmações que os guias NÃO podem voltar a fazer, porque o produto as desmentiu (ordem V5 de 17/12/2026, seção 02-A/B).
// Cada regra nasceu de uma contradição real encontrada nos guias; ao corrigir uma contradição nova, acrescente a regra.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

function files(dir, ext) {
  return fs.readdirSync(dir, { withFileTypes: true }).flatMap((e) => {
    const p = path.join(dir, e.name);
    if (e.isDirectory()) return e.name === 'tests' || e.name === 'node_modules' ? [] : files(p, ext);
    return ext.some((x) => e.name.endsWith(x)) ? [p] : [];
  });
}
const docs = files(root, ['.md', '.d.ts', '.html']);
const rel = (f) => path.relative(root, f).replaceAll('\\', '/');

const RULES = [
  { re: /(Vulkan|OpenCL|NNAPI)[^.\n|]{0,80}não (estão|está|foram|foi) implementad/i, why: 'Vulkan, OpenCL e NNAPI existem desde a 4.7' },
  { re: /não estão implementados[^\n]{0,40}\b(Vulkan|OpenCL)/i, why: 'Vulkan e OpenCL existem desde a 4.7' },
  { re: /app \*\*Termux\*\*,? separado/i, why: 'o app Termux nunca é usado (V5); o Linux nativo é do próprio Quil' },
  { re: /\((?:via )?Termux\)/, why: 'não mande o usuário para o app Termux: diga "Linux do Quil" (máquina virtual ou Linux nativo)' },
  // "negatable": ignora quando a frase PROÍBE ("nunca peça para instalar o Termux", "não precisa de Termux")
  { re: /\b(?:instale|instalar|peça para instalar|requer|exige|precisa d[oe]) (?:o )?(?:app )?Termux\b/i, why: 'o Quil não usa nem exige o app Termux', negatable: true },
  { re: /\bvia Termux\b|\bpelo Termux\b|\bno Termux(?! interno)\b/i, why: 'o app Termux não é usado; cite o Linux do Quil (máquina virtual ou Linux nativo)' },
  { re: /termux_not_installed/, why: 'esse código não existe mais (o Quil não procura o app Termux)' },
  { re: /Quil\.scheduler\.set\([^)]*\btermux\s*:\s*\{/s, why: 'agendar comando no app Termux é recusado (bad_args): use script com engine' },
  { re: /Tipos de apps possíveis no Quil 3/, why: 'o catálogo vale para o SDK atual, não só para o Quil 3' },
];

test('nenhum guia repete uma afirmação que o produto desmentiu', () => {
  const found = [];
  for (const f of docs) {
    const name = rel(f);
    // termux.md explica a história e o motor; os trechos de compatibilidade citam "Termux" de propósito
    if (name === 'references/runtimes/termux.md') continue;
    const text = fs.readFileSync(f, 'utf8');
    for (const r of RULES) {
      for (const m of text.matchAll(new RegExp(r.re.source, r.re.flags.includes('g') ? r.re.flags : r.re.flags + 'g'))) {
        if (r.negatable && /\b(nunca|não|nao|sem|nem|jamais)\b/i.test(text.slice(Math.max(0, m.index - 40), m.index))) continue;
        found.push(`${name}:${text.slice(0, m.index).split('\n').length}: «${m[0].slice(0, 60).replace(/\n/g, ' ')}» — ${r.why}`);
      }
    }
  }
  assert.deepEqual(found, []);
});

test('o carimbo da edição existe e bate com o catálogo da API', async () => {
  const edition = JSON.parse(fs.readFileSync(path.join(root, 'scripts/edition.json'), 'utf8'));
  const api = JSON.parse(fs.readFileSync(path.join(root, 'scripts/api.json'), 'utf8'));
  assert.equal(edition.sdk, api.version);
  assert.match(edition.apk.versionName, /^\d+\.\d+\.\d+$/);
  assert.ok(Number.isInteger(edition.apk.versionCode));
  const skill = fs.readFileSync(path.join(root, 'SKILL.md'), 'utf8');
  assert.ok(skill.includes(`window.Quil ${edition.sdk}`), 'SKILL.md não cita o SDK da edição');
  assert.ok(skill.includes(`**${edition.apk.versionName} (${edition.apk.versionCode})**`), 'SKILL.md não cita o APK da edição');
  const compat = fs.readFileSync(path.join(root, 'references/compatibility.md'), 'utf8');
  assert.ok(compat.includes(`| SDK | ${edition.sdk} (`), 'compatibility.md não cita o SDK da edição');
  const crypto = await import('node:crypto');
  const hash = crypto.createHash('sha256').update(fs.readFileSync(path.join(root, 'scripts/api.json'))).digest('hex');
  assert.equal(edition.apiSha256, hash, 'edition.json não confere com api.json: rode python tools/build-skill.py');
});

test('nenhum guia fixa um SDK diferente do da edição como se fosse o atual', () => {
  const edition = JSON.parse(fs.readFileSync(path.join(root, 'scripts/edition.json'), 'utf8'));
  const stale = [];
  for (const f of docs) {
    const text = fs.readFileSync(f, 'utf8');
    for (const m of text.matchAll(/(?:SDK|window\.Quil)\s+`?(\d+\.\d+\.\d+)`?/g)) {
      if (m[1] !== edition.sdk) stale.push(`${rel(f)}:${text.slice(0, m.index).split('\n').length}: ${m[0]}`);
    }
  }
  assert.deepEqual(stale, []);
});
