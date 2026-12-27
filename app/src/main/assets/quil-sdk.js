/*
 * Quil SDK — window.Quil  (a versão vem de VERSION, abaixo, e de Quil.version: não a repita em comentários)
 * Injetado pelo Quil antes de qualquer script da página (addDocumentStartJavaScript).
 * Cada chamada vai ao Kotlin, que confere a permissão do app (permitida, negada ou "perguntar ao usuário");
 * este arquivo NÃO decide nada. Use Quil.app.info().methods para listar tudo o que existe.
 *
 *  app / permissões   Quil.app.info()   Quil.permissions.list() / has(n) / request(n)
 *  arquivos (usuário) Quil.files.pick / read / readText / save                      (storage.files)
 *  arquivos (app)     Quil.fs.list/stat/mkdir/remove/rename/readText/readBytes/readJSON/writeFile/usage/url
 *                     scope "private" (padrão, sem permissão) | "all" (storage.all)
 *  banco SQLite       Quil.sql.open(nome) -> db.exec/query/batch/close ; Quil.sql.list/delete
 *  rede               Quil.http.fetch (sem CORS)          Quil.ws.connect   Quil.tcp.connect/listen   Quil.udp.open
 *                     Quil.net.info()                     internet: network.internet · aparelhos locais: network.local
 *  servidor           Quil.server.start({port,root,spa,token,cors,onrequest,ws})            (network.server)
 *  sensores           Quil.sensors.list() / watch(tipo, {hz}, fn)                (sensors, sensors.body, sensors.activity)
 *  aparelho           Quil.device.info/vibrate · Quil.screen.keepOn/orientation/immersive · Quil.clipboard.read/write
 *                     Quil.share.text · Quil.system.openUrl · Quil.tts.speak · Quil.camera.takePhoto
 *  segundo plano      Quil.background.keepAlive(bool, {afterClose})                      (background)
 *  notificações       Quil.notifications.show/cancel/cancelAll                           (notifications)
 */
