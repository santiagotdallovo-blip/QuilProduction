// Liga o motor do Boxedwine (GPL-2.0-or-later) ao Quil. Roda dentro de tela.html, num quadro criado por windows.js; o pedido vem em frameElement.quil.
// Uma página por execução: fechar o quadro devolve toda a memória e encerra o programa.
'use strict';
const pedido = window.frameElement.quil;
const PROGRAMA = '/programa', RAIZ = '/raiz', GUEST = '/home/username/.wine/dosdevices/c:/Programa', LANCADOR = '/quil';
const nota = (tipo, dados) => { try { pedido.evento(tipo, dados); } catch (e) { console.error(e); } };
const palco = document.getElementById('palco'), tela = document.getElementById('canvas'), quadro = document.getElementById('boxedwine-webgl-canvas-0');

// ---------------------------------------------------------------- relógio
// O motor lê o relógio dezenas de milhares de vezes por segundo. Onde cada leitura é cara (emuladores e núcleos com o relógio em modo lento: 10 µs medidos), isso tomava
// 84% do tempo de abertura. Ali, uma leitura serve às 7 seguintes da mesma tarefa; a tarefa nova sempre lê de novo, então nenhum temporizador atrasa.
for (const [dono, nome] of [[performance, 'now'], [Date, 'now']]) {
    const ler = dono[nome].bind(dono), t0 = performance.now(); for (let i = 0; i < 100; i++) ler();
    if ((performance.now() - t0) / 100 < 0.001) continue;
    let valor = 0, restam = 0, marcado = false;
    dono[nome] = () => {
        if (restam > 0) { restam--; return valor; }
        if (!marcado) { marcado = true; queueMicrotask(() => { marcado = false; restam = 0; }); }
        restam = 7; return valor = ler();
    };
}

// ---------------------------------------------------------------- tela
let quadros = 0, ultima = '';
function ajustar() {
    const usada = quadro.style.display === 'none' ? tela : quadro, w = usada.width || 800, h = usada.height || 600;
    const k = pedido.tela.esticar ? null : Math.min(innerWidth / w, innerHeight / h), kx = k || innerWidth / w, ky = k || innerHeight / h;
    palco.style.transform = `translate(${-w * kx / 2}px, ${-h * ky / 2}px) scale(${kx}, ${ky})`;
    for (const c of [tela, quadro]) { c.style.width = w + 'px'; c.style.height = h + 'px'; }
    if (ultima !== w + 'x' + h) { ultima = w + 'x' + h; nota('tela', { width: w, height: h }); }
}
new ResizeObserver(ajustar).observe(document.documentElement);
new MutationObserver(ajustar).observe(tela, { attributes: true, attributeFilter: ['width', 'height'] });
tela.width = pedido.tela.width; tela.height = pedido.tela.height;
if (pedido.tela.nitido) palco.classList.add('nitido');
const contexto = tela.getContext.bind(tela);
// a janela do Windows é opaca: sem isto, um alfa zero do programa deixaria a página aparecer
tela.getContext = (tipo, o) => contexto(tipo, /webgl/.test(tipo) ? Object.assign({}, o, { alpha: false, preserveDrawingBuffer: true }) : o);
tela.addEventListener('webglcontextlost', (e) => { e.preventDefault(); nota('erro', 'O Android tirou a placa de vídeo do programa. Abra de novo.'); });
let pincel = null;
// o Boxedwine 26 aceita -skipFrameFPS e não o usa em lugar nenhum: quem segura o ritmo é o abridor
const noRitmo = (pintar) => pedido.ritmo ? pedido.ritmo(pintar) : pintar();
const livre = (estado) => { if (estado && typeof Atomics !== 'undefined') Atomics.store(estado, 0, 0); };
function mostrar(w, h) { if (quadro.width !== w || quadro.height !== h || quadro.style.display === 'none') { quadro.width = w; quadro.height = h; quadro.style.display = ''; ajustar(); } pincel = pincel || quadro.getContext('2d'); quadros++; }

// WebGL lê um pouco além do fim de alguns vértices que jogos antigos enviam: uma folga evita o quadro preto
for (const P of [window.WebGLRenderingContext, window.WebGL2RenderingContext]) {
    if (!P) continue;
    const enviar = P.prototype.bufferData;
    P.prototype.bufferData = function (alvo, dados, uso, de, tamanho) {
        if (alvo !== this.ARRAY_BUFFER || !dados) return enviar.apply(this, arguments);
        if (typeof dados === 'number') return enviar.call(this, alvo, dados + 256, uso);
        const bytes = dados instanceof ArrayBuffer ? new Uint8Array(dados) : new Uint8Array(dados.buffer, dados.byteOffset, dados.byteLength);
        const um = dados.BYTES_PER_ELEMENT || 1, inicio = (de || 0) * um, parte = bytes.subarray(inicio, tamanho ? inicio + tamanho * um : bytes.length);
        const folga = new Uint8Array(parte.length + 256); folga.set(parte);
        return enviar.call(this, alvo, folga, uso);
    };
}

