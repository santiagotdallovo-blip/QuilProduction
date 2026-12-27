// Executor de ferramentas do Nexus (V5 F02) para o Node nativo, em modo "module".
// Roda DENTRO do processo isolado: sem rede, sem disco gravável e sem nada do Quil. Tudo o que a ferramenta recebe ou faz passa
// pela ponte (globalThis.quil.call), e o Quil confere permissões, prazo e revogação a cada pedido. Este arquivo não decide nada.
//
// A ferramenta é um módulo (ESM ou CommonJS) que exporta a função `handler` do contrato:  handler(input, ctx) -> JSON
//   ctx.call                       {id, tool, version, consumer: {name}}
//   ctx.progress(fraction, text)   avisa o chamador (fraction de 0 a 1)
//   ctx.file(handle)               arquivo que o chamador emprestou NESTA chamada: {name, size, mime, read(offset, length), readAll()}
//   ctx.ocr(handleOuCaminho, {lang, psm, words})   reconhece texto de uma imagem emprestada (ou de um arquivo privado do app)
//   ctx.invoke(tool, input, {provider, files})      chama a ferramenta de OUTRO app (só se este app tiver a permissão nexus)
//   ctx.quil                       a ponte crua (arquivos privados do app, fetch se o contrato disser network: true)
//
// runtime "wasm" (4.12.0, ABI quil-wasm/1): o módulo roda no WebAssembly deste mesmo processo isolado, SEM disco e SEM rede:
//   - comando WASI (handler "_start"): entrada JSON na entrada padrão, saída JSON na saída padrão; argv = [id da ferramenta],
//     sem variáveis de ambiente, sem pastas abertas (path_open responde ENOTCAPABLE); relógio e aleatório liberados;
//   - função pura (qualquer outro handler): o módulo exporta memory, quil_alloc(len) -> ptr e handler(ptr, len) -> i64 com
//     (ptr << 32) | len da saída JSON em UTF-8; _initialize, se existir, roda antes.
//   Os dois podem importar quil.progress(fraction: f64). Qualquer outra importação é recusada ao ligar o módulo.
//
// runtime "shell" (4.12.0): o script roda em /system/bin/sh -c, filho deste processo isolado (mesmo UID isolado, mesmo grupo:
//   o prazo e o cancelamento matam os dois). Entrada JSON na entrada padrão, saída JSON na saída padrão; $0 = quil-tool,
//   $1 = id da ferramenta, $2 = handler; ambiente só com PATH=/system/bin, LANG e QUIL_TOOL/QUIL_HANDLER; pasta atual "/"; sem rede (o processo
//   isolado não tem). Uma linha "quil-progress 0.5 texto" na saída de erro vira progresso; o resto da saída de erro acompanha
//   o erro quando o código de saída não é 0.
const q = globalThis.quil;
const CHUNK = 512 * 1024;

function bridge(method, params, data) {
  return q.call(method, params || {}, data);
}

function report(e) {
  const message = String((e && e.message) || e).slice(0, 1000);
  const code = e && typeof e.code === 'string' && /^[A-Za-z0-9_.-]{1,40}$/.test(e.code) ? e.code : '';
  try {
    bridge('tool.error', { code, message });
  } catch (_) {
    // a ponte já foi fechada (chamada cancelada)
  }
  process.exitCode = 1;
}

function makeFile(handle) {
  const info = bridge('file.info', { handle })[0];
  const file = {
    name: info.name,
    size: info.size,
    mime: info.mime,
    read(offset = 0, length = CHUNK) {
      return bridge('file.read', { handle, offset, length: Math.min(length, CHUNK) })[1];
    },
    readAll() {
      const parts = [];
      let off = 0;
      while (off < info.size) {
        const b = file.read(off, CHUNK);
        if (b.length === 0) break;
        parts.push(b);
        off += b.length;
      }
      return Buffer.concat(parts);
    },
  };
  return file;
}

