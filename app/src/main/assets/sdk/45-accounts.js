  // ============================================================ contas conectadas (OAuth / OIDC / Google do aparelho)
  // V5 §32–35. O app recebe só um HANDLE (id da conta); o token fica no cofre do Quil e é injetado por accounts.fetch.

  function accountResponse(r) {
    var bytes = typeof r.body === 'string' ? b64ToBytes(r.body) : new Uint8Array(r.body || 0);
    return {
      status: r.status, ok: r.status >= 200 && r.status < 300, headers: r.headers || {}, contentType: r.contentType,
      bytes: function () { return Promise.resolve(bytes); },
      text: function () { return Promise.resolve(dec.decode(bytes)); },
      json: function () { return Promise.resolve().then(function () { return JSON.parse(dec.decode(bytes)); }); },
      blob: function () { return Promise.resolve(new Blob([bytes], { type: r.contentType || 'application/octet-stream' })); }
    };
  }

  function accountFetch(account, url, init) {
    init = init || {};
    var body = init.body;
    var ready = body === undefined || body === null ? Promise.resolve(null)
      : (typeof body === 'object' && !(body instanceof ArrayBuffer) && !ArrayBuffer.isView(body) && !(typeof Blob !== 'undefined' && body instanceof Blob))
        ? Promise.resolve(enc.encode(JSON.stringify(body))) : toBytes(body);
    return ready.then(function (bytes) {
      var headers = Object.assign({}, init.headers || {});
      if (bytes && typeof body === 'object' && !(body instanceof ArrayBuffer) && !ArrayBuffer.isView(body) && !(typeof Blob !== 'undefined' && body instanceof Blob)
        && !Object.keys(headers).some(function (k) { return k.toLowerCase() === 'content-type'; })) headers['Content-Type'] = 'application/json';
      return call('accounts.fetch', { account: typeof account === 'object' ? account.id : account, url: String(url), method: init.method || 'GET', headers: headers, body: bytes });
    }).then(accountResponse);
  }

  ext.accounts = {
    /** Provedores cadastrados (sem segredos) e o estado do Google do aparelho. */
    providers: function () { return call('accounts.providers'); },
    /** Contas que o usuário autorizou para ESTE app: [{id, provider, email, name, scopes, grantedScopes}] */
    list: function () { return call('accounts.list').then(function (r) { return r.accounts; }); },
    /** Seletor de contas do Android ("como um app normal"): {name, type} da conta que o usuário escolher. */
    chooseDevice: function (o) { return call('accounts.chooseDevice', { types: (o && o.types) || ['com.google'] }); },
    /**
     * Propõe um provedor OAuth 2.0/OIDC (o usuário confirma). o: {id, name, issuer (descoberta OIDC) | authorizationEndpoint +
     * tokenEndpoint (+ revocationEndpoint, userinfoEndpoint, jwksUri), clientId, scopes, apiHosts: ['api.exemplo.com', '.exemplo.com']}.
     * O client_id vem do cadastro do app no provedor; o Quil não inventa credenciais.
     */
    addProvider: function (o) { return call('accounts.addProvider', o || {}); },
    /**
     * Conecta (navegador do sistema, PKCE) ou reutiliza uma conta e autoriza este app. o: {provider: 'google' | id,
     * scopes: [...], account?: email (Google) ou id de conta já conectada}. Google: escopos curtos 'drive.file',
     * 'drive.readonly', 'gmail.readonly', 'gmail.send', 'calendar.readonly'... -> conta {id, email, grantedScopes}
     */
    connect: function (o) { return call('accounts.connect', o || {}); },
    /** Chamada à API da conta com o token injetado pelo Quil (só nos hosts da conta). -> {status, ok, headers, json(), text(), bytes(), blob()} */
    fetch: accountFetch,
    /** Este app deixa de usar a conta (a conta continua conectada para os outros). */
    release: function (account) { return call('accounts.release', { account: typeof account === 'object' ? account.id : account }); },
    /** Desconecta e revoga no provedor (o usuário confirma). */
    disconnect: function (account) { return call('accounts.disconnect', { account: typeof account === 'object' ? account.id : account }); }
  };

  // ------------------------------------------------------------------ Google (Drive e Gmail) sobre accounts.fetch

  var DRIVE = 'https://www.googleapis.com/drive/v3';
  var DRIVE_UP = 'https://www.googleapis.com/upload/drive/v3';
  var GMAIL = 'https://gmail.googleapis.com/gmail/v1/users/me';

  function gjson(account, url, init) {
    return accountFetch(account, url, init).then(function (r) {
      if (r.status === 204) return null;
      return r.json().then(function (j) {
        if (!r.ok) throw QuilError('google_' + r.status, (j && j.error && j.error.message) || ('HTTP ' + r.status));
        return j;
      }, function () { if (!r.ok) throw QuilError('google_' + r.status, 'HTTP ' + r.status); return null; });
    });
  }

  function qs(o) {
    return Object.keys(o).filter(function (k) { return o[k] !== undefined && o[k] !== null; })
      .map(function (k) { return encodeURIComponent(k) + '=' + encodeURIComponent(o[k]); }).join('&');
  }

  var FILE_FIELDS = 'id,name,mimeType,size,modifiedTime,createdTime,parents,trashed,webViewLink,iconLink,md5Checksum,owners(displayName,emailAddress)';

  ext.google = {
    drive: {
      /** Arquivos (o: {q, pageSize, pageToken, orderBy, fields, spaces}) -> {files, nextPageToken} */
      list: function (account, o) {
        o = o || {};
        return gjson(account, DRIVE + '/files?' + qs({ q: o.q, pageSize: o.pageSize || 50, pageToken: o.pageToken, orderBy: o.orderBy || 'folder,modifiedTime desc',
          fields: 'nextPageToken,files(' + (o.fields || FILE_FIELDS) + ')', spaces: o.spaces || 'drive' }));
      },
      /** Conteúdo de uma pasta ('root' = Meu Drive). */
      folder: function (account, folderId, o) {
        o = o || {};
        return ext.google.drive.list(account, Object.assign({}, o, { q: "'" + String(folderId || 'root').replace(/\\/g, '\\\\').replace(/'/g, "\\'") + "' in parents and trashed = false" }));
      },
      /** Busca pelo nome e pelo texto (fullText). */
      search: function (account, text, o) {
        var t = String(text).replace(/\\/g, '\\\\').replace(/'/g, "\\'");
        return ext.google.drive.list(account, Object.assign({}, o || {}, { q: "(name contains '" + t + "' or fullText contains '" + t + "') and trashed = false" }));
      },
      /** Metadados de um arquivo. */
      get: function (account, id, fields) { return gjson(account, DRIVE + '/files/' + encodeURIComponent(id) + '?' + qs({ fields: fields || FILE_FIELDS })); },
      /** Baixa o conteúdo (arquivos comuns) -> Uint8Array */
      download: function (account, id) {
        return accountFetch(account, DRIVE + '/files/' + encodeURIComponent(id) + '?alt=media').then(function (r) {
          if (!r.ok) throw QuilError('google_' + r.status, 'download recusado (HTTP ' + r.status + ')');
          return r.bytes();
        });
      },
      /** Exporta Docs/Planilhas/Apresentações (mime: 'application/pdf', 'text/plain', 'text/csv'...) -> Uint8Array */
      exportAs: function (account, id, mime) {
        return accountFetch(account, DRIVE + '/files/' + encodeURIComponent(id) + '/export?' + qs({ mimeType: mime })).then(function (r) {
          if (!r.ok) throw QuilError('google_' + r.status, 'exportação recusada (HTTP ' + r.status + ')');
          return r.bytes();
        });
      },
      /** Cria pasta. */
      createFolder: function (account, name, parentId) {
        return gjson(account, DRIVE + '/files?' + qs({ fields: FILE_FIELDS }), { method: 'POST',
          body: { name: name, mimeType: 'application/vnd.google-apps.folder', parents: parentId ? [parentId] : undefined } });
      },
      /** Envia um arquivo (multipart). data: string | Blob | TypedArray. o: {mimeType, parentId} */
      upload: function (account, name, data, o) {
        o = o || {};
        var boundary = 'quil' + Math.random().toString(36).slice(2);
        return toBytes(data).then(function (bytes) {
          var meta = enc.encode('--' + boundary + '\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n' +
            JSON.stringify({ name: name, parents: o.parentId ? [o.parentId] : undefined, mimeType: o.mimeType }) + '\r\n--' + boundary +
            '\r\nContent-Type: ' + (o.mimeType || 'application/octet-stream') + '\r\n\r\n');
          var tail = enc.encode('\r\n--' + boundary + '--');
          var body = new Uint8Array(meta.length + bytes.length + tail.length);
          body.set(meta, 0); body.set(bytes, meta.length); body.set(tail, meta.length + bytes.length);
          return gjson(account, DRIVE_UP + '/files?' + qs({ uploadType: 'multipart', fields: FILE_FIELDS }), { method: 'POST', body: body,
            headers: { 'Content-Type': 'multipart/related; boundary=' + boundary } });
        });
      },
      /** Renomeia. */
      rename: function (account, id, name) {
        return gjson(account, DRIVE + '/files/' + encodeURIComponent(id) + '?' + qs({ fields: FILE_FIELDS }), { method: 'PATCH', body: { name: name } });
      },
      /** Manda para a lixeira (reversível). */
      trash: function (account, id) {
        return gjson(account, DRIVE + '/files/' + encodeURIComponent(id) + '?' + qs({ fields: 'id,trashed' }), { method: 'PATCH', body: { trashed: true } });
      },
      /** Conta e armazenamento: {user, storageQuota: {limit, usage, usageInDrive, usageInDriveTrash}} */
      about: function (account) { return gjson(account, DRIVE + '/about?' + qs({ fields: 'user(displayName,emailAddress,photoLink),storageQuota' })); }
    },
    gmail: {
      /** {emailAddress, messagesTotal, threadsTotal, historyId} */
      profile: function (account) { return gjson(account, GMAIL + '/profile'); },
      /** Mensagens (o: {q, maxResults, pageToken, labelIds}) -> {messages: [{id, threadId}], nextPageToken} */
      list: function (account, o) {
        o = o || {};
        return gjson(account, GMAIL + '/messages?' + qs({ q: o.q, maxResults: o.maxResults || 20, pageToken: o.pageToken, labelIds: o.labelIds }));
      },
      /** Uma mensagem (format: 'metadata' | 'full' | 'minimal'). */
      get: function (account, id, format) { return gjson(account, GMAIL + '/messages/' + encodeURIComponent(id) + '?' + qs({ format: format || 'metadata' })); },
      /** Envia (precisa do escopo gmail.send). o: {to, subject, text} */
      send: function (account, o) {
        // sem quebras de linha no destinatário: "to" com \r\n injetaria cabeçalhos (Bcc...)
        if (/[\r\n]/.test(String(o.to || ''))) return Promise.reject(QuilError('bad_args', 'destinatário inválido'));
        var mime = 'To: ' + o.to + '\r\nSubject: =?UTF-8?B?' + bytesToB64(enc.encode(o.subject || '')) + '?=\r\nMIME-Version: 1.0\r\n' +
          'Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: base64\r\n\r\n' + bytesToB64(enc.encode(o.text || ''));
        var raw = bytesToB64(enc.encode(mime)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
        return gjson(account, GMAIL + '/messages/send', { method: 'POST', body: { raw: raw } });
      }
    }
  };

