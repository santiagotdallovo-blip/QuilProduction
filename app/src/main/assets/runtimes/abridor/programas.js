// Toca programas de Windows e de DOS importados: escolhe o motor, guarda o que o programa grava, liga toque, teclado e controle, e troca de motor quando um falha.
// Quem importa é o abridor.js; a página do app não precisa saber qual motor está por baixo: todos devolvem a mesma sessão.
const el = (tag, attrs = {}, ...kids) => { const n = document.createElement(tag); for (const [k, v] of Object.entries(attrs)) { if (k.startsWith('on')) n.addEventListener(k.slice(2), v); else if (v === true) n.setAttribute(k, ''); else if (v !== false && v != null) n.setAttribute(k, v); } for (const k of kids.flat()) if (k != null) n.append(k); return n; };
const botao = (rotulo, fn, cls = '') => el('button', { type: 'button', onclick: fn, class: cls }, rotulo);
const url = (p) => 'arquivo/' + p.split('/').map(encodeURIComponent).join('/');
const nomeDe = (p) => p.replace(/[^\w.-]+/g, '_').slice(-80);

export const MOTORES = {
    // medido no emulador em 23/12/2026: abre em 14 s traduzindo o código e em 8 s interpretando; quem precisa de força é jogo
    'windows': { nome: 'Windows para jogos', curto: 'Wine 11 + Boxedwine, traduz o código', runtime: 'windows', bits: [16, 32], offline: true },
    'windows-leve': { nome: 'Windows para programas', curto: 'Wine 11 + Boxedwine, abre mais depressa', runtime: 'windows', bits: [16, 32], offline: true },
    'linux': { nome: 'Windows completo (64 bits)', curto: 'Wine no Linux do Quil, com Direct3D 9 a 12 e som', runtime: 'windows', bits: [32, 64], offline: false },
    'dos': { nome: 'DOSBox', curto: 'js-dos 8', runtime: 'dos', offline: true },
    'dos-completo': { nome: 'DOSBox-X', curto: 'js-dos 8, mais compatível', runtime: 'dos', offline: true },
    'freedos': { nome: 'Computador inteiro (FreeDOS)', curto: 'v86', offline: true },
};
const instalador = (f) => /\.msi$/i.test(f.path) || /instalador/i.test(Object.values(f.details || {}).join(' '));
/** 32 ou 64: o processador escrito no cabeçalho do programa. */
async function bitsDe(u) { try { const v = new DataView(await (await fetch(u, { headers: { Range: 'bytes=0-4095' } })).arrayBuffer()); return v.getUint16(v.getUint32(0x3c, true) + 4, true) === 0x14c ? 32 : 64; } catch { return 64; } }

/** Os motores que servem para o arquivo, o melhor primeiro. */
export function motoresPara(f, jogo, files = []) {
    const win = jogo ? ['windows', 'windows-leve'] : ['windows-leve', 'windows'];
    if (f.kind === 'dos') return ['dos', 'dos-completo', 'freedos'];
    const de64 = (x) => ['x64', 'net', 'arm64'].includes(x.lang);
    // um instalador deixa o programa dentro do Windows: só o motor do Linux o guarda e abre depois. O Direct3D 10 a 12 também só existe nele.
    if (instalador(f) || jogo?.api === 'd3d11' || jogo?.api === 'd3d12') return de64(f) ? ['linux'] : ['linux', ...win];
    if (f.kind === 'batch' && f.chama !== 'dos' && files.some((x) => x.kind === 'windows' && de64(x))) return ['linux'];
    if (f.kind === 'batch') return f.chama === 'dos' ? ['dos', 'dos-completo', 'freedos', ...win, 'linux'] : [...win, 'linux', 'dos', 'freedos'];
    if (f.kind !== 'windows') return [];
    return de64(f) ? ['linux'] : [...win, 'linux'];
}

const APIS = [['d3d12', /\bd3d12(core)?\.dll/i], ['d3d11', /\b(d3d1[01]\w*|dxgi)\.dll/i], ['d3d9', /\b(ddraw|d3d(8|9|im|rm|x9_\d+)?)\.dll/i], ['gl', /\bopengl32\.dll/i]];

/** O programa usa DirectX ou OpenGL? Lê os nomes das bibliotecas que os .exe e .dll pedem (até 24 MB por arquivo). Devolve {api: a principal, ou ''}, ou null. */
async function pedeForca(files) {
    const alvo = /\b(ddraw|d3d(8|9|1[0-2]\w*|im|rm|x\d+_\d+)?|dxgi|opengl32|vulkan-1|glide\dx?|dinput8?|xinput\d_\d|sdl2?|bink(w32)?|fmod\w*|galaxy)\.dll/i, ler = new TextDecoder('latin1'); let achou = false; const apis = new Set();
    for (const f of files.filter((x) => /\.(exe|dll|scr)$/i.test(x.path) && x.size < 24 << 20).sort((a, b) => a.size - b.size).slice(0, 12)) {
        try {
            let t = ler.decode(await (await fetch(f.url || url(f.path))).arrayBuffer()); if (!alvo.test(t)) t = t.replace(/\0/g, ''); // o nome pode estar em 16 bits (LoadLibraryW)
            if (alvo.test(t)) { achou = true; for (const [api, r] of APIS) if (r.test(t)) apis.add(api); }
        } catch { /* segue com os outros */ }
    }
    return achou ? { api: APIS.map(([a]) => a).find((a) => apis.has(a)) || '' } : null;
}