const WASI_ERR = { BADF: 8, INVAL: 28, NOSYS: 52, SPIPE: 70, NOTCAPABLE: 76 };
const MAX_WASM_OUTPUT = 4 * 1024 * 1024;

class WasiExit {
  constructor(code) { this.code = code; }
}

async function runWasm(bytes, input, meta, ctx) {
  const mod = await WebAssembly.compile(bytes);
  let memory = null;
  const view = () => new DataView(memory.buffer);
  const u8 = () => new Uint8Array(memory.buffer);
  const stdin = Buffer.from(JSON.stringify(input), 'utf8');
  let inPos = 0;
  const out = [];
  const err = [];
  let outBytes = 0;
  const arg = Buffer.from(String(meta.call.tool) + '\0', 'utf8');
  const iov = (iovs, n, each) => {
    let total = 0;
    for (let i = 0; i < n; i++) {
      const ptr = view().getUint32(iovs + i * 8, true);
      const len = view().getUint32(iovs + i * 8 + 4, true);
      const k = each(ptr, len);
      total += k;
      if (k < len) break;
    }
    return total;
  };
  const wasi = {
    args_sizes_get(argc, size) { view().setUint32(argc, 1, true); view().setUint32(size, arg.length, true); return 0; },
    args_get(argv, buf) { view().setUint32(argv, buf, true); u8().set(arg, buf); return 0; },
    environ_sizes_get(count, size) { view().setUint32(count, 0, true); view().setUint32(size, 0, true); return 0; },
    environ_get() { return 0; },
    clock_res_get(id, res) { view().setBigUint64(res, 1000n, true); return 0; },
    clock_time_get(id, precision, time) {
      view().setBigUint64(time, id === 0 ? BigInt(Date.now()) * 1000000n : process.hrtime.bigint(), true);
      return 0;
    },
    random_get(ptr, len) {
      for (let off = 0; off < len; off += 65536) globalThis.crypto.getRandomValues(u8().subarray(ptr + off, ptr + Math.min(len, off + 65536)));
      return 0;
    },
    fd_read(fd, iovs, n, nread) {
      if (fd !== 0) return WASI_ERR.BADF;
      const total = iov(iovs, n, (ptr, len) => {
        const k = Math.min(len, stdin.length - inPos);
        u8().set(stdin.subarray(inPos, inPos + k), ptr);
        inPos += k;
        return k;
      });
      view().setUint32(nread, total, true);
      return 0;
    },
    fd_write(fd, iovs, n, nwritten) {
      if (fd !== 1 && fd !== 2) return WASI_ERR.BADF;
      const total = iov(iovs, n, (ptr, len) => {
        outBytes += len;
        if (outBytes > MAX_WASM_OUTPUT) throw new Error(`a ferramenta wasm escreveu mais de ${MAX_WASM_OUTPUT / 1048576} MiB`);
        (fd === 1 ? out : err).push(Buffer.from(u8().slice(ptr, ptr + len)));
        return len;
      });
      view().setUint32(nwritten, total, true);
      return 0;
    },
    fd_fdstat_get(fd, stat) {
      if (fd > 2) return WASI_ERR.BADF;
      u8().fill(0, stat, stat + 24);
      view().setUint8(stat, 2); // dispositivo de caractere
      view().setBigUint64(stat + 8, 0xffffffffffffffffn, true);
      return 0;
    },
    fd_close(fd) { return fd <= 2 ? 0 : WASI_ERR.BADF; },
    fd_seek(fd) { return fd <= 2 ? WASI_ERR.SPIPE : WASI_ERR.BADF; },
    fd_prestat_get() { return WASI_ERR.BADF; },
    fd_prestat_dir_name() { return WASI_ERR.BADF; },
    proc_exit(code) { throw new WasiExit(code); },
    sched_yield() { return 0; },
  };
  const imports = {};
  for (const im of WebAssembly.Module.imports(mod)) {
    if (im.kind !== 'function') throw new Error(`o módulo importa ${im.module}.${im.name} (${im.kind}); o Quil só oferece funções`);
    let f;
    if (im.module === 'wasi_snapshot_preview1') {
      f = wasi[im.name] || (/^(path_|fd_)/.test(im.name) ? () => WASI_ERR.NOTCAPABLE : () => WASI_ERR.NOSYS);
    } else if (im.module === 'quil' && im.name === 'progress') {
      f = (fraction) => { ctx.progress(fraction); };
    } else {
      throw new Error(`o módulo importa ${im.module}.${im.name}, que o Quil não oferece (só wasi_snapshot_preview1 sem disco e quil.progress)`);
    }
    (imports[im.module] ||= {})[im.name] = f;
  }
  const instance = await WebAssembly.instantiate(mod, imports);
  const ex = instance.exports;
  memory = ex.memory instanceof WebAssembly.Memory ? ex.memory : null;
  if (!memory) throw new Error('o módulo wasm não exporta memory');
  if (meta.handler === '_start') {
    if (typeof ex._start !== 'function') throw new Error('o módulo não exporta _start');
    let code = 0;
    try {
      ex._start();
    } catch (e) {
      if (e instanceof WasiExit) code = e.code; else throw e;
    }
    const text = Buffer.concat(out).toString('utf8').trim();
    if (code !== 0) throw Object.assign(new Error(`a ferramenta wasm saiu com código ${code}: ${Buffer.concat(err).toString('utf8').slice(0, 500)}`), { code: 'tool_failed' });
    try {
      return JSON.parse(text);
    } catch (_) {
      throw new Error('a saída padrão da ferramenta wasm não é JSON: ' + text.slice(0, 200));
    }
  }
  if (typeof ex._initialize === 'function') ex._initialize();
  const fn = ex[meta.handler];
  if (typeof fn !== 'function') throw new Error(`o módulo não exporta a função «${meta.handler}»`);
  if (typeof ex.quil_alloc !== 'function') throw new Error('o módulo não exporta quil_alloc(len)');
  const ptr = ex.quil_alloc(stdin.length) >>> 0;
  u8().set(stdin, ptr);
  let packed;
  try {
    packed = BigInt.asUintN(64, BigInt(fn(ptr, stdin.length)));
  } catch (e) {
    if (e instanceof WasiExit) throw new Error(`a ferramenta wasm chamou proc_exit(${e.code})`);
    throw e;
  }
  const at = Number(packed >> 32n);
  const len = Number(packed & 0xffffffffn);
  if (len > MAX_WASM_OUTPUT || at + len > memory.buffer.byteLength) throw new Error('a ferramenta wasm devolveu uma saída fora da memória');
  const text = Buffer.from(u8().slice(at, at + len)).toString('utf8');
  try {
    return JSON.parse(text);
  } catch (_) {
    throw new Error('a saída da ferramenta wasm não é JSON: ' + text.slice(0, 200));
  }
}

