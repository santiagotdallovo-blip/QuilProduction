// Roda dentro do JavaScriptEngine (processo isolado do WebView): sem DOM, sem rede, sem arquivos.
// O Kotlin define `__req` antes deste código; o resultado é um JSON (texto).
(async () => {
  'use strict';
  const req = __req;
  const stdout = [], stderr = [];

  const B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  function toB64(u8) {
    let s = '';
    for (let i = 0; i < u8.length; i += 3) {
      const a = u8[i], b = u8[i + 1], c = u8[i + 2];
      s += B64[a >> 2] + B64[((a & 3) << 4) | ((b || 0) >> 4)] +
        (i + 1 < u8.length ? B64[((b & 15) << 2) | ((c || 0) >> 6)] : '=') + (i + 2 < u8.length ? B64[c & 63] : '=');
    }
    return s;
  }
  function encodeUtf8(str) {
    const out = [];
    for (let i = 0; i < str.length; i++) {
      let c = str.codePointAt(i);
      if (c > 0xffff) i++;
      if (c < 0x80) out.push(c);
      else if (c < 0x800) out.push(0xc0 | (c >> 6), 0x80 | (c & 63));
      else if (c < 0x10000) out.push(0xe0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
      else out.push(0xf0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
    }
    return Uint8Array.from(out);
  }
  function decodeUtf8(u8) {
    let s = '';
    for (let i = 0; i < u8.length;) {
      const b = u8[i];
      let c, n;
      if (b < 0x80) { c = b; n = 1; }
      else if ((b & 0xe0) === 0xc0) { c = b & 31; n = 2; }
      else if ((b & 0xf0) === 0xe0) { c = b & 15; n = 3; }
      else if ((b & 0xf8) === 0xf0) { c = b & 7; n = 4; }
      else { c = 0xfffd; n = 1; }
      for (let k = 1; k < n; k++) c = (c << 6) | (u8[i + k] & 63);
      s += String.fromCodePoint(c > 0x10ffff ? 0xfffd : c);
      i += n;
    }
    return s;
  }
  const fmt = (a) => a.map((x) => (typeof x === 'string' ? x : JSON.stringify(x, (k, v) => (typeof v === 'bigint' ? String(v) : v)))).join(' ');
  const consoleShim = {
    log: (...a) => stdout.push(fmt(a) + '\n'), info: (...a) => stdout.push(fmt(a) + '\n'), debug: (...a) => stdout.push(fmt(a) + '\n'),
    warn: (...a) => stderr.push(fmt(a) + '\n'), error: (...a) => stderr.push(fmt(a) + '\n'),
  };

  // ------------------------------------------------------------------ WASI preview1 (arquivos virtuais em memória)

  const E = { OK: 0, BADF: 8, EXIST: 20, INVAL: 28, ISDIR: 31, NOENT: 44, NOSYS: 52, NOTDIR: 54, NOTEMPTY: 55, SPIPE: 70 };

  function wasi(opts) {
    let memory = null;
    const files = new Map(Object.entries(opts.files || {}));
    const dirs = new Set(['']);
    for (const name of files.keys()) { const parts = name.split('/'); for (let i = 1; i < parts.length; i++) dirs.add(parts.slice(0, i).join('/')); }
    const written = new Set();
    let rand = 0;
    const stdin = opts.stdin || new Uint8Array(0);
    let stdinPos = 0;
    const out = [[], []];
    const fds = [{ type: 'stdin' }, { type: 'stdout', i: 0 }, { type: 'stdout', i: 1 }, { type: 'dir', path: '', preopen: true }];

    const view = () => new DataView(memory.buffer);
    const bytes = (ptr, len) => new Uint8Array(memory.buffer, ptr, len);
    const u32 = (ptr, v) => view().setUint32(ptr, v, true);
    const u64 = (ptr, v) => view().setBigUint64(ptr, BigInt(v), true);
    const str = (ptr, len) => decodeUtf8(bytes(ptr, len));
    const iovecs = (ptr, n) => Array.from({ length: n }, (_, i) => bytes(view().getUint32(ptr + i * 8, true), view().getUint32(ptr + i * 8 + 4, true)));
    const norm = (base, p) => {
      const parts = [];
      for (const s of (base ? base + '/' + p : p).split('/')) {
        if (s === '' || s === '.') continue;
        if (s === '..') parts.pop(); else parts.push(s);
      }
      return parts.join('/');
    };
    const list = (list) => {
      const enc = list.map(encodeUtf8);
      return { count: enc.length, size: enc.reduce((n, b) => n + b.length + 1, 0), enc };
    };
    const writeList = (l, ptrs, buf) => { l.enc.forEach((b, i) => { u32(ptrs + i * 4, buf); bytes(buf, b.length + 1).set([...b, 0]); buf += b.length + 1; }); return E.OK; };
    const args = list(['programa', ...(opts.args || [])]);
    const env = list(Object.entries(opts.env || {}).map(([k, v]) => k + '=' + v));
    const grow = (f, size) => { if (size > f.data.length) { const n = new Uint8Array(Math.max(size, f.data.length * 2, 256)); n.set(f.data.subarray(0, f.size)); f.data = n; } };
    const commit = (f) => { if (f.dirty) { files.set(f.path, f.data.slice(0, f.size)); written.add(f.path); f.dirty = false; } };
    const filestat = (ptr, type, size) => { bytes(ptr, 64).fill(0); view().setUint8(ptr + 16, type); u64(ptr + 24, 1); u64(ptr + 32, size); };
    const total = { out: 0 };

    const api = {
      args_sizes_get: (c, s) => { u32(c, args.count); u32(s, args.size); return E.OK; },
      args_get: (p, b) => writeList(args, p, b),
      environ_sizes_get: (c, s) => { u32(c, env.count); u32(s, env.size); return E.OK; },
      environ_get: (p, b) => writeList(env, p, b),
      clock_res_get: (id, p) => { u64(p, 1000000n); return E.OK; },
      clock_time_get: (id, precision, p) => { u64(p, BigInt(Date.now()) * 1000000n); return E.OK; },
      random_get: (p, n) => {
        const pool = opts.random;
        if (!pool || rand + n > pool.length) return E.NOSYS;
        bytes(p, n).set(pool.subarray(rand, rand + n)); rand += n; return E.OK;
      },
      sched_yield: () => E.OK,
      proc_exit: (code) => { throw { wasiExit: code }; },
      fd_write: (fd, iovs, n, written_) => {
        const f = fds[fd]; if (!f) return E.BADF;
        let count = 0;
        for (const b of iovecs(iovs, n)) {
          if (f.type === 'stdout') {
            total.out += b.length;
            if (total.out > 4 * 1024 * 1024) throw new Error('saída maior que 4 MB');
            out[f.i].push(b.slice());
          } else if (f.type === 'file') {
            if (f.append) f.pos = f.size;
            grow(f, f.pos + b.length); f.data.set(b, f.pos); f.pos += b.length; f.size = Math.max(f.size, f.pos); f.dirty = true;
            if (f.size > 64 * 1024 * 1024) throw new Error('arquivo virtual maior que 64 MB');
          } else return E.BADF;
          count += b.length;
        }
        u32(written_, count); return E.OK;
      },
      fd_read: (fd, iovs, n, read_) => {
        const f = fds[fd]; if (!f) return E.BADF;
        let count = 0;
        for (const b of iovecs(iovs, n)) {
          let src;
          if (f.type === 'stdin') { src = stdin.subarray(stdinPos, stdinPos + b.length); stdinPos += src.length; }
          else if (f.type === 'file') { src = f.data.subarray(f.pos, Math.min(f.size, f.pos + b.length)); f.pos += src.length; }
          else return E.BADF;
          b.set(src); count += src.length; if (src.length < b.length) break;
        }
        u32(read_, count); return E.OK;
      },
      fd_close: (fd) => { const f = fds[fd]; if (!f || f.preopen) return E.BADF; if (f.type === 'file') commit(f); fds[fd] = null; return E.OK; },
      fd_sync: (fd) => { const f = fds[fd]; if (!f) return E.BADF; if (f.type === 'file') commit(f); return E.OK; },
      fd_datasync: (fd) => api.fd_sync(fd),
      fd_advise: () => E.OK,
      fd_seek: (fd, offset, whence, p) => {
        const f = fds[fd]; if (!f) return E.BADF; if (f.type !== 'file') return E.SPIPE;
        const base = whence === 0 ? 0 : whence === 1 ? f.pos : f.size;
        const pos = base + Number(offset); if (pos < 0) return E.INVAL;
        f.pos = pos; u64(p, pos); return E.OK;
      },
      fd_tell: (fd, p) => { const f = fds[fd]; if (!f || f.type !== 'file') return E.BADF; u64(p, f.pos); return E.OK; },
      fd_fdstat_get: (fd, p) => {
        const f = fds[fd]; if (!f) return E.BADF;
        bytes(p, 24).fill(0);
        view().setUint8(p, f.type === 'dir' ? 3 : f.type === 'file' ? 4 : 2);
        if (f.append) view().setUint16(p + 2, 1, true);
        u64(p + 8, 0xffffffffn); u64(p + 16, 0xffffffffn); return E.OK;
      },
      fd_fdstat_set_flags: (fd, flags) => { const f = fds[fd]; if (!f) return E.BADF; f.append = !!(flags & 1); return E.OK; },
      fd_filestat_get: (fd, p) => {
        const f = fds[fd]; if (!f) return E.BADF;
        filestat(p, f.type === 'dir' ? 3 : f.type === 'file' ? 4 : 2, f.type === 'file' ? f.size : 0); return E.OK;
      },
      fd_filestat_set_size: (fd, size) => { const f = fds[fd]; if (!f || f.type !== 'file') return E.BADF; const n = Number(size); grow(f, n); if (n > f.size) f.data.fill(0, f.size, n); f.size = n; f.dirty = true; return E.OK; },
      fd_prestat_get: (fd, p) => { const f = fds[fd]; if (!f || !f.preopen) return E.BADF; view().setUint8(p, 0); u32(p + 4, 1); return E.OK; },
      fd_prestat_dir_name: (fd, p, n) => { const f = fds[fd]; if (!f || !f.preopen) return E.BADF; bytes(p, Math.min(n, 1)).set([47]); return E.OK; },
      fd_readdir: (fd, buf, len, cookie, used) => {
        const d = fds[fd]; if (!d || d.type !== 'dir') return E.BADF;
        const prefix = d.path ? d.path + '/' : '';
        const entries = new Map();
        for (const x of dirs) if (x && x.startsWith(prefix) && !x.slice(prefix.length).includes('/')) entries.set(x.slice(prefix.length), 3);
        for (const x of files.keys()) if (x.startsWith(prefix) && !x.slice(prefix.length).includes('/')) entries.set(x.slice(prefix.length), 4);
        const all = [...entries];
        let off = 0;
        for (let i = Number(cookie); i < all.length && off < len; i++) {
          const name = encodeUtf8(all[i][0]);
          const rec = new Uint8Array(24 + name.length);
          const v = new DataView(rec.buffer);
          v.setBigUint64(0, BigInt(i + 1), true); v.setBigUint64(8, BigInt(i + 1), true); v.setUint32(16, name.length, true); v.setUint8(20, all[i][1]);
          rec.set(name, 24);
          const n = Math.min(rec.length, len - off);
          bytes(buf + off, n).set(rec.subarray(0, n)); off += n;
        }
        u32(used, off); return E.OK;
      },
      path_filestat_get: (fd, flags, p, n, out_) => {
        const d = fds[fd]; if (!d || d.type !== 'dir') return E.BADF;
        const path = norm(d.path, str(p, n));
        if (files.has(path)) filestat(out_, 4, files.get(path).length);
        else if (dirs.has(path)) filestat(out_, 3, 0);
        else return E.NOENT;
        return E.OK;
      },
      path_open: (fd, dirflags, p, n, oflags, rights, inheriting, fdflags, out_) => {
        const d = fds[fd]; if (!d || d.type !== 'dir') return E.BADF;
        const path = norm(d.path, str(p, n));
        if (dirs.has(path)) { if (oflags & 8) return E.ISDIR; u32(out_, fds.push({ type: 'dir', path }) - 1); return E.OK; }
        if (oflags & 2) return files.has(path) ? E.NOTDIR : E.NOENT;
        const exists = files.has(path);
        if (exists && (oflags & 4)) return E.EXIST;
        if (!exists && !(oflags & 1)) return E.NOENT;
        const data = exists && !(oflags & 8) ? files.get(path).slice() : new Uint8Array(0);
        const f = { type: 'file', path, data, size: data.length, pos: 0, append: !!(fdflags & 1), dirty: !exists || !!(oflags & 8) };
        if (f.dirty) commit(Object.assign(f, { dirty: true }));
        u32(out_, fds.push(f) - 1); return E.OK;
      },
      path_create_directory: (fd, p, n) => { const d = fds[fd]; if (!d) return E.BADF; const path = norm(d.path, str(p, n)); if (dirs.has(path) || files.has(path)) return E.EXIST; dirs.add(path); return E.OK; },
      path_unlink_file: (fd, p, n) => { const d = fds[fd]; if (!d) return E.BADF; const path = norm(d.path, str(p, n)); if (!files.delete(path)) return E.NOENT; written.delete(path); return E.OK; },
      path_remove_directory: (fd, p, n) => {
        const d = fds[fd]; if (!d) return E.BADF; const path = norm(d.path, str(p, n));
        if (!dirs.has(path)) return E.NOENT;
        for (const x of [...files.keys(), ...dirs]) if (x !== path && x.startsWith(path + '/')) return E.NOTEMPTY;
        dirs.delete(path); return E.OK;
      },
    };
    const imports = new Proxy(api, { get: (t, k) => (k in t ? t[k] : () => E.NOSYS) });
    const concat = (chunks) => { const all = new Uint8Array(chunks.reduce((n, c) => n + c.length, 0)); let o = 0; for (const c of chunks) { all.set(c, o); o += c.length; } return all; };
    return {
      imports,
      bind: (m) => { memory = m; },
      finish: () => {
        fds.forEach((f) => { if (f && f.type === 'file') commit(f); });
        const changed = {};
        for (const p of written) if (files.has(p)) changed[p] = toB64(files.get(p));
        return { stdout: decodeUtf8(concat(out[0])), stderr: decodeUtf8(concat(out[1])), files: changed };
      },
    };
  }

  // ------------------------------------------------------------------ execução

  const named = (n) => android.consumeNamedDataAsArrayBuffer(n).then((b) => new Uint8Array(b));

  if (req.kind === 'script') {
    // Executar o código recebido É a função deste método (como eval): ele roda aqui, sem nenhuma capacidade além do
    // que a própria página já tem (a página já executa qualquer JavaScript do app). Não há escalada de privilégio.
    const fn = new Function('input', 'console', '"use strict"; return (async () => {\n' + req.code + '\n})();');
    const r = await fn(req.input, consoleShim);
    return JSON.stringify({ result: r === undefined ? null : r, stdout: stdout.join(''), stderr: stderr.join('') },
      (k, v) => (typeof v === 'bigint' ? String(v) : v));
  }

  const code = await named('wasm');
  const files = {};
  for (const [i, name] of (req.files || []).entries()) files[name] = await named('f' + i);
  const w = wasi({
    args: req.args, env: req.env, files,
    stdin: req.hasStdin ? await named('stdin') : null,
    random: await named('random'),
  });
  const module = await WebAssembly.compile(code);
  const wanted = WebAssembly.Module.imports(module);
  const foreign = wanted.filter((i) => !/^wasi_(snapshot_preview1|unstable)$/.test(i.module));
  if (foreign.length) throw new Error('o módulo pede importações que não existem aqui: ' + foreign.slice(0, 5).map((i) => i.module + '.' + i.name).join(', '));
  const instance = await WebAssembly.instantiate(module, { wasi_snapshot_preview1: w.imports, wasi_unstable: w.imports });
  const ex = instance.exports;
  if (ex.memory) w.bind(ex.memory);
  let exitCode = 0, result = null;
  try {
    if (req.fn) {
      if (typeof ex[req.fn] !== 'function') throw new Error('função não exportada: ' + req.fn);
      if (ex._initialize) ex._initialize();
      result = ex[req.fn](...(req.fnArgs || []));
    } else if (ex._start) {
      ex._start();
    } else {
      throw new Error('o módulo não tem _start; informe fn');
    }
  } catch (e) {
    if (e && typeof e === 'object' && 'wasiExit' in e) exitCode = e.wasiExit;
    else throw e;
  }
  const f = w.finish();
  return JSON.stringify({ exitCode, result: typeof result === 'bigint' ? String(result) : result === undefined ? null : result,
    stdout: f.stdout, stderr: f.stderr, files: f.files, memoryBytes: ex.memory ? ex.memory.buffer.byteLength : 0 });
})()
