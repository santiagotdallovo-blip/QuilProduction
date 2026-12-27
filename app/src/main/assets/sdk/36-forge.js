  // ============================================================ Oficina: linguagens e motores feitos por apps (4.12.0)

  ext.forge = (function () {
    /** {languages: [{id, name, version, extensions, app, from}], engines: [{id, name, version, handles, app, from}], pinned: [...]}. */
    function list() { return call('forge.list'); }

    /**
     * Compila no processo isolado -> {ok, js, wasm, html, map, diagnostics: [{line, col, message, severity, path}]}.
     * o: {language: 'sol' (de um app instalado; from se houver mais de um) | compiler: 'lingua/compilador.js' (deste app) | code: 'function compile(input) {...}',
     *     source, path, files: {caminho: texto}, options, timeout}. Erro de sintaxe do programa NÃO rejeita: vem em diagnostics com ok false.
     */
    function compile(o) { return call('forge.compile', o); }

    /**
     * Liga um motor a um projeto. O motor é um módulo ES que exporta `create(host)` e devolve só o que souber fazer:
     *   {load(projeto), frame(dt, t), resize(largura, altura, dpr), event(e), save() -> estado, restore(estado), stop()}
     * host = {canvas, project, size: {width, height, dpr}, clock: {now(), fixed}, audio() -> AudioContext, files: url(caminho), emit(nome, dados), quality}
     * o: {id | module (URL ou objeto com create), version, from, update, canvas (um <canvas>, ou outro elemento para poder trocar de motor), project, fps, state, input: true}
     * -> {engine, version, instance, on(nome, fn), start(), pause(), step(dt), save(), stop()}
     */
    function engine(o) {
      o = typeof o === 'string' ? { id: o } : (o || {});
      var got = o.module && typeof o.module === 'object' ? Promise.resolve({ mod: o.module, info: { id: o.id || 'local', version: '0', path: null } })
        : o.module ? import(new URL(o.module, location.href).href).then(function (m) { return { mod: m, info: { id: o.id || o.module, version: '0', path: null } }; })
          : call('forge.engine', { id: o.id, version: o.version, from: o.from, update: !!o.update }).then(function (info) {
            return import(location.origin + '/_quil/data/' + info.path.split('/').map(encodeURIComponent).join('/')).then(function (m) { return { mod: m, info: info }; });
          });
      return got.then(function (g) {
        var create = g.mod.create || (g.mod.default && (g.mod.default.create || g.mod.default));
        if (typeof create !== 'function') throw QuilError('bad_engine', 'O motor «' + g.info.id + '» não exporta create(host)');
        var box = o.canvas && o.canvas.tagName !== 'CANVAS' ? o.canvas : null, canvas = box ? document.createElement('canvas') : o.canvas || null, subs = {}, raf = 0, last = 0, time = 0, inst = null, dead = false, audio = null, stops = [];
        // um elemento comum como palco: cada motor recebe um canvas novo (um canvas que já desenhou em 2D não aceita WebGL)
        if (box) { canvas.style.cssText = 'display:block;width:100%;height:100%;touch-action:none'; box.append(canvas); stops.push(function () { canvas.remove(); }); }
        var size = { width: 0, height: 0, dpr: 1 };
        function emit(name, data) { (subs[name] || []).slice().forEach(function (fn) { fn(data); }); }
        function fail(e) { pause(); emit('error', e); if (!(subs.error || []).length) { setTimeout(function () { throw e; }); } }
        function measure() {
          if (!canvas || !canvas.getBoundingClientRect) return;
          var r = canvas.getBoundingClientRect(), d = Math.min(window.devicePixelRatio || 1, o.pixelRatio || 2);
          size.width = Math.max(1, Math.round(r.width || canvas.width)); size.height = Math.max(1, Math.round(r.height || canvas.height)); size.dpr = d;
          var w = Math.round(size.width * d), h = Math.round(size.height * d);
          if (canvas.width !== w || canvas.height !== h) { canvas.width = w; canvas.height = h; }
        }
        function step(dt) { time += dt; try { if (inst.frame) inst.frame(dt, time); } catch (e) { fail(e); } }
        function loop(now) {
          if (!raf) return;
          raf = requestAnimationFrame(loop);
          var min = o.fps ? 1000 / o.fps - 1 : 0;
          if (last && now - last < min) return;
          // aba escondida ou engasgo: nunca entrega um salto enorme de tempo
          var dt = last ? Math.min(0.1, (now - last) / 1000) : 1 / 60; last = now; step(dt);
        }
        function start() { if (!dead && !raf) { last = 0; raf = requestAnimationFrame(loop); } }
        function pause() { cancelAnimationFrame(raf); raf = 0; }
        var host = {
          canvas: canvas, project: o.project, size: size, clock: { now: function () { return time; }, fixed: 1 / 60 }, emit: emit, quality: o.quality || 'medium',
          audio: function () { if (!audio) audio = new AudioContext(); return audio; },
          files: function (path) { return g.info.path ? location.origin + '/_quil/data/' + g.info.path.replace(/[^/]*$/, '') + path : new URL(path, location.href).href; }
        };
        function clean() { dead = true; pause(); stops.splice(0).forEach(function (f) { f(); }); return audio ? audio.close() : null; }
        measure();
        return Promise.resolve().then(function () { return create(host); }).then(function (made) {
          inst = made || {};
          return Promise.resolve(inst.load ? inst.load(o.project) : null).then(function () { return o.state != null && inst.restore ? inst.restore(o.state) : null; });
        }).then(function () {
          if (inst.resize) inst.resize(size.width, size.height, size.dpr);
          if (canvas && typeof ResizeObserver !== 'undefined') {
            var ro = new ResizeObserver(function () { measure(); if (inst.resize) try { inst.resize(size.width, size.height, size.dpr); } catch (e) { fail(e); } });
            ro.observe(canvas); stops.push(function () { ro.disconnect(); });
          }
          if (canvas && inst.event && o.input !== false) {
            ['pointerdown', 'pointermove', 'pointerup', 'pointercancel', 'wheel'].forEach(function (n) {
              var fn = function (e) { var r = canvas.getBoundingClientRect(); inst.event({ type: n, x: e.clientX - r.left, y: e.clientY - r.top, id: e.pointerId, buttons: e.buttons, delta: e.deltaY, pressure: e.pressure }); };
              canvas.addEventListener(n, fn, { passive: true }); stops.push(function () { canvas.removeEventListener(n, fn); });
            });
            ['keydown', 'keyup'].forEach(function (n) { var fn = function (e) { inst.event({ type: n, key: e.key, code: e.code, repeat: e.repeat }); }; addEventListener(n, fn); stops.push(function () { removeEventListener(n, fn); }); });
          }
          return {
            engine: g.info.id, version: g.info.version, info: g.info, instance: inst,
            on: function (n, fn) { (subs[n] = subs[n] || []).push(fn); return function () { subs[n] = subs[n].filter(function (x) { return x !== fn; }); }; },
            start: start, pause: pause, step: step,
            save: function () { return Promise.resolve(inst.save ? inst.save() : null); },
            stop: function () { if (dead) return Promise.resolve(); dead = true; pause(); return Promise.resolve(inst.stop ? inst.stop() : null).then(clean); }
          };
        }).catch(function (e) { clean(); throw e; }); // o motor que não abriu não deixa canvas, som nem escuta para trás
      });
    }

    return { list: list, compile: compile, engine: engine, /** Tira o motor fixado deste projeto. */ removeEngine: function (id) { return call('forge.removeEngine', { id: id }).then(function (r) { return r.removed; }); } };
  })();
