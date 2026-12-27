#!/usr/bin/env node
// Valida um app do Quil (arquivo .html, pasta de pacote ou o pacote .quil/.zip FINAL) SEM aparelho. Node 18+.
//   node validate.mjs caminho [--json] [--legacy]
// Erros (saída 1): manifesto inválido, JSON de metadados quebrado (quil.development.json, quil.limitations.json,
//   quil.exports.json, quil.lock.json), sintaxe JS (scripts, módulos ES e arquivos .mjs), import que não resolve,
//   referência quebrada, chamada Quil.* que NÃO existe, pacote corrompido ou inseguro (as regras do importador do app).
// Avisos: permissão usada e não declarada, declarada e não usada, CDN sem network.internet, recursos que o WebView não tem.
// --legacy: site antigo trazido de fora. Arquivos de código que ninguém referencia e metadados opcionais ilegíveis viram
//   AVISOS (o site continua viável); o que o navegador de fato carrega continua sendo erro. Nada é executado: só compilado.
// Arquivos de exemplo incompletos (pasta examples/, samples/ ou docs/, ou o comentário "quil:example" no começo) também só avisam.
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { spawnSync } from 'node:child_process';
import vm from 'node:vm';
import { listFiles, readAppManifest, embeddedManifest } from './quil-lib.mjs';
import { readZip, readEntry, ZipError } from './zip-lite.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
export const API = JSON.parse(fs.readFileSync(path.join(here, 'api.json'), 'utf8'));

/** Limites do importador do app (importer/BundleExtractor.kt e ImportStager.kt): o validador recusa o que o Quil recusaria. */
export const PACKAGE_LIMITS = { entries: 20000, totalBytes: 1 << 30, fileBytes: 512 << 20, depth: 32, htmlBytes: 64 << 20 };
/** Relatório de limitações das IAs (item 16): os mesmos valores do LimitationsIndex.kt (um teste compara os dois). */
export const LIMITATIONS_LIMITS = { bytes: 256 * 1024, items: 100, summary: 200, detail: 2000 };
export const LIMITATION_KINDS = ['sdk_gap', 'doc_gap', 'runtime', 'android', 'hardware', 'account', 'permission', 'configuration', 'app_defect', 'unknown'];
export const LIMITATION_CONFIDENCE = ['hypothesis', 'reported', 'reproduced'];
export const EXPORT_RUNTIMES = ['js', 'wasm', 'python', 'node', 'shell'];

const FEATURES = ['bluetooth', 'bluetoothLe', 'usbHost', 'nfc', 'midi', 'camera', 'flash', 'microphone', 'gps', 'telephony', 'fingerprint', 'ar', 'vulkan', 'termux'];
// namespace (ou função) -> permissões que o uso normalmente exige
const NEEDS = {
  'files.': ['storage.files'], 'shell.': ['shell.sandbox'], 'termux.run': ['termux'], 'termux.setup': ['termux'], 'termux.check': ['termux'],
  // "a|b": basta uma das duas (linux = Linux interno; termux = Linux nativo, só com o Modo de código confiável)
  'linux.exec': ['linux|termux'], 'linux.run': ['linux|termux'], 'linux.start': ['linux'], 'linux.spawn': ['linux'], 'linux.http': ['linux'],
  // Quil.python: o motor nativo (4.3.0) não exige permissão; pip (install/uninstall/list) só existe no motor linux
  'packages.': ['linux|termux'], 'python.install': ['linux|termux'], 'python.uninstall': ['linux|termux'], 'python.list': ['linux|termux'],
  'node.': ['linux|termux'], 'compiler.': ['linux|termux'], 'git.': ['linux|termux'],
  'ssh.': ['linux|termux'], 'ffmpeg.': ['linux|termux'], 'tunnel.': ['termux', 'network.server'], 'terminal.': ['linux|termux'],
  'server.start': ['network.server'], 'tcp.listen': ['network.server'], 'udp.open': ['network.local'], 'discovery.browse': ['network.local'],
  'discovery.advertise': ['network.local', 'network.server'], 'bluetooth.scan': ['bluetooth'], 'bluetooth.connect': ['bluetooth'],
  'bluetooth.openSerial': ['bluetooth'], 'bluetooth.paired': ['bluetooth'], 'usb.': ['usb'], 'serial.open': ['usb'], 'serial.list': ['usb'],
  'nfc.read': ['nfc'], 'nfc.write': ['nfc'], 'midi.': ['midi'], 'location.get': ['location'], 'location.watch': ['location'], 'location.geofence': ['location'],
  'contacts.list': ['contacts.read'], 'contacts.pick': ['contacts.read'], 'contacts.add': ['contacts.write'], 'contacts.openEditor': ['contacts.write'],
  'calendar.list': ['calendar.read'], 'calendar.events': ['calendar.read'], 'calendar.create': ['calendar.write'], 'calendar.createCalendar': ['calendar.write'],
  'calendar.update': ['calendar.write'], 'calendar.delete': ['calendar.write'], 'calendar.openEditor': ['calendar.write'],
  'camera.takePhoto': ['camera'], 'speech.listen': ['microphone'], 'clipboard.': ['clipboard'], 'notifications.': ['notifications'],
  'scheduler.set': ['schedule'], 'ipc.listen': ['ipc'], 'ipc.send': ['ipc'], 'ipc.peers': ['ipc'], 'background.': ['background'],
  'media.saveToGallery': ['storage.files'],
  'camera.capture': ['camera'], 'camera.scan': ['camera'], 'widgets.update': ['widgets'], 'widgets.pin': ['widgets'],
  'screen.record.start': ['screen.record'], 'health.read': ['health.read'], 'health.total': ['health.read'], 'health.write': ['health.write'],
  'vpn.start': ['vpn'], 'ar.measure': ['camera'],
  // 4.7: contas conectadas (OAuth/OIDC e Google do aparelho): o Quil faz as chamadas de rede por o app
  'accounts.connect': ['network.internet'], 'accounts.fetch': ['network.internet'], 'accounts.addProvider': ['network.internet'], 'google.': ['network.internet'],
};
// funções que só funcionam com o runtime declarado em "runtimes"
const RUNTIMES = { 'pyodide.': 'pyodide', 'ts.': 'typescript' };
// chamadas que dependem do destino: pelo menos uma das permissões de rede
const NETWORK_CALLS = ['http.fetch', 'http.stream', 'http.sse', 'ws.connect', 'tcp.connect', 'download.start', 'mqtt.connect'];
const NETWORK = ['network.internet', 'network.local', 'network.loopback'];

// a API da Web que também usa cada permissão: sem isto, um app que chama getUserMedia pareceria não usar "camera"
const WEB_USE = {
  camera: /getUserMedia|capture=|<input[^>]+image|\bcamera\b/i, microphone: /getUserMedia|SpeechRecognition|\bspeech\b/i, location: /geolocation|\blocation\s*:/, notifications: /Notification|mediaSession|\bnotif/i,
  clipboard: /navigator\s*\.\s*clipboard|execCommand/, bluetooth: /navigator\s*\.\s*bluetooth|\bbluetooth\b/i, usb: /navigator\s*\.\s*(serial|usb)|\bserial\b/i, midi: /requestMIDIAccess/, nfc: /NDEFReader/,
  'contacts.read': /\bcontacts\b/, 'contacts.write': /\bcontacts\b/, 'calendar.read': /\bcalendar\b/, 'calendar.write': /\bcalendar\b/, 'health.read': /\bhealth\b/, 'health.write': /\bhealth\b/,
  'storage.files': /<a[^>]+download|\bdownloadName\b|\.download\b|show(Open|Save|Directory)|FilePicker|DirectoryPicker|type=["']?file/i, widgets: /\bwidgets?\b/i, schedule: /\bschedul/i, vpn: /\bvpn\b/i, 'screen.record': /getDisplayMedia|\brecord\b/,
};
const stripComments = (code) => code.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:\\])\/\/[^\n]*/g, '$1 ');

/** Compara versões "4.10.0" números a números (4.10.0 > 4.9.0; texto não numérico vale 0). */
/** O código pergunta antes se a API existe? (`if (navigator.share)`, `'share' in navigator`, `typeof Notification`) */
function guardsWebApi(text) {
  return /['"](?:share|bluetooth|serial|wakeLock|Notification|show(?:Open|Save)FilePicker|showDirectoryPicker)['"]\s+in\s|typeof\s+(?:window\.)?(?:Notification|navigator\.share|show\w+Picker)|(?:if\s*\(|\?\s*|&&\s*|\(\s*!?)(?:window\.)?(?:navigator\.(?:share|bluetooth|serial|wakeLock)|show\w+Picker)\s*(?:\)|&&|\?)/.test(text);
}

export function compareVersions(a, b) {
  const x = String(a).split(/[.-]/).map((s) => Number.parseInt(s, 10) || 0);
  const y = String(b).split(/[.-]/).map((s) => Number.parseInt(s, 10) || 0);
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    const d = (x[i] || 0) - (y[i] || 0);
    if (d) return d < 0 ? -1 : 1;
  }
  return 0;
}

