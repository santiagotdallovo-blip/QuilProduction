  // ============================================================ zoom seletivo (V5 item 22)
  // Por padrão a página tem escala ESTÁVEL: pinçar ou tocar duas vezes na barra, nos menus, nos botões ou nos campos não muda nada.
  // O que precisa de zoom (mapa, foto, PDF, canvas, editor) pede por conta própria, só naquele elemento:
  //   <div data-quil-zoom> <img src="foto.jpg" style="width:100%"> </div>      ou      Quil.zoom.attach(elemento, {max: 6})
  // O elemento é a JANELA de visualização (corta o que passa); o conteúdo é o que amplia e se move (padrão: o primeiro filho).
  // Gestos: pinça (dois dedos, com deslocamento junto), arrastar (só ampliado), toque duplo, Ctrl+roda, teclado (+ - 0 e setas) e
  // três botões na tela (ampliar, reduzir, restaurar) para quem não consegue fazer o gesto (TalkBack, mouse, um dedo só).
  // `touch-action: none` vale SÓ no elemento: o resto do documento continua rolando e selecionando como sempre.

  var ZOOM = (function () {
    var attached = typeof WeakMap === 'function' ? new WeakMap() : null;
    var AUTO = '[data-quil-zoom]';

    function clamp(v, lo, hi) { return Math.min(hi, Math.max(lo, v)); }
    function reducedMotion() {
      try { return !!(window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches); } catch (e) { return false; }
    }
    function typing(t) {
      var n = t && t.tagName;
      return n === 'INPUT' || n === 'TEXTAREA' || n === 'SELECT' || (t && t.isContentEditable === true);
    }
    function flag(v, dflt) { return v == null || v === '' ? dflt : !(v === 'false' || v === '0' || v === 'no' || v === false); }

    function attach(el, o) {
      if (!el || el.nodeType !== 1) throw QuilError('bad_request', 'Quil.zoom.attach: passe um elemento do documento');
      var had = attached && attached.get(el);
      if (had) return had;
      o = o || {};
      var min = Math.max(1, +o.min || 1);
      var max = Math.max(min, +o.max || 8);
      var content = typeof o.content === 'string' ? el.querySelector(o.content) : (o.content || el.firstElementChild || el);
      if (!content) throw QuilError('bad_request', 'Quil.zoom.attach: o elemento não tem conteúdo para ampliar');

      var s = 1, x = 0, y = 0;
      var listeners = [];
      var subs = [];
      var pointers = {};          // id -> {x, y}
      var gesture = null;         // {d0, s0, mx0, my0, x0, y0}
      var tap = null;             // início do toque atual
      var lastTap = null;         // fim do toque anterior
      var saved = {
        touch: el.style.touchAction, pos: el.style.position, overflow: el.style.overflow, tab: el.getAttribute('tabindex'),
        role: el.getAttribute('role'), rd: el.getAttribute('aria-roledescription'), label: el.getAttribute('aria-label'),
        transform: content.style.transform, origin: content.style.transformOrigin, transition: content.style.transition, will: content.style.willChange
      };

      el.style.touchAction = 'none';
      el.style.overflow = 'hidden';
      if (typeof getComputedStyle === 'function' && getComputedStyle(el).position === 'static') el.style.position = 'relative';
      content.style.transformOrigin = '0 0';
      if (el.getAttribute('tabindex') == null) el.setAttribute('tabindex', '0');
      if (!el.getAttribute('role')) el.setAttribute('role', 'group');
      el.setAttribute('aria-roledescription', 'área com zoom');
      if (o.label && !el.getAttribute('aria-label')) el.setAttribute('aria-label', String(o.label));

      function view() { return { w: el.clientWidth, h: el.clientHeight, cw: content.offsetWidth || el.clientWidth, ch: content.offsetHeight || el.clientHeight }; }
      function bound() {
        var v = view();
        x = clamp(x, Math.min(0, v.w - v.cw * s), 0);
        y = clamp(y, Math.min(0, v.h - v.ch * s), 0);
      }
      function announce() {
        if (status) status.textContent = 'Zoom ' + Math.round(s * 100) + '%';
        var d = { scale: s, x: x, y: y };
        try { el.dispatchEvent(new CustomEvent('quil:zoom', { detail: d })); } catch (e) { /* ambiente sem CustomEvent */ }
        subs.slice().forEach(function (f) { try { f(d); } catch (e) { /* um ouvinte com defeito não derruba os outros */ } });
      }
      function paint(smooth) {
        content.style.transition = smooth && !reducedMotion() ? 'transform 160ms ease-out' : 'none';
        content.style.transform = s === 1 && x === 0 && y === 0 ? '' : 'translate(' + x + 'px,' + y + 'px) scale(' + s + ')';
        content.style.willChange = s === 1 ? '' : 'transform';
        announce();
      }
      // dá a escala `ns` mantendo o ponto (fx, fy), em coordenadas da janela, parado na tela
      function zoomAt(ns, fx, fy, smooth) {
        ns = clamp(ns, min, max);
        x = fx - (fx - x) * (ns / s);
        y = fy - (fy - y) * (ns / s);
        s = ns;
        bound();
        paint(smooth);
      }
      function local(e) { var r = el.getBoundingClientRect(); return { x: e.clientX - r.left, y: e.clientY - r.top }; }
      function centre() { var v = view(); return { x: v.w / 2, y: v.h / 2 }; }
      function inControls(t) { return !!(controls && t && controls.contains(t)); }
      function on(target, type, fn, opt) { target.addEventListener(type, fn, opt); listeners.push([target, type, fn, opt]); }

      // Hora do TOQUE, carimbada pelo navegador ao receber o evento, e não a hora em que a página o processou: com a página ocupada
      // (aparelho fraco, rolagem, coleta de lixo) os dois toques de um toque duplo chegam juntos ou atrasados, e a hora de processamento
      // estoura a janela de 350 ms mesmo com o usuário tendo tocado no ritmo certo.
      function stamp(e) { return e && e.timeStamp > 0 ? e.timeStamp : performance.now(); }
      function ids() { return Object.keys(pointers); }
      function startPinch() {
        var k = ids(), a = pointers[k[0]], b = pointers[k[1]];
        gesture = { d0: Math.max(1, Math.hypot(a.x - b.x, a.y - b.y)), s0: s, mx0: (a.x + b.x) / 2, my0: (a.y + b.y) / 2, x0: x, y0: y };
        tap = null;
      }

      on(el, 'pointerdown', function (e) {
        if (inControls(e.target) || (e.pointerType === 'mouse' && e.button !== 0)) return;
        try { el.setPointerCapture(e.pointerId); } catch (err) { /* sem captura: segue assim mesmo */ }
        pointers[e.pointerId] = local(e);
        var n = ids().length;
        if (n === 2) startPinch();
        else if (n === 1) tap = { t: stamp(e), x: pointers[e.pointerId].x, y: pointers[e.pointerId].y, moved: false };
      });
      on(el, 'pointermove', function (e) {
        var p = pointers[e.pointerId];
        if (!p) return;
        var q = local(e);
        var n = ids().length;
        if (n >= 2 && gesture) {
          pointers[e.pointerId] = q;
          var k = ids(), a = pointers[k[0]], b = pointers[k[1]];
          var ns = clamp(gesture.s0 * Math.hypot(a.x - b.x, a.y - b.y) / gesture.d0, min, max);
          var mx = (a.x + b.x) / 2, my = (a.y + b.y) / 2;
          // o ponto que estava entre os dedos no início acompanha o ponto médio de agora: pinça e arrasto ao mesmo tempo
          var r = ns / gesture.s0;
          x = mx - (gesture.mx0 - gesture.x0) * r;
          y = my - (gesture.my0 - gesture.y0) * r;
          s = ns;
          bound();
          paint(false);
          e.preventDefault();
        } else if (n === 1) {
          var dx = q.x - p.x, dy = q.y - p.y;
          pointers[e.pointerId] = q;
          if (tap && Math.hypot(q.x - tap.x, q.y - tap.y) > 10) tap.moved = true;
          if (s > 1.001) { x += dx; y += dy; bound(); paint(false); e.preventDefault(); }
        }
      });
      function release(e) {
        if (!pointers[e.pointerId]) return;
        var wasTap = tap && !tap.moved && stamp(e) - tap.t < 300 && ids().length === 1 && e.type === 'pointerup';
        var at = pointers[e.pointerId];
        delete pointers[e.pointerId];
        try { el.releasePointerCapture(e.pointerId); } catch (err) { /* já solto */ }
        gesture = null;
        if (ids().length === 2) startPinch();
        if (wasTap) {
          var now = stamp(e);
          if (lastTap && now - lastTap.t < 350 && Math.hypot(at.x - lastTap.x, at.y - lastTap.y) < 30) {
            lastTap = null;
            // toque duplo NO componente: amplia naquele ponto ou, se já está ampliado, volta ao normal
            if (s > min * 1.05) { s = min; x = 0; y = 0; paint(true); } else zoomAt(Math.min(max, Math.max(min * 2.5, 2.5)), at.x, at.y, true);
          } else lastTap = { t: now, x: at.x, y: at.y };
        }
        tap = null;
      }
      on(el, 'pointerup', release);
      on(el, 'pointercancel', release);
      on(el, 'wheel', function (e) {
        if (!(e.ctrlKey || e.metaKey || o.wheel)) return;      // roda simples continua rolando a página
        e.preventDefault();
        var p = local(e);
        zoomAt(s * Math.exp(-e.deltaY * 0.01), p.x, p.y, false);
      }, { passive: false });
      on(el, 'keydown', function (e) {
        if (e.defaultPrevented || e.altKey || e.ctrlKey || e.metaKey || typing(e.target)) return;
        var c = centre(), step = 40, used = true;
        if (e.key === '+' || e.key === '=') zoomAt(s * 1.25, c.x, c.y, true);
        else if (e.key === '-' || e.key === '_') zoomAt(s / 1.25, c.x, c.y, true);
        else if (e.key === '0') { s = min; x = 0; y = 0; paint(true); }
        else if (s > 1.001 && e.key === 'ArrowLeft') { x += step; bound(); paint(true); }
        else if (s > 1.001 && e.key === 'ArrowRight') { x -= step; bound(); paint(true); }
        else if (s > 1.001 && e.key === 'ArrowUp') { y += step; bound(); paint(true); }
        else if (s > 1.001 && e.key === 'ArrowDown') { y -= step; bound(); paint(true); }
        else used = false;
        if (used) e.preventDefault();
      });

      // botões e aviso de leitor de tela: a alternativa de um único toque aos gestos de dois dedos
      var controls = null, status = null;
      if (flag(o.controls, true) && typeof document !== 'undefined' && document.createElement) {
        controls = document.createElement('div');
        controls.setAttribute('data-quil-zoom-controls', '');
        controls.style.cssText = 'position:absolute;right:8px;bottom:8px;display:flex;gap:6px;z-index:2147483000;touch-action:manipulation';
        [['+', 'Ampliar', function () { var c = centre(); zoomAt(s * 1.5, c.x, c.y, true); }],
          ['−', 'Reduzir', function () { var c = centre(); zoomAt(s / 1.5, c.x, c.y, true); }],
          ['↺', 'Restaurar o tamanho', function () { s = min; x = 0; y = 0; paint(true); }]].forEach(function (b) {
          var btn = document.createElement('button');
          btn.type = 'button';
          btn.textContent = b[0];
          btn.setAttribute('aria-label', b[1]);
          btn.style.cssText = 'min-width:44px;min-height:44px;border:0;border-radius:22px;background:rgba(0,0,0,.6);color:#fff;font:600 20px/1 sans-serif;cursor:pointer';
          btn.addEventListener('click', function (ev) { ev.stopPropagation(); b[2](); });
          controls.appendChild(btn);
        });
        el.appendChild(controls);
      }
      if (typeof document !== 'undefined' && document.createElement) {
        status = document.createElement('div');
        status.setAttribute('role', 'status');
        status.setAttribute('aria-live', 'polite');
        status.style.cssText = 'position:absolute;width:1px;height:1px;overflow:hidden;clip:rect(0 0 0 0);white-space:nowrap';
        el.appendChild(status);
      }

      var ctrl = {
        element: el, content: content,
        get scale() { return s; }, get x() { return x; }, get y() { return y; },
        /** Dá a escala (entre min e max) mantendo o ponto {x, y} da janela parado; sem ponto, o centro. */
        zoomTo: function (scale, at) { var c = at || centre(); zoomAt(+scale, c.x, c.y, true); return ctrl; },
        /** Volta ao tamanho e à posição normais. */
        reset: function () { s = min; x = 0; y = 0; paint(true); return ctrl; },
        /** Desloca o conteúdo (px da tela); só tem efeito ampliado. */
        pan: function (dx, dy) { x += +dx || 0; y += +dy || 0; bound(); paint(true); return ctrl; },
        /** Avisa a cada mudança com {scale, x, y}; devolve a função que cancela. */
        onChange: function (fn) { subs.push(fn); return function () { subs = subs.filter(function (f) { return f !== fn; }); }; },
        /** Remove tudo o que o attach pôs no elemento. */
        detach: function () {
          listeners.forEach(function (l) { l[0].removeEventListener(l[1], l[2], l[3]); });
          listeners = []; subs = [];
          if (controls && controls.parentNode) controls.parentNode.removeChild(controls);
          if (status && status.parentNode) status.parentNode.removeChild(status);
          el.style.touchAction = saved.touch; el.style.position = saved.pos; el.style.overflow = saved.overflow;
          content.style.transform = saved.transform; content.style.transformOrigin = saved.origin;
          content.style.transition = saved.transition; content.style.willChange = saved.will;
          function restore(name, v) { if (v == null) el.removeAttribute(name); else el.setAttribute(name, v); }
          restore('tabindex', saved.tab); restore('role', saved.role); restore('aria-roledescription', saved.rd); restore('aria-label', saved.label);
          if (attached) attached.delete(el);
        }
      };
      if (attached) attached.set(el, ctrl);
      return ctrl;
    }

    // ---- o atributo data-quil-zoom (e data-quil-zoom-max / -min / -content / -controls / -label / -wheel)
    function fromAttributes(el) {
      var d = el.dataset || {};
      attach(el, {
        min: d.quilZoomMin, max: d.quilZoomMax, content: d.quilZoomContent, controls: d.quilZoomControls, label: d.quilZoomLabel,
        wheel: flag(d.quilZoomWheel, false)
      });
    }
    function scan(root) {
      if (!root || !root.querySelectorAll) return;
      if (root.matches && root.matches(AUTO)) try { fromAttributes(root); } catch (e) { /* um componente com defeito não impede os outros */ }
      var list = root.querySelectorAll(AUTO);
      for (var i = 0; i < list.length; i++) try { fromAttributes(list[i]); } catch (e) { /* idem */ }
    }
    if (typeof document !== 'undefined' && document.addEventListener) {
      var start = function () {
        scan(document);
        if (typeof MutationObserver === 'function' && document.documentElement) {
          new MutationObserver(function (muts) {
            for (var i = 0; i < muts.length; i++) for (var j = 0; j < muts[i].addedNodes.length; j++) if (muts[i].addedNodes[j].nodeType === 1) scan(muts[i].addedNodes[j]);
          }).observe(document.documentElement, { childList: true, subtree: true });
        }
      };
      if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', start); else start();
    }

    return {
      /**
       * Dá zoom a UM elemento (mapa, foto, PDF, canvas, editor) sem mexer na escala do resto da página.
       * o: {min: 1, max: 8, content: elemento ou seletor (padrão: o primeiro filho), controls: true (botões Ampliar/Reduzir/Restaurar),
       * label: texto para leitores de tela, wheel: false (a roda comum também amplia; Ctrl+roda sempre amplia)}.
       * -> controle {scale, x, y, zoomTo(escala, {x, y}?), reset(), pan(dx, dy), onChange(fn), detach(), element, content}.
       * Evento no elemento: 'quil:zoom' com detail {scale, x, y}. Chamar de novo no mesmo elemento devolve o mesmo controle.
       */
      attach: attach,
      /** O controle de um elemento que já tem zoom (pelo attach ou pelo atributo data-quil-zoom), ou null. */
      of: function (el) { return (attached && el && attached.get(el)) || null; }
    };
  })();
  ext.zoom = ZOOM;