// ---------------------------------------------------------------- texto
const CONTROLE = /\x1b\[(\??[\d;]*)([A-Za-z])|\x1b\][^\x07]*\x07|\x1b[=>]/g;
/** O console do Wine fala por códigos de terminal: os de posição viram espaços; os de aparência saem. */
const limpo = (s) => s.replace(CONTROLE, (_, n, c) => c === 'C' ? ' '.repeat(Math.min(200, parseInt(n) || 1)) : '').replace(/\r/g, '');
const DO_MOTOR = /^\s*(WASM JIT|\[MIPS\]|\[WASM JIT|Starting \.\.\.|Command line arg|BoxedWine build|Using (root|zip)|Loaded |Launching |Showing Window|Hiding Window|[0-9a-f]{4}:(err|fixme|warn|trace):)/;
let inicio = 0, primeiro = 0;
function linha(s, erro) {
    s = limpo(String(s));
    if (/QUIL-INICIO/.test(s)) { comecou(); return; }
    if (DO_MOTOR.test(s)) { nota('motor', s); return; }
    if (!primeiro) { if (s.trim()) nota('motor', s); return; }
    nota(erro ? 'motor' : 'saida', s + '\n');
}
function comecou() { if (primeiro) return; primeiro = performance.now(); nota('pronto', { ms: Math.round(primeiro - inicio) }); }
// o lançador escreve num arquivo que começou e com que código terminou: vale para janela, texto e console
const leia = (f) => { try { return FS.readFile(LANCADOR + '/' + f, { encoding: 'utf8' }).trim(); } catch { return ''; } };
const vigia = setInterval(() => {
    if (typeof FS !== 'object') return;
    if (!primeiro && leia('inicio.txt')) comecou();
    const c = leia('fim.txt'); if (/^-?\d+$/.test(c)) { clearInterval(vigia); setTimeout(() => terminar(parseInt(c) | 0), 300); }
}, 250);

// ---------------------------------------------------------------- arquivos
const FORA = /^\/raiz\/((tmp|dev|proc|mnt|sys)(\/|$)|home\/username\/\.wine\/reg[0-9a-f]+\.tmp$)/; // o reg*.tmp é o rascunho do Wine ao gravar o registro
const vistos = new Map(); // caminho → tamanho|data do que já está guardado
const marca = (st) => st.size + '|' + +st.mtime;
function andar(dir, fn) {
    let nomes; try { nomes = FS.readdir(dir); } catch { return; }
    for (const n of nomes) {
        if (n === '.' || n === '..') continue;
        const p = dir + '/' + n; if (FORA.test(p)) continue;
        let no; try { no = FS.lookupPath(p, { follow: false }).node; } catch { continue; }
        if (FS.isLink(no.mode)) continue;
        if (FS.isDir(no.mode)) { fn(p, null); andar(p, fn); } else if (FS.isFile(no.mode)) fn(p, FS.stat(p));
    }
}
/** O que mudou desde a última vez: { gravados: [{path, bytes}], apagados: [path] }. Caminhos começam em programa/ ou raiz/. */
function mudancas() {
    const gravados = [], agora = new Set();
    for (const base of [PROGRAMA, RAIZ]) andar(base, (p, st) => {
        if (!st) return;
        agora.add(p);
        if (vistos.get(p) === marca(st)) return;
        vistos.set(p, marca(st)); gravados.push({ path: p.slice(1), bytes: FS.readFile(p) });
    });
    const apagados = [...vistos.keys()].filter((p) => !agora.has(p));
    apagados.forEach((p) => vistos.delete(p));
    return { gravados, apagados: apagados.map((p) => p.slice(1)) };
}
function escrever(p, bytes) { FS.mkdirTree(p.slice(0, p.lastIndexOf('/'))); FS.writeFile(p, bytes, { canOwn: true }); vistos.set(p, marca(FS.stat(p))); }

// ---------------------------------------------------------------- partida
let acabou = false;
function terminar(codigo) { if (acabou) return; acabou = true; setTimeout(() => nota('fim', { codigo }), 0); }
const aspas = (s) => /[\s"&|<>^()%]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;

var Module = {
    canvas: tela, noInitialRun: false, arguments: [], thisProgram: './boxedwine',
    locateFile: (f) => f.endsWith('.wasm') ? pedido.motor + '.wasm' : f,
    print: (s) => linha(s, false), printErr: (s) => linha(s, true), stdin: () => null,
    setStatus() {}, onAbort: (m) => { nota('erro', 'O motor parou: ' + m); terminar(-1); },
    boxedwineNetworking: { enabled: false },
    boxedwinePresentSoftwareFrame(w, h, dados, estado) { if (dados) noRitmo(() => { mostrar(w, h); pincel.putImageData(new ImageData(new Uint8ClampedArray(dados), w, h), 0, 0); }); livre(estado); },
    boxedwinePresentFrame(w, h, imagem, estado) { if (imagem) noRitmo(Object.assign(() => { mostrar(w, h); pincel.drawImage(imagem, 0, 0); imagem.close?.(); }, { descartar: () => imagem.close?.() })); livre(estado); },
    preRun: [function () {
        Module.addRunDependency('quil');
        (async () => {
            const t = performance.now();
            nota('estado', 'arquivos');
            const wine = new Uint8Array(await (await fetch('wine.zip')).arrayBuffer());
            if (wine.length < 1e6) throw new Error('o Windows embutido não veio inteiro');
            FS.mkdirTree(RAIZ); FS.mkdirTree('/unidade-d'); FS.mkdirTree(PROGRAMA); FS.mkdirTree(LANCADOR);
            FS.createDataFile('/', 'wine.zip', wine, true, true, true);
            for await (const f of pedido.arquivos()) escrever((f.path.startsWith('raiz/') || f.path.startsWith('programa/') ? '/' : PROGRAMA + '/') + f.path, f.bytes);
            for (const p of pedido.apagados || []) { try { FS.unlink('/' + p); } catch {} vistos.delete('/' + p); }
            const pasta = pedido.principal.includes('/') ? pedido.principal.slice(0, pedido.principal.lastIndexOf('/')) : '', nome = pedido.principal.slice(pasta ? pasta.length + 1 : 0);
            const chamada = /\.(bat|cmd)$/i.test(nome) ? 'call ' + aspas(nome) : /\.msi$/i.test(nome) ? 'msiexec /i ' + aspas(nome) : aspas(nome);
            const ajustes = (pedido.registro || []).map((r) => `reg add ${aspas(r.chave)} /v ${r.nome} /t ${r.tipo || 'REG_SZ'} /d ${aspas(r.valor)} /f >nul`);
            FS.writeFile(LANCADOR + '/iniciar.bat', ['@echo off', ...ajustes, 'cd /d "C:\\Programa' + (pasta ? '\\' + pasta.replace(/\//g, '\\') : '') + '"', 'echo 1>C:\\Quil\\inicio.txt', ...(pedido.console ? [] : ['echo QUIL-INICIO']),
                [chamada, ...(pedido.argumentos || []).map(aspas)].join(' '), 'set QUIL_FIM=%errorlevel%', ...(pedido.console ? ['echo.', 'echo [terminou com o codigo %QUIL_FIM%]'] : []), '>C:\\Quil\\fim.txt echo %QUIL_FIM%', ...(pedido.console ? ['pause >nul'] : []), ''].join('\r\n'));
            const p = ['-root', RAIZ, '-zip', 'wine.zip', '-mount', PROGRAMA, GUEST, '-mount', LANCADOR, '/home/username/.wine/dosdevices/c:/Quil', '-mount_drive', '/unidade-d', 'd',
                '-resolution', pedido.tela.width + 'x' + pedido.tela.height];
            if (pedido.tela.bits && pedido.tela.bits !== 32) p.push('-bpp', String(pedido.tela.bits));
            if (!pedido.som) p.push('-nosound');
            for (const [k, v] of Object.entries(pedido.ambiente || {})) p.push('-env', k + '=' + v);
            p.push('-w', GUEST, '/bin/wine', ...(pedido.console ? ['wineconsole'] : []), 'cmd', '/c', 'C:\\Quil\\iniciar.bat');
            Module.arguments.push(...p);
            try { FS.mkdir('/tmp-jit-modules'); } catch {}
            nota('estado', 'iniciando'); nota('motor', `arquivos prontos em ${Math.round(performance.now() - t)} ms`);
            inicio = performance.now();
            Module.removeRunDependency('quil');
        })().catch((e) => { nota('erro', e.message || String(e)); terminar(-1); });
    }],
};
window.alert = (m) => nota('motor', m);
window.addEventListener('error', (e) => { nota('motor', 'erro: ' + e.message); if (/memory|out of bounds|unreachable/i.test(e.message)) { nota('erro', 'O programa parou: ' + e.message); terminar(-1); } });
window.addEventListener('unhandledrejection', (e) => nota('motor', 'erro: ' + (e.reason?.message || e.reason)));

// ---------------------------------------------------------------- toque: um dedo move e clica, dois dedos = botão direito
let dedo = null;
const rato = (tipo, e, botao = 0) => window.dispatchEvent(new MouseEvent(tipo, { clientX: e.clientX, clientY: e.clientY, button: botao, buttons: tipo === 'mouseup' ? 0 : 1 << botao, bubbles: true, cancelable: true }));
window.addEventListener('pointerdown', (e) => {
    if (e.pointerType === 'mouse') return;
    e.preventDefault();
    if (dedo && e.pointerId !== dedo.id) { rato('mouseup', dedo.e, dedo.botao); dedo.botao = 2; rato('mousedown', dedo.e, 2); return; }
    dedo = { id: e.pointerId, e, botao: 0 }; rato('mousemove', e); rato('mousedown', e);
}, true);
window.addEventListener('pointermove', (e) => { if (e.pointerType !== 'mouse' && dedo?.id === e.pointerId) { dedo.e = e; rato('mousemove', e); } }, true);
for (const t of ['pointerup', 'pointercancel']) window.addEventListener(t, (e) => { if (e.pointerType !== 'mouse' && dedo?.id === e.pointerId) { rato('mouseup', e, dedo.botao); dedo = null; } }, true);
for (const t of ['touchstart', 'touchmove', 'touchend']) window.addEventListener(t, (e) => e.preventDefault(), { passive: false });
window.addEventListener('contextmenu', (e) => e.preventDefault());

// ---------------------------------------------------------------- digitar um texto inteiro (teclado do Android, colar): vira teclas do teclado americano
const COM_SHIFT = { '!': 'Digit1', '@': 'Digit2', '#': 'Digit3', $: 'Digit4', '%': 'Digit5', '^': 'Digit6', '&': 'Digit7', '*': 'Digit8', '(': 'Digit9', ')': 'Digit0', _: 'Minus', '+': 'Equal', '{': 'BracketLeft', '}': 'BracketRight', '|': 'Backslash', ':': 'Semicolon', '"': 'Quote', '<': 'Comma', '>': 'Period', '?': 'Slash', '~': 'Backquote' };
const SEM_SHIFT = { ' ': 'Space', '\n': 'Enter', '\t': 'Tab', '\b': 'Backspace', '-': 'Minus', '=': 'Equal', '[': 'BracketLeft', ']': 'BracketRight', '\\': 'Backslash', ';': 'Semicolon', "'": 'Quote', ',': 'Comma', '.': 'Period', '/': 'Slash', '`': 'Backquote' };
const espera = (ms) => new Promise((r) => setTimeout(r, ms));
const tecla = (code, baixa) => window.dispatchEvent(new KeyboardEvent(baixa ? 'keydown' : 'keyup', { code, key: code.replace(/^(Key|Digit)/, ''), bubbles: true, cancelable: true }));
let digitando = Promise.resolve();
/** Devolve os caracteres que o teclado americano não tem (acentos): quem chamou avisa a pessoa. */
function digitar(texto) {
    const fora = [];
    const plano = [...texto.normalize('NFC').replace(/\r\n?/g, '\n')].flatMap((c) => {
        const sem = c.normalize('NFD').replace(/[\u0300-\u036f]/g, ''); if (sem !== c) fora.push(c);
        return [...sem].map((d) => /[a-z]/i.test(d) ? [`Key${d.toUpperCase()}`, d !== d.toLowerCase()] : /\d/.test(d) ? [`Digit${d}`, false] : SEM_SHIFT[d] ? [SEM_SHIFT[d], false] : COM_SHIFT[d] ? [COM_SHIFT[d], true] : (fora.push(d), null)).filter(Boolean);
    });
    digitando = digitando.then(async () => { for (const [code, shift] of plano) { if (shift) tecla('ShiftLeft', true); tecla(code, true); await espera(18); tecla(code, false); if (shift) tecla('ShiftLeft', false); await espera(18); } });
    return digitando.then(() => fora);
}

pedido.ligar({
    tecla,
    mover(dx, dy) { if (typeof _boxedwineEmscriptenMouseMove === 'function') _boxedwineEmscriptenMouseMove(dx, dy, 1); },
    botao(n, baixo) { if (typeof _boxedwineEmscriptenMouseButton === 'function') _boxedwineEmscriptenMouseButton(baixo ? 1 : 0, n, 0, 0, 1); },
    escrever: digitar,
    mudancas, esquecer: (paths) => paths.forEach((p) => vistos.delete('/' + p)), quadros: () => quadros, ajustar(o) { Object.assign(pedido.tela, o); palco.classList.toggle('nitido', !!pedido.tela.nitido); ajustar(); },
    imagem: () => new Promise((ok) => (quadro.style.display === 'none' ? tela : quadro).toBlob(ok, 'image/png')),
    memoria: () => typeof HEAPU8 === 'object' ? HEAPU8.length : 0,
});
ajustar();
const s = document.createElement('script'); s.src = pedido.motor + '.js'; s.onerror = () => { nota('erro', 'o motor do Windows não carregou'); terminar(-1); }; document.body.append(s);
