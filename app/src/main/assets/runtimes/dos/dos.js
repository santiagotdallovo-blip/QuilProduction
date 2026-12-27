// Programas do MS-DOS dentro da página: DOSBox e DOSBox-X do js-dos 8 (GPL-2.0), com som, sem internet e sem nada instalado no aparelho.
// import { abrir } from '/_quil/runtime/dos/dos.js'  — mesma sessão que o runtime windows devolve.
const AQUI = new URL('./', import.meta.url).href;
const ESPECIAIS = { Escape: 256, Enter: 257, Tab: 258, Backspace: 259, Insert: 260, Delete: 261, ArrowRight: 262, ArrowLeft: 263, ArrowDown: 264, ArrowUp: 265, PageUp: 266, PageDown: 267, Home: 268, End: 269, CapsLock: 280, ScrollLock: 281, NumLock: 282,
    PrintScreen: 283, Pause: 284, ShiftLeft: 340, ControlLeft: 341, AltLeft: 342, ShiftRight: 344, ControlRight: 345, AltRight: 346, Space: 32, Backquote: 96, Minus: 45, Equal: 61, Backslash: 92, BracketLeft: 91, BracketRight: 93, Semicolon: 59, Quote: 39, Period: 46, Comma: 44, Slash: 47,
    IntlBackslash: 348, NumpadDecimal: 330, NumpadDivide: 331, NumpadMultiply: 332, NumpadSubtract: 333, NumpadAdd: 334, NumpadEnter: 335 };
/** Nome da tecla no navegador (KeyboardEvent.code) → número do js-dos. */
export function codigo(code) {
    let m;
    if ((m = /^Key([A-Z])$/.exec(code)) || (m = /^Digit(\d)$/.exec(code))) return m[1].charCodeAt(0);
    if ((m = /^F(\d+)$/.exec(code)) && m[1] <= 12) return 289 + +m[1];
    if ((m = /^Numpad(\d)$/.exec(code))) return 320 + +m[1];
    return ESPECIAIS[code] || 0;
}
const COM_SHIFT = { '!': 'Digit1', '@': 'Digit2', '#': 'Digit3', $: 'Digit4', '%': 'Digit5', '^': 'Digit6', '&': 'Digit7', '*': 'Digit8', '(': 'Digit9', ')': 'Digit0', _: 'Minus', '+': 'Equal', '{': 'BracketLeft', '}': 'BracketRight', '|': 'Backslash', ':': 'Semicolon', '"': 'Quote', '<': 'Comma', '>': 'Period', '?': 'Slash', '~': 'Backquote' };
const SEM_SHIFT = { ' ': 'Space', '\n': 'Enter', '\t': 'Tab', '\b': 'Backspace', '-': 'Minus', '=': 'Equal', '[': 'BracketLeft', ']': 'BracketRight', '\\': 'Backslash', ';': 'Semicolon', "'": 'Quote', ',': 'Comma', '.': 'Period', '/': 'Slash', '`': 'Backquote' };

