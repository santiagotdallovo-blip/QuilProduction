// Confere que references/api/quil.d.ts documenta EXATAMENTE as funções públicas do SDK (nem a mais, nem a menos),
// inclusive as de objetos aninhados (`vulkan: { run(): ... }`).
// Uso: node tools/dts-check.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const dtsPath = path.join(root, 'skill/quil-app-builder/references/api/quil.d.ts');

/**
 * Corpo de uma interface ou de um literal de tipo ({ ... }) -> membros de primeiro nível:
 * {name, isMethod, type, inline?}. `inline` traz os membros quando o tipo é um literal de objeto (ex.: `live: { set(): ... }`).
 */
function parseBody(body) {
  const members = [];
  let depth = 0, member = '';
  for (let i = 0; i < body.length; i++) {
    const c = body[i];
    if (c === '{' || c === '(' || c === '<' || c === '[') depth++;
    else if (c === '}' || c === ')' || c === ']' || (c === '>' && body[i - 1] !== '=')) depth--;
    if (depth === 0 && c === ';') { members.push(member); member = ''; continue; }
    member += c;
  }
  if (member.trim()) members.push(member);
  return members.map((s) => {
    if (s.trim().startsWith('(')) return { name: '', isMethod: true, type: '' }; // a própria coisa é chamável: Quil.login()
    const mm = s.trim().match(/^(?:readonly\s+)?(\w+)\??\s*(\(|<|:)\s*([\s\S]*)$/);
    if (!mm) return null;
    const isMethod = mm[2] !== ':';
    const type = isMethod ? '' : mm[3].trim();
    const out = { name: mm[1], isMethod, type };
    if (!isMethod && type.startsWith('{')) {
      // o literal inteiro (até a chave que fecha a primeira) vira uma lista de membros
      let d = 0, end = -1;
      for (let i = 0; i < type.length; i++) {
        if (type[i] === '{') d++;
        else if (type[i] === '}' && --d === 0) { end = i; break; }
      }
      if (end > 0 && type.slice(end + 1).trim() === '') out.inline = parseBody(type.slice(1, end));
    }
    return out;
  }).filter(Boolean);
}

/** interface -> membros (com os literais aninhados) */
export function parseInterfaces(source) {
  const clean = source.replace(/\/\*[\s\S]*?\*\//g, '').replace(/\/\/[^\n]*/g, '');
  const out = new Map();
  const re = /\binterface\s+(\w+)[^{]*\{/g;
  let m;
  while ((m = re.exec(clean))) {
    let depth = 1, i = re.lastIndex;
    const start = i;
    for (; i < clean.length && depth > 0; i++) {
      const c = clean[i];
      if (c === '{' || c === '(' || c === '<' || c === '[') depth++;
      else if (c === '}' || c === ')' || c === ']' || (c === '>' && clean[i - 1] !== '=')) depth--;
    }
    out.set(m[1], parseBody(clean.slice(start, i - 1)));
  }
  return out;
}

export function documentedFunctions(source) {
  const interfaces = parseInterfaces(source);
  const out = [];
  (function walk(members, prefix, seen) {
    for (const member of members) {
      const full = prefix && member.name ? `${prefix}.${member.name}` : prefix || member.name;
      if (member.isMethod) out.push(full);
      else if (member.inline) walk(member.inline, full, seen);
      else if (interfaces.has(member.type) && !seen.has(member.type)) walk(interfaces.get(member.type), full, new Set([...seen, member.type]));
    }
  })(interfaces.get('QuilApi') || [], '', new Set(['QuilApi']));
  return out.sort();
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const sdk = JSON.parse(execFileSync(process.execPath, [path.join(root, 'tools/sdk-check.mjs'), '--json'], { encoding: 'utf8' })).functions;
  const documented = documentedFunctions(fs.readFileSync(dtsPath, 'utf8'));
  const missing = sdk.filter((f) => !documented.includes(f));
  const invented = documented.filter((f) => !sdk.includes(f));
  console.log(`funções no SDK: ${sdk.length} · documentadas no d.ts: ${documented.length}`);
  console.log('sem documentação:', missing.join(', ') || '(nenhuma)');
  console.log('documentadas mas inexistentes:', invented.join(', ') || '(nenhuma)');
  process.exit(missing.length || invented.length ? 1 : 0);
}