/** Encontra "Quil.a.b(" e "Quil.a(" no texto, ignorando comentários e textos que só citam nomes. */
export function findCalls(code) {
  const stripped = stripComments(code);
  const calls = [];
  for (const m of stripped.matchAll(/\bQuil\s*\.\s*([A-Za-z_]\w*(?:\s*\.\s*[A-Za-z_]\w*){0,2})\s*\(/g)) calls.push(m[1].replace(/\s+/g, ''));
  return calls;
}

function resolveCall(call) {
  const parts = call.split('.');
  // maior prefixo que é função conhecida (ex.: Quil.vector.open(...).then -> vector.open)
  for (let n = parts.length; n >= 1; n--) {
    const name = parts.slice(0, n).join('.');
    if (!API.functions.includes(name)) continue;
    // Quil.login tem funções dentro (Quil.login.current): Quil.login.outraCoisa é nome errado, não Quil.login
    const inner = n < parts.length && !['bind', 'call', 'apply'].includes(parts[n]) && API.functions.some((f) => f.startsWith(`${name}.`));
    return inner ? null : name;
  }
  return null;
}

// ---------------------------------------------------------------------------------------------- sintaxe (só compila)

/** Script clássico: só COMPILA o código (não executa nada). Devolve a mensagem do erro ou null. */
function syntaxError(code) {
  try { new vm.Script(code); return null; } catch (e) { return e.message; }
}

/** CommonJS (.cjs): compilado como o corpo de uma função, como o Node faz. */
function commonJsError(code) {
  const body = code.replace(/^#![^\n]*/, ''); // o Node ignora a linha "#!/usr/bin/env node"
  try { new vm.Script(`(function (exports, require, module, __filename, __dirname) {${body}\n})`); return null; } catch (e) { return e.message; }
}

const moduleCache = new Map();
/**
 * Módulo ES DE VERDADE: o Node compila (node --check) um .mjs temporário e acusa erro de sintaxe, import/export
 * inválidos e declarações repetidas. Nada é executado. Resultado em cache pelo conteúdo.
 */
function moduleSyntaxError(code) {
  const key = crypto.createHash('sha1').update(code).digest('hex');
  if (moduleCache.has(key)) return moduleCache.get(key);
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-mod-'));
  let result = null;
  try {
    const f = path.join(dir, 'm.mjs');
    fs.writeFileSync(f, code);
    const r = spawnSync(process.execPath, ['--check', f], { encoding: 'utf8', timeout: 30000 });
    if (r.error) result = `não foi possível verificar o módulo (${r.error.message})`;
    else if (r.status !== 0) {
      const lines = (r.stderr || '').split(/\r?\n/);
      const msg = (lines.find((l) => /^\w*Error:/.test(l.trim())) || 'erro de sintaxe').trim();
      const at = lines.find((l) => /m\.mjs:\d+$/.test(l.trim()));
      const line = at ? /m\.mjs:(\d+)$/.exec(at.trim())[1] : null;
      result = msg + (line ? ` (linha ${line})` : '');
    }
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
  moduleCache.set(key, result);
  return result;
}

const hasModuleSyntax = (text) => /^\s*(import\s+[\w{*"'$]|import\s*\(|export\s+(default|const|let|var|function|class|async|\{|\*))/m.test(text);

// ---------------------------------------------------------------------------------------------- imports e HTML

const isRemote = (ref) => /^[a-z][a-z0-9+.-]*:|^\/\//i.test(ref);
const stripQuery = (ref) => ref.replace(/[?#].*$/, '');

/** Caminho do pacote que `spec` aponta, a partir de `from` (arquivo que contém a referência). null = fora do pacote. */
function resolveRel(from, spec) {
  const clean = stripQuery(spec);
  const joined = clean.startsWith('/') ? clean.slice(1) : path.posix.join(path.posix.dirname(from), clean);
  const norm = path.posix.normalize(joined);
  return norm.startsWith('..') ? null : norm;
}

/** Especificadores de import estáticos (no começo de instrução) e dinâmicos com texto literal. */
function importSpecifiers(code) {
  const stripped = code.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:\\"'`])\/\/[^\n]*/g, '$1 ');
  const specs = new Set();
  for (const m of stripped.matchAll(/^\s*import\s+(?:[\w*${}\s,]+?\s+from\s+)?(["'])([^"']+)\1/gm)) specs.add(m[2]);
  for (const m of stripped.matchAll(/^\s*export\s+(?:\*(?:\s+as\s+\w+)?|\{[^}]*\})\s+from\s+(["'])([^"']+)\1/gm)) specs.add(m[2]);
  for (const m of stripped.matchAll(/\bimport\s*\(\s*(["'])([^"']+)\1\s*\)/g)) specs.add(m[2]);
  return [...specs];
}

/** Scripts de um HTML: inline (código e tipo) e externos (src e tipo), mais os mapas de importação. */
function scanHtml(text) {
  const scripts = [];
  for (const s of text.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)) {
    const attrs = s[1];
    const type = (/\btype\s*=\s*["']?([^"'\s>]+)/i.exec(attrs) || [])[1] || '';
    const src = (/\bsrc\s*=\s*["']([^"']+)["']/i.exec(attrs) || [])[1] || null;
    scripts.push({ attrs, type: type.toLowerCase(), src, code: s[2] });
  }
  return scripts;
}

const EXAMPLE_DIR = /(^|\/)(examples?|samples?|docs?)\//i;
const EXAMPLE_MARK = /quil:example/i;
const isExample = (rel, text) => EXAMPLE_DIR.test(rel) || EXAMPLE_MARK.test(text.slice(0, 400));

// ---------------------------------------------------------------------------------------------- metadados JSON

const parseJson = (text) => JSON.parse(text.replace(/^﻿/, ''));
const SEMVER = /^\d+\.\d+\.\d+(?:[-+][0-9A-Za-z.+-]+)?$/;

/** quil.development.json / quil-dev+json: notas da versão (o Quil lê; um JSON quebrado é erro para quem gera o app). */
export function checkDevNotes(obj) {
  const problems = [];
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) return ['as notas da versão precisam ser um objeto JSON'];
  if (obj.appVersion !== undefined && typeof obj.appVersion !== 'string') problems.push('appVersion deve ser texto');
  for (const k of ['changes', 'pending', 'limitations', 'testsDone', 'testsNotDone', 'fixedIssues']) {
    if (obj[k] !== undefined && !Array.isArray(obj[k])) problems.push(`${k} deve ser uma lista`);
  }
  return problems;
}

/**
 * quil.limitations.json / application/quil-limitations+json (item 16): limitações DO QUIL percebidas pela IA.
 * Devolve a lista de problemas (texto). Dado inerte: nada daqui é executado nem muda permissões.
 */
export function checkLimitations(obj, bytes = 0) {
  const L = LIMITATIONS_LIMITS;
  const problems = [];
  if (bytes > L.bytes) problems.push(`relatório com ${bytes} bytes (máximo ${L.bytes}): o Quil não o indexa`);
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) return [...problems, 'o relatório precisa ser um objeto JSON'];
  if (obj.schemaVersion !== 1) problems.push('schemaVersion deve ser 1');
  for (const k of ['appVersion', 'targetSdkQuil']) {
    if (obj[k] !== undefined && (typeof obj[k] !== 'string' || obj[k].length > 40)) problems.push(`${k} deve ser um texto de até 40 caracteres`);
  }
  if (!Array.isArray(obj.items)) return [...problems, 'items deve ser uma lista (pode ser vazia)'];
  if (obj.items.length > L.items) problems.push(`items com ${obj.items.length} entradas (máximo ${L.items})`);
  const ids = new Set();
  obj.items.forEach((it, i) => {
    const at = `items[${i}]`;
    if (it === null || typeof it !== 'object' || Array.isArray(it)) { problems.push(`${at} deve ser um objeto`); return; }
    if (typeof it.id !== 'string' || !/^[a-z0-9][a-z0-9._-]{0,63}$/.test(it.id)) problems.push(`${at}.id inválido (1-64 de a-z 0-9 . _ -)`);
    else if (ids.has(it.id)) problems.push(`${at}.id repetido: ${it.id} (ambíguo: o Quil recusa o relatório)`);
    else ids.add(it.id);
    if (typeof it.feature !== 'string' || !it.feature.trim() || it.feature.length > 80) problems.push(`${at}.feature deve ser um texto de 1 a 80 caracteres`);
    if (typeof it.summary !== 'string' || !it.summary.trim() || it.summary.length > L.summary) problems.push(`${at}.summary deve ter de 1 a ${L.summary} caracteres`);
    for (const k of ['impact', 'evidence']) {
      if (typeof it[k] !== 'string' || !it[k].trim() || it[k].length > L.detail) problems.push(`${at}.${k} é obrigatório (1 a ${L.detail} caracteres)`);
    }
    for (const k of ['workaround', 'requestedChange']) {
      if (it[k] !== undefined && (typeof it[k] !== 'string' || it[k].length > L.detail)) problems.push(`${at}.${k} deve ser um texto de até ${L.detail} caracteres`);
    }
    if (!LIMITATION_KINDS.includes(it.kind)) problems.push(`${at}.kind deve ser um de: ${LIMITATION_KINDS.join(', ')}`);
    if (!LIMITATION_CONFIDENCE.includes(it.confidence)) problems.push(`${at}.confidence deve ser um de: ${LIMITATION_CONFIDENCE.join(', ')}`);
  });
  return problems;
}

const EXPORT_ENTRY = /^[A-Za-z0-9._\/-]{1,200}$/;
const EXPORT_INLINE = /^#[A-Za-z][A-Za-z0-9_-]{0,63}$/;
const EXPORT_COST_KINDS = ['local', 'network', 'paid'];
const EXPORT_LOCALITIES = ['device', 'lan', 'internet'];
const EXPORT_JSON_TYPES = ['string', 'number', 'integer', 'boolean', 'object', 'array', 'null'];
/** Limites do Nexus: linha GERADA por tools/build-skill.py a partir do Kotlin (NexusLimits, NexusSchema.MAX_DEPTH), igual a tests/fixtures/nexus-limites.json. */
export const NEXUS_LIMITS = Object.freeze({"fileBytes": 262144, "tools": 64, "schemaChars": 32768, "schemaDepth": 16, "entryBytes": 1000000});

/** Forma de um JSON Schema do contrato (recursiva, como NexusContractParser.shape): a validação dos dados é do Quil. */
function exportSchemaShape(s, at, p, depth) {
  if (depth > NEXUS_LIMITS.schemaDepth) { p.push(`${at}.profundidade do esquema acima de ${NEXUS_LIMITS.schemaDepth}`); return; }
  if ('$ref' in s) p.push(`${at}.$ref não é suportado pelo Nexus (escreva o esquema por extenso)`);
  if (s.type !== undefined) {
    const types = typeof s.type === 'string' ? [s.type] : Array.isArray(s.type) ? s.type : [];
    if (!types.length || types.some((t) => typeof t !== 'string' || !EXPORT_JSON_TYPES.includes(t))) p.push(`${at}.type deve ser um de ${EXPORT_JSON_TYPES.join(', ')}`);
  }
  const props = s.properties;
  if (props !== undefined) {
    if (props === null || typeof props !== 'object' || Array.isArray(props)) p.push(`${at}.properties deve ser um objeto`);
    else for (const [k, v] of Object.entries(props)) if (v !== null && typeof v === 'object' && !Array.isArray(v)) exportSchemaShape(v, `${at}.properties.${k}`, p, depth + 1);
  }
  if (s.required !== undefined) {
    if (!Array.isArray(s.required) || s.required.some((r) => typeof r !== 'string')) p.push(`${at}.required deve ser uma lista de nomes`);
    else if (props !== null && typeof props === 'object' && !Array.isArray(props)) for (const r of s.required) if (!(r in props)) p.push(`${at}.required cita «${r}», que não está em properties`);
  }
  for (const k of ['items', 'additionalProperties']) if (s[k] !== null && typeof s[k] === 'object' && !Array.isArray(s[k])) exportSchemaShape(s[k], `${at}.${k}`, p, depth + 1);
  for (const k of ['anyOf', 'oneOf', 'allOf']) {
    if (Array.isArray(s[k])) s[k].forEach((n, i) => { if (n !== null && typeof n === 'object' && !Array.isArray(n)) exportSchemaShape(n, `${at}.${k}[${i}]`, p, depth + 1); });
  }
}

function exportSchema(t, key, at, p) {
  const s = t[key];
  if (s === null || typeof s !== 'object' || Array.isArray(s)) { p.push(`${at}.${key} deve ser um JSON Schema (objeto)`); return; }
  if (JSON.stringify(s).length > NEXUS_LIMITS.schemaChars) { p.push(`${at}.${key} passa de ${NEXUS_LIMITS.schemaChars / 1024} KiB`); return; }
  exportSchemaShape(s, `${at}.${key}`, p, 0);
}

/** Valida UMA ferramenta (as mesmas regras de NexusContractParser.tool). Devolve a lista de problemas dela. */
function exportTool(t, i) {
  const p = [];
  const at = `tools[${i}]`;
  if (typeof t.id !== 'string' || !/^[a-z][a-z0-9_-]*(\.[a-z][a-z0-9_-]*)+$/.test(t.id)) p.push(`${at}.id inválido (ex.: imagem.ocr)`);
  if (typeof t.version !== 'string' || !SEMVER.test(t.version)) p.push(`${at}.version deve seguir o versionamento semântico (1.2.0)`);
  if (typeof t.description !== 'string' || !t.description.trim() || t.description.length > 400) p.push(`${at}.description é obrigatório (até 400 caracteres)`);
  const entryOk = typeof t.entry === 'string' && ((EXPORT_ENTRY.test(t.entry) && !t.entry.split('/').some((s) => s === '..' || s === '.')) || EXPORT_INLINE.test(t.entry));
  if (!entryOk) p.push(`${at}.entry inválido`);
  if (typeof t.handler !== 'string' || !/^[A-Za-z_$][\w$]{0,63}$/.test(t.handler)) p.push(`${at}.handler deve ser um nome de função`);
  if (!EXPORT_RUNTIMES.includes(t.runtime)) p.push(`${at}.runtime deve ser um de: ${EXPORT_RUNTIMES.join(', ')}`);
  exportSchema(t, 'inputSchema', at, p);
  exportSchema(t, 'outputSchema', at, p);
  if (!Array.isArray(t.effects) || t.effects.some((e) => typeof e !== 'string')) p.push(`${at}.effects deve ser uma lista de textos`);
  if (typeof t.network !== 'boolean') p.push(`${at}.network deve ser true ou false`);
  if (!Number.isInteger(t.timeoutMs) || t.timeoutMs < 100 || t.timeoutMs > 600000) p.push(`${at}.timeoutMs deve ser um inteiro entre 100 e 600000`);
  // opcionais da 4.11.0: título, permissões, custo, localidade, idiomas, idempotência
  if (t.title !== undefined && (typeof t.title !== 'string' || !t.title.trim() || t.title.length > 80)) p.push(`${at}.title deve ser um texto de até 80 caracteres`);
  if (t.permissions !== undefined) {
    if (!Array.isArray(t.permissions)) p.push(`${at}.permissions deve ser uma lista de permissões do Quil`);
    else for (const n of t.permissions) if (typeof n !== 'string' || !API.permissions.includes(n)) p.push(`${at}.permissions cita «${n}», que não é uma permissão do Quil`);
  }
  const net = typeof t.network === 'boolean' ? t.network : null;
  if (t.cost !== undefined) {
    const c = t.cost;
    if (c === null || typeof c !== 'object' || Array.isArray(c)) p.push(`${at}.cost deve ser um objeto`);
    else {
      if (typeof c.kind !== 'string' || !EXPORT_COST_KINDS.includes(c.kind)) p.push(`${at}.cost.kind deve ser local, network ou paid`);
      if (c.estimatedMs !== undefined && !(Number.isInteger(c.estimatedMs) && c.estimatedMs >= 0 && c.estimatedMs <= 3600000)) p.push(`${at}.cost.estimatedMs deve ser um inteiro de 0 a 3600000`);
      if (c.memoryMb !== undefined && !(Number.isInteger(c.memoryMb) && c.memoryMb >= 0 && c.memoryMb <= 4096)) p.push(`${at}.cost.memoryMb deve ser um inteiro de 0 a 4096`);
      if (c.notes !== undefined && !(typeof c.notes === 'string' && c.notes.length <= 200)) p.push(`${at}.cost.notes deve ser um texto de até 200 caracteres`);
      if (EXPORT_COST_KINDS.includes(c.kind)) {
        if (c.kind === 'local' && net === true) p.push(`${at}.cost.kind é local, mas network é true`);
        if (c.kind !== 'local' && net === false) p.push(`${at}.cost.kind é ${c.kind}, mas network é false`);
      }
    }
  }
  if (t.locality !== undefined) {
    if (typeof t.locality !== 'string' || !EXPORT_LOCALITIES.includes(t.locality)) p.push(`${at}.locality deve ser device, lan ou internet`);
    else {
      if (t.locality === 'device' && net === true) p.push(`${at}.locality é device, mas network é true`);
      if (t.locality !== 'device' && net === false) p.push(`${at}.locality é ${t.locality}, mas network é false`);
    }
  }
  if (t.languages !== undefined) {
    if (!Array.isArray(t.languages) || t.languages.length > 16) p.push(`${at}.languages deve ser uma lista de até 16 códigos de idioma`);
    else for (const l of t.languages) if (typeof l !== 'string' || !/^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})?$/.test(l)) p.push(`${at}.languages cita um código inválido: ${l}`);
  }
  if (t.idempotent !== undefined && typeof t.idempotent !== 'boolean') p.push(`${at}.idempotent deve ser true ou false`);
  return p;
}

/**
 * quil.exports.json (F01), como o Quil o lê: {fileOk, fileProblems, tools: [ids aceitos], bad: [índices recusados], problems: [{index, id, message}]}.
 * Uma ferramenta ruim não derruba as outras; um schemaVersion desconhecido não é interpretado (nenhuma ferramenta).
 */
export function parseExports(obj) {
  const none = (fileProblems) => ({ fileOk: false, fileProblems, tools: [], bad: [], problems: [] });
  if (obj === null || typeof obj !== 'object' || Array.isArray(obj)) return none(['quil.exports.json precisa ser um objeto JSON']);
  if (obj.schemaVersion !== 1) return none(['schemaVersion deve ser 1']);
  if (!Array.isArray(obj.tools)) return none(['tools deve ser uma lista']);
  const fileProblems = [];
  if (obj.tools.length > NEXUS_LIMITS.tools) fileProblems.push(`tools com mais de ${NEXUS_LIMITS.tools} ferramentas (as demais foram ignoradas)`);
  const out = { fileOk: fileProblems.length === 0, fileProblems, tools: [], bad: [], problems: [] };
  const seen = new Set();
  obj.tools.slice(0, NEXUS_LIMITS.tools).forEach((t, i) => {
    if (t === null || typeof t !== 'object' || Array.isArray(t)) { out.bad.push(i); out.problems.push({ index: i, id: null, message: `tools[${i}] deve ser um objeto` }); return; }
    const own = exportTool(t, i);
    if (own.length === 0 && seen.has(t.id)) own.push(`tools[${i}].id repetido: ${t.id}`);
    if (own.length === 0) { seen.add(t.id); out.tools.push(t.id); return; }
    out.bad.push(i);
    for (const message of own) out.problems.push({ index: i, id: typeof t.id === 'string' ? t.id : null, message });
  });
  return out;
}

/** quil.exports.json: ferramentas que o app oferece a outros apps (F01). Devolve os problemas em texto. */
export function checkExports(obj) {
  const r = parseExports(obj);
  return [...r.fileProblems, ...r.problems.map((p) => p.message)];
}

// ---------------------------------------------------------------------------------------------- 4.9: aceleração de modelos (R2)

const ACCELERATORS = ['cpu', 'xnnpack', 'nnapi', 'auto'];
const MODEL_OPTIONS_49 = ['accelerator', 'npuOnly', 'fp16', 'nchw'];

/** Texto entre os parênteses de cada `Quil.models.load(...)` (código sem comentários; respeita textos entre aspas e crases). */
export function modelLoadCalls(code) {
  const text = stripComments(code);
  const out = [];
  for (const m of text.matchAll(/\bQuil\s*\.\s*models\s*\.\s*load\s*\(/g)) {
    let depth = 1;
    let quote = null;
    let i = m.index + m[0].length;
    const start = i;
    for (; i < text.length && depth > 0; i++) {
      const c = text[i];
      if (quote) { if (c === '\\') i++; else if (c === quote) quote = null; continue; }
      if (c === '"' || c === "'" || c === '`') quote = c;
      else if (c === '(' || c === '{' || c === '[') depth++;
      else if (c === ')' || c === '}' || c === ']') depth--;
    }
    out.push(text.slice(start, i - 1));
  }
  return out;
}

/** Código sem comentários e sem o conteúdo de strings (as aspas ficam): o que sobra são nomes e chamadas de verdade. */
export function codeOnly(code) {
  let out = '';
  for (let i = 0; i < code.length; i++) {
    const c = code[i];
    const n = code[i + 1];
    if (c === '/' && n === '/') { while (i < code.length && code[i] !== '\n') i++; out += '\n'; continue; }
    if (c === '/' && n === '*') { const end = code.indexOf('*/', i + 2); i = end < 0 ? code.length : end + 1; out += ' '; continue; }
    if (c === '"' || c === "'" || c === '`') {
      let j = i + 1;
      while (j < code.length && code[j] !== c) { if (code[j] === '\\') j++; else if (code[j] === '\n' && c !== '`') break; j++; }
      out += c + c;
      i = j;
      continue;
    }
    out += c;
  }
  return out;
}

/**
 * Chamadas `.report()` x sessões de Quil.models.load (V5 N3). Segue as variáveis que recebem a sessão (`const m = await
 * Quil.models.load(...)`, `.then(m => ...)`, apelidos `const s = m`, o namespace apelidado `const models = Quil.models` e
 * `const { load } = Quil.models`). certain: algum report() é com certeza da sessão; uncertain: receptores de origem
 * desconhecida (parâmetro, global, expressão), que só merecem um aviso; objetos locais declarados de outro jeito são ignorados.
 */
export function modelSessionReports(code) {
  const text = codeOnly(code);
  const ns = new Set(['Quil.models', 'window.Quil.models']);
  for (const m of text.matchAll(/\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:window\s*\.\s*)?Quil\s*\.\s*models\b(?!\s*\.)/g)) ns.add(m[1]);
  const loaders = [];
  for (const n of ns) loaders.push(n.replace(/\./g, '\\s*\\.\\s*') + '\\s*\\.\\s*load');
  for (const m of text.matchAll(/\b(?:const|let|var)\s*\{([^}]*)\}\s*=\s*(?:window\s*\.\s*)?Quil\s*\.\s*models\b/g)) {
    for (const part of m[1].split(',')) {
      const [key, alias] = part.split(':').map((x) => x && x.trim());
      if (key === 'load') loaders.push(escapeRe(alias || key));
    }
  }
  const load = `(?:${loaders.join('|')})\\s*\\(`;
  const session = new Set();
  const declared = new Set();
  for (const m of text.matchAll(/\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*([^;\n]*)/g)) {
    declared.add(m[1]);
    if (new RegExp(`^(?:await\\s+)?${load}`).test(m[2].trim())) session.add(m[1]);
  }
  for (const m of text.matchAll(/(?:^|[^\w$.])([A-Za-z_$][\w$]*)\s*=\s*await\s+([^;\n]*)/g)) if (new RegExp(`^${load}`).test(m[2].trim())) session.add(m[1]);
  for (const m of text.matchAll(new RegExp(`${load}[^;]*?\\)\\s*\\.\\s*then\\s*\\(\\s*(?:async\\s*)?(?:function\\s*[\\w$]*\\s*)?\\(?\\s*([A-Za-z_$][\\w$]*)`, 'g'))) session.add(m[1]);
  let grew = true;
  while (grew) {
    grew = false;
    for (const m of text.matchAll(/\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*([A-Za-z_$][\w$]*)\s*[;\n]/g)) {
      if (session.has(m[2]) && !session.has(m[1])) { session.add(m[1]); grew = true; }
    }
  }
  let certain = false;
  const uncertain = [];
  for (const m of text.matchAll(/(\S)?\s*\.\s*report\s*\(/g)) {
    const before = text.slice(0, m.index + (m[1] ? 1 : 0));
    const recv = /([A-Za-z_$][\w$]*)\s*$/.exec(before);
    const name = recv ? recv[1] : '';
    if (name && /(?:^|[^\w$])errors\s*$/.test(before) && /Quil\s*\.\s*errors\s*$/.test(before)) continue;
    if (name === 'errors') continue;
    if (name && session.has(name)) { certain = true; continue; }
    if (new RegExp(`${load}[^;]*\\)\\s*$`).test(before)) { certain = true; continue; }
    if (name && declared.has(name)) continue;
    uncertain.push(name || '(expressão)');
  }
  return { certain, uncertain };
}

/**
 * Opção accelerator de Quil.models.load e a sessão `report()` (4.9.0). Devolve [{level:'error'|'warning', msg}].
 *  - 'nnapi' exige a permissão `accelerator` (roda sem isolamento): sem ela o Quil recusa. 'cpu', 'xnnpack' e 'auto' NÃO exigem
 *    (o 'auto' nunca pergunta e recua sozinho);
 *  - a opção e o report() só existem a partir do Quil 4.9.0: minQuil menor (ou ausente) é apontado.
 */
export function checkModelsUsage(code, manifest) {
  const problems = [];
  const calls = modelLoadCalls(code);
  if (!calls.length) return problems;
  const declaredMin = manifest && typeof manifest.minQuil === 'string' ? manifest.minQuil : '';
  const perms = new Set((manifest && manifest.permissions) || []);
  const since = (API.since && API.since.options) || {};
  const needs = (what, version, level) => {
    if (declaredMin && compareVersions(declaredMin, version) < 0) {
      problems.push({ level, msg: `${what} só existe a partir do Quil ${version}, mas o manifesto declara "minQuil": "${declaredMin}": num Quil mais antigo a opção é ignorada ou a função não existe; declare "minQuil": "${version}"` });
    } else if (!declaredMin) {
      problems.push({ level: 'warning', msg: `${what} só existe a partir do Quil ${version} e o manifesto não declara minQuil: declare "minQuil": "${version}" para um Quil antigo recusar a instalação` });
    }
  };
  let usesNnapi = false;
  for (const args of calls) {
    const literal = /\baccelerator\s*:\s*(["'`])([^"'`]*)\1/.exec(args);
    const dynamic = !literal && (/\baccelerator\s*:/.test(args) || /[{,]\s*accelerator\s*[,}]/.test(args));
    const v = since['models.load#accelerator'] || '4.9.0';
    if (literal) {
      const value = literal[2].trim().toLowerCase();
      if (!ACCELERATORS.includes(value)) problems.push({ level: 'error', msg: `Quil.models.load: accelerator «${literal[2]}» não existe (use ${ACCELERATORS.map((a) => `"${a}"`).join(', ')})` });
      else if (value === 'nnapi') {
        usesNnapi = true;
        if (!perms.has('accelerator')) problems.push({ level: 'error', msg: 'Quil.models.load com accelerator "nnapi" exige a permissão "accelerator" no manifesto (o Quil recusa a chamada sem ela); para recuar sozinho para a CPU sem pedir nada, use "auto"' });
        needs('accelerator "nnapi"', v, 'error');
      } else needs(`a opção accelerator "${value}"`, v, 'warning');
    } else if (dynamic) {
      problems.push({ level: 'warning', msg: 'Quil.models.load: o valor de accelerator é calculado e o validador não vê se é "nnapi"; se for, declare a permissão "accelerator"' });
      needs('a opção accelerator', v, 'warning');
    }
    // npuOnly, fp16 e nchw só existem no nnapi (e no auto, que pode escolhê-lo); fora disso o Quil responde bad_args
    for (const opt of MODEL_OPTIONS_49.slice(1)) {
      if (!new RegExp(`\\b${opt}\\s*:`).test(args) || dynamic) continue;
      const value = literal ? literal[2].trim().toLowerCase() : 'cpu';
      if (value !== 'nnapi' && value !== 'auto') problems.push({ level: 'error', msg: `Quil.models.load: ${opt} só vale com accelerator "nnapi" ou "auto" (aqui seria "${value}"): o Quil responde bad_args` });
      else needs(`a opção ${opt}`, since[`models.load#${opt}`] || v, 'warning');
    }
  }
  // a sessão devolvida por load: m.report() (Quil.errors.report e um report() qualquer de outro objeto são outra coisa; V5 N3)
  const reportSince = since['models.load#report'] || (API.since && API.since.functions && API.since.functions['models.report']) || '4.9.0';
  const sessions = modelSessionReports(code);
  if (sessions.certain) needs('a sessão do modelo .report()', reportSince, 'error');
  else if (sessions.uncertain.length && declaredMin && compareVersions(declaredMin, reportSince) < 0) {
    problems.push({ level: 'warning', msg: `${sessions.uncertain[0]}.report(): o validador não sabe se é a sessão de Quil.models.load (report() só existe a partir do Quil ${reportSince}); se for, declare "minQuil": "${reportSince}" — se for outro objeto, ignore este aviso` });
  }
  if (usesNnapi && !/\breport\s*\(/.test(code)) problems.push({ level: 'warning', msg: 'accelerator "nnapi" sem conferir model.report(): o provedor efetivo (accelerator.effective) pode ser a CPU; mostre o que rodou de fato' });
  return problems;
}

// ---------------------------------------------------------------------------------------------- quil.exports.json x arquivos (R4)

/**
 * ABI quil-wasm/1 (4.12.0): o que o módulo precisa exportar e o que pode importar. Comando WASI: handler "_start", entrada JSON
 * na entrada padrão, saída JSON na saída padrão. Função pura: memory, quil_alloc(len) e handler(ptr, len) -> i64 (ptr<<32|len).
 * Importações permitidas: wasi_snapshot_preview1.* (sem disco: path_open devolve ENOTCAPABLE) e quil.progress(f64).
 */
/** Script de ferramenta shell (vai inteiro em `sh -c`); o mesmo número de NexusRuntimes.MAX_SHELL_BYTES. */
export const MAX_SHELL_BYTES = 120000;

export function wasmAbiProblems(bytes, handler) {
  let mod;
  try {
    mod = new WebAssembly.Module(bytes);
  } catch (e) {
    return [`não é um módulo WebAssembly válido (${String(e.message || e).slice(0, 120)})`];
  }
  const p = [];
  const ex = new Map(WebAssembly.Module.exports(mod).map((e) => [e.name, e.kind]));
  if (ex.get('memory') !== 'memory') p.push('o módulo não exporta memory');
  if (handler === '_start') {
    if (ex.get('_start') !== 'function') p.push('comando WASI sem _start exportado');
  } else {
    if (ex.get(handler) !== 'function') p.push(`o handler «${handler}» não é exportado pelo módulo`);
    if (ex.get('quil_alloc') !== 'function') p.push('o módulo não exporta quil_alloc(len) (ABI quil-wasm/1)');
  }
  for (const im of WebAssembly.Module.imports(mod)) {
    if (im.kind !== 'function') p.push(`importa ${im.module}.${im.name} (${im.kind}): o Quil só oferece funções`);
    else if (im.module !== 'wasi_snapshot_preview1' && !(im.module === 'quil' && im.name === 'progress')) p.push(`importa ${im.module}.${im.name}, que o Quil não oferece (só wasi_snapshot_preview1 sem disco e quil.progress)`);
  }
  return p;
}

const EXPORT_EXT = { js: /\.(m?js)$/i, node: /\.(m?js|cjs)$/i, wasm: /\.wasm$/i, python: /\.py$/i, shell: /\.sh$/i };
const JSON_TYPES = ['string', 'number', 'integer', 'boolean', 'object', 'array', 'null'];
const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** O módulo exporta `name`? Só leitura do texto: export function/const/class, lista `export { a as b }` e CommonJS. */
export function exportsName(code, name) {
  const text = stripComments(code);
  const n = escapeRe(name);
  if (new RegExp(`\\bexport\\s+(?:async\\s+)?function\\s*\\*?\\s*${n}\\b`).test(text)) return true;
  if (new RegExp(`\\bexport\\s+(?:const|let|var|class)\\s+${n}\\b`).test(text)) return true;
  for (const m of text.matchAll(/\bexport\s*\{([^}]*)\}/g)) {
    for (const item of m[1].split(',')) {
      const parts = item.trim().split(/\s+as\s+/);
      if ((parts[1] || parts[0]).trim() === name) return true;
    }
  }
  if (new RegExp(`\\b(?:module\\.)?exports\\.${n}\\s*=`).test(text) || new RegExp(`\\b(?:module\\.)?exports\\[\\s*["']${n}["']\\s*\\]\\s*=`).test(text)) return true;
  const cjs = /\bmodule\.exports\s*=\s*\{([\s\S]*?)\}/.exec(text);
  return !!cjs && new RegExp(`(?:^|[,{\\s])${n}\\s*(?:[,:}(]|$)`).test(cjs[1]);
}

/**
 * O que quil.exports.json promete precisa existir no pacote (o Quil só anuncia a ferramenta depois disto): o arquivo de `entry`,
 * a extensão certa para o `runtime`, o `handler` exportado (JS, Node e Python), o módulo WASM de verdade e o contrato dos esquemas.
 * `read(rel)` devolve os bytes do arquivo do pacote (ou null). Devolve [{level, msg}].
 */
export function checkExportFiles(obj, fileSet, read, manifest, inline = new Map()) {
  const problems = [];
  if (obj === null || typeof obj !== 'object' || !Array.isArray(obj.tools)) return problems; // a forma já foi reportada por checkExports
  const perms = new Set((manifest && manifest.permissions) || []);
  const handlerOk = (t, code) => (t.runtime === 'python' ? new RegExp(`^\\s*(?:async\\s+)?def\\s+${escapeRe(t.handler)}\\s*\\(`, 'm').test(code)
    : t.runtime === 'js' || t.runtime === 'node' ? exportsName(code, t.handler) : true);
  const handlerMsg = (at, t, where, who) => `${at}.handler «${t.handler}» não é exportado por ${where}${who}${t.runtime === 'python' ? ' (esperado def ' + t.handler + '(...))' : ` (esperado export function ${t.handler}(...))`}`;
  obj.tools.forEach((t, i) => {
    if (t === null || typeof t !== 'object') return;
    const at = `tools[${i}]`;
    const who = typeof t.id === 'string' ? ` (ferramenta ${t.id})` : '';
    const handlerValid = typeof t.handler === 'string' && /^[A-Za-z_$][\w$]{0,63}$/.test(t.handler);
    if (typeof t.entry === 'string' && EXPORT_INLINE.test(t.entry)) {
      // código no próprio HTML: <script type="application/quil-tool" id="...">, inerte (nunca executado pela página)
      const code = inline.get(t.entry.slice(1));
      if (code === undefined) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}»: não há <script type="application/quil-tool" id="${t.entry.slice(1)}"> no HTML${who}` });
      else if (t.runtime === 'wasm' || t.runtime === 'shell') problems.push({ level: 'error', msg: `${at}.entry «${t.entry}»: uma ferramenta ${t.runtime} precisa de um arquivo no pacote${who}` });
      else if (handlerValid && !handlerOk(t, code)) problems.push({ level: 'error', msg: handlerMsg(at, t, `o bloco ${t.entry}`, who) });
    } else if (typeof t.entry === 'string' && EXPORT_ENTRY.test(t.entry) && !t.entry.split('/').some((s) => s === '..' || s === '.')) {
      const entry = t.entry.replace(/^\.\//, '');
      if (!fileSet.has(entry)) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}» não existe no pacote${who}: o Quil não pode anunciar uma ferramenta sem o módulo` });
      else {
        const ext = EXPORT_EXT[t.runtime];
        if (ext && !ext.test(entry)) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}» não combina com runtime "${t.runtime}" (esperado ${String(ext).replace(/^\/|\/i$/g, '')})${who}` });
        else {
          const bytes = read(entry);
          if (bytes) {
            if (bytes.length > NEXUS_LIMITS.entryBytes) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}» passa de ${NEXUS_LIMITS.entryBytes / 1000} mil bytes${who}` });
            else if (t.runtime === 'wasm') {
              if (!(bytes.length >= 8 && bytes[0] === 0 && bytes[1] === 0x61 && bytes[2] === 0x73 && bytes[3] === 0x6d)) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}» não é um módulo WebAssembly (faltam os bytes 00 61 73 6d)${who}` });
              else for (const msg of wasmAbiProblems(bytes, t.handler)) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}»: ${msg}${who}` });
            } else if (t.runtime === 'shell') {
              if (bytes.length > MAX_SHELL_BYTES) problems.push({ level: 'error', msg: `${at}.entry «${t.entry}» passa de ${MAX_SHELL_BYTES / 1000} mil bytes (o script vai inteiro em sh -c)${who}` });
            } else if (handlerValid && !handlerOk(t, bytes.toString('utf8'))) problems.push({ level: 'error', msg: handlerMsg(at, t, t.entry, who) });
          }
        }
      }
    }
    if (t.network === true && !['network.internet', 'network.local', 'network.loopback'].some((p) => perms.has(p))) {
      problems.push({ level: 'warning', msg: `${at}.network é true mas o manifesto não declara network.internet, network.local nem network.loopback${who}: a chamada será recusada` });
    }
    if (Array.isArray(t.permissions)) {
      for (const n of t.permissions) if (manifest && typeof n === 'string' && !perms.has(n)) problems.push({ level: 'warning', msg: `${at}.permissions cita «${n}», que o manifesto não declara${who}: a ferramenta ficará bloqueada até o usuário permitir` });
    }
    if ((t.runtime === 'wasm' || t.runtime === 'shell') && t.network === true) {
      problems.push({ level: 'error', msg: `${at}: ferramentas ${t.runtime} rodam sem rede; tire network: true (o Quil recusa a ferramenta)${who}` });
    }
  });
  return problems;
}

// ---------------------------------------------------------------------------------------------- pacote final (.quil/.zip)

/** Mesmas regras de nome do importador (BundleExtractor.safeName): null = lixo a ignorar; lança para nome perigoso. */
function safeName(raw) {
  if (raw.includes('\u0000')) throw new ZipError('nome de arquivo com byte nulo');
  let n = raw.replace(/\\/g, '/');
  while (n.startsWith('./')) n = n.slice(2);
  if (!n) return null;
  if (n.startsWith('/') || /^[A-Za-z]:/.test(n)) throw new ZipError(`caminho absoluto no pacote («${raw}»)`);
  const parts = n.split('/').filter((p) => p && p !== '.');
  if (!parts.length) return null;
  if (parts.includes('..')) throw new ZipError(`o pacote tenta sair da própria pasta («${raw}»)`);
  if (parts[0] === '__MACOSX' || parts[parts.length - 1] === '.DS_Store' || parts[parts.length - 1].toLowerCase() === 'thumbs.db') return null;
  if (parts.some((p) => p.length > 200) || parts.reduce((a, p) => a + p.length + 1, 0) > 600) throw new ZipError(`nome de arquivo longo demais («${raw.slice(0, 60)}…»)`);
  if (parts.some((p) => [...p].some((c) => c.charCodeAt(0) < 32 || c.charCodeAt(0) === 127))) throw new ZipError('nome de arquivo com caracteres de controle');
  return parts.join('/') + (n.endsWith('/') ? '/' : '');
}

/** Abre o pacote em uma pasta temporária conferindo CRC, tamanhos e nomes. Devolve {dir, root, cleanup, info} ou null. */
function unpackArtifact(file, errors, warnings) {
  const buf = fs.readFileSync(file);
  if (buf.length > PACKAGE_LIMITS.totalBytes) { errors.push(`pacote maior que ${PACKAGE_LIMITS.totalBytes >> 20} MB`); return null; }
  let entries;
  try { entries = readZip(buf); } catch (e) { errors.push(`pacote ${path.basename(file)}: ${e.message}`); return null; }
  if (entries.length > PACKAGE_LIMITS.entries) { errors.push(`pacote com ${entries.length} entradas (máximo ${PACKAGE_LIMITS.entries})`); return null; }
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'quil-art-'));
  const cleanup = () => fs.rmSync(dir, { recursive: true, force: true });
  const seen = new Set();
  let total = 0;
  let count = 0;
  try {
    for (const e of entries) {
      const name = safeName(e.name);
      if (name === null) continue;
      if (name.split('/').length - 1 > PACKAGE_LIMITS.depth) throw new ZipError('pastas aninhadas demais no pacote');
      const key = name.replace(/\/$/, '').toLowerCase();
      // Set.add devolve o próprio Set (não um booleano como o HashSet do Kotlin): é preciso perguntar antes
      if (seen.has(key)) throw new ZipError(`o pacote repete «${name.replace(/\/$/, '')}» (ambíguo, o Quil recusa)`);
      seen.add(key);
      if (e.dir) continue;
      if (e.symlink) warnings.push(`«${name}» é um link simbólico no zip: o Quil o grava como arquivo comum`);
      if (e.usize > PACKAGE_LIMITS.fileBytes) throw new ZipError(`«${name}» passa de ${PACKAGE_LIMITS.fileBytes >> 20} MB por arquivo`);
      total += e.usize;
      if (total > PACKAGE_LIMITS.totalBytes) throw new ZipError(`o pacote descompactado passa de ${PACKAGE_LIMITS.totalBytes >> 20} MB (possível bomba de compressão)`);
      if (e.usize > (50 << 20) && e.csize > 0 && e.usize / e.csize > 1000) warnings.push(`«${name}» tem taxa de compressão suspeita`);
      const data = readEntry(buf, e);
      const target = path.join(dir, ...name.split('/'));
      fs.mkdirSync(path.dirname(target), { recursive: true });
      fs.writeFileSync(target, data);
      count++;
    }
    if (count === 0) throw new ZipError('o pacote está vazio');
  } catch (e) {
    cleanup();
    if (e instanceof ZipError) { errors.push(`pacote ${path.basename(file)}: ${e.message}`); return null; }
    throw e;
  }
  // zip feito por "Compactar pasta": tudo dentro de UMA pasta (o Quil a remove)
  let root = dir;
  const kids = fs.readdirSync(dir, { withFileTypes: true });
  let flattened = false;
  if (kids.length === 1 && kids[0].isDirectory()) { root = path.join(dir, kids[0].name); flattened = true; warnings.push('o conteúdo está dentro de uma pasta única; o Quil a remove ao importar'); }
  return { dir, root, cleanup, info: { kind: 'zip', files: count, bytes: total, zipBytes: buf.length, flattened } };
}

// ---------------------------------------------------------------------------------------------- validação

export function validate(target, opts = {}) {
  const errors = [];
  const warnings = [];
  const legacy = !!opts.legacy;
  const stat = fs.statSync(target);
  if (stat.isFile() && /\.(quil|zip)$/i.test(target)) {
    const u = unpackArtifact(target, errors, warnings);
    if (!u) return { errors, warnings, manifest: null, artifact: { kind: 'zip' } };
    try {
      const r = validateTree(u.root, true, errors, warnings, { legacy });
      return { ...r, artifact: u.info };
    } finally { u.cleanup(); }
  }
  return validateTree(target, stat.isDirectory(), errors, warnings, { legacy });
}

function validateTree(target, isDir, errors, warnings, { legacy }) {
  const root = isDir ? target : path.dirname(target);
  let manifest = null;
  let entry = isDir ? null : path.basename(target);
  let files;
  try {
    if (isDir) {
      files = listFiles(target);
      const r = readAppManifest(target);
      manifest = r.manifest;
      entry = r.entry;
    } else {
      files = [path.basename(target)];
      const raw = embeddedManifest(fs.readFileSync(target, 'utf8'));
      manifest = raw ? JSON.parse(raw) : null;
    }
  } catch (e) {
    errors.push(`manifesto ou estrutura: ${e.message}`);
    return { errors, warnings, manifest };
  }

  if (!manifest) warnings.push('sem manifesto: o app não declara permissões (o Quil perguntará ao usar)');
  else checkManifest(manifest, errors, warnings, root, isDir);
  if (!isDir && fs.statSync(target).size > PACKAGE_LIMITS.htmlBytes) errors.push('HTML maior que 64 MB: use um pacote .quil');

  const fileSet = new Set(files);
  const codeFiles = files.filter((f) => /\.(html?|m?js|cjs)$/i.test(f) && !/(^|\/)(node_modules|vendor|lib)\//.test(f) && !/\.min\.js$/i.test(f));
  const abs = (rel) => (isDir ? path.join(target, rel) : target);
  const texts = new Map(codeFiles.map((rel) => [rel, fs.readFileSync(abs(rel), 'utf8').replace(/^﻿/, '')]));

  // 1) O que cada HTML carrega: scripts externos (clássicos ou módulos), módulos em linha e mapas de importação
  const kindOf = new Map(); // arquivo -> 'module' | 'classic' (só os alcançados a partir de um HTML ou de um import)
  const importMapKeys = [];
  const queue = [];
  const inlineModules = []; // {rel, code}
  for (const rel of codeFiles.filter((f) => /\.html?$/i.test(f))) {
    for (const s of scanHtml(texts.get(rel))) {
      if (s.type === 'importmap') {
        try {
          const map = parseJson(s.code);
          importMapKeys.push(...Object.keys(map.imports || {}));
          for (const scope of Object.values(map.scopes || {})) importMapKeys.push(...Object.keys(scope));
        } catch (e) { errors.push(`${rel}: o mapa de importação (importmap) não é JSON válido`); }
        continue;
      }
      if (s.src) {
        if (isRemote(s.src)) continue;
        const target2 = resolveRel(rel, s.src);
        if (target2 && fileSet.has(target2)) {
          const k = s.type === 'module' ? 'module' : 'classic';
          if (!kindOf.has(target2) || k === 'module') { kindOf.set(target2, k); if (k === 'module') queue.push(target2); }
        }
      } else if (s.type === 'module') inlineModules.push({ rel, code: s.code });
    }
  }
  // 2) Grafo de imports dos módulos (a partir dos HTML e dos módulos em linha)
  const unresolved = [];
  const bare = [];
  const remoteImports = [];
  const visitImports = (rel, code) => {
    for (const spec of importSpecifiers(code)) {
      if (isRemote(spec)) { if (/^https?:|^\/\//i.test(spec)) remoteImports.push([rel, spec]); continue; }
      if (!spec.startsWith('.') && !spec.startsWith('/')) {
        if (!importMapKeys.some((k) => k === spec || (k.endsWith('/') && spec.startsWith(k)))) bare.push([rel, spec]);
        continue;
      }
      const t = resolveRel(rel, spec);
      if (!t || !fileSet.has(t)) { unresolved.push([rel, spec]); continue; }
      if (/\.(m?js|cjs)$/i.test(t) && kindOf.get(t) !== 'module') { kindOf.set(t, 'module'); queue.push(t); }
    }
  };
  for (const m of inlineModules) visitImports(m.rel, m.code);
  for (let i = 0; i < queue.length; i++) { const rel = queue[i]; if (texts.has(rel)) visitImports(rel, texts.get(rel)); }
  // Workers e importScripts: arquivos referenciados por nome
  for (const [rel, text] of texts) {
    for (const m of text.matchAll(/\b(?:new\s+(?:Shared)?Worker\s*\(|importScripts\s*\()\s*(?:new\s+URL\s*\(\s*)?(["'])([^"']+)\1/g)) {
      const t = isRemote(m[2]) ? null : resolveRel(rel, m[2]);
      if (t && fileSet.has(t) && !kindOf.has(t)) kindOf.set(t, 'classic');
    }
  }
  for (const [rel, spec] of unresolved) errors.push(`${rel}: o import «${spec}» não existe no pacote`);
  for (const [rel, spec] of bare) errors.push(`${rel}: o import «${spec}» não resolve (o WebView não entende nomes soltos): inclua um importmap ou use um caminho relativo`);
  const externals = [];
  for (const [rel, spec] of remoteImports) externals.push(spec);

  // 3) Cada arquivo de código: Quil.*, sintaxe (clássico, módulo ou CommonJS), avisos
  const used = new Set();
  let usesQuil = false;
  const checked = { classic: 0, module: 0, json: [] };
  const flag = (rel, text, level) => (level === 'error' && !isExample(rel, text) ? errors : warnings);
  for (const rel of codeFiles) {
    const text = texts.get(rel);
    if (/\bQuil\./.test(text)) usesQuil = true;
    for (const call of findCalls(text)) {
      if (call === 'version') continue;
      const resolved = resolveCall(call);
      if (resolved) { used.add(resolved); continue; }
      errors.push(`${rel}: Quil.${call}() não existe no SDK ${API.version} (veja references/api/quil.d.ts)`);
    }
    if (/\.html?$/i.test(rel)) {
      checkHtml(text, rel, abs(rel), isDir, errors, warnings, inlineModules.filter((m) => m.rel === rel));
      externals.push(...[...text.matchAll(/<(?:script|link)\b[^>]*(?:src|href)\s*=\s*["'](https?:\/\/[^"']+)["']/gi)].map((m) => m[1]));
    } else {
      const reached = kindOf.has(rel);
      const kind = /\.mjs$/i.test(rel) ? 'module' : /\.cjs$/i.test(rel) ? 'cjs' : kindOf.get(rel) || (hasModuleSyntax(text) ? 'module' : 'classic');
      // .mjs é módulo por definição (erro mesmo sem ninguém referenciar). Os demais só são erro se o navegador os carrega
      // (ou se o app é novo); num site antigo, arquivo de código solto só avisa.
      const level = legacy && !reached && !/\.mjs$/i.test(rel) ? 'warning' : 'error';
      const problem = kind === 'module' ? moduleSyntaxError(text) : kind === 'cjs' ? commonJsError(text) : syntaxError(text);
      if (kind === 'module') checked.module++; else checked.classic++;
      if (problem) flag(rel, text, level).push(`${rel}: sintaxe${isExample(rel, text) ? ' (arquivo de exemplo incompleto)' : ''}: ${problem}`);
    }
    if (/SharedArrayBuffer/.test(text) && !(manifest && manifest.threads === true)) warnings.push(`${rel}: SharedArrayBuffer só existe com "threads": true no manifesto (Quil 4.12.0) e num WebView que aceite isolar a origem; teste self.crossOriginIsolated e tenha um caminho sem threads`);
    else if (/SharedArrayBuffer/.test(text) && !/crossOriginIsolated/.test(text)) warnings.push(`${rel}: "threads" depende do WebView do aparelho: teste self.crossOriginIsolated antes de criar um SharedArrayBuffer`);
    if (/\bfts5\b/i.test(text)) errors.push(`${rel}: FTS5 não existe no SQLite do Android: use FTS4`);
    if (/navigator\.(usb|hid|requestMIDIAccess)\b/.test(text)) warnings.push(`${rel}: API web ausente no WebView; use o módulo Quil correspondente`);
    // desde a 4.12.0 o Quil completa estas APIs padrão; num Quil anterior elas não existem
    const webApi = /navigator\.(share|bluetooth|serial|wakeLock)\b|new\s+Notification\s*\(|show(?:Open|Save)FilePicker\s*\(|showDirectoryPicker\s*\(/.exec(text);
    if (webApi && !(manifest && typeof manifest.minQuil === 'string' && compareVersions(manifest.minQuil, '4.12.0') >= 0) && !guardsWebApi(text)) {
      warnings.push(`${rel}: ${webApi[0].replace(/\s*\($/, '')} só funciona a partir do Quil 4.12.0: declare "minQuil": "4.12.0", teste se existe ou use o módulo Quil correspondente`);
    }
    if (/(sk-[A-Za-z0-9_-]{20,}|AKIA[0-9A-Z]{16}|ghp_[A-Za-z0-9]{20,}|-----BEGIN (RSA |EC )?PRIVATE KEY-----)/.test(text)) errors.push(`${rel}: parece haver uma chave ou token no arquivo: remova (use Quil.secrets)`);
  }
  // o código que o app oferece a outros (linguagens e motores) não roda na página, mas precisa estar inteiro
  const offered = new Map();
  for (const e of (manifest && Array.isArray(manifest.engines) && manifest.engines) || []) if (e && /^#/.test(e.module || '')) offered.set(e.module.slice(1), 'module');
  for (const l of (manifest && Array.isArray(manifest.languages) && manifest.languages) || []) if (l && /^#/.test(l.compiler || '')) offered.set(l.compiler.slice(1), 'classic');
  for (const rel of codeFiles.filter((f) => /\.html?$/i.test(f))) {
    for (const s of scanHtml(texts.get(rel))) {
      const blockId = s.type === 'quil+code' && (/\bid\s*=\s*["']([^"']+)/i.exec(s.attrs) || [])[1];
      const kind = blockId && offered.get(blockId);
      if (!kind) continue;
      offered.delete(blockId);
      const problem = kind === 'module' ? moduleSyntaxError(s.code) : syntaxError(s.code);
      if (problem) errors.push(`${rel}: sintaxe em #${blockId}: ${problem}`);
      else if (kind === 'module' ? !/export\s+(?:async\s+)?function\s+create\b|export\s*\{[^}]*\bcreate\b|export\s+const\s+create\b/.test(s.code) : !/\bcompile\b/.test(s.code)) {
        errors.push(kind === 'module' ? `${rel}: o motor #${blockId} não exporta create(host)` : `${rel}: o compilador #${blockId} não define compile(input)`);
      }
    }
  }
  for (const missing of offered.keys()) errors.push(`o manifesto aponta #${missing}, mas não há <script type="quil+code" id="${missing}">`);
  for (const m of inlineModules) {
    const problem = moduleSyntaxError(m.code);
    checked.module++;
    if (problem) errors.push(`${m.rel}: sintaxe no módulo em linha: ${problem}`);
  }

  // 3b) 4.9: opção accelerator de Quil.models.load e sessão report() (V5 R2)
  for (const rel of codeFiles) {
    for (const p of checkModelsUsage(texts.get(rel), manifest)) flag(rel, texts.get(rel), p.level).push(`${rel}: ${p.msg}`);
  }

  // 4) Metadados JSON do pacote: a ausência é aviso; o arquivo presente e quebrado é erro (legado: aviso, isolado)
  const jsonCheck = (name, fn) => {
    if (!isDir || !fileSet.has(name)) return;
    const raw = fs.readFileSync(path.join(target, name), 'utf8');
    const level = legacy ? warnings : errors;
    checked.json.push(name);
    let obj;
    try { obj = parseJson(raw); } catch (e) { level.push(`${name}: não é JSON válido (${e.message.replace(/^.*?:\s*/, '')})${legacy ? '; ignorado e nunca executado' : ''}`); return; }
    for (const p of fn(obj, Buffer.byteLength(raw))) level.push(`${name}: ${p}`);
  };
  jsonCheck('quil.development.json', (o, bytes) => [...checkDevNotes(o), ...(bytes > 512 * 1024 ? ['maior que 512 KB: o Quil não lê'] : [])]);
  jsonCheck('quil.limitations.json', (o, bytes) => checkLimitations(o, bytes));
  // F01/F02: o contrato pode estar em quil.exports.json (pacote) e/ou num bloco inerte do HTML de entrada
  // (<script type="application/quil-exports+json">, com o código em <script type="application/quil-tool" id="...">).
  {
    const htmlText = entry && texts.has(entry) && /\.html?$/i.test(entry) ? texts.get(entry) : null;
    const blocks = [];
    const inline = new Map();
    if (htmlText) {
      for (const sc of scanHtml(htmlText)) {
        if (sc.type === 'application/quil-exports+json') blocks.push(sc.code);
        else if (sc.type === 'application/quil-tool') {
          const id = (/\bid\s*=\s*["']([A-Za-z][A-Za-z0-9_-]{0,63})["']/i.exec(sc.attrs) || [])[1];
          if (id && !inline.has(id)) inline.set(id, sc.code);
        }
      }
    }
    const level = legacy ? warnings : errors;
    const canon = (v) => JSON.stringify(v, (k, x) => (x && typeof x === 'object' && !Array.isArray(x) ? Object.fromEntries(Object.keys(x).sort().map((q) => [q, x[q]])) : x));
    let fromFile = null;
    let fromBlock = null;
    if (isDir && fileSet.has('quil.exports.json')) {
      const raw = fs.readFileSync(path.join(target, 'quil.exports.json'), 'utf8');
      checked.json.push('quil.exports.json');
      if (Buffer.byteLength(raw) > NEXUS_LIMITS.fileBytes) level.push(`quil.exports.json: passa de ${NEXUS_LIMITS.fileBytes / 1024} KiB: o Quil não o lê`);
      try { fromFile = parseJson(raw); } catch (e) { level.push(`quil.exports.json: não é JSON válido (${e.message.replace(/^.*?:\s*/, '')})${legacy ? '; ignorado e nunca executado' : ''}`); }
    }
    if (blocks.length) {
      checked.json.push(`${entry}#exports`);
      if (new Set(blocks.map((b) => b.trim())).size > 1) level.push(`${entry}: há mais de um bloco application/quil-exports+json com conteúdo diferente: o Quil não aceita nenhum (duplicidade ambígua)`);
      else {
        if (Buffer.byteLength(blocks[0]) > NEXUS_LIMITS.fileBytes) level.push(`${entry}: o bloco application/quil-exports+json passa de ${NEXUS_LIMITS.fileBytes / 1024} KiB`);
        try { fromBlock = parseJson(blocks[0]); } catch (e) { level.push(`${entry}: o bloco application/quil-exports+json não é JSON válido`); }
      }
    }
    if (fromFile && fromBlock && canon(fromFile) !== canon(fromBlock)) level.push(`o pacote traz quil.exports.json e um bloco no HTML com conteúdo diferente: o Quil não aceita nenhum (duplicidade ambígua)`);
    const contract = fromFile || fromBlock;
    if (contract) {
      for (const p of checkExports(contract)) level.push(`${fromFile ? 'quil.exports.json' : entry}: ${p}`);
      // R4: o que o contrato promete precisa existir no pacote (entry, runtime, handler, módulo WASM, contrato dos esquemas)
      const readFile = (rel) => { try { return fs.readFileSync(path.join(target, ...rel.split('/'))); } catch (e) { return null; } };
      for (const p of checkExportFiles(contract, fileSet, isDir ? readFile : () => null, manifest, inline)) (p.level === 'error' && !legacy ? errors : warnings).push(`${fromFile ? 'quil.exports.json' : entry}: ${p.msg}`);
    }
  }
  jsonCheck('package.json', (o) => (o && typeof o === 'object' ? [] : ['precisa ser um objeto JSON']));
  // blocos em linha no HTML de entrada (apps de arquivo único)
  for (const rel of codeFiles.filter((f) => /\.html?$/i.test(f))) {
    for (const s of scanHtml(texts.get(rel))) {
      if (/quil-limitations\+json/i.test(s.type)) {
        let obj = null;
        try { obj = parseJson(s.code); } catch (e) { (legacy ? warnings : errors).push(`${rel}: o bloco quil-limitations+json não é JSON válido`); continue; }
        for (const p of checkLimitations(obj, Buffer.byteLength(s.code))) (legacy ? warnings : errors).push(`${rel}: limitações: ${p}`);
        checked.json.push(`${rel}#limitations`);
      }
    }
  }

  const declared = new Set((manifest && manifest.permissions) || []);
  for (const fn of used) {
    for (const [key, perms] of Object.entries(NEEDS)) {
      if (key.endsWith('.') ? fn.startsWith(key) : fn === key) {
        for (const p of perms) {
          const alts = p.split('|');
          if (!alts.some((a) => declared.has(a)) && !(p === 'storage.files' && declared.has('storage.all'))) warnings.push(`Quil.${fn} costuma exigir "${alts.join('" ou "')}", que não está declarada`);
        }
      }
    }
    // V5 N2: a ponte recusa estes métodos sem a permissão (tabela lida do Kotlin por tools/build-skill.py); só quando NEEDS não cobre
    const gate = API.methodPermissions && API.methodPermissions[fn];
    if (gate && !declared.has(gate) && !Object.keys(NEEDS).some((key) => (key.endsWith('.') ? fn.startsWith(key) : fn === key))) {
      warnings.push(`Quil.${fn} exige a permissão "${gate}" (o Quil recusa a chamada sem ela), que não está declarada no manifesto`);
    }
    if (NETWORK_CALLS.includes(fn) && !NETWORK.some((p) => declared.has(p))) warnings.push(`Quil.${fn} exige uma permissão de rede (${NETWORK.join(', ')}) e nenhuma está declarada`);
    for (const [prefix, runtime] of Object.entries(RUNTIMES)) {
      const runtimes = ((manifest && manifest.runtimes) || []).map((r) => String(r).split('@')[0]);
      if (fn.startsWith(prefix) && !runtimes.includes(runtime)) errors.push(`Quil.${fn} exige "${runtime}" em "runtimes" no manifesto`);
    }
  }
  // função -> permissão, no sentido inverso: o que o código usa explica cada permissão declarada (ao atualizar um app, o que sobra sai)
  const permissions = { needed: {}, unused: [] };
  const need = (p, fn) => { (permissions.needed[p] ||= []).push(fn); };
  for (const fn of used) {
    const rule = Object.entries(NEEDS).filter(([key]) => (key.endsWith('.') ? fn.startsWith(key) : fn === key));
    for (const [, perms] of rule) for (const p of perms) { const alts = p.split('|'); need(alts.find((a) => declared.has(a)) || alts[0], fn); }
    const gate = !rule.length && API.methodPermissions && API.methodPermissions[fn];
    if (gate) need(gate, fn);
    if (NETWORK_CALLS.includes(fn)) need(NETWORK.find((p) => declared.has(p)) || NETWORK[0], fn);
  }
  const allCode = stripComments([...texts.values()].join('\n'));
  // só afirma que sobra quando o código não monta o nome da função em tempo de execução (Quil[x]) nem usa a API da Web equivalente
  if (declared.size && !/\bQuil\s*\[|=\s*(window\.)?Quil\s*[;,\n)]/.test(allCode)) {
    for (const p of declared) if (!permissions.needed[p] && WEB_USE[p] && !WEB_USE[p].test(allCode)) permissions.unused.push(p);
    if (permissions.unused.length) warnings.push(`permissões declaradas sem uso encontrado no código: ${permissions.unused.join(', ')}; tire as que não precisa (cada uma é uma pergunta a mais para o usuário)`);
  }
  // versão de ENTRADA de cada função usada x minQuil declarado (V5 R6): só aviso, e só se o app não testa se a função existe
  const declaredMin = manifest && typeof manifest.minQuil === 'string' ? manifest.minQuil : '';
  const fsince = (API.since && API.since.functions) || {};
  if (declaredMin && used.size) {
    const clean = stripComments([...texts.values()].join('\n'));
    const guarded = (fn) => {
      const parts = fn.split('.');
      for (let n = 1; n < parts.length; n++) {
        if (new RegExp(`\\bQuil\\s*\\.\\s*${parts.slice(0, n).map(escapeRe).join('\\s*\\.\\s*')}\\b(?!\\s*\\.\\s*[A-Za-z_$])`).test(clean)) return true;
      }
      return false;
    };
    const tooNew = [...used].filter((fn) => fsince[fn] && compareVersions(declaredMin, fsince[fn]) < 0 && !guarded(fn));
    if (tooNew.length) {
      tooNew.sort((a, b) => compareVersions(fsince[b], fsince[a]));
      const sample = tooNew.slice(0, 4).map((fn) => `Quil.${fn}() (${fsince[fn]})`).join(', ') + (tooNew.length > 4 ? ` e mais ${tooNew.length - 4}` : '');
      warnings.push(`o manifesto declara "minQuil": "${declaredMin}", mas o código chama ${sample} sem testar se existe: num Quil mais antigo o app quebra; declare "minQuil": "${fsince[tooNew[0]]}" ou teste if (Quil.<módulo>)`);
    }
  }
  if (externals.length && !declared.has('network.internet')) warnings.push(`recursos da internet (${externals[0]}) sem "network.internet": o app não funcionará offline; inclua-os no pacote`);
  if (usesQuil && ![...texts.values()].some((t) => /window\.Quil|typeof Quil/.test(t))) {
    warnings.push('o app não verifica se window.Quil existe (mostre um aviso fora do Quil)');
  }
  // contrato da 4.4.0: botão de feedback e notas da versão
  if (usesQuil && !used.has('feedback.open') && !used.has('feedback.button') && !used.has('feedback.send')) {
    warnings.push('sem botão de feedback: chame Quil.feedback.open() (ou Quil.feedback.button()) — veja references/modules/feedback-errors.md');
  }
  const hasNotes = (isDir && fileSet.has('quil.development.json')) || [...texts.values()].some((t) => /application\/quil-dev\+json/i.test(t));
  if (usesQuil && !hasNotes) warnings.push('sem notas da versão: inclua quil.development.json ou <script type="application/quil-dev+json"> (o que mudou, pendências, testes)');
  return { errors: [...new Set(errors)], warnings: [...new Set(warnings)], manifest, used: [...used].sort(), permissions, entry, checked };
}

function checkManifest(m, errors, warnings, root, isDir) {
  if (typeof m.id !== 'string' || !/^[a-z0-9][a-z0-9._-]{1,63}$/.test(m.id)) errors.push('id inválido (2-64 de a-z 0-9 . _ -)');
  if (typeof m.name !== 'string' || !m.name.trim() || m.name.length > 40) errors.push('name inválido (1-40)');
  if (typeof m.version !== 'string' || !/^[0-9A-Za-z][0-9A-Za-z._+\-]{0,23}$/.test(m.version)) errors.push('version inválida');
  if (m.description && String(m.description).length > 200) errors.push('description com mais de 200 caracteres');
  const perms = m.permissions || [];
  if (!Array.isArray(perms) || perms.length > 64) errors.push('permissions deve ser uma lista (máx. 64)');
  else perms.filter((p) => !API.permissions.includes(p)).forEach((p) => errors.push(`permissão desconhecida: ${p}`));
  if (m.minQuil !== undefined && !/^\d{1,3}(\.\d{1,4}){0,2}$/.test(m.minQuil)) errors.push('minQuil inválido');
  for (const [campo, validos, efeito] of [
    ['display', ['standard', 'immersive'], 'abre com as barras do sistema'],
    ['zoom', ['fixed', 'page'], 'a escala da página fica fixa'],
  ]) {
    if (m[campo] !== undefined && m[campo] !== null && !(typeof m[campo] === 'string' && validos.includes(m[campo].trim().toLowerCase()))) {
      warnings.push(`"${campo}" deve ser ${validos.map((v) => `"${v}"`).join(' ou ')}; o Quil vai ignorá-lo e ${efeito}`);
    }
  }
  for (const campo of ['legacy', 'threads']) if (m[campo] !== undefined && typeof m[campo] !== 'boolean') warnings.push(`"${campo}" deve ser true ou false; o Quil vai ignorá-lo`);
  checkIntegration(m, errors, warnings, root, isDir);
  if (m.created !== undefined && m.created !== null) {
    const t = typeof m.created === 'string' ? Date.parse(m.created) : NaN;
    if (typeof m.created !== 'string' || !/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?(Z|[+-]\d{2}:\d{2})$/.test(m.created) || Number.isNaN(t)) {
      warnings.push('"created" deve ser data e hora COM fuso, como 2026-03-01T12:00:00Z (data sem hora vira outro dia conforme o fuso); o Quil vai ignorá-la e mostrar "desconhecida"');
    } else if (t < Date.UTC(1990, 0, 1)) warnings.push('"created" é anterior a 1990: confira o ano; o Quil vai ignorá-la');
    else if (t > Date.now() + 24 * 3600 * 1000) warnings.push('"created" está no futuro: confira o relógio ou o ano; o Quil vai ignorá-la');
  }
  const features = [...((m.requires && m.requires.features) || []), ...(m.optional || [])];
  features.filter((f) => !FEATURES.includes(f)).forEach((f) => errors.push(`recurso desconhecido em requires/optional: ${f}`));
  if (m.entry !== undefined) {
    if (!/^[A-Za-z0-9._\/-]{1,200}\.html?$/.test(m.entry) || m.entry.split('/').some((s) => s === '..' || s === '.' || !s)) errors.push('entry inválido');
    else if (isDir && !fs.existsSync(path.join(root, m.entry))) errors.push(`entry não existe: ${m.entry}`);
  }
}

/** Como o app aparece fora da própria tela (4.12.0): atalhos, Compartilhar, linguagens e motores. As regras são as de AppIntegration.kt; o Quil ignora o que estiver errado. */
function checkIntegration(m, errors, warnings, root, isDir) {
  const id = /^[A-Za-z0-9_.-]{1,40}$/;
  const ignored = (what, why) => warnings.push(`${what} será ignorado pelo Quil: ${why}`);
  const inside = (u) => typeof u === 'string' && !/^[a-z][a-z0-9+.-]*:|^\/\/|\\/i.test(u) && !u.split(/[?#]/)[0].split('/').includes('..');
  const list = (campo) => {
    if (m[campo] === undefined || m[campo] === null) return [];
    if (Array.isArray(m[campo])) return m[campo];
    ignored(`"${campo}"`, 'deve ser uma lista'); return [];
  };
  const seen = new Set();
  const shortcuts = list('shortcuts');
  if (shortcuts.length > 6) ignored('shortcuts além do sexto', 'o Android mostra poucos');
  shortcuts.slice(0, 6).forEach((s, i) => {
    if (!s || !id.test(s.id || '') || !String(s.name || '').trim() || seen.has(s.id)) ignored(`shortcuts[${i}]`, 'precisa de id único (letras, números, _ . -) e name');
    else if (s.url !== undefined && !inside(s.url)) ignored(`shortcuts[${i}]`, 'url precisa ser uma página do próprio app');
    if (s) seen.add(s.id);
  });
  if (m.share !== undefined && m.share !== null && m.share !== false) {
    if (typeof m.share !== 'object' || Array.isArray(m.share)) ignored('"share"', 'use {"accept": ["image/*"], "text": true}');
    else {
      const bad = [].concat(m.share.accept || []).filter((a) => !/^(\*|[a-z0-9.+-]{1,40})\/(\*|[A-Za-z0-9.+-]{1,80})$/.test(String(a).trim()));
      if (bad.length) ignored(`share.accept ${bad.slice(0, 3).join(', ')}`, 'use tipos como image/* ou application/pdf');
    }
  }
  const file = (ref) => typeof ref === 'string' && (/^#[A-Za-z0-9_.-]{1,40}$/.test(ref) || (inside(ref) && ref !== ''));
  for (const [campo, chave] of [['languages', 'compiler'], ['engines', 'module']]) {
    const ids = new Set();
    list(campo).slice(0, 12).forEach((e, i) => {
      const nome = `${campo}[${i}]`;
      if (!e || !id.test(e.id || '') || ids.has(e.id)) return ignored(nome, 'precisa de id único (letras, números, _ . -)');
      ids.add(e.id);
      if (!file(e[chave])) return ignored(nome, `${chave}: caminho no pacote ou #id de um <script type="quil+code">`);
      if (campo === 'languages' && ![].concat(e.extensions || []).length) ignored(nome, 'extensions: ao menos uma, como "sol"');
      if (isDir && !e[chave].startsWith('#') && !fs.existsSync(path.join(root, e[chave]))) errors.push(`${nome}.${chave} não existe no pacote: ${e[chave]}`);
    });
  }
}

/**
 * Política de tela de um app novo (V5 item 18): o que ele traz SEM o usuário pedir. Só avisos (o app abre do mesmo jeito),
 * cada um com o remédio. Ver references/app-quality.md, seção "Tela: a política padrão".
 */
export function screenPolicy(text, rel, file, isDir, warnings) {
  const w = (m) => warnings.push(`${rel}: tela: ${m}`);
  const viewport = /<meta\b[^>]*name\s*=\s*["']viewport["'][^>]*>/i.exec(text);
  const content = viewport ? (/content\s*=\s*["']([^"']*)["']/i.exec(viewport[0]) || [])[1] || '' : '';
  if (!viewport) w('falta <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">');
  else {
    if (/(^|[,;\s])width\s*=\s*\d/i.test(content)) w('layout rígido: o viewport fixa a largura em pixels; use width=device-width');
    else if (!/width\s*=\s*device-width/i.test(content)) w('o viewport não tem width=device-width');
    if (!/initial-scale\s*=\s*1(\.0)?\b/i.test(content)) w('o viewport não começa em initial-scale=1');
    if (/user-scalable\s*=\s*(no|0)|maximum-scale\s*=\s*1(\.0)?\b/i.test(content)) w('o viewport trava a ampliação (user-scalable=no / maximum-scale=1): quem precisa de zoom fica sem; o Quil já mantém a moldura estável');
  }
  const html = /<html\b[^>]*>/i.exec(text);
  if (html && !/\blang\s*=/i.test(html[0])) w('falta lang no <html> (leitor de tela e hifenização)');
  if (!/<main\b|role\s*=\s*["']main["']/i.test(text)) w('sem <main> (ponto de referência para leitor de tela e navegação por controle)');

  let css = '';
  for (const m of text.matchAll(/<style\b[^>]*>([\s\S]*?)<\/style>/gi)) css += m[1] + '\n';
  for (const m of text.matchAll(/\sstyle\s*=\s*"([^"]*)"|\sstyle\s*=\s*'([^']*)'/gi)) css += '*{' + (m[1] ?? m[2]) + '}\n';
  if (isDir) {
    for (const m of text.matchAll(/<link\b[^>]*rel\s*=\s*["']stylesheet["'][^>]*>/gi)) {
      const h = /href\s*=\s*["']([^"'#?]+)/i.exec(m[0]);
      if (!h || /^[a-z]+:|^\/\//i.test(h[1])) continue;
      try { css += fs.readFileSync(path.join(path.dirname(file), h[1]), 'utf8') + '\n'; } catch { /* referência quebrada já é erro à parte */ }
    }
  }
  css = css.replace(/\/\*[\s\S]*?\*\//g, '');
  const rules = css.replace(/@(?:media|container|supports|layer)\b[^{]*\{/gi, '{'); // a condição de uma @media não é largura de layout
  const wide = [...rules.matchAll(/(?<![-\w])width\s*:\s*(\d{3,5})px/gi)].map((m) => +m[1]).filter((n) => n > 480);
  const minWide = [...rules.matchAll(/(?<![-\w])min-width\s*:\s*(\d{3,5})px/gi)].map((m) => +m[1]).filter((n) => n > 360);
  if (wide.length) w(`layout rígido: width de ${Math.max(...wide)}px num celular de ~360px; use %, rem, clamp() ou max-width`);
  if (minWide.length) w(`layout rígido: min-width de ${Math.max(...minWide)}px força rolagem lateral num celular; use max-width ou min-width: 0`);
  if (/\d\s*vh\b/i.test(rules) && !/\d\s*(dvh|svh|lvh)\b|-webkit-fill-available/i.test(rules)) {
    w('vh sozinho: com a barra de endereço e o teclado a altura muda; escreva `min-height: 100vh; min-height: 100dvh;` (a segunda é a que vale quando existe)');
  }
  const usesEnv = /env\(\s*safe-area-inset/i.test(rules);
  const cover = /viewport-fit\s*=\s*cover/i.test(content);
  if (cover && !usesEnv) w('viewport-fit=cover sem env(safe-area-inset-*): fora do Quil (navegador, app exportado) o conteúdo pode ficar atrás do recorte da câmera e das barras; aplique as áreas seguras UMA vez, no contêiner raiz (no Quil a página já é afastada pelo host e o valor é 0)');
  if (usesEnv && !cover && viewport) w('env(safe-area-inset-*) sem viewport-fit=cover no viewport: o valor é sempre 0');
  if ((/(^|[;{\s])outline\s*:\s*(none|0)\b|outline-style\s*:\s*none/i.test(rules)) && !/:focus-visible/i.test(rules)) {
    w('tira o contorno de foco (outline: none) sem :focus-visible: quem navega por controle, teclado ou leitor de tela perde onde está');
  }
  const noAlt = [...text.matchAll(/<img\b[^>]*>/gi)].filter((m) => !/\balt\s*=/i.test(m[0])).length;
  if (noAlt) w(`${noAlt} <img> sem alt (use alt="" se for só decoração)`);
  if (/\btabindex\s*=\s*["']?[1-9]/i.test(text)) w('tabindex positivo muda a ordem de foco; use tabindex="0" ou a ordem natural do HTML');
  const rigidAttr = [...text.matchAll(/<(?:table|div|td|body|iframe|section|main)\b[^>]*\swidth\s*=\s*["']?(\d{3,5})(?!\s*%)/gi)].map((m) => +m[1]).filter((n) => n > 480);
  if (rigidAttr.length) w(`layout rígido: atributo width=${Math.max(...rigidAttr)} num elemento de layout; use CSS fluido`);
}

function checkHtml(text, rel, file, isDir, errors, warnings, inlineModules) {
  if (!/<(html|!doctype|body|head|script|div|main|canvas)/i.test(text)) errors.push(`${rel}: não parece HTML`);
  screenPolicy(text, rel, file, isDir, warnings);
  let i = 0;
  for (const s of scanHtml(text)) {
    i++;
    // as notas da versão têm de ser JSON válido (o Quil ignora as quebradas)
    if (/quil-dev\+json/i.test(s.attrs)) {
      try { parseJson(s.code); } catch (e) { errors.push(`${rel}: notas da versão (quil-dev+json) não são JSON válido`); }
      continue;
    }
    if (/quil\+code|quil\+json|quil-limitations\+json|quil-exports\+json|quil-tool|application\/(ld\+)?json|importmap|text\/(template|x-)/i.test(s.attrs) || s.src) continue;
    if (s.type === 'module') continue; // verificado como módulo em validateTree
    if (/^\s*(import|export)\s+[\w{*"'$]/m.test(s.code)) { errors.push(`${rel}: o script ${i} usa import/export sem type="module"`); continue; }
    const problem = syntaxError(s.code);
    if (problem) errors.push(`${rel}: sintaxe no script ${i}: ${problem}`);
  }
  if (!isDir) {
    if (/<(script|link|img)\b[^>]*(src|href)\s*=\s*["'](?!https?:|data:|blob:|#|\/_quil\/)[^"']+\.(js|css|png|jpg|svg|wasm)["']/i.test(text)) {
      errors.push(`${rel}: arquivo único referencia arquivos locais: use um pacote .quil`);
    }
    return;
  }
  const noScripts = text.replace(/<script\b[\s\S]*?<\/script>/gi, (m) => m.slice(0, m.indexOf('>') + 1));
  for (const r of noScripts.matchAll(/<(?:script|link|img|source|video|audio|iframe)\b[^>]*?(?:src|href)\s*=\s*["']([^"'#?]+)/gi)) {
    const ref = r[1];
    if (/^[a-z]+:|^\/\//i.test(ref) || /^\/_quil\//i.test(ref) || ref.includes('${')) continue;
    const p = path.join(path.dirname(file), ref);
    if (!fs.existsSync(p)) errors.push(`${rel}: referência quebrada: ${ref}`);
  }
}

if (process.argv[1] && path.basename(process.argv[1]) === 'validate.mjs') {
  const args = process.argv.slice(2).filter((a) => !a.startsWith('--'));
  const target = args[0];
  if (!target || !fs.existsSync(target)) { console.error('uso: node validate.mjs <arquivo.html | pasta-do-app | pacote.quil> [--json] [--legacy]'); process.exit(2); }
  const r = validate(target, { legacy: process.argv.includes('--legacy') });
  if (process.argv.includes('--json')) console.log(JSON.stringify(r, null, 1));
  else {
    r.errors.forEach((e) => console.log('ERRO:  ' + e));
    r.warnings.forEach((w) => console.log('AVISO: ' + w));
    console.log(r.errors.length ? `FALHOU (${r.errors.length} erro(s))` : `OK (${r.used?.length || 0} funções do SDK usadas)`);
  }
  process.exit(r.errors.length ? 1 : 0);
}
