// Interpretador de .bat/.cmd do Windows em JavaScript (subconjunto do cmd.exe). Sem DOM: a tela, o teclado e os arquivos vêm de [io].
// O que não existe aqui (registro, serviços, programas .exe do Windows) responde com o mesmo código do cmd (9009) e uma mensagem clara.

class Exit extends Error { constructor(code, script) { super('exit'); this.code = code; this.script = script; } }
class Goto extends Error { constructor(label) { super('goto'); this.label = label; } }
class Stop extends Error { constructor() { super('interrompido'); this.code = 'aborted'; } }

/** Sistema de arquivos em memória: caminhos do Windows, sem diferenciar maiúsculas. Conteúdo = texto. */
export class MemoryFiles {
    constructor(files = {}) {
        this.entries = new Map(); // chave minúscula -> {path, data|null (pasta)}
        this.mkdir('C:\\');
        for (const [p, d] of Object.entries(files)) this.write(p, d);
    }
    key(p) { return p.replace(/\\+$/, '').toLowerCase(); }
    mkdir(p) { const parts = p.replace(/\\+$/, '').split('\\'); for (let i = 1; i <= parts.length; i++) { const x = parts.slice(0, i).join('\\'); if (!this.entries.has(this.key(x))) this.entries.set(this.key(x), { path: x, data: null }); } }
    write(p, data) { const dir = p.slice(0, p.lastIndexOf('\\')); this.mkdir(dir); const old = this.entries.get(this.key(p)); this.entries.set(this.key(p), { path: old ? old.path : p, data: String(data) }); }
    read(p) { const e = this.entries.get(this.key(p)); return e && e.data !== null ? e.data : null; }
    stat(p) { const e = this.entries.get(this.key(p)); return e ? { path: e.path, dir: e.data === null, size: e.data === null ? 0 : e.data.length } : null; }
    remove(p) { return this.entries.delete(this.key(p)); }
    list(p) {
        const base = this.key(p) + '\\';
        return [...this.entries.entries()].filter(([k]) => k.startsWith(base) && !k.slice(base.length).includes('\\'))
            .map(([, e]) => ({ name: e.path.slice(e.path.lastIndexOf('\\') + 1), dir: e.data === null, size: e.data === null ? 0 : e.data.length }))
            .sort((a, b) => a.name.toLowerCase() < b.name.toLowerCase() ? -1 : 1);
    }
}