async function runShell(script, input, meta, progress) {
  const { spawn } = await import('node:child_process');
  return await new Promise((resolve, reject) => {
    const env = { PATH: process.env.PATH || '/system/bin', LANG: 'C.UTF-8', QUIL_TOOL: String(meta.call.tool), QUIL_HANDLER: String(meta.handler) };
    let child;
    try {
      child = spawn('/system/bin/sh', ['-c', script, 'quil-tool', String(meta.call.tool), String(meta.handler)], { env, cwd: '/', stdio: ['pipe', 'pipe', 'pipe'] });
    } catch (e) {
      reject(new Error('não foi possível iniciar /system/bin/sh: ' + e.message));
      return;
    }
    const out = [];
    let outBytes = 0;
    let errText = '';
    let pending = '';
    child.stdout.on('data', (b) => {
      outBytes += b.length;
      if (outBytes > MAX_WASM_OUTPUT) { child.kill('SIGKILL'); reject(new Error(`o script escreveu mais de ${MAX_WASM_OUTPUT / 1048576} MiB`)); return; }
      out.push(b);
    });
    child.stderr.on('data', (b) => {
      pending += b.toString('utf8');
      let nl;
      while ((nl = pending.indexOf('\n')) >= 0) {
        const line = pending.slice(0, nl);
        pending = pending.slice(nl + 1);
        const m = /^quil-progress\s+([0-9]*\.?[0-9]+)(?:\s+(.*))?$/.exec(line);
        if (m) progress(Number(m[1]), m[2] || '');
        else if (errText.length < 4000) errText += line + '\n';
      }
    });
    child.on('error', (e) => reject(new Error('falha ao rodar o script: ' + e.message)));
    child.on('close', (code, signal) => {
      if (errText.length < 4000) errText += pending;
      if (code !== 0) {
        reject(Object.assign(new Error(`o script saiu com ${signal ? 'o sinal ' + signal : 'código ' + code}: ${errText.trim().slice(0, 500)}`), { code: 'tool_failed' }));
        return;
      }
      const text = Buffer.concat(out).toString('utf8').trim();
      try {
        resolve(JSON.parse(text));
      } catch (_) {
        reject(new Error('a saída padrão do script não é JSON: ' + text.slice(0, 200)));
      }
    });
    child.stdin.on('error', () => {});
    child.stdin.end(JSON.stringify(input));
  });
}

