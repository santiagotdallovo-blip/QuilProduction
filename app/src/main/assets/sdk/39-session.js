  // ============================================================ Continuidade: a sessão do app em outro aparelho (4.12.0; por pessoa desde a 4.13.0)
  // Quil.fs, Quil.sql e o que o navegador guarda (localStorage, IndexedDB, arquivos, caches, cookies) vão junto sozinhos. O que está na tela ou só na
  // memória precisa ser guardado aqui: onSave devolve o estado, onRestore recebe. O Quil chama onSave ao esconder o app, antes de enviar e antes de
  // trocar de perfil. Cada pessoa que entra com Quil.login tem a sessão dela.

  var sessionLink = null; // o que Quil.login precisa avisar
  ext.session = (function () {
    var saver = null, restorer = null, busy = null, bound = false, person, turn = 0, came = null, errors = new Emitter();
    // guardar sozinho só depois de a sessão anterior ter sido entregue: antes disso, esconder o app gravaria a tela vazia por cima dela
    var ready = true;
    function fail(e) {
      if (e && e.code === 'changed') return;
      var err = { code: e && e.code || 'error', message: String(e && e.message || e) };
      call('session.problem', err).catch(function () {});
      console.warn('Quil.session: ' + err.message);
      errors.emit('error', err);
    }
    function store(state) {
      var p = { state: state === null ? null : { app: state === undefined ? null : state } };
      if (person !== undefined) p.person = person;
      try { JSON.stringify(p); } catch (e) { throw new TypeError('A sessão precisa caber em JSON: ' + e.message); }
      return call('session.save', p);
    }
    function save(state) {
      if (arguments.length && state !== undefined) return Promise.resolve(state).then(store).catch(function (e) { fail(e); throw e; });
      // um onSave demorado não roda duas vezes ao mesmo tempo
      return busy || (busy = Promise.resolve().then(function () { return saver ? saver() : undefined; }).then(store).catch(function (e) { fail(e); throw e; }).finally(function () { busy = null; }));
    }
    function bind() { if (bound) return; bound = true; document.addEventListener('visibilitychange', function () { if (document.hidden && saver && ready) save().catch(function () {}); }); }
    function restore(fn, switched) {
      var me = ++turn; ready = false;
      return call('session.load').then(function (r) {
        if (me === turn) person = r.person;
        var state = r.state && r.state.app !== undefined ? r.state.app : null, a = came || (came = r.arrived);
        if (state === null && !a && !switched) return false;
        a = a || {};
        // só depois de o app receber sem erro é que o Quil dá a chegada por entregue; se falhar, ela volta na próxima abertura
        return Promise.resolve(fn(state, { at: r.at, moved: !!a.at, switched: !!switched, from: a.from || null, here: a.here || null, missing: a.missing || [] })).then(function () {
          return r.arrived ? call('session.arrived', { at: r.arrived.at }).then(function () { return true; }) : true;
        });
      }).then(function (ok) { if (me === turn) ready = true; return ok; }, function (e) { fail(e); throw e; });
    }
    sessionLink = {
      /** Vai trocar de pessoa: guarda o trabalho de quem está saindo. */
      leave: function () { return saver && ready ? save().catch(function () {}) : Promise.resolve(); },
      /** Trocou: entrega a sessão de quem entrou. Quem veio depois de outra pessoa e não tem nada guardado recebe null, para começar em branco. */
      enter: function () { var before = person; person = undefined; if (restorer) restore(restorer, !!before).catch(function () {}); }
    };
    return {
      /** fn() -> estado (só o que cabe em JSON, até 2 MB). Chamada ao esconder o app, antes de enviar e antes de trocar de perfil. */
      onSave: function (fn) { saver = fn; bind(); },
      /**
       * fn(estado, {at, moved, switched, from, here, missing}): chamada ao abrir, se houver sessão guardada, e quando outra pessoa entra (switched; estado
       * null = ela não tem nada guardado). moved: chegou de outro aparelho; here: {tier, choices, form, screen, features}; missing: recursos de lá que
       * faltam aqui. Se fn falhar, a sessão continua guardada e o Quil não grava por cima sozinho.
       */
      onRestore: function (fn) { restorer = fn; return restore(fn, false); },
      /** Guarda já: o estado dado, ou o de onSave. save(null) apaga a sessão de quem está usando. */
      save: save,
      /** fn({code, message}): a sessão não pôde ser guardada ou devolvida (too_large, no_space, erro do próprio app). */
      onError: function (fn) { errors.on('error', fn); },
      /** Abre a tela do Quil para continuar em outro aparelho (código na tela ou arquivo). */
      send: function () { return (saver ? save() : Promise.resolve()).then(function () { return call('session.send'); }); }
    };
  })();
