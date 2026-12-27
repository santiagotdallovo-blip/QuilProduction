(function () {
  'use strict';
  const { $, status, falha, liga, lista, negativo } = UI;
  const dentro = UI.iniciar();

  // ------------------------------------------------------------------ SPA (roteador por hash; funciona sem servidor)
  const ROTAS = {
    '/': { titulo: 'Sociedade Histórica de Vila Serena', html: '<p>Site histórico fictício convertido em app do Quil: páginas antigas com nomes acentuados, uma SPA com rotas por <code>#</code>, links antigos redirecionados e tudo offline.</p>' },
    '/linha-do-tempo': { titulo: 'Linha do tempo', html: '<ul class="itens"><li>1871 — inauguração da estação São João</li><li>1923 — coreto da praça</li><li>1958 — biblioteca municipal</li><li>1994 — acervo digitalizado</li><li>2026 — site vira app do Quil</li></ul>' },
    '/acervo': { titulo: 'Acervo', html: '<p>Fotografias (ilustrações fictícias) na página antiga <a href="páginas/acervo-fotográfico.html">acervo-fotográfico.html</a>.</p>' },
  };
  // mapa de links antigos -> novos (o site antigo era ASP/HTML sem acentos)
  const ANTIGOS = {
    'noticias.asp?id=12': '#/linha-do-tempo',
    'historia.html': 'páginas/história.html',
    'acervo/fotos.htm': 'páginas/acervo-fotográfico.html',
    'default.asp': '#/',
  };
  function rota() {
    let h = decodeURIComponent(location.hash.replace(/^#/, '')) || '/';
    if (h.startsWith('/antigo/')) { redirecionar(h.slice(8)); return; }
    const r = ROTAS[h];
    $('vista-t').textContent = r ? r.titulo : 'Página não encontrada (404 histórica)';
    $('vista').innerHTML = r ? r.html : '<p>O endereço <code>' + h.replace(/</g, '&lt;') + '</code> não existe neste site. Use o menu acima.</p>';
    $('vista').dataset.rota = r ? h : '404';
  }
  function redirecionar(antigo) {
    const limpo = antigo.trim().replace(/^https?:\/\/[^/]+\//i, '').replace(/^\//, '');
    const novo = ANTIGOS[limpo];
    if (!novo) { status('antigo-estado', 'vazio', 'Sem correspondência para "' + limpo + '": a página foi removida do site antigo.'); location.hash = '#/nao-existe'; return; }
    status('antigo-estado', 'ok', '"' + limpo + '" → ' + novo);
    if (novo.startsWith('#')) location.hash = novo; else location.href = novo;
  }
  window.addEventListener('hashchange', rota);
  rota();
  lista('mapa', Object.entries(ANTIGOS), 'Sem mapa.', (e) => e[0] + ' → ' + e[1]);
  liga('abrir-antigo', async () => redirecionar($('antigo').value));

  // ------------------------------------------------------------------ offline: nenhum recurso externo
  liga('off-verificar', async () => {
    const externos = [...document.querySelectorAll('[src], link[href]')].map((el) => el.getAttribute('src') || el.getAttribute('href')).filter((u) => /^(https?:)?\/\//i.test(u));
    status('off-estado', externos.length ? 'falha' : 'ok', externos.length ? 'Recursos externos encontrados: ' + externos.join(', ') : 'Nenhum recurso externo: o site funciona sem internet (conexão agora: ' + (navigator.onLine ? 'ligada' : 'desligada') + ').');
  });

  if (!dentro) return;

  // ------------------------------------------------------------------ ZIP com acentos
  const ARQS = {
    'acervo-zip/Ação de Graças 1923.txt': 'Festa fictícia na praça, 1923.',
    'acervo-zip/Fotografias/Praça São João.txt': 'Legenda fictícia: coreto recém-construído.',
    'acervo-zip/Mapa Ñandú — 1890.txt': 'Mapa fictício com travessão e ñ no nome.',
  };
  const ZIP = 'exportacao/acervo-histórico.zip';
  liga('zip-testar', async () => {
    status('zip-estado', 'carregando', 'Criando arquivos, compactando e conferindo…');
    try {
      for (const [p, t] of Object.entries(ARQS)) await Quil.fs.writeText(p, t);
      await Quil.fs.mkdir('exportacao');
      const c = await Quil.archive.create('acervo-zip', ZIP, { format: 'zip' });
      const l = await Quil.archive.list(ZIP);
      if (await Quil.fs.exists('conferencia')) await Quil.fs.remove('conferencia', { recursive: true });
      const x = await Quil.archive.extract(ZIP, 'conferencia');
      const linhas = [];
      let erros = 0;
      for (const [p, t] of Object.entries(ARQS)) {
        const nome = p.replace(/^acervo-zip\//, '');
        const entrada = l.entries.find((e) => e.name.endsWith(nome));
        const extraido = entrada ? 'conferencia/' + entrada.name : null;
        const igual = extraido && (await Quil.fs.exists(extraido)) && (await Quil.fs.readText(extraido)) === t;
        if (!igual) erros++;
        linhas.push((igual ? 'OK  ' : 'ERRO ') + nome + (entrada ? ' (no ZIP: ' + entrada.name + ')' : ' — ausente no ZIP'));
      }
      lista('zip-lista', linhas, 'Nada conferido.');
      status('zip-estado', erros ? 'falha' : 'ok', 'ZIP ' + l.format + ': ' + c.files + ' arquivo(s), ' + c.size + ' bytes; extraídos ' + x.files + (x.skipped.length ? ', ignorados: ' + x.skipped.join(', ') : '') + '. ' + (erros ? erros + ' divergência(s) de nome/conteúdo.' : 'Todos os nomes acentuados e conteúdos conferem.'));
    } catch (e) { falha('zip-estado', e, 'zip'); }
  });
  liga('zip-salvar', async () => {
    try {
      if (!(await Quil.fs.exists(ZIP))) { status('zip-estado', 'vazio', 'Crie o ZIP primeiro.'); return; }
      const r = await Quil.files.save(await Quil.fs.readBytes(ZIP), { name: 'acervo-histórico.zip', mime: 'application/zip' });
      status('zip-estado', 'ok', 'ZIP salvo em ' + (r.path || 'local escolhido') + '.');
    } catch (e) { falha('zip-estado', e, 'salvar-zip'); }
  });

  negativo(['not_found', 'bad_archive'], () => Quil.archive.list('exportacao/arquivo-que-nunca-existiu.zip'));
})();