const MARCA = 'QUIL-INICIO', FIM = 'QUIL-FIM:', limpo = (t) => t.replace(/\x1b\[[\d;?]*[A-Za-z]/g, '').replace(/\r/g, '');

let motor = null;
const carregar = () => motor ??= new Promise((ok, no) => {
    if (window.emulators) return ok(window.emulators);
    const s = document.createElement('script'); s.src = AQUI + 'emulators.js';
    s.onload = () => { window.emulators.pathPrefix = AQUI; ok(window.emulators); }; s.onerror = () => { motor = null; no(new Error('o motor do DOS não carregou')); };
    document.head.append(s);
});

/** Nomes que o DOS aceita: 8.3, sem acento. Devolve { original: noDos } para a pasta inteira, sem dois iguais na mesma pasta. */
export function nomesCurtos(caminhos) {
    const feitos = new Map([['', '']]), usados = new Set();
    const parte = (pai, nome) => {
        const chave = pai + '/' + nome; if (feitos.has(chave)) return feitos.get(chave);
        const limpo = nome.normalize('NFD').replace(/[\u0300-\u036f]/g, '').toUpperCase(), i = limpo.lastIndexOf('.');
        const b0 = (i > 0 ? limpo.slice(0, i) : limpo).replace(/[^A-Z0-9_$~!#%&\-{}()@'^]/g, ''), e = (i > 0 ? limpo.slice(i + 1) : '').replace(/[^A-Z0-9_$~!#%&\-{}()@'^]/g, '').slice(0, 3);
        const pd = feitos.get(pai) || '', monta = (b) => (pd ? pd + '/' : '') + b + (e ? '.' + e : '');
        let b = b0.slice(0, 8) || 'ARQ', r = monta(b);
        const cortou = b0.length > 8 || b0 !== (i > 0 ? limpo.slice(0, i) : limpo);
        for (let n = 1; usados.has(r) || (n === 1 && cortou); n++) { b = (b0 || 'ARQ').slice(0, 7 - String(n).length) + '~' + n; r = monta(b); if (!usados.has(r)) break; }
        usados.add(r); feitos.set(chave, r); return r;
    };
    const saida = {};
    // os nomes que já cabem passam primeiro: um arquivo longo não rouba o nome de outro
    const cabe = (p) => p.split('/').every((n) => /^[A-Z0-9_$~!#%&\-{}()@'^]{1,8}(\.[A-Z0-9_$~!#%&\-{}()@'^]{1,3})?$/i.test(n));
    for (const c of [...caminhos].sort((a, b) => cabe(b) - cabe(a))) { let pai = ''; for (const n of c.split('/')) { parte(pai, n); pai += '/' + n; } saida[c] = feitos.get(pai); }
    return saida;
}

function conf(o, linhas) {
    const ciclos = o.velocidade === 'maxima' ? 'max' : o.velocidade > 0 ? 'fixed ' + Math.round(o.velocidade) : 'auto';
    return ['[sdl]', 'autolock=false', '[dosbox]', 'machine=' + (o.maquina || 'svga_s3'), 'memsize=' + Math.max(1, Math.min(o.memoria || 32, 63)), '[render]', 'frameskip=0', 'aspect=false', 'scaler=none',
        '[cpu]', 'core=auto', 'cputype=auto', 'cycles=' + ciclos, '[mixer]', 'nosound=' + (o.som === false), 'rate=44100', 'blocksize=1024', 'prebuffer=20', '[midi]', 'mpu401=intelligent', 'mididevice=default',
        '[sblaster]', 'sbtype=sb16', 'sbbase=220', 'irq=7', 'dma=1', 'hdma=5', 'sbmixer=true', 'oplmode=auto', 'oplemu=default', 'oplrate=44100', '[speaker]', 'pcspeaker=true', 'pcrate=44100', 'tandy=auto', 'disney=true',
        '[joystick]', 'joysticktype=auto', 'timed=true', '[serial]', 'serial1=disabled', 'serial2=disabled', '[dos]', 'xms=true', 'ems=true', 'umb=true', 'keyboardlayout=us', '[ipx]', 'ipx=false', '[autoexec]', ...linhas, ''].join('\n');
}

/**
 * Abre um programa do DOS. opções: arquivos [{ path, bytes | url }], principal (.exe, .com, .bat ou imagem .img/.ima/.iso), argumentos, guardado (o que `mudancas()` devolveu antes),
 *   som, velocidade ('auto' | 'maxima' | ciclos), memoria (MB), completo: true = DOSBox-X (mais compatível e mais pesado), nitido, esticar,
 *   onSaida, onEstado, onTela, onFim, onErro
 */
export function abrir(o) {
    if (!o.principal) throw new Error('diga qual arquivo abrir (principal)');
    const inicio = performance.now(), quadro = document.createElement('div'), tela = document.createElement('canvas');
    quadro.style.cssText = 'width:100%;height:100%;display:flex;align-items:center;justify-content:center;background:#000;overflow:hidden;touch-action:none'; quadro.tabIndex = 0;
    tela.setAttribute('aria-label', 'Tela do programa do DOS'); tela.style.cssText = 'display:block'; quadro.append(tela);
    const pincel = tela.getContext('2d', { alpha: false }), estado = { fase: 'carregando', saida: '', codigo: null, ms: null, erro: null, motor: [] }, opcoes = { ...o };
    let ci = null, quadros = 0, imagem = null, audio = null, proximo = 0, fechado = false, acabou, curtos = {}; const fim = new Promise((r) => { acabou = r; });
    const fase = (f) => { estado.fase = f; o.onEstado?.(f); };
    const falha = (m) => { estado.erro = m; o.onErro?.(m); terminar(-1); };
    const terminar = (c) => { if (estado.codigo !== null) return; estado.codigo = c; estado.fase = 'terminou'; o.onFim?.({ codigo: c }); acabou({ codigo: c }); };
    const ajustar = () => {
        if (!tela.width) return;
        // o DOS usa pixels mais altos que largos: 320x200 numa tela 4:3
        const w = tela.width, h = tela.height, razao = w / h > 1.5 && w / h < 1.65 ? 4 / 3 : w / h, W = quadro.clientWidth, H = quadro.clientHeight, lw = opcoes.esticar ? W : Math.min(W, H * razao);
        tela.style.width = lw + 'px'; tela.style.height = (opcoes.esticar ? H : lw / razao) + 'px'; tela.style.imageRendering = opcoes.nitido === false ? 'auto' : 'pixelated';
    };
    const ro = new ResizeObserver(ajustar); ro.observe(quadro);
    const ouvir = (amostras) => {
        if (o.som === false || fechado) return;
        audio = audio || new AudioContext({ sampleRate: ci.soundFrequency() || 44100 });
        if (audio.state === 'suspended') { audio.resume().catch(() => {}); return; }
        const b = audio.createBuffer(1, amostras.length, audio.sampleRate); b.copyToChannel(amostras, 0);
        const s = audio.createBufferSource(); s.buffer = b; s.connect(audio.destination);
        // atrasou: recomeça perto de agora; adiantou demais: joga fora, para o som não ficar para trás da imagem
        if (proximo < audio.currentTime) proximo = audio.currentTime + 0.04;
        if (proximo - audio.currentTime > 0.35) return;
        s.start(proximo); proximo += b.duration;
    };

    (async () => {
        const e = await carregar();
        fase('arquivos');
        const lista = []; for (const f of o.arquivos || []) lista.push({ path: f.path, bytes: f.bytes ? (f.bytes instanceof Uint8Array ? f.bytes : new Uint8Array(f.bytes)) : new Uint8Array(await (await fetch(f.url).then((r) => { if (!r.ok) throw new Error(`não foi possível ler ${f.path} (${r.status})`); return r; })).arrayBuffer()) });
        curtos = nomesCurtos(lista.map((f) => f.path));
        const disco = /\.(img|ima|iso|cue|vhd)$/i.test(o.principal), alvo = curtos[o.principal]; if (!alvo) throw new Error(`${o.principal} não está entre os arquivos`);
        const pasta = alvo.includes('/') ? alvo.slice(0, alvo.lastIndexOf('/')).replace(/\//g, '\\') : '', nome = alvo.slice(alvo.lastIndexOf('/') + 1), args = (o.argumentos || []).join(' ');
        const linhas = ['@echo off', 'mount c .', 'c:'];
        if (/\.(iso|cue)$/i.test(o.principal)) linhas.push(`imgmount d "${alvo}" -t iso`, 'd:', 'if exist AUTORUN.BAT call AUTORUN.BAT', 'dir /w');
        else if (disco) { const t = lista.find((f) => f.path === o.principal).bytes.length; linhas.push(t <= 2949120 ? `boot "${alvo}"` : `imgmount c "${alvo}" -t hdd -fs fat`, ...(t <= 2949120 ? [] : ['boot -l c'])); }
        else linhas.push(...(pasta ? ['cd \\' + pasta] : []), 'echo ' + MARCA, 'cls', (/\.BAT$/i.test(nome) ? 'call ' : '') + nome + (args ? ' ' + args : ''),
            'call C:\\QUIL$.BAT');
        // o DOS só sabe perguntar "o código é N ou mais?": sobe um a um e guarda o último sim. Num .BAT à parte: o autoexec do DOSBox para em 4 KB
        const escada = ['@echo off', 'set QUILFIM=0', ...Array.from({ length: 255 }, (_, i) => `if errorlevel ${i + 1} set QUILFIM=${i + 1}`), `echo ${FIM}%QUILFIM%;>${o.completo ? 'C:\\QUIL.FIM' : 'NUL'}`, ''].join('\r\n');
        const init = [{ dosboxConf: conf(o, linhas), jsdosConf: { version: '8' } }, ...lista.map((f) => ({ path: curtos[f.path], contents: f.bytes })), { path: 'QUIL$.BAT', contents: new TextEncoder().encode(escada) }];
        if (o.guardado?.length) init.push(o.guardado instanceof Uint8Array ? o.guardado : new Uint8Array(o.guardado));
        if (fechado) return;
        fase('iniciando');
        ci = await (o.completo ? e.dosboxXWorker : e.dosboxWorker).call(e, init, {});
        if (fechado) { ci.exit(); return; }
        const ev = ci.events();
        const medir = (w, h) => { if (!w || !h) return; tela.width = w; tela.height = h; imagem = pincel.createImageData(w, h); ajustar(); o.onTela?.({ width: w, height: h }); };
        ev.onFrameSize(medir); medir(ci.width(), ci.height());
        ev.onFrame((rgb, rgba) => {
            if (!imagem) return;
            const d = imagem.data, n = tela.width * tela.height;
            if (rgba) { d.set(rgba.length > d.length ? rgba.subarray(0, d.length) : rgba); for (let i = 3; i < d.length; i += 4) d[i] = 255; }
            else if (rgb) for (let i = 0, a = 0, b = 0; i < n; i++, a += 3, b += 4) { d[b] = rgb[a]; d[b + 1] = rgb[a + 1]; d[b + 2] = rgb[a + 2]; d[b + 3] = 255; }
            const este = imagem, pintar = () => { if (imagem === este) { pincel.putImageData(este, 0, 0); quadros++; } }; if (o.ritmo) o.ritmo(pintar); else pintar();
        });
        ev.onSoundPush(ouvir);
        let antes = disco ? null : '', resto = '';
        ev.onStdout((t) => {
            // o que vem antes da marca é a apresentação do DOSBox
            if (antes !== null) { antes += t; const i = antes.indexOf(MARCA); if (i < 0) return; t = antes.slice(i + MARCA.length).replace(/^\r?\n/, ''); antes = null; }
            t = resto + limpo(t); resto = '';
            const f = /QUIL-FIM:(\d+);\n?/.exec(t); // o js-dos mostra também o que o DOS desviou (NUL; no DOSBox-X, que cai com NUL, um arquivo): o código chega sem aparecer na tela
            if (f) { t = t.replace(f[0], ''); if (o.completo) ci.fsDeleteFile('QUIL.FIM').catch(() => {}); setTimeout(() => terminar(+f[1]), 50); }
            else { const i = t.lastIndexOf('QUIL-F'); if (i >= 0 && t.length - i < 16) { resto = t.slice(i); t = t.slice(0, i); } }
            if (!t) return;
            estado.saida = (estado.saida + t).slice(-400000); o.onSaida?.(t);
        });
        ev.onMessage((tipo, ...m) => { estado.motor.push(tipo + ' ' + m.join(' ')); if (estado.motor.length > 200) estado.motor.shift();
            if (/RuntimeError|out of memory|abort\(/i.test(m.join(' '))) falha('O motor do DOS parou: ' + m.join(' ').slice(0, 160)); });
        ev.onExit(() => terminar(0));
        estado.ms = Math.round(performance.now() - inicio); fase('rodando');
    })().catch((e) => falha(String(e && e.message || e)));

    const baixas = new Set();
    const tecla = (code, baixa) => { const k = codigo(code); if (!k || !ci) return false; if (baixa) baixas.add(code); else baixas.delete(code); ci.sendKeyEvent(k, baixa); return true; };
    const emTexto = (t) => /^(INPUT|TEXTAREA|SELECT)$/.test(t?.tagName || '') || t?.isContentEditable;
    const teclado = (e) => { if (emTexto(e.target) || !quadro.isConnected) return; if (e.repeat) { e.preventDefault(); return; } if (tecla(e.code, e.type === 'keydown')) e.preventDefault(); };
    addEventListener('keydown', teclado, true); addEventListener('keyup', teclado, true);
    const soltar = () => { for (const c of [...baixas]) tecla(c, false); }; addEventListener('blur', soltar);
    // toque: um dedo move e clica; dois dedos = botão direito
    let dedo = null;
    const ponto = (e) => { const r = tela.getBoundingClientRect(); return [Math.max(0, Math.min(1, (e.clientX - r.left) / r.width)), Math.max(0, Math.min(1, (e.clientY - r.top) / r.height))]; };
    quadro.addEventListener('pointerdown', (e) => {
        audio?.resume?.().catch(() => {}); if (!ci) return; quadro.focus({ preventScroll: true }); e.preventDefault();
        if (dedo && dedo.id !== e.pointerId) { ci.sendMouseButton(dedo.b, false); dedo.b = 1; ci.sendMouseButton(1, true); return; }
        dedo = { id: e.pointerId, b: e.button === 2 ? 1 : e.button === 1 ? 2 : 0 }; try { quadro.setPointerCapture(e.pointerId); } catch {}
        ci.sendMouseMotion(...ponto(e)); ci.sendMouseButton(dedo.b, true);
    });
    quadro.addEventListener('pointermove', (e) => { if (ci && (!dedo || dedo.id === e.pointerId)) ci.sendMouseMotion(...ponto(e)); });
    for (const t of ['pointerup', 'pointercancel']) quadro.addEventListener(t, (e) => { if (dedo?.id === e.pointerId) { ci?.sendMouseButton(dedo.b, false); dedo = null; } });
    quadro.addEventListener('contextmenu', (e) => e.preventDefault());
    const espera = (ms) => new Promise((r) => setTimeout(r, ms));
    return {
        quadro, estado, fim, tecla, tocar: async (code, ms = 60) => { tecla(code, true); await espera(ms); tecla(code, false); },
        mover: (dx, dy) => ci?.sendMouseRelativeMotion(dx, dy), botao: (n, baixo) => ci?.sendMouseButton(n, baixo),
        async escrever(texto) {
            const fora = [];
            for (const c of texto.normalize('NFC').replace(/\r\n?/g, '\n')) {
                const sem = c.normalize('NFD').replace(/[\u0300-\u036f]/g, ''); if (sem !== c) fora.push(c);
                for (const d of sem) {
                    const code = /[a-z]/i.test(d) ? 'Key' + d.toUpperCase() : /\d/.test(d) ? 'Digit' + d : SEM_SHIFT[d] || COM_SHIFT[d], shift = COM_SHIFT[d] || (/[A-Z]/.test(d));
                    if (!code) { fora.push(d); continue; }
                    if (shift) tecla('ShiftLeft', true); tecla(code, true); await espera(25); tecla(code, false); if (shift) tecla('ShiftLeft', false); await espera(25);
                }
            }
            return fora;
        },
        /** Os arquivos que o programa criou ou mudou, num zip que volta em `guardado`; null se nada mudou. */
        mudancas: async () => ci ? await ci.persist(true) : null,
        nomes: () => ({ ...curtos }), ler: (p) => ci.fsReadFile(p), quadros: () => quadros,
        ajustar(x) { Object.assign(opcoes, x); ajustar(); }, pausar: () => ci?.pause(), continuar: () => ci?.resume(),
        imagem: () => new Promise((ok) => tela.toBlob(ok, 'image/png')), memoria: () => 0,
        fechar() { fechado = true; soltar(); removeEventListener('keydown', teclado, true); removeEventListener('keyup', teclado, true); removeEventListener('blur', soltar); ro.disconnect(); audio?.close?.().catch(() => {}); ci?.exit().catch(() => {}); if (estado.codigo === null) { estado.fase = 'fechado'; acabou({ codigo: null }); } quadro.remove(); },
    };
}
export const versao = { motor: 'js-dos 8.5.4 (DOSBox e DOSBox-X)' };
