  // ============================================================ Feedback e Erros (central local do Quil, item 42-45)
  // Tudo fica no aparelho. Erros não tratados da página vão sozinhos para a central (com o rastro); o app pode
  // registrar os seus com Quil.errors.report e abrir o formulário nativo com Quil.feedback.open().

  var SEVERITIES = ['TRACE', 'DEBUG', 'INFO', 'WARNING', 'ERROR', 'CRITICAL'];
  var autoReported = 0, autoWindow = 0, lastAuto = '';

  function errorParams(err, o) {
    o = o || {};
    var e = err;
    if (e && typeof e === 'object' && 'reason' in e && !(e instanceof Error)) e = e.reason; // PromiseRejectionEvent
    var p = {
      message: e && e.message ? String(e.message) : String(e === undefined ? 'erro sem mensagem' : e),
      name: e && e.name ? String(e.name) : undefined,
      stack: e && e.stack ? String(e.stack) : undefined,
      code: o.code || (e && e.code ? String(e.code) : undefined),
      severity: o.severity ? String(o.severity).toUpperCase() : undefined,
      title: o.title, operationId: o.operationId, context: o.context, file: o.file, line: o.line, column: o.column,
      kind: o.kind || 'manual', auto: !!o.auto, url: location.href
    };
    if (p.severity && SEVERITIES.indexOf(p.severity) < 0) p.severity = 'ERROR';
    return p;
  }

  /** Erro automático: no máximo 30 por minuto e sem repetir o mesmo seguido (a central também junta repetidos). */
  function autoReport(err, o) {
    var now = Date.now();
    if (now - autoWindow > 60000) { autoWindow = now; autoReported = 0; }
    if (++autoReported > 30) return;
    var p = errorParams(err, Object.assign({ auto: true }, o));
    var key = p.message + '|' + (p.file || '') + '|' + (p.line || '');
    if (key === lastAuto) return;
    lastAuto = key;
    call('errors.report', p).catch(function () { /* a central nunca derruba o app */ });
  }

  if (typeof window.addEventListener === 'function') window.addEventListener('error', function (ev) {
    // erro de carregamento de <img>/<script> chega sem ev.error
    if (ev.error === undefined && ev.target && ev.target !== window && ev.target.tagName) {
      autoReport(new Error('Falha ao carregar ' + ev.target.tagName.toLowerCase() + ': ' + (ev.target.src || ev.target.href || '')), { kind: 'resource', severity: 'WARNING' });
      return;
    }
    // erro de script de outra origem chega mascarado ("Script error.", sem detalhes): o console do WebView registra esse
    if (!ev.error && /^Script error\.?$/.test(String(ev.message || ''))) return;
    // conselho do navegador (uma medida ficou para o quadro seguinte), não falha do app
    if (!ev.error && /^ResizeObserver loop /.test(String(ev.message || ''))) return;
    autoReport(ev.error || ev.message, { kind: 'error', file: ev.filename, line: ev.lineno, column: ev.colno });
  }, true);
  if (typeof window.addEventListener === 'function') window.addEventListener('unhandledrejection', function (ev) {
    var r = ev.reason;
    // permissão negada pelo usuário não é defeito do app
    if (r && r.name === 'QuilError' && (r.code === 'permission_denied' || r.code === 'cancelled')) return;
    autoReport(r, { kind: 'unhandledrejection' });
  });

  ext.errors = {
    /** Registra um erro tratado pelo app. o: {severity, code, title, operationId, context} */
    report: function (err, o) { return call('errors.report', errorParams(err, o)); },
    /** Roda fn; se lançar (ou a promessa falhar), registra e repassa o erro. */
    capture: function (fn, o) {
      try {
        var r = fn();
        return Promise.resolve(r).catch(function (e) { ext.errors.report(e, o).catch(function () {}); throw e; });
      } catch (e) {
        ext.errors.report(e, o).catch(function () {});
        return Promise.reject(e);
      }
    }
  };

  ext.feedback = {
    /** Abre o formulário nativo do Quil. prefill: {type, title, description, screen, steps, ...} -> {sent, id?} */
    open: function (prefill) { return call('feedback.open', { prefill: prefill || {} }); },
    /** Envia sem formulário (o app montou a tela). f: {type, title, description, priority, rating, screen, steps, expected, observed, includeLogs, context} */
    send: function (f) { return call('feedback.send', f || {}); },
    /** Botão flutuante "Feedback" (opcional). o: {label, position: 'bottom-right'|'bottom-left'|'top-right'|'top-left', prefill} */
    button: function (o) {
      o = o || {};
      var b = document.createElement('button');
      b.type = 'button';
      b.textContent = o.label || 'Feedback';
      b.setAttribute('aria-label', 'Enviar feedback');
      var pos = String(o.position || 'bottom-right').split('-');
      b.style.cssText = 'position:fixed;z-index:2147483000;padding:8px 14px;border-radius:18px;border:0;font:600 13px system-ui,sans-serif;' +
        'background:#3d5afe;color:#fff;box-shadow:0 2px 8px rgba(0,0,0,.35);opacity:.92;' + pos[0] + ':calc(12px + env(safe-area-inset-' + pos[0] + '));' +
        (pos[1] || 'right') + ':12px';
      b.addEventListener('click', function () { ext.feedback.open(o.prefill).catch(function (e) { console.warn('Quil.feedback', e); }); });
      (document.body || document.documentElement).appendChild(b);
      return { element: b, remove: function () { b.remove(); } };
    }
  };

  function writeLog(level) {
    return function (message, data, o) {
      return call('logs.write', { level: level, message: String(message), data: data === undefined ? null : data, code: o && o.code, operationId: o && o.operationId });
    };
  }
  // completa o Quil.logs que já existe (read/add do registro de atividade)
  ext.logs = Object.assign(ext.logs || {}, {
    /** Log persistente na central: level trace|debug|info|warn|error|critical */
    write: function (level, message, data, o) { return writeLog(String(level))(message, data, o); },
    info: writeLog('info'),
    warn: writeLog('warn'),
    error: writeLog('error')
  });

  ext.diagnostics = {
    /** Registros DESTE app. o: {categories: ['error','log','feedback','crash','runtime','webview','sdk'], minSeverity, states, text, limit} */
    list: function (o) { return call('diagnostics.list', o || {}).then(function (r) { return r.records; }); },
    /** {critical, openErrors, pendingFeedback, total} */
    summary: function () { return call('diagnostics.summary'); },
    /** Notas de desenvolvimento importadas (quil.development.json), por versão. */
    notes: function () { return call('diagnostics.notes').then(function (r) { return r.versions; }); }
  };
  // nomes pedidos na especificação: atalhos da mesma central
  ext.crashes = {
    /** Quedas da página e falhas de processo DESTE app (category crash/webview). */
    list: function (o) { return ext.diagnostics.list(Object.assign({}, o, { categories: ['crash', 'webview'] })); }
  };
  ext.developerNotes = {
    /** Mesmo que Quil.diagnostics.notes(). */
    list: function () { return ext.diagnostics.notes(); }
  };