(function () {
  'use strict';
  if (window.Quil) return;

  var VERSION = '4.13.0';
  var READ_CHUNK = 768 * 1024;
  var WRITE_CHUNK = 512 * 1024;
  var pending = new Map();
  var streams = new Map(); // sid -> function(ev, d)
  var early = new Map();   // sid -> eventos que chegaram antes de alguém escutar
  var seq = 0;
  // o número desta página: diz ao Quil o que é dela e o que era da página anterior (não identifica o app nem a pessoa)
  var PAGE = Math.random().toString(36).slice(2) + Date.now().toString(36);
  var wired = false;

  function QuilError(code, message, permission) {
    var e = new Error(message || code);
    e.name = 'QuilError';
    e.code = code;
    if (permission) e.permission = permission;
    return e;
  }

  // ------------------------------------------------------------------ ponte

  function dispatchEvent(m) {
    var h = streams.get(m.sid);
    if (h) {
      try { h(m.ev, m.d || {}); } catch (e) { console.error('Quil: erro no tratador de evento', e); }
      return;
    }
    // O evento pode chegar ANTES da resposta que revela o sid: guarda e entrega quando alguém escutar.
    var q = early.get(m.sid);
    if (!q) {
      q = [];
      early.set(m.sid, q);
      setTimeout(function () { early.delete(m.sid); }, 10000);
    }
    if (q.length < 1000) q.push(m);
  }

  function listen(sid, handler) {
    streams.set(sid, handler);
    var q = early.get(sid);
    if (q) { early.delete(sid); q.forEach(dispatchEvent); }
  }

  function unlisten(sid) { streams.delete(sid); }

  function native() {
    var n = window.__quilNative;
    if (n && !wired) {
      wired = true;
      n.onmessage = function (ev) {
        var msg;
        if (ev.data instanceof ArrayBuffer) { msg = unframe(ev.data); if (!msg) return; }
        else try { msg = JSON.parse(ev.data); } catch (_) { return; }
        if (msg.ev) { dispatchEvent(msg); return; }
        var p = pending.get(msg.id);
        if (!p) return;
        pending.delete(msg.id);
        if (msg.ok) p.resolve(msg.result);
        else p.reject(QuilError(msg.error && msg.error.code || 'error', msg.error && msg.error.message, msg.error && msg.error.permission));
      };
    }
    return n;
  }

  // V5: quadro binário (ArrayBuffer) — "QB" 1 0 | u32 tamanho do cabeçalho | cabeçalho JSON | blocos. Bytes nos
  // parâmetros (Uint8Array/ArrayBuffer/TypedArray) viram {"$bin": i}; sem suporte no WebView, viram base64.
  var BINARY = !!window.__quilBin && typeof TextEncoder !== 'undefined';

  function isBytes(v) { return v instanceof ArrayBuffer || ArrayBuffer.isView(v); }
  function rawBytes(v) { return v instanceof ArrayBuffer ? new Uint8Array(v) : new Uint8Array(v.buffer, v.byteOffset, v.byteLength); }

  /** Copia params trocando bytes por {"$bin": i} (blocos em out) ou por base64 (out == null). */
  function packBytes(v, out) {
    if (v === null || typeof v !== 'object') return v;
    if (isBytes(v)) {
      var u = rawBytes(v);
      if (!out) return bytesToB64(u);
      out.push(u);
      return { $bin: out.length - 1 };
    }
    if (Array.isArray(v)) return v.map(function (x) { return packBytes(x, out); });
    if (Object.getPrototypeOf(v) !== Object.prototype) return v;
    var r = {};
    for (var k in v) if (Object.prototype.hasOwnProperty.call(v, k)) r[k] = packBytes(v[k], out);
    return r;
  }

  function hasBytes(v, depth) {
    if (v === null || typeof v !== 'object' || depth > 6) return false;
    if (isBytes(v)) return true;
    for (var k in v) if (Object.prototype.hasOwnProperty.call(v, k) && hasBytes(v[k], depth + 1)) return true;
    return false;
  }

  function frame(header, blocks) {
    var h = new TextEncoder().encode(JSON.stringify(Object.assign({}, header, { bin: blocks.map(function (b) { return b.byteLength; }) })));
    var total = 8 + h.length;
    blocks.forEach(function (b) { total += b.byteLength; });
    var out = new Uint8Array(total), dv = new DataView(out.buffer);
    out.set([0x51, 0x42, 0x01, 0x00], 0);
    dv.setUint32(4, h.length, true);
    out.set(h, 8);
    var off = 8 + h.length;
    blocks.forEach(function (b) { out.set(b, off); off += b.byteLength; });
    return out.buffer;
  }

  function unframe(buf) {
    try {
      var u = new Uint8Array(buf), dv = new DataView(buf);
      if (u.length < 8 || u[0] !== 0x51 || u[1] !== 0x42 || u[2] !== 0x01) return null;
      var hl = dv.getUint32(4, true);
      var msg = JSON.parse(new TextDecoder().decode(u.subarray(8, 8 + hl)));
      var blocks = [], off = 8 + hl;
      // num evento, cada bloco é uma cópia própria: o app recebe um array cujo .buffer é só dele
      (msg.bin || []).forEach(function (n) { blocks.push(msg.ev ? u.slice(off, off + n) : u.subarray(off, off + n)); off += n; });
      delete msg.bin;
      (function fill(o) {
        if (!o || typeof o !== 'object') return;
        for (var k in o) {
          var v = o[k];
          if (v && typeof v === 'object') {
            if (typeof v.$bin === 'number' && Object.keys(v).length === 1) o[k] = blocks[v.$bin];
            else fill(v);
          }
        }
      })(msg);
      return msg;
    } catch (_) { return null; }
  }

  function call(method, params) {
    return new Promise(function (resolve, reject) {
      var n = native();
      if (!n) { reject(QuilError('bridge_unavailable', 'A ponte do Quil não está disponível nesta página')); return; }
      var id = ++seq;
      pending.set(id, { resolve: resolve, reject: reject });
      var p = params || {};
      if (hasBytes(p, 0)) {
        if (BINARY) {
          var blocks = [];
          var packed = packBytes(p, blocks);
          n.postMessage(frame({ id: id, m: String(method), p: packed, rb: true, g: PAGE }, blocks));
          return;
        }
        p = packBytes(p, null);
      }
      // rb: a resposta pode vir em quadro binário (ex.: saídas da GPU) mesmo quando a ida foi texto
      n.postMessage(JSON.stringify({ id: id, m: String(method), p: p, rb: BINARY, g: PAGE }));
    });
  }

  // ------------------------------------------------------------------ bytes

  var enc = new TextEncoder();
  var dec = new TextDecoder();

  /** De base64; o que veio num quadro binário já são bytes. */
  function b64ToBytes(s) {
    if (typeof s !== 'string') return s;
    var bin = atob(s), n = bin.length, out = new Uint8Array(n);
    for (var i = 0; i < n; i++) out[i] = bin.charCodeAt(i);
    return out;
  }

  function bytesToB64(u8) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < u8.length; i += CH) s += String.fromCharCode.apply(null, u8.subarray(i, i + CH));
    return btoa(s);
  }

  function blobToB64(blob) {
    return new Promise(function (resolve, reject) {
      var fr = new FileReader();
      fr.onload = function () { var s = fr.result; resolve(s.slice(s.indexOf(',') + 1)); };
      fr.onerror = function () { reject(fr.error); };
      fr.readAsDataURL(blob);
    });
  }

  /** string | ArrayBuffer | TypedArray | Blob -> Promise<Uint8Array> */
  function toBytes(data) {
    if (typeof data === 'string') return Promise.resolve(enc.encode(data));
    if (data instanceof Uint8Array) return Promise.resolve(data);
    if (data instanceof ArrayBuffer) return Promise.resolve(new Uint8Array(data));
    if (ArrayBuffer.isView(data)) return Promise.resolve(new Uint8Array(data.buffer, data.byteOffset, data.byteLength));
    if (typeof Blob !== 'undefined' && data instanceof Blob) return data.arrayBuffer().then(function (b) { return new Uint8Array(b); });
    return Promise.reject(QuilError('bad_data', 'Use string, ArrayBuffer, TypedArray ou Blob'));
  }

  function toBlob(data, mime) {
    if (data instanceof Blob) return data;
    if (typeof data === 'string') return new Blob([data], { type: mime || 'text/plain' });
    return new Blob([data], { type: mime || 'application/octet-stream' });
  }

  function payload(data) {
    // texto vai como texto; o resto como base64
    if (typeof data === 'string') return Promise.resolve({ text: data });
    return toBytes(data).then(function (u8) { return { b64: bytesToB64(u8) }; });
  }

  function eventData(d) {
    if (d.b64 !== undefined) return b64ToBytes(d.b64);
    return d.text;
  }

  // ------------------------------------------------------------------ canais (ws, tcp, udp, servidor, sensores, voz)

  /** Objeto simples com on/off/emit; é a base de todos os canais. */
  function Emitter() {
    var map = {};
    this.on = function (name, fn) { (map[name] = map[name] || []).push(fn); return this; };
    this.off = function (name, fn) { map[name] = (map[name] || []).filter(function (f) { return f !== fn; }); return this; };
    this.once = function (name, fn) {
      var self = this;
      function w(a, b) { self.off(name, w); fn(a, b); }
      return this.on(name, w);
    };
    this.emit = function (name, a, b) {
      var self = this;
      var h = self['on' + name];
      if (typeof h === 'function') { try { h.call(self, a, b); } catch (e) { console.error('Quil:', e); } }
      (map[name] || []).slice().forEach(function (f) { try { f.call(self, a, b); } catch (e) { console.error('Quil:', e); } });
    };
  }

  function closeStream(sid) {
    unlisten(sid);
    return call('stream.close', { sid: sid }).then(function (r) { return r.closed; });
  }

  // ------------------------------------------------------------------ arquivos escolhidos pelo usuário

  var files = {
    pick: function (opts) {
      opts = opts || {};
      return call('files.pick', { accept: opts.accept, multiple: !!opts.multiple }).then(function (r) { return r.files; });
    },

    /** Lê o arquivo (em pedaços) e devolve um File. Fecha o handle ao terminar. */
    read: function (info, opts) {
      opts = opts || {};
      var parts = [];
      var offset = 0;
      function next() {
        return call('files.read', { handle: info.handle, offset: offset, length: READ_CHUNK }).then(function (r) {
          var bytes = b64ToBytes(r.data);
          if (bytes.length) { parts.push(bytes); offset += bytes.length; }
          if (opts.onProgress) opts.onProgress(offset, info.size);
          if (r.eof || bytes.length === 0) return;
          return next();
        });
      }
      return next().then(function () {
        return call('files.close', { handle: info.handle }).catch(function () {});
      }, function (e) {
        return call('files.close', { handle: info.handle }).catch(function () {}).then(function () { throw e; });
      }).then(function () {
        return new File(parts, info.name, { type: info.mime || 'application/octet-stream' });
      });
    },

    readText: function (info) { return files.read(info).then(function (f) { return f.text(); }); },
    close: function (info) { return call('files.close', { handle: info.handle }); },

    /** Salva dados. Por padrão em Download/<app>/; com {dialog:true} abre o "Salvar como" do Android. */
    save: function (data, opts) {
      opts = opts || {};
      var blob = toBlob(data, opts.mime);
      var name = opts.name || 'arquivo';
      var method = opts.dialog ? 'files.saveDialog' : 'files.saveDownload';
      return call(method, { name: name, mime: opts.mime || blob.type || 'application/octet-stream' }).then(function (h) {
        return writeBlobToHandle(h.handle, blob);
      });
    }
  };

  /** Escreve [blob] em pedaços num handle de escrita e termina. Aborta se algo falhar. */
  function writeBlobToHandle(handle, blob) {
    var off = 0;
    function next() {
      if (off >= blob.size) return call('files.finish', { handle: handle });
      return blobToB64(blob.slice(off, off + WRITE_CHUNK)).then(function (b64) {
        off += WRITE_CHUNK;
        return call('files.write', { handle: handle, data: b64 });
      }).then(next);
    }
    return next().catch(function (e) {
      return call('files.finish', { handle: handle, abort: true }).catch(function () {}).then(function () { throw e; });
    });
  }

  // ------------------------------------------------------------------ arquivos do próprio app (fs)

  function fsp(path, o) { return { path: String(path), scope: (o && o.scope) || 'private' }; }

  var fs = {
    list: function (path, o) { return call('fs.list', fsp(path || '', o)); },
    stat: function (path, o) { return call('fs.stat', fsp(path || '', o)); },
    exists: function (path, o) { return call('fs.stat', fsp(path || '', o)).then(function (r) { return !!r.exists; }); },
    mkdir: function (path, o) { return call('fs.mkdir', fsp(path, o)); },
    remove: function (path, o) { var p = fsp(path, o); p.recursive = !!(o && o.recursive); return call('fs.remove', p); },
    rename: function (from, to, o) { return call('fs.rename', { from: String(from), to: String(to), scope: (o && o.scope) || 'private' }); },
    usage: function () { return call('fs.usage'); },

    /** URL para usar em <img>, <video>, fetch, import(), WASM... (só para o escopo private). Suporta Range. */
    url: function (path) {
      return '/_quil/data/' + String(path).split('/').filter(Boolean).map(encodeURIComponent).join('/');
    },

    readBlob: function (path, o) {
      return call('fs.openRead', fsp(path, o)).then(function (info) { return files.read(info, o); });
    },
    readBytes: function (path, o) { return fs.readBlob(path, o).then(function (f) { return f.arrayBuffer(); }).then(function (b) { return new Uint8Array(b); }); },
    readText: function (path, o) { return fs.readBlob(path, o).then(function (f) { return f.text(); }); },
    readJSON: function (path, o) { return fs.readText(path, o).then(JSON.parse); },

    /** Grava (cria ou substitui; {append:true} acrescenta). data: string, ArrayBuffer, TypedArray ou Blob. */
    writeFile: function (path, data, o) {
      var p = fsp(path, o);
      p.append = !!(o && o.append);
      var blob = toBlob(data);
      return call('fs.openWrite', p).then(function (h) { return writeBlobToHandle(h.handle, blob); }).then(function () { return {}; });
    },
    writeText: function (path, text, o) { return fs.writeFile(path, String(text), o); },
    writeJSON: function (path, value, o) { return fs.writeFile(path, JSON.stringify(value), o); }
  };

  // ------------------------------------------------------------------ SQLite

  function sqlParam(v) {
    if (v === undefined || v === null) return null;
    if (typeof v === 'bigint') return (v > 9007199254740991n || v < -9007199254740991n) ? v.toString() : Number(v);
    if (v instanceof Date) return v.toISOString();
    if (v instanceof Uint8Array) return { $b64: bytesToB64(v) };
    if (v instanceof ArrayBuffer) return { $b64: bytesToB64(new Uint8Array(v)) };
    return v;
  }
  function sqlParams(a) { return (a || []).map(sqlParam); }
  function sqlValue(v) { return (v && typeof v === 'object' && v.$b64 !== undefined) ? b64ToBytes(v.$b64) : v; }
  function sqlRows(r) {
    return r.rows.map(function (row) {
      var o = {};
      for (var i = 0; i < r.columns.length; i++) o[r.columns[i]] = sqlValue(row[i]);
      return o;
    });
  }

  function Database(id, name) {
    this.id = id;
    this.name = name;
  }
  Database.prototype.exec = function (sql, params) { return call('sql.exec', { db: this.id, sql: sql, params: sqlParams(params) }); };
  /** Linhas como objetos. */
  Database.prototype.query = function (sql, params, o) {
    return call('sql.query', { db: this.id, sql: sql, params: sqlParams(params), maxRows: o && o.maxRows }).then(sqlRows);
  };
  /** {columns, rows (arrays), truncated} */
  Database.prototype.queryRaw = function (sql, params, o) {
    return call('sql.query', { db: this.id, sql: sql, params: sqlParams(params), maxRows: o && o.maxRows }).then(function (r) {
      r.rows = r.rows.map(function (row) { return row.map(sqlValue); });
      return r;
    });
  };
  Database.prototype.get = function (sql, params) { return this.query(sql, params, { maxRows: 1 }).then(function (r) { return r[0] || null; }); };
  /** statements: [{sql, params, query?:true}] ; tudo numa transação (padrão). */
  Database.prototype.batch = function (statements, o) {
    var st = statements.map(function (s) {
      return typeof s === 'string' ? { sql: s } : { sql: s.sql, params: sqlParams(s.params), query: !!s.query, maxRows: s.maxRows };
    });
    return call('sql.batch', { db: this.id, statements: st, transaction: !(o && o.transaction === false) }).then(function (r) {
      return r.results.map(function (x) { return x.rows ? sqlRows(x) : x; });
    });
  };
  /** Tudo ou nada, com decisões no meio: await db.transaction(async tx => { const r = await tx.get(...); await tx.exec(...); }). Um erro desfaz. */
  Database.prototype.transaction = function (fn) {
    var db = this;
    var run = function () {
      return db.begin().then(function () {
        return Promise.resolve().then(function () { return fn(db); }).then(function (v) { return db.commit().then(function () { return v; }); },
          function (e) { return db.rollback().then(function () { throw e; }, function () { throw e; }); });
      });
    };
    // uma de cada vez neste banco: a segunda espera a primeira
    var next = (this._tx || Promise.resolve()).then(run, run);
    this._tx = next.catch(function () {});
    return next;
  };
  Database.prototype.begin = function () { return call('sql.begin', { db: this.id }); };
  Database.prototype.commit = function () { return call('sql.commit', { db: this.id }); };
  Database.prototype.rollback = function () { return call('sql.rollback', { db: this.id }); };
  Database.prototype.close = function () { return call('sql.close', { db: this.id }); };

  var sql = {
    open: function (name, o) {
      var p = { name: String(name), readOnly: !!(o && o.readOnly), encrypted: !!(o && o.encrypted) };
      if (o && o.password !== undefined) p.password = String(o.password);
      return call('sql.open', p).then(function (r) { var db = new Database(r.db, r.name); db.encrypted = !!r.encrypted; return db; });
    },
    list: function () { return call('sql.list').then(function (r) { return r.databases; }); },
    delete: function (name) { return call('sql.delete', { name: String(name) }); }
  };

  // ------------------------------------------------------------------ HTTP nativo

  function fallbackResponse(r, bytes) {
    var headers = r.headers || {};
    return {
      ok: r.status >= 200 && r.status < 300, status: r.status, statusText: r.statusText, url: r.url, redirected: r.redirected,
      headers: { get: function (k) { var v = headers[String(k).toLowerCase()]; return v === undefined ? null : v; } },
      arrayBuffer: function () { return Promise.resolve(bytes.buffer); },
      blob: function () { return Promise.resolve(new Blob([bytes])); },
      text: function () { return Promise.resolve(dec.decode(bytes)); },
      json: function () { return Promise.resolve(JSON.parse(dec.decode(bytes))); }
    };
  }

  function nativeFetch(input, init) {
    init = init || {};
    var url = typeof input === 'string' ? input : (input && input.url) || String(input);
    var headers = {};
    if (init.headers) { try { new Headers(init.headers).forEach(function (v, k) { headers[k] = v; }); } catch (_) {} }

    var bodyPromise;
    if (init.body === undefined || init.body === null) {
      bodyPromise = Promise.resolve(null);
    } else if (typeof init.body === 'string') {
      bodyPromise = Promise.resolve({ body: init.body, encoding: 'utf8' });
    } else {
      var carrier = new Response(init.body); // entende Blob, ArrayBuffer, TypedArray, FormData, URLSearchParams
      var ct = carrier.headers.get('content-type');
      if (ct && !headers['content-type']) headers['content-type'] = ct;
      bodyPromise = carrier.blob().then(blobToB64).then(function (b64) { return { body: b64, encoding: 'base64' }; });
    }

    return bodyPromise.then(function (b) {
      var params = { url: url, method: init.method || 'GET', headers: headers, timeout: init.timeout, redirect: init.redirect };
      if (b) { params.body = b.body; params.bodyEncoding = b.encoding; }
      return call('http.fetch', params);
    }).then(function (r) {
      var bytes = b64ToBytes(r.body);
      var nullBody = r.status === 101 || r.status === 204 || r.status === 205 || r.status === 304;
      try {
        var resp = new Response(nullBody ? null : bytes, { status: r.status, statusText: r.statusText === '-' ? '' : r.statusText, headers: r.headers });
        Object.defineProperty(resp, 'url', { value: r.url });
        Object.defineProperty(resp, 'redirected', { value: r.redirected });
        return resp;
      } catch (_) {
        return fallbackResponse(r, bytes);
      }
    });
  }

  // ------------------------------------------------------------------ WebSocket cliente

  /** Quil.ws.connect(url, {headers}) -> Promise<socket> (resolve ao abrir). socket.on('message'|'close'|'error'). */
  function wsConnect(url, o) {
    o = o || {};
    return call('ws.connect', { url: String(url), headers: o.headers }).then(function (r) {
      var sid = r.sid;
      var s = new Emitter();
      s.sid = sid;
      s.url = String(url);
      s.readyState = 0; // 0 conectando, 1 aberto, 3 fechado
      s.send = function (data) { return payload(data).then(function (p) { p.sid = sid; return call('ws.send', p); }); };
      s.close = function () { s.readyState = 3; return closeStream(sid); };
      return new Promise(function (resolve, reject) {
        var opened = false;
        listen(sid, function (ev, d) {
          if (ev === 'ws.open') { opened = true; s.readyState = 1; s.protocol = d.protocol; resolve(s); s.emit('open', {}); }
          else if (ev === 'ws.message') s.emit('message', { data: eventData(d) });
          else if (ev === 'ws.error') {
            s.emit('error', { message: d.message });
            if (!opened) { unlisten(sid); reject(QuilError('ws_failed', d.message)); }
          } else if (ev === 'ws.close') { s.readyState = 3; unlisten(sid); s.emit('close', { code: d.code, reason: d.reason }); }
        });
      });
    });
  }

  // ------------------------------------------------------------------ TCP

  function makeConn(sid) {
    var c = new Emitter();
    c.sid = sid;
    c.send = function (data) { return toBytes(data).then(function (u8) { return call('tcp.send', { sid: sid, b64: bytesToB64(u8) }); }); };
    c.close = function () { return closeStream(sid); };
    c._handler = function (ev, d) {
      if (ev === 'tcp.data') c.emit('data', b64ToBytes(d.b64));
      else if (ev === 'tcp.close') { unlisten(sid); c.emit('close'); }
    };
    return c;
  }

  var tcp = {
    /** o: {timeout, tls, serverName, pinnedSha256}. Com TLS, conn.tls = {protocol, cipher, peerSha256}. */
    connect: function (host, port, o) {
      o = o || {};
      return call('tcp.connect', { host: String(host), port: port, timeout: o.timeout, tls: !!o.tls, serverName: o.serverName, pinnedSha256: o.pinnedSha256 }).then(function (r) {
        var c = makeConn(r.sid);
        if (r.tls) c.tls = r.tls;
        listen(r.sid, c._handler);
        return c;
      });
    },
    /** Abre uma porta (network.server). server.on('connection', function (conn) { conn.on('data', ...) }) */
    listen: function (port, o) {
      o = o || {};
      return call('tcp.listen', { port: port || 0, lanOnly: o.lanOnly !== false }).then(function (r) {
        var s = new Emitter();
        s.sid = r.sid; s.port = r.port; s.urls = r.urls;
        s.close = function () { return closeStream(r.sid); };
        listen(r.sid, function (ev, d) {
          if (ev === 'tcp.accept') {
            var c = makeConn(d.cid);
            c.remote = d.remote; c.remotePort = d.remotePort;
            s.emit('connection', c);   // o app liga os tratadores aqui (de forma síncrona)...
            listen(d.cid, c._handler); // ...e só então recebe o que já tivesse chegado
          }
        });
        return s;
      });
    }
  };

  // ------------------------------------------------------------------ UDP

  var udp = {
    open: function (o) {
      o = o || {};
      return call('udp.open', { port: o.port || 0, broadcast: !!o.broadcast, group: o.group }).then(function (r) {
        var s = new Emitter();
        s.sid = r.sid; s.port = r.port;
        s.send = function (host, port, data) {
          return toBytes(data).then(function (u8) { return call('udp.send', { sid: r.sid, host: String(host), port: port, b64: bytesToB64(u8) }); });
        };
        /** Envia para todos da rede local (descoberta de aparelhos). */
        s.broadcast = function (port, data) {
          return toBytes(data).then(function (u8) { return call('udp.broadcast', { sid: r.sid, port: port, b64: bytesToB64(u8) }); });
        };
        s.close = function () { return closeStream(r.sid); };
        listen(r.sid, function (ev, d) { if (ev === 'udp.message') s.emit('message', { host: d.host, port: d.port, data: b64ToBytes(d.b64) }); });
        return s;
      });
    }
  };

  var net = {
    info: function () { return call('net.info'); },
    /** DNS: endereços de um nome. network.internet (ou network.local para .local). */
    resolve: function (host) { return call('net.resolve', { host: String(host) }).then(function (r) { return r.addresses; }); }
  };

  // ------------------------------------------------------------------ servidor HTTP / WebSocket no aparelho

  function makeRequest(sid, d) {
    var body = d.b64 ? b64ToBytes(d.b64) : new Uint8Array(0);
    var req = {
      rid: d.rid, method: d.method, path: d.path, query: d.query, headers: d.headers || {}, remote: d.remote, body: body,
      text: function () { return dec.decode(body); },
      json: function () { return JSON.parse(dec.decode(body)); },
      params: function () { return new URLSearchParams(d.query || ''); }
    };
    var status = 200, headers = {}, done = false;
    function finish(p) {
      if (done) return Promise.resolve();
      done = true;
      p.sid = sid; p.rid = d.rid; p.status = status; p.headers = headers;
      return call('server.respond', p).catch(function (e) { console.warn('Quil.server: resposta não enviada — ' + e.message); });
    }
    var res = {
      status: function (s) { status = s; return res; },
      header: function (k, v) { headers[k] = String(v); return res; },
      send: function (data) { return payload(data).then(finish); },
      json: function (obj) { headers['content-type'] = 'application/json; charset=utf-8'; return finish({ text: JSON.stringify(obj) }); },
      html: function (text) { headers['content-type'] = 'text/html; charset=utf-8'; return finish({ text: String(text) }); },
      /** Serve um arquivo da pasta privada do app (com Range). */
      file: function (path) { return finish({ file: String(path) }); },
      end: function () { return finish({ text: '' }); },
      get finished() { return done; }
    };
    return { req: req, res: res };
  }

  var server = {
    /**
     * Quil.server.start({ port, lanOnly:true, root:'site', spa:false, dynamic, token, cors, maxBody,
     *                     name, hostname, onnetwork(urls), onrequest(req,res), ws:{ onopen(c,req), onmessage(c,data), onclose(c) } })
     * -> { port, urls, hostname, stop(), info(), check(), qr(), ws:{ send(cid,data), broadcast(data,{except}), close(cid) } }
     * Sem port, o Quil repete a porta da última vez (por name). hostname:'loja' = http://loja.local:porta na rede local.
     * Mostre sempre s.urls: 127.0.0.1 é ESTE aparelho; no computador, use os outros endereços.
     */
    start: function (o) {
      o = o || {};
      // Ter um onrequest significa que o app quer tratar pedidos: dynamic liga sozinho (os arquivos de `root` continuam sendo servidos primeiro).
      var dynamic = o.dynamic !== undefined ? !!o.dynamic : (typeof o.onrequest === 'function' || !o.root);
      var params = {
        port: o.port || 0, lanOnly: o.lanOnly !== false, root: o.root, spa: !!o.spa, dynamic: dynamic,
        token: o.token, cors: o.cors, maxBody: o.maxBody, websocket: o.websocket, allowOrigins: o.allowOrigins, tls: !!o.tls,
        name: o.name, hostname: o.hostname
      };
      return call('server.start', params).then(function (r) {
        var sid = r.sid;
        var s = new Emitter();
        s.sid = sid; s.port = r.port; s.urls = r.urls; s.hostname = r.hostname; s.lanOnly = r.lanOnly;
        s.tls = r.tls; s.fingerprint = r.fingerprint;
        s.onrequest = o.onrequest;
        var wsh = o.ws || {};
        var clients = {};
        function client(d) {
          return clients[d.cid] || (clients[d.cid] = {
            id: d.cid, remote: d.remote,
            send: function (data) { return payload(data).then(function (p) { p.sid = sid; p.cid = d.cid; return call('server.ws.send', p); }); },
            close: function (code) { return call('server.ws.close', { sid: sid, cid: d.cid, code: code }); }
          });
        }
        s.ws = {
          send: function (cid, data) { return payload(data).then(function (p) { p.sid = sid; p.cid = cid; return call('server.ws.send', p); }); },
          broadcast: function (data, oo) { return payload(data).then(function (p) { p.sid = sid; p.except = oo && oo.except; return call('server.ws.broadcast', p); }); },
          close: function (cid, code) { return call('server.ws.close', { sid: sid, cid: cid, code: code }); }
        };
        s.stop = function () { return closeStream(sid); };
        /** Endereços de AGORA, porta, conexões e últimos pedidos. */
        s.info = function () { return call('server.info', { sid: sid }).then(function (i) { s.urls = i.urls; return i; }); };
        /** Abre cada endereço de verdade -> [{url, ok, ms, error}] */
        s.check = function () { return call('server.check', { sid: sid }).then(function (r) { return r.results; }); };
        /** QR (SVG) do melhor endereço para outro aparelho; com token, o link já entra autorizado. */
        s.qr = function (qo) {
          var u = s.urls[0] + ((qo && qo.path) || '/');
          if (o.token) u += (u.indexOf('?') < 0 ? '?' : '&') + 'token=' + encodeURIComponent(o.token);
          return Quil.camera.encode(u, qo).then(function (c) { c.url = u; return c; });
        };
        listen(sid, function (ev, d) {
          if (ev === 'server.request') {
            var x = makeRequest(sid, d);
            var h = s.onrequest;
            if (typeof h !== 'function') { x.res.status(404).send('Sem tratador'); return; }
            Promise.resolve().then(function () { return h(x.req, x.res); }).then(function () {
              if (!x.res.finished) x.res.status(204).end();
            }, function (e) {
              console.error('Quil.server: erro no tratador', e);
              if (!x.res.finished) x.res.status(500).send('Erro interno');
            });
          } else if (ev === 'server.network') {
            s.urls = d.urls;
            s.emit('network', d.urls);
            if (typeof o.onnetwork === 'function') try { o.onnetwork(d.urls); } catch (e) { console.error(e); }
          } else if (ev === 'server.ws.open') {
            var c = client(d);
            c.path = d.path; c.query = d.query; c.headers = d.headers;
            s.emit('wsopen', c);
            if (wsh.onopen) try { wsh.onopen(c, d); } catch (e) { console.error(e); }
          } else if (ev === 'server.ws.message') {
            var cl = client(d);
            var data = eventData(d);
            s.emit('wsmessage', cl, data);
            if (wsh.onmessage) try { wsh.onmessage(cl, data); } catch (e) { console.error(e); }
          } else if (ev === 'server.ws.close') {
            var cc = client(d);
            delete clients[d.cid];
            s.emit('wsclose', cc);
            if (wsh.onclose) try { wsh.onclose(cc); } catch (e) { console.error(e); }
          }
        });
        return s;
      });
    }
  };

  // ------------------------------------------------------------------ sensores

  var sensors = {
    list: function () { return call('sensors.list').then(function (r) { return r.sensors; }); },
    /**
     * Quil.sensors.watch('accelerometer', {hz:50}, function (r) { r.x, r.y, r.z, r.values, r.t })
     * tipos: accelerometer gyroscope magnetometer gravity linear_acceleration rotation_vector game_rotation_vector
     *        geomagnetic_rotation_vector light proximity pressure humidity temperature step_counter step_detector heart_rate
     * -> { stop() }
     */
    watch: function (type, o, fn) {
      if (typeof o === 'function') { fn = o; o = {}; }
      o = o || {};
      return call('sensors.start', { type: String(type), hz: o.hz }).then(function (r) {
        var sid = r.sid;
        listen(sid, function (ev, d) {
          if (ev !== 'sensor.data') return;
          for (var i = 0; i < d.a.length; i++) {
            var row = d.a[i], v = row.slice(1);
            fn({ t: row[0], values: v, x: v[0], y: v[1], z: v[2], accuracy: d.accuracy, type: d.type });
          }
        });
        return { sid: sid, hz: r.hz, sensor: r.sensor, stop: function () { return closeStream(sid); } };
      });
    }
  };

  // ------------------------------------------------------------------ aparelho

  var device = {
    info: function () { return call('device.info'); },
    /** vibrate(200) ou vibrate([0, 100, 50, 100]) */
    vibrate: function (v) { return call('device.vibrate', Array.isArray(v) ? { pattern: v } : { ms: v }); },
    cancelVibration: function () { return call('device.cancelVibration'); }
  };
  var screen = {
    keepOn: function (on) { return call('screen.keepOn', { on: on !== false }); },
    /** 'auto' | 'portrait' | 'landscape' | 'portrait-reverse' | 'landscape-reverse' | 'sensor' */
    orientation: function (mode) { return call('screen.orientation', { mode: mode }); },
    immersive: function (on) { return call('screen.immersive', { on: on !== false }); }
  };
  var clipboard = {
    read: function () { return call('clipboard.read').then(function (r) { return r.text; }); },
    write: function (text) { return call('clipboard.write', { text: String(text) }); }
  };
  var tts = {
    /**
     * Quil.tts.speak('Olá', {lang:'pt-BR', voice, rate:1, pitch:1, volume:1, engine:'auto'|'system'|'quil', queue:'now'|'add', onWord})
     *   -> { engine, done: Promise, stop(), pause(), resume(), volume(v) }
     * 'auto' usa a voz do Android e, se ele não tiver voz ou idioma, a voz offline do Quil. queue, pause, resume, variant e volume(v) são da voz do Quil.
     */
    speak: function (text, o) {
      o = o || {};
      return call('tts.speak', { text: String(text), lang: o.lang, voice: o.voice, rate: o.rate, pitch: o.pitch, volume: o.volume, engine: o.engine, queue: o.queue, variant: o.variant, range: o.range, gap: o.gap, ssml: o.ssml }).then(function (r) {
        var sid = r.sid, end = null;
        function control(action, v) { return call('tts.control', { sid: sid, action: action, volume: v }); }
        var done = new Promise(function (resolve, reject) {
          end = resolve;
          listen(sid, function (ev, d) {
            if (ev === 'tts.done') { unlisten(sid); resolve({ stopped: false }); }
            else if (ev === 'tts.stopped') { unlisten(sid); resolve({ stopped: true }); }
            else if (ev === 'tts.start') { if (o.onStart) o.onStart(); }
            else if (ev === 'tts.word') { if (o.onWord) o.onWord({ start: d.start, end: d.end, word: String(text).slice(d.start, d.end) }); }
            else if (ev === 'tts.error') { unlisten(sid); reject(QuilError(d && d.code || 'tts_error', d && d.message || 'Falha ao falar')); }
          });
        });
        return {
          sid: sid, engine: r.engine, voice: r.voice, done: done,
          stop: function () { return closeStream(sid).then(function (x) { unlisten(sid); end({ stopped: true }); return x; }); },
          pause: function () { return control('pause'); }, resume: function () { return control('resume'); }, volume: function (v) { return control('volume', v); }
        };
      });
    }
  };

  var camera = {
    takePhoto: function () { return call('camera.takePhoto').then(function (r) { return files.read(r.file); }); }
  };

  var notifActionHandlers = [];
  function pumpNotifActions() {
    if (!notifActionHandlers.length) return;
    call('notifications.takeActions').then(function (r) {
      (r.actions || []).forEach(function (a) { notifActionHandlers.forEach(function (h) { try { h(a); } catch (e) { setTimeout(function () { throw e; }); } }); });
    }, function () {});
  }
  var notifications = {
    /**
     * (4.12.0) category (geral|mensagem|lembrete|progresso), progress {value, max} ou {indeterminate:true}, actions [{id, title, open}]
     * (até 3), group, visibility (private|public|secret), silent, image (arquivo do app), messages [{from, text, at}], route.
     * Mesma tag = substitui a notificação anterior do app.
     */
    show: function (opts) {
      if (typeof opts === 'string') opts = { title: opts, body: arguments[1] || '' };
      opts = opts || {};
      var p = { title: opts.title || '', body: opts.body || '', tag: opts.tag };
      // repassa o resto como veio (o Quil valida cada opção): uma lista fixa aqui já deixou opções novas para trás
      Object.keys(opts).forEach(function (k) { if (!(k in p) && opts[k] !== undefined) p[k] = opts[k]; });
      return call('notifications.show', p);
    },
    /**
     * (4.12.0) Atualização ao vivo: corrida, entrega, cronômetro. No Android 16+ fica em destaque na barra de status e na tela bloqueada;
     * antes disso é uma notificação fixa. {tag, title, body, short ('12 min', cabe na barra), progress, segments: [{length, color}],
     * points: [{position, color}], tracker (imagem), actions} -> {id, state: {promoted, reason}, update(o), end(o)}
     */
    live: function (o) {
      o = Object.assign({ category: 'progresso' }, o || {});
      var tag = o.tag = String(o.tag || 'ao-vivo');
      function send(d) {
        var p = Object.assign({}, d, { live: { short: d.short || '', segments: d.segments, points: d.points } });
        delete p.short; delete p.segments; delete p.points;
        return notifications.show(p);
      }
      return send(o).then(function (r) {
        return {
          id: r.id, state: r.live,
          update: function (n) { o = Object.assign({}, o, n || {}, { tag: tag }); return send(o).then(function (x) { return x.live; }); },
          /** Sem argumento: some. Com {title, body}: vira uma notificação comum com o resultado. */
          end: function (n) { return notifications.cancel(tag).then(function () { return n ? notifications.show(Object.assign({ tag: tag }, n)) : undefined; }); }
        };
      });
    },
    cancel: function (tag) { return call('notifications.cancel', { tag: String(tag) }); },
    cancelAll: function () { return call('notifications.cancelAll'); },
    /** (4.12.0) Ações tocadas desde a última leitura (ficam guardadas, inclusive com o app fechado ou depois de reiniciar). */
    takeActions: function () { return call('notifications.takeActions').then(function (r) { return r.actions; }); },
    /** (4.12.0) Chama fn({action, tag, id, at}) para cada ação tocada: ao registrar e sempre que o app volta à tela. */
    onAction: function (fn) {
      notifActionHandlers.push(fn);
      if (notifActionHandlers.length === 1) {
        document.addEventListener('visibilitychange', function () { if (!document.hidden) pumpNotifActions(); });
        window.addEventListener('focus', pumpNotifActions);
        // com o app aberto, o Quil avisa na hora (só um aviso: a ação em si vem da fila, sem duplicar)
        call('notifications.listen').then(function (r) {
          listen(r.sid, function (ev) { if (ev === 'notif.action') pumpNotifActions(); });
        }, function () {});
      }
      pumpNotifActions();
      return function () { notifActionHandlers = notifActionHandlers.filter(function (h) { return h !== fn; }); };
    },
    /** (4.12.0) Estado das categorias do app no Android: [{category, label, created, muted}] e se as notificações estão ligadas. */
    channels: function () { return call('notifications.channels'); }
  };

  var background = {
    /**
     * Mantém o app rodando quando você sai dele (notificação fixa com "Parar"). Chame com o app aberto na tela.
     * {afterClose: true}: continua mesmo depois de fechado (o usuário confirma); reabrir volta à mesma página.
     */
    keepAlive: function (enabled, o) {
      var p = { enabled: enabled !== false };
      if (o && o.afterClose !== undefined) p.afterClose = !!o.afterClose;
      return call('background.keepAlive', p).then(function (r) { return r.active; });
    }
  };

  // ------------------------------------------------------------------ módulos (assets/sdk/*.js são inseridos aqui)
  var ext = {};
  /*@modules*/

  var Quil = {
    version: VERSION,
    call: call,
    app: { info: function () { return call('app.info'); } },
    permissions: {
      list: function () { return call('permissions.list'); },
      has: function (name) { return call('permissions.has', { name: String(name) }).then(function (r) { return r.granted; }); },
      /** Pergunta AGORA ao usuário (se ainda não decidiu). Resolve true/false; não lança erro quando negado. */
      request: function (name) { return call('permissions.request', { name: String(name) }).then(function (r) { return r.granted; }); }
    },
    files: files,
    fs: fs,
    sql: sql,
    http: { fetch: nativeFetch },
    ws: { connect: wsConnect },
    tcp: tcp,
    udp: udp,
    net: net,
    server: server,
    sensors: sensors,
    device: device,
    screen: screen,
    clipboard: clipboard,
    share: { text: function (text, url) { return call('share.text', { text: text, url: url }); } },
    system: { openUrl: function (url) { return call('system.openUrl', { url: String(url) }); } },
    tts: tts,
    camera: camera,
    notifications: notifications,
    background: background,
    stream: { close: closeStream }
  };

  // módulos criam namespaces novos ou completam os existentes (screen, device, share...)
  Object.keys(ext).forEach(function (k) {
    if (Quil[k] && typeof Quil[k] === 'object') Object.assign(Quil[k], ext[k]); else Quil[k] = ext[k];
  });

  Object.defineProperty(window, 'Quil', { value: Object.freeze(Quil), enumerable: true, configurable: false, writable: false });

  // ------------------------------------------------------------------ downloads de blob:/data:
  // O WebView não baixa blob:/data: sozinho. Cliques em <a download> (reais ou por .click()) viram Quil.files.save.

  function interceptDownload(a) {
    if (!a || !a.hasAttribute || !a.hasAttribute('download')) return false;
    var href = a.href || '';
    if (href.indexOf('blob:') !== 0 && href.indexOf('data:') !== 0) return false;
    var name = a.getAttribute('download') || 'download';
    fetch(href).then(function (r) { return r.blob(); }).then(function (b) {
      return files.save(b, { name: name, mime: b.type });
    }).catch(function (e) { console.warn('Quil: download não concluído — ' + (e && e.message)); });
    return true;
  }

  var origClick = HTMLAnchorElement.prototype.click;
  HTMLAnchorElement.prototype.click = function () {
    if (interceptDownload(this)) return;
    return origClick.apply(this, arguments);
  };
  document.addEventListener('click', function (ev) {
    var a = ev.target && ev.target.closest ? ev.target.closest('a[download]') : null;
    if (a && interceptDownload(a)) ev.preventDefault();
  }, true);
})();
