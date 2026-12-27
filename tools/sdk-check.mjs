// Monta o SDK como o app (núcleo + assets/sdk/*.js), confere a sintaxe, carrega num ambiente falso e lista:
//   - os namespaces e funções públicas de window.Quil
//   - os métodos nativos que o SDK chama (comparados com os registrados no Kotlin)
// Uso: node tools/sdk-check.mjs [--json]
import fs from 'node:fs';
import path from 'node:path';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const assets = path.join(root, 'app/src/main/assets');
const kotlin = path.join(root, 'app/src/main/java/com/santiovox/quilproduction/runtime');

export function assemble() {
  const core = fs.readFileSync(path.join(assets, 'quil-sdk.js'), 'utf8');
  const dir = path.join(assets, 'sdk');
  const mods = fs.readdirSync(dir).filter((f) => f.endsWith('.js')).sort().map((f) => fs.readFileSync(path.join(dir, f), 'utf8'));
  if (!core.includes('/*@modules*/')) throw new Error('marcador /*@modules*/ ausente');
  return core.replace('/*@modules*/', () => mods.join('\n'));
}

export function load(source) {
  const sent = [];
  const win = { requestAnimationFrame: () => 0, cancelAnimationFrame: () => {}, addEventListener: () => {}, performance: { now: () => 0 } }; // o mínimo que os módulos pedem para se montar
  const noop = () => {};
  const sandbox = {
    window: win, console, TextEncoder, TextDecoder, atob, btoa, crypto: globalThis.crypto, Blob, URLSearchParams,
    Response, Headers, setTimeout, clearTimeout, URL,
    HTMLAnchorElement: function () {}, document: { addEventListener: noop }, FileReader: class {}, File: class {}, navigator: {}, Navigator: class {}, Window: class {}, Document: class {}, Element: class {}, HTMLElement: class {}, HTMLCanvasElement: class {}, EventTarget: class {}, Event: class {}, requestAnimationFrame: () => 0, cancelAnimationFrame: noop, performance: { now: () => 0 },
  };
  sandbox.HTMLAnchorElement.prototype.click = noop;
  win.__quilNative = { postMessage: (m) => sent.push(JSON.parse(m)) };
  vm.createContext(sandbox);
  vm.runInContext(source, sandbox, { filename: 'quil-sdk.js' });
  return { Quil: win.Quil, sent };
}

export function walk(obj, prefix, out) {
  for (const k of Object.keys(obj)) {
    const v = obj[k];
    const name = prefix ? `${prefix}.${k}` : k;
    // uma função pode ter funções dentro (Quil.login e Quil.login.current)
    if (typeof v === 'function') { out.push(name); walk(v, name, out); }
    else if (v && typeof v === 'object') walk(v, name, out);
  }
  return out;
}

export function nativeCalls(source) {
  const set = new Set();
  for (const m of source.matchAll(/\b(?:call|subscribe2?)\(\s*'([a-zA-Z][\w.]*)'/g)) set.add(m[1]);
  // canal binário: o último argumento é o método de escrita
  for (const m of source.matchAll(/\bbyteChannel\([^;]*?'([a-z]+\.\w+)'\s*\)/g)) set.add(m[1]);
  // famílias geradas: pk('install') -> packages.install
  for (const m of source.matchAll(/\bpk\('(\w+)'\)/g)) set.add(`packages.${m[1]}`);
  // nomes escolhidos em variável: var method = x ? 'a.b' : 'c.d'
  for (const m of source.matchAll(/\bmethod\s*=\s*[^;]*?'([a-z]+\.\w+)'\s*:\s*'([a-z]+\.\w+)'/g)) { set.add(m[1]); set.add(m[2]); }
  return [...set].filter((n) => !n.endsWith('.')).sort();
}

export function kotlinMethods() {
  const set = new Set();
  // módulos da ponte: qualquer pasta do app pode registrar métodos (runtime/, accounts/, nexus/, games/, perf/...)
  const root = path.join(kotlin, '..'), dirs = [root, ...fs.readdirSync(root, { withFileTypes: true }).filter((d) => d.isDirectory()).map((d) => path.join(root, d.name))];
  for (const f of dirs.flatMap((d) => fs.readdirSync(d).filter((x) => x.endsWith('.kt')).map((x) => path.join(d, x)))) {
    const s = fs.readFileSync(f, 'utf8');
    for (const m of s.matchAll(/\bm\["([a-zA-Z][\w.]*)"\]\s*=/g)) set.add(m[1]);
    if (/m\["packages\.\$action"\]/.test(s)) ['install', 'remove', 'update', 'list', 'search'].forEach((a) => set.add(`packages.${a}`));
    // motores nativos (NativeRuntimeModule): m["$prefix.exec"] com prefix = "<id>.native" para cada NativeRuntime("<id>", ...)
    if (/val prefix = "\$\{rt\.id\}\.native"/.test(s)) {
      const ids = [...s.matchAll(/NativeRuntime\("(\w+)"/g)].map((m) => m[1]);
      for (const m of s.matchAll(/\bm\["\$prefix\.(\w+)"\]\s*=/g)) ids.forEach((id) => set.add(`${id}.native.${m[1]}`));
    }
  }
  return [...set].sort();
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const source = assemble();
  const { Quil } = load(source);
  const functions = walk(Quil, '', []).sort();
  const calls = nativeCalls(source);
  const methods = kotlinMethods();
  const missingNative = calls.filter((c) => !methods.includes(c));
  const unused = methods.filter((c) => !calls.includes(c));
  if (process.argv.includes('--json')) {
    console.log(JSON.stringify({ functions, calls, methods }, null, 1));
  } else {
    console.log(`funções públicas: ${functions.length} · métodos chamados pelo SDK: ${calls.length} · métodos no Kotlin: ${methods.length}`);
    console.log('SDK chama sem existir no Kotlin:', missingNative.join(', ') || '(nenhum)');
    console.log('Kotlin sem uso no SDK:', unused.join(', ') || '(nenhum)');
  }
  if (missingNative.length) process.exit(1);
}