/** Muda quando os arquivos do pacote mudam (uma versão nova do app). */
async function origemDe(config) {
    const h = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(config.files.map((f) => f.path + ':' + f.size).join('\n') + (window.Quil?.app?.version || '')));
    return [...new Uint8Array(h)].slice(0, 12).map((b) => b.toString(16).padStart(2, '0')).join('');
}

/** Um programa "de console" (ou um .bat) também pode abrir janela: jogos fazem isso para mostrar avisos. Sem esta conta, ele rodaria escondido atrás do texto. */
async function abreJanela(file, files) {
    const ler = new TextDecoder('latin1'), texto = async (f) => ler.decode(await (await fetch(url(f.path))).arrayBuffer()); let nomes = [file];
    try {
        if (file.kind === 'batch') { const t = (await texto(file)).toLowerCase(); nomes = files.filter((f) => /\.exe$/i.test(f.path) && t.includes(f.path.split('/').pop().toLowerCase().replace(/\.exe$/, ''))); }
        for (const f of nomes.filter((x) => x.size < 48 << 20).slice(0, 6)) if (/\b(CreateWindowEx[AW]|DialogBox(Indirect)?Param[AW]|SDL_CreateWindow|glfwCreateWindow|System\.Windows\.Forms)\b/.test(await texto(f))) return true;
    } catch { /* sem ler, vale o que o cabeçalho diz */ }
    return false;
}

/** Um programa de texto que lê o teclado precisa da janela de console do Windows (que demora mais a abrir); os que só escrevem, não. */
async function leTeclado(file, files) {
    const nomes = [file, ...(file.kind === 'batch' ? files.filter((f) => /\.(exe|bat|cmd)$/i.test(f.path)) : [])], ler = new TextDecoder('latin1');
    for (const f of nomes.filter((x) => x.size < 24 << 20).slice(0, 12)) {
        try {
            const t = ler.decode(await (await fetch(url(f.path))).arrayBuffer());
            if (/\.(bat|cmd)$/i.test(f.path) ? /^\s*@?\s*(pause|choice|set\s+\/p|copy\s+con)\b/im.test(t) || /&\s*(pause|choice|set\s+\/p)/i.test(t) : /ReadConsole|PeekConsoleInput|SetConsoleCursorPosition|\b_?(getch|getche|kbhit|getchar|scanf|cgets|gets|fgetc|fgets)(_s)?\b/.test(t)) return true;
        } catch { return true; }
    }
    return false;
}

// ---------------------------------------------------------------- controles
const TECLAS = [['Esc', 'Escape'], ['Tab', 'Tab'], ['Enter', 'Enter'], ['Espaço', 'Space'], ['⌫', 'Backspace'], ['Ctrl', 'ControlLeft'], ['Alt', 'AltLeft'], ['Shift', 'ShiftLeft'], ['↑', 'ArrowUp'], ['↓', 'ArrowDown'], ['←', 'ArrowLeft'], ['→', 'ArrowRight'],
    ...Array.from({ length: 12 }, (_, i) => ['F' + (i + 1), 'F' + (i + 1)]), ['Ins', 'Insert'], ['Del', 'Delete'], ['Home', 'Home'], ['End', 'End'], ['PgUp', 'PageUp'], ['PgDn', 'PageDown'],
    ...'QWERTYUIOPASDFGHJKLZXCVBNM'.split('').map((c) => [c, 'Key' + c]), ...'1234567890'.split('').map((c) => [c, 'Digit' + c])];
const PRESAS = new Set(['ControlLeft', 'AltLeft', 'ShiftLeft']);
const NOME = Object.fromEntries(TECLAS.map(([n, c]) => [c, n]));
/** Botões do padrão W3C → tecla (ou Mouse0/Mouse1). O que a pessoa mudar fica guardado por programa. */
export const PADRAO = { 0: 'Space', 1: 'Escape', 2: 'ControlLeft', 3: 'Enter', 4: 'ShiftLeft', 5: 'AltLeft', 6: 'Mouse1', 7: 'Mouse0', 8: 'Tab', 9: 'Enter', 12: 'ArrowUp', 13: 'ArrowDown', 14: 'ArrowLeft', 15: 'ArrowRight' };
const BOTOES = { 0: 'A / ✕', 1: 'B / ○', 2: 'X / □', 3: 'Y / △', 4: 'LB / L1', 5: 'RB / R1', 6: 'LT / L2', 7: 'RT / R2', 8: 'Select', 9: 'Start', 10: 'L3', 11: 'R3', 12: 'Direcional ↑', 13: 'Direcional ↓', 14: 'Direcional ←', 15: 'Direcional →' };

