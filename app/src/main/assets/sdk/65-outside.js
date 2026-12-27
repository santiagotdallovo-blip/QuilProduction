  // ============================================================ fora do app: elementos sobre outros apps e roteiros de toques (4.12.0)

  /** Um ouvinte por página para todos os elementos; `on(id, fn)` filtra. */
  var overlayFns = [], overlayListening = null;
  function overlayListen() {
    if (!overlayListening) {
      overlayListening = subscribe2('overlay.listen', {}, function (ev, d) {
        overlayFns.slice().forEach(function (f) { if (!f.id || f.id === d.id) f.fn(ev.replace('overlay.', ''), d); });
      }).catch(function (e) { overlayListening = null; throw e; });
    }
    return overlayListening;
  }
  function subscribe2(method, params, onEvent) {
    return call(method, params).then(function (r) {
      listen(r.sid, function (ev, d) { if (ev === 'stream.revoked') unlisten(r.sid); onEvent(ev, d || {}); });
      return Object.assign({}, r, { stop: function () { return closeStream(r.sid); } });
    });
  }

  function overlayHandle(info, on) {
    var h = {
      id: info.id, info: info,
      /** Muda só o que vier (texto, progresso, expandido, posição...). */
      update: function (change) { return call('overlay.update', { id: info.id, change: change || {} }).then(function (i) { h.info = i; return i; }); },
      close: function () { off(); return call('overlay.close', { id: info.id }).then(function (r) { return r.closed; }); },
      /** fn(tipo, dados): tap, expand, collapse, action {button}, moved {x, y}, closed {reason} */
      on: function (fn) { var f = { id: info.id, fn: fn }; overlayFns.push(f); return { stop: function () { overlayFns = overlayFns.filter(function (x) { return x !== f; }); } }; }
    };
    function off() { overlayFns = overlayFns.filter(function (x) { return x.own !== info.id; }); }
    off();
    if (on) overlayFns.push({ id: info.id, own: info.id, fn: on });
    return h;
  }

  /**
   * Elementos sobre outros apps (permissão overlay.elements + "Exibir sobre outros apps").
   * kind: 'island' | 'bubble' | 'edge' | 'filter' | 'hud' | 'web'. Mesmo id = atualiza. `persist: true` continua depois que o app fecha.
   */
  function overlayShow(kind, o) {
    o = Object.assign({}, o || {}, { kind: kind });
    var on = o.onevent;
    delete o.onevent;
    return overlayListen().then(function () { return call('overlay.show', o); }).then(function (i) { return overlayHandle(i, on); });
  }
  ext.overlay = {
    /** {android (liberado?), showing: [...], kinds, live, max} — sem permissão. */
    status: function () { return call('overlay.status'); },
    show: function (o) { return overlayShow(o && o.kind, o); },
    /** Ilha no topo: {title, text, icon, trailing, progress, timer: {until}, buttons: [{id, label}], expanded, onevent}. */
    island: function (o) { return overlayShow('island', o); },
    /** Bolha que se arrasta e gruda na borda: {icon, badge, open: {kind: 'web', id, page}}. */
    bubble: function (o) { return overlayShow('bubble', o); },
    /** Alça fina na borda, para abrir uma central: {gravity: 'right', open: {...}}. */
    edge: function (o) { return overlayShow('edge', o); },
    /** Filtro de cor na tela toda (o toque passa): {color: '#ff9329', opacity: 0.05–0.8}. */
    filter: function (o) { return overlayShow('filter', o); },
    /** Informações na tela (o toque passa): {lines: [...], live: ['clock','battery','temperature','ram','net','hz']}. */
    hud: function (o) { return overlayShow('hud', o); },
    /** Uma página do próprio app: {page: 'central.html', width, height, gravity}. Converse com ela por BroadcastChannel. */
    web: function (o) { return overlayShow('web', o); },
    /** Sem id: fecha todos deste app. */
    close: function (id) { return call('overlay.close', { id: id || '' }); }
  };

  /**
   * Toques em OUTROS apps (permissão touch.outside + serviço de acessibilidade "Quil: toques fora do app").
   * prepare() mostra um painel do Quil; quem aperta Iniciar é sempre o usuário, com o outro app aberto.
   */
  ext.touch = {
    /** {enabled, running, app} — sem permissão. */
    status: function () { return call('touch.status'); },
    /**
     * o: {name, steps, repeat, pause, apps: ['com.exemplo'], onevent}. Passos: {tap}, {hold, ms}, {swipe: [[x,y],...], ms}, {pinch}, {type, into},
     * {key: 'back'}, {wait: ms}, {waitFor}, {waitGone}, {if, then, else}. Alvo: 'texto', {text, exact}, {id} ou [x, y] de 0 a 1.
     */
    prepare: function (o) {
      o = Object.assign({}, o || {});
      var on = o.onevent;
      delete o.onevent;
      return subscribe2('touch.prepare', o, function (ev, d) { if (on) on(ev.replace('touch.', ''), d); });
    },
    stop: function () { return call('touch.stop'); }
  };
