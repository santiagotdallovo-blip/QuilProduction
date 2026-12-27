  // ============================================================ APIs padrão da Web que o WebView não tem (4.12.0)
  // Código comum da Web funciona sem conhecer o Quil. Cada nome só é definido se faltar, e a permissão é pedida no primeiro uso, não ao abrir a página.
  // O GeckoView TEM estas peças, mas as dele param no motor: a notificação é sempre negada, o player não chega à tela bloqueada e o share exige outra tela.
  // Lá, as do Quil entram no lugar (4.13.0), para o mesmo app fazer o mesmo nos dois motores.

  /** Complemento que falha (WebView antigo, ambiente sem a API) avisa no console e não leva o window.Quil junto. */
  function optional(what, install) {
    try { install(); } catch (e) { if (window.console) window.console.error('Quil: ' + what + ' não instaladas: ' + (e && e.message || e)); }
  }

  optional('APIs da Web', function () {
    var nav = window.navigator || {};
    function def(o, k, v) { if (o && !(k in o)) try { Object.defineProperty(o, k, { value: v, configurable: true, writable: true, enumerable: true }); } catch (_) {} }
    if ((window.__quilApp || {}).engine === 'gecko') {
      var drop = function (o, names) { if (o) names.forEach(function (k) { try { delete o[k]; } catch (_) {} }); };
      drop(window, ['Notification', 'MediaMetadata', 'MediaSession']);
      drop(window.Navigator && Navigator.prototype, ['share', 'canShare', 'mediaSession', 'wakeLock']);
      drop(window.ServiceWorkerRegistration && ServiceWorkerRegistration.prototype, ['showNotification']);
    }
    function dom(name, msg) { return new DOMException(msg, name); }
    /** Erros do Quil com o nome que o padrão promete (quem escreveu o app testa e.name). */
    function standard(e) {
      if (e && e.code === 'bad_args') throw new TypeError(e.message);
      var c = e && e.code, name = c === 'cancelled' ? 'AbortError' : c === 'permission_denied' || c === 'android_permission_denied' ? 'NotAllowedError' : c === 'not_found' ? 'NotFoundError' : c === 'type_mismatch' ? 'TypeMismatchError' : c === 'not_empty' ? 'InvalidModificationError'
        : c === 'unsupported' ? 'NotSupportedError' : c === 'busy' ? 'InvalidStateError' : 'NetworkError';
      var d = dom(name, e && e.message || String(e)); d.quilCode = c; throw d;
    }
    function urlB64(src, max) {
      return fetch(src).then(function (r) { if (!r.ok) throw new Error('HTTP ' + r.status); return r.blob(); }).then(function (b) { if (b.size > max) throw new Error('imagem grande demais'); return blobToB64(b); });
    }

    // ---- compartilhar
    function shareable(d) {
      d = d || {};
      var files = d.files ? Array.prototype.slice.call(d.files) : [];
      return !!(files.length || d.url !== undefined || d.text !== undefined || d.title !== undefined) && files.length <= 20 && files.every(function (f) { return f instanceof File; });
    }
    if (!nav.share) {
      def(nav, 'canShare', function (d) { return shareable(d); });
      def(nav, 'share', function (d) {
        if (!shareable(d)) return Promise.reject(new TypeError('Informe title, text, url ou files'));
        var url; try { url = d.url === undefined ? undefined : new URL(d.url, location.href).href; } catch (e) { return Promise.reject(new TypeError('url inválida')); }
        var text = [d.title, d.text].filter(Boolean).join('\n'), files = d.files ? Array.prototype.slice.call(d.files) : [];
        if (!files.length) return call('share.text', { text: text || url, url: text ? url : undefined }).then(function () {}, standard);
        var dir = 'compartilhar/' + Date.now(), paths = [];
        return fs.remove('compartilhar', { recursive: true }).catch(function () {}).then(function () {
          return files.reduce(function (p, f, i) {
            var path = dir + '/' + i + '/' + (f.name || 'arquivo').replace(/[\/\\:*?"<>|\x00-\x1f]/g, '_').slice(-120); paths.push(path);
            return p.then(function () { return fs.writeFile(path, f); });
          }, Promise.resolve());
        }).then(function () { return call('share.file', { paths: paths, text: [text, url].filter(Boolean).join('\n') || undefined }); }).then(function () {}, standard);
      });
    }

    // ---- Notification
    if (!('Notification' in window)) {
      var state = (window.__quilApp || {}).notifications || 'default', shown = {}, counter = 0, watching = false;
      var watch = function () {
        if (watching) return; watching = true;
        notifications.onAction(function (a) {
          var n = shown[a.tag]; if (!n) return;
          var e = new Event(a.action === 'fechar' ? 'close' : 'click'); e.action = a.action === 'abrir' ? '' : a.action;
          delete shown[a.tag]; n.dispatchEvent(e);
        });
      };
      var N = function Notification(title, o) {
        if (!(this instanceof N)) throw new TypeError('Use new Notification()');
        if (!arguments.length) throw new TypeError('Informe o título');
        o = o || {};
        var t = new EventTarget(), self = this, tag = o.tag ? String(o.tag).slice(0, 64) : 'n' + Date.now().toString(36) + (++counter);
        ['addEventListener', 'removeEventListener', 'dispatchEvent'].forEach(function (k) { Object.defineProperty(self, k, { value: t[k].bind(t) }); });
        self.title = String(title); self.body = o.body === undefined ? '' : String(o.body); self.tag = o.tag || ''; self.data = o.data === undefined ? null : o.data; self.icon = o.icon || ''; self.image = o.image || ''; self.badge = o.badge || ''; self.silent = !!o.silent; self.actions = o.actions || []; self.timestamp = o.timestamp || Date.now();
        self.onclick = self.onshow = self.onerror = self.onclose = null;
        ['click', 'show', 'error', 'close'].forEach(function (ev) { t.addEventListener(ev, function (e) { if (typeof self['on' + ev] === 'function') self['on' + ev](e); }); });
        self.close = function () { delete shown[tag]; notifications.cancel(tag).catch(function () {}); };
        Object.defineProperty(self, '__done', { value: Promise.resolve().then(function () {
          if (state !== 'granted') throw QuilError('permission_denied', 'Chame Notification.requestPermission() antes');
          shown[tag] = self; watch();
          var p = { title: self.title, body: self.body, tag: tag, silent: self.silent, route: 'notificacao', actions: self.actions.slice(0, 3).map(function (a) { return { id: String(a.action).replace(/[^A-Za-z0-9_.-]/g, '_').slice(0, 40), title: String(a.title), open: true }; }) };
          return Promise.all([['icon', 2e6], ['image', 2e6], ['badge', 5e5]].map(function (x) { return self[x[0]] ? urlB64(self[x[0]], x[1]).then(function (b) { p[x[0] + 'B64'] = b; }, function (e) { console.warn('Notification.' + x[0] + ':', e.message); }) : null; }))
            .then(function () { return notifications.show(p); });
        }).then(function () { self.dispatchEvent(new Event('show')); }, function (e) { delete shown[tag]; var ev = new Event('error'); ev.error = e; self.dispatchEvent(ev); throw e; }) });
        self.__done.catch(function () {});
      };
      Object.defineProperty(N, 'permission', { get: function () { return state; } });
      N.maxActions = 3;
      N.requestPermission = function (cb) {
        return call('permissions.request', { name: 'notifications' }).then(function (r) { state = r.granted ? 'granted' : 'denied'; }, function () { state = 'denied'; }).then(function () { if (typeof cb === 'function') cb(state); return state; });
      };
      def(window, 'Notification', N);
      if (typeof ServiceWorkerRegistration !== 'undefined') def(ServiceWorkerRegistration.prototype, 'showNotification', function (t, o) { return new N(t, o).__done.catch(function (e) { throw new TypeError(e.message); }); });
    }

    // ---- vibração e bateria: o GeckoView não tem. Jogo que chama navigator.vibrate sem conferir parava ali (medido em 24/12/2026)
    def(nav, 'vibrate', function (p) {
      var l = (Array.isArray(p) ? p : [p]).slice(0, 19).map(function (x) { return Math.max(0, Math.min(2000, Number(x) || 0)); }), sum = 0;
      l = l.filter(function (x) { return (sum += x) <= 5000; });
      (l.some(function (x, i) { return x > 0 && i % 2 === 0; }) ? call('device.vibrate', { pattern: [0].concat(l) }) : call('device.cancelVibration')).catch(function () {});
      return true;
    });
    if (!nav.getBattery) {
      var battery = null;
      def(nav, 'getBattery', function () {
        return battery = battery || call('device.info').then(function (first) {
          var m = new EventTarget();
          var read = function (i) { var b = i.battery || {}; return { charging: b.charging !== false, level: b.level >= 0 ? b.level / 100 : 1 }; };
          var put = function (n) { m.charging = n.charging; m.level = n.level; m.chargingTime = n.charging && n.level >= 1 ? 0 : Infinity; m.dischargingTime = Infinity; };
          put(read(first)); m.onlevelchange = m.onchargingchange = m.onchargingtimechange = m.ondischargingtimechange = null;
          setInterval(function () {
            if (document.hidden) return;
            call('device.info').then(function (i) {
              var n = read(i), was = [m.charging, m.level]; put(n);
              [['chargingchange', was[0] !== n.charging], ['levelchange', was[1] !== n.level]].forEach(function (x) {
                if (!x[1]) return; var e = new Event(x[0]); m.dispatchEvent(e); if (typeof m['on' + x[0]] === 'function') m['on' + x[0]](e);
              });
            }, function () {});
          }, 30000);
          return m;
        }, function (e) { battery = null; return standard(e); });
      });
    }

    // ---- controles (o WebView tem getGamepads, mas não enxerga o controle: medido)
    var MAP = { 96: 0, 97: 1, 99: 2, 100: 3, 102: 4, 103: 5, 104: 6, 105: 7, 109: 8, 108: 9, 106: 10, 107: 11, 19: 12, 20: 13, 21: 14, 22: 15, 110: 16, 23: 0 };
    var pads = [], opening = null;
    function padOf(id, name) {
      var p = pads.filter(function (x) { return x && x.device === id; })[0];
      if (p) return p;
      var i = 0; while (pads[i]) i++;
      if (i > 3) return null;
      p = pads[i] = { device: id, index: i, name: name || 'Controle', buttons: [], axes: [0, 0, 0, 0], seen: false, at: performance.now() };
      for (var b = 0; b < 17; b++) p.buttons.push(0);
      return p;
    }
    function snapshot(p) {
      var out = { id: p.name + ' (STANDARD GAMEPAD)', index: p.index, connected: pads[p.index] === p, mapping: 'standard', timestamp: p.at, axes: p.axes.slice(), buttons: p.buttons.map(function (v) { return { pressed: v > 0.12, touched: v > 0, value: v }; }) };
      out.vibrationActuator = { type: 'dual-rumble', effects: ['dual-rumble'],
        playEffect: function (type, o) { o = o || {}; return call('display.rumble', { device: p.device, duration: o.duration || 0, strong: o.strongMagnitude || 0, weak: o.weakMagnitude || 0 }).then(function () { return new Promise(function (ok) { setTimeout(function () { ok('complete'); }, o.duration || 0); }); }, standard); },
        reset: function () { return call('display.rumble', { device: p.device, duration: 0 }).then(function () { return 'complete'; }, standard); } };
      return out;
    }
    function fire(type, p) { var e = new Event(type); e.gamepad = snapshot(p); window.dispatchEvent(e); if (typeof window['on' + type] === 'function' && !('on' + type in Window.prototype)) window['on' + type](e); }
    function touch(p) { p.at = performance.now(); if (!p.seen) { p.seen = true; fire('gamepadconnected', p); } }
    function openPads() {
      if (opening) return;
      opening = call('display.gamepad').then(function (r) {
        var names = {}; r.gamepads.forEach(function (g) { names[g.id] = g.name; });
        listen(r.sid, function (ev, d) {
          var p;
          if (ev === 'gamepad.button') { p = padOf(d.device, names[d.device]); if (!p || MAP[d.code] === undefined) return; p.buttons[MAP[d.code]] = d.pressed ? 1 : 0; touch(p); }
          else if (ev === 'gamepad.axes') {
            p = padOf(d.device, names[d.device]); if (!p) return; var a = d.axes;
            p.axes = [a.lx, a.ly, a.rx, a.ry];
            // gatilhos analógicos chegam por um de dois pares de eixos, conforme o fabricante; o direcional pode vir como eixo HAT
            p.buttons[6] = Math.max(a.lt || 0, a.brake || 0); p.buttons[7] = Math.max(a.rt || 0, a.gas || 0);
            p.buttons[12] = a.hatY < -0.5 ? 1 : 0; p.buttons[13] = a.hatY > 0.5 ? 1 : 0; p.buttons[14] = a.hatX < -0.5 ? 1 : 0; p.buttons[15] = a.hatX > 0.5 ? 1 : 0;
            touch(p);
          } else if (ev === 'gamepad.devices') {
            names = {}; d.gamepads.forEach(function (g) { names[g.id] = g.name; });
            pads.slice().forEach(function (x) { if (x && !(x.device in names)) { pads[x.index] = null; if (x.seen) fire('gamepaddisconnected', x); } });
          }
        });
      }).catch(function (e) { opening = null; if (e.code !== 'unavailable_floating') console.warn('Gamepad:', e.message); });
    }
    try {
      Object.defineProperty(nav, 'getGamepads', { configurable: true, writable: true, value: function () { openPads(); return [0, 1, 2, 3].map(function (i) { return pads[i] && pads[i].seen ? snapshot(pads[i]) : null; }); } });
      var add = window.addEventListener;
      if (add) window.addEventListener = function (type) { if (type === 'gamepadconnected' || type === 'gamepaddisconnected') openPads(); return add.apply(this === undefined ? window : this, arguments); };
      if (add) add.call(window, 'load', function () { if (window.ongamepadconnected) openPads(); });
    } catch (_) {}

    // ---- player na tela bloqueada, no painel e no fone
    if (!('mediaSession' in nav) && typeof HTMLMediaElement !== 'undefined') {
      def(window, 'MediaMetadata', function MediaMetadata(o) { o = o || {}; this.title = String(o.title || ''); this.artist = String(o.artist || ''); this.album = String(o.album || ''); this.artwork = (o.artwork || []).map(function (a) { return { src: new URL(a.src, location.href).href, sizes: a.sizes || '', type: a.type || '' }; }); });
      var ms = { meta: null, state: 'none', handlers: {}, pos: null, el: null, sid: null, art: '', timer: 0, off: false, busy: false, again: false };
      var used = function () { return !!ms.meta || ms.state !== 'none' || Object.keys(ms.handlers).length > 0; };
      var current = function () { return ms.state !== 'none' ? ms.state : ms.el && ms.el.isConnected !== undefined && (ms.el.currentTime > 0 || !ms.el.paused) ? (ms.el.paused ? 'paused' : 'playing') : 'none'; };
      var artOf = function () { var l = ms.meta ? ms.meta.artwork : []; return l.length ? l[l.length - 1].src : ''; };
      var push = function () {
        if (ms.busy) { ms.again = true; return; }
        var st = current();
        if (ms.off || !used() || (st === 'none' && !ms.sid)) return;
        ms.busy = true;
        var src = artOf(), art = src !== ms.art && src ? urlB64(src, 4e6).catch(function (e) { console.warn('MediaMetadata.artwork:', e.message); return ''; }) : Promise.resolve(null);
        art.then(function (b64) {
          var el = ms.el, p = ms.pos || (el && isFinite(el.duration) ? { duration: el.duration, position: el.currentTime, playbackRate: el.playbackRate } : {}), acts = Object.keys(ms.handlers);
          if (el) ['play', 'pause'].forEach(function (a) { if (acts.indexOf(a) < 0) acts.push(a); });
          var m = ms.meta || { title: document.title, artist: '', album: '' };
          return call('media.session', { title: m.title || document.title, artist: m.artist, album: m.album, state: st, duration: p.duration, position: p.position, rate: p.playbackRate, actions: acts, artworkB64: b64 || undefined, noArtwork: src !== ms.art && !b64 });
        }).then(function (r) {
          ms.art = src;
          if (r.sid !== ms.sid) { ms.sid = r.sid; listen(r.sid, function (ev, d) { if (ev === 'media.action') act(d); else if (ev === 'stream.revoked') { unlisten(ms.sid); ms.sid = null; ms.off = true; } }); }
        }, function (e) { ms.off = true; console.warn('mediaSession:', e.message); }).then(function () { ms.busy = false; if (ms.again) { ms.again = false; soon(); } });
      };
      var soon = function () { clearTimeout(ms.timer); ms.timer = setTimeout(push, 60); };
      var act = function (d) {
        var h = ms.handlers[d.action], el = ms.el, info = { action: d.action };
        if (d.seekTime !== undefined) info.seekTime = d.seekTime;
        if (h) h(info); else if (el && d.action === 'play') el.play().catch(function () {}); else if (el && d.action === 'pause') el.pause();
        soon();
      };
      var track = function (el) {
        if (el.__quilTracked) return; Object.defineProperty(el, '__quilTracked', { value: true });
        ['playing', 'pause', 'ended', 'seeked', 'ratechange', 'durationchange'].forEach(function (ev) { el.addEventListener(ev, function () { if (ev === 'playing' && !el.muted) ms.el = el; if (ms.el === el && used()) soon(); }); });
      };
      var play = HTMLMediaElement.prototype.play;
      HTMLMediaElement.prototype.play = function () { track(this); return play.apply(this, arguments); };
      document.addEventListener('play', function (e) { if (e.target instanceof HTMLMediaElement) track(e.target); }, true);
      var session = { setActionHandler: function (a, fn) { if (fn) ms.handlers[a] = fn; else delete ms.handlers[a]; soon(); }, setPositionState: function (s) { ms.pos = s && s.duration !== undefined ? s : null; soon(); }, setMicrophoneActive: function () {}, setCameraActive: function () {} };
      Object.defineProperty(session, 'metadata', { enumerable: true, get: function () { return ms.meta; }, set: function (v) { if (v !== null && !(v instanceof window.MediaMetadata)) throw new TypeError('Use new MediaMetadata()'); ms.meta = v; soon(); } });
      Object.defineProperty(session, 'playbackState', { enumerable: true, get: function () { return ms.state; }, set: function (v) { if (['none', 'paused', 'playing'].indexOf(v) >= 0) { ms.state = v; soon(); } } });
      def(nav, 'mediaSession', session);
    }

    // ---- abrir e salvar arquivos (File System Access)
    function mimes(types) {
      var out = [];
      (types || []).forEach(function (t) { Object.keys(t.accept || {}).forEach(function (m) { out.push(m); }); });
      // o seletor do Android filtra por tipo; um tipo inventado pelo app (application/x-meu) esconderia tudo
      return !out.length || out.some(function (m) { return /^application\/(x-|vnd\.|octet)/.test(m); }) ? undefined : out;
    }
    function fileHandle(info, first) {
      var h = { kind: 'file', name: info.name };
      // dentro de uma pasta, o documento só é procurado quando for usado
      function doc() { return info.doc ? Promise.resolve(info.doc) : info.find().then(function (r) { return (info.doc = r.doc); }); }
      h.getFile = function () { var i = first; first = null; return (i ? Promise.resolve(i) : doc().then(function (d) { return call('files.documentRead', { doc: d }); })).then(function (x) { return files.read(x); }).catch(standard); };
      h.isSameEntry = function (o) { return o && o.kind === 'file' && o.__doc ? Promise.all([doc(), o.__doc()]).then(function (x) { return x[0] === x[1]; }) : Promise.resolve(false); };
      h.queryPermission = h.requestPermission = function () { return Promise.resolve('granted'); };
      Object.defineProperty(h, '__doc', { value: doc });
      h.createWritable = function (o) {
        return (o && o.keepExistingData ? h.getFile() : Promise.resolve(new Blob([]))).then(function (buf) {
          var pos = 0;
          function put(data) {
            var b = data instanceof Blob ? data : new Blob([data]);
            var pad = pos > buf.size ? new Uint8Array(pos - buf.size) : null;
            buf = new Blob([buf.slice(0, pos)].concat(pad ? [pad] : [], [b, buf.slice(pos + b.size)])); pos += b.size;
          }
          var ws = new WritableStream({
            write: function (c) {
              if (c && c.type && !(c instanceof Blob)) {
                if (c.type === 'seek') pos = c.position; else if (c.type === 'truncate') { buf = c.size <= buf.size ? buf.slice(0, c.size) : new Blob([buf, new Uint8Array(c.size - buf.size)]); if (pos > c.size) pos = c.size; }
                else { if (c.position !== undefined) pos = c.position; put(c.data); }
              } else put(c);
            },
            close: function () { return doc().then(function (d) { return call('files.documentWrite', { doc: d }); }).then(function (w) { return writeBlobToHandle(w.handle, buf); }).then(function () {}, standard); }
          });
          function send(c) { var w = ws.getWriter(), p = w.write(c); w.releaseLock(); return p; }
          ws.write = send; ws.seek = function (p) { return send({ type: 'seek', position: p }); }; ws.truncate = function (n) { return send({ type: 'truncate', size: n }); };
          return ws;
        });
      };
      return h;
    }
    function folderHandle(info) {
      function tok() { return info.folder ? Promise.resolve(info.folder) : info.find().then(function (r) { return (info.folder = r.folder); }); }
      function child(name, kind, create) { return tok().then(function (f) { return call('files.folderGet', { folder: f, name: String(name), kind: kind, create: !!create }); }); }
      function make(e) {
        var x = { name: e.name, find: function () { return child(e.name, e.kind); } };
        return e.kind === 'directory' ? folderHandle(x) : fileHandle(x, null);
      }
      function walk(pick) {
        var list = null, i = 0, it = {
          next: function () {
            return (list ? Promise.resolve() : tok().then(function (f) { return call('files.folderList', { folder: f }); }).then(function (r) { list = r.entries; }))
              .then(function () { return i < list.length ? { value: pick(list[i++]), done: false } : { value: undefined, done: true }; }).catch(standard);
          },
          return: function () { list = []; return Promise.resolve({ value: undefined, done: true }); }
        };
        it[Symbol.asyncIterator] = function () { return it; };
        return it;
      }
      var h = {
        kind: 'directory', name: info.name,
        getFileHandle: function (n, o) { return child(n, 'file', o && o.create).then(function (r) { return fileHandle(r, null); }).catch(standard); },
        getDirectoryHandle: function (n, o) { return child(n, 'directory', o && o.create).then(folderHandle).catch(standard); },
        removeEntry: function (n, o) { return tok().then(function (f) { return call('files.folderRemove', { folder: f, name: String(n), recursive: !!(o && o.recursive) }); }).then(function () {}).catch(standard); },
        keys: function () { return walk(function (e) { return e.name; }); },
        values: function () { return walk(make); },
        entries: function () { return walk(function (e) { return [e.name, make(e)]; }); },
        isSameEntry: function (o) { return o && o.kind === 'directory' && o.__folder ? Promise.all([tok(), o.__folder()]).then(function (x) { return x[0] === x[1]; }) : Promise.resolve(false); },
        queryPermission: function () { return Promise.resolve('granted'); }, requestPermission: function () { return Promise.resolve('granted'); }
      };
      h[Symbol.asyncIterator] = h.entries;
      Object.defineProperty(h, '__folder', { value: tok });
      return h;
    }
    /** (4.12.0) A pessoa escolhe uma pasta; o app lê, cria, grava e apaga só dentro dela, enquanto estiver aberto. O mesmo que showDirectoryPicker(). */
    files.pickFolder = function () { return call('files.pickFolder').then(folderHandle); };
    // como showSaveFilePicker: a do WebView existe e cancela sozinha
    try { delete window.showDirectoryPicker; } catch (_) {}
    def(window, 'showDirectoryPicker', function () { return files.pickFolder().catch(standard); });
    def(window, 'showOpenFilePicker', function (o) {
      o = o || {};
      return call('files.pick', { accept: mimes(o.types), multiple: !!o.multiple }).then(function (r) { if (!r.files.length) throw QuilError('cancelled', 'Nenhum arquivo escolhido'); return r.files.map(function (f) { return fileHandle(f, f); }); }).catch(standard);
    });
    // o WebView atual tem esta função, mas cancela sozinho, sem nem perguntar ao app (medido no 145): a do Quil sempre a substitui
    try { delete window.showSaveFilePicker; } catch (_) {}
    def(window, 'showSaveFilePicker', function (o) {
      o = o || {};
      var types = o.types || [], mime = types.length && Object.keys(types[0].accept || {})[0];
      return call('files.saveDialog', { name: o.suggestedName || 'arquivo', mime: mime }).then(function (h) { return call('files.finish', { handle: h.handle }).then(function () { return fileHandle(h, null); }); }).catch(standard);
    });

    // ---- tela acesa e orientação
    if (!('wakeLock' in nav)) {
      var locks = 0;
      def(nav, 'wakeLock', { request: function () {
        return call('screen.keepOn', { on: true }).then(function () {
          locks++; var t = new EventTarget(), s = { released: false, type: 'screen', onrelease: null, addEventListener: t.addEventListener.bind(t), removeEventListener: t.removeEventListener.bind(t) };
          s.release = function () { if (s.released) return Promise.resolve(); s.released = true; locks--; return (locks ? Promise.resolve() : call('screen.keepOn', { on: false })).then(function () { var e = new Event('release'); t.dispatchEvent(e); if (s.onrelease) s.onrelease(e); }); };
          return s;
        }, standard);
      } });
    }
    if (typeof ScreenOrientation !== 'undefined') {
      var MODES = { any: 'sensor', natural: 'portrait', portrait: 'portrait', landscape: 'landscape', 'portrait-primary': 'portrait', 'landscape-primary': 'landscape', 'portrait-secondary': 'portrait-reverse', 'landscape-secondary': 'landscape-reverse' };
      ScreenOrientation.prototype.lock = function (m) { if (!MODES[m]) return Promise.reject(new TypeError('Orientação inválida')); return call('screen.orientation', { mode: MODES[m] }).then(function (r) { if (!r.ok) throw dom('NotSupportedError', 'Este aparelho não gira a tela'); }, standard); };
      ScreenOrientation.prototype.unlock = function () { call('screen.orientation', { mode: 'auto' }).catch(function () {}); };
    }

    // ---- escolha de aparelho (serial e Bluetooth pedem que o usuário escolha; o WebView não tem essa tela)
    function choose(title, start) {
      return new Promise(function (ok, no) {
        var host = document.createElement('div'), root = host.attachShadow({ mode: 'closed' }), seen = {}, stop = null, over = false;
        root.innerHTML = '<style>dialog{border:0;border-radius:24px;padding:20px;width:min(420px,86vw);max-height:80vh;font:16px system-ui,sans-serif;background:#fff;color:#1c1b1f}@media(prefers-color-scheme:dark){dialog{background:#2b2930;color:#e6e0e9}}dialog::backdrop{background:#0008}h2{font-size:20px;margin:0 0 12px}button{font:inherit;color:inherit;display:block;width:100%;min-height:48px;text-align:start;border:0;border-radius:12px;background:#8883;margin:6px 0;padding:10px 14px}p{opacity:.75}#c{background:none;text-align:center}</style><dialog><h2></h2><p>Procurando…</p><div></div><button id="c">Cancelar</button></dialog>';
        var d = root.querySelector('dialog'), box = root.querySelector('div'), p = root.querySelector('p');
        root.querySelector('h2').textContent = title;
        function end(fn, v) { if (over) return; over = true; if (stop) stop(); d.close(); host.remove(); fn(v); }
        root.querySelector('#c').onclick = function () { end(no, dom('NotFoundError', 'Nenhum aparelho escolhido')); };
        d.addEventListener('cancel', function (e) { e.preventDefault(); root.querySelector('#c').click(); });
        document.documentElement.appendChild(host); d.showModal();
        Promise.resolve(start(function (key, label, value) {
          if (seen[key]) { seen[key].textContent = label; return; }
          var b = seen[key] = document.createElement('button'); b.textContent = label; b.onclick = function () { end(ok, value); }; box.appendChild(b); p.remove();
        }, function () { p.textContent = 'Nada encontrado.'; })).then(function (s) { stop = s || null; if (over && stop) stop(); }, function (e) { end(no, e); });
      });
    }
    function hex(n) { return ('0000' + (n || 0).toString(16)).slice(-4); }

    if (!('serial' in nav)) {
      var ports = {};
      var portOf = function (x) {
        if (ports[x.name]) return ports[x.name];
        var t = new EventTarget(), ch = null, port = ports[x.name] = { readable: null, writable: null, addEventListener: t.addEventListener.bind(t), removeEventListener: t.removeEventListener.bind(t), getInfo: function () { return { usbVendorId: x.vendorId, usbProductId: x.productId }; } };
        port.open = function (o) {
          if (ch) return Promise.reject(dom('InvalidStateError', 'A porta já está aberta'));
          o = o || {};
          if (!(o.baudRate > 0)) return Promise.reject(new TypeError('baudRate é obrigatório'));
          return ext.serial.open(x.name, { baudRate: o.baudRate, dataBits: o.dataBits || 8, stopBits: o.stopBits || 1, parity: o.parity || 'none' }).then(function (c) {
            ch = c;
            var ctl = null, lost = false;
            port.readable = new ReadableStream({ start: function (k) { ctl = k; } });
            port.writable = new WritableStream({ write: function (b) { return c.write(b); } });
            c.on('data', function (b) { try { ctl.enqueue(b); } catch (_) {} });
            c.on('close', function () { if (ch !== c) return; lost = true; ch = null; try { ctl.error(dom('NetworkError', 'O aparelho foi desligado')); } catch (_) {} port.readable = port.writable = null; t.dispatchEvent(new Event('disconnect')); });
            port.close = function () { if (lost || ch !== c) return Promise.resolve(); ch = null; try { ctl.close(); } catch (_) {} port.readable = port.writable = null; return c.close(); };
            port.setSignals = function (s) { return c.setSignals({ dtr: s.dataTerminalReady, rts: s.requestToSend }); };
          }).catch(standard);
        };
        port.close = function () { return Promise.reject(dom('InvalidStateError', 'A porta não está aberta')); };
        port.forget = function () { delete ports[x.name]; return Promise.resolve(); };
        return port;
      };
      def(nav, 'serial', {
        addEventListener: function () {}, removeEventListener: function () {},
        getPorts: function () { return Promise.resolve(Object.keys(ports).map(function (k) { return ports[k]; })); },
        requestPort: function (o) {
          var f = o && o.filters || [];
          return choose('Escolha a porta serial', function (add, none) {
            var timer, look = function () {
              return ext.serial.list().then(function (l) {
                l = l.filter(function (x) { return !f.length || f.some(function (y) { return (y.usbVendorId === undefined || y.usbVendorId === x.vendorId) && (y.usbProductId === undefined || y.usbProductId === x.productId); }); });
                l.forEach(function (x) { add(x.name, (x.product || x.serialDriver || 'Serial USB') + ' (' + hex(x.vendorId) + ':' + hex(x.productId) + ')', x); });
                if (!l.length) none();
              });
            };
            return look().then(function () { timer = setInterval(function () { look().catch(function () {}); }, 1500); return function () { clearInterval(timer); }; });
          }).then(portOf);
        }
      });
    }

    if (!('bluetooth' in nav)) {
      var uuid = function (u) { if (typeof u === 'number') return ('00000000' + u.toString(16)).slice(-8) + '-0000-1000-8000-00805f9b34fb'; u = String(u).toLowerCase(); u = NAMES[u] || u; return /^[0-9a-f]{4}$/.test(u) ? '0000' + u + '-0000-1000-8000-00805f9b34fb' : u; };
      var NAMES = { battery_service: '180f', heart_rate: '180d', device_information: '180a', generic_access: '1800', environmental_sensing: '181a', cycling_power: '1818', cycling_speed_and_cadence: '1816', fitness_machine: '1826', health_thermometer: '1809', blood_pressure: '1810', human_interface_device: '1812',
        battery_level: '2a19', heart_rate_measurement: '2a37', body_sensor_location: '2a38', manufacturer_name_string: '2a29', model_number_string: '2a24', serial_number_string: '2a25', firmware_revision_string: '2a26', temperature: '2a6e', humidity: '2a6f', temperature_measurement: '2a1c', blood_pressure_measurement: '2a35' };
      var deviceOf = function (x) {
        var t = new EventTarget(), conn = null, dev = { id: x.address, name: x.name || null, addEventListener: t.addEventListener.bind(t), removeEventListener: t.removeEventListener.bind(t), ongattserverdisconnected: null };
        var need = function () { if (!conn) throw dom('NetworkError', 'O aparelho está desconectado'); return conn; };
        var characteristic = function (svc, c) {
          var e = new EventTarget(), props = c.properties || [], has = function (n) { return props.indexOf(n) >= 0; }, on = false;
          var ch = { uuid: uuid(c.uuid), service: svc, value: null, oncharacteristicvaluechanged: null, addEventListener: e.addEventListener.bind(e), removeEventListener: e.removeEventListener.bind(e),
            properties: { read: has('read'), write: has('write'), writeWithoutResponse: has('writeWithoutResponse'), notify: has('notify'), indicate: has('indicate') } };
          var got = function (b) { ch.value = new DataView(b.buffer, b.byteOffset, b.byteLength); var ev = new Event('characteristicvaluechanged'); Object.defineProperty(ev, 'target', { value: ch }); if (ch.oncharacteristicvaluechanged) ch.oncharacteristicvaluechanged(ev); e.dispatchEvent(ev); };
          ch.readValue = function () { return Promise.resolve().then(function () { return need().read(svc.uuid, ch.uuid); }).then(function (b) { got(b); return ch.value; }).catch(standard2); };
          var w = function (r) { return function (v) { return Promise.resolve().then(function () { return need().write(svc.uuid, ch.uuid, v instanceof DataView ? new Uint8Array(v.buffer, v.byteOffset, v.byteLength) : v, { withResponse: r }); }).then(function () {}).catch(standard2); }; };
          ch.writeValue = ch.writeValueWithResponse = w(true); ch.writeValueWithoutResponse = w(false);
          ch.startNotifications = function () { return Promise.resolve().then(function () { return on || need().subscribe(svc.uuid, ch.uuid, got); }).then(function () { on = true; return ch; }).catch(standard2); };
          ch.stopNotifications = function () { return Promise.resolve().then(function () { on = false; return need().unsubscribe(svc.uuid, ch.uuid); }).then(function () { return ch; }).catch(standard2); };
          return ch;
        };
        var service = function (s) {
          var svc = { uuid: uuid(s.uuid), device: dev, isPrimary: true };
          svc.getCharacteristics = function (u) { var l = s.characteristics.filter(function (c) { return u === undefined || uuid(c.uuid) === uuid(u); }).map(function (c) { return characteristic(svc, c); }); return l.length ? Promise.resolve(l) : Promise.reject(dom('NotFoundError', 'Característica não encontrada')); };
          svc.getCharacteristic = function (u) { return svc.getCharacteristics(u).then(function (l) { return l[0]; }); };
          return svc;
        };
        dev.gatt = { device: dev, get connected() { return !!conn; },
          connect: function () {
            if (conn) return Promise.resolve(dev.gatt);
            return ext.bluetooth.connect(x.address).then(function (c) { conn = c; c.on('disconnect', function () { if (conn !== c) return; conn = null; var ev = new Event('gattserverdisconnected'); Object.defineProperty(ev, 'target', { value: dev }); if (dev.ongattserverdisconnected) dev.ongattserverdisconnected(ev); t.dispatchEvent(ev); }); return dev.gatt; }).catch(standard);
          },
          disconnect: function () { var c = conn; conn = null; if (c) c.disconnect().catch(function () {}); },
          getPrimaryServices: function (u) { return Promise.resolve().then(function () { var l = need().services.filter(function (s) { return u === undefined || uuid(s.uuid) === uuid(u); }).map(service); if (!l.length) throw dom('NotFoundError', 'Serviço não encontrado'); return l; }); },
          getPrimaryService: function (u) { return dev.gatt.getPrimaryServices(u).then(function (l) { return l[0]; }); } };
        return dev;
      };
      var standard2 = function (e) { if (e instanceof DOMException) throw e; return standard(e); };
      def(nav, 'bluetooth', {
        getAvailability: function () { return ext.bluetooth.status().then(function (s) { return !!(s.supported !== false && s.enabled !== false); }, function () { return false; }); },
        requestDevice: function (o) {
          o = o || {};
          var f = o.filters || [];
          if (!f.length && !o.acceptAllDevices) return Promise.reject(new TypeError('Informe filters ou acceptAllDevices'));
          // um serviço só: o rádio filtra; vários: filtra aqui o que for possível (nome) e mostra o resto
          var svcs = []; f.forEach(function (y) { (y.services || []).forEach(function (s) { svcs.push(uuid(s)); }); });
          return choose('Escolha o aparelho Bluetooth', function (add, none) {
            var n = 0;
            return ext.bluetooth.scan({ mode: 'le', service: f.length === 1 && svcs.length === 1 ? svcs[0] : undefined, timeout: 30000 }, function (x) {
              if (f.length && !f.some(function (y) { return (y.name === undefined || y.name === x.name) && (y.namePrefix === undefined || (x.name || '').indexOf(y.namePrefix) === 0); })) return;
              n++; add(x.address, (x.name || 'Sem nome') + ' · ' + x.address, x);
            }).then(function (s) { s.done.then(function () { if (!n) none(); }, function () {}); return function () { s.stop(); }; });
          }).then(deviceOf).catch(standard2);
        }
      });
    }
  });