/** Lê o controle a cada quadro e aperta as teclas correspondentes. Analógico esquerdo = setas; direito = mouse. */
function ligarControle(sessao, mapa, aviso) {
    let vivo = true, raf = 0; const baixas = new Set();
    const aplicar = (acao, baixa, chave) => { if (!acao || baixas.has(chave) === baixa) return; if (baixa) baixas.add(chave); else baixas.delete(chave); if (acao.startsWith('Mouse')) sessao().botao?.(+acao[5], baixa); else sessao().tecla(acao, baixa); };
    const passo = () => {
        if (!vivo) return; raf = requestAnimationFrame(passo);
        const c = [...(navigator.getGamepads?.() || [])].find((g) => g && g.connected !== false); if (!c || !sessao()) return;
        // Select + Start abre o menu do Quil: nenhum dos dois vai para o programa enquanto os dois estão apertados
        const menu = c.buttons[8]?.pressed && c.buttons[9]?.pressed;
        c.buttons.forEach((b, i) => aplicar(mapa()[i], b.pressed && !(menu && (i === 8 || i === 9)), 'b' + i));
        const [x = 0, y = 0, rx = 0, ry = 0] = c.axes, z = 0.45;
        if (mapa().eixo !== 'nada') { aplicar('ArrowLeft', x < -z, 'l'); aplicar('ArrowRight', x > z, 'r'); aplicar('ArrowUp', y < -z, 'u'); aplicar('ArrowDown', y > z, 'd'); }
        const f = (v) => Math.abs(v) < 0.14 ? 0 : Math.sign(v) * (Math.abs(v) - 0.14) ** 1.6 * 22;
        const dx = Math.trunc(f(rx)), dy = Math.trunc(f(ry)); if (dx || dy) sessao().mover?.(dx, dy);
    };
    const chegou = (e) => aviso(`Controle ligado: ${e.gamepad?.id || 'genérico'}`); addEventListener('gamepadconnected', chegou); passo();
    return () => { vivo = false; cancelAnimationFrame(raf); removeEventListener('gamepadconnected', chegou); };
}

/** Direcional e botões na tela, para quem não tem teclado nem controle. */
function controleNaTela(tecla, mapa) {
    const alvo = (rotulo, code, cls = '') => {
        const b = el('button', { type: 'button', class: 'pad-b ' + cls, 'aria-label': rotulo }, rotulo);
        b.addEventListener('pointerdown', (e) => { e.preventDefault(); e.stopPropagation(); try { b.setPointerCapture(e.pointerId); } catch { /* sem captura */ } tecla(code(), true); b.classList.add('on'); navigator.vibrate?.(8); });
        for (const t of ['pointerup', 'pointercancel']) b.addEventListener(t, () => { tecla(code(), false); b.classList.remove('on'); });
        b.addEventListener('contextmenu', (e) => e.preventDefault()); return b;
    };
    const n = (i) => () => mapa()[i] || PADRAO[i];
    const dir = el('div', { class: 'pad-dir' }, alvo('↑', () => 'ArrowUp', 'u'), alvo('←', () => 'ArrowLeft', 'l'), alvo('→', () => 'ArrowRight', 'r'), alvo('↓', () => 'ArrowDown', 'd'));
    const acoes = el('div', { class: 'pad-acoes' }, ...[3, 2, 1, 0].map((i) => alvo(NOME[n(i)()] || n(i)(), n(i), 'a' + i)));
    return el('div', { class: 'pad-tela' }, dir, acoes);
}

const CSS = `
.prog{height:100%;display:flex;flex-direction:column;position:relative;background:#000}
.prog .palco{flex:1 1 auto;min-height:0;position:relative;overflow:hidden}
.prog .palco>*{position:absolute;inset:0}
.prog .palco canvas{touch-action:none}
.prog .veu{display:grid;place-content:center;justify-items:center;gap:14px;background:radial-gradient(circle at 50% 35%,#1b1f31,#07080c 70%);text-align:center;padding:24px;z-index:3}
.prog .veu .roda{width:44px;height:44px;border-radius:50%;border:4px solid #2a3040;border-top-color:#8b7cff;animation:prog-gira 1s linear infinite}
@keyframes prog-gira{to{transform:rotate(1turn)}} @media (prefers-reduced-motion:reduce){.prog .veu .roda{animation-duration:6s}}
.prog .saida{background:#0c0e13;color:#edeff5;overflow:auto;padding:12px;font:clamp(.76rem,2.7vw,1rem)/1.4 ui-monospace,monospace;white-space:pre-wrap;overflow-wrap:anywhere;user-select:text;-webkit-user-select:text}
.prog .aviso{inset:auto 0 0 0;background:#161a24ee;border-top:1px solid #2a3040;padding:12px 14px;display:flex;gap:10px;align-items:center;flex-wrap:wrap;z-index:4;line-height:1.4}
.prog .aviso span{flex:1 1 14rem}
.prog .teclas{flex:none;display:grid;grid-template-columns:repeat(auto-fill,minmax(46px,1fr));gap:4px;padding:6px;border-top:1px solid var(--line);max-height:36dvh;overflow:auto;background:var(--bg)}
.prog .teclas button{padding:4px;font-size:.8rem;min-height:44px}.prog .teclas button[aria-pressed=true]{background:var(--accent);color:#0c0e13}
.prog .digitar{flex:none;display:flex;gap:8px;padding:8px;border-top:1px solid var(--line);background:var(--bg)}.prog .digitar input{flex:1;min-width:0}
.pad-tela{pointer-events:none;z-index:2;display:flex;justify-content:space-between;align-items:flex-end;padding:14px;inset:auto 0 0 0!important}
.pad-dir,.pad-acoes{pointer-events:none;display:grid;grid-template-columns:repeat(3,clamp(44px,13vmin,72px));grid-template-rows:repeat(3,clamp(44px,13vmin,72px));gap:2px}
.pad-b{pointer-events:auto;touch-action:none;border-radius:50%;background:#ffffff1f;border:1px solid #ffffff55;color:#fff;min-width:0;min-height:0;padding:0;font-size:.78rem;text-shadow:0 1px 2px #000}.pad-b.on{background:#8b7cffcc}
.pad-b.u,.pad-b.a3{grid-area:1/2}.pad-b.l,.pad-b.a2{grid-area:2/1}.pad-b.r,.pad-b.a1{grid-area:2/3}.pad-b.d,.pad-b.a0{grid-area:3/2}
.prog-dialogo{border:1px solid var(--line);border-radius:18px;background:var(--card);color:var(--text);max-width:min(560px,94vw);width:100%;max-height:88dvh;overflow:auto;padding:18px}
.prog-dialogo::backdrop{background:#000a}.prog-dialogo h2{margin:0 0 12px;font-size:1.15rem}.prog-dialogo label{display:grid;gap:6px;margin:0 0 14px}
.prog-dialogo select{font:inherit;color:var(--text);background:var(--bg);border:1px solid var(--line);border-radius:10px;padding:10px;min-height:44px;width:100%}
.prog-dialogo label.linha{display:flex;align-items:center;gap:12px;min-height:44px}.prog-dialogo input[type=checkbox]{width:24px;height:24px;min-height:0}
.prog-dialogo footer{display:flex;gap:8px;justify-content:flex-end;flex-wrap:wrap}.prog-dialogo details{margin-bottom:14px}.prog-dialogo summary{min-height:44px;display:flex;align-items:center;cursor:pointer}
`;

