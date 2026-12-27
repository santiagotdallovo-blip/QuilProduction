// Programas do Windows de 64 bits, .NET e Win32 pesado: Wine de verdade (Debian) no Linux do Quil, com a tela por um socket de arquivo e o noVNC.
// Mesma sessão do windows.js. Precisa do Modo de código confiável e da permissão termux; baixa o motor na primeira vez, uma vez para todos os apps.
// Num aparelho ARM64 o Wine x86-64 roda pelo Box64. Sem internet para o programa, a não ser que a pessoa ligue em Ajustes.
import RFB from './linux/novnc/core/rfb.js';
const VERSAO = '2', AQUI = new URL('./linux/', import.meta.url).href, MOTOR = 'quil-windows';
const texto = async (n) => { const r = await fetch(AQUI + n); if (!r.ok) throw new Error('falta ' + n); return (await r.text()).replace(/\r/g, ''); };
const espera = (ms) => new Promise((r) => setTimeout(r, ms));
const FASES = { pacotes: 'Instalando o Wine…', windows: 'Preparando o Windows…', direct3d: 'Baixando o Direct3D 12…', bits32: 'Baixando a parte de 32 bits…', net: 'Baixando o .NET…', netinstala: 'Instalando o .NET…' };

/** O motor já está neste aparelho? */
export const instalado = async () => (await Quil.call('distro.list', { name: MOTOR })).distros.length > 0;

/** Instala o que faltar. onEstado(fase, {texto, info}). net: o programa precisa do .NET Framework. */
export async function preparar({ net = false, bits32 = false, onEstado = () => {}, signal } = {}) {
    const d = await Quil.linux.distro('debian', { name: MOTOR, signal, onprogress: ({ phase, bytes, total }) => onEstado('baixando', { texto: phase === 'extract' ? 'Abrindo a base do Linux…' : 'Baixando a base do Linux…', info: total > 0 ? `${Math.round(bytes / total * 100)}% de ${Math.round(total / 1e6)} MB` : '' }) });
    const modelo = net ? 'modelo-net' : 'modelo';
    const tem = (await d.sh('cat /opt/quil/' + modelo + '/.versao 2>/dev/null')).stdout.trim(); if (tem === VERSAO + '+32' || (tem === VERSAO && !bits32)) return { d, modelo };
    onEstado('instalando', { texto: 'Instalando o Wine…', info: 'Só na primeira vez. Pode levar alguns minutos.' });
    let erro = '', resto = '', etapa = 'pacotes'; const ler = new TextDecoder();
    const p = await d.spawn('', [], { engine: { net, bits32 }, network: true, signal });
    p.on('data', (b) => {
        const linhas = (resto + ler.decode(b, { stream: true })).split('\n'); resto = linhas.pop();
        for (const l of linhas) {
            const m = /^@quil (\S+) ?(.*)$/.exec(l); if (!m) continue;
            if (m[1] === 'erro') erro = m[2];
            else if (m[1] === 'pct') { const [t, n] = m[2].split(' '); onEstado('instalando', { texto: t === 'dlstatus' ? 'Baixando o Wine…' : 'Instalando o Wine…', info: `${n}%` }); }
            else if (FASES[m[1]]) { etapa = m[1]; onEstado('instalando', { texto: FASES[m[1]], info: m[1] === 'bits32' ? '104 MB, só na primeira vez.' : 'Só na primeira vez.' }); }
        }
    });
    const r = await p.done;
    if (r.exitCode !== 0) throw new Error(erro || `A instalação parou em “${FASES[etapa]}” (código ${r.exitCode}). Abra de novo para continuar de onde parou.`);
    return { d, modelo };
}

// ---------------------------------------------------------------- quem desenha: escolhido pelo que foi medido neste aparelho
const NOMES = { gl: 'OpenGL', d3d9: 'Direct3D 9', d3d11: 'Direct3D 11', d3d12: 'Direct3D 12' };
const lerVideo = (t) => { const [id, ...l] = t.trim().split('\n'), r = { id, medidas: {} }; for (const x of l) { const [api, via, mediana, p95, ok] = x.split(' '); (r.medidas[api] ||= {})[via] = { mediana: +mediana, p95: +p95, ok: ok === '1' }; } return r; };

