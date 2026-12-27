// A ponte do SDK no GeckoView: o mesmo `__quilNative` que o WebView oferece, por um WebSocket que só esta página consegue abrir (runtime/gecko/GeckoGate.kt).
(function () {
  'use strict';
  if (window.__quilNative) return;
  var Socket = window.WebSocket, ws = null, queue = [], top = window.top === window, stringify = JSON.stringify, parse = JSON.parse;
  var port = { onmessage: null, postMessage: function (m) { if (ws && ws.readyState === 1) ws.send(m); else { queue.push(m); open(); } } };
  function own(m) { port.postMessage(stringify(m)); }
  function open() {
    if (ws && ws.readyState < 2) return;
    ws = new Socket('ws://' + location.host + '/_quil/ponte?' + (top ? 't' : 'q')); ws.binaryType = 'arraybuffer';
    ws.onopen = function () { var q = queue; queue = []; q.forEach(function (m) { ws.send(m); }); };
    ws.onmessage = function (e) {
      if (typeof e.data === 'string' && e.data.lastIndexOf('{"__quil":', 0) === 0) return run(parse(e.data));
      if (port.onmessage) port.onmessage(e);
    };
  }
  // pedidos do próprio Quil à página (cor de fundo, testes)
  function run(m) {
    var r; try { r = (0, eval)(m.js); } catch (e) { r = undefined; }
    Promise.resolve(r).then(function (v) { var t; try { t = stringify(v); } catch (e) { /* circular */ } own({ __quil: 'r', id: m.id, v: t === undefined ? 'null' : t }); }, function () { own({ __quil: 'r', id: m.id, v: 'null' }); });
  }
  Object.defineProperty(window, '__quilNative', { value: port });
  // a largura do aparelho que o Quil põe por padrão sai assim que a página mostra a dela
  document.addEventListener('DOMContentLoaded', function () { var m = document.querySelector('meta[data-quil]'); if (m && document.querySelectorAll('meta[name=viewport i]').length > 1) m.remove(); });
  if (top) open();
  // o GeckoView não entrega o console ao app: a página manda (Feedback e Erros e o depurador leem daqui)
  ['log', 'info', 'debug', 'warn', 'error'].forEach(function (l) {
    var real = console[l];
    console[l] = function () {
      try {
        var t = Array.prototype.map.call(arguments, function (a) { if (typeof a === 'string') return a; if (a instanceof Error) return String(a.stack || a); try { return stringify(a); } catch (_) { return String(a); } }).join(' ');
        var at = (new Error().stack || '').split('\n')[1] || '', p = /(\/[^\s@]*):(\d+):\d+$/.exec(at.replace(/^.*@/, '').replace(location.origin, ''));
        own({ __quil: 'c', l: l, t: t.slice(0, 20000), f: p ? p[1] : '', n: p ? +p[2] : 0 });
      } catch (_) { /* nunca atrapalha o console da página */ }
      return real.apply(console, arguments);
    };
  });
  addEventListener('error', function (e) { if (e.message) own({ __quil: 'c', l: 'error', t: 'Uncaught ' + e.message, f: String(e.filename || '').replace(location.origin, ''), n: e.lineno || 0 }); });
})();