async function main() {
  const [meta, source] = bridge('tool.source');
  const input = JSON.parse(bridge('tool.input')[1].toString('utf8'));
  let mod;
  if (meta.runtime === 'wasm' || meta.runtime === 'shell') {
    const progress = (fraction, text) => {
      const f = Number(fraction);
      bridge('tool.progress', { fraction: Number.isFinite(f) ? Math.min(1, Math.max(0, f)) : 0, text: text == null ? '' : String(text).slice(0, 200) });
    };
    const out = meta.runtime === 'wasm' ? await runWasm(source, input, meta, { progress }) : await runShell(source.toString('utf8'), input, meta, progress);
    bridge('tool.result', {}, Buffer.from(JSON.stringify(out === undefined ? null : out), 'utf8'));
    return;
  }
  if (meta.esm) {
    mod = await import('data:text/javascript;base64,' + source.toString('base64'));
  } else {
    const { default: Module } = await import('node:module');
    const file = '/quil/tool.cjs';
    const m = new Module(file, null);
    m.filename = file;
    m.paths = Module._nodeModulePaths('/quil');
    Module._cache[file] = m;
    m._compile(source.toString('utf8'), file);
    mod = m.exports;
  }
  const fn = typeof mod[meta.handler] === 'function' ? mod[meta.handler] : mod.default && typeof mod.default[meta.handler] === 'function' ? mod.default[meta.handler] : null;
  if (!fn) throw new Error(`o módulo não exporta a função «${meta.handler}»`);
  const ctx = {
    call: meta.call,
    quil: q,
    progress(fraction, text) {
      const f = Number(fraction);
      bridge('tool.progress', { fraction: Number.isFinite(f) ? Math.min(1, Math.max(0, f)) : 0, text: text == null ? '' : String(text).slice(0, 200) });
    },
    file: makeFile,
    ocr(source, opts = {}) {
      const p = { lang: opts.lang || 'por', psm: opts.psm, words: !!opts.words };
      if (/^nxh_[0-9a-f]+$/.test(String(source))) p.handle = String(source);
      else p.path = String(source);
      return bridge('ocr.recognize', p)[0];
    },
    invoke(tool, nested, opts = {}) {
      return bridge('nexus.invoke', { tool: String(tool), input: nested == null ? {} : nested, provider: opts.provider, files: opts.files, timeoutMs: opts.timeoutMs })[0];
    },
  };
  const out = await fn(input, ctx);
  bridge('tool.result', {}, Buffer.from(JSON.stringify(out === undefined ? null : out), 'utf8'));
}

main().catch(report);
