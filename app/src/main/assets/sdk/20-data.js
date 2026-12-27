  // ============================================================ dados: cripto, segredos, arquivos, transferências, vetores, IA

  function asB64(data) { return toBytes(data).then(function (u8) { return bytesToB64(u8); }); }
  function maybeB64(data) { return (data === undefined || data === null) ? Promise.resolve(undefined) : asB64(data); }
  function toHex(buf) { return Array.prototype.map.call(new Uint8Array(buf), function (x) { return ('0' + x.toString(16)).slice(-2); }).join(''); }

  // ------------------------------------------------------------------ Quil.crypto (Android Keystore + utilidades)

  ext.crypto = {
    /** type: 'aes' | 'hmac' | 'ec' | 'rsa'. {auth:true} exige autenticação recente (Quil.auth.confirm) para usar. */
    createKey: function (alias, o) { o = o || {}; return call('crypto.createKey', { alias: alias, type: o.type, auth: !!o.auth, overwrite: !!o.overwrite }); },
    listKeys: function () { return call('crypto.listKeys').then(function (r) { return r.keys; }); },
    deleteKey: function (alias) { return call('crypto.deleteKey', { alias: alias }).then(function (r) { return r.deleted; }); },
    publicKey: function (alias) { return call('crypto.publicKey', { alias: alias }); },
    /** -> {algorithm, iv, data} (bytes). AES-GCM com chave 'aes'; RSA-OAEP (até 190 bytes) com 'rsa'. */
    encrypt: function (alias, data, o) {
      return Promise.all([asB64(data), maybeB64(o && o.aad)]).then(function (x) {
        return call('crypto.encrypt', { alias: alias, data: x[0], aad: x[1] });
      }).then(function (r) { return { algorithm: r.algorithm, iv: r.iv ? b64ToBytes(r.iv) : null, data: b64ToBytes(r.data) }; });
    },
    /** box = {iv, data} devolvido por encrypt -> Uint8Array */
    decrypt: function (alias, box, o) {
      return Promise.all([asB64(box.data), maybeB64(box.iv), maybeB64(o && o.aad)]).then(function (x) {
        return call('crypto.decrypt', { alias: alias, data: x[0], iv: x[1], aad: x[2] });
      }).then(function (r) { return b64ToBytes(r.data); });
    },
    sign: function (alias, data) { return asB64(data).then(function (d) { return call('crypto.sign', { alias: alias, data: d }); }).then(function (r) { return b64ToBytes(r.signature); }); },
    /** verify(alias, data, assinatura) ou verify({publicKey: spki, type:'ec'|'rsa'}, data, assinatura) -> boolean */
    verify: function (key, data, signature) {
      var p = typeof key === 'string' ? Promise.resolve({ alias: key }) : maybeB64(key.publicKey instanceof Uint8Array ? key.publicKey : b64ToBytes(key.publicKey))
        .then(function (spki) { return { publicKey: spki, type: key.type || 'ec' }; });
      return p.then(function (q) {
        return Promise.all([asB64(data), asB64(signature)]).then(function (x) { q.data = x[0]; q.signature = x[1]; return call('crypto.verify', q); });
      }).then(function (r) { return r.valid; });
    },
    /** Hash de um arquivo do app (ou 'all' com storage.all), sem carregá-lo na página. */
    hashFile: function (path, o) { o = o || {}; return call('crypto.hashFile', { path: path, scope: o.scope || 'private', algorithm: o.algorithm }); },
    /** Hash de dados em memória (WebCrypto) -> hex. */
    hash: function (data, algorithm) { return toBytes(data).then(function (u8) { return window.crypto.subtle.digest(algorithm || 'SHA-256', u8); }).then(toHex); },
    randomBytes: function (n) {
      var b = new Uint8Array(n || 32);
      // getRandomValues aceita no máximo 64 KB por chamada.
      for (var i = 0; i < b.length; i += 65536) window.crypto.getRandomValues(b.subarray(i, i + 65536));
      return b;
    }
  };

  ext.auth = {
    /** -> {deviceSecure, biometric} */
    available: function () { return call('auth.available'); },
    /** Mostra a digital/rosto/PIN do Android -> true se confirmou, false se o usuário cancelou. */
    confirm: function (o) { o = o || {}; return call('auth.confirm', { title: o.title, subtitle: o.subtitle }).then(function (r) { return r.success; }); }
  };

  ext.secrets = {
    /** o: {hosts:['api.exemplo.com'], exportable, auth, expiresAt}. Preso a destinos, não é legível pelo JavaScript. */
    set: function (key, value, o) {
      o = o || {};
      var exp = o.expiresAt instanceof Date ? o.expiresAt.getTime() : o.expiresAt;
      return call('secrets.set', { key: key, value: String(value), hosts: o.hosts, exportable: o.exportable, auth: o.auth, expiresAt: exp });
    },
    /** Regras (sem o valor) ou null. */
    info: function (key) { return call('secrets.info', { key: key }).then(function (r) { return r.info; }); },
    /** Marcador para cabeçalhos de Quil.http/ws/download: o Quil troca pelo valor sem expor ao JavaScript. Síncrona. */
    placeholder: function (key) { return '{{secret:' + key + '}}'; },
    get: function (key) { return call('secrets.get', { key: key }).then(function (r) { return r.value; }); },
    setJSON: function (key, value, o) { return ext.secrets.set(key, JSON.stringify(value), o); },
    getJSON: function (key) { return ext.secrets.get(key).then(function (v) { return v === null ? null : JSON.parse(v); }); },
    delete: function (key) { return call('secrets.delete', { key: key }).then(function (r) { return r.deleted; }); },
    keys: function () { return call('secrets.keys').then(function (r) { return r.keys; }); },
    clear: function () { return call('secrets.clear'); },
    /** Troca a chave que protege o cofre e cifra tudo de novo -> quantidade. */
    rotate: function () { return call('secrets.rotate').then(function (r) { return r.count; }); }
  };

  // ------------------------------------------------------------------ Quil.archive (lê zip, 7z, rar, tar, gz, bz2, xz, cab, lha, iso e cpio; cria zip, tar, tar.gz e 7z)

  function arch(o, extra) { return Object.assign({ scope: (o && o.scope) || 'private', toScope: o && o.toScope, overwrite: !!(o && o.overwrite), maxBytes: o && o.maxBytes, maxEntries: o && o.maxEntries, password: o && o.password }, extra); }
  ext.archive = {
    /** list('a.rar', {password}) -> {format, count, bytes, encrypted, volumes, entries: [{name, size, isDir, encrypted, modified}]}. De um arquivo dividido, passe qualquer parte. */
    list: function (path, o) { return call('archive.list', arch(o, { path: path })); },
    /** Lê tudo e confere as somas do formato sem gravar nada -> {ok, files, bytes} ou {ok: false, error} */
    test: function (path, o) { return call('archive.test', arch(o, { path: path })); },
    /** extract('baixado.zip', 'pasta', {password, only: ['nome', 'subpasta']}) -> {files, bytes, skipped}. Tudo ou nada: falha ou cancelamento não deixa metade. */
    extract: function (path, to, o) { return call('archive.extract', arch(o, { path: path, to: to, only: o && o.only })); },
    /** create(['docs', 'a.txt'], 'backup.tar.gz') — formato pela extensão (.zip, .tar, .tar.gz, .7z) ou o.format. Senha (AES-256) só no .7z. */
    create: function (paths, to, o) { return call('archive.create', arch(o, { paths: [].concat(paths), to: to, format: o && o.format })); }
  };

  // ------------------------------------------------------------------ HTTP em fluxo (SSE, IA) e downloads

  function streamRequest(input, init) {
    init = init || {};
    var url = typeof input === 'string' ? input : (input && input.url) || String(input);
    var headers = {};
    if (init.headers) { try { new Headers(init.headers).forEach(function (v, k) { headers[k] = v; }); } catch (_) {} }
    var body = Promise.resolve(null);
    if (init.body !== undefined && init.body !== null) {
      if (typeof init.body === 'string') body = Promise.resolve({ body: init.body, encoding: 'utf8' });
      else body = new Response(init.body).blob().then(function (b) { if (b.type && !headers['content-type']) headers['content-type'] = b.type; return blobToB64(b); })
        .then(function (b64) { return { body: b64, encoding: 'base64' }; });
    }
    return body.then(function (b) {
      var p = { url: url, method: init.method || 'GET', headers: headers, timeout: init.timeout, redirect: init.redirect };
      if (b) { p.body = b.body; p.bodyEncoding = b.encoding; }
      return call('http.stream', p);
    });
  }

  ext.http = {
    /**
     * Como fetch, mas o corpo chega aos poucos: const r = await Quil.http.stream(url, init);
     * for await (const bytes of r.body) { ... }  — ou r.text(), r.json(). init.signal cancela.
     */
    stream: function (input, init) {
      return streamRequest(input, init).then(function (r) {
        var sid = r.sid, controller;
        var body = new ReadableStream({
          start: function (c) { controller = c; },
          cancel: function () { return closeStream(sid); }
        });
        listen(sid, function (ev, d) {
          if (ev === 'http.chunk') { try { controller.enqueue(b64ToBytes(d.b64)); } catch (_) {} }
          else if (ev === 'http.end') { unlisten(sid); try { controller.close(); } catch (_) {} }
          else if (ev === 'http.error' || ev === 'stream.revoked') {
            unlisten(sid);
            try { controller.error(QuilError(d.code || 'permission_denied', d.message || 'Permissão revogada', d.permission)); } catch (_) {}
          }
        });
        if (init && init.signal) init.signal.addEventListener('abort', function () {
          unlisten(sid); try { controller.error(new DOMException('Abortado', 'AbortError')); } catch (_) {} closeStream(sid);
        }, { once: true });
        var nullBody = r.status === 204 || r.status === 205 || r.status === 304;
        var resp = new Response(nullBody ? null : body, { status: r.status >= 200 && r.status <= 599 ? r.status : 200, headers: r.headers });
        Object.defineProperty(resp, 'url', { value: r.url });
        Object.defineProperty(resp, 'redirected', { value: r.redirected });
        return resp;
      });
    },
    /** Server-Sent Events: onEvent({event, data, id}) para cada evento. Resolve quando o servidor encerra. */
    sse: function (url, init, onEvent) {
      if (typeof init === 'function') { onEvent = init; init = {}; }
      return ext.http.stream(url, init).then(function (r) {
        if (!r.ok) return r.text().then(function (t) { throw QuilError('http_error', 'HTTP ' + r.status + ': ' + t.slice(0, 300)); });
        var reader = r.body.getReader(), decoder = new TextDecoder(), buf = '', ev = { data: [] };
        function line(l) {
          if (l === '') { if (ev.data.length) onEvent({ event: ev.event || 'message', data: ev.data.join('\n'), id: ev.id }); ev = { data: [] }; return; }
          if (l.charAt(0) === ':') return;
          var i = l.indexOf(':'), f = i < 0 ? l : l.slice(0, i), v = i < 0 ? '' : l.slice(i + 1).replace(/^ /, '');
          if (f === 'data') ev.data.push(v); else if (f === 'event') ev.event = v; else if (f === 'id') ev.id = v;
        }
        function pump() {
          return reader.read().then(function (x) {
            if (x.done) { if (buf) line(buf); line(''); return; }
            buf += decoder.decode(x.value, { stream: true });
            var parts = buf.split(/\r?\n/); buf = parts.pop(); parts.forEach(line);
            return pump();
          });
        }
        return pump();
      });
    }
  };

  /**
   * Quil.download(url, {path:'modelos/m.gguf' | downloadName:'arquivo.zip', sha256, headers, resume, onProgress})
   * -> Promise<{done: Promise<{path, bytes, sha256}>, cancel()}>. Cancelado ou interrompido, chamar de novo retoma.
   */
  ext.download = {
    start: function (url, o) {
      o = o || {};
      return call('download.start', {
        url: String(url), path: o.path, downloadName: o.downloadName, scope: o.scope, sha256: o.sha256,
        headers: o.headers, resume: o.resume !== false, maxBytes: o.maxBytes, timeout: o.timeout
      }).then(function (r) {
        var sid = r.sid;
        var done = new Promise(function (resolve, reject) {
          listen(sid, function (ev, d) {
            if (ev === 'download.progress') { if (o.onProgress) o.onProgress(d.bytes, d.total); }
            else if (ev === 'download.done') { unlisten(sid); resolve(d); }
            else if (ev === 'download.error') { unlisten(sid); var e = QuilError(d.code, d.message); e.resumable = d.resumable; reject(e); }
            else if (ev === 'stream.revoked') { unlisten(sid); reject(QuilError('permission_denied', 'Permissão revogada', d.permission)); }
          });
        });
        // cancelar fecha o canal; o evento de erro "cancelled" ainda chega
        return { sid: sid, done: done, cancel: function () { return call('stream.close', { sid: sid }); } };
      });
    },
    /** Apaga o parcial de um download interrompido. */
    discard: function (path, o) { return call('download.discard', { path: path, scope: o && o.scope }); }
  };

  // ------------------------------------------------------------------ Quil.vector (busca semântica sobre Quil.sql)

  function normalize(v) {
    var f = v instanceof Float32Array ? new Float32Array(v) : Float32Array.from(v), n = 0, i;
    for (i = 0; i < f.length; i++) n += f[i] * f[i];
    n = Math.sqrt(n) || 1;
    for (i = 0; i < f.length; i++) f[i] /= n;
    return f;
  }
  function matches(meta, filter) {
    if (!filter) return true;
    if (typeof filter === 'function') return !!filter(meta);
    return Object.keys(filter).every(function (k) { return meta && meta[k] === filter[k]; });
  }
  ext.vector = {
    /**
     * Coleção vetorial persistente (por app). add(id, vetor, {texto,...}) · addMany([...]) · search(vetor, {k, filter, minScore})
     * · remove(id) · count() · clear(). Similaridade do cosseno, busca exata (até dezenas de milhares de itens).
     */
    open: function (name) {
      if (!/^[A-Za-z0-9_-]{1,40}$/.test(name || '')) return Promise.reject(QuilError('bad_args', 'Nome: letras, números, _ e -'));
      return sql.open('vector_' + name).then(function (db) {
        return db.exec('CREATE TABLE IF NOT EXISTS v (id TEXT PRIMARY KEY, dim INTEGER NOT NULL, vec BLOB NOT NULL, meta TEXT)').then(function () {
          function row(item) {
            var f = normalize(item.vector);
            return { sql: 'INSERT OR REPLACE INTO v (id, dim, vec, meta) VALUES (?,?,?,?)', params: [String(item.id), f.length, new Uint8Array(f.buffer), JSON.stringify(item.meta === undefined ? null : item.meta)] };
          }
          return {
            add: function (id, vector, meta) { var r = row({ id: id, vector: vector, meta: meta }); return db.exec(r.sql, r.params); },
            addMany: function (items) { return db.batch(items.map(row)); },
            get: function (id) { return db.get('SELECT id, meta FROM v WHERE id = ?', [String(id)]).then(function (r) { return r ? { id: r.id, meta: JSON.parse(r.meta) } : null; }); },
            remove: function (id) { return db.exec('DELETE FROM v WHERE id = ?', [String(id)]); },
            clear: function () { return db.exec('DELETE FROM v'); },
            count: function () { return db.get('SELECT COUNT(*) AS n FROM v').then(function (r) { return r.n; }); },
            search: function (vector, o) {
              o = o || {};
              var q = normalize(vector), k = o.k || 5, best = [], last = '';
              function page() {
                return db.query('SELECT id, vec, meta FROM v WHERE dim = ? AND id > ? ORDER BY id LIMIT 500', [q.length, last]).then(function (rows) {
                  rows.forEach(function (r) {
                    var u = r.vec, f = new Float32Array(u.slice().buffer), s = 0;
                    for (var i = 0; i < q.length; i++) s += q[i] * f[i];
                    if (o.minScore !== undefined && s < o.minScore) return;
                    if (best.length >= k && s <= best[best.length - 1].score) return;
                    var meta = JSON.parse(r.meta);
                    if (!matches(meta, o.filter)) return;
                    best.push({ id: r.id, score: s, meta: meta });
                    best.sort(function (a, b) { return b.score - a.score; });
                    if (best.length > k) best.pop();
                  });
                  if (rows.length < 500) return best;
                  last = rows[rows.length - 1].id;
                  return page();
                });
              }
              return page();
            },
            close: function () { return db.close(); }
          };
        });
      });
    }
  };

  // ------------------------------------------------------------------ Quil.ai (APIs compatíveis com OpenAI: nuvem, rede local ou Termux)

  function aiHeaders(o) {
    // Segredo preso a destinos não é lido: vai como marcador e o Quil troca na hora de enviar.
    var key = !o.apiKeySecret ? Promise.resolve(o.apiKey || null) : ext.secrets.info(o.apiKeySecret).then(function (i) {
      return i && !i.exportable ? ext.secrets.placeholder(o.apiKeySecret) : ext.secrets.get(o.apiKeySecret);
    });
    return key.then(function (k) {
      var h = Object.assign({ 'content-type': 'application/json' }, o.headers || {});
      if (k) h.authorization = 'Bearer ' + k;
      return h;
    });
  }
  function aiJson(r) {
    return r.text().then(function (t) {
      if (!r.ok) throw QuilError('ai_http_error', 'HTTP ' + r.status + ': ' + t.slice(0, 500));
      return JSON.parse(t);
    });
  }
  ext.ai = {
    /**
     * Cliente para qualquer servidor no padrão OpenAI: llama.cpp (llama-server) ou Ollama no Termux
     * (baseUrl 'http://127.0.0.1:8080/v1', permissão network.loopback), na rede local ou na nuvem.
     * Guarde a chave com Quil.secrets e passe apiKeySecret.
     */
    client: function (o) {
      o = o || {};
      var base = String(o.baseUrl || 'http://127.0.0.1:8080/v1').replace(/\/+$/, '');
      var post = function (path, body, extra) {
        return aiHeaders(o).then(function (h) { return nativeFetch(base + path, Object.assign({ method: 'POST', headers: h, body: JSON.stringify(body), timeout: o.timeout || 120000 }, extra)); });
      };
      return {
        models: function () { return aiHeaders(o).then(function (h) { return nativeFetch(base + '/models', { headers: h }); }).then(aiJson).then(function (j) { return j.data || j; }); },
        /** chat(messages, {model, temperature, onToken, signal, ...}) -> {content, response} */
        chat: function (messages, p) {
          p = p || {};
          var body = Object.assign({ model: p.model || o.model, messages: messages }, p.params || {});
          if (p.temperature !== undefined) body.temperature = p.temperature;
          if (p.maxTokens) body.max_tokens = p.maxTokens;
          if (!p.onToken) return post('/chat/completions', body).then(aiJson).then(function (j) { return { content: j.choices[0].message.content, response: j }; });
          body.stream = true;
          var content = '';
          return aiHeaders(o).then(function (h) {
            return ext.http.sse(base + '/chat/completions', { method: 'POST', headers: h, body: JSON.stringify(body), signal: p.signal }, function (e) {
              if (e.data === '[DONE]') return;
              var j; try { j = JSON.parse(e.data); } catch (_) { return; }
              var t = j.choices && j.choices[0] && j.choices[0].delta && j.choices[0].delta.content;
              if (t) { content += t; p.onToken(t, content); }
            });
          }).then(function () { return { content: content }; });
        },
        /** embed(texto | [textos]) -> [vetores] */
        embed: function (input, p) {
          return post('/embeddings', { model: (p && p.model) || o.embeddingModel || o.model, input: [].concat(input) }).then(aiJson)
            .then(function (j) { return j.data.map(function (d) { return d.embedding; }); });
        }
      };
    }
  };