const wild = pattern => new RegExp('^' + pattern.replace(/\.\*$/, '*').replace(/[.+^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*').replace(/\?/g, '.?') + '$', 'i');

/** Aritmética do `set /a`: inteiros de 32 bits, operadores do C, atribuições e nomes de variáveis sem %. */
export function arithmetic(source, get, set) {
    const tokens = source.match(/0x[0-9a-f]+|\d+|[A-Za-z_@$#?][\w@$#?.]*|<<=|>>=|<<|>>|[-+*\/%&|^]=|[-+*\/%&|^~!()=,]/gi) || [];
    if (tokens.join('') !== source.replace(/[\s"]/g, '')) throw new Error('expressão inválida');
    let i = 0;
    const peek = () => tokens[i];
    const number = t => /^0x/i.test(t) ? parseInt(t, 16) : /^0[0-7]+$/.test(t) ? parseInt(t, 8) : parseInt(t, 10);
    const LEVELS = [['|'], ['^'], ['&'], ['<<', '>>'], ['+', '-'], ['*', '/', '%']];
    const apply = (op, a, b) => {
        switch (op) {
            case '|': return a | b; case '^': return a ^ b; case '&': return a & b; case '<<': return a << b; case '>>': return a >> b;
            case '+': return (a + b) | 0; case '-': return (a - b) | 0; case '*': return Math.imul(a, b);
            default: if (b === 0) throw new Error('Erro: divisão por zero.'); return op === '/' ? Math.trunc(a / b) | 0 : a % b;
        }
    };
    const unary = () => {
        const t = tokens[i++];
        if (t === undefined) throw new Error('falta um operando');
        if (t === '-') return -unary() | 0;
        if (t === '+') return unary();
        if (t === '~') return ~unary();
        if (t === '!') return unary() ? 0 : 1;
        if (t === '(') { const v = comma(); if (tokens[i++] !== ')') throw new Error('falta )'); return v; }
        if (/^\d/.test(t)) return number(t) | 0;
        if (/^[A-Za-z_@$#?]/.test(t)) return parseInt(get(t) || '0', /^0x/i.test(get(t) || '') ? 16 : 10) | 0;
        throw new Error('expressão inválida');
    };
    const binary = level => {
        if (level === LEVELS.length) return unary();
        let a = binary(level + 1);
        while (LEVELS[level].includes(peek())) { const op = tokens[i++]; a = apply(op, a, binary(level + 1)); }
        return a;
    };
    const assign = () => {
        const op = tokens[i + 1];
        if (/^[A-Za-z_@$#?]/.test(peek() || '') && op && (op === '=' || /^([-+*\/%&|^]|<<|>>)=$/.test(op))) {
            const name = tokens[i]; i += 2;
            const right = assign();
            const value = op === '=' ? right : apply(op.slice(0, -1), parseInt(get(name) || '0', 10) | 0, right);
            set(name, String(value));
            return value;
        }
        return binary(0);
    };
    const comma = () => { let v = assign(); while (peek() === ',') { i++; v = assign(); } return v; };
    const result = comma();
    if (i < tokens.length) throw new Error('expressão inválida');
    return result;
}

export class Batch {
    /**
     * io: {out(text), clear(), color(attr), title(t), readLine(prompt) -> Promise<string|null>, readKey() -> Promise<string>, sleep(ms),
     *      open(url|nome) -> Promise<boolean>, external(name, args) -> Promise<number|null>}
     */
    constructor(io, files = new MemoryFiles(), options = {}) {
        this.io = io; this.files = files; this.cwd = options.cwd || 'C:\\Quil';
        this.files.mkdir(this.cwd);
        this.errorlevel = 0; this.stopped = false; this.echo = true; this.delayed = false; this.steps = 0; this.unsupported = new Set();
        this.env = new Map();
        const env = Object.assign({ OS: 'Windows_NT', COMSPEC: 'C:\\Windows\\System32\\cmd.exe', PATHEXT: '.COM;.EXE;.BAT;.CMD', PATH: 'C:\\Quil', PROMPT: '$P$G',
            USERNAME: 'Quil', COMPUTERNAME: 'QUIL', USERPROFILE: 'C:\\Quil', TEMP: 'C:\\Temp', TMP: 'C:\\Temp', SYSTEMDRIVE: 'C:', WINDIR: 'C:\\Windows', PROCESSOR_ARCHITECTURE: 'x86', NUMBER_OF_PROCESSORS: '1' }, options.env);
        for (const [k, v] of Object.entries(env)) this.setVar(k, v);
        this.files.mkdir('C:\\Temp');
        this.localStack = [];
    }
    stop() { this.stopped = true; }
    getVar(name) {
        const e = this.env.get(name.toLowerCase());
        if (e) return e.value;
        const now = new Date(), p = (n, w = 2) => String(n).padStart(w, '0');
        switch (name.toLowerCase()) {
            case 'errorlevel': return String(this.errorlevel);
            case 'cd': return this.cwd;
            case 'random': return String(Math.floor(Math.random() * 32768));
            case 'date': return `${p(now.getDate())}/${p(now.getMonth() + 1)}/${now.getFullYear()}`;
            case 'time': return `${String(now.getHours()).padStart(2, ' ')}:${p(now.getMinutes())}:${p(now.getSeconds())},${p(Math.floor(now.getMilliseconds() / 10))}`;
            case 'cmdcmdline': return 'cmd.exe';
            default: return undefined;
        }
    }
    setVar(name, value) { const k = name.toLowerCase(); if (value === '' || value == null) this.env.delete(k); else this.env.set(k, { name: this.env.get(k)?.name || name, value: String(value) }); }

    path(p) {
        p = p.replace(/"/g, '').replace(/\//g, '\\').trim();
        const abs = /^[a-z]:/i.test(p) ? (p[2] === '\\' ? p : p.slice(0, 2) + '\\' + p.slice(2)) : p.startsWith('\\') ? this.cwd.slice(0, 2) + p : this.cwd.replace(/\\$/, '') + '\\' + p;
        const out = [];
        for (const s of abs.split('\\').slice(1)) { if (!s || s === '.') continue; if (s === '..') out.pop(); else out.push(s); }
        return abs.slice(0, 2).toUpperCase() + '\\' + out.join('\\');
    }

    // ---------------------------------------------------------------- expansão

    modify(value, mods) { // %~dpnx1
        const v = value.replace(/^"(.*)"$/, '$1');
        if (!mods) return v;
        const full = this.path(v), slash = full.lastIndexOf('\\'), file = full.slice(slash + 1), dot = file.lastIndexOf('.');
        if (mods === 'f') return full;
        const st = this.files.stat(full);
        let out = '';
        if (/z/.test(mods)) out += (st ? st.size : '') + (mods.length > 1 ? ' ' : '');
        if (/d/.test(mods)) out += full.slice(0, 2);
        if (/p/.test(mods)) out += full.slice(2, slash + 1);
        if (/n/.test(mods)) out += dot > 0 ? file.slice(0, dot) : file;
        if (/x/.test(mods)) out += dot > 0 ? file.slice(dot) : '';
        return out;
    }
    slice(value, spec) { // :~1,3  ou  :a=b
        if (value === undefined) return undefined;
        if (spec[0] === '~') {
            const [a, b] = spec.slice(1).split(',').map(x => x === undefined ? undefined : parseInt(this.expand(x, null, true), 10));
            const start = a < 0 ? Math.max(0, value.length + a) : Math.min(a || 0, value.length);
            const end = b === undefined || Number.isNaN(b) ? value.length : b < 0 ? value.length + b : start + b;
            return value.slice(start, Math.max(start, end));
        }
        const eq = spec.indexOf('=');
        if (eq < 0) return value;
        let from = spec.slice(0, eq); const to = spec.slice(eq + 1);
        const lower = value.toLowerCase();
        if (from[0] === '*') { from = from.slice(1); const at = lower.indexOf(from.toLowerCase()); return at < 0 ? value : to + value.slice(at + from.length); }
        if (!from) return value;
        let out = '', i = 0;
        for (;;) { const at = lower.indexOf(from.toLowerCase(), i); if (at < 0) return out + value.slice(i); out += value.slice(i, at) + to; i = at + from.length; }
    }
    /** Expansão de % feita ao ler a linha (antes de separar os comandos), como no cmd. */
    expand(line, frame, soft) {
        const args = frame ? frame.args : [];
        let out = '';
        for (let i = 0; i < line.length; i++) {
            if (line[i] !== '%') { out += line[i]; continue; }
            if (line[i + 1] === '%') { out += '%'; i++; continue; }
            if (line[i + 1] === '*') { out += args.slice(1).join(' '); i++; continue; }
            let m = /^%~([fdpnxsatz]*)(\d)/i.exec(line.slice(i));
            if (m) { out += this.modify(args[+m[2]] || '', m[1].toLowerCase()); i += m[0].length - 1; continue; }
            m = /^%(\d)/.exec(line.slice(i));
            if (m) { out += args[+m[1]] || ''; i += 1; continue; }
            m = /^%([^%:]+)(?::([^%]*))?%/.exec(line.slice(i));
            if (m) {
                const v = this.getVar(m[1]);
                out += (m[2] !== undefined ? this.slice(v, m[2]) : v) ?? (soft ? m[0] : '');
                i += m[0].length - 1; continue;
            }
            // % solto: some no arquivo .bat
        }
        return out;
    }
    late(text) { // !var!
        if (!this.delayed || !text.includes('!')) return text;
        return text.replace(/!([^!:]+)(?::([^!]*))?!/g, (_, n, s) => (s !== undefined ? this.slice(this.getVar(n), s) : this.getVar(n)) ?? '').replace(/\^!/g, '!');
    }
    loopVars(text, vars) {
        if (!vars || !text.includes('%')) return text;
        return text.replace(/%~([fdpnxsatz]*)([A-Za-z])|%([A-Za-z])/g, (all, mods, a, b) => {
            const name = a || b;
            if (!(name in vars)) return all;
            return a ? this.modify(vars[name], (mods || '').toLowerCase()) : vars[name];
        });
    }

    // ---------------------------------------------------------------- análise

    /** Junta as linhas de um comando (^ no fim, parênteses abertos). Devolve {text, next}. */
    gather(lines, at) {
        let text = lines[at++];
        const open = s => { let d = 0, q = false; for (let i = 0; i < s.length; i++) { const c = s[i]; if (c === '^' && !q) { i++; continue; } if (c === '"') q = !q; if (q) continue; if (c === '(') d++; else if (c === ')') d--; } return d; };
        const tail = s => /(^|[^^])(\^\^)*\^$/.test(s);
        while (tail(text) && at < lines.length) text = text.slice(0, -1) + lines[at++];
        if (/^\s*@?\s*(rem\b|::)/i.test(text) || /^\s*:/.test(text)) return { text, next: at };
        if (/(^|[&|(]|\bdo|\belse)\s*@?\s*\(|^\s*@?\s*(if|for)\b/i.test(text)) {
            while (open(text) > 0 && at < lines.length) { let l = lines[at++]; while (tail(l) && at < lines.length) l = l.slice(0, -1) + lines[at++]; text += '\n' + l; }
        }
        return { text, next: at };
    }
    parse(src) {
        let i = 0;
        const ws = () => { while (i < src.length && /[ \t,;=]/.test(src[i])) i++; };
        const blank = () => { while (i < src.length && /[\s]/.test(src[i])) i++; };
        const word = re => { const m = re.exec(src.slice(i)); if (m && m.index === 0) { i += m[0].length; return m; } return null; };
        const sequence = close => {
            const list = [];
            for (;;) {
                while (i < src.length && /[\s&]/.test(src[i])) i++;
                if (i >= src.length || (close && src[i] === ')')) break;
                list.push(conditional(close));
            }
            return list.length === 1 ? list[0] : { type: 'seq', list };
        };
        const conditional = close => {
            let left = pipe(close);
            for (;;) {
                while (src[i] === ' ' || src[i] === '\t') i++;
                if (src.startsWith('&&', i)) { i += 2; blank(); left = { type: 'and', left, right: pipe(close) }; }
                else if (src.startsWith('||', i)) { i += 2; blank(); left = { type: 'or', left, right: pipe(close) }; }
                else return left;
            }
        };
        const pipe = close => {
            let left = command(close);
            while (src[i] === '|' && src[i + 1] !== '|') { i++; blank(); left = { type: 'pipe', left, right: command(close) }; }
            return left;
        };
        const redirects = node => {
            for (;;) {
                const m = word(/^[ \t]*([12])?(>>|>|<)[ \t]*(&[12]|"[^"]*"|[^\s&|()<>]+)/);
                if (!m) return node;
                node = { type: 'redirect', node, stream: m[1] || (m[2] === '<' ? '0' : '1'), op: m[2], target: m[3] };
            }
        };
        const command = close => {
            ws();
            let quiet = false;
            while (src[i] === '@') { quiet = true; i++; ws(); }
            if (src[i] === '(') {
                i++;
                const body = sequence(true);
                if (src[i] !== ')') throw new Error('falta ) no bloco');
                i++;
                return redirects({ type: 'block', body });
            }
            const lead = word(/^((?:[12])?>>?[ \t]*(?:"[^"]*"|[^\s&|()<>]+))[ \t]*/); // > arquivo echo texto
            if (lead) { const m = /^([12])?(>>?)[ \t]*(.*)$/.exec(lead[1]); return { type: 'redirect', node: command(close), stream: m[1] || '1', op: m[2], target: m[3] }; }
            if (word(/^if\b/i)) return parseIf(close, quiet);
            if (word(/^for\b/i)) return parseFor(close, quiet);
            if (word(/^rem\b/i)) { while (i < src.length && src[i] !== '\n') i++; return { type: 'nop' }; }
            // comando simples: até um separador fora das aspas
            let text = '', q = false; const redirs = [];
            while (i < src.length) {
                const c = src[i];
                if (c === '\n') break;
                if (c === '^' && !q && i + 1 < src.length) { text += src[i + 1] === '!' ? '^!' : src[i + 1]; i += 2; continue; }
                if (c === '"') q = !q;
                if (!q) {
                    if (c === '&' || c === '|' || (close && c === ')')) break;
                    if (c === '>' || c === '<') {
                        const hasFd = c === '>' && /[ \t][12]$|^[12]$/.test(text);
                        const m = /^(>>|>|<)[ \t]*(&[12]|"[^"]*"|[^\s&|()<>]+)?/.exec(src.slice(i));
                        redirs.push({ stream: hasFd ? text.slice(-1) : (c === '<' ? '0' : '1'), op: m[1], target: m[2] || 'nul' });
                        if (hasFd) text = text.slice(0, -1);
                        i += m[0].length; continue;
                    }
                }
                text += c; i++;
            }
            let node = { type: 'cmd', text: redirs.length ? text.replace(/[ \t]+$/, '') : text, quiet };
            for (const r of redirs) node = Object.assign({ type: 'redirect', node }, r);
            return node;
        };
        const token = () => { ws(); const m = word(/^("[^"]*"[^\s=()&|]*|(?:\^.|[^\s=()&|^"]|"[^"]*")+)/); return m ? m[0] : ''; };
        const parseIf = (close, quiet) => {
            const n = { type: 'if', not: false, i: false, quiet };
            for (;;) { ws(); if (word(/^\/i\b/i)) n.i = true; else if (word(/^not\b/i)) n.not = !n.not; else break; }
            if (word(/^exist\b/i)) { n.test = 'exist'; n.a = token(); }
            else if (word(/^defined\b/i)) { n.test = 'defined'; n.a = token(); }
            else if (word(/^errorlevel\b/i)) { n.test = 'errorlevel'; n.a = token(); }
            else {
                ws();
                n.a = word(/^("[^"]*"[^\s=]*|[^\s=]*)/)[0];
                while (/[ \t]/.test(src[i] || '')) i++;
                const op = word(/^(==|equ\b|neq\b|lss\b|leq\b|gtr\b|geq\b)/i);
                if (!op) throw new Error('comparação inválida no IF');
                n.test = op[0].toLowerCase(); n.b = token();
            }
            blank();
            n.then = conditional(close);
            const save = i;
            blank();
            if (word(/^else\b/i)) { blank(); n.else = conditional(close); } else i = save;
            return n;
        };
        const parseFor = (close, quiet) => {
            const n = { type: 'for', mode: '', options: '', quiet };
            for (;;) {
                ws();
                const m = word(/^\/([dlrf])\b/i);
                if (!m) break;
                n.mode = m[1].toLowerCase();
                if (n.mode === 'f') { ws(); const o = word(/^"([^"]*)"/); if (o) n.options = o[1]; }
                if (n.mode === 'r') { ws(); const o = word(/^(?!%)("[^"]*"|[^\s(%]+)/); if (o) n.root = o[0]; }
            }
            const v = word(/^%{1,2}([A-Za-z])/);
            if (!v) throw new Error('variável inválida no FOR');
            n.name = v[1]; blank();
            if (!word(/^in\b/i)) throw new Error('falta IN no FOR');
            blank();
            if (src[i] !== '(') throw new Error('falta ( no FOR');
            i++;
            let depth = 1, q = false; const from = i;
            for (; i < src.length; i++) { const c = src[i]; if (c === '"' || (c === "'" && n.mode === 'f')) { if (c === '"') q = !q; } if (q) continue; if (c === '(') depth++; else if (c === ')' && --depth === 0) break; }
            n.set = src.slice(from, i).trim(); i++; blank();
            if (!word(/^do\b/i)) throw new Error('falta DO no FOR');
            blank();
            n.body = conditional(close);
            return n;
        };
        const tree = sequence(false);
        blank();
        if (i < src.length) throw new Error(`"${src.slice(i, i + 20)}" foi inesperado neste momento.`);
        return tree;
    }

    // ---------------------------------------------------------------- execução

    async run(source, name = 'C:\\Quil\\programa.bat', args = []) {
        try { return await this.script(source, name, args); }
        catch (e) { if (e instanceof Exit) return this.errorlevel = e.code; throw e; }
    }
    async script(source, name, args) {
        const lines = source.replace(/^\ufeff/, '').replace(/\r\n?/g, '\n').split('\n');
        const frame = { lines, args: [name, ...args] };
        const depth = this.localStack.length;
        try { await this.lines(frame, 0); }
        catch (e) { if (e instanceof Exit && e.script) this.errorlevel = e.code ?? this.errorlevel; else throw e; }
        finally { while (this.localStack.length > depth) this.endLocal(); }
        return this.errorlevel;
    }
    findLabel(frame, label, from) {
        const want = label.toLowerCase();
        const is = l => { const m = /^\s*:\s*([^\s:+&|<>()=,;]+)/.exec(l); return m && m[1].toLowerCase() === want; };
        for (let i = from; i < frame.lines.length; i++) if (is(frame.lines[i])) return i;
        for (let i = 0; i < from; i++) if (is(frame.lines[i])) return i;
        return -1;
    }
    async lines(frame, at) {
        while (at < frame.lines.length) {
            if (this.stopped) throw new Stop();
            if (++this.steps % 200 === 0) await new Promise(r => setTimeout(r)); // laços infinitos não travam a tela
            const { text, next } = this.gather(frame.lines, at);
            at = next;
            if (!text.trim() || /^\s*:/.test(text)) continue;
            const line = this.expand(text, frame);
            let tree;
            try { tree = this.parse(line); }
            catch (e) { this.io.out(`${e.message}\r\n(linha ${at}: ${text.trim().slice(0, 80)})\r\n`); this.errorlevel = 255; return; }
            if (this.echo && !/^\s*@/.test(text)) this.io.out(`\r\n${this.cwd}>${line}\r\n`);
            try { await this.exec(tree, { frame, vars: null, out: t => this.io.out(t), input: null, at }); }
            catch (e) {
                if (!(e instanceof Goto)) throw e;
                if (/^:?eof$/i.test(e.label)) return;
                at = this.findLabel(frame, e.label.replace(/^:/, ''), at);
                if (at < 0) { this.io.out(`O sistema não pode encontrar o rótulo de lote especificado - ${e.label}\r\n`); this.errorlevel = 1; return; }
            }
        }
    }
    async exec(n, ctx) {
        if (this.stopped) throw new Stop();
        switch (n.type) {
            case 'nop': return this.errorlevel;
            case 'seq': for (const x of n.list) await this.exec(x, ctx); return this.errorlevel;
            case 'block': return this.exec(n.body, ctx);
            case 'and': { const c = await this.exec(n.left, ctx); return c === 0 ? this.exec(n.right, ctx) : c; }
            case 'or': { const c = await this.exec(n.left, ctx); return c !== 0 ? this.exec(n.right, ctx) : c; }
            case 'pipe': {
                let text = '';
                await this.exec(n.left, Object.assign({}, ctx, { out: t => { text += t; } }));
                return this.exec(n.right, Object.assign({}, ctx, { input: this.reader(text) }));
            }
            case 'redirect': return this.redirect(n, ctx);
            case 'if': return this.test(n, ctx) ? this.exec(n.then, ctx) : n.else ? this.exec(n.else, ctx) : 0;
            case 'for': return this.loop(n, ctx);
            default: return this.errorlevel = await this.command(this.late(this.loopVars(n.text, ctx.vars)), ctx) ?? this.errorlevel;
        }
    }
    reader(text) { const lines = text.replace(/\r\n/g, '\n').split('\n'); if (lines[lines.length - 1] === '') lines.pop(); return { text, line: () => lines.length ? lines.shift() : null }; }
    async redirect(n, ctx) {
        const target = this.late(this.loopVars(n.target, ctx.vars));
        if (n.op === '<') { const d = this.files.read(this.path(target)); if (d === null) { ctx.out('O sistema não pode encontrar o arquivo especificado.\r\n'); return this.errorlevel = 1; } return this.exec(n.node, Object.assign({}, ctx, { input: this.reader(d) })); }
        if (target[0] === '&') return this.exec(n.node, n.stream === '1' && target === '&2' ? Object.assign({}, ctx, { out: ctx.err || ctx.out }) : ctx);
        if (n.stream === '2') return this.exec(n.node, Object.assign({}, ctx, { err: () => {} })); // erros vão para o arquivo: aqui só são silenciados
        if (/^nul:?$/i.test(target.replace(/"/g, ''))) return this.exec(n.node, Object.assign({}, ctx, { out: () => {}, err: ctx.err || ctx.out }));
        if (/^con:?$/i.test(target)) return this.exec(n.node, ctx);
        const p = this.path(target);
        let text = n.op === '>>' ? this.files.read(p) || '' : '';
        const code = await this.exec(n.node, Object.assign({}, ctx, { out: t => { text += t; }, err: ctx.err || ctx.out }));
        this.files.write(p, text);
        return code;
    }
    test(n, ctx) {
        const v = s => this.late(this.loopVars(s ?? '', ctx.vars));
        let r;
        if (n.test === 'exist') { const p = v(n.a); r = /[*?]/.test(p) ? this.glob(p).length > 0 : !!this.files.stat(this.path(p)); }
        else if (n.test === 'defined') r = this.getVar(v(n.a)) !== undefined;
        else if (n.test === 'errorlevel') r = this.errorlevel >= parseInt(v(n.a), 10);
        else {
            let a = v(n.a), b = v(n.b);
            if (n.i) { a = a.toLowerCase(); b = b.toLowerCase(); }
            if (n.test === '==') r = a === b;
            else {
                const num = s => /^[-+]?(0x[0-9a-f]+|\d+)$/i.test(s);
                const [x, y] = num(a) && num(b) ? [Number(a), Number(b)] : [a, b];
                r = { equ: x === y, neq: x !== y, lss: x < y, leq: x <= y, gtr: x > y, geq: x >= y }[n.test];
            }
        }
        return r !== n.not;
    }
    glob(pattern, dirs = false) {
        const full = this.path(pattern), slash = full.lastIndexOf('\\'), dir = full.slice(0, slash) || full.slice(0, 2), re = wild(full.slice(slash + 1));
        const prefix = pattern.replace(/"/g, '').replace(/[^\\/:]*$/, '');
        return this.files.list(dir).filter(e => e.dir === dirs && re.test(e.name)).map(e => prefix + e.name);
    }
    async loop(n, ctx) {
        const vars = Object.assign({}, ctx.vars);
        const inner = Object.assign({}, ctx, { vars });
        const step = async () => { if (this.stopped) throw new Stop(); if (++this.steps % 200 === 0) await new Promise(r => setTimeout(r)); return this.exec(n.body, inner); };
        const set = this.late(this.loopVars(n.set, ctx.vars));
        if (n.mode === 'l') {
            const [a, s, b] = set.split(/[\s,;]+/).filter(Boolean).map(x => parseInt(x, 10));
            if (!s) { if (s === 0 && a <= b) for (;;) { vars[n.name] = String(a); await step(); } return 0; }
            for (let i = a; s > 0 ? i <= b : i >= b; i += s) { vars[n.name] = String(i); await step(); }
            return this.errorlevel;
        }
        if (n.mode === 'f') return this.loopF(n, set, vars, step, ctx);
        const items = set.match(/"[^"]*"|[^\s,;=]+/g) || [];
        for (const item of items) {
            if (n.mode === 'r') {
                const visit = async dir => {
                    for (const e of this.files.list(dir)) {
                        if (!e.dir && (item === '.' || wild(item.replace(/"/g, '')).test(e.name))) { vars[n.name] = dir.replace(/\\$/, '') + '\\' + e.name; await step(); }
                    }
                    for (const e of this.files.list(dir)) if (e.dir) await visit(dir.replace(/\\$/, '') + '\\' + e.name);
                };
                await visit(n.root ? this.path(n.root) : this.cwd);
            } else if (/[*?]/.test(item)) for (const f of this.glob(item, n.mode === 'd')) { vars[n.name] = f; await step(); }
            else { vars[n.name] = item; await step(); }
        }
        return this.errorlevel;
    }
    async loopF(n, set, vars, step, ctx) {
        const opt = n.options, usebackq = /\busebackq\b/i.test(opt);
        const get = (re, d) => { const m = re.exec(opt); return m ? m[1] : d; };
        const skip = parseInt(get(/\bskip=(\d+)/i, '0'), 10), eol = /\beol=/i.test(opt) ? get(/\beol=(.)/i, '') : ';';
        const delims = /\bdelims=/i.test(opt) ? get(/\bdelims=(.*?)(?=\s+(?:tokens|skip|eol|usebackq)\b|$)/i, '') : ' \t';
        const wanted = [], spec = get(/\btokens=([\d,\-*]+)/i, '1');
        let star = false;
        for (const p of spec.split(',')) { if (p.endsWith('*')) { star = true; if (p.length > 1) wanted.push(+p.slice(0, -1)); } else { const [a, b] = p.split('-').map(Number); for (let i = a; i <= (b || a); i++) wanted.push(i); } }
        const quote = usebackq ? '`' : "'", literal = usebackq ? "'" : '"';
        let text;
        if (set[0] === quote) {
            text = '';
            await this.exec(this.parse(set.slice(1, -1).replace(/\^([|&<>])/g, '$1')), Object.assign({}, ctx, { out: t => { text += t; } }));
        } else if (set[0] === literal) text = set.slice(1, -1);
        else { text = ''; for (const f of set.match(/"[^"]*"|\S+/g) || []) { const d = this.files.read(this.path(f)); if (d === null) ctx.out(`O sistema não pode encontrar o arquivo ${f}.\r\n`); else text += d + (d.endsWith('\n') ? '' : '\n'); } }
        const lines = text.replace(/\r\n?/g, '\n').split('\n').slice(skip);
        const code0 = n.name.charCodeAt(0);
        for (const raw of lines) {
            if (!raw.trim() || (eol && raw[0] === eol)) continue;
            const parts = []; let i = 0; const rests = [];
            while (i < raw.length) {
                while (i < raw.length && delims.includes(raw[i])) i++;
                if (i >= raw.length) break;
                rests.push(i);
                let j = i; while (j < raw.length && !delims.includes(raw[j])) j++;
                parts.push(raw.slice(i, j)); i = j;
            }
            const last = wanted.length ? Math.max(...wanted) : 0;
            if (wanted.length && parts[wanted[0] - 1] === undefined) continue;
            wanted.forEach((w, k) => { vars[String.fromCharCode(code0 + k)] = parts[w - 1] ?? ''; });
            if (star) vars[String.fromCharCode(code0 + wanted.length)] = rests[last] === undefined ? '' : raw.slice(rests[last]);
            await step();
        }
        return this.errorlevel;
    }
    endLocal() { const s = this.localStack.pop(); if (s) { this.env = s.env; this.delayed = s.delayed; this.cwd = s.cwd; } }

    // ---------------------------------------------------------------- comandos

    async command(text, ctx) {
        text = text.replace(/^[\s,;=]+/, '');
        if (!text.trim()) return undefined;
        const out = ctx.out, err = ctx.err || ctx.out;
        const drive = /^([a-z]):\s*$/i.exec(text);
        if (drive) { if (drive[1].toUpperCase() === 'C') return 0; err('O sistema não pode encontrar a unidade especificada.\r\n'); return 1; }
        const m = /^("[^"]+"|[^\s\/.,;=:+[\](]+(?:\.[A-Za-z]\w*)?|\.\.?\\\S+|[^\s]+)([\s\S]*)$/.exec(text);
        const name = m[1].replace(/"/g, '').toLowerCase();
        let rest = m[2];
        const words = () => (rest.match(/"[^"]*"|[^\s,;=]+/g) || []);
        const plain = () => words().filter(w => !/^\/[a-z0-9]/i.test(w));
        const flag = f => new RegExp('(^|\\s)/' + f + '(?=\\s|/|:|$)', 'i').test(rest);
        const missing = () => { err('O sistema não pode encontrar o arquivo especificado.\r\n'); return 1; };
        switch (name.replace(/\.(exe|com)$/, '')) {
            case 'echo': {
                if (/^\s*$/.test(rest)) { out(`ECHO está ${this.echo ? 'ativado' : 'desativado'}.\r\n`); return undefined; }
                const t = rest.trim().toLowerCase();
                if (t === 'off' || t === 'on') { this.echo = t === 'on'; return undefined; }
                out(rest.slice(1) + '\r\n'); return undefined;
            }
            case 'set': return this.cmdSet(rest.trimStart(), ctx);
            case 'goto': throw new Goto(rest.trim().split(/\s/)[0] || 'eof');
            case 'call': {
                rest = this.expand(rest.trim().replace(/%%/g, '%'), ctx.frame);
                const parts = rest.match(/"[^"]*"|[^\s,;=]+/g) || [];
                if (rest[0] === ':') {
                    const at = this.findLabel(ctx.frame, parts[0].slice(1), 0);
                    if (at < 0) { err(`O sistema não pode encontrar o rótulo de lote especificado - ${parts[0].slice(1)}\r\n`); return 1; }
                    const depth = this.localStack.length;
                    const frame = { lines: ctx.frame.lines, args: [ctx.frame.args[0], ...parts.slice(1)] };
                    if ((this.callDepth = (this.callDepth || 0) + 1) > 400) throw new Error('chamadas demais (recursão sem fim?)');
                    try { await this.lines(frame, at + 1); }
                    catch (e) { if (e instanceof Exit && e.script) this.errorlevel = e.code ?? this.errorlevel; else throw e; }
                    finally { this.callDepth--; while (this.localStack.length > depth) this.endLocal(); }
                    return this.errorlevel;
                }
                return this.command(rest, ctx);
            }
            case 'exit': {
                const b = /^\s*\/b\b/i.test(rest); const c = /(-?\d+)\s*$/.exec(rest);
                throw new Exit(c ? parseInt(c[1], 10) : b ? undefined : this.errorlevel, b);
            }
            case 'shift': { const k = parseInt((/\/(\d)/.exec(rest) || [])[1] || '0', 10); ctx.frame.args.splice(k, 1); return 0; }
            case 'setlocal': this.localStack.push({ env: this.env, delayed: this.delayed, cwd: this.cwd }); this.env = new Map(this.env); if (/enabledelayedexpansion/i.test(rest)) this.delayed = true; if (/disabledelayedexpansion/i.test(rest)) this.delayed = false; return 0;
            case 'endlocal': this.endLocal(); return 0;
            case 'pause': out('Pressione qualquer tecla para continuar. . . '); if (ctx.input) ctx.input.line(); else await this.key(); out('\r\n'); return 0;
            case 'cls': this.io.clear(); return 0;
            case 'title': this.io.title(rest.trim()); return 0;
            case 'color': this.io.color((rest.trim() || '07').padStart(2, '0')); return 0;
            case 'ver': out('\r\nQuil (interpretador de .bat; não é o Windows)\r\n'); return 0;
            case 'date': case 'time': out(`${name === 'date' ? 'Data' : 'Hora'} atual: ${this.getVar(name)}\r\n`); return 0;
            case 'mode': case 'chcp': case 'verify': case 'break': case 'prompt': case 'path': if (name === 'path' && rest.trim()) this.setVar('PATH', rest.trim()); return 0;
            case 'cd': case 'chdir': {
                const p = rest.replace(/^\s*\/d\s+/i, '').trim();
                if (!p) { out(this.cwd + '\r\n'); return 0; }
                const st = this.files.stat(this.path(p)); if (!st || !st.dir) { err('O sistema não pode encontrar o caminho especificado.\r\n'); return 1; }
                this.cwd = this.path(p); return 0;
            }
            case 'pushd': (this.dirs = this.dirs || []).push(this.cwd); return rest.trim() ? this.command('cd ' + rest, ctx) : 0;
            case 'popd': if (this.dirs && this.dirs.length) this.cwd = this.dirs.pop(); return 0;
            case 'md': case 'mkdir': for (const w of plain()) this.files.mkdir(this.path(w)); return 0;
            case 'rd': case 'rmdir': for (const w of plain()) {
                const p = this.path(w), l = this.files.list(p); if (!this.files.stat(p)) return missing();
                if (l.length && !flag('s')) { err('A pasta não está vazia.\r\n'); return 145; }
                const drop = d => { for (const e of this.files.list(d)) { if (e.dir) drop(d + '\\' + e.name); this.files.remove(d + '\\' + e.name); } this.files.remove(d); }; drop(p);
            } return 0;
            case 'del': case 'erase': { let n = 0; for (const w of plain()) for (const f of /[*?]/.test(w) ? this.glob(w) : [w]) { const p = this.path(f), st = this.files.stat(p); if (st && !st.dir) { this.files.remove(p); n++; } } if (!n && !flag('q')) err('Não foi possível encontrar o arquivo.\r\n'); return 0; }
            case 'ren': case 'rename': { const [a, b] = plain(); const p = this.path(a || ''), d = this.files.read(p); if (d === null || !b) return missing(); this.files.remove(p); this.files.write(p.slice(0, p.lastIndexOf('\\') + 1) + b.replace(/"/g, ''), d); return 0; }
            case 'copy': case 'xcopy': case 'move': case 'robocopy': {
                const [a, b] = plain(); if (!a) return missing();
                const list = /[*?]/.test(a) ? this.glob(a) : [a]; let n = 0;
                for (const f of list) {
                    const p = this.path(f), d = this.files.read(p); if (d === null) continue;
                    const base = p.slice(p.lastIndexOf('\\') + 1); let to = b ? this.path(b) : this.cwd + '\\' + base; const st = this.files.stat(to);
                    if ((st && st.dir) || /[\\/]"?$/.test(b || '')) to = to.replace(/\\$/, '') + '\\' + base;
                    this.files.write(to, d); if (name === 'move') this.files.remove(p); n++;
                }
                out(`        ${n} arquivo(s) ${name === 'move' ? 'movido' : 'copiado'}(s).\r\n`); return n ? 0 : 1;
            }
            case 'type': { let code = 0; for (const w of plain()) for (const f of /[*?]/.test(w) ? this.glob(w) : [w]) { const d = this.files.read(this.path(f)); if (d === null) code = missing(); else out(d.replace(/\r?\n/g, '\r\n') + (d.endsWith('\n') ? '' : '\r\n')); } return code; }
            case 'dir': {
                const w = plain()[0] || '', full = this.path(w || '.'), st = this.files.stat(full);
                const dir = st && st.dir ? full : full.slice(0, full.lastIndexOf('\\')), re = st && st.dir ? /.*/ : wild(full.slice(full.lastIndexOf('\\') + 1));
                const list = this.files.list(dir).filter(e => re.test(e.name) && (!flag('a-d') || !e.dir) && (!flag('ad') || e.dir));
                if (!list.length) { err('Arquivo não encontrado\r\n'); return 1; }
                if (flag('b')) { out(list.map(e => e.name).join('\r\n') + '\r\n'); return 0; }
                out(`\r\n Pasta de ${dir}\r\n\r\n` + list.map(e => `${this.getVar('date')}  ${e.dir ? '<DIR>'.padEnd(17) : String(e.size).padStart(17)} ${e.name}`).join('\r\n') + `\r\n${String(list.filter(e => !e.dir).length).padStart(16)} arquivo(s)\r\n`); return 0;
            }
            case 'find': case 'findstr': return this.cmdFind(name, rest, words(), ctx);
            case 'sort': { const src = ctx.input ? ctx.input.text : this.files.read(this.path(plain()[0] || '')); if (src === null) return missing(); const l = src.replace(/\r\n/g, '\n').replace(/\n$/, '').split('\n').sort((a, b) => a.toLowerCase() < b.toLowerCase() ? -1 : 1); if (flag('r')) l.reverse(); out(l.join('\r\n') + '\r\n'); return 0; }
            case 'more': { const src = ctx.input ? ctx.input.text : this.files.read(this.path(plain()[0] || '')); if (src === null) return missing(); out(src); return 0; }
            case 'choice': {
                const keys = ((/\/c(?::|\s+)?("?)([a-z0-9]+)\1/i.exec(rest) || [])[2] || 'SN').toUpperCase(), msg = (/\/m\s+("([^"]*)"|\S+)/i.exec(rest) || []);
                const timeout = /\/t\s+(\d+)/i.exec(rest), def = (/\/d\s+(\w)/i.exec(rest) || [])[1];
                out((msg[2] ?? msg[1] ?? '') + (flag('n') ? '' : ` [${[...keys].join(',')}]?`));
                for (;;) {
                    const k = await (ctx.input ? ctx.input.line() : timeout ? Promise.race([this.key(), this.io.sleep(+timeout[1] * 1000).then(() => def || keys[0])]) : this.key());
                    if (k === null) return 255;
                    const i = keys.indexOf(String(k).slice(0, 1).toUpperCase()); if (i >= 0) { out(keys[i] + '\r\n'); return i + 1; }
                }
            }
            case 'timeout': { const s = parseInt((/(\d+)/.exec(rest) || [])[1] || '0', 10); if (!/>/.test(rest)) out(`Aguardando ${s} segundos...\r\n`); await this.io.sleep(Math.min(s, 3600) * 1000); return 0; }
            case 'ping': { const n = parseInt((/-n\s+(\d+)/i.exec(rest) || [])[1] || '4', 10); if (/127\.0\.0\.1|localhost|::1/i.test(rest)) { await this.io.sleep(Math.min(n - 1, 3600) * 1000); out('Resposta de 127.0.0.1: bytes=32 tempo<1ms TTL=128\r\n'); return 0; } break; }
            case 'start': case 'explorer': { const t = rest.replace(/^\s*""/, '').replace(/^\s*(\/\w+\s+)*/, '').trim().replace(/"/g, ''); if (/^(https?:|mailto:|tel:)/i.test(t)) return await this.io.open(t) ? 0 : 1; if (this.files.read(this.path(t)) !== null && /\.(bat|cmd)$/i.test(t)) return this.command(t, ctx); break; }
            case 'where': { const p = this.path(plain()[0] || ''); if (this.files.stat(p)) { out(p + '\r\n'); return 0; } err('INFORMAÇÕES: não foi possível localizar arquivos para o padrão especificado.\r\n'); return 1; }
            case 'whoami': out('quil\\usuario\r\n'); return 0;
            case 'hostname': out('QUIL\r\n'); return 0;
            case 'attrib': case 'title.': return 0;
        }
        // outro .bat/.cmd da mesma pasta
        const base = m[1].replace(/"/g, '');
        for (const cand of [base, base + '.bat', base + '.cmd']) {
            if (!/\.(bat|cmd)$/i.test(cand)) continue;
            const src = this.files.read(this.path(cand));
            if (src !== null) return this.script(src, this.path(cand), words());
        }
        const code = await this.io.external(m[1].replace(/"/g, ''), words(), ctx);
        if (code !== null && code !== undefined) return code;
        this.unsupported.add(name);
        err(`'${m[1]}' não é reconhecido como um comando interno\r\nou externo, um programa operável ou um arquivo em lotes.\r\n`);
        return 9009;
    }
    async key() { const k = await this.io.readKey(); if (this.stopped) throw new Stop(); return k; }
    async cmdSet(rest, ctx) {
        const out = ctx.out;
        if (/^\/a\b/i.test(rest)) {
            try { arithmetic(rest.slice(2).trim().replace(/"/g, ''), n => this.getVar(n), (n, v) => this.setVar(n, v)); return 0; }
            catch (e) { (ctx.err || out)(e.message + '\r\n'); return 1; }
        }
        if (/^\/p\b/i.test(rest)) {
            let body = rest.slice(2).trimStart(); if (/^".*"\s*$/.test(body)) body = body.trimEnd().slice(1, -1);
            const eq = body.indexOf('='); if (eq < 0) return 1;
            const prompt = body.slice(eq + 1).replace(/^"(.*)"$/, '$1');
            let value;
            if (ctx.input) { out(prompt); value = ctx.input.line(); } else value = await this.io.readLine(prompt);
            if (this.stopped) throw new Stop();
            if (value === null || value === '') return 1; // Enter vazio: a variável fica como estava
            this.setVar(body.slice(0, eq).trim(), value); return 0;
        }
        const quoted = /^"(.*)"[^"]*$/.exec(rest); if (quoted) rest = quoted[1];
        const eq = rest.indexOf('=');
        if (eq < 0) {
            const list = [...this.env.values()].filter(e => e.name.toLowerCase().startsWith(rest.trim().toLowerCase())).sort((a, b) => a.name.toLowerCase() < b.name.toLowerCase() ? -1 : 1);
            if (!list.length) { (ctx.err || out)(`Variável de ambiente ${rest.trim()} não definida\r\n`); return 1; }
            out(list.map(e => `${e.name}=${e.value}`).join('\r\n') + '\r\n'); return 0;
        }
        this.setVar(rest.slice(0, eq), rest.slice(eq + 1)); return undefined;
    }
    cmdFind(name, rest, words, ctx) {
        const flags = words.filter(w => /^\/[a-z]/i.test(w)).join('').toLowerCase();
        const quoted = /"([^"]*)"/.exec(rest);
        const others = words.filter(w => !/^\/[a-z]/i.test(w));
        const pattern = quoted ? quoted[1] : (others[0] || '');
        const names = others.filter(w => w !== (quoted ? quoted[0] : others[0]));
        let src = '';
        if (ctx.input && !names.length) src = ctx.input.text; else for (const f of names) src += this.files.read(this.path(f)) ?? '';
        const lines = src.replace(/\r\n/g, '\n').replace(/\n$/, '').split('\n');
        const ci = /\/i/.test(flags);
        let match;
        if (name === 'findstr' && !/\/l/.test(flags)) {
            const alts = quoted && !/\/c/.test(flags) ? pattern.split(' ').filter(Boolean) : [pattern];
            const res = alts.map(p => new RegExp((/\/b/.test(flags) ? '^' : '') + p.replace(/[+?{}|()]/g, '\\$&').replace(/\\</g, '\\b').replace(/\\>/g, '\\b') + (/\/e/.test(flags) ? '$' : ''), ci ? 'i' : ''));
            match = l => res.some(r => r.test(l));
        } else match = l => ci ? l.toLowerCase().includes(pattern.toLowerCase()) : l.includes(pattern);
        const inverted = /\/v/.test(flags);
        const hits = lines.map((l, i) => [l, i + 1]).filter(([l]) => match(l) !== inverted);
        if (/\/c(?!:)/.test(flags) && name === 'find') ctx.out(hits.length + '\r\n');
        else if (hits.length) ctx.out(hits.map(([l, i]) => (/\/n/.test(flags) ? (name === 'find' ? `[${i}]` : `${i}:`) : '') + l).join('\r\n') + '\r\n');
        return hits.length ? 0 : 1;
    }
}
