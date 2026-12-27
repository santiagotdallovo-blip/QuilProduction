'use strict';
/*
 * Quil: inicializador do Node nativo. Vai no APK como "libquilnodeboot.so" e roda o código do app, que chega por um
 * descritor próprio (QUIL_CODE_FD): no Android, processos isolados enxergam a linha de comando uns dos outros.
 *
 * O processo é ISOLADO: sem rede, sem disco gravável e sem nada do Quil. Arquivos da pasta privada do app e HTTP
 * passam pela ponte do Quil (descritores 3 e 4), que confere a identidade e as permissões do app:
 *   const quil = require('quil');  quil.writeText('a.txt', 'oi');  const r = await fetch('https://...')
 */
const fs = require('fs');
const Module = require('module');

const SAIDA = Number(process.env.QUIL_BROKER_OUT ?? -1);
const ENTRADA = Number(process.env.QUIL_BROKER_IN ?? -1);
const CODIGO = Number(process.env.QUIL_CODE_FD ?? -1);
const MODO = process.env.QUIL_NODE_MODE || 'commonjs';
const ARGS = JSON.parse(process.env.QUIL_ARGS || '[]');
for (const k of ['QUIL_CODE_FD', 'QUIL_ARGS', 'QUIL_NODE_MODE', 'QUIL_BROKER_OUT', 'QUIL_BROKER_IN']) delete process.env[k];

class QuilError extends Error {
  constructor(code, message) {
    super(`${code}: ${message}`);
    this.name = 'QuilError';
    this.code = code;
  }
}

let seq = 0;
let sobra = Buffer.alloc(0);

function lerAlgo() {
  const b = Buffer.alloc(65536);
  for (;;) {
    try {
      const n = fs.readSync(ENTRADA, b, 0, b.length, null);
      if (n === 0) throw new QuilError('bridge_closed', 'o Quil fechou a ponte');
      return b.subarray(0, n);
    } catch (e) {
      if (e.code !== 'EAGAIN' && e.code !== 'EINTR') throw e;
    }
  }
}

function lerLinha() {
  for (;;) {
    const i = sobra.indexOf(10);
    if (i >= 0) {
      const linha = sobra.subarray(0, i).toString('utf8');
      sobra = sobra.subarray(i + 1);
      return linha;
    }
    sobra = Buffer.concat([sobra, lerAlgo()]);
  }
}

function lerExato(n) {
  while (sobra.length < n) sobra = Buffer.concat([sobra, lerAlgo()]);
  const out = sobra.subarray(0, n);
  sobra = sobra.subarray(n);
  return Buffer.from(out);
}

function escrever(buf) {
  let off = 0;
  while (off < buf.length) {
    try {
      off += fs.writeSync(SAIDA, buf, off, buf.length - off);
    } catch (e) {
      if (e.code !== 'EAGAIN' && e.code !== 'EINTR') throw e;
    }
  }
}

/** Pedido cru ao Quil: devolve [resultado, Buffer]. Síncrono. */
function chamar(metodo, params, dados) {
  if (SAIDA < 0 || ENTRADA < 0) throw new QuilError('bridge_unavailable', 'este Node não está rodando dentro do Quil');
  const corpo = dados == null ? Buffer.alloc(0) : Buffer.from(dados);
  escrever(Buffer.from(JSON.stringify({ id: ++seq, m: metodo, p: params || {}, bytes: corpo.length }) + '\n'));
  if (corpo.length) escrever(corpo);
  const r = JSON.parse(lerLinha());
  const bytes = lerExato(r.bytes || 0);
  if (!r.ok) throw new QuilError((r.error && r.error.code) || 'error', (r.error && r.error.message) || '');
  return [r.result || {}, bytes];
}

function resposta(resultado, corpo) {
  return {
    status: resultado.status || 0,
    statusText: resultado.statusText || '',
    ok: resultado.status >= 200 && resultado.status < 300,
    url: resultado.url || '',
    headers: resultado.headers || {},
    body: corpo,
    text() { return corpo.toString('utf8'); },
    json() { return JSON.parse(corpo.toString('utf8')); },
  };
}

