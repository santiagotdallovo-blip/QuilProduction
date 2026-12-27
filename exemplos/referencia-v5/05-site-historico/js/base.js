// Base comum das apps de referência V5 (igual em todas): estados visíveis, erros com e.code e e.message,
// aviso fora do Quil, botão de feedback, caso negativo executável e navegação por teclado/controle (setas).
window.UI = (function () {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const temQuil = typeof window.Quil === 'object' && window.Quil !== null;

  /** Mostra um estado visível: carregando | vazio | recusa | falha | ok | info. */
  function status(id, tipo, texto) {
    const el = $(id);
    if (!el) return;
    el.dataset.tipo = tipo;
    el.textContent = texto;
  }
  /** Sempre "código: mensagem", para quem lê o erro saber o que aconteceu. */
  function erroTexto(e) {
    if (!e) return 'erro: desconhecido';
    return (e.code || e.name || 'erro') + ': ' + (e.message || String(e));
  }
  const RECUSAS = ['permission_denied', 'android_permission_denied', 'android_special_permission_needed', 'not_allowed', 'auth_failed', 'trusted_mode_off'];
  const ENTRADA = ['not_found', 'bad_args', 'bad_path', 'bad_type'];
  function tipoDoErro(e) {
    if (e && e.code === 'cancelled') return 'info';
    // entrada que não existe ou não serve (arquivo, modelo, argumento): o usuário corrige; não é defeito do app
    if (e && ENTRADA.includes(e.code)) return 'entrada';
    return e && RECUSAS.includes(e.code) ? 'recusa' : 'falha';
  }
  /** Falha tratada: estado na tela + registro na central Feedback e Erros (menos cancelamento e recusa). */
  function falha(id, e, onde) {
    const tipo = tipoDoErro(e);
    const dica = tipo === 'recusa' ? ' — permita em Detalhes do app, no Quil, e toque de novo.'
      : tipo === 'info' ? ' — nada foi alterado.' : tipo === 'entrada' ? ' — confira o que foi informado; nada foi alterado.' : ' — toque de novo para tentar outra vez.';
    status(id, tipo === 'entrada' ? 'recusa' : tipo, (tipo === 'recusa' ? 'Recusado: ' : tipo === 'info' ? 'Cancelado: ' : tipo === 'entrada' ? 'Não deu: ' : 'Falhou: ') + erroTexto(e) + dica);
    if (temQuil && Quil.errors && tipo === 'falha') Quil.errors.report(e, { code: onde || 'app' }).catch(() => {});
    return tipo;
  }
  /** Liga um botão a uma ação assíncrona; desativa enquanto roda (evita toque duplo). */
  function liga(id, fn) {
    const b = $(id);
    if (!b) return;
    b.addEventListener('click', async () => {
      if (b.disabled) return;
      b.disabled = true;
      b.setAttribute('aria-busy', 'true');
      try { await fn(); } catch (e) { console.error(e); } finally { b.disabled = false; b.removeAttribute('aria-busy'); }
    });
  }
  /** Preenche uma lista; sem itens mostra o estado vazio. fmt(item, li) pode devolver texto ou montar o li. */
  function lista(id, itens, vazio, fmt) {
    const ul = $(id);
    if (!ul) return;
    ul.textContent = '';
    if (!itens || !itens.length) {
      const li = document.createElement('li');
      li.className = 'vazio';
      li.textContent = vazio;
      ul.appendChild(li);
      return;
    }
    for (const it of itens) {
      const li = document.createElement('li');
      const r = fmt ? fmt(it, li) : String(it);
      if (typeof r === 'string') li.textContent = r;
      ul.appendChild(li);
    }
  }
  /** Botão auxiliar dentro de listas. */
  function botao(texto, fn, classe) {
    const b = document.createElement('button');
    b.type = 'button';
    b.textContent = texto;
    if (classe) b.className = classe;
    b.addEventListener('click', async () => { b.disabled = true; try { await fn(); } finally { b.disabled = false; } });
    return b;
  }
  /**
   * Caso negativo: fn deve REJEITAR com um dos códigos esperados (ou devolver {passou, obtido}).
   * O resultado obtido aparece ao lado do esperado.
   */
  function negativo(codigos, fn) {
    liga('neg-rodar', async () => {
      status('neg-saida', 'carregando', 'Executando o caso negativo…');
      try {
        const r = await fn();
        if (r && typeof r.passou === 'boolean') status('neg-saida', r.passou ? 'ok' : 'falha', (r.passou ? 'CONFERE — ' : 'DIVERGENTE — ') + 'obtido: ' + r.obtido);
        else status('neg-saida', 'falha', 'DIVERGENTE — a chamada deveria falhar, mas resolveu: ' + JSON.stringify(r));
      } catch (e) {
        const confere = !codigos.length || codigos.includes(e.code);
        status('neg-saida', confere ? 'ok' : 'falha', (confere ? 'CONFERE — recusou como esperado. ' : 'DIVERGENTE — recusou com outro código. ') + 'Obtido: ' + erroTexto(e));
      }
    });
  }
  /** Lê o manifesto embutido (para comparar minQuil com a versão do Quil). */
  function manifesto() {
    try { return JSON.parse('{}'); } catch (e) { return {}; }
  }
  function versaoMenor(a, b) {
    const x = String(a).split('.').map(Number), y = String(b).split('.').map(Number);
    for (let i = 0; i < 3; i++) { if ((x[i] || 0) !== (y[i] || 0)) return (x[i] || 0) < (y[i] || 0); }
    return false;
  }
  // Setas (teclado, controle remoto de TV e D-pad de controle) movem o foco entre os controles da página.
  function focaveis() {
    return [...document.querySelectorAll('button, input, select, textarea, a[href], [tabindex="0"]')]
      .filter((el) => !el.disabled && !el.hidden && el.offsetParent !== null);
  }
  document.addEventListener('keydown', (ev) => {
    if (!['ArrowDown', 'ArrowUp'].includes(ev.key)) return;
    const alvo = document.activeElement;
    if (alvo && (alvo.tagName === 'TEXTAREA' || alvo.tagName === 'SELECT' || (alvo.tagName === 'INPUT' && alvo.type !== 'checkbox' && alvo.type !== 'radio'))) return;
    const lista2 = focaveis();
    if (!lista2.length) return;
    const i = lista2.indexOf(alvo);
    const prox = ev.key === 'ArrowDown' ? lista2[Math.min(lista2.length - 1, i + 1)] : lista2[Math.max(0, i - 1)];
    if (prox) { prox.focus(); ev.preventDefault(); }
  });
  function iniciar() {
    const aviso = $('aviso-quil');
    const fb = $('feedback');
    if (!temQuil) {
      // Fora do Quil (navegador comum): explica e desativa o que depende do Quil; os botões data-livre continuam.
      aviso.hidden = false;
      aviso.textContent = 'Este app foi feito para o Quil Production. Fora dele (navegador comum) as funções do Quil não existem: '
        + 'importe o arquivo no Quil para usar. Os botões que dependem do Quil ficam desativados.';
      document.querySelectorAll('button:not([data-livre])').forEach((b) => { b.disabled = true; });
      if (fb) fb.hidden = true;
      return false;
    }
    const m = manifesto();
    if (m.minQuil && Quil.version && versaoMenor(Quil.version, m.minQuil)) {
      aviso.hidden = false;
      aviso.textContent = 'Este app pede o Quil ' + m.minQuil + ' ou mais novo; este é o ' + Quil.version + '. Atualize o Quil: algumas funções vão falhar.';
    }
    if (fb) {
      if (!Quil.feedback) fb.hidden = true;
      else fb.addEventListener('click', () => Quil.feedback.open({ screen: document.title }).catch((e) => { aviso.hidden = false; falha('aviso-quil', e, 'feedback'); }));
    }
    return true;
  }
  return { $, temQuil, status, erroTexto, falha, liga, lista, botao, negativo, iniciar };
})();
