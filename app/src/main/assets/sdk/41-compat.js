  // ============================================================ Compatibilidade: a prova de que um programa rodou neste aparelho (4.13.0)
  // O registro é só do próprio app e chega no máximo a "iniciou". "Jogável" e "validado" são afirmações da pessoa, feitas na tela do Quil.
  ext.compat = {
    /** {engine, opened, seconds?, failure?, setup?, id?}: uma linha por vez que o programa foi aberto. Com o `id` devolvido antes, atualiza aquela linha. */
    record: function (r) { return call('compat.record', r || {}); },
    /** As provas deste app, da mais nova para a mais antiga. */
    list: function () { return call('compat.list', {}).then(function (r) { return r.records; }); }
  };