const minutos = (ms) => ms < 1000 ? `${ms} ms` : `${(ms / 1000).toFixed(1)} s`;
/**
 * Segura o desenho no limite de quadros do perfil de desempenho (fps; 0 = livre). Entre dois quadros guarda só o mais novo, e o último sempre chega à
 * tela, mesmo que o programa pare de desenhar. `pintar.descartar()` é chamado para o quadro que um mais novo substituiu.
 */
export function marcapasso(fps = 0) {
    let proximo = 0, ultimo = null, alarme = 0;
    const m = (pintar) => {
        const passo = m.fps > 0 ? 1000 / m.fps : 0, agora = performance.now();
        ultimo?.descartar?.(); ultimo = null;
        if (!passo || agora >= proximo - 1) { proximo = passo ? (agora - proximo > passo ? agora : proximo) + passo : 0; pintar(); return; }
        ultimo = pintar; alarme ||= setTimeout(() => { alarme = 0; const f = ultimo; ultimo = null; if (f) m(f); }, proximo - agora);
    };
    m.fps = fps;
    return m;
}

const PADRAO_AJUSTES = { motor: 'auto', tela: '800x600', cores: 32, som: true, nitido: false, esticar: false, velocidade: 'auto', versao: 'win10', controles: 'auto', console: 'auto', grafico: 'auto', internet: false, fps: 0, instalado: '', instalados: [], mapa: {} };

/**
 * file: a linha do abrir.json; config: o abrir.json inteiro; ui: { show, tools, main, abrirCom(motor) }. Devolve o que encerra tudo.
 */