/** O que a cena de referência levou em cada caminho gráfico deste aparelho; mede na primeira vez e quando o driver da GPU muda. {medidas: {d3d9: {cpu|dxvk|gpu: {mediana, p95, ok}}}} */
export async function medirVideo({ d, onEstado = () => {}, signal, denovo = false } = {}) {
    d ||= (await preparar({ onEstado, signal })).d;
    const ja = (await d.sh('[ "$(head -n 1 /opt/quil/video 2>/dev/null)" = "$QUIL_GPU_ID ' + VERSAO + '" ] && cat /opt/quil/video')).stdout; if (ja && !denovo) return lerVideo(ja);
    let n = 0, resto = ''; const ler = new TextDecoder(), p = await d.spawn('', [], { engine: { video: true, denovo }, signal });
    p.on('stdout', (b) => { const l = (resto + ler.decode(b, { stream: true })).split('\n'); resto = l.pop(); for (const x of l) { const m = /^@quil medindo (\S+)/.exec(x); if (m) onEstado('instalando', { texto: 'Medindo o vídeo deste aparelho…', info: `${NOMES[m[1]]} (${++n} de 10). Só na primeira vez.` }); } });
    await p.done; return lerVideo((await d.sh('cat /opt/quil/video 2>/dev/null')).stdout || '-');
}

/** De um pedido ('auto' | 'gl' | 'dxvk' | 'gpu') e das medidas, quem faz cada parte. api: a interface principal do programa, ou '' se não se sabe. O DXVK do motor é só de 64 bits: um programa de 32 fica com o WineD3D. */
export function escolherVideo(pedido, video, api = '', bits = 64) {
    const nome = (via) => ({ cpu: api === 'gl' ? 'OpenGL no processador' : 'WineD3D no processador', dxvk: api === 'd3d12' ? 'VKD3D-Proton (Vulkan no processador)' : 'DXVK (Vulkan no processador)', gpu: api === 'gl' ? 'OpenGL na GPU do aparelho' : 'WineD3D na GPU do aparelho' })[via];
    if (pedido === 'gl') return { GL: 'cpu', D9: 'wine', DX: 'wine', via: 'cpu', nome: nome('cpu') };
    if (pedido === 'dxvk' && bits !== 32) return { GL: 'cpu', D9: 'dxvk', DX: 'dxvk', via: 'dxvk', nome: nome('dxvk') };
    if (pedido === 'gpu') return { GL: 'gpu', D9: 'wine', DX: 'wine', via: 'gpu', nome: nome('gpu') };
    const m = video?.medidas || {}, custo = (a, v) => { const x = m[a]?.[v]; return x?.ok && x.mediana > 0 ? x.mediana + x.p95 : Infinity; };
    // o WineD3D no processador é o caminho mais compatível: outro só ganha dele se for pelo menos 10% mais rápido
    const melhor = (a, vias) => vias.reduce((b, v) => (custo(a, v) < custo(a, b) * (b === 'cpu' ? 0.9 : 1) ? v : b)), principal = api || 'd3d9';
    const via = melhor(principal, principal === 'gl' || bits === 32 ? ['cpu', 'gpu'] : ['cpu', 'dxvk', 'gpu']), GL = via === 'gpu' ? 'gpu' : 'cpu', dx = (a) => bits !== 32 && (principal === a ? via : melhor(a, [GL, 'dxvk'])) === 'dxvk' ? 'dxvk' : 'wine';
    return { GL, D9: dx('d3d9'), DX: dx(principal === 'd3d12' ? 'd3d12' : 'd3d11'), via, nome: nome(via), medida: m[principal]?.[via]?.mediana || 0 };
}

