/*
 * Coletora dos dados que o navegador guarda para UM app: localStorage, IndexedDB, arquivos do OPFS, Cache API e cookies.
 * O Quil a abre escondida na origem do app, com a tela dele fechada, para copiar, devolver e conferir (runtime/WebData.kt).
 * Saída: uma linha JSON por item, em ordem fixa, e os bytes grandes à parte. A mesma leitura feita de novo dá o mesmo resultado:
 * é assim que a cópia devolvida é conferida.
 */
(async function () {
  'use strict';
  const cfg = window.__porta, port = window.__quilPorta, MARK = '__quil.chegada', INLINE = 3072, PART = 512 * 1024;
  const waiting = new Map(); let seq = 0;
  port.onmessage = e => { const r = JSON.parse(e.data), w = waiting.get(r.id); waiting.delete(r.id); if (w) r.error ? w[1](new Error(r.error)) : w[0](r); };
  const send = (id, m) => new Promise((ok, no) => { waiting.set(id, [ok, no]); port.postMessage(m); });
  const ask = o => { o.id = ++seq; return send(o.id, JSON.stringify(o)); };
  const count = { localStorage: 0, databases: 0, records: 0, files: 0, caches: 0, cookies: 0 };

  const b64 = u => { let s = ''; for (let i = 0; i < u.length; i += 8192) s += String.fromCharCode.apply(null, u.subarray(i, i + 8192)); return btoa(s); };
  const unb64 = s => { const t = atob(s), u = new Uint8Array(t.length); for (let i = 0; i < t.length; i++) u[i] = t.charCodeAt(i); return u; };
  const req = r => new Promise((ok, no) => { r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error || new Error('erro do banco')); });
  const ended = t => new Promise((ok, no) => { t.oncomplete = () => ok(); t.onabort = t.onerror = () => no(t.error || new Error('transação desfeita')); });

  // ---------------------------------------------------------------- ler
  let lines = [], size = 0, blobs = 0;
  async function flush() { if (!lines.length) return; const d = lines.join('\n') + '\n'; lines = []; size = 0; await ask({ op: 'lines', d }); }
  async function line(o) { const s = JSON.stringify(o); lines.push(s); size += s.length; if (size > 262144) await flush(); }
  const skip = (where, why) => line({ k: 'x', w: where, y: String(why && why.message || why) });

  /** Bytes pequenos ficam na linha; os grandes viram [número, tamanho] e vão em partes. */
  async function bytes(x) {
    const blob = x instanceof Blob, n = blob ? x.size : x.byteLength;
    if (n <= INLINE) return b64(new Uint8Array(blob ? await x.arrayBuffer() : x));
    const ref = blobs++;
    try {
      for (let at = 0; at < n; at += PART) {
        const part = x.slice(at, Math.min(n, at + PART)), u = new Uint8Array(blob ? await part.arrayBuffer() : part);
        if (cfg.bin) {
          const id = ++seq, f = new Uint8Array(8 + u.length), v = new DataView(f.buffer);
          v.setUint32(0, id); v.setUint32(4, ref); f.set(u, 8); await send(id, f.buffer);
        } else await ask({ op: 'blob', n: ref, b: b64(u) });
      }
    } catch (e) { blobs--; await ask({ op: 'drop', n: ref }); throw e; }
    return [ref, n];
  }

  /** Tudo o que o navegador consegue clonar, com o tipo. O que não dá para levar (chave não exportável, arquivo do sistema) recusa o registro. */
  function encode(root, jobs) {
    const seen = new Map();
    const data = (slot, at, x) => { jobs.push(async () => { slot[at] = await bytes(x); }); return slot; };
    const list = a => { const o = []; for (let i = 0; i < a.length; i++) o.push(i in a ? enc(a[i]) : ['h']); return o; };
    function enc(v) {
      if (v === null || typeof v === 'string' || typeof v === 'boolean') return v;
      if (v === undefined) return ['u'];
      if (typeof v === 'number') return Number.isFinite(v) && !Object.is(v, -0) ? v : ['n', Object.is(v, -0) ? '-0' : String(v)];
      if (typeof v === 'bigint') return ['i', String(v)];
      if (seen.has(v)) return ['R', seen.get(v)];
      seen.set(v, seen.size);
      if (Array.isArray(v)) return ['A', list(v)];
      if (ArrayBuffer.isView(v)) return data(['t', v.constructor.name, null], 2, v.buffer.slice(v.byteOffset, v.byteOffset + v.byteLength));
      const t = Object.prototype.toString.call(v).slice(8, -1);
      switch (t) {
        case 'Object': return ['O', Object.keys(v).map(k => [k, enc(v[k])])];
        case 'Date': return ['d', Number.isNaN(v.getTime()) ? null : v.getTime()];
        case 'RegExp': return ['r', v.source, v.flags];
        case 'ArrayBuffer': return data(['b', null], 1, v);
        case 'Blob': return data(['B', null, v.type], 1, v);
        case 'File': return data(['F', null, v.type, v.name, v.lastModified], 1, v);
        case 'Map': return ['M', Array.from(v, ([a, b]) => [enc(a), enc(b)])];
        case 'Set': return ['S', Array.from(v, enc)];
        case 'Boolean': case 'Number': case 'String': case 'BigInt': return ['P', enc(v.valueOf())];
        case 'Error': return ['E', v.name, v.message];
        case 'ImageData': return data(['I', v.width, v.height, null], 3, v.data.buffer.slice(v.data.byteOffset, v.data.byteOffset + v.data.byteLength));
      }
      throw new Error(t === 'CryptoKey' ? 'chave de criptografia do navegador (não sai do aparelho)' : 'tipo ' + t + ' não pode ser copiado');
    }
    return enc(root);
  }

  async function readLocal() {
    const keys = []; for (let i = 0; i < localStorage.length; i++) keys.push(localStorage.key(i));
    for (const k of keys.sort()) { if (k === MARK) continue; const v = localStorage.getItem(k); if (v === null) throw new Error('o localStorage mudou durante a leitura'); count.localStorage++; await line({ k: 'ls', n: k, v }); }
  }

  async function readStore(db, name) {
    let from = null, n = 16;
    for (;;) {
      const os = db.transaction(name).objectStore(name), range = from === null ? null : IDBKeyRange.lowerBound(from, true);
      const kq = req(os.getAllKeys(range, n)), vq = req(os.getAll(range, n)).catch(e => e);
      const keys = await kq; let values = await vq;
      if (!keys.length) return;
      const before = size;
      for (let i = 0; i < keys.length; i++) {
        const where = db.name + ' › ' + name + ' › ' + (typeof keys[i] === 'object' ? 'registro' : String(keys[i]).slice(0, 60));
        try {
          // um valor estragado derruba a leitura em grupo: lê um por um e perde só ele
          const value = values instanceof Array ? values[i] : await req(db.transaction(name).objectStore(name).get(keys[i])), jobs = [];
          const o = { k: 'r', i: encode(keys[i], jobs), v: encode(value, jobs) };
          for (const j of jobs) await j();
          count.records++; await line(o);
        } catch (e) { if (e && e.message === 'sem_espaco') throw e; await skip(where, e); }
      }
      from = keys[keys.length - 1];
      n = Math.max(4, Math.min(512, size - before > 200000 ? n >> 1 : n * 2));
    }
  }

  async function readDatabases() {
    if (!indexedDB.databases) { await skip('IndexedDB', 'este WebView não lista os bancos'); return; }
    const all = (await indexedDB.databases()).filter(d => d.name !== undefined).sort((a, b) => a.name < b.name ? -1 : 1);
    for (const d of all) {
      let db; try { db = await req(indexedDB.open(d.name)); } catch (e) { await skip(d.name, e); continue; }
      try {
        count.databases++; await line({ k: 'db', n: db.name, ver: db.version });
        const names = Array.from(db.objectStoreNames).sort();
        for (const s of names) {
          const os = db.transaction(s).objectStore(s);
          await line({ k: 'st', n: s, p: os.keyPath, a: os.autoIncrement, x: Array.from(os.indexNames).sort().map(i => { const x = os.index(i); return [x.name, x.keyPath, x.unique, x.multiEntry]; }) });
        }
        await line({ k: 'go' });
        for (const s of names) { await line({ k: 'in', n: s }); await readStore(db, s); }
      } finally { db.close(); }
    }
  }

  const rootDir = async () => navigator.storage && navigator.storage.getDirectory ? navigator.storage.getDirectory() : null;
  async function entries(dir) { const l = []; for await (const e of dir.values()) l.push(e); return l.sort((a, b) => a.name < b.name ? -1 : 1); }
  async function readFiles(dir, path) {
    for (const e of await entries(dir)) {
      const p = path.concat(e.name);
      if (e.kind === 'directory') { await line({ k: 'od', p }); await readFiles(e, p); }
      else try { const f = await e.getFile(); await line({ k: 'of', p, b: await bytes(f) }); count.files++; } catch (x) { if (x && x.message === 'sem_espaco') throw x; await skip('arquivo ' + p.join('/'), x); }
    }
  }

  // endereços do próprio app viram caminhos: no outro aparelho a origem dele é outra
  const short = u => u.startsWith(location.origin + '/') ? u.slice(location.origin.length) : u;
  async function readCaches() {
    if (!self.caches) return;
    for (const name of (await caches.keys()).sort()) {
      count.caches++; await line({ k: 'ca', n: name });
      const c = await caches.open(name);
      for (const r of await c.keys()) {
        const a = await c.match(r, { ignoreVary: true });
        if (!a || a.type === 'opaque' || a.type === 'error') { await skip('cache ' + name + ' › ' + short(r.url).slice(0, 80), 'resposta de outro site (o navegador não deixa ler)'); continue; }
        await line({ k: 'ce', u: short(r.url), q: Array.from(r.headers), s: a.status, t: a.statusText, h: Array.from(a.headers), b: await bytes(await a.arrayBuffer()) });
      }
    }
  }

  async function readCookies() {
    const l = self.cookieStore ? (await cookieStore.getAll()).map(c => [c.name, c.value, c.expires || null, c.sameSite || 'lax'])
      : document.cookie.split('; ').filter(Boolean).map(s => { const i = s.indexOf('='); return [s.slice(0, i), s.slice(i + 1), null, 'lax']; });
    for (const c of l) { count.cookies++; await line({ k: 'ck', c }); }
  }

  async function read() { await readLocal(); await readDatabases();
    const root = await rootDir().catch(() => null); if (root) await readFiles(root, []); await readCaches(); await readCookies(); await flush();
  }

  // ---------------------------------------------------------------- devolver
  const file = n => fetch('/_quil/porta/d/' + n, { cache: 'no-store' }).then(r => { if (!r.ok) throw new Error('falta um arquivo da cópia'); return r; });
  async function unbytes(x, asBlob) {
    if (typeof x === 'string') { const u = unb64(x); return asBlob ? new Blob([u]) : u.buffer; }
    const r = await file('b/' + x[0]), o = asBlob ? await r.blob() : await r.arrayBuffer();
    if ((asBlob ? o.size : o.byteLength) !== x[1]) throw new Error('arquivo da cópia cortado');
    return o;
  }

  async function decode(e) {
    const made = [];
    async function dec(e) {
      if (!Array.isArray(e)) return e;
      const at = made.length;
      switch (e[0]) {
        case 'u': return undefined;
        case 'n': return Number(e[1]);
        case 'i': return BigInt(e[1]);
        case 'R': return made[e[1]];
      }
      made.push(null);
      const keep = v => made[at] = v;
      switch (e[0]) {
        case 'A': { const a = keep(new Array(e[1].length)); for (let i = 0; i < a.length; i++) { const x = e[1][i]; if (!(Array.isArray(x) && x[0] === 'h')) a[i] = await dec(x); } return a; }
        case 'O': { const o = keep({}); for (const [k, x] of e[1]) { const v = await dec(x); if (k === '__proto__') Object.defineProperty(o, k, { value: v, enumerable: true, configurable: true, writable: true }); else o[k] = v; } return o; }
        case 'M': { const m = keep(new Map()); for (const [a, b] of e[1]) m.set(await dec(a), await dec(b)); return m; }
        case 'S': { const s = keep(new Set()); for (const a of e[1]) s.add(await dec(a)); return s; }
        case 'd': return keep(new Date(e[1] === null ? NaN : e[1]));
        case 'r': return keep(new RegExp(e[1], e[2]));
        case 'b': return keep(await unbytes(e[1]));
        case 't': { if (!/^((Big)?(Int|Uint)(8|16|32|64)|Uint8Clamped|Float(16|32|64))Array$|^DataView$/.test(e[1])) throw new Error('tipo desconhecido na cópia'); return keep(new self[e[1]](await unbytes(e[2]))); }
        case 'B': return keep(new Blob([await unbytes(e[1], true)], { type: e[2] }));
        case 'F': return keep(new File([await unbytes(e[1], true)], e[3], { type: e[2], lastModified: e[4] }));
        case 'P': return keep(Object(await dec(e[1])));
        case 'E': { const C = { EvalError, RangeError, ReferenceError, SyntaxError, TypeError, URIError }[e[1]] || Error; return keep(new C(e[2])); }
        case 'I': return keep(new ImageData(new Uint8ClampedArray(await unbytes(e[3])), e[1], e[2]));
      }
      throw new Error('item desconhecido na cópia: ' + e[0]);
    }
    return dec(e);
  }

  async function wipe() {
    localStorage.clear();
    if (indexedDB.databases) for (const d of await indexedDB.databases()) await new Promise((ok, no) => { const r = indexedDB.deleteDatabase(d.name); r.onsuccess = () => ok(); r.onerror = () => no(r.error); r.onblocked = () => no(new Error('um banco do app ainda está aberto')); });
    const root = await rootDir().catch(() => null); if (root) for (const e of await entries(root)) await root.removeEntry(e.name, { recursive: true });
    if (self.caches) for (const n of await caches.keys()) await caches.delete(n);
    if (self.cookieStore) for (const c of await cookieStore.getAll()) await cookieStore.delete(c.name);
  }

  async function* saved() {
    const r = (await file('dados.ndjson')).body.getReader(), text = new TextDecoder(); let rest = '';
    for (;;) {
      const { done, value } = await r.read(); rest += done ? text.decode() : text.decode(value, { stream: true });
      const parts = rest.split('\n'); rest = parts.pop();
      for (const p of parts) if (p) yield JSON.parse(p);
      if (done) { if (rest) throw new Error('cópia cortada'); return; }
    }
  }

  async function write() {
    if (!cfg.merge) await wipe();
    let db = null, plan = null, store = null, batch = [], heavy = 0, cache = null; const root = await rootDir().catch(() => null);
    const pour = async () => {
      if (!batch.length) return;
      const t = db.transaction(store, 'readwrite'), os = t.objectStore(store), end = ended(t);
      for (const [k, v] of batch) os.keyPath === null ? os.put(v, k) : os.put(v);
      batch = []; heavy = 0; await end;
    };
    const close = async () => { await pour(); if (db) db.close(); db = null; store = null; };
    const folder = async path => { let d = root; for (const p of path) d = await d.getDirectoryHandle(p, { create: true }); return d; };
    let n = 0;
    for await (const o of saved()) {
      if (++n % 500 === 0) await ask({ op: 'alive' });
      switch (o.k) {
        case 'ls': localStorage.setItem(o.n, o.v); break;
        case 'db': await close(); plan = { n: o.n, ver: o.ver, st: [] }; break;
        case 'st': plan.st.push(o); break;
        case 'go': {
          const r = indexedDB.open(plan.n, plan.ver), p = plan;
          r.onupgradeneeded = () => { for (const s of p.st) { const os = r.result.createObjectStore(s.n, { keyPath: s.p, autoIncrement: s.a }); for (const [i, k, u, m] of s.x) os.createIndex(i, k, { unique: u, multiEntry: m }); } };
          db = await req(r); break;
        }
        case 'in': await pour(); store = o.n; break;
        case 'r': batch.push([await decode(o.i), await decode(o.v)]); heavy += JSON.stringify(o).length; if (batch.length >= 200 || heavy > 4e6) await pour(); break;
        case 'od': await close(); if (root) await folder(o.p); break;
        case 'of': {
          await close(); if (!root) throw new Error('este WebView não tem o armazenamento de arquivos usado pelo app: atualize o Android System WebView');
          const h = await (await folder(o.p.slice(0, -1))).getFileHandle(o.p[o.p.length - 1], { create: true });
          if (!h.createWritable) throw new Error('este WebView não grava os arquivos usados pelo app: atualize o Android System WebView');
          const w = await h.createWritable(); await w.write(await unbytes(o.b, true)); await w.close(); await ask({ op: 'alive' }); break;
        }
        case 'ca': await close(); cache = await caches.open(o.n); break;
        case 'ce': await cache.put(new Request(o.u, { headers: o.q }), new Response([101, 204, 205, 304].includes(o.s) ? null : await unbytes(o.b), { status: o.s, statusText: o.t, headers: o.h })); break;
        case 'ck': {
          const [name, value, expires, sameSite] = o.c;
          if (self.cookieStore) await cookieStore.set({ name, value, expires, sameSite }).catch(() => {});
          else document.cookie = name + '=' + value + '; path=/; max-age=31536000';
        }
      }
    }
    await close();
    localStorage.setItem(MARK, cfg.key); // por último: se ela estiver no disco, tudo o que veio antes também está
  }

  try {
    let r = {};
    if (cfg.op === 'read') await read();
    else if (cfg.op === 'write') await write();
    else if (cfg.op === 'marked') r.marked = localStorage.getItem(MARK) === cfg.key;
    else if (cfg.op === 'unmark') { if (localStorage.getItem(MARK) === cfg.key) localStorage.removeItem(MARK); }
    else if (cfg.op === 'wipe') await wipe();
    await ask({ op: 'end', count, r });
  } catch (e) { ask({ op: 'fail', message: String(e && e.message || e), name: e && e.name || '' }); }
})();