const quil = {
  QuilError,
  call: (metodo, params, dados) => chamar(metodo, params, dados),
  readBytes: (caminho) => chamar('fs.read', { path: caminho })[1],
  readText: (caminho, enc = 'utf8') => chamar('fs.read', { path: caminho })[1].toString(enc),
  writeBytes: (caminho, dados) => { chamar('fs.write', { path: caminho }, dados); },
  writeText: (caminho, texto) => { chamar('fs.write', { path: caminho }, Buffer.from(String(texto), 'utf8')); },
  appendText: (caminho, texto) => { chamar('fs.write', { path: caminho, append: true }, Buffer.from(String(texto), 'utf8')); },
  /** [{name, isDir, size, mtime}] */
  list: (caminho = '') => chamar('fs.list', { path: caminho })[0].entries || [],
  stat: (caminho) => chamar('fs.stat', { path: caminho })[0],
  exists: (caminho) => !!chamar('fs.stat', { path: caminho })[0].exists,
  mkdir: (caminho) => { chamar('fs.mkdir', { path: caminho }); },
  remove: (caminho) => { chamar('fs.remove', { path: caminho }); },
  /** HTTP pela rede do Quil, com as permissões de rede do app. Bloqueia até a resposta. */
  fetchSync(url, o = {}) {
    let corpo = o.body;
    if (corpo != null && typeof corpo !== 'string' && !Buffer.isBuffer(corpo)) corpo = Buffer.from(corpo);
    const params = { url: String(url), method: o.method || 'GET', headers: o.headers || {}, timeout: o.timeout || 30000, hasBody: corpo != null };
    const [r, b] = chamar('http.fetch', params, corpo == null ? null : Buffer.from(corpo));
    return resposta(r, b);
  },
  fetch(url, o) { return Promise.resolve().then(() => quil.fetchSync(url, o)); },
};
globalThis.quil = quil;

// require('quil') em qualquer módulo CommonJS
const carregar = Module._load;
Module._load = function (pedido, ...resto) {
  if (pedido === 'quil') return quil;
  return carregar.call(this, pedido, ...resto);
};

// fetch() global passa pela ponte (o processo não tem rede própria)
globalThis.fetch = async function (entrada, init = {}) {
  const url = typeof entrada === 'string' || entrada instanceof URL ? String(entrada) : entrada.url;
  const cabecalhos = {};
  new Headers(init.headers || (typeof entrada === 'object' && entrada.headers) || {}).forEach((v, k) => { cabecalhos[k] = v; });
  let corpo = init.body;
  if (corpo instanceof ArrayBuffer || ArrayBuffer.isView(corpo)) corpo = Buffer.from(corpo.buffer || corpo, corpo.byteOffset || 0, corpo.byteLength);
  else if (corpo != null && typeof corpo !== 'string') corpo = String(corpo);
  const r = quil.fetchSync(url, { method: init.method || 'GET', headers: cabecalhos, body: corpo });
  const semCorpo = r.status === 204 || r.status === 304 || r.body.length === 0;
  return new Response(semCorpo ? null : r.body, { status: r.status, statusText: r.statusText, headers: r.headers });
};

if (CODIGO < 0) {
  process.stderr.write('Quil: código ausente\n');
  process.exit(2);
}
let codigo = fs.readFileSync(CODIGO, 'utf8');
fs.closeSync(CODIGO);
process.argv = [process.argv[0], '/quil/main.js', ...ARGS.map(String)];

if (MODO.endsWith('typescript')) {
  // remove os tipos sem o aviso de recurso experimental do Node
  const avisar = process.emitWarning;
  process.emitWarning = () => {};
  try {
    codigo = Module.stripTypeScriptTypes(codigo);
  } finally {
    process.emitWarning = avisar;
  }
}

if (MODO.startsWith('module')) {
  import('data:text/javascript;base64,' + Buffer.from(codigo, 'utf8').toString('base64')).catch((e) => {
    console.error(e);
    process.exitCode = 1;
  });
} else {
  const arquivo = '/quil/main.js';
  const m = new Module(arquivo, null);
  m.filename = arquivo;
  m.paths = Module._nodeModulePaths('/quil');
  Module._cache[arquivo] = m;
  process.mainModule = m;
  m._compile(codigo, arquivo);
}
