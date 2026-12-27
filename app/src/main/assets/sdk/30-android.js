  // ============================================================ Android: capacidades, eventos, dados pessoais, mídia, sistema

  /** Canal simples: chama o método, entrega os eventos a [onEvent] e devolve {sid, stop()}. */
  function subscribe(method, params, onEvent) {
    return call(method, params).then(function (r) {
      var sid = r.sid;
      listen(sid, function (ev, d) {
        if (ev === 'stream.revoked') unlisten(sid);
        onEvent(ev, d);
      });
      return Object.assign({}, r, { stop: function () { return closeStream(sid); } });
    });
  }

  /** O que este Quil sabe fazer: {sdk, modules:[{namespace,status,permissions}], permissions, unsupported, limits, methods}. */
  ext.capabilities = function () { return call('capabilities.get'); };
  ext.logs = {
    read: function (limit) { return call('logs.read', { limit: limit }).then(function (r) { return r.entries; }); },
    add: function (message) { return call('logs.add', { message: String(message) }); }
  };

  // ------------------------------------------------------------------ localização

  function haversine(a, b) {
    var R = 6371008.8, rad = Math.PI / 180;
    var dLat = (b.latitude - a.latitude) * rad, dLon = (b.longitude - a.longitude) * rad;
    var s = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(a.latitude * rad) * Math.cos(b.latitude * rad) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 2 * R * Math.asin(Math.min(1, Math.sqrt(s)));
  }
  var location_ = {
    status: function () { return call('location.status'); },
    /** {latitude, longitude, accuracy, altitude, speed, bearing, time, provider} */
    get: function (o) { return call('location.get', o || {}); },
    watch: function (o, fn) {
      if (typeof o === 'function') { fn = o; o = {}; }
      return subscribe('location.watch', o || {}, function (ev, d) { if (ev === 'location.update') fn(d); });
    },
    /** Distância em metros entre dois pontos {latitude, longitude}. */
    distance: haversine,
    /** Avisa ao entrar/sair de um círculo {latitude, longitude, radius(m)} — enquanto o app estiver aberto. */
    geofence: function (area, handlers, o) {
      var inside = null;
      return location_.watch(o || { interval: 5000 }, function (p) {
        var now = haversine(area, p) <= area.radius;
        if (now === inside) return;
        var first = inside === null; inside = now;
        if (now && handlers.onEnter) handlers.onEnter(p);
        else if (!now && !first && handlers.onExit) handlers.onExit(p);
      });
    },
    /** Pontos -> GPX (texto), para salvar trilhas. */
    toGpx: function (points, name) {
      function esc(s) { return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;'); }
      return '<?xml version="1.0" encoding="UTF-8"?>\n<gpx version="1.1" creator="Quil" xmlns="http://www.topografix.com/GPX/1/1"><trk><name>' + esc(name || 'trilha') + '</name><trkseg>' +
        points.map(function (p) { return '<trkpt lat="' + p.latitude + '" lon="' + p.longitude + '">' + (p.altitude != null ? '<ele>' + p.altitude + '</ele>' : '') + '<time>' + new Date(p.time || Date.now()).toISOString() + '</time></trkpt>'; }).join('') +
        '</trkseg></trk></gpx>\n';
    }
  };
  ext.location = location_;

  // ------------------------------------------------------------------ GNSS (V5): satélites, NMEA, medições brutas
  ext.gnss = {
    /** {hasGps, hardwareModel, hardwareYear, capabilities: {measurements, navigationMessages, ...} | null} — sem permissão. */
    info: function () { return call('gnss.info'); },
    /**
     * Receptor ao vivo (permissão location + localização precisa do Android). handlers: {onStatus({inView, usedInFix,
     * byConstellation, satellites:[{svid, constellation, cn0DbHz, elevation, azimuth, usedInFix, carrierHz}]}),
     * onLocation, onFirstFix({ttffMs}), onNmea({message, timestamp}), onMeasurements({clock, measurements})}.
     * o: {nmea, measurements, interval}. Resolve {sid, measurements: true|false|null, stop()}.
     */
    watch: function (handlers, o) {
      handlers = handlers || {};
      o = Object.assign({}, o || {});
      if (handlers.onNmea) o.nmea = true;
      if (handlers.onMeasurements) o.measurements = true;
      return subscribe('gnss.watch', o, function (ev, d) {
        if (ev === 'gnss.status' && handlers.onStatus) handlers.onStatus(d);
        else if (ev === 'gnss.location' && handlers.onLocation) handlers.onLocation(d);
        else if (ev === 'gnss.firstFix' && handlers.onFirstFix) handlers.onFirstFix(d);
        else if (ev === 'gnss.nmea' && handlers.onNmea) handlers.onNmea(d);
        else if (ev === 'gnss.measurements' && handlers.onMeasurements) handlers.onMeasurements(d);
        else if (ev === 'gnss.measurementsStatus' && handlers.onMeasurementsStatus) handlers.onMeasurementsStatus(d);
      });
    }
  };

  // ------------------------------------------------------------------ contatos e calendário

  function vcardEscape(s) { return String(s || '').replace(/\\/g, '\\\\').replace(/\n/g, '\\n').replace(/,/g, '\\,').replace(/;/g, '\\;'); }
  var contacts = {
    list: function (o) { return call('contacts.list', o || {}); },
    /** Seletor do Android -> {name, phone} ou {name, email} */
    pick: function (type) { return call('contacts.pick', { type: type || 'phone' }); },
    add: function (c) { return call('contacts.add', c); },
    openEditor: function (c) { return call('contacts.openEditor', c || {}); },
    toVCard: function (list) {
      return [].concat(list).map(function (c) {
        return ['BEGIN:VCARD', 'VERSION:3.0', 'FN:' + vcardEscape(c.name)]
          .concat((c.phones || []).map(function (p) { return 'TEL;TYPE=CELL:' + vcardEscape(p); }))
          .concat((c.emails || []).map(function (e) { return 'EMAIL:' + vcardEscape(e); }), ['END:VCARD']).join('\r\n');
      }).join('\r\n') + '\r\n';
    },
    parseVCard: function (text) {
      var out = [], cur = null;
      String(text).replace(/\r\n[ \t]/g, '').split(/\r?\n/).forEach(function (l) {
        var u = l.toUpperCase();
        if (u === 'BEGIN:VCARD') cur = { name: '', phones: [], emails: [] };
        else if (u === 'END:VCARD') { if (cur) out.push(cur); cur = null; }
        else if (cur) {
          var i = l.indexOf(':'); if (i < 0) return;
          var key = l.slice(0, i).split(';')[0].toUpperCase(), val = l.slice(i + 1).replace(/\\n/gi, '\n').replace(/\\([,;\\])/g, '$1');
          if (key === 'FN') cur.name = val; else if (key === 'TEL') cur.phones.push(val); else if (key === 'EMAIL') cur.emails.push(val);
          else if (key === 'N' && !cur.name) cur.name = val.split(';').reverse().join(' ').trim();
        }
      });
      return out;
    }
  };
  ext.contacts = contacts;

  function ms(d) { return d instanceof Date ? d.getTime() : d; }
  ext.calendar = {
    list: function () { return call('calendar.list').then(function (r) { return r.calendars; }); },
    events: function (o) { o = o || {}; return call('calendar.events', { from: ms(o.from), to: ms(o.to), calendarId: o.calendarId, limit: o.limit }).then(function (r) { return r.events; }); },
    createCalendar: function (name) { return call('calendar.createCalendar', { name: name }); },
    create: function (e) { return call('calendar.create', Object.assign({}, e, { start: ms(e.start), end: ms(e.end) })); },
    update: function (id, e) { var p = Object.assign({ id: String(id) }, e); if (p.start !== undefined) p.start = ms(p.start); if (p.end !== undefined) p.end = ms(p.end); return call('calendar.update', p); },
    delete: function (id) { return call('calendar.delete', { id: String(id) }); },
    openEditor: function (e) { e = e || {}; return call('calendar.openEditor', Object.assign({}, e, { start: ms(e.start), end: ms(e.end) })); }
  };

  // ------------------------------------------------------------------ eventos, aparelho, sistema, compartilhar, tela, impressão

  ext.events = {
    /** Quil.events.on(['network','battery','power','screen','thermal','memory','audio'], (tipo, dados) => ...) -> {stop} */
    on: function (types, fn) {
      if (typeof types === 'function') { fn = types; types = null; }
      return subscribe('events.start', types ? { types: [].concat(types) } : {}, function (ev, d) { if (ev === 'sys.event') fn(d.type, d.data); });
    }
  };
  ext.device = {
    resources: function () { return call('device.resources'); },
    capabilities: function () { return call('device.capabilities'); },
    telephony: function () { return call('device.telephony'); },
    /** Liga a lanterna -> {off()} (apaga sozinha ao fechar o app) */
    torch: function () { return call('device.torch').then(function (r) { return { off: function () { return closeStream(r.sid); } }; }); }
  };
  ext.system = {
    settings: function (page) { return call('system.settings', { page: page || 'app' }); },
    dial: function (number) { return call('system.dial', { number: String(number) }); },
    composeSms: function (number, body) { return call('system.composeSms', { number: String(number), body: body }); },
    composeEmail: function (o) { return call('system.composeEmail', o || {}); },
    openFile: function (path, o) { return call('system.openFile', { path: path, scope: o && o.scope, mime: o && o.mime }); }
  };
  ext.share = {
    /** Compartilha arquivos do app: Quil.share.file(['relatorio.pdf'], {text}) */
    file: function (paths, o) { return call('share.file', { paths: [].concat(paths), text: o && o.text, scope: o && o.scope }); }
  };
  ext.screen = {
    /** Foto da tela do próprio app -> {path, width, height} */
    capture: function (path) { return call('screen.capture', { path: path }); },
    /** Grava a tela do aparelho num MP4 (o Android pede consentimento a cada vez). */
    record: {
      /**
       * start({path, audio, maxSeconds, maxSide, fps, bitrate}) -> gravação {path, done: Promise<resultado>, stop()}.
       * resultado: {ok, reason, path, size, durationMs}; reason: user | app | max_duration | system | revoked | error.
       */
      start: function (o) {
        return call('screen.recordStart', o || {}).then(function (r) {
          var rec = { sid: r.sid, path: r.path };
          rec.done = new Promise(function (resolve) {
            listen(r.sid, function (ev, d) {
              if (ev === 'record.stopped') { unlisten(r.sid); resolve(d); }
              else if (ev === 'stream.revoked') { unlisten(r.sid); resolve({ ok: false, reason: 'revoked', path: null, size: 0, durationMs: 0 }); }
            });
          });
          rec.stop = function () { return call('screen.recordStop'); };
          return rec;
        });
      },
      stop: function () { return call('screen.recordStop'); },
      status: function () { return call('screen.recordStatus'); }
    }
  };
  // (4.5.0) Tela adaptativa: sem permissão (só a janela do próprio app).
  ext.display = {
    /** {width, height (dp), density, rotation, orientation, refreshRate, refreshRates, systemBars, keyboard, cutout, cutoutMode, brightness, tv, hdr, wideColor, input} */
    info: function () { return call('display.info'); },
    /** Brilho só desta janela: 0–1, ou null para o do sistema. */
    brightness: function (value) { return call('display.brightness', { value: value === undefined ? null : value }); },
    /** Taxa de atualização preferida (Hz); 0 = a do sistema. -> {refreshRate} */
    refreshRate: function (hz) { return call('display.refreshRate', { hz: hz || 0 }); },
    /** Em tela cheia: 'default' | 'shortEdges' | 'never' | 'always' (área do recorte da câmera). */
    cutout: function (mode) { return call('display.cutout', { mode: String(mode || 'default') }); },
    /** fn(info) a cada mudança (rotação, tamanho, teclado físico...). Devolve {close()}. */
    onChange: function (fn) {
      return call('display.watch').then(function (r) {
        listen(r.sid, function (ev, d) { if (ev === 'display.changed') fn(d); });
        return { sid: r.sid, close: function () { return closeStream(r.sid); } };
      });
    },
    /**
     * (4.12.0) Janela compacta (picture-in-picture): o app segue à vista num canto, por cima dos outros. Sem permissão. A página não recebe
     * toques enquanto compacta: use actions (até 3): [{id, title, icon: 'play'|'pause'|'next'|'previous'|'forward'|'rewind'|'close'|'add'|'send'|'mic'|'camera'|'info'}].
     * pip({aspect: [16, 9], auto: true (entra sozinha quando o usuário sai do app), enter: false (só prepara), actions}).
     */
    pip: function (o) { return call('display.pip', o || {}); },
    /** (4.12.0) fn('mode', {active, width, height}) e fn('action', {id}) -> {supported, active, stop()} */
    onPip: function (fn) {
      return call('display.pipListen').then(function (r) {
        listen(r.sid, function (ev, d) { if (ev === 'pip.mode') fn('mode', d); else if (ev === 'pip.action') fn('action', d); });
        return { supported: r.supported, active: r.active, stop: function () { return closeStream(r.sid); } };
      });
    },
    /**
     * Controles (gamepad), eventos crus; para jogos prefira navigator.getGamepads(), que o Quil fornece. Enquanto aberto, os botões vêm para cá.
     * fn('button', {device, button, code, pressed}) e fn('axes', {device, axes: {lx, ly, rx, ry, hatX, hatY, lt, rt}}).
     * -> {gamepads: [{id, name}], close()}
     */
    gamepad: function (fn) {
      return call('display.gamepad').then(function (r) {
        listen(r.sid, function (ev, d) {
          if (ev === 'gamepad.button') fn('button', d);
          else if (ev === 'gamepad.axes') fn('axes', d);
        });
        return { sid: r.sid, gamepads: r.gamepads, close: function () { return closeStream(r.sid); } };
      });
    }
  };

  // (4.5.1) Personalização: o tema do sistema para o app seguir, e gestos de toque. Sem permissão.
  var CSS_ROLES = { primary: 'accent', onPrimary: 'on-accent', primaryContainer: 'accent-container', onPrimaryContainer: 'on-accent-container',
    secondary: 'secondary', onSecondary: 'on-secondary', secondaryContainer: 'secondary-container', tertiary: 'tertiary',
    surface: 'surface', onSurface: 'on-surface', surfaceVariant: 'surface-variant', onSurfaceVariant: 'on-surface-variant',
    outline: 'outline', background: 'background' };
  function applyTheme(t, el, prefix) {
    var st = el.style, n = 0;
    Object.keys(t.roles || {}).forEach(function (k) {
      if (CSS_ROLES[k]) { st.setProperty('--' + prefix + CSS_ROLES[k], t.roles[k]); n++; }
    });
    st.setProperty('--' + prefix + 'font-scale', String(t.fontScale || 1));
    st.colorScheme = t.dark ? 'dark' : 'light';
    el.toggleAttribute && el.toggleAttribute('data-quil-dark', !!t.dark);
    el.toggleAttribute && el.toggleAttribute('data-quil-reduce-motion', !!t.reduceMotion);
    return n;
  }
  ext.customization = {
    /** {dark, fontScale, animationScale, reduceMotion, contrast, dynamicColors, source: 'system'|'wallpaper'|'default', roles: {primary, onPrimary, surface...}, palette, wallpaper, tv} */
    theme: function () { return call('customization.theme'); },
    /** fn(tema) a cada mudança (tema escuro, fonte, cores ao trocar o papel de parede). Devolve {theme, close()}. */
    onChange: function (fn) {
      return call('customization.watch').then(function (r) {
        listen(r.sid, function (ev, d) { if (ev === 'theme.changed') fn(d); });
        return { sid: r.sid, theme: r.theme, close: function () { return closeStream(r.sid); } };
      });
    },
    /**
     * Põe o tema em variáveis CSS (--quil-accent, --quil-on-accent, --quil-surface, --quil-on-surface, --quil-background,
     * --quil-outline..., --quil-font-scale), color-scheme e os atributos data-quil-dark / data-quil-reduce-motion.
     * o: {element (padrão <html>), prefix (padrão 'quil-'), live (padrão true: acompanha as mudanças)} -> {theme, close()}
     */
    applyCss: function (o) {
      o = o || {};
      var el = o.element || document.documentElement, prefix = o.prefix == null ? 'quil-' : String(o.prefix);
      if (o.live === false) {
        return ext.customization.theme().then(function (t) { applyTheme(t, el, prefix); return { theme: t, close: function () { return Promise.resolve(); } }; });
      }
      return ext.customization.onChange(function (t) { applyTheme(t, el, prefix); }).then(function (w) {
        applyTheme(w.theme, el, prefix);
        return w;
      });
    },
    /**
     * Gestos de toque num elemento (eventos de ponteiro do navegador; nada nativo):
     * handlers: {tap, doubleTap, longPress, swipe, swipeLeft, swipeRight, swipeUp, swipeDown, pinch, pinchEnd}
     * cada um recebe {x, y, dx, dy, velocity, direction, edge, scale, pointerType}.
     * o: {swipeDistance: 50, swipeVelocity: 0.3 (px/ms), longPressMs: 500, doubleTapMs: 300, slop: 10, edge: 24, preventScroll, touchAction}
     * touch-action do elemento: só swipeLeft/Right -> 'pan-y' (a rolagem vertical continua); só swipeUp/Down -> 'pan-x';
     * swipe, pinch ou os dois eixos -> 'none' (o elemento não rola). Com doubleTap definido, o tap simples espera
     * doubleTapMs para não disparar os dois. -> {destroy()}
     */
    gestures: function (el, handlers, o) {
      if (!el || !el.addEventListener) throw QuilError('bad_args', 'Informe o elemento');
      handlers = handlers || {}; o = o || {};
      var SWIPE = o.swipeDistance || 50, VEL = o.swipeVelocity || 0.3, LONG = o.longPressMs || 500, DOUBLE = o.doubleTapMs || 300;
      var SLOP = o.slop || 10, EDGE = o.edge == null ? 24 : o.edge;
      var pts = {}, start = null, longTimer = null, longFired = false, lastTap = null, tapTimer = null, pinch0 = 0, pinching = false, held = false;
      // Sem isto o navegador toma o toque para rolar/zoom e cancela o gesto (pointercancel): só libera o eixo que não é gesto.
      var h = handlers, horiz = h.swipeLeft || h.swipeRight, vert = h.swipeUp || h.swipeDown;
      var ta = o.touchAction != null ? String(o.touchAction) : o.preventScroll ? 'none'
        : (h.swipe || h.pinch || h.pinchEnd || (horiz && vert)) ? 'none' : horiz ? 'pan-y' : vert ? 'pan-x' : null;
      var oldTouch = el.style.touchAction;
      if (ta) el.style.touchAction = ta;
      function fire(name, d) { if (typeof handlers[name] === 'function') { try { handlers[name](d); } catch (e) { setTimeout(function () { throw e; }); } } }
      function ids() { return Object.keys(pts); }
      function dist() { var k = ids(), a = pts[k[0]], b = pts[k[1]]; return Math.hypot(a.x - b.x, a.y - b.y); }
      function center() { var k = ids(), a = pts[k[0]], b = pts[k[1]]; return { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }; }
      function edgeOf(x, y) {
        var w = window.innerWidth, h = window.innerHeight;
        return x <= EDGE ? 'left' : x >= w - EDGE ? 'right' : y <= EDGE ? 'top' : y >= h - EDGE ? 'bottom' : null;
      }
      function clearLong() { if (longTimer) { clearTimeout(longTimer); longTimer = null; } }
      function down(e) {
        pts[e.pointerId] = { x: e.clientX, y: e.clientY };
        var n = ids().length;
        if (n === 1) {
          // timeStamp = hora do toque no sistema de entrada: com a página ocupada, a velocidade continua a do dedo
          start = { x: e.clientX, y: e.clientY, t: e.timeStamp || performance.now(), type: e.pointerType, edge: edgeOf(e.clientX, e.clientY) };
          longFired = false; held = false; clearLong();
          longTimer = setTimeout(function () {
            longTimer = null;
            // confirma depois do próximo quadro: toques que chegaram atrasados (segundo dedo, movimento) são tratados antes
            requestAnimationFrame(function () {
              if (start && !start.moved && ids().length === 1 && !pinching) { longFired = true; fire('longPress', { x: start.x, y: start.y, pointerType: start.type }); }
            });
          }, LONG);
        } else if (n === 2) {
          clearLong(); start = null; pinching = true; pinch0 = dist() || 1;
        }
      }
      function move(e) {
        if (!pts[e.pointerId]) return;
        pts[e.pointerId] = { x: e.clientX, y: e.clientY };
        if (pinching && ids().length === 2) {
          var c = center();
          fire('pinch', { scale: dist() / pinch0, x: c.x, y: c.y, pointerType: e.pointerType });
        } else if (start && Math.hypot(e.clientX - start.x, e.clientY - start.y) > SLOP) { start.moved = true; clearLong(); }
      }
      function up(e) {
        if (!pts[e.pointerId]) return;
        var wasPinch = pinching, scale = wasPinch && ids().length === 2 ? dist() / pinch0 : 1;
        delete pts[e.pointerId];
        if (wasPinch) {
          if (ids().length < 2) { pinching = false; fire('pinchEnd', { scale: scale, pointerType: e.pointerType }); }
          return;
        }
        clearLong();
        if (start && e.type === 'pointercancel' && held && !start.moved && !longFired) { longFired = true; fire('longPress', { x: start.x, y: start.y, pointerType: start.type }); }
        if (!start || e.type === 'pointercancel') { start = null; return; }
        var dx = e.clientX - start.x, dy = e.clientY - start.y, dt = Math.max(1, (e.timeStamp || performance.now()) - start.t);
        var d = Math.hypot(dx, dy), info = { x: e.clientX, y: e.clientY, dx: dx, dy: dy, velocity: d / dt, edge: start.edge, pointerType: start.type };
        var s = start; start = null;
        if (longFired) return;
        // segurou o tempo todo e soltou antes de o quadro confirmar: ainda é "pressionar", não toque
        if (dt >= LONG && d <= SLOP && !s.moved) { fire('longPress', { x: s.x, y: s.y, pointerType: s.type }); return; }
        if (d >= SWIPE && d / dt >= VEL) {
          info.direction = Math.abs(dx) > Math.abs(dy) ? (dx > 0 ? 'right' : 'left') : (dy > 0 ? 'down' : 'up');
          fire('swipe', info);
          fire('swipe' + info.direction.charAt(0).toUpperCase() + info.direction.slice(1), info);
          return;
        }
        if (d > SLOP) return;
        var now = e.timeStamp || performance.now();
        if (typeof handlers.doubleTap === 'function') {
          if (lastTap && now - lastTap.t <= DOUBLE && Math.hypot(s.x - lastTap.x, s.y - lastTap.y) <= 40) {
            if (tapTimer) { clearTimeout(tapTimer); tapTimer = null; }
            lastTap = null; fire('doubleTap', info); return;
          }
          lastTap = { x: s.x, y: s.y, t: now };
          tapTimer = setTimeout(function () { tapTimer = null; lastTap = null; fire('tap', info); }, DOUBLE);
        } else fire('tap', info);
      }
      // Segurar o dedo sobre um texto: o navegador quer selecionar e abrir o menu dele, e para isso cancela o toque antes de o gesto valer.
      function own(e) {
        var t = e.target && e.target.nodeType === 3 ? e.target.parentNode : e.target;
        if (!start || typeof handlers.longPress !== 'function' || t && t.closest && t.closest('input,textarea,[contenteditable]')) return;
        e.preventDefault(); if (e.type === 'contextmenu') held = true;
      }
      el.addEventListener('contextmenu', own); el.addEventListener('selectstart', own);
      el.addEventListener('pointerdown', down);
      el.addEventListener('pointermove', move);
      el.addEventListener('pointerup', up);
      el.addEventListener('pointercancel', up);
      return {
        destroy: function () {
          clearLong(); if (tapTimer) clearTimeout(tapTimer);
          el.removeEventListener('contextmenu', own); el.removeEventListener('selectstart', own);
          el.removeEventListener('pointerdown', down); el.removeEventListener('pointermove', move);
          el.removeEventListener('pointerup', up); el.removeEventListener('pointercancel', up);
          el.style.touchAction = oldTouch;
        }
      };
    }
  };

  ext.print = {
    /** Imprime (ou salva em PDF) a página atual pelo diálogo do Android. */
    page: function (name) { return call('print.page', { name: name }); }
  };

  // ------------------------------------------------------------------ mídia

  function mediaParams(path, o) { return Object.assign({ path: path }, o || {}); }
  ext.media = {
    imageInfo: function (path, o) { return call('media.imageInfo', mediaParams(path, o)); },
    /** transform('a.jpg', 'b.webp', {resize:{maxSide:1024}, crop, rotate, flipHorizontal, grayscale, brightness, contrast, saturation, quality}) */
    transform: function (path, to, o) { return call('media.imageTransform', mediaParams(path, Object.assign({ to: to }, o))); },
    videoInfo: function (path, o) { return call('media.videoInfo', mediaParams(path, o)); },
    videoFrame: function (path, to, o) { return call('media.videoFrame', mediaParams(path, Object.assign({ to: to }, o))); },
    pdfInfo: function (path, o) { return call('media.pdfInfo', mediaParams(path, o)); },
    /** Renderiza uma página (0 = primeira) de PDF como imagem. */
    pdfPage: function (path, page, to, o) { return call('media.pdfPage', mediaParams(path, Object.assign({ page: page, to: to }, o))); },
    saveToGallery: function (path, name) { return call('media.saveToGallery', { path: path, name: name }); }
  };

  // ------------------------------------------------------------------ voz

  ext.speech = {
    available: function () { return call('speech.available'); },
    /**
     * Quil.speech.listen({lang:'pt-BR', offline}) -> Promise<{texts, confidence}>. onPartial recebe o texto parcial.
     */
    listen: function (o) {
      o = o || {};
      return call('speech.start', { lang: o.lang, offline: !!o.offline, partial: !!o.onPartial, maxResults: o.maxResults }).then(function (r) {
        var sid = r.sid;
        if (o.signal) o.signal.addEventListener('abort', function () { closeStream(sid); }, { once: true });
        return new Promise(function (resolve, reject) {
          listen(sid, function (ev, d) {
            if (ev === 'speech.partial' && o.onPartial) o.onPartial(d.texts[0] || '');
            else if (ev === 'speech.result') { unlisten(sid); resolve(d); }
            else if (ev === 'speech.error') { unlisten(sid); reject(QuilError('speech_' + d.code, 'Reconhecimento falhou: ' + d.code)); }
            else if (ev === 'stream.revoked') { unlisten(sid); reject(QuilError('permission_denied', 'Permissão revogada', d.permission)); }
          });
        });
      });
    }
  };
  ext.tts = {
    /** -> { engine, default, variants, voices: [{name, lang, offline, engine: 'system' | 'quil'}] } */
    voices: function () { return call('tts.voices'); },
    /** Grava a fala num WAV dos arquivos do app, com a voz offline: toFile('Olá', 'fala.wav', {lang, voice, rate, pitch, variant}) -> {path, size, durationMs} */
    toFile: function (text, path, o) { o = o || {}; return call('tts.toFile', { text: String(text), path: path, scope: o.scope, lang: o.lang, voice: o.voice, rate: o.rate, pitch: o.pitch, range: o.range, gap: o.gap, variant: o.variant, ssml: o.ssml }); },
    /** Alfabeto fonético (IPA) de um texto curto -> {ipa, voice} */
    phonemes: function (text, o) { return call('tts.phonemes', { text: String(text), lang: o && o.lang, voice: o && o.voice }); }
  };

  // ------------------------------------------------------------------ OCR (no aparelho; engine:'termux' usa o tesseract do Linux do Quil)

  function ocrNative(path, o) {
    return call('ocr.recognize', { path: path, scope: o.scope, lang: o.lang, psm: o.psm, words: !!o.words, trainedData: o.trainedData });
  }
  ext.ocr = {
    /**
     * Texto de uma imagem (Tesseract embutido, offline; idiomas 'por', 'eng', 'por+eng').
     * {engine:'termux'} usa o tesseract instalado no Linux do Quil (nativo ou máquina virtual; o app Termux não é usado).
     */
    run: function (path, o) {
      o = o || {};
      if (o.engine !== 'termux') return ocrNative(path, o).then(function (r) { return r.text; });
      return fs.readBytes(path).then(function (bytes) {
        return linux.workspace('ocr').then(function (dir) {
          var f = dir + '/' + randomToken(6) + '-' + String(path).split('/').pop().replace(/[^A-Za-z0-9._-]/g, '_');
          return linux.writeFile(f, bytes).then(function () {
            return termux.run('tesseract', [f, 'stdout', '-l', o.lang || 'por+eng'], { timeout: o.timeout || 120000 });
          }).then(function (r) {
            return linux.exec('rm -f -- "$1"', { args: [f] }).catch(function () {}).then(function () { return failIfError(r, 'tesseract').stdout; });
          });
        });
      });
    },
    /** -> {text, confidence (0-100), width, height, words?:[{text, confidence, x, y, width, height}]} */
    recognize: function (path, o) { return ocrNative(path, o || {}); },
    languages: function () { return call('ocr.languages').then(function (r) { return r.bundled; }); }
  };

  // ------------------------------------------------------------------ agendamento, IPC, backup, descoberta

  ext.scheduler = {
    /**
     * set('id', {at | inMs, repeat, notification:{title, body}, script:{code, input, fetch:[url]},
     * requireCharging, requireNetwork, requireUnmetered})
     * (4.12.0) No lugar do horário, um gatilho: {when: 'charging' | 'internet' | 'unmetered' | 'bluetooth' | 'boot'} ou
     * {when: {event: 'bluetooth', device: 'Fone', once: false, cooldownMs: 900000}}. Vale com o app fechado; input.action traz a causa.
     * Dentro do script, `input` é {data (o seu input), fetched: [{url, status, body, error}], previous (resultado
     * anterior), now}. O script roda isolado, sem a API Quil; devolver {notify:{title, body}} mostra uma notificação.
     * (4.4.0) script.engine 'python' ou 'node': o motor nativo isolado (64 bits), com INPUT = o mesmo objeto, o módulo
     * `quil` (pasta privada do app e HTTP só com as permissões salvas como Permitir) e o resultado = JSON da última linha.
     */
    set: function (id, o) { return call('scheduler.set', Object.assign({ id: id }, o, o && o.at instanceof Date ? { at: o.at.getTime() } : {})); },
    cancel: function (id) { return call('scheduler.cancel', { id: id }).then(function (r) { return r.cancelled; }); },
    cancelAll: function () { return call('scheduler.cancelAll'); },
    list: function () { return call('scheduler.list').then(function (r) { return r.jobs; }); },
    /** (4.12.0) Roda agora o script de um agendamento, sem mexer no horário. */
    runNow: function (id) { return call('scheduler.runNow', { id: id }); },
    /** (4.12.0) O que a tarefa fez: [{at, planned, delayMs, delayReason, cause, status: 'ok'|'failed'|'waiting', why, error, ms}], a mais nova primeiro. */
    history: function (id) { return call('scheduler.history', { id: id }).then(function (r) { return r.runs; }); },
    /** Último resultado do script agendado ({id, at, ok, result, error}) ou null. */
    result: function (id) {
      var path = 'jobs/' + id + '.json';
      return fs.exists(path).then(function (e) { return e ? fs.readJSON(path) : null; });
    }
  };

  ext.ipc = {
    /** Fica disponível para outros apps do Quil: fn({from:{id,manifestId,name}, data}) -> {stop} */
    listen: function (fn) { return subscribe('ipc.listen', {}, function (ev, d) { if (ev === 'ipc.message') fn(d); }); },
    peers: function () { return call('ipc.peers').then(function (r) { return r.peers; }); },
    send: function (to, data) { return call('ipc.send', { to: to, data: data }).then(function (r) { return r.delivered; }); }
  };

  ext.backup = {
    /** export({path:'bk/dados.qbk' | downloadName, password}) — arquivos e bancos deste app. Feche os bancos antes. */
    export: function (o) { return call('backup.export', o || {}); },
    import: function (path, o) { return call('backup.import', Object.assign({ path: path }, o)); }
  };

  ext.discovery = {
    /** browse('_http._tcp', (evento, serviço) => ...) -> {stop}; eventos: found, lost, error */
    browse: function (type, fn) {
      return subscribe('discovery.browse', { type: type }, function (ev, d) {
        if (ev.indexOf('discovery.') === 0 && ev !== 'discovery.started') fn(ev.slice(10), d);
      });
    },
    advertise: function (o) { return call('discovery.advertise', o).then(function (r) { return Object.assign(r, { stop: function () { return closeStream(r.sid); } }); }); }
  };

  // ------------------------------------------------------------------ MQTT 3.1.1 (sobre Quil.tcp)

  ext.mqtt = {
    /**
     * Quil.mqtt.connect({host, port, tls, clientId, username, password, keepAlive, will}) -> cliente:
     * client.subscribe(topico, qos), client.publish(topico, dados, {qos, retain}), client.on('message', {topic, payload}),
     * client.on('close'), client.end(). QoS 0 e 1.
     */
    connect: function (o) {
      o = o || {};
      return tcp.connect(o.host, o.port || (o.tls ? 8883 : 1883), { tls: o.tls, pinnedSha256: o.pinnedSha256 }).then(function (conn) {
        var client = new Emitter(), buf = new Uint8Array(0), nextId = 1, waiting = {}, alive = o.keepAlive || 60, timer = null, closed = false;
        function str(s) { var b = enc.encode(String(s)); return concat([new Uint8Array([b.length >> 8, b.length & 255]), b]); }
        function concat(a) { var n = 0, i, off = 0; for (i = 0; i < a.length; i++) n += a[i].length; var out = new Uint8Array(n); for (i = 0; i < a.length; i++) { out.set(a[i], off); off += a[i].length; } return out; }
        function packet(type, body) {
          var len = body.length, head = [type];
          do { var d = len % 128; len = Math.floor(len / 128); if (len > 0) d |= 128; head.push(d); } while (len > 0);
          return conn.send(concat([new Uint8Array(head), body]));
        }
        function id2(id) { return new Uint8Array([id >> 8, id & 255]); }
        function newId() { var id = nextId; nextId = nextId >= 65535 ? 1 : nextId + 1; return id; }
        function ack(id) { return new Promise(function (resolve, reject) { waiting[id] = resolve; setTimeout(function () { if (waiting[id]) { delete waiting[id]; reject(QuilError('timeout', 'O broker não confirmou')); } }, 15000); }); }
        var connack;
        var connected = new Promise(function (resolve, reject) { connack = { resolve: resolve, reject: reject }; setTimeout(function () { reject(QuilError('timeout', 'Sem resposta do broker')); }, 15000); });
        function handle(type, flags, body) {
          if (type === 2) { if (body[1] === 0) connack.resolve(); else connack.reject(QuilError('mqtt_refused', 'Broker recusou a conexão (código ' + body[1] + ')')); }
          else if (type === 3) {
            var qos = (flags >> 1) & 3, tl = (body[0] << 8) | body[1], topic = dec.decode(body.subarray(2, 2 + tl)), off = 2 + tl, pid = 0;
            if (qos > 0) { pid = (body[off] << 8) | body[off + 1]; off += 2; }
            client.emit('message', { topic: topic, payload: body.slice(off), text: dec.decode(body.subarray(off)), retain: !!(flags & 1), qos: qos });
            if (qos === 1) packet(0x40, id2(pid));
          } else if (type === 4 || type === 9 || type === 11) {
            var k = (body[0] << 8) | body[1]; var w = waiting[k]; delete waiting[k]; if (w) w(body.subarray(2));
          }
        }
        conn.on('data', function (d) {
          buf = concat([buf, d]);
          for (;;) {
            if (buf.length < 2) return;
            var mult = 1, len = 0, i = 1, b;
            do { if (i >= buf.length) return; b = buf[i++]; len += (b & 127) * mult; mult *= 128; if (i > 5) { conn.close(); return; } } while (b & 128);
            if (len > 8 * 1024 * 1024) { conn.close(); return; }
            if (buf.length < i + len) return;
            var type = buf[0] >> 4, flags = buf[0] & 15, body = buf.slice(i, i + len);
            buf = buf.slice(i + len);
            handle(type, flags, body);
          }
        });
        conn.on('close', function () { closed = true; clearInterval(timer); connack.reject(QuilError('closed', 'Conexão encerrada')); client.emit('close'); });
        client.subscribe = function (topic, qos) {
          var id = newId(); var p = ack(id);
          return packet(0x82, concat([id2(id), str(topic), new Uint8Array([qos ? 1 : 0])])).then(function () { return p; }).then(function (codes) {
            if (codes[0] === 128) throw QuilError('mqtt_refused', 'Inscrição recusada: ' + topic); return codes[0];
          });
        };
        client.unsubscribe = function (topic) { var id = newId(); var p = ack(id); return packet(0xA2, concat([id2(id), str(topic)])).then(function () { return p; }); };
        client.publish = function (topic, data, po) {
          po = po || {}; var qos = po.qos ? 1 : 0;
          return toBytes(typeof data === 'object' && !(data instanceof Uint8Array) && !(data instanceof ArrayBuffer) ? JSON.stringify(data) : data).then(function (u8) {
            var parts = [str(topic)], p = null;
            if (qos) { var id = newId(); p = ack(id); parts.push(id2(id)); }
            parts.push(u8);
            return packet(0x30 | (qos << 1) | (po.retain ? 1 : 0), concat(parts)).then(function () { return p; });
          });
        };
        client.end = function () { if (closed) return Promise.resolve(); closed = true; clearInterval(timer); return packet(0xE0, new Uint8Array(0)).catch(function () {}).then(function () { return conn.close(); }); };
        var flags = 2, tail = [str(o.clientId || ('quil-' + randomToken(6)))];
        if (o.will) { flags |= 4 | ((o.will.qos ? 1 : 0) << 3) | (o.will.retain ? 32 : 0); tail.push(str(o.will.topic), str(o.will.payload || '')); }
        if (o.username !== undefined) { flags |= 128; tail.push(str(o.username)); }
        if (o.password !== undefined) { flags |= 64; tail.push(str(o.password)); }
        var body = concat([str('MQTT'), new Uint8Array([4, flags, alive >> 8, alive & 255])].concat(tail));
        return packet(0x10, body).then(function () { return connected; }).then(function () {
          timer = setInterval(function () { packet(0xC0, new Uint8Array(0)).catch(function () {}); }, Math.max(5, alive * 0.75) * 1000);
          return client;
        }).catch(function (e) { conn.close(); throw e; });
      });
    }
  };

  // ------------------------------------------------------------------ câmera nativa (CameraX) e leitor de códigos

  ext.camera = {
    /**
     * capture({mode:'photo'|'video', lens:'back'|'front', flash:'off'|'on'|'auto', zoom:0..1, audio, maxSeconds, path})
     * -> {path, size, mode} (arquivo na pasta privada do app; use Quil.fs.url(path) para exibir).
     */
    capture: function (o) { return call('camera.capture', o || {}); },
    /** Abre a câmera e devolve o primeiro código lido -> {text, format}. scan({formats:['qr','ean13',...], title}) */
    scan: function (o) { return call('camera.scan', o || {}); },
    /** Lê um código de uma imagem do app (sem câmera) -> [{text, format}] */
    decode: function (path, o) { return call('camera.decode', Object.assign({ path: path }, o || {})).then(function (r) { return r.results; }); },
    /** Gera um código (sem câmera nem permissão): encode('texto', {format:'qr', margin}) -> {svg, rows:['0101...'], width, height} */
    encode: function (text, o) {
      return call('camera.encode', Object.assign({}, o, { text: String(text) })).then(function (r) {
        var w = r.rows[0].length, tall = r.rows.length === 1 ? Math.round(w * 0.4) : r.rows.length, d = '';
        r.rows.forEach(function (row, y) { row.replace(/1+/g, function (m, x) { d += 'M' + x + ' ' + y + 'h' + m.length + 'v' + (r.rows.length === 1 ? tall : 1) + 'h-' + m.length + 'z'; }); });
        return { rows: r.rows, width: w, height: tall, svg: '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ' + w + ' ' + tall + '" shape-rendering="crispEdges" role="img"><path fill="#fff" d="M0 0h' + w + 'v' + tall + 'H0z"/><path fill="#000" d="' + d + '"/></svg>' };
      });
    }
  };

  // ------------------------------------------------------------------ widgets da tela inicial e "por onde fui aberto"

  ext.widgets = {
    /**
     * Publica um widget -> {widgets} (quantas cópias estão na tela). o.id: nome dele ('main' se faltar; até 20 por app). Tudo é opcional:
     * title, trailing, icon ('🌦' ou arquivo do app), value + unit, text, lines, progress (0–100), chart ([números], chartType: 'line'|'bar'),
     * clock (true ou formato), timer ({until} ou {since}), items ([{id, title, subtitle, icon, trailing, on, run}]), buttons ([{id, label, icon, on, run}]),
     * image (canvas, Blob, data: ou arquivo do app; fit: 'cover'|'contain') com grid: {columns, rows, actions}, background, color, accent.
     * Toque: abre o app com o id em Quil.app.launchAction(); com `run: 'idDoAgendamento'`, roda aquele script sem abrir o app (ele recebe input.action
     * e pode devolver {widget: {...}}).
     */
    update: function (o) {
      o = Object.assign({}, o || {});
      var img = o.image;
      if (!img || (typeof img === 'string' && img.slice(0, 5) !== 'data:')) return call('widgets.update', o);
      delete o.image;
      var bytes = typeof img === 'string' ? Promise.resolve(img.slice(img.indexOf(',') + 1))
        : typeof img.convertToBlob === 'function' ? img.convertToBlob().then(blobToB64)
          : typeof img.toBlob === 'function' ? new Promise(function (ok) { img.toBlob(ok, 'image/png'); }).then(blobToB64) : toBytes(img).then(bytesToB64);
      return bytes.then(function (b) { o.imageData = b; return call('widgets.update', o); });
    },
    /** Pede ao launcher para fixar um widget deste app (o usuário confirma). o: {id, size: 'small'|'medium'|'large'} */
    pin: function (o) { return call('widgets.pin', typeof o === 'string' ? { id: o } : o || {}); },
    info: function () { return call('widgets.info'); },
    /** Sem id: apaga o conteúdo de todos. */
    clear: function (id) { return call('widgets.clear', { id: id || '' }); }
  };

  ext.app = {
    /**
     * (4.12.0) O que o usuário mandou pelo menu Compartilhar do Android (o manifesto declara `share`): [{title, text, at, files: [File]}].
     * Cada item sai uma vez. Com fn, vale também para o que chegar com o app aberto -> {stop}.
     */
    shared: function (fn) {
      function read() {
        return call('app.shared').then(function (r) {
          return r.items.reduce(function (p, it) {
            return p.then(function (out) {
              return it.files.reduce(function (q, f) { return q.then(function (l) { return files.read(f).then(function (x) { l.push(x); return l; }); }); }, Promise.resolve([]))
                .then(function (l) { out.push({ title: it.title, text: it.text, at: it.at, failed: it.failed, files: l }); return out; });
            });
          }, Promise.resolve([]));
        });
      }
      if (typeof fn !== 'function') return read();
      function deliver() { return read().then(function (l) { l.forEach(function (x) { fn(x); }); }); }
      return subscribe('app.launchListen', {}, function (ev, d) { if (ev === 'app.launch' && d.action === 'share') deliver(); }).then(function (s) { return deliver().then(function () { return s; }); });
    },
    /** (4.12.0) Pede para pôr um atalho deste app (ou, com o id, de uma parte: `shortcuts` do manifesto) na tela inicial. A tela inicial pergunta à pessoa; false = ela não aceita atalhos. */
    pinShortcut: function (id) { return call('app.pinShortcut', { id: id || '' }).then(function (r) { return r.requested; }); },
    /** Ação pendente (toque num widget: 'widget' ou o texto do botão), uma vez só; null se abriu normalmente. */
    launchAction: function () { return call('app.launchAction').then(function (r) { return r.action; }); },
    /** fn(ação) a cada toque num widget, inclusive a pendente -> {stop} */
    onLaunch: function (fn) {
      return subscribe('app.launchListen', {}, function (ev, d) { if (ev === 'app.launch') fn(d.action); }).then(function (s) {
        return call('app.launchAction').then(function (r) { if (r.action) fn(r.action); return s; });
      });
    }
  };

  // ------------------------------------------------------------------ saúde (Conexão Saúde, Android 14+)

  function healthRange(o) {
    var p = Object.assign({}, o || {});
    if (p.from !== undefined) p.from = ms(p.from);
    if (p.to !== undefined) p.to = ms(p.to);
    return p;
  }
  function healthRecord(r) {
    var p = Object.assign({}, r);
    ['start', 'end', 'time'].forEach(function (k) { if (p[k] !== undefined) p[k] = ms(p[k]); });
    if (p.samples) p.samples = p.samples.map(function (s) { return { time: ms(s.time), bpm: s.bpm }; });
    return p;
  }
  ext.health = {
    status: function () { return call('health.status'); },
    /** request({read:['steps'], write:['weight']}) -> {read, write} autorizados no Android */
    request: function (o) { return call('health.request', o || {}); },
    /** read('steps'|'heartRate'|'weight'|'exercise'|'distance', {from, to, limit}) -> registros */
    read: function (type, o) { return call('health.read', Object.assign(healthRange(o), { type: type })).then(function (r) { return r.records; }); },
    /** total('steps'|'distance', {from, to}) -> número (passos ou metros), sem contar em dobro entre aplicativos */
    total: function (type, o) { return call('health.total', Object.assign(healthRange(o), { type: type })).then(function (r) { return r.total; }); },
    /** write([{type:'weight', time, kg}, {type:'steps', start, end, count}, ...]) -> ids */
    write: function (records) { return call('health.write', { records: [].concat(records).map(healthRecord) }).then(function (r) { return r.ids; }); }
  };

  // ------------------------------------------------------------------ VPN (WireGuard)

  ext.vpn = {
    /** Par de chaves WireGuard novo -> {privateKey, publicKey}. Guarde a privada em Quil.secrets. */
    keypair: function () { return call('vpn.keypair'); },
    /**
     * start({config (texto wg-quick), allApps:false, keep:false}) -> {sid, servers, active, ..., on('down'), stop()}.
     * Por padrão só o tráfego do próprio Quil passa pelo túnel; allApps:true leva o aparelho inteiro (o usuário confirma).
     */
    start: function (o) {
      return call('vpn.start', o || {}).then(function (r) {
        var v = Object.assign(new Emitter(), r);
        listen(r.sid, function (ev, d) {
          if (ev === 'vpn.down' || ev === 'stream.revoked') { unlisten(r.sid); v.emit('down', d); }
        });
        v.stop = function () { return call('vpn.stop').then(function (x) { return x.stopped; }); };
        return v;
      });
    },
    stop: function () { return call('vpn.stop').then(function (r) { return r.stopped; }); },
    status: function () { return call('vpn.status'); }
  };

  // ------------------------------------------------------------------ realidade aumentada (ARCore)

  ext.ar = {
    /** -> {supported, installed, state} */
    status: function () { return call('ar.status'); },
    /** Tela de medição: o usuário marca pontos -> {points:[{x,y,z}], segments:[m], total, planes, tracking} (metros) */
    measure: function (o) { return call('ar.measure', o || {}); }
  };

