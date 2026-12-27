  // ============================================================ tela inicial, papel de parede, tela de bloqueio e blocos (4.4.0)
  // O Android NÃO deixa nenhum app comum substituir a central de controle (a cortina) nem a tela de bloqueio segura.
  // O que existe: ser a tela inicial (o usuário escolhe), blocos nas configurações rápidas, aparecer sobre a tela de
  // bloqueio sem desbloquear e trocar os papéis de parede.

  function imageB64(data) {
    if (typeof data === 'string') {
      var m = /^data:[^;,]*;base64,(.*)$/.exec(data);
      if (m) return Promise.resolve(m[1]);
      return fetch(data).then(function (r) { if (!r.ok) throw QuilError('not_found', 'Imagem não encontrada: ' + data); return r.blob(); }).then(blobToB64);
    }
    return toBytes(data).then(bytesToB64);
  }

  ext.launcher = {
    /** {chosen, quilIsDefault, isHome, runningAsHome} — sem permissão. */
    status: function () { return call('launcher.status'); },
    /** Apps da gaveta (entradas de celular e de TV): [{package, activity, label, system, tv, icon?}]. o: {icons: true, size: 96} (permissão launcher) */
    apps: function (o) { return call('launcher.apps', o || {}).then(function (r) { return r.apps; }); },
    /** Abre um app instalado (só os que aparecem na gaveta). */
    launch: function (pkg, activity) { return call('launcher.launch', { package: String(pkg), activity: activity }); },
    /** Tela de informações do app no Android (desinstalar, permissões). */
    details: function (pkg) { return call('launcher.details', { package: String(pkg) }); },
    /** Pede para ESTE app virar a tela inicial: confirmação no Quil e depois a escolha do launcher no Android. */
    setAsHome: function () { return call('launcher.setAsHome'); },
    clearHome: function () { return call('launcher.clearHome').then(function (r) { return r.cleared; }); },
    /** Abre a lista de apps do Quil (deixe sempre um botão para isso numa tela inicial). */
    openQuil: function () { return call('launcher.openQuil'); },
    /**
     * (4.5.0) Apps mais usados: o: {days (1–60, padrão 7), limit} -> [{package, label, totalMs, lastUsed}].
     * Permissão apps.usage + acesso especial "Acesso ao uso" (sem ele: android_special_permission_needed e a tela abre).
     */
    usage: function (o) { return call('launcher.usage', o || {}).then(function (r) { return r.apps; }); }
  };

  // ============================================================ acessos especiais, central de controle e notificações (4.5.0)

  ext.access = {
    /** Acessos especiais do Android dados ao Quil: [{id, title, purpose, supported, granted}] — sem permissão. */
    status: function () { return call('access.status').then(function (r) { return r.accesses; }); },
    /** Abre a tela do Android onde o usuário liga o acesso (o app nunca o concede sozinho). */
    open: function (id) { return call('access.open', { id: String(id) }).then(function (r) { return r.opened; }); }
  };

  ext.controlCenter = {
    /** {volume: {music: {value, max, min}, ring, alarm, ...}, ringerMode, brightness: {value 0–1, auto, canChange}, torch, dnd, media} */
    status: function () { return call('controlcenter.status'); },
    /** o: {stream: 'music'|'ring'|'alarm'|'notification'|'call'|'system', value? | delta?: +1/-1, show?: true} */
    volume: function (o) { return call('controlcenter.volume', o || {}); },
    torch: function (on) { return call('controlcenter.torch', { on: on !== false }).then(function (r) { return r.on; }); },
    /** Brilho do sistema (acesso especial "Alterar configurações do sistema"). o: {value: 0–1} ou {auto: true} */
    brightness: function (o) { return call('controlcenter.brightness', typeof o === 'number' ? { value: o } : (o || {})); },
    /** mode: 'all' | 'priority' | 'alarms' | 'none' (acesso especial "Não perturbe") */
    dnd: function (mode) { return call('controlcenter.dnd', { mode: String(mode) }); },
    media: {
      /** Mídia tocando em outros apps (acesso a notificações): [{package, app, title, artist, album, durationMs, state, positionMs, canPause, canSkip, canSeek}] */
      list: function () { return call('controlcenter.media.list').then(function (r) { return r.sessions; }); },
      /** (4.12.0) fn(sessões) a cada mudança: música, pausa, app que abriu ou fechou -> {stop} */
      watch: function (fn) { return subscribe('controlcenter.media.watch', {}, function (ev, d) { if (ev === 'media.changed') fn(d.sessions); }); },
      /** (4.12.0) Capa do que está tocando como data URL (ou null). */
      art: function (o) { return call('controlcenter.media.art', typeof o === 'string' ? { package: o } : o || {}).then(function (r) { return r.data ? 'data:' + r.mime + ';base64,' + r.data : null; }); },
      /** action: play | pause | toggle | next | previous | stop | seek. o: {package, positionMs} (sem package: a primeira sessão) */
      command: function (action, o) { return call('controlcenter.media.command', Object.assign({ action: String(action) }, o || {})); }
    },
    /** Painel do Android: internet | wifi | volume | nfc | bluetooth | display | sound | battery | location | settings */
    panel: function (name) { return call('controlcenter.panel', { panel: String(name) }).then(function (r) { return r.opened; }); }
  };

  // Widgets REAIS de outros apps (permissão widgets.host): views nativas por cima da página, nas posições que ela der.
  function rectOf(el) {
    var r = el.getBoundingClientRect();
    return { x: r.left, y: r.top, width: r.width, height: r.height, visible: r.width > 0 && r.height > 0 && getComputedStyle(el).visibility !== 'hidden' };
  }
  ext.appWidgets = {
    /** Widgets instalados: [{provider, label, app, minWidth, minHeight (dp), resizable, configurable}] */
    providers: function () { return call('appWidgets.providers').then(function (r) { return r.providers; }); },
    /** Vincula (o Android pede autorização; a configuração do widget abre se houver). -> {widgetId, info} */
    add: function (provider, o) { return call('appWidgets.add', Object.assign({ provider: String(provider) }, o || {})); },
    /** Posição em pixels CSS (como getBoundingClientRect). rect: {x, y, width, height, visible} */
    place: function (widgetId, rect) { return call('appWidgets.place', Object.assign({ widgetId: widgetId }, rect || {})); },
    /** Mantém o widget sobre um elemento (rolagem, redimensionamento). Devolve {detach()}. */
    attach: function (widgetId, el) {
      var pending = false, last = '';
      function sync() {
        if (pending) return;
        pending = true;
        requestAnimationFrame(function () {
          pending = false;
          var r = rectOf(el), key = JSON.stringify(r);
          if (key === last) return;
          last = key;
          ext.appWidgets.place(widgetId, r).catch(function (e) { console.warn('Quil.appWidgets:', e.message); });
        });
      }
      var ro = typeof ResizeObserver === 'function' ? new ResizeObserver(sync) : null;
      if (ro) ro.observe(el);
      window.addEventListener('scroll', sync, true);
      window.addEventListener('resize', sync);
      sync();
      return {
        sync: sync,
        detach: function () {
          if (ro) ro.disconnect();
          window.removeEventListener('scroll', sync, true);
          window.removeEventListener('resize', sync);
          return ext.appWidgets.place(widgetId, { x: 0, y: 0, width: 8, height: 8, visible: false });
        }
      };
    },
    /** Widgets deste app: [{widgetId, provider, available, info}] */
    list: function () { return call('appWidgets.list').then(function (r) { return r.widgets; }); },
    remove: function (widgetId) { return call('appWidgets.remove', { widgetId: widgetId }).then(function (r) { return r.removed; }); }
  };

  ext.notificationListener = {
    /** {granted, connected, quilPermission} — sem permissão. */
    status: function () { return call('notificationListener.status'); },
    /** Notificações de outros apps (nunca as do Quil): [{key, package, app, title, text, subText, bigText, postTime, ongoing, clearable, category, group, media}] */
    list: function () { return call('notificationListener.list').then(function (r) { return r.notifications; }); },
    dismiss: function (key) { return call('notificationListener.dismiss', { key: String(key) }).then(function (r) { return r.dismissed; }); },
    /** fn('posted' | 'removed', notificação). Devolve {close()}. */
    subscribe: function (fn) {
      return call('notificationListener.subscribe').then(function (r) {
        var sid = r.sid;
        listen(sid, function (ev, d) {
          if (ev === 'notif.posted') fn('posted', d.notification);
          else if (ev === 'notif.removed') fn('removed', d.notification);
          else if (ev === 'stream.revoked') { unlisten(sid); fn('revoked', d); }
        });
        return { sid: sid, close: function () { return closeStream(sid); } };
      });
    }
  };

  ext.wallpaper = {
    info: function () { return call('wallpaper.info'); },
    /**
     * image: Blob, ArrayBuffer, TypedArray, data: URL ou caminho do app. o: {target: 'home'|'lock'|'both',
     * crop: {x, y, width, height} (4.5.0, em pixels da imagem original: o Android mostra só essa área)}
     */
    set: function (image, o) {
      o = o || {};
      return imageB64(image).then(function (b64) { return call('wallpaper.set', { data: b64, target: o.target || 'home', crop: o.crop }); });
    },
    /** (4.5.0) Abre a prévia/recorte do próprio Android com a imagem; o usuário ajusta e aplica lá. -> opened */
    preview: function (image) {
      return imageB64(image).then(function (b64) { return call('wallpaper.preview', { data: b64 }); }).then(function (r) { return r.opened; });
    },
    /**
     * (4.5.0) Papel de parede ANIMADO por shader GLSL ES 1.0 no formato do Shadertoy:
     * `void mainImage(out vec4 cor, in vec2 pixel)` com iTime, iResolution, iTouch (último toque) e iOffset (página da
     * tela inicial, 0–1). Quil.wallpaper.live.set({shader, fps}) confere a compilação (erro bad_shader), pede confirmação
     * e abre a prévia do Android para aplicar. Um papel de parede animado por vez.
     */
    live: {
      status: function () { return call('wallpaper.live.status'); },
      set: function (o) { return call('wallpaper.live.set', { shader: String((o && o.shader) || ''), fps: o && o.fps }); },
      clear: function () { return call('wallpaper.live.clear').then(function (r) { return r.cleared; }); }
    }
  };

  ext.lockscreen = {
    /**
     * {locked, secure, canLock, lockAccess, replaceable: false, methods: {accessibility: {supported, active,
     * biometricAfter: true}, deviceAdmin: {supported, active, biometricAfter: false}}}
     */
    status: function () { return call('lockscreen.status'); },
    /**
     * Apaga e bloqueia a tela agora (permissão lockscreen.lock + um acesso especial do Quil). o.method: 'auto' (padrão),
     * 'accessibility' (Android 9+, como o botão liga/desliga: a digital continua valendo) ou 'deviceAdmin' (o Android
     * passa a exigir PIN/senha no próximo desbloqueio; medido). Sem o acesso, abre a tela do Android e falha com
     * android_special_permission_needed. No máximo uma vez a cada 10 s. Resolve true; detalhes em lockDetailed.
     */
    lock: function (o) { return call('lockscreen.lock', { method: (o && o.method) || 'auto' }).then(function (r) { return r.locked; }); },
    /** Como lock, mas resolve {locked, method, biometricAfter}. */
    lockDetailed: function (o) { return call('lockscreen.lock', { method: (o && o.method) || 'auto' }); },
    /** Mostra (ou deixa de mostrar) este app sobre a tela de bloqueio, sem desbloquear. o: {turnScreenOn} */
    show: function (on, o) { return call('lockscreen.show', { on: on !== false, turnScreenOn: !!(o && o.turnScreenOn) }); },
    /** Pede ao usuário o desbloqueio de verdade (PIN, digital). -> true se desbloqueou */
    requestUnlock: function () { return call('lockscreen.requestUnlock').then(function (r) { return r.unlocked; }); }
  };

  ext.tiles = {
    /** Bloco nas configurações rápidas. o: {label, subtitle, action, active, slot, add} -> {slot, added?}. O toque abre o app com Quil.app.onLaunch(action). */
    set: function (o) { return call('tiles.set', o || {}); },
    remove: function (slot) { return call('tiles.remove', { slot: slot }).then(function (r) { return r.removed; }); },
    /** {tiles: [{slot, label, ...}], free: [slots livres]} */
    list: function () { return call('tiles.list'); }
  };
