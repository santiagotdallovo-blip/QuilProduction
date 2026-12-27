// Abridor do Quil: transforma um arquivo comum (script, programa de DOS, .bat, imagem, planilha, modelo 3D...) num app do Quil.
// O Quil monta o pacote na importação: abrir.json diz o que há em arquivo/ e qual é o principal.
const $ = (id) => document.getElementById(id);
const main = $('main'), tools = $('tools');
const el = (tag, attrs = {}, ...kids) => {
    const n = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs)) { if (k.startsWith('on')) n.addEventListener(k.slice(2), v); else if (v === true) n.setAttribute(k, ''); else if (v !== false && v != null) n.setAttribute(k, v); }
    for (const k of kids.flat()) if (k != null) n.append(k);
    return n;
};
const button = (label, onclick, cls = '') => el('button', { type: 'button', onclick, class: cls }, label);
const note = (...text) => el('div', { class: 'note' }, ...text);
const size = (n) => n < 1024 ? n + ' B' : n < 1048576 ? (n / 1024).toFixed(1) + ' KB' : (n / 1048576).toFixed(1) + ' MB';
const url = (path) => 'arquivo/' + path.split('/').map(encodeURIComponent).join('/');
const bytesOf = async (path) => { const r = await fetch(url(path)); if (!r.ok) throw new Error(`não foi possível ler ${path} (${r.status})`); return new Uint8Array(await r.arrayBuffer()); };
/** Texto: UTF-8 (com ou sem BOM), UTF-16 ou, se não for nenhum, a codificação antiga do Windows. */
export function decode(bytes) {
    if (bytes[0] === 0xff && bytes[1] === 0xfe) return new TextDecoder('utf-16le').decode(bytes);
    if (bytes[0] === 0xfe && bytes[1] === 0xff) return new TextDecoder('utf-16be').decode(bytes);
    try { return new TextDecoder('utf-8', { fatal: true }).decode(bytes); } catch { return new TextDecoder('windows-1252').decode(bytes); }
}
const textOf = async (path) => decode(await bytesOf(path));
let leave = null; // o que encerrar ao sair do arquivo aberto
const show = (...nodes) => { main.replaceChildren(...nodes); };
const fail = (e) => show(el('div', { class: 'pad' }, note(el('strong', { class: 'bad' }, 'Não deu para abrir. '), String(e && e.message || e))));

// ------------------------------------------------------------------ console de texto (bat, Python, JS, C...)
function terminal(onLine) {
    const screen = el('div', { class: 'screen', role: 'log', 'aria-live': 'polite', tabindex: '0' });
    const input = el('input', { type: 'text', autocomplete: 'off', autocapitalize: 'off', spellcheck: 'false', 'aria-label': 'Resposta para o programa', placeholder: 'Digite e toque em Enviar' });
    const form = el('form', {}, input, el('button', { type: 'submit', class: 'primary' }, 'Enviar'));
    let waiting = null, waitingKey = null, size = 0;
    form.addEventListener('submit', (e) => {
        e.preventDefault();
        const v = input.value; input.value = '';
        if (waitingKey) { const w = waitingKey; waitingKey = null; w(v || '\r'); }
        else if (waiting) { const w = waiting; waiting = null; print(v + '\n'); w(v); }
        else if (onLine) { print(v + '\n'); onLine(v); }
    });
    document.addEventListener('keydown', (e) => { if (waitingKey && document.activeElement !== input && e.key.length === 1) { const w = waitingKey; waitingKey = null; w(e.key); } });
    screen.addEventListener('click', () => { if (waitingKey) { const w = waitingKey; waitingKey = null; w('\r'); } else if (waiting) input.focus(); });
    const print = (t, cls) => {
        const s = t.replace(/\r\n/g, '\n').replace(/\r/g, '');
        size += s.length;
        if (cls) screen.append(el('span', { class: cls }, s)); else { const last = screen.lastChild; if (last && last.nodeType === 3 && last.length < 4000) last.appendData(s); else screen.append(document.createTextNode(s)); }
        while (size > 400000 && screen.firstChild) { size -= screen.firstChild.textContent.length; screen.firstChild.remove(); }
        screen.scrollTop = screen.scrollHeight;
    };
    return {
        node: el('div', { class: 'console' }, screen, form), screen, print, clear: () => { screen.replaceChildren(); size = 0; },
        readLine: (prompt) => { print(prompt); input.focus({ preventScroll: true }); return new Promise((r) => { waiting = r; }); },
        readKey: () => new Promise((r) => { waitingKey = r; }),
        release: () => { waiting?.(null); waitingKey?.('\u0003'); waiting = waitingKey = null; },
    };
}

const CGA = ['#000', '#0037da', '#13a10e', '#3a96dd', '#c50f1f', '#881798', '#c19c00', '#ccc', '#767676', '#3b78ff', '#16c60c', '#61d6d6', '#e74856', '#b4009e', '#f9f1a5', '#f2f2f2'];