// code do teclado -> símbolo do X11. O servidor de tela ignora a tecla que chega só com o código, sem o símbolo.
const TECLAS = { Space: 0x20, Minus: 0x2d, Equal: 0x3d, BracketLeft: 0x5b, BracketRight: 0x5d, Backslash: 0x5c, Semicolon: 0x3b, Quote: 0x27, Backquote: 0x60, Comma: 0x2c, Period: 0x2e, Slash: 0x2f, IntlBackslash: 0x3c,
    Backspace: 0xff08, Tab: 0xff09, Enter: 0xff0d, Pause: 0xff13, ScrollLock: 0xff14, Escape: 0xff1b, Home: 0xff50, ArrowLeft: 0xff51, ArrowUp: 0xff52, ArrowRight: 0xff53, ArrowDown: 0xff54, PageUp: 0xff55, PageDown: 0xff56, End: 0xff57,
    PrintScreen: 0xff61, Insert: 0xff63, ContextMenu: 0xff67, NumLock: 0xff7f, Delete: 0xffff, ShiftLeft: 0xffe1, ShiftRight: 0xffe2, ControlLeft: 0xffe3, ControlRight: 0xffe4, CapsLock: 0xffe5, AltLeft: 0xffe9, AltRight: 0xffea, MetaLeft: 0xffeb, MetaRight: 0xffec,
    NumpadEnter: 0xff8d, NumpadMultiply: 0xffaa, NumpadAdd: 0xffab, NumpadSubtract: 0xffad, NumpadDecimal: 0xffae, NumpadDivide: 0xffaf };
const simbolo = (code) => { const m = /^(?:Key([A-Z])|Digit(\d)|Numpad(\d)|F(\d{1,2}))$/.exec(code); return !m ? TECLAS[code] || 0 : m[1] ? m[1].toLowerCase().charCodeAt(0) : m[2] ? 0x30 + +m[2] : m[3] ? 0xffb0 + +m[3] : 0xffbd + +m[4]; };
const SIMBOLOS = { '\n': 0xFF0D, '\t': 0xFF09, '\b': 0xFF08 };

