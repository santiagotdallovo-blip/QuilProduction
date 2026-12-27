  // ============================================================ mouse do controle (AD-21, uso interno do Quil)
  // Leva a seta movida pela alavanca até o elemento embaixo dela, inclusive dentro de quadros do próprio app. O controle em si chega à página por
  // navigator.getGamepads() (25-web-standard.js), sem passar por aqui.
  (function () {
    try { if (window !== window.parent && window.parent.document) return; } catch (e) { /* quadro de fora do app: vale como página própria */ }
    var over = null, down = {};
    function under(x, y) {
      var w = window, d = document, e = d.elementFromPoint(x, y);
      while (e) {
        if (d.pointerLockElement) return { w: w, e: d.pointerLockElement, x: x, y: y };
        var s = e.shadowRoot && e.shadowRoot.elementFromPoint(x, y);
        if (s && s !== e) { e = s; continue; }
        if (e.tagName !== 'IFRAME') break;
        try { var r = e.getBoundingClientRect(), v = e.contentWindow, i = v.document.elementFromPoint(x - r.left - e.clientLeft, y - r.top - e.clientTop); if (!i) break; x -= r.left + e.clientLeft; y -= r.top + e.clientTop; w = v; d = v.document; e = i; } catch (z) { break; }
      }
      return e ? { w: w, e: e, x: x, y: y } : null;
    }
    function fire(t, type, o, bubbles) {
      var i = { bubbles: bubbles !== false, cancelable: true, composed: true, view: t.w, clientX: t.x, clientY: t.y, screenX: t.x, screenY: t.y, button: o.button, buttons: o.buttons, movementX: o.dx, movementY: o.dy, detail: /click|down|up/.test(type) ? 1 : 0, pointerId: 1, pointerType: 'mouse', isPrimary: true };
      return t.e.dispatchEvent(type.indexOf('pointer') === 0 && t.w.PointerEvent ? new t.w.PointerEvent(type, i) : new t.w.MouseEvent(type, i));
    }
    var BITS = [1, 4, 2];
    function buttons() { var b = 0; for (var k in down) b |= BITS[k]; return b; }
    window.__quilPad = {
      // fx, fy: posição em fração da área da página; dx, dy: quanto andou. Devolve se quem está embaixo é um desenho (jogo) ou uma página comum.
      mouse: function (type, fx, fy, dx, dy, b) {
        var v = window.visualViewport, W = v ? v.width : innerWidth, H = v ? v.height : innerHeight, x = Math.min(fx * W, W - 1) + (v ? v.offsetLeft : 0), y = Math.min(fy * H, H - 1) + (v ? v.offsetTop : 0); // W pode ter fração: na borda exata não há elemento
        var t = under(x, y); if (!t) return false;
        var o = { button: b || 0, dx: dx * W, dy: dy * H, buttons: 0 };
        if (type === 'down') down[o.button] = t.e;
        var from = down[o.button]; if (type === 'up') delete down[o.button];
        o.buttons = buttons();
        if (type === 'move') {
          o.button = -1;
          if (over !== t.e) { if (over && over.isConnected) { var l = { w: over.ownerDocument.defaultView || window, e: over, x: t.x, y: t.y }; fire(l, 'pointerout', o); fire(l, 'mouseout', o); fire(l, 'mouseleave', o, false); } over = t.e; fire(t, 'pointerover', o); fire(t, 'mouseover', o); fire(t, 'mouseenter', o, false); }
          fire(t, 'pointermove', o); o.button = 0; fire(t, 'mousemove', o);
        } else if (type === 'down') {
          fire(t, 'pointerdown', o);
          if (fire(t, 'mousedown', o)) { var f = t.e.closest && t.e.closest('a[href],button,input,select,textarea,[tabindex],[contenteditable]'); if (f) f.focus({ preventScroll: true }); else if (t.w.document.activeElement && t.w.document.activeElement !== t.w.document.body) t.w.document.activeElement.blur(); }
          if (o.button === 2) fire(t, 'contextmenu', o);
        } else {
          fire(t, 'pointerup', o); fire(t, 'mouseup', o);
          if (from && (from === t.e || from.contains(t.e))) fire(t, o.button === 0 ? 'click' : 'auxclick', o);
        }
        return t.e.tagName === 'CANVAS' || !!t.w.document.pointerLockElement;
      },
      wheel: function (fx, fy, steps) {
        var x = fx * innerWidth, y = fy * innerHeight, t = under(x, y); if (!t) return;
        var go = t.e.dispatchEvent(new t.w.WheelEvent('wheel', { bubbles: true, cancelable: true, composed: true, view: t.w, clientX: t.x, clientY: t.y, deltaY: steps * 100, deltaMode: 0 }));
        if (!go) return;
        for (var e = t.e; e; e = e.parentElement) { var c = t.w.getComputedStyle(e); if (/(auto|scroll)/.test(c.overflowY) && e.scrollHeight > e.clientHeight + 1) { var a = e.scrollTop; e.scrollTop += steps * 100; if (e.scrollTop !== a) return; } }
        t.w.scrollBy(0, steps * 100);
      }
    };
  })();
