  // ============================================================ Interface do Quil feita por um app (4.12.0)
  // O app declara a permissão `interface`, desenha a tela que abre pelo ícone do Quil e chama ready() com as ações que oferece. Importar,
  // permissões, exportar e ajustes são telas do Quil: peça com native(). Se ready() não vier em 12 s, se faltar uma ação essencial ou se a
  // página cair, a interface original volta sozinha.

  ext.interface = (function () {
    function organize(op, o) { return call('interface.organize', Object.assign({ op: op }, o)); }
    function ids(a) { return (Array.isArray(a) ? a : [a]).map(function (x) { return typeof x === 'object' && x ? x.id : String(x); }); }
    return {
      /** {active, trial, running, essential: [ações que ready() exige], screens: [telas de native()]}. */
      status: function () { return call('interface.status'); },
      /** Pede para ESTE app ser a interface: confirmação, 30 segundos de experiência e só fica se a pessoa aceitar. */
      apply: function () { return call('interface.apply'); },
      /** Chame quando a tela já funciona. o.actions: lista (ou objeto com as funções) de open, search, import, organize, update, export e original. */
      ready: function (o) { var a = o && o.actions || []; return call('interface.ready', { actions: Array.isArray(a) ? a : Object.keys(a) }); },
      /** {apps: [{id, name, version, description, favorite, folder, order, installedAt, updatedAt, openedAt, size, hasIcon, hasScreen, self}], folders: [{id, name, emoji, parent}]}. */
      apps: function () { return call('interface.apps'); },
      /** Imagem do app como data URL (ou null). kind: 'icon' (padrão) ou 'screen' (a última tela, se houver). */
      picture: function (id, kind) { return call('interface.picture', { id: id, kind: kind || 'icon' }).then(function (r) { return r.data; }); },
      open: function (id) { return call('interface.open', { id: id }); },
      /** Abre uma tela do Quil: 'import', 'update', 'details' e 'export' (com o id do app), 'permissions', 'settings', 'processes', 'models', 'tools', 'widgets', 'launchers', 'limitations', 'feedback', 'skill', 'agent', 'help', 'about', 'original'. */
      native: function (screen, id) { return call('interface.native', { screen: screen, id: id }); },
      favorite: function (apps, on) { return organize('favorite', { apps: ids(apps), on: on !== false }); },
      /** Move para a pasta (null = fora de pastas). */
      move: function (apps, folder) { return organize('move', { apps: ids(apps), folder: folder || '' }); },
      reorder: function (apps) { return organize('reorder', { apps: ids(apps) }); },
      createFolder: function (o) { return organize('create', { name: o.name, emoji: o.emoji || '', parent: o.parent || '' }).then(function (r) { return r.id; }); },
      renameFolder: function (id, o) { return organize('rename', { folder: id, name: o.name, emoji: o.emoji || '' }); },
      moveFolder: function (id, parent) { return organize('moveFolder', { folder: id, parent: parent || '' }); },
      /** Desfaz a pasta: os apps dela sobem um nível, nenhum é apagado. */
      removeFolder: function (id) { return organize('remove', { folder: id }); },
      /** fn() quando apps, pastas ou favoritos mudam -> {stop()}. */
      onChange: function (fn) { return subscribe('interface.watch', {}, function (ev) { if (ev === 'change') fn(); }); }
    };
  })();