async function openBatch(file) {
    // um .bat que chama os .exe que vieram junto é do Windows; o interpretador próprio (mais rápido) fica para os que só usam comandos
    const inside = config.files.filter((f) => f.kind === 'windows' || f.kind === 'dos'), script = inside.length ? (await textOf(file.path)).toLowerCase() : '';
    const called = inside.filter((f) => script.includes(f.path.split('/').pop().toLowerCase().replace(/\.(exe|com)$/, '')));
    if (called.length) return openProgram(Object.assign({}, file, { chama: called.some((f) => f.kind === 'windows') ? 'windows' : 'dos' }));
    const { Batch, MemoryFiles } = await import('./lote.js');
    const t = terminal();
    show(t.node);
    let run = null;
    const start = async () => {
        run?.stop(); t.release(); t.clear();
        const files = new MemoryFiles();
        // os arquivos de texto do pacote ficam na mesma pasta do script; os alterados voltam do armazenamento do app
        for (const f of config.files) if (f.size < 2e6 && ['batch', 'text', 'csv', 'json', 'markdown', 'code'].includes(f.kind)) files.write('C:\\Quil\\' + f.path.replace(/\//g, '\\'), await textOf(f.path));
        const saved = await Quil.fs.readJSON('lote-arquivos.json').catch(() => ({}));
        for (const [p, d] of Object.entries(saved)) files.write(p, d);
        const before = new Map([...files.entries].filter(([, e]) => e.data !== null).map(([k, e]) => [k, e.data]));
        const io = {
            out: (s) => t.print(s), clear: t.clear, title: (x) => { $('title').textContent = x || config.title; },
            color: (c) => { t.screen.style.background = CGA[parseInt(c[0], 16)] || ''; t.screen.style.color = CGA[parseInt(c[1], 16)] || ''; },
            readLine: t.readLine, readKey: t.readKey, sleep: (ms) => new Promise((r) => setTimeout(r, ms)),
            open: (u) => Quil.system.openUrl(u).then(() => true, () => false), external: async () => null,
        };
        const me = run = new Batch(io, files, { cwd: 'C:\\Quil' + (file.path.includes('/') ? '\\' + file.path.slice(0, file.path.lastIndexOf('/')).replace(/\//g, '\\') : '') });
        try {
            const code = await me.run(await textOf(file.path), 'C:\\Quil\\' + file.path.replace(/\//g, '\\'));
            t.print(`\n[terminou com o código ${code}]\n`, 'dim');
        } catch (e) { if (e.code !== 'aborted') t.print('\n' + e.message + '\n', 'bad'); }
        if (me.unsupported.size) t.print(`[não existem no Quil: ${[...me.unsupported].join(', ')} — são programas ou recursos do Windows]\n`, 'dim');
        const changed = {};
        for (const [k, e] of files.entries) if (e.data !== null && before.get(k) !== e.data) changed[e.path] = e.data;
        if (Object.keys(changed).length) await Quil.fs.writeJSON('lote-arquivos.json', Object.assign(saved, changed)).catch(() => {});
    };
    tools.append(button('Rodar de novo', start), button('Parar', () => { run?.stop(); t.release(); }), button('No Windows', () => open(file, 'windows-leve')), button('No MS-DOS', () => open(file, 'dos')));
    leave = () => { run?.stop(); t.release(); };
    start();
}

// ------------------------------------------------------------------ código
async function openCode(file) {
    const lang = file.lang;
    let source = await textOf(file.path);
    if (/\.ipynb$/i.test(file.path)) source = JSON.parse(source).cells.map((c) => { const s = [].concat(c.source).join(''); return c.cell_type === 'code' ? s.replace(/^\s*[%!].*$/gm, '# $&') : s.replace(/^/gm, '# '); }).join('\n\n');
    const t = terminal();
    const editor = el('textarea', { 'aria-label': 'Código', spellcheck: 'false', style: 'width:100%;min-height:36dvh;font-family:ui-monospace,monospace;resize:vertical' });
    editor.value = await Quil.fs.readText('codigo-' + file.path.replace(/\W+/g, '_')).catch(() => source);
    const codeBox = el('details', {}, el('summary', { style: 'padding:12px;min-height:44px' }, `Código (${file.path})`), editor);
    const box = el('div', { style: 'height:100%;display:flex;flex-direction:column' }, codeBox, el('div', { style: 'flex:1;min-height:0' }, t.node));
    show(box);
    let stop = null;
    const run = async () => {
        t.clear(); const code = editor.value;
        if (code !== source) Quil.fs.writeText('codigo-' + file.path.replace(/\W+/g, '_'), code).catch(() => {});
        const t0 = performance.now();
        try {
            if (lang === 'python') {
                t.print('Preparando o Python (vai dentro do Quil, sem internet)…\n', 'dim');
                const p = await Quil.pyodide.load();
                p.setStdout({ batched: (s) => t.print(s + '\n') }); p.setStderr({ batched: (s) => t.print(s + '\n', 'bad') });
                p.setStdin({ stdin: () => window.prompt('O programa pede uma entrada:') });
                for (const f of config.files) if (f.path !== file.path && f.size < 2e7) { const at = '/home/pyodide/' + f.path; p.FS.mkdirTree(at.slice(0, at.lastIndexOf('/'))); p.FS.writeFile(at, await bytesOf(f.path)); }
                await p.runPythonAsync(code, { filename: file.path });
            } else if (lang === 'javascript' || lang === 'typescript') {
                const js = lang === 'typescript' ? (await Quil.ts.transpile(code, { fileName: file.path })).js : code;
                const out = (cls) => (...a) => t.print(a.map((x) => typeof x === 'string' ? x : (() => { try { return JSON.stringify(x, null, 1); } catch { return String(x); } })()).join(' ') + '\n', cls);
                const c = Object.assign(Object.create(console), { log: out(), info: out(), warn: out('dim'), error: out('bad'), debug: out('dim') });
                const isModule = /^\s*(import|export)\b/m.test(js);
                if (isModule) { window.__quilConsole = c; await import(URL.createObjectURL(new Blob(['const console = window.__quilConsole;\n' + js], { type: 'text/javascript' }))); }
                else { const r = await (0, eval)(`(async (console, require, module, exports) => {${js}\n})`)(c, (n) => { throw new Error(`require('${n}'): use o Node do Quil (Quil.node.run)`); }, { exports: {} }, {}); if (r !== undefined) c.log(r); }
            } else {
                t.print(`Preparando ${file.label} no Linux do Quil. Na primeira vez ele instala o que falta (precisa de internet)…\n`, 'dim');
                const ac = new AbortController(); stop = () => ac.abort();
                await Quil.languages.ensure(lang);
                const files = {};
                for (const f of config.files) if (f.path !== file.path && f.size < 5e6 && !f.path.includes('/')) files[f.path] = await bytesOf(f.path);
                const r = await Quil.languages.run(lang, code, { files, timeout: 600000, signal: ac.signal, onStdout: (s) => t.print(s), onStderr: (s) => t.print(s, 'bad') });
                if (r.exitCode !== 0) t.print(`\n[código de saída ${r.exitCode}]\n`, 'bad');
            }
            t.print(`\n[terminou em ${((performance.now() - t0) / 1000).toFixed(1)} s]\n`, 'dim');
        } catch (e) { t.print('\n' + (e.message || e) + '\n', 'bad'); if (e.code === 'trusted_mode_off' || /confi/i.test(e.message || '')) t.print('Ligue em Ajustes → Modo de código confiável para usar o Linux nativo.\n', 'dim'); }
    };
    tools.append(button('Executar', run, 'primary'));
    leave = () => stop?.();
    run();
}

async function openWasm(file) {
    const t = terminal(); show(t.node);
    const bytes = await bytesOf(file.path);
    const mod = await WebAssembly.compile(bytes);
    const imports = WebAssembly.Module.imports(mod), exports = WebAssembly.Module.exports(mod);
    const wasi = imports.some((i) => i.module.startsWith('wasi_'));
    t.print(`Módulo WebAssembly: ${exports.length} exportações, ${imports.length} importações${wasi ? ' (programa WASI)' : ''}\n`, 'dim');
    exports.forEach((e) => t.print(`  ${e.kind}  ${e.name}\n`));
    if (wasi || exports.some((e) => e.name === '_start')) {
        const run = async () => { t.print('\nExecutando…\n', 'dim'); try { const r = await Quil.wasm.run(bytes, { args: [file.path], timeout: 60000 }); t.print(r.stdout || ''); if (r.stderr) t.print(r.stderr, 'bad'); t.print(`\n[código ${r.exitCode}]\n`, 'dim'); } catch (e) { t.print(e.message + '\n', 'bad'); } };
        tools.append(button('Executar', run, 'primary')); run();
    } else if (imports.length) t.print('\nEste módulo espera funções da página que o usava (não é um programa sozinho):\n' + imports.map((i) => `  ${i.module}.${i.name}`).join('\n') + '\n', 'dim');
}

// ------------------------------------------------------------------ máquina x86: programas de DOS e imagens de disco
const KEYS = [['Esc', [0x01]], ['Enter', [0x1c]], ['Espaço', [0x39]], ['↑', [0xe0, 0x48]], ['↓', [0xe0, 0x50]], ['←', [0xe0, 0x4b]], ['→', [0xe0, 0x4d]], ['Ctrl', [0x1d]], ['Alt', [0x38]], ['Shift', [0x2a]], ['Tab', [0x0f]], ['⌫', [0x0e]],
    ...Array.from({ length: 10 }, (_, i) => ['F' + (i + 1), [0x3b + i]]), ['S', [0x1f]], ['N', [0x31]], ['1', [0x02]], ['2', [0x03]], ['3', [0x04]], ['4', [0x05]], ['5', [0x06]]];

async function openPc(file) {
    if (!await Quil.permissions.request('linux')) return show(el('div', { class: 'pad' }, note('A máquina virtual precisa da permissão "Linux" do Quil. Toque em Tentar de novo e permita.'), button('Tentar de novo', () => open(file, file.kind === 'disk' ? 'disk' : 'freedos'), 'primary')));
    const L = '/_quil/linux/';
    const get = async (u) => { const r = await fetch(u); if (!r.ok) throw new Error(`${u}: ${r.status}`); return r.arrayBuffer(); };
    const dos = file.kind !== 'disk';
    show(el('p', { class: 'pad dim' }, dos ? 'Ligando o FreeDOS…' : 'Ligando a máquina virtual…'));
    const [{ V86 }, wasm, bios, vga] = await Promise.all([import(L + 'libv86.mjs'), get(L + 'v86.wasm'), get(L + 'seabios.bin'), get(L + 'vgabios.bin')]);
    const config86 = { memory_size: (dos ? 64 : 128) << 20, vga_memory_size: 8 << 20, bios: { buffer: bios }, vga_bios: { buffer: vga }, autostart: true, acpi: false,
        wasm_fn: async (i) => (await WebAssembly.instantiate(wasm, i)).instance.exports };
    let image = null;
    const key = 'disco-' + file.path.replace(/\W+/g, '_') + '.gz';
    if (dos) {
        const d = await import('./dos.js');
        const system = {};
        await Promise.all(['KERNEL.SYS', 'COMMAND.COM', 'FDAPM.COM', 'MEM.EXE', 'MORE.EXE', 'XCOPY.EXE', 'ATTRIB.COM'].map(async (n) => { system[n] = new Uint8Array(await get(new URL('dos-' + n, import.meta.url))); }));
        const files = {};
        for (const f of config.files) files[f.path] = await bytesOf(f.path);
        const disk = d.hardDisk(files);
        image = disk.image;
        const saved = await Quil.fs.readBytes(key).catch(() => null);
        if (saved) { const raw = new Uint8Array(await new Response(new Blob([saved]).stream().pipeThrough(new DecompressionStream('gzip'))).arrayBuffer()); if (raw.length === image.length) image.set(raw); }
        config86.fda = { buffer: d.floppy(new Uint8Array(await get(new URL('dos-boot.bin', import.meta.url))), d.bootFiles(system, disk.map[file.path])).buffer };
        config86.hda = { buffer: image.buffer }; config86.boot_order = 0x321;
    } else {
        const buffer = (await bytesOf(file.path)).buffer;
        if (/\.iso$/i.test(file.path)) { config86.cdrom = { buffer }; config86.boot_order = 0x213; }
        else if (buffer.byteLength <= 2949120) { config86.fda = { buffer }; config86.boot_order = 0x321; } else { config86.hda = { buffer }; config86.boot_order = 0x312; }
    }
    const text = el('div', { style: 'white-space:pre;font:16px/18px ui-monospace,monospace' }), canvas = el('canvas', { style: 'display:none' });
    const stage = el('div', { id: 'pc-screen', tabindex: '0', 'aria-label': 'Tela do programa' }, text, canvas);
    const monitor = el('div', { class: 'monitor' }, stage);
    const keys = el('div', { class: 'keys', role: 'group', 'aria-label': 'Teclas' });
    config86.screen_container = stage;
    show(el('div', { class: 'pc' }, monitor, keys));
    const vm = new V86(config86);
    const send = (codes, up) => vm.keyboard_send_scancodes(up ? codes.map((c) => c === 0xe0 ? c : c | 0x80) : codes);
    for (const [label, codes] of KEYS) {
        const sticky = ['Ctrl', 'Alt', 'Shift'].includes(label);
        const b = button(label, () => { if (sticky) { const on = b.getAttribute('aria-pressed') !== 'true'; b.setAttribute('aria-pressed', on); send(codes, !on); } });
        if (sticky) b.setAttribute('aria-pressed', 'false');
        else { b.addEventListener('pointerdown', (e) => { e.preventDefault(); send(codes); b.setPointerCapture?.(e.pointerId); }); for (const x of ['pointerup', 'pointercancel']) b.addEventListener(x, () => send(codes, true)); b.addEventListener('keydown', (e) => { if (e.key === 'Enter' && !e.repeat) { e.stopPropagation(); send(codes); setTimeout(() => send(codes, true), 60); } }); }
        keys.append(b);
    }
    // a tela da máquina ocupa o espaço que houver, em qualquer formato
    const fit = () => { stage.style.transform = ''; const w = stage.offsetWidth, h = stage.offsetHeight; if (w && h) stage.style.transform = `scale(${Math.min(monitor.clientWidth / w, monitor.clientHeight / h)})`; };
    const ro = new ResizeObserver(fit); ro.observe(monitor); ro.observe(stage);
    vm.add_listener('screen-set-size', () => setTimeout(fit)); vm.add_listener('screen-set-mode', () => setTimeout(fit));
    // toque = mouse (arrastar move, tocar clica); o teclado físico já é do v86
    let last = null, moved = false;
    monitor.addEventListener('pointerdown', (e) => { last = [e.clientX, e.clientY]; moved = false; stage.focus({ preventScroll: true }); });
    monitor.addEventListener('pointermove', (e) => { if (!last) return; const dx = e.clientX - last[0], dy = e.clientY - last[1]; if (Math.abs(dx) + Math.abs(dy) > 2) { moved = true; vm.bus.send('mouse-delta', [dx * 1.5, -dy * 1.5]); last = [e.clientX, e.clientY]; } });
    monitor.addEventListener('pointerup', () => { if (last && !moved) { vm.bus.send('mouse-click', [true, false, false]); setTimeout(() => vm.bus.send('mouse-click', [false, false, false]), 80); } last = null; });
    tools.append(button('Teclas', () => { keys.hidden = !keys.hidden; keys.style.display = keys.hidden ? 'none' : ''; }), button('Reiniciar', () => vm.restart()));
    if (dos) tools.append(button('Guardar', async (e) => {
        const b = e.currentTarget; b.disabled = true;
        try { const gz = new Uint8Array(await new Response(new Blob([image]).stream().pipeThrough(new CompressionStream('gzip'))).arrayBuffer()); await Quil.fs.writeFile(key, gz); b.textContent = 'Guardado'; } catch (x) { b.textContent = 'Falhou'; console.error(x); }
        setTimeout(() => { b.disabled = false; b.textContent = 'Guardar'; }, 1500);
    }));
    window.__pc = { vm, text: () => stage.innerText };
    leave = () => { ro.disconnect(); vm.destroy(); window.__pc = null; };
}

// ------------------------------------------------------------------ Flash
async function openFlash(file) {
    await new Promise((ok, no) => { if (window.RufflePlayer?.newest) return ok(); window.RufflePlayer = window.RufflePlayer || {}; window.RufflePlayer.config = { publicPath: '/_quil/runtime/ruffle/', polyfills: false, autoplay: 'on', unmuteOverlay: 'hidden', letterbox: 'on', splashScreen: false, contextMenu: 'on' };
        const s = el('script', { src: '/_quil/runtime/ruffle/ruffle.js' }); s.onload = ok; s.onerror = () => no(new Error('o motor Flash (Ruffle) não carregou')); document.head.append(s); });
    const player = window.RufflePlayer.newest().createPlayer();
    player.style.cssText = 'width:100%;height:100%;display:block';
    show(player);
    await (player.ruffle?.() || player).load({ url: url(file.path), allowScriptAccess: false });
    leave = () => player.remove();
}

// ------------------------------------------------------------------ mídia, texto e dados
async function openImage(file) { const img = el('img', { src: url(file.path), alt: file.path }); show(el('div', { class: 'center', id: 'zona' }, img)); try { Quil.zoom.attach(img); } catch { /* sem zoom */ } }
const openMedia = (tag) => async (file) => { const m = el(tag, { src: url(file.path), controls: true, style: tag === 'audio' ? 'width:min(100%,560px)' : '' }); m.onerror = () => fail(new Error('o Android não tem o decodificador deste formato (' + (file.path.split('.').pop()) + ')')); show(el('div', { class: 'center' }, m)); leave = () => m.pause(); };
async function openPdf(file) {
    const box = el('div', { class: 'pad' }); show(box);
    const name = 'pdf-' + file.path.replace(/[^\w.]+/g, '_');
    await Quil.fs.writeFile(name, await bytesOf(file.path));
    const info = await Quil.media.pdfInfo(name);
    const count = info.pages ?? info.pageCount;
    let gone = false; leave = () => { gone = true; };
    const seen = new IntersectionObserver((list) => list.filter((x) => x.isIntersecting).forEach(async ({ target }) => {
        seen.unobserve(target); const i = +target.dataset.page, out = `${name}-${i}.png`;
        try { await Quil.media.pdfPage(name, i, out, { width: Math.min(2000, Math.round(box.clientWidth * devicePixelRatio)) }); if (gone) return; const b = await Quil.fs.readBlob(out); target.replaceChildren(el('img', { src: URL.createObjectURL(b), alt: `Página ${i + 1}`, style: 'width:100%;display:block;background:#fff' })); Quil.fs.remove(out).catch(() => {}); }
        catch (e) { target.textContent = e.message; }
    }), { root: main, rootMargin: '600px' });
    for (let i = 0; i < count; i++) { const p = el('div', { 'data-page': i, style: 'min-height:50dvh;margin-bottom:12px' }); box.append(p); seen.observe(p); }
}
export function csv(text) {
    const first = text.slice(0, text.indexOf('\n') < 0 ? undefined : text.indexOf('\n')), sep = [';', '\t', ',', '|'].map((s) => [s, first.split(s).length]).sort((a, b) => b[1] - a[1])[0][0];
    const rows = [[]]; let cell = '', q = false;
    for (let i = 0; i < text.length; i++) {
        const c = text[i];
        if (q) { if (c === '"') { if (text[i + 1] === '"') { cell += '"'; i++; } else q = false; } else cell += c; }
        else if (c === '"' && !cell) q = true; else if (c === sep) { rows.at(-1).push(cell); cell = ''; } else if (c === '\n') { rows.at(-1).push(cell.replace(/\r$/, '')); cell = ''; rows.push([]); } else cell += c;
    }
    if (cell || rows.at(-1).length) rows.at(-1).push(cell); else rows.pop();
    return rows;
}
async function openCsv(file) {
    const rows = csv(await textOf(file.path)); const head = rows.shift() || [];
    const search = el('input', { type: 'search', placeholder: 'Procurar', 'aria-label': 'Procurar na tabela', style: 'width:100%;margin-bottom:8px' }), body = el('tbody'), info = el('p', { class: 'dim' });
    const draw = () => { const q = search.value.toLowerCase(), hit = rows.filter((r) => !q || r.some((c) => c.toLowerCase().includes(q))); body.replaceChildren(...hit.slice(0, 1000).map((r) => el('tr', {}, head.map((_, i) => el('td', {}, r[i] ?? ''))))); info.textContent = `${hit.length} linha(s)` + (hit.length > 1000 ? ' (mostrando 1000)' : ''); };
    search.addEventListener('input', draw); show(el('div', { class: 'pad', style: 'max-width:none' }, search, info, el('div', { class: 'scroll' }, el('table', {}, el('thead', {}, el('tr', {}, head.map((h) => el('th', {}, h)))), body)))); draw();
}
/** Markdown comum -> nós do DOM (nunca innerHTML: o arquivo é de fora). */
export function markdown(text) {
    const inline = (s) => { const out = []; const re = /`([^`]+)`|\*\*([^*]+)\*\*|\*([^*]+)\*|\[([^\]]+)\]\(([^)\s]+)\)/g; let at = 0, m; while ((m = re.exec(s))) { if (m.index > at) out.push(s.slice(at, m.index)); out.push(m[1] ? el('code', {}, m[1]) : m[2] ? el('strong', {}, m[2]) : m[3] ? el('em', {}, m[3]) : /^https?:/.test(m[5]) ? el('a', { href: '#', onclick: (e) => { e.preventDefault(); Quil.system.openUrl(m[5]); } }, m[4]) : m[4]); at = re.lastIndex; } out.push(s.slice(at)); return out; };
    const box = el('article', { class: 'pad', style: 'line-height:1.6' }); let list = null, code = null, para = [];
    const flush = () => { if (para.length) { box.append(el('p', {}, inline(para.join(' ')))); para = []; } list = null; };
    for (const l of text.replace(/\r/g, '').split('\n')) {
        if (/^```/.test(l)) { if (code) { box.append(el('pre', { class: 'note' }, code.join('\n'))); code = null; } else { flush(); code = []; } continue; }
        if (code) { code.push(l); continue; }
        const h = /^(#{1,6})\s+(.*)/.exec(l), li = /^\s*(?:[-*+]|\d+\.)\s+(.*)/.exec(l);
        if (h) { flush(); box.append(el('h' + h[1].length, {}, inline(h[2]))); } else if (li) { if (!list) { flush(); list = el(/^\s*\d/.test(l) ? 'ol' : 'ul'); box.append(list); } list.append(el('li', {}, inline(li[1]))); } else if (!l.trim()) flush(); else { if (list) list = null; para.push(l); }
    }
    if (code) box.append(el('pre', { class: 'note' }, code.join('\n'))); flush(); return box;
}
async function openText(file) {
    let t = await textOf(file.path); if (file.kind === 'json') try { t = JSON.stringify(JSON.parse(t), null, 2); } catch { /* mostra como está */ }
    const cut = t.length > 1e6; show(el('div', { class: 'pad', style: 'max-width:none' }, cut ? note('Arquivo grande: mostrando o começo.') : null, el('pre', {}, cut ? t.slice(0, 1e6) : t)));
}
async function openFont(file) { const f = new FontFace('Amostra', `url(${url(file.path)})`); await f.load(); document.fonts.add(f); show(el('div', { class: 'pad', style: 'font-family:Amostra;font-size:clamp(1.2rem,6vw,2.4rem);overflow-wrap:anywhere' }, el('p', {}, 'À noite, vovô Kowalsky vê o ímã cair no pé do pinguim queixoso.'), el('p', {}, 'ABCDEFGHIJKLMNOPQRSTUVWXYZ abcdefghijklmnopqrstuvwxyz 0123456789'))); }

// ------------------------------------------------------------------ 3D (STL, OBJ e a geometria de GLB) em WebGL puro
export function mesh(bytes, ext) {
    const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength), tri = [];
    if (ext === 'stl') {
        const n = bytes.length >= 84 ? v.getUint32(80, true) : 0;
        if (84 + n * 50 === bytes.length) for (let i = 0; i < n; i++) for (let k = 0; k < 9; k++) tri.push(v.getFloat32(84 + i * 50 + 12 + k * 4, true));
        else for (const m of decode(bytes).matchAll(/vertex\s+(\S+)\s+(\S+)\s+(\S+)/g)) tri.push(+m[1], +m[2], +m[3]);
    } else if (ext === 'obj') {
        const p = [];
        for (const l of decode(bytes).split('\n')) { const s = l.trim().split(/\s+/); if (s[0] === 'v') p.push([+s[1], +s[2], +s[3]]); else if (s[0] === 'f') { const ix = s.slice(1).map((x) => { const i = parseInt(x, 10); return i < 0 ? p.length + i : i - 1; }); for (let k = 1; k + 1 < ix.length; k++) for (const i of [ix[0], ix[k], ix[k + 1]]) tri.push(...(p[i] || [0, 0, 0])); } }
    } else {
        const len = v.getUint32(12, true), g = JSON.parse(new TextDecoder().decode(bytes.subarray(20, 20 + len))), bin = 20 + len + 8;
        const read = (a) => { const acc = g.accessors[a], bv = g.bufferViews[acc.bufferView], n = { SCALAR: 1, VEC2: 2, VEC3: 3, VEC4: 4 }[acc.type], sz = { 5121: 1, 5123: 2, 5125: 4, 5126: 4 }[acc.componentType], st = bv.byteStride || n * sz, at = bin + (bv.byteOffset || 0) + (acc.byteOffset || 0), out = []; for (let i = 0; i < acc.count; i++) for (let k = 0; k < n; k++) { const o = at + i * st + k * sz; out.push(acc.componentType === 5126 ? v.getFloat32(o, true) : sz === 4 ? v.getUint32(o, true) : sz === 2 ? v.getUint16(o, true) : v.getUint8(o)); } return out; };
        const mul = (a, b) => { const o = Array(16).fill(0); for (let c = 0; c < 4; c++) for (let r = 0; r < 4; r++) for (let k = 0; k < 4; k++) o[c * 4 + r] += a[k * 4 + r] * b[c * 4 + k]; return o; };
        const local = (n) => { if (n.matrix) return n.matrix; const [x, y, z, w] = n.rotation || [0, 0, 0, 1], s = n.scale || [1, 1, 1], t = n.translation || [0, 0, 0]; return [(1 - 2 * (y * y + z * z)) * s[0], 2 * (x * y + z * w) * s[0], 2 * (x * z - y * w) * s[0], 0, 2 * (x * y - z * w) * s[1], (1 - 2 * (x * x + z * z)) * s[1], 2 * (y * z + x * w) * s[1], 0, 2 * (x * z + y * w) * s[2], 2 * (y * z - x * w) * s[2], (1 - 2 * (x * x + y * y)) * s[2], 0, ...t, 1]; };
        const visit = (i, m) => { const n = g.nodes[i], w = mul(m, local(n)); if (n.mesh !== undefined) for (const pr of g.meshes[n.mesh].primitives) { if (pr.mode !== undefined && pr.mode !== 4) continue; if (g.accessors[pr.attributes.POSITION].bufferView === undefined) throw new Error('malha comprimida (Draco/meshopt): este visualizador simples não abre'); const p = read(pr.attributes.POSITION), ix = pr.indices !== undefined ? read(pr.indices) : p.map((_, k) => k).slice(0, p.length / 3); for (const j of ix) { const [x, y, z] = [p[j * 3], p[j * 3 + 1], p[j * 3 + 2]]; for (let r = 0; r < 3; r++) tri.push(w[r] * x + w[4 + r] * y + w[8 + r] * z + w[12 + r]); } } (n.children || []).forEach((c) => visit(c, w)); };
        const I = [1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1]; (g.scenes?.[g.scene || 0]?.nodes || g.nodes.map((_, i) => i)).forEach((n) => visit(n, I));
    }
    return new Float32Array(tri);
}
async function open3d(file) {
    const p = mesh(await bytesOf(file.path), file.path.split('.').pop().toLowerCase()); if (!p.length) throw new Error('o modelo não tem triângulos');
    const lo = [1 / 0, 1 / 0, 1 / 0], hi = [-1 / 0, -1 / 0, -1 / 0]; for (let i = 0; i < p.length; i++) { lo[i % 3] = Math.min(lo[i % 3], p[i]); hi[i % 3] = Math.max(hi[i % 3], p[i]); }
    const c = lo.map((x, i) => (x + hi[i]) / 2), r = Math.hypot(...hi.map((x, i) => x - lo[i])) / 2 || 1, n = new Float32Array(p.length);
    for (let i = 0; i < p.length; i += 9) { for (let k = 0; k < 9; k++) p[i + k] = (p[i + k] - c[k % 3]) / r; const a = [0, 1, 2].map((k) => p[i + 3 + k] - p[i + k]), b = [0, 1, 2].map((k) => p[i + 6 + k] - p[i + k]), x = [a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]], l = Math.hypot(...x) || 1; for (let k = 0; k < 9; k++) n[i + k] = x[k % 3] / l; }
    const canvas = el('canvas', { class: 'view3d', tabindex: '0', 'aria-label': `Modelo 3D, ${p.length / 9} triângulos. Arraste para girar, use as setas ou + e -` }); show(canvas);
    const gl = canvas.getContext('webgl', { antialias: true }); if (!gl) throw new Error('WebGL indisponível');
    const sh = (t, s) => { const o = gl.createShader(t); gl.shaderSource(o, s); gl.compileShader(o); return o; }, prog = gl.createProgram();
    gl.attachShader(prog, sh(gl.VERTEX_SHADER, 'attribute vec3 p,n;uniform vec4 v;uniform vec2 a;varying vec3 q;vec3 R(vec3 x){float s=sin(v.x),c=cos(v.x);x=vec3(c*x.x+s*x.z,x.y,c*x.z-s*x.x);s=sin(v.y);c=cos(v.y);return vec3(x.x,c*x.y-s*x.z,s*x.y+c*x.z);}void main(){vec3 w=R(p);q=R(n);float d=v.z-w.z;gl_Position=vec4(w.x*a.x*2.,w.y*a.y*2.,(d-.05)*1.02-.1,d);}'));
    gl.attachShader(prog, sh(gl.FRAGMENT_SHADER, 'precision mediump float;varying vec3 q;void main(){float l=abs(dot(normalize(q),normalize(vec3(.4,.6,.8))));gl_FragColor=vec4(vec3(.42,.38,.85)*(.25+.85*l),1.);}')); gl.linkProgram(prog); gl.useProgram(prog); gl.enable(gl.DEPTH_TEST);
    [['p', p], ['n', n]].forEach(([k, d]) => { gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer()); gl.bufferData(gl.ARRAY_BUFFER, d, gl.STATIC_DRAW); const at = gl.getAttribLocation(prog, k); gl.enableVertexAttribArray(at); gl.vertexAttribPointer(at, 3, gl.FLOAT, false, 0, 0); });
    let yaw = .6, pitch = .4, dist = 3, frame = 0; const draw = () => { frame = 0; const w = canvas.width = Math.round(canvas.clientWidth * devicePixelRatio), h = canvas.height = Math.round(canvas.clientHeight * devicePixelRatio); if (!w || !h) return; gl.viewport(0, 0, w, h); gl.clearColor(.047, .055, .075, 1); gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT); const m = Math.min(w, h); gl.uniform4f(gl.getUniformLocation(prog, 'v'), yaw, pitch, dist, 0); gl.uniform2f(gl.getUniformLocation(prog, 'a'), m / w, m / h); gl.drawArrays(gl.TRIANGLES, 0, p.length / 3); };
    const ask = () => { frame = frame || requestAnimationFrame(draw); }, zoom = (f) => { dist = Math.min(20, Math.max(1.2, dist * f)); ask(); }, pts = new Map(); let gap = 0;
    canvas.addEventListener('pointerdown', (e) => { pts.set(e.pointerId, [e.clientX, e.clientY]); canvas.setPointerCapture(e.pointerId); gap = 0; });
    canvas.addEventListener('pointermove', (e) => { const o = pts.get(e.pointerId); if (!o) return; if (pts.size === 1) { yaw += (e.clientX - o[0]) * .01; pitch += (e.clientY - o[1]) * .01; } pts.set(e.pointerId, [e.clientX, e.clientY]); if (pts.size === 2) { const [a, b] = [...pts.values()], d = Math.hypot(a[0] - b[0], a[1] - b[1]); if (gap) zoom(gap / d); gap = d; } ask(); });
    for (const x of ['pointerup', 'pointercancel']) canvas.addEventListener(x, (e) => { pts.delete(e.pointerId); gap = 0; });
    canvas.addEventListener('wheel', (e) => { e.preventDefault(); zoom(e.deltaY > 0 ? 1.1 : .9); }, { passive: false });
    canvas.addEventListener('keydown', (e) => { const k = { ArrowLeft: () => { yaw -= .15; }, ArrowRight: () => { yaw += .15; }, ArrowUp: () => { pitch -= .15; }, ArrowDown: () => { pitch += .15; }, '+': () => zoom(.9), '-': () => zoom(1.1) }[e.key]; if (k) { e.preventDefault(); k(); ask(); } });
    const ro = new ResizeObserver(ask); ro.observe(canvas); tools.append(button('+', () => zoom(.85)), button('−', () => zoom(1.18))); leave = () => { ro.disconnect(); gl.getExtension('WEBGL_lose_context')?.loseContext(); }; draw();
}

// ------------------------------------------------------------------ zip mínimo (documentos do Office e do LibreOffice são zips)
export async function unzip(bytes) {
    const v = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength); let e = bytes.length - 22;
    while (e >= 0 && v.getUint32(e, true) !== 0x06054b50) e--;
    if (e < 0) throw new Error('o arquivo não é um documento válido');
    const files = {}; let at = v.getUint32(e + 16, true);
    for (let i = 0, n = v.getUint16(e + 10, true); i < n; i++) {
        const method = v.getUint16(at + 10, true), size = v.getUint32(at + 20, true), nl = v.getUint16(at + 28, true), off = v.getUint32(at + 42, true), name = decode(bytes.subarray(at + 46, at + 46 + nl));
        files[name] = async () => { const s = off + 30 + v.getUint16(off + 26, true) + v.getUint16(off + 28, true), raw = bytes.subarray(s, s + size); return method === 0 ? raw : new Uint8Array(await new Response(new Blob([raw]).stream().pipeThrough(new DecompressionStream('deflate-raw'))).arrayBuffer()); };
        at += 46 + nl + v.getUint16(at + 30, true) + v.getUint16(at + 32, true);
    }
    return files;
}
const tags = (node, name) => [...node.getElementsByTagName('*')].filter((n) => n.localName === name);
async function openOffice(file) {
    const z = await unzip(await bytesOf(file.path)), xml = async (n) => new DOMParser().parseFromString(decode(await z[n]()), 'application/xml');
    const box = el('article', { class: 'pad', style: 'line-height:1.6' }), names = Object.keys(z), by = (re) => names.filter((n) => re.test(n)).sort((a, b) => a.length - b.length || (a < b ? -1 : 1));
    const table = (rows) => el('div', { class: 'scroll', style: 'margin:12px 0' }, el('table', {}, el('tbody', {}, rows.slice(0, 2000).map((r) => el('tr', {}, r.map((c) => el('td', {}, c)))))));
    box.append(note('Leitura do conteúdo (texto e tabelas), sem a diagramação original.'));
    if (z['word/document.xml']) {
        const text = (p) => tags(p, 'r').flatMap((r) => [...r.childNodes]).map((n) => n.localName === 't' ? n.textContent : n.localName === 'tab' ? '\t' : n.localName === 'br' ? '\n' : '').join('');
        for (const n of tags(await xml('word/document.xml'), 'body')[0].childNodes) {
            if (n.localName === 'p') { const st = tags(n, 'pStyle')[0]?.getAttribute('w:val') || '', h = /(?:Heading|Ttulo|Titulo|Título)\s*(\d)/i.exec(st), t = text(n); if (t.trim()) box.append(el(h ? 'h' + Math.min(6, +h[1] + 1) : 'p', { style: 'white-space:pre-wrap' }, t)); }
            else if (n.localName === 'tbl') box.append(table(tags(n, 'tr').map((r) => [...r.childNodes].filter((c) => c.localName === 'tc').map((c) => tags(c, 'p').map(text).join('\n')))));
        }
    } else if (z['xl/workbook.xml']) {
        const shared = z['xl/sharedStrings.xml'] ? tags(await xml('xl/sharedStrings.xml'), 'si').map((s) => tags(s, 't').map((t) => t.textContent).join('')) : [];
        const titles = tags(await xml('xl/workbook.xml'), 'sheet').map((s) => s.getAttribute('name'));
        for (const [i, n] of by(/^xl\/worksheets\/sheet\d+\.xml$/).entries()) {
            box.append(el('h2', {}, titles[i] || `Planilha ${i + 1}`));
            box.append(table(tags(await xml(n), 'row').map((r) => { const out = []; for (const c of tags(r, 'c')) { let col = 0; for (const ch of (c.getAttribute('r') || '').replace(/\d+/g, '')) col = col * 26 + ch.charCodeAt(0) - 64; while (out.length < col - 1) out.push(''); const v = tags(c, 'v')[0]?.textContent ?? '', t = c.getAttribute('t'); out.push(t === 's' ? shared[+v] ?? '' : t === 'inlineStr' ? tags(c, 't').map((x) => x.textContent).join('') : t === 'b' ? (v === '1' ? 'VERDADEIRO' : 'FALSO') : v); } return out; })));
        }
    } else if (z['ppt/presentation.xml']) {
        for (const [i, n] of by(/^ppt\/slides\/slide\d+\.xml$/).entries()) { box.append(el('h2', {}, `Slide ${i + 1}`)); for (const p of tags(await xml(n), 'p')) { const t = tags(p, 't').map((x) => x.textContent).join(''); if (t.trim()) box.append(el('p', {}, t)); } }
    } else if (z['content.xml']) {
        for (const n of tags(await xml('content.xml'), 'body')[0].getElementsByTagName('*')) { if (n.localName === 'table-row') box.append(el('pre', {}, tags(n, 'table-cell').map((c) => c.textContent).join('  |  '))); else if (['p', 'h'].includes(n.localName) && !n.closest('table\\:table-cell, table-cell') && n.textContent.trim()) box.append(el(n.localName === 'h' ? 'h2' : 'p', {}, n.textContent)); }
    } else throw new Error('tipo de documento não reconhecido');
    show(box);
}

// ------------------------------------------------------------------ livro (EPUB já extraído em arquivo/)
async function openEpub() {
    const xml = async (p) => new DOMParser().parseFromString(await textOf(p), 'application/xml');
    const opf = tags(await xml('META-INF/container.xml'), 'rootfile')[0].getAttribute('full-path'), doc = await xml(opf), base = opf.includes('/') ? opf.slice(0, opf.lastIndexOf('/') + 1) : '';
    const items = Object.fromEntries(tags(doc, 'item').map((i) => [i.getAttribute('id'), i.getAttribute('href')])), pages = tags(doc, 'itemref').map((r) => items[r.getAttribute('idref')]).filter(Boolean);
    if (!pages.length) throw new Error('o livro não lista os capítulos');
    const title = tags(doc, 'title')[0]?.textContent; if (title) $('title').textContent = title;
    const frame = el('iframe', { title: 'Capítulo', style: 'border:0;width:100%;height:100%;background:#fff;color-scheme:light', sandbox: 'allow-same-origin' }), info = el('span', { class: 'dim', 'aria-live': 'polite' });
    let at = Math.min(pages.length - 1, await Quil.fs.readJSON('livro.json').then((x) => x.at || 0, () => 0));
    const go = (n) => { at = Math.max(0, Math.min(pages.length - 1, n)); frame.src = 'arquivo/' + (base + decodeURIComponent(pages[at])).split('/').map(encodeURIComponent).join('/'); info.textContent = ` ${at + 1}/${pages.length} `; Quil.fs.writeJSON('livro.json', { at }).catch(() => {}); };
    // links internos do livro mudam a página: acompanha o número
    frame.addEventListener('load', () => { try { const d = frame.contentDocument; const s = d.createElement('style'); s.textContent = 'img,svg{max-width:100%!important;height:auto}body{padding:12px;overflow-wrap:anywhere}'; d.head.append(s); const i = pages.findIndex((p) => decodeURIComponent(d.location.pathname).endsWith('/' + decodeURIComponent(p))); if (i >= 0) { at = i; info.textContent = ` ${at + 1}/${pages.length} `; } } catch { /* quadro ainda vazio */ } });
    tools.append(button('Anterior', () => go(at - 1)), info, button('Próximo', () => go(at + 1), 'primary')); show(frame); go(at);
}

// ------------------------------------------------------------------ React: .jsx/.tsx soltos (como as IAs costumam entregar) ou um projeto com vários arquivos
async function openReact(file) {
    const load = (src) => new Promise((ok, no) => { const s = el('script', { src }); s.onload = ok; s.onerror = () => no(new Error('não carregou ' + src)); document.head.append(s); });
    await Promise.all([window.React || load('/_quil/runtime/react/react.js'), Quil.ts.load()]);
    const React = window.React, ts = window.ts, cache = {}, css = [], missing = new Set();
    const tag = (n) => /button|trigger|action|cancel/i.test(n) ? 'button' : /^(input|textarea|label|table|form)$/i.test(n) ? n.toLowerCase() : /title|heading/i.test(n) ? 'h3' : 'div';
    const ui = new Proxy({ __esModule: true }, { get: (_, n) => n === '__esModule' ? true : typeof n !== 'string' ? undefined : React.forwardRef(({ children, asChild, variant, size, onCheckedChange, onValueChange, ...p }, ref) => React.createElement(tag(n), { ...p, ref }, tag(n) === 'input' ? undefined : children)) });
    const icon = (n) => React.forwardRef(({ size = 24, color = 'currentColor', strokeWidth = 2, ...p }, ref) => React.createElement('svg', { ref, width: size, height: size, viewBox: '0 0 24 24', fill: 'none', stroke: color, strokeWidth, role: 'img', 'aria-label': n, ...p }, React.createElement('circle', { cx: 12, cy: 12, r: 9 }), React.createElement('text', { x: 12, y: 16, textAnchor: 'middle', fontSize: 11, fill: color, stroke: 'none' }, n[0])));
    const icons = new Proxy({ __esModule: true }, { get: (t, n) => n === '__esModule' ? true : typeof n !== 'string' ? undefined : t[n] || (t[n] = icon(n)) });
    const known = { react: React, 'react-dom': window.ReactDOM, 'react-dom/client': window.ReactDOM, 'react/jsx-runtime': { jsx: (t, p, k) => React.createElement(t, k === undefined ? p : { ...p, key: k }), jsxs: (t, { children, ...p }, k) => React.createElement(t, k === undefined ? p : { ...p, key: k }, ...children), Fragment: React.Fragment }, 'lucide-react': icons };
    const sources = {}; for (const f of config.files) if (/\.(jsx?|tsx?|mjs|json|css)$/i.test(f.path)) sources[f.path] = await textOf(f.path);
    const resolve = (from, name) => { const root = name.startsWith('@/') ? ['src/' + name.slice(2), name.slice(2)] : [name.startsWith('/') ? name.slice(1) : new URL(name, 'http://x/' + from).pathname.slice(1)]; for (const r of root) for (const e of ['', '.tsx', '.ts', '.jsx', '.js', '.json', '/index.tsx', '/index.ts', '/index.jsx', '/index.js']) if (sources[decodeURIComponent(r) + e] !== undefined) return decodeURIComponent(r) + e; return null; };
    const requireFrom = (from) => (name) => {
        if (known[name]) return known[name].__esModule ? known[name] : Object.assign(Object.create(null), known[name], { default: known[name], __esModule: true });
        if (/^(\.|\/|@\/)/.test(name)) { const p = resolve(from, name); if (p) return run(p); if (/\.css$/.test(name)) return {}; if (/\.(png|jpe?g|gif|svg|webp|mp3|wav|mp4)$/i.test(name)) return { __esModule: true, default: url(new URL(name, 'http://x/' + from).pathname.slice(1)) }; if (/components\/ui\//.test(name)) { missing.add(name); return ui; } if (/lib\/utils$/.test(name)) return { cn: (...a) => a.flat(9).filter((x) => typeof x === 'string').join(' ') }; }
        throw new Error(`a biblioteca «${name}» não vem no Quil. Peça à IA para refazer sem ela ou para entregar o projeto já compilado (pasta dist).`);
    };
    const run = (path) => {
        if (cache[path]) return cache[path].exports; const m = cache[path] = { exports: {} };
        if (/\.css$/.test(path)) { css.push(sources[path]); return m.exports; } if (/\.json$/.test(path)) return (m.exports = JSON.parse(sources[path]));
        const js = ts.transpileModule(sources[path], { fileName: path, compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS, jsx: ts.JsxEmit.React, esModuleInterop: true } }).outputText;
        new Function('require', 'module', 'exports', 'React', 'process', js + '\n//# sourceURL=' + path)(requireFrom(path), m, m.exports, React, { env: { NODE_ENV: 'production' } }); return m.exports;
    };
    const style = el('style', {}, 'body{background:#fff;color:#111;color-scheme:light}#bar{display:none}#main{overflow:auto}'), root = el('div', { id: 'root', style: 'min-height:100%' }); document.head.append(style); show(root);
    const out = run(file.path);
    if (css.length) document.head.append(el('style', {}, css.join('\n').replace(/@(tailwind|import)[^;]*;/g, '')));
    if (/className=/.test(Object.values(sources).join('')) && !window.__tw) { window.__tw = true; await load('/_quil/runtime/react/tailwind.js'); }
    const App = out.default || out.App || Object.values(out).find((x) => typeof x === 'function');
    if (App) { class Safe extends React.Component { constructor(p) { super(p); this.state = {}; } static getDerivedStateFromError(e) { return { e }; } render() { return this.state.e ? React.createElement('pre', { style: { padding: 16, whiteSpace: 'pre-wrap' } }, 'O componente falhou: ' + (this.state.e.stack || this.state.e)) : React.createElement(App); } } window.ReactDOM.createRoot(root).render(React.createElement(Safe)); }
    else if (!root.childNodes.length) throw new Error('o arquivo não exporta um componente (export default)');
    if (missing.size) console.warn('Componentes de interface substituídos por versões simples: ' + [...missing].join(', '));
}

// ------------------------------------------------------------------ o que não roda no Android: explica com o que foi lido do arquivo
async function openReport(file) {
    const d = file.details || {}, rows = Object.entries(d).filter(([k]) => k !== 'motivo' && k !== 'caminhos');
    show(el('div', { class: 'pad' }, el('h2', {}, file.label || 'Arquivo'), d.motivo ? note(d.motivo) : null,
        rows.length ? el('table', { style: 'width:100%' }, el('tbody', {}, rows.map(([k, v]) => el('tr', {}, el('th', {}, k), el('td', {}, String(v)))))) : null,
        (d.caminhos || []).length ? el('div', { style: 'margin-top:16px' }, el('strong', {}, 'O que dá para fazer'), el('ul', { style: 'line-height:1.6' }, d.caminhos.map((x) => el('li', {}, x)))) : null,
        el('p', {}, button('Guardar uma cópia', async () => { try { await Quil.files.save(new Blob([await bytesOf(file.path)]), { name: file.path.split('/').pop() }); } catch (e) { alert(e.message); } }), ' ', button('Ver os bytes', async () => { const b = (await bytesOf(file.path)).subarray(0, 4096); let s = ''; for (let i = 0; i < b.length; i += 16) { const l = [...b.subarray(i, i + 16)]; s += i.toString(16).padStart(6, '0') + '  ' + l.map((x) => x.toString(16).padStart(2, '0')).join(' ').padEnd(48) + ' ' + l.map((x) => x > 31 && x < 127 ? String.fromCharCode(x) : '.').join('') + '\n'; } show(el('div', { class: 'pad scroll' }, el('pre', { style: 'white-space:pre' }, s))); }))));
}

// ------------------------------------------------------------------ programas de Windows e de DOS (o tocador fica em programas.js)
async function openProgram(file, engine) {
    const { tocar } = await import('./programas.js');
    const stop = await tocar(file, config, { show, tools, main, abrirCom: (m) => open(file, m) }, engine);
    if (stop) leave = stop; // sem o que encerrar: o programa passou para outro motor, que já deixou o seu
}

const OPENERS = { windows: openProgram, dos: openProgram, freedos: openPc, react: openReact, office: openOffice, epub: openEpub, batch: openBatch, code: openCode, wasm: openWasm, disk: openPc, flash: openFlash, image: openImage, audio: openMedia('audio'), video: openMedia('video'), pdf: openPdf, csv: openCsv, json: openText, text: openText, markdown: async (f) => show(markdown(await textOf(f.path))), font: openFont, model3d: open3d };
// ícones Lucide (licença ISC)
const ICONS = {
    react: '<circle cx="12" cy="12" r="1"/><path d="M20.2 20.2c2.04-2.03.02-7.36-4.5-11.9-4.54-4.52-9.87-6.54-11.9-4.5-2.04 2.03-.02 7.36 4.5 11.9 4.54 4.52 9.87 6.54 11.9 4.5"/><path d="M15.7 15.7c4.52-4.54 6.54-9.87 4.5-11.9-2.03-2.04-7.36-.02-11.9 4.5-4.52 4.54-6.54 9.87-4.5 11.9 2.03 2.04 7.36.02 11.9-4.5"/>',
    office: '<path d="M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z"/><path d="M14 2v5a1 1 0 0 0 1 1h5"/><path d="M10 9H8"/><path d="M16 13H8"/><path d="M16 17H8"/>',
    epub: '<path d="M12 5v16"/><path d="M20.001 19A2 2 0 0 0 22 17V5a2 2 0 0 0-1.999-2L16 3.002A5 5 0 0 0 12 5a5 5 0 0 0-4-2H4a2 2 0 0 0-2 2v12a2 2 0 0 0 1.999 2H8a5 5 0 0 1 4 2 5 5 0 0 1 4-2z"/>',
    batch: '<path d="M12 19h8"/><path d="m4 17 6-6-6-6"/>',
    code: '<path d="m16 18 6-6-6-6"/><path d="m8 6-6 6 6 6"/>',
    wasm: '<path d="M15.39 4.39a1 1 0 0 0 1.68-.474 2.5 2.5 0 1 1 3.014 3.015 1 1 0 0 0-.474 1.68l1.683 1.682a2.414 2.414 0 0 1 0 3.414L19.61 15.39a1 1 0 0 1-1.68-.474 2.5 2.5 0 1 0-3.014 3.015 1 1 0 0 1 .474 1.68l-1.683 1.682a2.414 2.414 0 0 1-3.414 0L8.61 19.61a1 1 0 0 0-1.68.474 2.5 2.5 0 1 1-3.014-3.015 1 1 0 0 0 .474-1.68l-1.683-1.682a2.414 2.414 0 0 1 0-3.414L4.39 8.61a1 1 0 0 1 1.68.474 2.5 2.5 0 1 0 3.014-3.015 1 1 0 0 1-.474-1.68l1.683-1.682a2.414 2.414 0 0 1 3.414 0z"/>',
    dos: '<line x1="6" x2="10" y1="11" y2="11"/><line x1="8" x2="8" y1="9" y2="13"/><line x1="15" x2="15.01" y1="12" y2="12"/><line x1="18" x2="18.01" y1="10" y2="10"/><path d="M17.32 5H6.68a4 4 0 0 0-3.978 3.59l-.017.152C2.604 9.416 2 14.456 2 16a3 3 0 0 0 3 3c1 0 1.5-.5 2-1l1.414-1.414A2 2 0 0 1 9.828 16h4.344a2 2 0 0 1 1.414.586L17 18c.5.5 1 1 2 1a3 3 0 0 0 3-3c0-1.545-.604-6.584-.685-7.258q-.01-.075-.017-.151A4 4 0 0 0 17.32 5"/>',
    disk: '<path d="M10 16h.01"/><path d="M2.212 11.577a2 2 0 0 0-.212.896V18a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-5.527a2 2 0 0 0-.212-.896L18.55 5.11A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z"/><path d="M21.946 12.013H2.054"/><path d="M6 16h.01"/>',
    flash: '<path d="M15.914 4a1.5 1.5 0 0 0-2.474-1.561l-9 9A1.5 1.5 0 0 0 5.5 14h4.002a.5.5 0 0 1 .471.666L8.086 20a1.5 1.5 0 0 0 2.475 1.56l9-9A1.5 1.5 0 0 0 18.5 10h-3.997a.5.5 0 0 1-.472-.667z"/>',
    image: '<rect width="18" height="18" x="3" y="3" rx="2" ry="2"/><circle cx="9" cy="9" r="2"/><path d="m21 15-3.086-3.086a2 2 0 0 0-2.828 0L6 21"/>',
    audio: '<path d="M21 16V3a1 1 0 0 0-1.28-.96l-10 2.917a1 1 0 0 0-.72.96V19"/><circle cx="18" cy="16" r="3"/><circle cx="6" cy="19" r="3"/>',
    video: '<rect width="18" height="18" x="3" y="3" rx="2"/><path d="M7 3v18"/><path d="M3 7.5h4"/><path d="M3 12h18"/><path d="M3 16.5h4"/><path d="M17 3v18"/><path d="M17 7.5h4"/><path d="M17 16.5h4"/>',
    pdf: '<path d="M4 19.5v-15A2.5 2.5 0 0 1 6.5 2H19a1 1 0 0 1 1 1v18a1 1 0 0 1-1 1H6.5a1 1 0 0 1 0-5H20"/>',
    csv: '<path d="M12 3v18"/><rect width="18" height="18" x="3" y="3" rx="2"/><path d="M3 9h18"/><path d="M3 15h18"/>',
    json: '<path d="M8 3H7a2 2 0 0 0-2 2v5a2 2 0 0 1-2 2 2 2 0 0 1 2 2v5c0 1.1.9 2 2 2h1"/><path d="M16 21h1a2 2 0 0 0 2-2v-5c0-1.1.9-2 2-2a2 2 0 0 1-2-2V5a2 2 0 0 0-2-2h-1"/>',
    text: '<path d="M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z"/><path d="M14 2v5a1 1 0 0 0 1 1h5"/><path d="M10 9H8"/><path d="M16 13H8"/><path d="M16 17H8"/>',
    markdown: '<path d="M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z"/><path d="M14 2v5a1 1 0 0 0 1 1h5"/><path d="M11 18h2"/><path d="M12 12v6"/><path d="M9 13v-.5a.5.5 0 0 1 .5-.5h5a.5.5 0 0 1 .5.5v.5"/>',
    font: '<path d="M12 4v16"/><path d="M4 7V5a1 1 0 0 1 1-1h14a1 1 0 0 1 1 1v2"/><path d="M9 20h6"/>',
    model3d: '<path d="M21 8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16Z"/><path d="m3.3 7 8.7 5 8.7-5"/><path d="M12 22V12"/>',
    windows: '<rect x="2" y="4" width="20" height="16" rx="2"/><path d="M14 4v4"/><path d="M18 4v4"/><path d="M2 8h20"/>',
    outro: '<path d="M6 22a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h8a2.4 2.4 0 0 1 1.704.706l3.588 3.588A2.4 2.4 0 0 1 20 8v12a2 2 0 0 1-2 2z"/><path d="M14 2v5a1 1 0 0 0 1 1h5"/>',
};
const icone = (d) => { const s = el('span', { 'aria-hidden': 'true', class: 'ico' }); s.innerHTML = `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${d}</svg>`; return s; };

let config = { title: 'Abridor', files: [] };
// sair de um programa grava o que ele mudou e encerra o motor: quem abrir em seguida espera isso terminar, senão leria os dados de antes
let leaving = Promise.resolve();
const quit = () => { const l = leave; leave = null; if (l) leaving = leaving.then(l).catch((e) => console.warn('ao sair: ' + (e?.message || e))); return leaving; };
async function open(file, as) {
    // a tela muda na hora: a lista (ou o botão) não espera um segundo toque; Voltar só vale quando houver o que encerrar
    show(el('p', { class: 'pad dim' }, 'Abrindo…')); $('back').disabled = true;
    await quit();
    tools.replaceChildren(); $('back').hidden = config.files.length < 2; $('title').textContent = config.files.length > 1 ? file.path : config.title;
    try {
        const { MOTORES } = await import('./programas.js');
        if (as === 'freedos') await openPc(Object.assign({}, file, { kind: 'dos' })); else if (as && MOTORES[as]) await openProgram(file, as);
        else await (OPENERS[as || file.kind] || openReport)(file);
    } catch (e) { console.error(e); fail(e); } finally { $('back').disabled = false; }
}
function list() {
    quit(); tools.replaceChildren(); $('back').hidden = true; $('title').textContent = config.title;
    show(el('div', { class: 'pad' }, config.note ? note(config.note) : null, el('ul', { class: 'files' }, config.files.map((f) => el('li', {}, button('', () => open(f), '')))))); 
    main.querySelectorAll('.files button').forEach((b, i) => { const f = config.files[i]; b.append(icone(ICONS[f.kind] || ICONS.outro), el('span', {}, f.path), el('small', {}, size(f.size))); });
}
if (typeof Quil !== 'undefined') {
    $('back').addEventListener('click', list);
    fetch('abrir.json').then((r) => r.json()).then((c) => { config = c; document.title = c.title; const m = c.files.find((f) => f.path === c.main); if (m) open(m); else list(); }).catch(fail);
}
