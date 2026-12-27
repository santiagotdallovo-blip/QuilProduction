  // ============================================================ sites antigos (V5 item 10)
  // window.__quilApp vem do Quil antes deste arquivo: {legacy, runtimes}. Um app novo não passa por aqui.
  //  - runtime "ruffle" declarado: <object>/<embed> de Flash tocam no Ruffle.
  //  - legacy (manifesto `legacy: true`, ou site antigo sem manifesto): devolve APIs que os navegadores removeram.

  optional('APIs de sites antigos', function () {
    var app = window.__quilApp || {};
    var hasRuffle = (app.runtimes || []).indexOf('ruffle') >= 0;

    if (hasRuffle) {
      var P = window.RufflePlayer = window.RufflePlayer || {};
      P.config = Object.assign({ polyfills: true, autoplay: 'on', unmuteOverlay: 'hidden', splashScreen: false, letterbox: 'on', warnOnUnsupportedContent: false, publicPath: '/_quil/runtime/ruffle/' }, P.config);
      var asked = false;
      var load = function () {
        if (asked || !document.head) return;
        asked = true;
        var s = document.createElement('script');
        s.src = '/_quil/runtime/ruffle/ruffle.js';
        document.head.appendChild(s);
      };
      // scripts como swfobject perguntam pelo plugin antes de criar o <object>
      if (app.legacy) load();
      if (!asked) new MutationObserver(function (_, o) {
        if (app.legacy || document.querySelector('object,embed,[src$=".swf" i]')) { load(); if (asked) o.disconnect(); }
      }).observe(document, { childList: true, subtree: true });
    }

    if (!app.legacy) return;
    var def = function (o, k, v) { if (o && !(k in o)) try { Object.defineProperty(o, k, { value: v, configurable: true, writable: true }); } catch (_) {} };

    // ---- Internet Explorer
    def(EventTarget.prototype, 'attachEvent', function (n, fn) { var t = this; fn.__quilIE = fn.__quilIE || function (e) { return fn.call(t, e); }; this.addEventListener(String(n).replace(/^on/, ''), fn.__quilIE); return true; });
    def(EventTarget.prototype, 'detachEvent', function (n, fn) { if (fn.__quilIE) this.removeEventListener(String(n).replace(/^on/, ''), fn.__quilIE); });
    def(Element.prototype, 'removeNode', function (deep) { if (!deep) while (this.firstChild) this.parentNode.insertBefore(this.firstChild, this); this.remove(); return this; });
    def(Element.prototype, 'createShadowRoot', function () { return this.attachShadow({ mode: 'open' }); });
    def(window, 'ActiveXObject', function (name) {
      if (/XMLHTTP/i.test(name)) return new XMLHttpRequest();
      if (/DOMDocument|XMLDOM/i.test(name)) {
        var d = { async: true, parseError: { errorCode: 0 }, loadXML: function (t) { var x = new DOMParser().parseFromString(t, 'text/xml'); d.documentElement = x.documentElement; d.xml = t; d.document = x; return !x.querySelector('parsererror'); },
          load: function (u) { var r = new XMLHttpRequest(); r.open('GET', u, false); r.send(); return d.loadXML(r.responseText); },
          getElementsByTagName: function (n) { return d.document.getElementsByTagName(n); } };
        return d;
      }
      throw new Error('ActiveX não existe no Android: ' + name);
    });

    // ---- prefixos e APIs retiradas do Chrome
    ['requestAnimationFrame', 'cancelAnimationFrame', 'URL', 'AudioContext', 'IndexedDB', 'SpeechRecognition'].forEach(function (n) {
      var std = n === 'IndexedDB' ? 'indexedDB' : n;
      if (window[std]) ['webkit', 'moz', 'ms', 'o'].forEach(function (p) { def(window, p + n.charAt(0).toUpperCase() + n.slice(1), typeof window[std] === 'function' && /^[a-z]/.test(std) && std !== 'indexedDB' ? window[std].bind(window) : window[std]); });
    });
    if (navigator.mediaDevices) {
      var gum = function (c, ok, no) { navigator.mediaDevices.getUserMedia(c).then(ok, no); };
      ['getUserMedia', 'webkitGetUserMedia', 'mozGetUserMedia'].forEach(function (n) { def(navigator, n, gum); });
    }
    def(window, 'applicationCache', Object.assign(new EventTarget(), { status: 0, UNCACHED: 0, IDLE: 1, CHECKING: 2, DOWNLOADING: 3, UPDATEREADY: 4, OBSOLETE: 5, update: function () {}, swapCache: function () {}, abort: function () {} }));
    def(window, 'external', {}); def(window.external, 'AddFavorite', function () {});
    var getContext = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (type, o) { return getContext.call(this, /^(webkit-3d|moz-webgl|experimental-webgl|3d)$/.test(type) ? 'webgl' : type, o); };

    // eventos de mutação (retirados no Chrome 127)
    var add = EventTarget.prototype.addEventListener;
    var KIND = { DOMNodeInserted: 'addedNodes', DOMNodeRemoved: 'removedNodes', DOMSubtreeModified: '', DOMCharacterDataModified: '', DOMAttrModified: '' };
    EventTarget.prototype.addEventListener = function (type, fn, o) {
      if (type in KIND && (this === window || this instanceof Node)) {
        var target = this === window ? document : this, seen = target.__quilMut || (target.__quilMut = {});
        if (!seen[type]) seen[type] = new MutationObserver(function (list) {
          list.forEach(function (m) {
            var nodes = KIND[type] ? Array.prototype.slice.call(m[KIND[type]]) : [m.target];
            nodes.forEach(function (n) { var e = new Event(type, { bubbles: false }); Object.defineProperty(e, 'target', { value: n }); Object.defineProperty(e, 'relatedNode', { value: m.target }); target.dispatchEvent(e); });
          });
        });
        seen[type].observe(target, type === 'DOMAttrModified' ? { attributes: true, subtree: true } : type === 'DOMCharacterDataModified' ? { characterData: true, subtree: true }
          : { childList: true, subtree: true, attributes: type === 'DOMSubtreeModified', characterData: type === 'DOMSubtreeModified' });
        return add.call(target, type, fn, o);
      }
      return add.call(this, type, fn, o);
    };

    // ---- WebSQL (retirado no Chrome 124) sobre o SQLite do Quil
    def(window, 'openDatabase', function (name, version, display, size, created) {
      var opened = window.Quil.sql.open('websql-' + String(name).toLowerCase().replace(/[^a-z0-9_-]+/g, '-').slice(0, 40));
      var queue = opened.then(function (db) { return db.get('PRAGMA user_version'); });
      var handle = { version: String(version || '') };
      var err = function (e, code) { return { code: code || 5, message: (e && e.message) || String(e) }; };
      function transaction(readOnly) {
        return function (body, onError, onDone) {
          queue = queue.catch(function () {}).then(function () { return opened; }).then(function (db) {
            var pend = [], failure = null;
            var tx = { executeSql: function (q, args, ok, no) { pend.push([String(q), Array.prototype.slice.call(args || []), ok, no]); } };
            // cada instrução vai ao SQLite na ordem; uma falha não tratada desfaz tudo
            var opening = readOnly ? Promise.resolve() : db.begin();
            function step() {
              if (failure || !pend.length) return Promise.resolve();
              var s = pend.shift(), read = /^\s*(select|pragma|explain|values|with)\b/i.test(s[0]);
              return (read ? db.query(s[0], s[1]) : db.exec(s[0], s[1])).then(function (r) {
                var rows = read ? r : [];
                var res = { rowsAffected: read ? 0 : (r.changes || 0), rows: { length: rows.length, item: function (i) { return rows[i] || null; } } };
                rows.forEach(function (x, i) { res.rows[i] = x; });
                if (!read && /^\s*(insert|replace)/i.test(s[0])) res.insertId = r.lastInsertId;
                if (s[2]) s[2](tx, res);
              }, function (e) { if (!s[3] || s[3](tx, err(e)) !== false) { failure = err(e); } }).catch(function (e) { failure = err(e, 0); }).then(step);
            }
            return opening.then(function () { try { body(tx); } catch (e) { failure = err(e, 0); } return step(); }).then(function () {
              return readOnly ? null : failure ? db.rollback() : db.commit();
            }).then(function () { if (failure) { if (onError) onError(failure); } else if (onDone) onDone(); }, function (e) { if (onError) onError(err(e, 0)); });
          }, function (e) { if (onError) onError(err(e, 1)); });
        };
      }
      handle.transaction = transaction(false);
      handle.readTransaction = transaction(true);
      handle.changeVersion = function (from, to, body, no, ok) { handle.transaction(body || function () {}, no, function () { handle.version = String(to); if (ok) ok(); }); };
      if (created) setTimeout(function () { created(handle); }, 0);
      return handle;
    });

    // ---- PhoneGap/Cordova: o cordova.js não vem no pacote, e o app antigo espera o deviceready para começar
    document.addEventListener('DOMContentLoaded', function () {
      if (window.cordova || !document.querySelector('script[src*="cordova" i],script[src*="phonegap" i]')) return;
      window.cordova = window.phonegap = window.PhoneGap = { platformId: 'android', version: '0', exec: function (ok, no, service) { if (no) no('plugin ausente no Quil: ' + service); }, plugins: {}, addConstructor: function (f) { f(); } };
      window.device = { platform: 'Android', cordova: '0', model: 'Quil', version: (navigator.userAgent.match(/Android ([\d.]+)/) || [])[1] || '', uuid: '' };
      def(navigator, 'connection', { type: navigator.onLine ? 'wifi' : 'none' });
      def(navigator, 'splashscreen', { show: function () {}, hide: function () {} });
      def(navigator, 'app', { exitApp: function () { history.go(-history.length); } });
      def(navigator, 'notification', {
        alert: function (m, cb) { alert(m); if (cb) cb(); },
        confirm: function (m, cb) { var r = confirm(m) ? 1 : 2; if (cb) cb(r); },
        prompt: function (m, cb, t, b, d) { var v = prompt(m, d || ''); if (cb) cb({ buttonIndex: v === null ? 2 : 1, input1: v || '' }); },
        beep: function () {}, vibrate: function (ms) { navigator.vibrate(ms); }
      });
      setTimeout(function () { document.dispatchEvent(new Event('deviceready')); }, 0);
    });
  });

