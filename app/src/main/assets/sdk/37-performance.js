  // ============================================================ Desempenho: o perfil escolhido para este app, valendo de verdade (4.13.0)
  // Três ajustes que qualquer página respeita sem saber: o ritmo do requestAnimationFrame, o devicePixelRatio (resolução do desenho) e o
  // hardwareConcurrency (threads). O que roda dentro de um Worker com o próprio laço de desenho não passa por aqui: use Quil.performance.onChange.
  (function () {
    var nativeRaf = window.requestAnimationFrame, nativeCancel = window.cancelAnimationFrame;
    if (!nativeRaf) return;
    var raf = nativeRaf.bind(window), caf = nativeCancel.bind(window);
    var plan = (window.__quilApp && window.__quilApp.perf) || { mode: 'automatico', fps: null, scale: 1, threads: 0, limited: false, reasons: [] };
    var fns = new Set(), meter = { every: 0, all: false }, last = null, FIRST = 1e9;

    // ---------------------------------------------------------- ritmo
    var queue = new Map(), running = null, seq = 0, asked = 0, clock = 0;
    var step = function () { return plan.fps ? 1000 / plan.fps : 0; };
    function frame(ts) {
      asked = 0;
      var each = step();
      if (each) {
        // 2 ms de tolerância: o relógio da tela oscila, e pular um quadro por isso derrubaria o ritmo pela metade
        if (ts - clock < each - 2) { asked = raf(frame); return; }
        clock = ts - clock > each * 2 ? ts : clock + each;
      }
      running = queue; queue = new Map();
      mark(ts);
      running.forEach(function (fn) {
        try { fn(ts); } catch (e) { if (window.reportError) window.reportError(e); else setTimeout(function () { throw e; }); }
      });
      running = null;
      if (queue.size && !asked) asked = raf(frame);
    }
    function request(fn) {
      if (typeof fn !== 'function') return raf(fn); // o erro que o navegador daria
      if (!plan.fps && !meter.every && !queue.size) return raf(fn);
      if (!wanted) wanted = running ? shown : performance.now(); // pedido de dentro do próprio quadro: a corrente não parou
      var id = FIRST + ++seq;
      queue.set(id, fn);
      if (!asked) asked = raf(frame);
      return id;
    }
    function cancel(id) {
      if (!(id > FIRST)) { caf(id); return; }
      queue.delete(id);
      if (running) running.delete(id);
    }
    try {
      window.requestAnimationFrame = request; window.cancelAnimationFrame = cancel;
      if (window.webkitRequestAnimationFrame) { window.webkitRequestAnimationFrame = request; window.webkitCancelAnimationFrame = cancel; }
    } catch (_) {}

    // ---------------------------------------------------------- resolução e threads
    var ratio = Object.getOwnPropertyDescriptor(window, 'devicePixelRatio');
    if (ratio && ratio.get && ratio.configurable) Object.defineProperty(window, 'devicePixelRatio', {
      configurable: true, enumerable: true, get: function () { return ratio.get.call(window) * (plan.scale || 1); },
      set: function (v) { if (ratio.set) ratio.set.call(window, v); }
    });
    var cores = Object.getOwnPropertyDescriptor(Navigator.prototype, 'hardwareConcurrency');
    if (cores && cores.get && cores.configurable) Object.defineProperty(Navigator.prototype, 'hardwareConcurrency', {
      configurable: true, enumerable: true, get: function () { var n = cores.get.call(this); return plan.limited && plan.threads ? Math.min(n, plan.threads) : n; }
    });

    // ---------------------------------------------------------- medição (só quando o Quil pede)
    var gaps = [], shown = 0, wanted = 0, screen = 0, screenLast = 0, screenGaps = [], inputs = [], long = 0, timer = 0, watching = [], canvas = null, glName = '', named = '';
    function mark(ts) {
      // só é um quadro lento se o app já tinha pedido o próximo: uma pausa do próprio app não é engasgo
      if (meter.every && shown && ts > shown && wanted - shown < 100 && gaps.length < 4000) gaps.push(ts - shown);
      if (ts !== shown) { shown = ts; wanted = 0; }
    }
    function screenTick(ts) { if (screenLast && screenGaps.length < 4000) screenGaps.push(ts - screenLast); screenLast = ts; screen = raf(screenTick); }
    function at(sorted, p) { return sorted[Math.min(sorted.length - 1, Math.max(0, Math.ceil(sorted.length * p) - 1))]; }
    var getContext = HTMLCanvasElement.prototype.getContext;
    HTMLCanvasElement.prototype.getContext = function (type) {
      var c = getContext.apply(this, arguments);
      if (c && type !== 'bitmaprenderer') { glName = ''; canvas = { type: String(type).slice(0, 20), ref: window.WeakRef ? new WeakRef(c) : null }; }
      return c;
    };
    function drawing() {
      if (named) return named;
      if (!canvas || glName) return glName;
      var c = canvas.ref && canvas.ref.deref(), name = '';
      try { if (c && /webgl/.test(canvas.type)) { var x = c.getExtension('WEBGL_debug_renderer_info'); name = c.getParameter(x ? x.UNMASKED_RENDERER_WEBGL : c.RENDERER) || ''; } } catch (_) {}
      return (glName = canvas.type + (name ? ' · ' + name : ''));
    }
    function digest() {
      var began = performance.now(), app = gaps.length > 0, g = (app ? gaps : screenGaps).sort(function (a, b) { return a - b; }), sum = 0, janks = 0;
      gaps = []; screenGaps = [];
      for (var i = 0; i < g.length; i++) sum += g[i];
      var mid = g.length ? at(g, 0.5) : 0;
      for (i = g.length - 1; i >= 0 && g[i] > Math.max(mid * 2 - 2, 25); i--) janks++;
      var r = { frames: g.length, fps: sum ? g.length * 1000 / sum : 0, p50: mid, p95: g.length ? at(g, 0.95) : 0, p99: g.length ? at(g, 0.99) : 0, worst: g.length ? g[g.length - 1] : 0, janks: janks, animates: app, gl: drawing() };
      if (inputs.length) { var d = inputs.sort(function (a, b) { return a - b; }); r.inputs = d.length; r.inputP50 = at(d, 0.5); r.inputP95 = at(d, 0.95); inputs = []; }
      if (meter.all) { r.longTasks = long; long = 0; r.gaps = g.slice(0, 600).map(function (x) { return Math.round(x * 10) / 10; }); }
      if (performance.memory) r.heapMb = performance.memory.usedJSHeapSize / 1048576;
      r.cost = performance.now() - began;
      return r;
    }
    function report() {
      if (document.hidden) { gaps = []; screenGaps = []; screenLast = 0; return; }
      var r = digest();
      if (window !== window.top && !r.animates) return; // um quadro parado dentro da página não fala por ela
      last = Object.assign({}, r); delete last.gaps; delete last.cost;
      call('performance.report', r).catch(function () {});
    }
    function observe(type, options, each) {
      try { var o = new PerformanceObserver(function (l) { l.getEntries().forEach(each); }); options.type = type; o.observe(options); watching.push(o); } catch (_) {}
    }
    function setMeter(m) {
      if (m.every === meter.every && m.all === meter.all) return;
      meter = m; clearInterval(timer); timer = 0; if (screen) caf(screen); screen = 0; screenLast = 0;
      watching.forEach(function (o) { o.disconnect(); }); watching = []; gaps = []; screenGaps = []; inputs = []; long = 0; shown = 0;
      if (!m.every) return;
      timer = setInterval(report, m.every);
      if (m.all) {
        if (window === window.top) screen = raf(screenTick);
        observe('event', { durationThreshold: 16 }, function (e) { if (e.interactionId !== 0 && inputs.length < 500) inputs.push(e.duration); });
        observe('longtask', {}, function () { long++; });
      }
    }
    function setPlan(p) {
      var was = plan; plan = p; clock = 0;
      if (was.scale !== p.scale) window.dispatchEvent(new Event('resize')); // quem calcula a tela pelo devicePixelRatio refaz a conta aqui
      fns.forEach(function (f) { try { f(p); } catch (e) { console.error(e); } });
    }
    function watch(tries) {
      call('performance.watch', {}).then(function (r) {
        listen(r.sid, function (ev, d) { if (ev === 'performance.plan') setPlan(d); else if (ev === 'performance.meter') setMeter(d); });
        if (JSON.stringify(r.plan) !== JSON.stringify(plan)) setPlan(r.plan);
        setMeter(r.meter);
      }).catch(function () { if (tries > 0) setTimeout(watch, 1500, tries - 1); });
    }
    if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', function () { watch(3); }, { once: true }); else watch(3);

    ext.performance = {
      /** O que vale agora: {mode, fps (null = o da tela), scale, threads, reduced: 0..3, reasons, locked}. `locked` = escolhido pela pessoa. */
      current: function () { return Object.assign({}, plan); },
      /** Avisa quando o perfil muda (a pessoa trocou, ou o aparelho esquentou). Devolve a função que para de avisar. */
      onChange: function (fn) { fns.add(fn); return function () { fns.delete(fn); }; },
      /** A última medição, se o Quil está medindo: {fps, p50, p95, p99, worst, janks, frames, animates, ...}; senão null. */
      stats: function () { return last && Object.assign({}, last); },
      /** Diz ao medidor quem desenha de verdade, quando não é a página (um emulador, um motor nativo). '' volta ao automático. */
      renderer: function (name) { named = String(name || '').slice(0, 120); }
    };
  })();