export function abrir(o) {
    const quadro = document.createElement('div'); quadro.style.cssText = 'width:100%;height:100%;background:#000;overflow:hidden'; quadro.setAttribute('role', 'application'); quadro.setAttribute('aria-label', 'Programa do Windows');
    const estado = { fase: 'carregando', saida: '', codigo: null, ms: null, erro: null, motor: [] }, inicio = performance.now(), parar = new AbortController();
    const chave = o.chave, t = Object.assign({ width: 1024, height: 768, bits: 32 }, o.tela), [w, h] = [t.width, t.height];
    let acabou, d = null, proc = null, ponte = null, pulso = null, audio = null, video = null, rfb = null, quadros = 0, fechado = false, x = w / 2, y = h / 2, botoes = 0; const fim = new Promise((r) => { acabou = r; });
    const fase = (f, i) => { estado.fase = f; if (f === 'rodando') estado.ms = Math.round(performance.now() - inicio); o.onEstado?.(f, i); };
    const errar = (m) => { if (fechado || estado.erro) return; estado.erro = m; o.onErro?.(m); };
    const dentro = { CHAVE: chave, PRINCIPAL: o.principal, WINEDEBUG: '-all' };

    // -------------------------------------------- tela: o socket do Xvnc chega por um socat e vira o "canal" do noVNC
    async function ligarTela() {
        ponte = await d.spawn('/usr/bin/socat', ['-b', '262144', '-', 'UNIX-CONNECT:/tmp/quil.vnc']);
        const canal = { binaryType: 'arraybuffer', protocol: '', readyState: 'open', onopen: null, onmessage: null, onclose: null, onerror: null, send: (b) => { ponte.write(b instanceof Uint8Array ? b.slice() : new Uint8Array(b)); }, close: () => { canal.readyState = 'closed'; ponte.kill().catch(() => {}); } };
        ponte.on('stderr', (b) => { estado.motor.push('tela: ' + new TextDecoder().decode(b).trim()); }); ponte.on('stdout', (b) => canal.onmessage?.({ data: b.buffer.byteLength === b.byteLength ? b.buffer : b.slice().buffer })); ponte.on('exit', () => { canal.readyState = 'closed'; canal.onclose?.({ code: 1000, reason: '', wasClean: true }); });
        rfb = new RFB(quadro, canal, { shared: true }); rfb.scaleViewport = true; rfb.focusOnClick = true; rfb.background = '#000'; rfb.qualityLevel = 9; rfb.compressionLevel = 0; rfb.showDotCursor = false;
        const virar = rfb._display.flip.bind(rfb._display); rfb._display.flip = (fila) => { if (!fila && rfb._display._renderQ.length) return virar(); const pintar = () => { quadros++; virar(true); }; if (o.ritmo) o.ritmo(pintar); else pintar(); };
        const tela = quadro.querySelector('canvas'); if (tela && t.nitido) tela.style.imageRendering = 'pixelated';
        await new Promise((ok, no) => { rfb.addEventListener('connect', ok, { once: true }); rfb.addEventListener('disconnect', () => no(new Error('a tela do programa fechou')), { once: true }); setTimeout(() => no(new Error('a tela do programa não respondeu')), 20000); });
        o.onTela?.({ width: w, height: h });
    }

    // -------------------------------------------- som: 48 kHz estéreo do PulseAudio, em blocos de 10 ms que só chegam quando há som
    async function ligarSom() {
        pulso = await d.spawn('/opt/quil/quilsom', ['/tmp/quil.som']); if (fechado) return void pulso.kill();
        pulso.done.then((r) => { if (!fechado && r.exitCode) estado.motor.push('som: a ponte de som parou (código ' + r.exitCode + ')'); });
        audio = new AudioContext({ sampleRate: 48000, latencyHint: 'interactive' }); let quando = 0, sobra = new Uint8Array(0); estado.som = { blocos: 0, pico: 0 };
        const acordar = () => { if (audio?.state === 'suspended') audio.resume().catch(() => {}); }; acordar(); for (const t of ['pointerdown', 'keydown']) quadro.addEventListener(t, acordar, true);
        pulso.on('stdout', (b) => {
            const t = new Uint8Array(sobra.length + b.length); t.set(sobra); t.set(b, sobra.length); const n = t.length >> 2; sobra = t.slice(n * 4); if (!n || !audio) return;
            const pcm = new Int16Array(t.buffer, 0, n * 2), buf = audio.createBuffer(2, n, 48000), e = buf.getChannelData(0), r = buf.getChannelData(1); let pico = 0;
            for (let i = 0; i < n; i++) { e[i] = pcm[i * 2] / 32768; r[i] = pcm[i * 2 + 1] / 32768; if (e[i] > pico) pico = e[i]; }
            estado.som.blocos++; if (pico > estado.som.pico) estado.som.pico = pico;
            const agora = audio.currentTime; if (quando < agora) quando = agora + 0.04; else if (quando - agora > 0.3) return; // atrasou: recomeça; acumulou: pula, para o som não descolar da imagem
            const f = audio.createBufferSource(); f.buffer = buf; f.connect(audio.destination); f.start(quando); quando += n / 48000;
        });
    }

    (async () => {
        const base = o.principal.replace(/\\/g, '/'), tipo = /\.msi$/i.test(base) ? 'msi' : /\.(bat|cmd)$/i.test(base) ? 'bat' : 'exe', soTexto = !!o.soTexto && !o.console;
        const p = await preparar({ net: !!o.net, bits32: o.bits === 32, onEstado: fase, signal: parar.signal }); d = p.d; if (fechado) return;
        const grafico = o.grafico || 'auto';
        if (o.forte || grafico !== 'auto') { if (grafico === 'auto') { const v = await medirVideo({ d, onEstado: fase, signal: parar.signal }); if (fechado) return; video = escolherVideo('auto', v, o.api, o.bits); } else video = escolherVideo(grafico, null, o.api, o.bits); estado.video = video; o.onVideo?.(video); }
        fase('iniciando');
        const env = { ...dentro, ...o.ambiente, PRINCIPAL: base, ORIGEM: String(o.origem || '1'), MODELO: p.modelo, TELA: `${w}x${h}`, CORES: String(t.bits === 16 ? 16 : 24), MODO: soTexto ? 'texto' : o.console ? 'console' : 'janela', TIPO: tipo, WINVER: o.windows || 'win10', GL: video?.GL || 'cpu', D9: video?.D9 || 'wine', DX: video?.DX || 'wine', SOM: o.som === false || soTexto ? '0' : '1', QUADROS: String(Math.round(o.ritmo?.fps || 0)), INSTALADO: o.instalado || '', APAGADOS: (o.apagados || []).join('\n') };
        const saida = new TextDecoder(), log = new TextDecoder(); let resto = '', restoErro = '', viu = false, codigo = null; const novos = [];
        const passar = (s) => { estado.saida = (estado.saida + s).slice(-400000); o.onSaida?.(s); };
        proc = await d.spawn('/bin/sh', ['-c', await texto('ambiente.sh') + await texto('abrir.sh'), 'abrir', ...(o.argumentos || [])], { env, appFiles: true, gpu: video?.GL === 'gpu', network: !!o.internet, offline: !o.internet, timeout: 86400000 });
        proc.on('stdout', (b) => {
            resto += saida.decode(b, { stream: true }); let i;
            while ((i = resto.indexOf('\n')) >= 0) {
                const l = resto.slice(0, i); resto = resto.slice(i + 1); const m = /^@quil (\S+) ?(.*)$/.exec(l.replace(/\r$/, ''));
                if (!m) { passar(l.replace(/\r$/, '') + '\n'); continue; }
                if (m[1] === 'erro') errar(m[2]);
                else if (m[1] === 'atalho') { const [nome, caminho] = m[2].split('|'); if (caminho && !novos.some((x) => x.caminho.toLowerCase() === caminho.toLowerCase())) novos.push({ nome, caminho }); }
                else if (m[1] === 'instalado') { if (!novos.some((x) => x.caminho.toLowerCase() === m[2].toLowerCase()) && !/(^|\/)(unins\w*|setup|install\w*|update\w*|vc_?redist\S*|dxsetup|crash\w*|\w*helper)\.exe$/i.test(m[2])) novos.push({ nome: m[2].split('/').pop().replace(/\.exe$/i, ''), caminho: m[2] }); }
                else if (m[1] === 'fim') codigo = +m[2];
                else if (m[1] === 'som') ligarSom().catch((e) => estado.motor.push('som: ' + e.message));
                else if (m[1] === 'tela') { if (soTexto) { viu = true; fase('rodando'); } else ligarTela().then(() => esperarJanela()).catch((e) => errar(e.message)); }
            }
            // uma pergunta sem fim de linha ("Seu nome: ") aparece logo; uma linha do Quil pela metade espera
            if (resto && !'@quil '.startsWith(resto.slice(0, 6)) && !resto.startsWith('@quil ')) { passar(resto); resto = ''; }
        });
        proc.on('stderr', (b) => { const l = (restoErro + log.decode(b, { stream: true })).split('\n'); restoErro = l.pop(); for (const s of l) { if (video?.GL === 'gpu' && /lost connection to rendering server|vtest/i.test(s)) { o.onGpuFalhou?.(); errar('A GPU do aparelho parou com este programa. Abra de novo: ele passa a usar o processador.'); } estado.motor.push(s); if (estado.motor.length > 200) estado.motor.shift(); o.onMotor?.(s); } });
        // a pessoa vê o programa quando a primeira janela aparece, não quando o fundo azul liga
        async function esperarJanela() {
            const t0 = performance.now(), passou = (desde, ms) => performance.now() - desde >= ms, seguir = () => !viu && !fechado;
            while (seguir() && !passou(t0, 60000) && !(rfb && temJanela())) await espera(120);
            // a moldura chega antes dos botões e do texto: espera a tela ficar 600 ms sem mudar (um jogo muda sempre, então no máximo 2,5 s)
            const t1 = performance.now(); let n = quadros, desde = t1; while (seguir() && !passou(t1, 2500) && !passou(desde, 600)) { await espera(50); if (quadros !== n) { n = quadros; desde = performance.now(); } }
            if (seguir()) { viu = true; fase('rodando'); rfb?.focus({ preventScroll: true }); }
        }
        const r = await proc.done; if (resto && !resto.startsWith('@quil')) passar(resto);
        if (fechado) return;
        if (codigo === null && !estado.erro) errar(r.exitCode === 137 ? 'O sistema encerrou o programa (falta de memória?).' : `O Wine parou (código ${r.exitCode}). ${estado.motor.slice(-2).join(' ').slice(0, 200)}`);
        if (codigo !== null) { if (!viu) { viu = true; fase('rodando'); } estado.fase = 'terminou'; estado.codigo = codigo; o.onFim?.({ codigo, instalados: novos }); }
        acabou({ codigo });
    })().catch((e) => { errar(e.code === 'trusted_mode_off' ? 'Programas de 64 bits rodam com a identidade do Quil. Ligue o Modo de código confiável em Ajustes do Quil e abra de novo.' : e.code === 'cancelled' ? 'Instalação cancelada. Abra de novo quando quiser continuar.' : e.message); acabou({ codigo: null }); });

    /** O fundo do Windows é de uma cor só; qualquer outra coisa na tela é janela. Olha uma cópia pequena: ler a tela inteira a cada 120 ms travaria a GPU. */
    const olho = document.createElement('canvas'); olho.width = 80; olho.height = 60;
    function temJanela() {
        const c = quadro.querySelector('canvas'); if (!c?.width) return false; const g = olho.getContext('2d', { willReadFrequently: true });
        g.imageSmoothingEnabled = false; g.drawImage(c, 0, 0, 80, 60); return new Set(new Uint32Array(g.getImageData(0, 0, 80, 60).data.buffer)).size > 2;
    }
    const ponteiro = () => { if (rfb) RFB.messages.pointerEvent(rfb._sock, Math.round(x), Math.round(y), botoes); };
    const guardar = async () => {
        if (!d || !estado.ms) return null;
        const r = await d.sh(await texto('guardar.sh'), { env: dentro, appFiles: true, timeout: 600000 });
        if (r.exitCode === 94) throw new Error('sem espaço para guardar'); if (r.exitCode !== 0) throw new Error(r.stderr.slice(-300) || 'código ' + r.exitCode);
        const de = (k) => r.stdout.split('\n').filter((l) => l.startsWith(k)).map((l) => l.slice(k.length)); return { apagados: de('apagado '), novos: de('novo ') };
    };
    return {
        quadro, estado, fim,
        tecla: (code, baixa) => rfb?.sendKey(simbolo(code), code, baixa), tocar: async (code, ms = 60) => { rfb?.sendKey(simbolo(code), code, true); setTimeout(() => rfb?.sendKey(simbolo(code), code, false), ms); },
        mover: (dx, dy) => { x = Math.max(0, Math.min(w - 1, x + dx)); y = Math.max(0, Math.min(h - 1, y + dy)); ponteiro(); }, botao: (n, baixo) => { const b = n === 2 ? 4 : n === 1 ? 2 : 1; botoes = baixo ? botoes | b : botoes & ~b; ponteiro(); },
        escrever: async (s) => { if (!rfb) { await proc?.write(s); return []; } for (const c of s) { const k = c.codePointAt(0), sim = SIMBOLOS[c] || (k < 256 ? k : 0x01000000 | k); rfb.sendKey(sim, null, true); rfb.sendKey(sim, null, false); await espera(8); } return []; },
        /** Grava direto nos dados do app o que mudou; devolve {apagados, novos}. */
        salvar: guardar, mudancas: null, quadros: () => quadros, ajustar: () => {}, memoria: () => 0,
        imagem: () => new Promise((r) => { const c = quadro.querySelector('canvas'); if (c) c.toBlob(r, 'image/png'); else r(null); }),
        async fechar() { if (fechado) return; fechado = true; parar.abort(); try { rfb?.disconnect(); } catch { /* já fechou */ } ponte?.kill().catch(() => {}); pulso?.kill().catch(() => {}); audio?.close().catch(() => {}); audio = null; await proc?.kill().catch(() => {}); if (estado.codigo === null) { estado.fase = 'fechado'; acabou({ codigo: null }); } quadro.remove(); },
    };
}
export const versao = { motor: 'Wine da Debian no Linux do Quil', bits: [64], tela: 'noVNC 1.7.0' };