export async function tocar(file, config, ui, motorPedido) {
    if (!document.getElementById('prog-css')) document.head.append(el('style', { id: 'prog-css' }, CSS));
    const chave = nomeDe(file.path), guardado = 'programas/' + chave, prefs = 'programas/' + chave + '.json';
    let aj = { ...PADRAO_AJUSTES, ...await Quil.fs.readJSON(prefs).catch(() => ({})) }; aj.mapa = { ...aj.mapa };
    const gravarPrefs = () => Quil.fs.mkdir('programas').catch(() => {}).then(() => Quil.fs.writeJSON(prefs, aj)).catch((e) => console.warn(e.message));
    // depois de um instalador, o que abre (e o que diz se é jogo) é o programa que ele deixou
    const doInstalado = async () => { const dir = guardado + '/linux/drive_c/' + aj.instalado.split('/').slice(0, -1).join('/'), r = await Quil.fs.list(dir).catch(() => null); return (r?.entries || r || []).filter((e) => !e.isDir).map((e) => ({ path: e.name, size: e.size || 0, url: Quil.fs.url(dir + '/' + e.name) })); };
    const jogo = file.kind !== 'dos' && await pedeForca(aj.instalado ? await doInstalado() : config.files), servem = motoresPara(file, jogo, config.files), motor = motorPedido || (servem.includes(aj.motor) ? aj.motor : servem[0]);
    if (motor === 'freedos') return ui.abrirCom('freedos');
    const m = MOTORES[motor], ehDos = motor.startsWith('dos'), texto = (/console/.test(file.details?.Tipo || '') || file.kind === 'batch') && (ehDos || !await abreJanela(file, config.files)), comTeclado = !ehDos && texto && (aj.console === 'sempre' || (aj.console !== 'nunca' && await leTeclado(file, config.files)));

    const palco = el('div', { class: 'palco' }), teclas = el('div', { class: 'teclas', role: 'group', 'aria-label': 'Teclas', hidden: true }), campo = el('input', { type: 'text', autocomplete: 'off', autocapitalize: 'off', spellcheck: 'false', 'aria-label': 'Texto para o programa', placeholder: 'Texto para o programa' });
    const digitar = el('form', { class: 'digitar', hidden: true }, campo, el('button', { type: 'submit', class: 'primary' }, 'Enviar'));
    const caixa = el('div', { class: 'prog' }, palco, teclas, digitar), veuTexto = el('strong', {}, 'Preparando…'), veuInfo = el('span', { class: 'dim' }, m.nome), veu = el('div', { class: 'veu', role: 'status' }, el('div', { class: 'roda', 'aria-hidden': 'true' }), veuTexto, veuInfo);
    palco.append(veu); ui.show(caixa);
    const avisar = (msg, ...acoes) => { palco.querySelector('.aviso')?.remove(); const a = el('div', { class: 'aviso', role: 'status' }, el('span', {}, msg), ...acoes, botao('Fechar', () => a.remove())); palco.append(a); return a; };
    // o botão some no primeiro toque; a tela "Abrindo…" vem de quem abre, enquanto o motor antigo se encerra (o do Wine leva segundos)
    const trocar = async (m, antes) => { palco.querySelector('.aviso')?.remove(); caixa.dataset.estado = 'trocando'; await antes; return ui.abrirCom(m); };

    let s = null, encerrado = false, relogio = 0, gravando = Promise.resolve(), pendente = false, desligarControle = null; const inicio = performance.now();
    const medidas = { motor, abertura: null, resultado: 'abrindo', quadros: 0 };

    // ------------------------------------------------ guardar o que o programa grava
    const gravar = () => { if (pendente) return gravando; pendente = true; gravando = gravando.then(async () => {
        pendente = false; if (!s || !(s.mudancas || s.salvar)) return;
        try {
            if (s.salvar) { // o Wine do Linux grava sozinho nos dados do app; aqui só entra a lista de apagados
                const d = await s.salvar(); if (!d) return; const antes = await Quil.fs.readJSON(guardado + '/apagados.json').catch(() => []), novos = new Set(d.novos), agora = [...new Set([...antes, ...d.apagados])].filter((p) => !novos.has(p));
                for (const p of d.apagados) await Quil.fs.remove(guardado + '/' + p).catch(() => {});
                if (agora.length !== antes.length || d.apagados.length) await Quil.fs.writeJSON(guardado + '/apagados.json', agora); return;
            }
            const d = await s.mudancas(); if (!d) return;
            if (ehDos) { if (d.length > 200) { await Quil.fs.mkdir(guardado).catch(() => {}); await Quil.fs.writeFile(guardado + '/estado.zip', d); } return; }
            // primeiro a lista de apagados: um arquivo apagado e recriado pelo programa sai dela antes de ser gravado, senão a próxima abertura o apagaria
            const antes = await Quil.fs.readJSON(guardado + '/apagados.json').catch(() => []), novos = new Set(d.gravados.map((f) => f.path)), agora = [...new Set([...antes, ...d.apagados])].filter((p) => !novos.has(p));
            if (agora.length !== antes.length || d.apagados.length) { await Quil.fs.mkdir(guardado).catch(() => {}); await Quil.fs.writeJSON(guardado + '/apagados.json', agora); }
            // o que não couber ou falhar volta para a fila da próxima vez, e os outros arquivos continuam sendo guardados
            const falhos = []; let motivo = null;
            for (const f of d.gravados) { const p = guardado + '/' + f.path, i = p.lastIndexOf('/'); await Quil.fs.mkdir(p.slice(0, i)).catch(() => {}); await Quil.fs.writeFile(p, f.bytes).catch((e) => { falhos.push(f.path); motivo = e; }); }
            if (falhos.length) await s.esquecer(falhos);
            for (const p of d.apagados) await Quil.fs.remove(guardado + '/' + p).catch(() => {});
            if (motivo) throw motivo;
        } catch (e) { console.warn('guardar:', e.message); if (/quota|espa[cç]o|storage_full/i.test((e.code || '') + e.message)) avisar('Sem espaço para guardar o progresso deste programa.'); }
    }); return gravando; };
    const lista = async (dir) => { const r = await Quil.fs.list(dir).catch(() => null), out = []; for (const e of (r?.entries || r || [])) { const p = dir + '/' + e.name; if (e.isDir) out.push(...await lista(p)); else out.push(p); } return out; };

    // ------------------------------------------------ abrir
    const saida = el('div', { class: 'saida', tabindex: '0', role: 'log', 'aria-label': 'Texto do programa' });
    const pasta = file.path.includes('/') ? file.path.slice(0, file.path.lastIndexOf('/') + 1) : '';
    const arquivos = config.files.map((f) => ({ path: f.path, url: url(f.path) })), total = config.files.reduce((a, f) => a + f.size, 0);
    const tela = (() => { const [w, h] = aj.tela.split('x').map(Number); return { width: w, height: h, bits: +aj.cores, nitido: aj.nitido, esticar: aj.esticar }; })();
    const fases = { arquivos: 'Copiando os arquivos…', iniciando: ehDos ? 'Ligando o DOS…' : 'Ligando o Windows…', baixando: 'Baixando o Linux e o Wine…', instalando: 'Instalando…' };
    // vale o menor entre o perfil de desempenho do app e o limite deste programa; os dois mudam com o programa aberto
    let doPerfil = Quil.performance?.current?.().fps || 0;
    const limite = () => Math.min(...[doPerfil, aj.fps].filter((x) => x > 0), Infinity), ritmo = marcapasso(0), acertarRitmo = () => { const l = limite(); ritmo.fps = l === Infinity ? 0 : l; }, pararRitmo = Quil.performance?.onChange?.((p) => { doPerfil = p.fps || 0; acertarRitmo(); });
    acertarRitmo();
    const comum = {
        ritmo,
        principal: file.path, som: aj.som, onSaida: (t) => { if (saida.isConnected) { saida.append(t); if (saida.childNodes.length > 4000) saida.firstChild.remove(); saida.scrollTop = saida.scrollHeight; } },
        onEstado: (f, d) => { if (f === 'rodando') { medidas.abertura = Math.round(performance.now() - inicio); medidas.resultado = 'abriu'; veu.remove(); caixa.dataset.estado = 'rodando'; registrar(); } else { veuTexto.textContent = d?.texto || fases[f] || f; caixa.dataset.estado = f; if (d?.info) veuInfo.textContent = d.info; } },
        onErro: (e) => falhou(e), onFim: ({ codigo, instalados }) => terminou(codigo, instalados || []),
    };
    const falhou = (msg) => {
        if (encerrado) return; veu.remove(); caixa.dataset.estado = 'erro'; medidas.resultado = 'falhou'; medidas.erro = String(msg).slice(0, 300);
        const outros = servem.filter((x) => x !== motor);
        avisar(String(msg), ...outros.slice(0, 2).map((x) => botao('Tentar com ' + MOTORES[x].nome, () => trocar(x), 'primary')));
        registrar(true);
    };
    const terminou = async (codigo, instalados = []) => {
        caixa.dataset.estado = 'terminou'; caixa.dataset.codigo = codigo; if (encerrado) return; veu.remove(); medidas.codigo = codigo; if (medidas.resultado === 'abriu') medidas.resultado = 'terminou';
        await gravar(); registrar(true);
        if (instalados.length && !aj.instalado) {
            aj.instalados = instalados.slice(0, 12); await gravarPrefs();
            const usar = (i) => { aj.instalado = i.caminho; trocar('linux', gravarPrefs()); };
            avisar(instalados.length === 1 ? `${instalados[0].nome} foi instalado.` : 'Instalação terminada. O que abrir a partir de agora?', ...instalados.slice(0, 3).map((i, n) => botao('Abrir ' + i.nome, () => usar(i), n ? '' : 'primary')));
            return;
        }
        avisar(codigo === 0 || codigo === null ? 'O programa terminou.' : `O programa terminou com o código ${codigo}.`, botao('Abrir de novo', () => trocar(motor), 'primary'));
    };
    // anota ao abrir e completa a mesma linha depois: quem sai do app com o programa aberto não passa por nenhum fim
    let linha = Promise.resolve(null), completo = false;
    const registrar = (fim) => {
        if (completo || !Quil.compat) return; completo = !!fim; medidas.quadros = s?.quadros?.() || medidas.quadros;
        const abriu = medidas.abertura !== null, dados = { engine: medidas.motor, opened: abriu, seconds: abriu ? Math.round((performance.now() - inicio - medidas.abertura) / 1000) : 0, failure: medidas.erro || '', setup: { arquivo: file.path, tipo: file.label, processador: file.details?.Processador, abertura: medidas.abertura, video: medidas.video, quadros: medidas.quadros, codigo: medidas.codigo, ajustes: aj } };
        linha = linha.then((r) => Quil.compat.record(r ? { ...dados, id: r.id } : dados).catch(() => r));
    };

    if (navigator.deviceMemory && total > navigator.deviceMemory * 1024 ** 3 * 0.35) avisar(`Este programa tem ${(total / 1048576).toFixed(0)} MB e fica inteiro na memória: neste aparelho pode faltar.`);
    if (ehDos) {
        const { abrir } = await import('/_quil/runtime/dos/dos.js');
        const zip = await Quil.fs.readBytes(guardado + '/estado.zip').catch(() => null);
        s = abrir({ ...comum, arquivos, guardado: zip, completo: motor === 'dos-completo', velocidade: aj.velocidade === 'auto' ? 'auto' : aj.velocidade === 'maxima' ? 'maxima' : +aj.velocidade, nitido: aj.nitido !== false, esticar: aj.esticar });
    } else {
        const antigos = (await lista(guardado)).filter((p) => /\/(programa|raiz)\//.test(p)).map((p) => ({ path: p.slice(guardado.length + 1), url: Quil.fs.url(p) }));
        const apagados = await Quil.fs.readJSON(guardado + '/apagados.json').catch(() => []);
        const { abrir } = await import(motor === 'linux' ? '/_quil/runtime/windows/linux.js' : '/_quil/runtime/windows/windows.js');
        s = abrir({ ...comum, arquivos: [...arquivos, ...antigos], apagados, tela, rapido: motor !== 'windows-leve', console: comTeclado, soTexto: texto, net: file.lang === 'net' || (file.kind === 'batch' && config.files.some((f) => f.lang === 'net')), chave, origem: await origemDe(config), windows: aj.versao, grafico: aj.grafico, forte: !!jogo, api: jogo?.api || '', instalado: aj.instalado, bits: aj.instalado ? await bitsDe(Quil.fs.url(guardado + '/linux/drive_c/' + aj.instalado)) : ['x64', 'net'].includes(file.lang) ? 64 : 32, onVideo: (v) => { medidas.video = v.nome; Quil.performance?.renderer?.('Windows · ' + v.nome); }, onGpuFalhou: () => { aj.grafico = 'gl'; gravarPrefs(); }, internet: aj.internet, arquivo: file, registro: aj.versao === 'win10' ? [] : [{ chave: 'HKCU\\Software\\Wine', nome: 'Version', valor: aj.versao }] });
    }
    palco.prepend(s.quadro); if (texto && !ehDos && !comTeclado) { s.quadro.style.visibility = 'hidden'; s.quadro.after(saida); } window.__programa = { sessao: s, caixa, medidas, ajustes: aj, gravar };
    relogio = setInterval(() => { gravar(); }, 8000);
    const sumiu = () => { if (document.visibilityState === 'hidden') { gravar(); if (medidas.abertura !== null) registrar(); } }; document.addEventListener('visibilitychange', sumiu); addEventListener('pagehide', gravar);

    // ------------------------------------------------ entrada
    const presas = new Set(), tecla = (code, baixa) => s?.tecla(code, baixa);
    for (const [rotulo, code] of TECLAS) {
        const b = el('button', { type: 'button', 'data-code': code }, rotulo);
        if (PRESAS.has(code)) { b.setAttribute('aria-pressed', 'false'); b.addEventListener('click', () => { const on = !presas.has(code); if (on) presas.add(code); else presas.delete(code); b.setAttribute('aria-pressed', on); tecla(code, on); }); }
        else {
            b.addEventListener('pointerdown', (e) => { e.preventDefault(); try { b.setPointerCapture(e.pointerId); } catch { /* sem captura */ } tecla(code, true); });
            for (const t of ['pointerup', 'pointercancel']) b.addEventListener(t, () => { tecla(code, false); for (const p of [...presas]) { presas.delete(p); tecla(p, false); teclas.querySelector(`[data-code=${p}]`)?.setAttribute('aria-pressed', 'false'); } });
            b.addEventListener('click', (e) => { if (e.detail === 0) s?.tocar(code); }); // teclado, leitor de tela e controle
        }
        teclas.append(b);
    }
    digitar.addEventListener('submit', async (e) => { e.preventDefault(); const t = campo.value; campo.value = ''; const fora = await s.escrever(t + '\n'); if (fora?.length) avisar('Sem acento no teclado do programa: ' + [...new Set(fora)].join(' ')); });
    const mapa = () => ({ ...PADRAO, ...aj.mapa });
    desligarControle = ligarControle(() => s, mapa, (t) => avisar(t + '. Select + Start abre o menu do Quil.'));
    let naTela = null;
    const mostrarControle = (on) => { naTela?.remove(); naTela = null; if (on) { naTela = controleNaTela(tecla, mapa); palco.append(naTela); } };
    mostrarControle(aj.controles === 'sempre');

    // ------------------------------------------------ ajustes
    const emUso = () => {
        const p = el('p', { class: 'dim', role: 'status' }, medidas.video ? 'Em uso agora: ' + medidas.video + '.' : 'Este programa não pediu Direct3D nem OpenGL.');
        const b = botao('Medir o vídeo de novo', async () => {
            b.disabled = true; p.textContent = 'Medindo… leva cerca de um minuto.';
            try { const { medirVideo } = await import('/_quil/runtime/windows/linux.js'), v = await medirVideo({ denovo: true, onEstado: (f, i) => { if (i?.info) p.textContent = 'Medindo: ' + i.info; } }), n = { gl: 'OpenGL', d3d9: 'Direct3D 9', d3d11: 'Direct3D 11', d3d12: 'Direct3D 12' }, c = { cpu: 'processador', dxvk: 'Vulkan', gpu: 'GPU' };
                p.textContent = 'Tempo por quadro: ' + Object.entries(v.medidas).map(([a, x]) => `${n[a]}: ${Object.entries(x).map(([k, y]) => `${c[k]} ${y.ok ? y.mediana.toFixed(1).replace('.', ',') + ' ms' : 'não abriu'}`).join(', ')}`).join('. ') + '. Vale na próxima abertura.'; } catch (e) { p.textContent = 'Não foi possível medir: ' + e.message; }
            b.disabled = false;
        }); return [p, b];
    };
    const ajustes = () => {
        const opcao = (v, t, atual) => el('option', { value: v, selected: String(v) === String(atual) }, t), escolha = (k, titulo, itens) => el('label', {}, titulo, el('select', { name: k }, itens.map(([v, t]) => opcao(v, t, aj[k])))), sim = (k, titulo) => el('label', { class: 'linha' }, el('input', { type: 'checkbox', name: k, checked: !!aj[k] }), titulo);
        const form = el('form', { method: 'dialog' }, el('h2', {}, 'Como este programa roda'),
            el('label', {}, 'Motor', el('select', { name: 'motor' }, opcao('auto', 'Automático: ' + MOTORES[servem[0]].nome, aj.motor), servem.map((x) => opcao(x, `${MOTORES[x].nome}${MOTORES[x].offline ? '' : ' (baixa na primeira vez)'}`, aj.motor)))),
            ehDos ? escolha('velocidade', 'Velocidade do processador', [['auto', 'Automática'], [3000, 'Bem antigo (286)'], [12000, '386'], [26000, '486'], [60000, 'Pentium'], ['maxima', 'A maior possível']]) : [escolha('tela', 'Resolução', ['640x480', '800x600', '1024x768', '1280x720', '1280x960'].map((x) => [x, x.replace('x', ' × ')])), escolha('cores', 'Cores', [[32, 'Todas (32 bits)'], [16, '65 mil (16 bits)'], [8, '256 (jogos antigos)']]),
                escolha('versao', 'Windows que o programa enxerga', [['win10', 'Windows 10'], ['win7', 'Windows 7'], ['winxp', 'Windows XP'], ['win98', 'Windows 98'], ['win95', 'Windows 95']]), ...(texto ? [escolha('console', 'Janela de texto do Windows', [['auto', 'Só se o programa ler o teclado'], ['sempre', 'Sempre'], ['nunca', 'Nunca']])] : []), ...(motor === 'linux' && aj.instalados.length ? [escolha('instalado', 'O que abrir', [['', 'O instalador (' + file.path.split('/').pop() + ')'], ...aj.instalados.map((i) => [i.caminho, i.nome])])] : []), ...(motor === 'linux' ? [escolha('grafico', 'Vídeo', [['auto', 'Automático: o mais rápido medido neste aparelho'], ['gl', 'WineD3D no processador (o mais compatível)'], ['dxvk', 'DXVK e VKD3D-Proton (Vulkan no processador)'], ['gpu', 'GPU do aparelho (OpenGL)']]), ...emUso(), sim('internet', 'Deixar o programa usar a internet')] : [])],
            escolha('fps', 'Limite de quadros por segundo', [[0, 'O do perfil de desempenho'], [60, 'Até 60'], [30, 'Até 30 (economiza bateria)'], [15, 'Até 15']]), escolha('controles', 'Controle na tela', [['auto', 'Só quando eu pedir'], ['sempre', 'Sempre']]), sim('som', 'Som'), sim('nitido', 'Pixels nítidos, sem suavizar'), sim('esticar', 'Esticar até as bordas'),
            el('details', {}, el('summary', {}, 'Botões do controle'), Object.entries(BOTOES).map(([i, n]) => el('label', {}, n, el('select', { name: 'mapa' + i }, [['', 'Nada'], ['Mouse0', 'Clique do mouse'], ['Mouse1', 'Clique direito'], ...TECLAS.map(([t, c]) => [c, t])].map(([v, t]) => opcao(v, t, mapa()[i] || '')))))),
            el('details', {}, el('summary', {}, 'Dados do programa'), el('p', { class: 'dim' }, 'O que o programa grava fica neste app e entra nas cópias de segurança.'), botao('Começar do zero', async (e) => { const b = e.currentTarget; if (b.dataset.certeza !== '1') { b.dataset.certeza = '1'; b.textContent = 'Toque de novo para apagar o progresso'; return; } clearInterval(relogio); s.mudancas = s.salvar = null; await gravando; await Quil.fs.remove(guardado, { recursive: true }).catch(() => {}); d.close(); trocar(motor); })),
            el('footer', {}, el('button', { value: 'cancelar' }, 'Cancelar'), el('button', { value: 'ok', class: 'primary' }, 'Aplicar')));
        const d = el('dialog', { class: 'prog-dialogo', 'aria-label': 'Ajustes do programa' }, form); document.body.append(d); d.showModal();
        d.addEventListener('close', async () => {
            const f = new FormData(form); d.remove(); if (d.returnValue !== 'ok') return;
            const resto = () => JSON.stringify({ ...aj, fps: 0 }), antes = resto(), fps = aj.fps; aj.fps = +f.get('fps') || 0;
            for (const k of ['motor', 'tela', 'velocidade', 'versao', 'controles', 'console', 'grafico', 'instalado']) if (f.has(k)) aj[k] = f.get(k); if (f.has('cores')) aj.cores = +f.get('cores'); for (const k of ['som', 'nitido', 'esticar', ...(motor === 'linux' ? ['internet'] : [])]) aj[k] = f.has(k);
            for (const i of Object.keys(BOTOES)) { const v = f.get('mapa' + i); if (v !== (mapa()[i] || '')) aj.mapa[i] = v; } // só o que a pessoa trocou: o resto continua seguindo o padrão
            if (resto() === antes) { if (aj.fps !== fps) { acertarRitmo(); await gravarPrefs(); } return; } // o limite de quadros não pede reabrir
            await gravarPrefs(); await gravar(); trocar(aj.motor === 'auto' ? servem[0] : aj.motor);
        });
    };
    const alternar = (no, foco) => { no.hidden = !no.hidden; no.style.display = no.hidden ? 'none' : ''; if (!no.hidden && foco) foco.focus(); };
    teclas.style.display = digitar.style.display = 'none';
    ui.tools.append(botao('Teclas', () => alternar(teclas)), botao('Digitar', () => alternar(digitar, campo)), botao('Controle', () => mostrarControle(!naTela)), botao('Ajustes', ajustes));

    return async () => {
        if (encerrado) return; encerrado = true; clearInterval(relogio); document.removeEventListener('visibilitychange', sumiu); removeEventListener('pagehide', gravar); desligarControle?.(); pararRitmo?.();
        await gravar(); registrar(true); await s.fechar?.(); window.__programa = null;
    };
}
