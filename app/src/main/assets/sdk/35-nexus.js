  // ============================================================ Nexus: ferramentas entre apps (V5 F01/F02)
  // Quil.nexus: um app executa a ferramenta que OUTRO app declarou em quil.exports.json, com o usuário escolhendo quem atende.
  // Exige a permissão `nexus` (menos exports(), que só lê o que ESTE app oferece). O Quil nunca escolhe sozinho entre dois
  // provedores, nunca repete uma chamada e nunca troca de provedor no meio. Revogar a permissão (de quem chama ou do provedor),
  // remover ou desligar o provedor interrompe a chamada com um erro claro (permission_denied, revoked, provider_gone...).

  ext.nexus = (function () {
    function newId() {
      var s = 'c' + Date.now().toString(36);
      while (s.length < 18) s += Math.floor(Math.random() * 36).toString(36);
      return s;
    }

    function list(o) {
      o = o || {};
      return call('nexus.list', { tool: o.tool, onlyReady: !!o.onlyReady, schemas: !!o.schemas });
    }

    /**
     * Executa. Devolve {output, provider:{id,name,version}, tool:{id,version,title}, callId, ms, binding}.
     *
     * Arquivos emprestados (o.files): o handle (texto), o objeto de Quil.files.pick ({handle, ...}) ou {path} de um arquivo da
     * pasta privada do PRÓPRIO app; os {path} são abertos aqui (fs.openRead) e fechados quando a chamada termina.
     *
     * Cancelamento (o.signal): antes do envio ao provedor, o sinal é conferido antes e depois de cada abertura e logo antes do
     * envio; cancelado nessa fase, a chamada termina com `cancelled`, NENHUM pedido de execução sai e os handles que esta função
     * abriu (inclusive um que chegue depois do cancelamento) são fechados. Depois do envio, o cancelamento pede ao Quil que
     * interrompa o provedor: o erro diz se a ferramenta já tinha começado (efeitos que ela já fez não são desfeitos).
     */
    function invoke(tool, input, o) {
      o = o || {};
      var id = o.callId || newId();
      var sid = 'nx_' + id;
      var signal = o.signal;
      if (signal && signal.aborted) return Promise.reject(QuilError('cancelled', 'Chamada cancelada antes de começar: nada foi enviado ao provedor'));
      var files = o.files || null;
      var keys = files ? Object.keys(files) : [];
      return new Promise(function (resolve, reject) {
        var phase = 'preparing'; // preparing → dispatched → finished
        var opened = [];
        var closed = false;
        var handles = files ? {} : undefined;
        function closeHandle(h) { call('files.close', { handle: h }).catch(function () {}); }
        function closeAll() {
          if (closed) return;
          closed = true;
          opened.forEach(closeHandle);
        }
        function onAbort() {
          if (phase === 'preparing') {
            finish(false, QuilError('cancelled', 'Chamada cancelada antes de ser enviada ao provedor: nada foi executado'));
          } else if (phase === 'dispatched') {
            call('nexus.cancel', { callId: id }).catch(function () {});
          }
        }
        function finish(ok, value) {
          if (phase === 'finished') return;
          phase = 'finished';
          unlisten(sid);
          if (signal && signal.removeEventListener) signal.removeEventListener('abort', onAbort);
          closeAll();
          if (ok) resolve(value); else reject(value);
        }
        if (typeof o.onProgress === 'function') {
          listen(sid, function (ev, d) {
            if (ev !== 'nexus.progress') return;
            try { o.onProgress({ fraction: d.fraction, text: d.text }); } catch (e) { console.error('Quil: erro no onProgress', e); }
          });
        }
        if (signal && signal.addEventListener) signal.addEventListener('abort', onAbort);
        function cancelledNow() {
          if (phase !== 'preparing') return true;
          if (signal && signal.aborted) { onAbort(); return true; }
          return false;
        }
        function dispatch() {
          if (cancelledNow()) return;
          phase = 'dispatched';
          call('nexus.invoke', {
            tool: String(tool), input: input == null ? {} : input, provider: o.provider, files: handles, timeoutMs: o.timeoutMs, callId: id
          }).then(function (r) { finish(true, r); }, function (e) { finish(false, e); });
        }
        function step(i) {
          if (cancelledNow()) return;
          if (i >= keys.length) return dispatch();
          var k = keys[i];
          var v = files[k];
          if (typeof v === 'string') { handles[k] = v; return step(i + 1); }
          if (v && typeof v.handle === 'string') { handles[k] = v.handle; return step(i + 1); }
          if (v && typeof v.path === 'string') {
            call('fs.openRead', fsp(v.path, v)).then(function (info) {
              // a resposta chegou depois do cancelamento (ou de outro erro): o handle é nosso e é fechado já
              if (closed || phase !== 'preparing') { closeHandle(info.handle); return; }
              opened.push(info.handle);
              handles[k] = info.handle;
              step(i + 1);
            }, function (e) { finish(false, e); });
            return;
          }
          handles[k] = '';
          step(i + 1);
        }
        step(0);
      });
    }

    return {
      /** Ferramentas dos OUTROS apps: {revision, generatedAt, tools:[{id, version, title, description, app, status, ready, reason, effects, network, permissions, cost, chosen, ...}]}. */
      list: list,
      /** Uma ferramenta em detalhe: provedores, esquemas, o que já foi medido e a escolha atual -> {tool, providers, binding}. */
      inspect: function (tool, o) { o = o || {}; return call('nexus.inspect', { tool: String(tool), provider: o.provider }); },
      /** Pergunta AGORA ao usuário qual app atende a ferramenta (mesmo que já haja escolha) -> {provider, tool, binding, remembered}. */
      choose: function (tool, o) { o = o || {}; return call('nexus.choose', { tool: String(tool), provider: o.provider }); },
      /** Executa a ferramenta. o: {provider, files:{campo: handle | arquivo escolhido | {path}}, timeoutMs, signal, onProgress, callId}. */
      invoke: invoke,
      /** Interrompe uma chamada em andamento (o AbortSignal de invoke faz o mesmo). */
      cancel: function (callId) { return call('nexus.cancel', { callId: String(callId) }).then(function (r) { return r.cancelled; }); },
      /** As escolhas guardadas deste app: [{tool, provider, providerName, version, networkAccepted, at}]. */
      bindings: function () { return call('nexus.bindings').then(function (r) { return r.bindings; }); },
      /** Desfaz a escolha de uma ferramenta (a próxima chamada pergunta de novo). */
      unbind: function (tool) { return call('nexus.unbind', { tool: String(tool) }).then(function (r) { return r.removed; }); },
      /** Chamadas deste app: [{id, at, tool, provider, providerName, version, ok, code, ms}]. o: {tool, provider, limit}. */
      history: function (o) { o = o || {}; return call('nexus.history', { tool: o.tool, provider: o.provider, limit: o.limit }).then(function (r) { return r.calls; }); },
      /** Avisa a cada mudança do catálogo: fn({revision, changes:[{kind, app, tool, detail}]}) -> {stop}. */
      watch: function (fn) { return subscribe('nexus.watch', {}, function (ev, d) { if (ev === 'nexus.catalog') fn(d); }); },
      /** O que ESTE app oferece, como o Quil leu do pacote (sem permissão): {declares, enabled, tools, problems, revision}. */
      exports: function () { return call('nexus.exports'); }
    };
  })();
