  // ============================================================ entrar com um perfil do Quil (4.12.0, sem servidor e sem permissão)
  // O usuário escolhe (ou cria) um perfil numa tela do próprio Quil. O id é só deste app; o token ES256 pode ser conferido num servidor, se houver.

  function loginUser(r) {
    var u = r.user, prefix = 'quil-user:' + u.id + ':';
    var svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle cx="32" cy="32" r="32" fill="#e8def8"/><text x="32" y="43" font-size="34" text-anchor="middle">' + u.emoji.replace(/[<&]/g, '') + '</text></svg>';
    var out = {
      id: u.id, name: u.name, emoji: u.emoji, locked: u.locked, picture: 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg),
      /** Dados deste usuário neste aparelho (JSON); outro perfil no mesmo app vê os dele. */
      storage: {
        get: function (k, padrao) { var v = localStorage.getItem(prefix + k); if (v === null) return padrao === undefined ? null : padrao; try { return JSON.parse(v); } catch (_) { return padrao === undefined ? null : padrao; } },
        set: function (k, v) { localStorage.setItem(prefix + k, JSON.stringify(v === undefined ? null : v)); },
        remove: function (k) { localStorage.removeItem(prefix + k); },
        keys: function () { return Object.keys(localStorage).filter(function (k) { return k.indexOf(prefix) === 0; }).map(function (k) { return k.slice(prefix.length); }).sort(); },
        clear: function () { out.storage.keys().forEach(out.storage.remove); }
      },
      /** Token novo -> {token, publicKey, keyId, expiresAt}. o: {nonce, audience, ttl (segundos, 3600)} */
      getToken: function (o) { return call('login.token', o || {}); },
      /** Pede o PIN ou a digital do perfil de novo e devolve um token com amr preenchido. Sem bloqueio no perfil: erro no_lock. */
      verify: function (o) { return call('login.verify', o || {}); },
      logout: logout
    };
    if (r.token) { out.token = r.token; out.publicKey = r.publicKey; out.keyId = r.keyId; out.expiresAt = r.expiresAt; out.fresh = r.fresh; }
    return out;
  }
  function logout() { return sessionLink.leave().then(function () { return call('login.logout'); }).then(function () { loginEvents.emit('change', null); sessionLink.enter(); }); }
  var loginEvents = new Emitter();

  /**
   * `const user = await Quil.login();` — quem já entrou volta direto; senão o Quil mostra a tela de perfis. Cancelar rejeita com code 'cancelled'.
   * o: {switchUser: true (trocar de perfil), nonce, audience, ttl}. Devolve {id, name, emoji, picture, storage, token, publicKey, verify(), getToken(), logout()}.
   */
  function login(o) {
    return sessionLink.leave().then(function () { return call('login.open', o || {}); }).then(function (r) {
      var u = loginUser(r);
      if (r.fresh) { loginEvents.emit('change', u); sessionLink.enter(); }
      return u;
    });
  }
  /** Quem está conectado (ou null), sem mostrar nada. */
  login.current = function () { return call('login.current').then(function (r) { return r.user ? loginUser(r) : null; }); };
  login.logout = logout;
  /** on('change', user | null) */
  login.on = function (ev, fn) { loginEvents.on(ev, fn); return login; };
  login.off = function (ev, fn) { loginEvents.off(ev, fn); return login; };
  ext.login = login;

