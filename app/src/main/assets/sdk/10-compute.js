  // ============================================================ computação: shell isolado, Termux (Linux)

  function shellQuote(s) { return "'" + String(s).replace(/'/g, "'\\''") + "'"; }

  function randomToken(n) {
    var b = new Uint8Array(n || 18);
    crypto.getRandomValues(b);
    return Array.prototype.map.call(b, function (x) { return ('0' + x.toString(16)).slice(-2); }).join('');
  }

  /** Acrescenta stdin (texto ou binário) aos parâmetros. */
  function withInput(params, input, textKey, b64Key) {
    if (input === undefined || input === null) return Promise.resolve(params);
    if (typeof input === 'string') { params[textKey] = input; return Promise.resolve(params); }
    return toBytes(input).then(function (u8) { params[b64Key] = bytesToB64(u8); return params; });
  }

  function failIfError(r, what) {
    if (!r.ok) {
      var e = QuilError('exit_nonzero', (what || 'Comando') + ' terminou com código ' + r.exitCode + (r.stderr ? ': ' + String(r.stderr).slice(-600) : ''));
      e.result = r;
      throw e;
    }
    return r;
  }

  function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

  // ------------------------------------------------------------------ shell isolado (shell.sandbox)

  ext.shell = {
    /** Quil.shell.exec('ls /system/bin | head', {stdin, timeout, binary}) -> {ok, exitCode, stdout, stderr, timedOut, truncated} */
    exec: function (command, o) {
      o = o || {};
      var p = { command: String(command), timeout: o.timeout, binary: !!o.binary };
      return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (p2) { return call('shell.exec', p2); }).then(function (r) {
        if (o.binary) {
          r.stdout = b64ToBytes(r.stdoutB64 || ''); r.stderr = b64ToBytes(r.stderrB64 || '');
          delete r.stdoutB64; delete r.stderrB64;
        }
        return r;
      });
    },
    /**
     * Processo com saída em fluxo. proc.on('stdout'|'stderr', texto), proc.on('exit', info), proc.write(dados),
     * proc.end() (fecha o stdin), proc.kill(), proc.done -> Promise<info>.
     */
    spawn: function (command, o) {
      o = o || {};
      var p = { command: String(command), timeout: o.timeout, eof: !!o.eof };
      return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (p2) { return call('shell.spawn', p2); }).then(function (r) {
        var sid = r.sid;
        var proc = new Emitter();
        proc.sid = sid;
        var decoders = { 1: new TextDecoder(), 2: new TextDecoder() };
        proc.write = function (data) { return withInput({ sid: sid }, data, 'text', 'b64').then(function (q) { return call('shell.write', q); }); };
        proc.end = function () { return call('shell.write', { sid: sid, eof: true }); };
        proc.kill = function () { return call('stream.close', { sid: sid }); };
        proc.done = new Promise(function (resolve) {
          listen(sid, function (ev, d) {
            if (ev === 'shell.out') {
              var bytes = b64ToBytes(d.b64);
              var name = d.stream === 2 ? 'stderr' : 'stdout';
              proc.emit(name, o.binary ? bytes : decoders[d.stream].decode(bytes, { stream: true }));
            } else if (ev === 'shell.exit') {
              unlisten(sid); proc.exit = d; proc.emit('exit', d); resolve(d);
            } else if (ev === 'stream.revoked') {
              proc.emit('revoked', d);
            }
          });
        });
        return proc;
      });
    },
    /** Programas disponíveis no shell isolado. */
    commands: function () {
      return ext.shell.exec('ls /system/bin', { timeout: 10000 }).then(function (r) { return r.stdout.split(/\s+/).filter(Boolean); });
    }
  };

  // ------------------------------------------------------------------ WebAssembly e JavaScript isolados

  function isolateInput(x) {
    if (x && typeof x === 'object' && typeof x.path === 'string') return Promise.resolve({ path: x.path, scope: x.scope });
    return toBytes(x).then(function (b) { return { b64: bytesToB64(b) }; });
  }

  ext.wasm = {
    status: function () { return call('wasm.status'); },
    /**
     * Executa um módulo (bytes ou {path}) num processo isolado, com WASI: o: {args, env, stdin, files:{nome: dados},
     * fn, fnArgs, timeout, memoryMb} -> {exitCode, result, stdout, stderr, files:{nome: Uint8Array}, ms}.
     * Módulos maiores que ~3 MB: passe {path}.
     */
    run: function (module, o) {
      o = o || {};
      var names = Object.keys(o.files || {});
      return Promise.all([isolateInput(module), Promise.all(names.map(function (n) { return isolateInput(o.files[n]); })),
        o.stdin === undefined ? null : isolateInput(o.stdin)]).then(function (r) {
        var files = {};
        names.forEach(function (n, i) { files[n] = r[1][i]; });
        return call('wasm.run', {
          module: r[0], files: files, stdin: r[2], args: o.args, env: o.env, fn: o.fn, fnArgs: o.fnArgs, timeout: o.timeout, memoryMb: o.memoryMb
        });
      }).then(function (r) {
        var out = {};
        Object.keys(r.files || {}).forEach(function (n) { out[n] = b64ToBytes(r.files[n]); });
        r.files = out;
        return r;
      });
    },
    /** Código JavaScript (corpo de função com `input` e `return`) num processo isolado, sem DOM nem rede. */
    script: function (code, input, o) {
      o = o || {};
      return call('wasm.script', { code: String(code), input: input === undefined ? null : input, timeout: o.timeout, memoryMb: o.memoryMb });
    }
  };

  // ------------------------------------------------------------------ modelos de IA no aparelho (ONNX, processo isolado)

  var TENSORS = {
    float32: Float32Array, float64: Float64Array, int8: Int8Array, uint8: Uint8Array, int16: Int16Array, int32: Int32Array,
    int64: typeof BigInt64Array === 'function' ? BigInt64Array : null, bool: Uint8Array
  };
  function tensorType(data, type) {
    if (type) return type;
    var found = Object.keys(TENSORS).filter(function (k) { return TENSORS[k] && data instanceof TENSORS[k]; })[0];
    if (!found) throw QuilError('bad_args', 'Informe type ou passe um TypedArray');
    return found === 'bool' ? 'uint8' : found;
  }

  var runTimings = typeof WeakMap === 'function' ? new WeakMap() : null;

  ext.models = {
    /** Modelos .onnx na pasta privada. */
    list: function () { return call('models.list').then(function (r) { return r.models; }); },
    /**
     * Tempos de uma execução: {ms, runMs} do objeto devolvido por run() (ms inclui a ponte; runMs, só a inferência no ONNX Runtime),
     * ou null se o objeto não veio de run(). Não colide com nenhuma saída do modelo, nem com uma chamada "_meta". (Quil 4.10.0)
     */
    timing: function (outputs) {
      var t = runTimings && outputs && typeof outputs === 'object' ? runTimings.get(outputs) : null;
      return t ? { ms: t.ms, runMs: t.runMs } : null;
    },
    /**
     * Mede o modelo em cada caminho deste aparelho (CPU de referência, XNNPACK e, com a permissão accelerator, NPU/DSP/GPU pelo NNAPI) ->
     * {best, why, paths: [{path, states: {requested, available, loaded, executed, fallback}, medianMs, p95Ms, firstRunMs, loadMs, memory, error,
     * withinTolerance, operators, thermal}]}. Depois disso, load com accelerator 'auto' usa o que ganhou. o.inputs: como os feeds de run() (sem
     * eles, o Quil inventa entradas do formato declarado); o.dims: {entrada: n} para dimensões livres; o.runs (20), o.tolerance (0.01), o.threads,
     * o.npu: true pede a permissão. (Quil 4.13.0)
     */
    qualify: function (path, o) {
      o = o || {};
      var feeds = o.inputs && Object.keys(o.inputs).map(function (name) {
        var f = o.inputs[name], type = tensorType(f.data, f.type), view = TENSORS[type] && !(f.data instanceof TENSORS[type]) ? TENSORS[type].from(f.data) : f.data;
        return { name: name, type: type, dims: f.dims, b64: bytesToB64(new Uint8Array(view.buffer, view.byteOffset, view.byteLength)) };
      });
      return call('models.qualify', { path: path, scope: o.scope, inputs: feeds || undefined, dims: o.dims, runs: o.runs, tolerance: o.tolerance, threads: o.threads, npu: o.npu });
    },
    /**
     * Carrega um .onnx -> {inputs, outputs, accelerator, run(feeds, o), report(), close()}. feeds: {nome: {data: TypedArray, dims, type}}.
     * Saídas: {nome: {data: TypedArray, dims, type}} (acima de 8 MB use o.outputDir: grava {path}).
     * o.accelerator: 'cpu' (padrão, isolado) | 'xnnpack' (CPU otimizada, isolado) | 'nnapi' (NPU/DSP/GPU pelo Android; exige a
     * permissão accelerator e roda SEM isolamento; o.npuOnly exclui a CPU de referência, o.fp16, o.nchw) | 'auto' (nunca
     * pergunta: NNAPI só com a permissão já em Permitir e um dispositivo provado; senão xnnpack; senão cpu).
     * O resultado diz o provedor EFETIVO (accelerator.effective) e os recuos (accelerator.fallbacks).
     */
    load: function (path, o) {
      o = o || {};
      return call('models.load', { path: path, scope: o.scope, timeout: o.timeout, accelerator: o.accelerator, npuOnly: o.npuOnly, fp16: o.fp16, nchw: o.nchw, threads: o.threads }).then(function (info) {
        return {
          sid: info.sid, inputs: info.inputs, outputs: info.outputs, accelerator: info.accelerator,
          /** Em que provedor cada nó rodou (perfil do ONNX Runtime). Rode o modelo antes. Só o 'nnapi' mede; o isolado diz por quê. */
          report: function (r) { return call('models.report', { sid: info.sid, timeout: (r || {}).timeout }); },
          run: function (feeds, r) {
            r = r || {};
            var list = Object.keys(feeds || {}).map(function (name) {
              var f = feeds[name];
              if (f.path) return { name: name, type: f.type, dims: f.dims, path: f.path };
              var type = tensorType(f.data, f.type);
              var view = TENSORS[type] && !(f.data instanceof TENSORS[type]) ? TENSORS[type].from(f.data) : f.data;
              return { name: name, type: type, dims: f.dims, b64: bytesToB64(new Uint8Array(view.buffer, view.byteOffset, view.byteLength)) };
            });
            return call('models.run', { sid: info.sid, inputs: list, outputDir: r.outputDir, timeout: r.timeout }).then(function (res) {
              var out = {};
              res.outputs.forEach(function (t) {
                var item = { dims: t.dims, type: t.type };
                if (t.path) item.path = t.path;
                else {
                  var bytes = b64ToBytes(t.b64), C = TENSORS[t.type] || Uint8Array;
                  item.data = new C(bytes.buffer, 0, bytes.byteLength / C.BYTES_PER_ELEMENT);
                }
                // defineProperty: um tensor chamado "__proto__" (ou qualquer nome) vira saída comum, nunca troca o protótipo
                Object.defineProperty(out, t.name, { value: item, enumerable: true, writable: true, configurable: true });
              });
              // V5 R1: os tempos NÃO dividem o objeto com as saídas do modelo (um tensor "_meta" era sobrescrito). Leia-os com
              // Quil.models.timing(saida). Por compatibilidade, `saida._meta` (não enumerável) segue trazendo os tempos, mas só
              // quando o modelo NÃO tem uma saída com esse nome: a saída do modelo sempre vence.
              var timing = { ms: res.ms, runMs: res.runMs };
              if (runTimings) runTimings.set(out, timing);
              if (!Object.prototype.hasOwnProperty.call(out, '_meta')) Object.defineProperty(out, '_meta', { value: timing, enumerable: false });
              return out;
            });
          },
          close: function () { return closeStream(info.sid); }
        };
      });
    }
  };

  // ------------------------------------------------------------------ runtimes embutidos (declare em "runtimes")

  var runtimeLoads = {};
  function loadScript(url) {
    return new Promise(function (resolve, reject) {
      var s = document.createElement('script');
      s.src = url;
      s.onload = function () { resolve(); };
      s.onerror = function () { reject(QuilError('runtime_error', 'Não foi possível carregar ' + url)); };
      (document.head || document.documentElement).appendChild(s);
    });
  }
  function runtime(name) {
    if (!runtimeLoads[name]) {
      runtimeLoads[name] = call('runtimes.list').then(function (r) {
        var info = r.runtimes.filter(function (x) { return x.name === name; })[0];
        if (!info || !info.declared) throw QuilError('runtime_not_declared', 'Declare "' + name + '" em "runtimes" no manifesto');
        return loadScript(info.url + info.entry).then(function () { return info; });
      }).catch(function (e) { delete runtimeLoads[name]; throw e; });
    }
    return runtimeLoads[name];
  }

  ext.runtimes = { list: function () { return call('runtimes.list').then(function (r) { return r.runtimes; }); } };

  var pythonPage = null;
  ext.pyodide = {
    /** Python (Pyodide embutido, offline, sem Termux). o: opções do loadPyodide (stdout, stderr...). */
    load: function (o) {
      if (!pythonPage) {
        pythonPage = runtime('pyodide').then(function (info) {
          return window.loadPyodide(Object.assign({ indexURL: info.url }, o));
        }).catch(function (e) { pythonPage = null; throw e; });
      }
      return pythonPage;
    },
    /** Executa o código com INPUT (do JavaScript) e devolve o valor da última expressão. */
    run: function (code, input) {
      return ext.pyodide.load().then(function (p) {
        var globals = p.globals.get('dict')();
        globals.set('INPUT_JSON', JSON.stringify(input === undefined ? null : input));
        return p.runPythonAsync('import json\nINPUT = json.loads(INPUT_JSON)\n', { globals: globals })
          .then(function () { return p.runPythonAsync(String(code), { globals: globals }); })
          .then(function (r) {
            var v = r && typeof r.toJs === 'function' ? r.toJs({ dict_converter: Object.fromEntries }) : r;
            if (r && typeof r.destroy === 'function') r.destroy();
            globals.destroy();
            return v;
          }, function (e) {
            globals.destroy();
            throw QuilError('script_error', String((e && e.message) || e).slice(-2000));
          });
      });
    }
  };

  ext.ts = {
    load: function () { return runtime('typescript').then(function () { return window.ts; }); },
    /** TypeScript -> JavaScript (sem checar tipos entre arquivos) -> {js, diagnostics}. */
    transpile: function (code, o) {
      return ext.ts.load().then(function (ts) {
        var r = ts.transpileModule(String(code), {
          compilerOptions: Object.assign({ target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.ESNext }, o && o.compilerOptions),
          reportDiagnostics: true,
          fileName: o && o.fileName
        });
        return {
          js: r.outputText,
          diagnostics: (r.diagnostics || []).map(function (d) { return ts.flattenDiagnosticMessageText(d.messageText, '\n'); })
        };
      });
    }
  };

  // ------------------------------------------------------------------ Termux (permissão termux)
  // V5: o app Termux não é usado nem procurado. Quil.termux leva aos motores do próprio Quil (Quil Native Linux Engine):
  // 'internal' = Linux nativo (o Linux do Quil: Alpine e repositório próprio, na identidade do Quil, só com o Modo de código
  // confiável ligado pelo usuário em Ajustes) ou 'linux' = máquina virtual isolada. Nos dois, `pkg` e os caminhos do Termux valem.

  var termuxPresence = null;
  function termuxStatus() {
    return termuxPresence || (termuxPresence = call('termux.status').then(null, function (e) { termuxPresence = null; throw e; }));
  }
  // Onde roda: 'internal' (Linux nativo; exige o Modo de código confiável) ou 'linux' (máquina virtual). Sem pedido: o
  // nativo se o usuário ligou o modo de código confiável; senão a máquina virtual. 'external' (versões antigas) = sem pedido.
  var TERMUX_BACKENDS = ['auto', 'external', 'internal', 'linux'];
  function termuxBackend(requested) {
    if (requested && TERMUX_BACKENDS.indexOf(requested) < 0) return Promise.reject(QuilError('bad_args', "backend: 'auto', 'internal' ou 'linux'"));
    if (requested === 'linux' || requested === 'internal') return Promise.resolve(requested);
    return termuxStatus().then(function (r) { return r.backend === 'internal' ? 'internal' : 'linux'; });
  }

  // dentro da máquina: os caminhos do Termux apontam para os do Alpine, e `pkg` vira `apk`
  var COMPAT_SCRIPT = [
    'set -e',
    'mkdir -p /data/data/com.termux/files /usr/local/bin',
    '[ -e /data/data/com.termux/files/home ] || ln -s /root /data/data/com.termux/files/home',
    '[ -e /data/data/com.termux/files/usr ] || ln -s /usr /data/data/com.termux/files/usr',
    "cat > /usr/local/bin/pkg <<'FIM'",
    '#!/bin/sh',
    '# compatibilidade com o Termux (Quil): pkg -> apk',
    'c="$1"; [ $# -gt 0 ] && shift',
    'n=""',
    'for a in "$@"; do case "$a" in',
    '  -y|--yes|--) ;;',
    '  python) n="$n python3" ;; golang) n="$n go" ;; nodejs|nodejs-lts) n="$n nodejs npm" ;; tesseract) n="$n tesseract-ocr" ;;',
    '  build-essential) n="$n build-base" ;; *) n="$n $a" ;;',
    'esac; done',
    'indice() { ls /var/cache/apk/APKINDEX.* >/dev/null 2>&1 || apk update --no-progress; }',
    'case "$c" in',
    '  install|in|add) indice && exec apk add --no-progress $n ;;',
    '  uninstall|remove|rm) exec apk del --no-progress $n ;;',
    '  update|up) exec apk update --no-progress ;;',
    '  upgrade) apk update --no-progress && exec apk upgrade --no-progress ;;',
    '  search) indice && exec apk search -v $n ;;',
    '  list-installed) exec apk info -v ;;',
    '  *) echo "pkg (compatibilidade do Quil): comando sem equivalente: $c" >&2; exit 2 ;;',
    'esac',
    'FIM',
    'chmod 755 /usr/local/bin/pkg'
  ].join('\n');

  var compat = null;
  function compatPrepare() {
    return vmLinux.start().then(function (boot) {
      if (compat && compat.boot === boot) return compat.ready;
      var ready = vmLinux.run('/bin/sh', ['-c', COMPAT_SCRIPT], { timeout: 60000 }).then(function (r) { failIfError(r, 'compatibilidade com o Termux'); });
      compat = { boot: boot, ready: ready };
      ready.catch(function () { compat = null; });
      return ready;
    });
  }
  function compatRun(command, args, o) {
    command = String(command).replace(/^(?:\/data\/data\/com\.termux\/files\/usr|\$PREFIX)\/bin\//, '');
    return compatPrepare().then(function () {
      return vmLinux.run(command, args, Object.assign({}, o, { env: Object.assign({ PREFIX: '/usr' }, o.env) }));
    });
  }

  /** Processo no Termux interno, no formato de Quil.linux.spawn (saídas em bytes; {pty, cols, rows} para terminal). */
  function internalSpawn(command, args, o) {
    if (args && !Array.isArray(args)) { o = args; args = []; }
    o = o || {};
    var p = {
      command: command === undefined || command === null ? '' : String(command), args: (args || []).map(String), cwd: o.cwd || o.dir,
      env: o.env, timeout: o.timeout, network: !!o.network, offline: !!o.offline, pty: !!o.pty, cols: o.cols, rows: o.rows, eof: !!o.eof, distro: o.distro, appFiles: !!o.appFiles, gpu: !!o.gpu, engine: o.engine
    };
    return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (q) { return call('termux.internal.spawn', q); }).then(function (r) {
      var sid = r.sid, proc = new Emitter(), t0 = Date.now(), resolve;
      proc.sid = sid; proc.pid = r.pid; proc.network = !!r.network; proc.backend = 'internal'; proc.gpu = !!r.gpu; if (r.gpuReason) proc.gpuReason = r.gpuReason;
      proc.done = new Promise(function (a) { resolve = a; });
      listen(sid, function (ev, d) {
        if (ev === 'termux.out') {
          var bytes = b64ToBytes(d.b64);
          proc.emit(d.stream === 2 ? 'stderr' : 'stdout', bytes); proc.emit('data', bytes);
        } else if (ev === 'termux.exit') {
          unlisten(sid);
          var res = { exitCode: d.exitCode, timedOut: !!d.timedOut, durationMs: Date.now() - t0 };
          proc.exit = res; resolve(res); proc.emit('exit', res);
        } else if (ev === 'stream.revoked') proc.emit('revoked', d);
      });
      proc.write = function (data) { return withInput({ sid: sid }, data, 'text', 'b64').then(function (q) { return call('termux.internal.write', q); }); };
      proc.end = function () { return call('termux.internal.write', { sid: sid, eof: true }); };
      /** kill() = SIGKILL no grupo; kill('SIGINT' | 'SIGTERM' | 'SIGHUP' | número) manda o sinal. */
      proc.kill = function (signal) {
        var sig = typeof signal === 'number' ? signal : ({ SIGHUP: 1, SIGINT: 2, SIGQUIT: 3, SIGKILL: 9, SIGTERM: 15 }[signal] || 9);
        return sig === 9 ? call('stream.close', { sid: sid }) : call('termux.internal.signal', { sid: sid, signal: sig });
      };
      proc.resize = function (cols, rows) { return call('termux.internal.resize', { sid: sid, cols: cols, rows: rows }); };
      if (o.signal) {
        if (o.signal.aborted) setTimeout(function () { proc.kill(); }, 0);
        else o.signal.addEventListener('abort', function () { proc.kill(); }, { once: true });
      }
      return proc;
    });
  }

  var termux = {
    /**
     * {installed:false, externalApp:'not_used', trustedMode, backend: 'internal'|'linux', quilPermission,
     * internal: {available, installed, consent, trustedMode, everyRun, ...}, fallback} — não precisa de permissão.
     */
    status: function () {
      return call('termux.status').then(function (r) {
        r.fallback = r.backend === 'internal' ? 'internal' : 'quil';
        return r;
      });
    },
    /** {trustedMode, fallback, steps[]}: o que falta para o motor do Quil (não há app externo para configurar). */
    setup: function () { return call('termux.setup'); },
    /** Sempre false: não há app externo para abrir (use Quil.linux.terminal). */
    open: function () { return Promise.resolve(false); },
    /** Qual motor um pedido usaria: 'internal' | 'linux'. */
    backend: function (requested) { return termuxBackend(requested); },
    /**
     * Executa um programa. Quil.termux.run('python', ['-c','print(1)'], {stdin, cwd, timeout, backend, env, network, binary})
     * -> {ok, exitCode, stdout, stderr, truncated, backend}. No Linux nativo cada saída é cortada em 16 MB.
     */
    run: function (command, args, o) {
      if (args && !Array.isArray(args)) { o = args; args = []; }
      o = o || {};
      return termuxBackend(o.backend).then(function (b) {
        if (b === 'linux') return compatRun(command, args || [], o);
        var p = { command: String(command), args: (args || []).map(String), cwd: o.cwd, timeout: o.timeout, backend: b };
        Object.assign(p, { env: o.env, network: !!o.network, offline: !!o.offline, binary: !!o.binary });
        return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (q) { return call('termux.run', q); }).then(function (r) {
          if (o.binary) {
            r.stdout = b64ToBytes(r.stdoutB64 || ''); r.stderr = b64ToBytes(r.stderrB64 || '');
            delete r.stdoutB64; delete r.stderrB64;
          }
          return r;
        });
      });
    },
    /** Testa a configuração: resolve {ready:true, backend} ou {ready:false, code, message}. */
    check: function (o) {
      return termux.run('echo', ['quil-ok'], Object.assign({ timeout: 60000 }, o)).then(
        function (r) { return { ready: r.stdout.indexOf('quil-ok') >= 0, backend: r.backend || 'termux' }; },
        function (e) { return { ready: false, code: e.code, message: e.message }; });
    },
    /**
     * Linux nativo do Quil (Quil Native Linux Engine): um Linux por app (Alpine), que se instala sem internet com shell completo,
     * compilador C e make; Python, Git e SSH também vêm no Quil e o resto baixa dos repositórios da Alpine.
     * Exige o Modo de código confiável (Ajustes, só o usuário liga), a permissão termux em Permitir e uma confirmação
     * na primeira vez (ou a cada execução, se o usuário pedir): roda com a identidade do Quil, sem isolamento.
     */
    internal: {
      /** {available, installed, environment: 'quil'|'termux', packages: 'apk'|'dpkg', libc, canMigrate, oldKept, prefix, home, ...} — sem permissão. */
      status: function () { return call('termux.internal.status'); },
      /** Prepara (confirmação + instalação sem internet, ~70 MB). Chamado sozinho no primeiro uso. */
      install: function () { return call('termux.internal.install', {}); },
      /** Apaga os pacotes ({home: true}: também a pasta pessoal). O usuário confirma. */
      reset: function (o) { return call('termux.internal.reset', { home: !!(o && o.home) }); },
      /**
       * Quem instalou o ambiente do Termux até a 4.12 continua nele até passar: copia os arquivos, confere um por um, reinstala os
       * pacotes e refaz os venvs. {dryRun: true} só testa. -> {ok, files, packages[], missing[], venvs[], rebuild[], activated}
       */
      migrate: function (o) { return call('termux.internal.migrate', { dryRun: !!(o && o.dryRun), network: !!(o && o.network) }); },
      /** Volta ao ambiente antigo (que ficou inteiro). */
      rollback: function () { return call('termux.internal.rollback', {}); },
      /** Apaga o ambiente antigo depois da passagem -> {freedBytes}. */
      forgetOld: function () { return call('termux.internal.forgetOld', {}); },
      /** {usrBytes, homeBytes, cacheBytes} */
      usage: function () { return call('termux.internal.usage'); },
      spawn: function (command, args, o) { return internalSpawn(command, args, o); },
      /** Processos deste app no Termux interno: [{id, label, pid, startedAt, network, service}]. */
      processes: function () { return call('termux.internal.processes').then(function (r) { return r.processes; }); }
    }
  };
  ext.termux = termux;

  // ------------------------------------------------------------------ qual Linux o app usa
  // Declarou "linux": a máquina virtual. Declarou só "termux": o Linux nativo se o usuário ligou o Modo de código
  // confiável; senão a máquina virtual com os caminhos do Termux. Nenhum: a máquina virtual.
  // packages: quem instala os pacotes do sistema ('apk', ou 'dpkg' em quem ainda usa o ambiente do Termux de antes da 4.13).

  var engineInfo = null;
  function linuxChoice() {
    return engineInfo || (engineInfo = call('linux.info').then(function (r) { return { backend: r.backend, termuxCompat: !!r.termuxCompat, packages: r.packages || 'apk' }; },
      function (e) { engineInfo = null; throw e; }));
  }
  function engine() { return linuxChoice().then(function (c) { return c.backend; }); }
  function runLinux(command, args, o) {
    if (args && !Array.isArray(args)) { o = args; args = []; }
    return linuxChoice().then(function (c) {
      if (c.backend === 'termux-internal') return termux.run(command, args, Object.assign({}, o, { backend: (o && o.backend) || 'internal' }));
      // app antigo (só "termux") num aparelho sem Termux: caminhos do Termux e `pkg` preparados antes de rodar
      return c.termuxCompat ? compatRun(command, args || [], o || {}) : vmLinux.run(command, args, o);
    });
  }
  function onlyOn(wanted, what) {
    return engine().then(function (e) {
      if (e !== wanted) throw QuilError('unsupported', what + (wanted === 'quil' ? ' só existe na máquina virtual do Quil (permissão linux)' : ' só existe no Linux nativo (Modo de código confiável)'));
    });
  }

  var appIdPromise = null;
  function myAppId() { return appIdPromise || (appIdPromise = call('app.info').then(function (i) { return i.id; })); }

  // ------------------------------------------------------------------ Linux (interno ou via Termux)

  var linux = {
    engine: engine,
    /** {backend, engine, distro, arch, diskBytes, memoryMb, state, info} — não precisa de permissão. */
    status: function () { return call('linux.info').then(function (r) { return Object.assign(r, vmLinux.state()); }); },
    /** Liga a máquina (pede a permissão linux). o: {memoryMb, network (padrão true), persist (padrão true)}. */
    start: function (o) { return onlyOn('quil', 'Ligar a máquina').then(function () { return vmLinux.start(o); }); },
    stop: function () { return vmLinux.stop(); },
    /** Apaga o disco do sistema (e, com {data: true}, também /root). */
    reset: function (o) { return onlyOn('quil', 'Apagar o disco').then(function () { return vmLinux.reset(o); }); },
    /** Processo com saída em fluxo, entrada e cancelamento (Linux interno ou Termux interno). */
    spawn: function (command, args, o) {
      return engine().then(function (e) {
        if (e === 'termux-internal') return internalSpawn(command, args, o);
        if (e !== 'quil') throw QuilError('unsupported', 'Processo em fluxo só no Linux interno e no Termux interno (no app Termux use services)');
        return vmLinux.spawn(command, args, o);
      });
    },
    /** Pedido HTTP a um servidor rodando dentro do Linux. */
    http: function (port, o) { return onlyOn('quil', 'HTTP para dentro do Linux').then(function () { return vmLinux.http(port, o); }); },
    stats: function () { return onlyOn('quil', 'Estatísticas').then(function () { return vmLinux.stats(); }); },
    /**
     * Abre uma porta no aparelho (network.server) que leva ao servidor 127.0.0.1:vmPort de dentro do Linux, para o
     * navegador ou outros aparelhos da rede. o: {port (0 = o Quil escolhe), lanOnly (padrão true)}
     * -> {port, urls, vmPort, connections(), close(), on('connection'|'close')}.
     */
    expose: function (vmPort, o) { return onlyOn('quil', 'Publicar porta do Linux').then(function () { return vmLinux.expose(vmPort, o); }); },
    on: function (name, fn) { vmLinux.on(name, fn); return linux; },
    off: function (name, fn) { vmLinux.off(name, fn); return linux; },
    /** Console da máquina (mensagens de inicialização e shell na porta serial). */
    console: {
      on: function (fn) { vmLinux.on('console', fn); },
      off: function (fn) { vmLinux.off('console', fn); },
      send: function (data) { return vmLinux.sendConsole(data); }
    },
    /** Script bash. Os valores de o.args chegam como $1, $2... (sem risco de injeção). */
    exec: function (script, o) {
      o = o || {};
      return runLinux('bash', ['-c', String(script), 'quil'].concat((o.args || []).map(String)), o);
    },
    run: runLinux,
    /** {python: '/data/.../python', git: null, ...} */
    which: function (names) {
      names = [].concat(names);
      return linux.exec('for c in "$@"; do command -v "$c" || echo -; done', { args: names, timeout: 20000 }).then(function (r) {
        var lines = r.stdout.trim().split('\n'), out = {};
        names.forEach(function (n, i) { out[n] = lines[i] && lines[i] !== '-' ? lines[i] : null; });
        return out;
      });
    },
    /** Pasta de trabalho do app: ~/quil/<id> (criada se faltar). */
    workspace: function (sub) {
      return myAppId().then(function (id) {
        return linux.exec('d="$HOME/quil/$1/$2"; mkdir -p "$d" && cd "$d" && pwd', { args: [id, sub || ''] });
      }).then(function (r) { return failIfError(r, 'workspace').stdout.trim(); });
    },
    /** Grava um arquivo no Linux. */
    writeFile: function (path, data) {
      return engine().then(function (e) {
        if (e === 'termux-internal') {
          return toBytes(data).then(function (u8) { return call('termux.internal.writeFile', { path: String(path), b64: bytesToB64(u8) }); })
            .then(function (r) { return { bytes: r.bytes }; });
        }
        return vmLinux.writeFile(path, data);
      });
    },
    /** Lê um arquivo do Linux (máx. o.maxBytes, padrão 8 MB) como Uint8Array. */
    readFile: function (path, o) {
      return engine().then(function (e) {
        if (e === 'termux-internal') {
          return call('termux.internal.readFile', { path: String(path), maxBytes: (o && o.maxBytes) || 8 * 1024 * 1024 }).then(function (r) { return b64ToBytes(r.b64); });
        }
        return vmLinux.readFile(path, o);
      });
    },
    /** Serviços em segundo plano (nohup + pid; no Termux interno, processos próprios acompanhados pelo Quil). */
    services: {
      start: function (name, command, o) {
        return engine().then(function (e) {
          if (e !== 'termux-internal') return startShellService(name, command, o);
          return call('termux.internal.service.start', { name: String(name), command: String(command), cwd: o && o.cwd, env: o && o.env, network: !!(o && o.network) })
            .then(function (r) { return { name: r.name, state: r.state, pid: r.pid }; });
        });
      },
      status: function (name) {
        return engine().then(function (e) {
          if (e !== 'termux-internal') return shellServiceStatus(name);
          return call('termux.internal.service.status', { name: String(name) }).then(function (r) { return { name: r.name, running: r.running, pid: r.pid }; });
        });
      },
      logs: function (name, lines) {
        return engine().then(function (e) {
          if (e !== 'termux-internal') return shellServiceLogs(name, lines);
          return call('termux.internal.service.logs', { name: String(name), lines: lines || 200 }).then(function (r) { return r.text; });
        });
      },
      stop: function (name) {
        return engine().then(function (e) {
          if (e !== 'termux-internal') return shellServiceStop(name);
          return call('termux.internal.service.stop', { name: String(name) }).then(function () { return { name: name, stopped: true }; });
        });
      },
      list: function () {
        return engine().then(function (e) {
          if (e !== 'termux-internal') return shellServiceList();
          return call('termux.internal.service.list').then(function (r) { return r.services.map(function (s) { return { name: s.name, pid: s.pid }; }); });
        });
      }
    }
  };
  // Serviços na máquina virtual: nohup + arquivo de pid dentro do próprio Linux.
  function startShellService(name, command, o) {
        return serviceCall(name, 'D="$HOME/quil/$1/services"; mkdir -p "$D"; P="$D/$2.pid"\n' +
          'if [ -f "$P" ] && kill -0 "$(cat "$P")" 2>/dev/null; then echo "running $(cat "$P")"; exit 0; fi\n' +
          'set -m; nohup bash -c "$3" >"$D/$2.log" 2>&1 </dev/null & echo $! >"$P"; sleep 0.4\n' +
          'if kill -0 "$(cat "$P")" 2>/dev/null; then echo "started $(cat "$P")"; else echo "failed"; tail -n 40 "$D/$2.log" >&2; exit 1; fi',
          [String(command)], o).then(function (r) {
            failIfError(r, 'services.start');
            var m = r.stdout.trim().split(/\s+/);
            return { name: name, state: m[0], pid: +m[1] };
          });
  }
  function shellServiceStatus(name) {
        return serviceCall(name, 'P="$HOME/quil/$1/services/$2.pid"; if [ -f "$P" ] && kill -0 "$(cat "$P")" 2>/dev/null; then echo "$(cat "$P")"; else echo 0; fi')
          .then(function (r) { var pid = +failIfError(r).stdout.trim(); return { name: name, running: pid > 0, pid: pid || null }; });
  }
  function shellServiceLogs(name, lines) {
        return serviceCall(name, 'tail -n "$3" "$HOME/quil/$1/services/$2.log" 2>/dev/null || true', [lines || 200])
          .then(function (r) { return r.stdout; });
  }
  function shellServiceStop(name) {
        return serviceCall(name, 'P="$HOME/quil/$1/services/$2.pid"; [ -f "$P" ] || exit 0; p=$(cat "$P")\n' +
          'kill -TERM -- "-$p" 2>/dev/null || kill -TERM "$p" 2>/dev/null; sleep 0.5; kill -KILL -- "-$p" 2>/dev/null; rm -f "$P"; echo stopped')
          .then(function (r) { return { name: name, stopped: true }; });
  }
  function shellServiceList() {
        return myAppId().then(function (id) {
          return linux.exec('D="$HOME/quil/$1/services"; for P in "$D"/*.pid; do [ -f "$P" ] || continue; n=$(basename "$P" .pid); p=$(cat "$P"); if kill -0 "$p" 2>/dev/null; then echo "$n $p"; fi; done', { args: [id] });
        }).then(function (r) {
          return r.stdout.trim().split('\n').filter(Boolean).map(function (l) { var m = l.split(' '); return { name: m[0], pid: +m[1] }; });
        });
  }
  function serviceCall(name, script, extra, o) {
    if (!/^[A-Za-z0-9_-]{1,40}$/.test(String(name))) return Promise.reject(QuilError('bad_args', 'Nome de serviço: letras, números, _ e - (até 40)'));
    return myAppId().then(function (id) {
      return linux.exec(script, Object.assign({}, o, { args: [id, String(name)].concat(extra || []) }));
    });
  }
  ext.linux = linux;

  // ------------------------------------------------------------------ pacotes (pkg, pip, npm)

  function pk(action) {
    return function (packages, o) {
      o = o || {};
      var names = [].concat(packages || []);
      return engine().then(function (e) {
        if (e === 'quil') return vmPackages(action, o.manager || 'apk', names, o);
        return call('packages.' + action, {
          manager: o.manager || 'pkg', packages: names, timeout: o.timeout, ignoreScripts: !!o.ignoreScripts, offline: !!o.offline,
          backend: e === 'termux-internal' ? 'internal' : o.backend
        });
      });
    };
  }

  // nomes do Termux que no Alpine são outros (para apps antigos continuarem funcionando no Linux interno)
  var APK_NAMES = { python: ['python3'], golang: ['go'], openssh: ['openssh'], 'nodejs-lts': ['nodejs', 'npm'], nodejs: ['nodejs', 'npm'],
    clang: ['clang', 'lld', 'musl-dev', 'gcc'], 'build-essential': ['build-base'], tesseract: ['tesseract-ocr'] };
  var PACKAGE_NAME = /^[A-Za-z0-9@_][A-Za-z0-9@._+\/=<>~^:\[\],-]{0,150}$/;

  function vmPackages(action, manager, names, o) {
    if (manager === 'pkg') manager = 'apk';
    if (['apk', 'pip', 'npm'].indexOf(manager) < 0) return Promise.reject(QuilError('bad_args', 'Gerenciador: apk, pip ou npm'));
    var bad = names.filter(function (n) { return !PACKAGE_NAME.test(String(n)); })[0];
    if (bad !== undefined) return Promise.reject(QuilError('bad_args', 'Nome de pacote inválido: ' + bad));
    if (!names.length && ['install', 'remove', 'search'].indexOf(action) >= 0) return Promise.reject(QuilError('bad_args', 'Informe os pacotes'));
    var options = { timeout: o.timeout || (action === 'list' || action === 'search' ? 180000 : 1200000), onStdout: o.onStdout, onStderr: o.onStderr, signal: o.signal };
    var index = 'ls /var/cache/apk/APKINDEX.* >/dev/null 2>&1 || apk update --no-progress >&2 || exit 1\n';
    return myAppId().then(function (id) {
      var script, args = names.map(String);
      if (manager === 'apk') {
        if (action === 'install') {
          args = [].concat.apply([], args.map(function (n) { return APK_NAMES[n] || [n]; }));
          script = index + 'exec apk add --no-progress -- "$@"';
        } else if (action === 'remove') script = 'exec apk del --no-progress -- "$@"';
        else if (action === 'update') script = names.length ? 'apk update --no-progress && exec apk add --no-progress -u -- "$@"' : 'apk update --no-progress && exec apk upgrade --no-progress';
        else if (action === 'search') script = index + 'exec apk search -v -- "$@"';
        else script = 'exec apk info -v';
      } else if (manager === 'pip') {
        var venv = 'V="$HOME/quil/$1/venv"; shift\n[ -x "$V/bin/pip" ] || python3 -m venv "$V" || { rm -rf "$V"; echo "instale o pip: Quil.packages.install([\'py3-pip\'])" >&2; exit 1; }\n';
        var verbs = { install: 'install "$@"', update: 'install --upgrade "$@"', remove: 'uninstall -y "$@"', list: 'list --format=json' };
        if (!verbs[action]) throw QuilError('bad_args', 'pip não tem ' + action);
        script = venv + 'exec "$V/bin/pip" --disable-pip-version-check ' + verbs[action];
        args = [id].concat(args);
      } else {
        var dir = 'command -v npm >/dev/null || { echo "instale o Node: Quil.packages.install([\'nodejs\'])" >&2; exit 127; }\nD="$HOME/quil/$1/node"; shift\nmkdir -p "$D"\n';
        var flags = '--prefix "$D" --no-fund --no-audit' + (o.ignoreScripts ? ' --ignore-scripts' : '');
        var npm = { install: 'install ' + flags + ' "$@"', update: 'update ' + flags + ' "$@"', remove: 'uninstall ' + flags + ' "$@"', list: 'ls --prefix "$D" --json --depth=0', search: 'search --json "$@"' };
        script = dir + 'exec npm ' + npm[action];
        args = [id].concat(args);
      }
      return vmLinux.run('bash', ['-c', script, 'quil'].concat(args), options);
    });
  }

  ext.packages = {
    install: pk('install'), remove: pk('remove'), update: pk('update'), search: pk('search'),
    list: function (o) { return pk('list')([], o); },
    /** O que está instalado no Linux do app, com versões -> {format, packages:[{name, version}]}. */
    lock: function () {
      return linuxChoice().then(function (c) {
        if (c.packages !== 'apk') throw QuilError('unsupported', 'Lockfile: só no Linux do Quil (passe com Quil.termux.internal.migrate())');
        return runLinux('apk', ['info', '-v']);
      }).then(function (r) {
        failIfError(r, 'lock');
        var packages = r.stdout.split('\n').map(function (l) { var m = /^(.+)-([0-9][^-]*-r[0-9]+)$/.exec(l.trim()); return m && { name: m[1], version: m[2] }; }).filter(Boolean);
        packages.sort(function (a, b) { return a.name < b.name ? -1 : 1; });
        return { format: 'quil-apk-lock/1', packages: packages };
      });
    },
    /** Reinstala as versões de um lockfile (o repositório precisa ainda ter cada versão). */
    restore: function (lock, o) {
      if (!lock || lock.format !== 'quil-apk-lock/1' || !Array.isArray(lock.packages)) return Promise.reject(QuilError('bad_args', 'Lockfile inválido'));
      return pk('install')(lock.packages.map(function (p) { return p.name + '=' + p.version; }), o);
    }
  };

  // ------------------------------------------------------------------ Python

  /** Roda código ou arquivo com o Python do app (venv em ~/quil/<id>/venv, se existir; senão o do Termux). */
  function pyExec(kind, target, o) {
    o = o || {};
    return myAppId().then(function (id) {
      var pick = 'V="$HOME/quil/$1/venv/bin/python"; [ -x "$V" ] || V=python; shift\n';
      var run = kind === 'code' ? 'exec "$V" -u -c "$@"' : 'exec "$V" -u "$@"';
      return linux.exec(pick + run, Object.assign({}, o, { args: [id, target].concat(o.args || []), timeout: o.timeout || 60000 }));
    });
  }
  // Motor: 'native' (CPython isolado no processador do aparelho), 'linux' (Python do Linux interno ou do Termux) ou
  // 'auto' (o nativo se existir). Sem engine: apps que declaram linux/termux seguem no Linux; os outros, nativo.
  var pyInfo = null;
  function pyNativeInfo() {
    return pyInfo ? Promise.resolve(pyInfo) : call('python.native.info').then(function (i) { pyInfo = i; return i; });
  }
  function pyEngine(o) {
    var asked = o && o.engine;
    if (asked && asked !== 'native' && asked !== 'linux' && asked !== 'auto') return Promise.reject(QuilError('bad_args', "engine: 'native', 'linux' ou 'auto'"));
    if (asked === 'linux') return Promise.resolve('linux');
    return pyNativeInfo().then(function (i) {
      var engine = asked === 'auto' ? (i.available ? 'native' : 'linux') : (asked || i.defaultEngine);
      if (engine === 'native' && !i.available) throw QuilError('unsupported', i.reason || 'Python nativo indisponível neste aparelho');
      return engine;
    });
  }
  function pyNative(code, o) {
    o = o || {};
    var p = { code: String(code), args: o.args, timeout: o.timeout, binary: !!o.binary };
    return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (p2) { return call('python.native.exec', p2); }).then(function (r) {
      if (o.binary) { r.stdout = b64ToBytes(r.stdoutB64 || ''); r.stderr = b64ToBytes(r.stderrB64 || ''); delete r.stdoutB64; delete r.stderrB64; }
      return r;
    });
  }
  function pyOnlyLinux(o, what) {
    return o && (o.engine === 'native' || o.engine === 'auto') ? Promise.reject(QuilError('unsupported', what + ' só existe no motor linux (o nativo não instala pacotes)')) : null;
  }
  ext.python = {
    /** Quil.python.run('print(1+1)', {engine, args, stdin, timeout, cwd}) -> ExecResult com engine. */
    run: function (code, o) {
      code = String(code);
      return pyEngine(o).then(function (engine) {
        if (engine === 'native') return pyNative(code, o);
        var r = code.length < 40000 ? pyExec('code', code, o) : linux.workspace('tmp').then(function (dir) {
          var f = dir + '/' + randomToken(6) + '.py';
          return linux.writeFile(f, code).then(function () { return pyExec('file', f, o); });
        });
        return r.then(function (x) { x.engine = 'linux'; return x; });
      });
    },
    /** native: arquivo da pasta privada do app (Quil.fs); linux: caminho dentro do Linux. */
    runFile: function (path, o) {
      return pyEngine(o).then(function (engine) {
        if (engine === 'native') return window.Quil.fs.readText(String(path)).then(function (code) { return pyNative(code, o); });
        return pyExec('file', String(path), o).then(function (x) { x.engine = 'linux'; return x; });
      });
    },
    /** Envia `input` como JSON em stdin e lê o JSON impresso na última linha. */
    call: function (code, input, o) {
      var prelude = 'import sys, json\nINPUT = json.loads(sys.stdin.read() or "null")\n';
      var opts = Object.assign({}, o, { stdin: JSON.stringify(input === undefined ? null : input) });
      return pyEngine(o).then(function (engine) {
        return engine === 'native' ? pyNative(prelude + code, opts) : pyExec('code', prelude + code, opts);
      }).then(function (r) {
        failIfError(r, 'python');
        if (r.truncated) throw QuilError('too_large', 'A resposta do Python passou do limite: grave em arquivo');
        var lines = r.stdout.trim().split('\n');
        return JSON.parse(lines[lines.length - 1]);
      });
    },
    /**
     * (4.3.0, só nativo) Programa com saída em fluxo: proc.on('stdout'|'stderr', texto), proc.on('exit', info),
     * proc.write(dados), proc.end(), proc.kill(), proc.done.
     */
    spawn: function (code, o) {
      o = o || {};
      return pyEngine(Object.assign({}, o, { engine: o.engine || 'native' })).then(function (engine) {
        if (engine !== 'native') throw QuilError('unsupported', 'spawn só no motor nativo; no Linux use Quil.linux.spawn');
        var p = { code: String(code), args: o.args, timeout: o.timeout, eof: !!o.eof };
        return withInput(p, o.stdin, 'stdin', 'stdinB64');
      }).then(function (p2) { return call('python.native.spawn', p2); }).then(function (r) {
        var sid = r.sid, proc = new Emitter(), decoders = { 1: new TextDecoder(), 2: new TextDecoder() };
        proc.sid = sid;
        proc.write = function (data) { return withInput({ sid: sid }, data, 'text', 'b64').then(function (q) { return call('python.native.write', q); }); };
        proc.end = function () { return call('python.native.write', { sid: sid, eof: true }); };
        proc.kill = function () { return call('stream.close', { sid: sid }); };
        proc.done = new Promise(function (resolve) {
          listen(sid, function (ev, d) {
            if (ev === 'python.out') {
              var bytes = b64ToBytes(d.b64);
              proc.emit(d.stream === 2 ? 'stderr' : 'stdout', o.binary ? bytes : decoders[d.stream].decode(bytes, { stream: true }));
            } else if (ev === 'python.exit') {
              unlisten(sid); proc.exit = d; proc.emit('exit', d); resolve(d);
            }
          });
        });
        return proc;
      });
    },
    /** (4.3.0) Motores disponíveis: {available, version, abi, translated, defaultEngine, reason} do nativo. */
    engines: function () { return pyNativeInfo().then(function (i) { return Object.assign({}, i); }); },
    install: function (pkgs, o) { return pyOnlyLinux(o, 'pip') || ext.packages.install(pkgs, Object.assign({}, o, { manager: 'pip' })); },
    uninstall: function (pkgs, o) { return pyOnlyLinux(o, 'pip') || ext.packages.remove(pkgs, { manager: 'pip' }); },
    list: function (o) { return pyOnlyLinux(o, 'pip') || ext.packages.list({ manager: 'pip' }).then(function (r) { failIfError(r, 'pip list'); return JSON.parse(r.stdout); }); },
    version: function (o) {
      return pyEngine(o).then(function (engine) {
        if (engine === 'native') return pyNativeInfo().then(function (i) { return i.version; });
        return pyExec('code', 'import platform; print(platform.python_version())').then(function (r) { return failIfError(r).stdout.trim(); });
      });
    }
  };

  // ------------------------------------------------------------------ Node.js / TypeScript

  function nodeExec(args, o) {
    o = o || {};
    return myAppId().then(function (id) {
      return linux.exec('export NODE_PATH="$HOME/quil/$1/node/node_modules"; shift; exec node "$@"',
        Object.assign({}, o, { args: [id].concat(args, o.args || []), timeout: o.timeout || 60000 }));
    });
  }
  // (4.4.0) Motor nativo: Node.js 26 LTS isolado no processador do aparelho (sem rede e sem disco próprios; a pasta
  // privada do app e HTTP passam por require('quil') e pelo fetch global). 'linux': o Node do Linux interno/Termux.
  var nodeInfo = null;
  function nodeNativeInfo() {
    return nodeInfo ? Promise.resolve(nodeInfo) : call('node.native.info').then(function (i) { nodeInfo = i; return i; });
  }
  function nodeEngine(o) {
    var asked = o && o.engine;
    if (asked && asked !== 'native' && asked !== 'linux' && asked !== 'auto') return Promise.reject(QuilError('bad_args', "engine: 'native', 'linux' ou 'auto'"));
    if (asked === 'linux') return Promise.resolve('linux');
    return nodeNativeInfo().then(function (i) {
      var engine = asked === 'auto' ? (i.available ? 'native' : 'linux') : (asked || i.defaultEngine);
      if (engine === 'native' && !i.available) throw QuilError('unsupported', i.reason || 'Node nativo indisponível neste aparelho');
      return engine;
    });
  }
  function nodeMode(o, ts) {
    var m = o && o.module ? 'module' : 'commonjs';
    return ts ? (m === 'module' ? 'module-typescript' : 'typescript') : m;
  }
  function nodeNative(code, o, ts) {
    o = o || {};
    var p = { code: String(code), args: o.args, timeout: o.timeout, binary: !!o.binary, mode: nodeMode(o, ts) };
    return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (p2) { return call('node.native.exec', p2); }).then(function (r) {
      if (o.binary) { r.stdout = b64ToBytes(r.stdoutB64 || ''); r.stderr = b64ToBytes(r.stderrB64 || ''); delete r.stdoutB64; delete r.stderrB64; }
      return r;
    });
  }
  function nodeOnlyLinux(o, what) {
    return o && (o.engine === 'native' || o.engine === 'auto') ? Promise.reject(QuilError('unsupported', what + ' só existe no motor linux (o nativo não instala pacotes npm)')) : null;
  }
  function tagLinux(p) { return p.then(function (x) { x.engine = 'linux'; return x; }); }
  function nodeLinuxTs(code, o) {
    return linux.workspace('tmp').then(function (dir) {
      var f = dir + '/' + randomToken(6) + '.ts';
      return linux.writeFile(f, String(code)).then(function () { return nodeExec(['--experimental-strip-types', f], o); });
    });
  }
  ext.node = {
    /** Código CommonJS (require). ES modules: {module:true}. o: {engine, args, stdin, timeout, binary} */
    run: function (code, o) {
      return nodeEngine(o).then(function (engine) {
        if (engine === 'native') return nodeNative(code, o, false);
        return tagLinux(nodeExec((o && o.module) ? ['--input-type=module', '-e', String(code)] : ['-e', String(code)], o));
      });
    },
    /** native: arquivo da pasta privada do app (Quil.fs; .ts vira TypeScript); linux: caminho dentro do Linux. */
    runFile: function (path, o) {
      return nodeEngine(o).then(function (engine) {
        if (engine !== 'native') return tagLinux(nodeExec([String(path)], o));
        var ts = /\.(ts|mts|cts)$/i.test(String(path));
        var opts = Object.assign({}, o, /\.mjs$|\.mts$/i.test(String(path)) ? { module: true } : {});
        return window.Quil.fs.readText(String(path)).then(function (code) { return nodeNative(code, opts, ts); });
      });
    },
    /** TypeScript sem compilar à parte (remoção de tipos do Node; enum/namespace não são aceitos). */
    runTypeScript: function (code, o) {
      return nodeEngine(o).then(function (engine) {
        return engine === 'native' ? nodeNative(code, o, true) : tagLinux(nodeLinuxTs(code, o));
      });
    },
    /** Envia `input` como JSON em stdin (INPUT) e lê o JSON impresso na última linha. */
    call: function (code, input, o) {
      var prelude = "const INPUT = JSON.parse(require('fs').readFileSync(0, 'utf8') || 'null');\n";
      var opts = Object.assign({}, o, { stdin: JSON.stringify(input === undefined ? null : input), module: false });
      return nodeEngine(o).then(function (engine) {
        return engine === 'native' ? nodeNative(prelude + code, opts, false) : nodeExec(['-e', prelude + code], opts);
      }).then(function (r) {
        failIfError(r, 'node');
        if (r.truncated) throw QuilError('too_large', 'A resposta do Node passou do limite: grave em arquivo');
        var lines = r.stdout.trim().split('\n');
        return JSON.parse(lines[lines.length - 1]);
      });
    },
    /** (só nativo) Programa com saída em fluxo: proc.on('stdout'|'stderr'|'exit'), proc.write, proc.end, proc.kill, proc.done. */
    spawn: function (code, o) {
      o = o || {};
      return nodeEngine(Object.assign({}, o, { engine: o.engine || 'native' })).then(function (engine) {
        if (engine !== 'native') throw QuilError('unsupported', 'spawn só no motor nativo; no Linux use Quil.linux.spawn');
        var p = { code: String(code), args: o.args, timeout: o.timeout, eof: !!o.eof, mode: nodeMode(o, !!o.typescript) };
        return withInput(p, o.stdin, 'stdin', 'stdinB64');
      }).then(function (p2) { return call('node.native.spawn', p2); }).then(function (r) {
        var sid = r.sid, proc = new Emitter(), decoders = { 1: new TextDecoder(), 2: new TextDecoder() };
        proc.sid = sid;
        proc.write = function (data) { return withInput({ sid: sid }, data, 'text', 'b64').then(function (q) { return call('node.native.write', q); }); };
        proc.end = function () { return call('node.native.write', { sid: sid, eof: true }); };
        proc.kill = function () { return call('stream.close', { sid: sid }); };
        proc.done = new Promise(function (resolve) {
          listen(sid, function (ev, d) {
            if (ev === 'node.out') {
              var bytes = b64ToBytes(d.b64);
              proc.emit(d.stream === 2 ? 'stderr' : 'stdout', o.binary ? bytes : decoders[d.stream].decode(bytes, { stream: true }));
            } else if (ev === 'node.exit') {
              unlisten(sid); proc.exit = d; proc.emit('exit', d); resolve(d);
            }
          });
        });
        return proc;
      });
    },
    /** Motor nativo: {available, version, abi, translated, defaultEngine, reason}. */
    engines: function () { return nodeNativeInfo().then(function (i) { return Object.assign({}, i); }); },
    install: function (pkgs, o) { return nodeOnlyLinux(o, 'npm') || ext.packages.install(pkgs, Object.assign({}, o, { manager: 'npm' })); },
    uninstall: function (pkgs, o) { return nodeOnlyLinux(o, 'npm') || ext.packages.remove(pkgs, { manager: 'npm' }); },
    list: function (o) { return nodeOnlyLinux(o, 'npm') || ext.packages.list({ manager: 'npm' }).then(function (r) { return JSON.parse(r.stdout || '{}'); }); },
    version: function (o) {
      return nodeEngine(o).then(function (engine) {
        if (engine === 'native') return nodeNativeInfo().then(function (i) { return 'v' + i.version; });
        return nodeExec(['-v']).then(function (r) { return failIfError(r).stdout.trim(); });
      });
    }
  };

  // ------------------------------------------------------------------ compiladores (Termux: clang, rust, golang, typescript, lld)

  function compile(spec, code, o) {
    o = o || {};
    return linux.workspace('build').then(function (dir) {
      var base = dir + '/' + randomToken(6);
      var src = base + spec.ext, out = base + (spec.outExt || '.bin');
      return linux.writeFile(src, String(code)).then(function () {
        var script = spec.script;
        return linux.exec(script, { args: [src, out].concat(o.flags || []), timeout: o.timeout || 300000 });
      }).then(function (b) {
        var result = { ok: b.ok, source: src, output: b.ok ? out : null, log: (b.stdout || '') + (b.stderr || '') };
        if (!b.ok || !o.run) return result;
        return linux.exec(spec.run || 'exec "$1" "${@:2}"', { args: [out].concat(o.args || []), stdin: o.stdin, timeout: o.runTimeout || 60000 })
          .then(function (r) { result.run = r; return result; });
      });
    });
  }
  ext.compiler = {
    c: function (code, o) { return compile({ ext: '.c', script: 'src="$1"; out="$2"; shift 2; cc=$(command -v clang || command -v gcc) || { echo "instale um compilador: Quil.packages.install([\'build-base\'])" >&2; exit 127; }; "$cc" -o "$out" "$@" "$src" -lm' }, code, o); },
    cpp: function (code, o) { return compile({ ext: '.cpp', script: 'src="$1"; out="$2"; shift 2; cc=$(command -v clang++ || command -v g++) || { echo "instale um compilador C++: Quil.packages.install([\'build-base\'])" >&2; exit 127; }; "$cc" -std=c++20 -o "$out" "$@" "$src"' }, code, o); },
    rust: function (code, o) { return compile({ ext: '.rs', script: 'src="$1"; out="$2"; shift 2; rustc -o "$out" "$@" "$src"' }, code, o); },
    go: function (code, o) { return compile({ ext: '.go', script: 'src="$1"; out="$2"; shift 2; go build -o "$out" "$@" "$src"' }, code, o); },
    typescript: function (code, o) {
      return compile({ ext: '.ts', outExt: '.js', script: 'src="$1"; out="$2"; shift 2; tsc --target ES2022 --outDir "$(dirname "$out")" "$@" "$src"', run: 'exec node "$1" "${@:2}"' }, code, o);
    },
    /** C -> WebAssembly puro (sem libc; exporte funções com __attribute__((visibility("default")))). Requer clang e lld. */
    wasm: function (code, o) {
      return compile({ ext: '.c', outExt: '.wasm', script: 'src="$1"; out="$2"; shift 2; clang --target=wasm32 -O2 -nostdlib -Wl,--no-entry -Wl,--export-dynamic "$@" -o "$out" "$src"', run: 'echo "use Quil.compiler.readOutput + WebAssembly.instantiate" >&2; exit 2' }, code, o);
    },
    readOutput: function (path) { return linux.readFile(path, { maxBytes: 32 * 1024 * 1024 }); }
  };

  // ------------------------------------------------------------------ Git

  // Tokens do Git ficam cifrados no cofre do app (Android Keystore) e chegam ao git só durante cada comando: nada é
  // gravado em arquivo do Linux (antes ia em texto puro para ~/.git-credentials).
  var GIT_SECRET = 'quil.git';
  // credential helper temporário: responde ao git com o token do host pedido, lido da variável do próprio comando
  var GIT_HELPER = '!f() { test "$1" = get || exit 0; h=; while IFS= read -r l && [ -n "$l" ]; do case "$l" in host=*) h=${l#host=};; esac; done; ' +
    'printf "%s\\n" "$QUIL_GIT_CREDENTIALS" | while IFS="\t" read -r x u t; do if [ "$x" = "$h" ]; then printf "username=%s\\npassword=%s\\n" "$u" "$t"; break; fi; done; }; f';

  function gitCredentials() {
    return call('secrets.get', { key: GIT_SECRET }).then(function (r) { return r.value ? JSON.parse(r.value) : {}; });
  }

  function git(args, o) {
    o = o || {};
    var options = { cwd: o.cwd || o.dir, stdin: o.stdin, timeout: o.timeout || 300000 };
    return gitCredentials().then(function (saved) {
      var lines = Object.keys(saved).map(function (h) { return [h, saved[h].username, saved[h].token].join('\t'); }).join('\n');
      if (!lines) return runLinux('git', args, options);
      var withHelper = ['-c', 'credential.helper=', '-c', 'credential.helper=' + GIT_HELPER].concat(args);
      return linuxChoice().then(function (c) {
        if (c.backend === 'quil') {
          return runLinux('git', withHelper, Object.assign(options, { env: { QUIL_GIT_CREDENTIALS: lines } }));
        }
        // o Termux não recebe variáveis de ambiente: o token vai pela entrada padrão (ou, se o comando usa a entrada, como argumento)
        if (options.stdin === undefined) {
          return runLinux('bash', ['-c', 'export QUIL_GIT_CREDENTIALS="$(cat)"; exec git "$@"', 'quil'].concat(withHelper), Object.assign(options, { stdin: lines }));
        }
        return runLinux('bash', ['-c', 'export QUIL_GIT_CREDENTIALS="$1"; shift; exec git "$@"', 'quil', lines].concat(withHelper), options);
      });
    });
  }
  ext.git = {
    run: git,
    init: function (dir) { return git(['init', '--', dir]).then(failIfError); },
    clone: function (url, dir, o) {
      var a = ['clone'];
      if (o && o.depth) a.push('--depth', String(o.depth));
      if (o && o.branch) a.push('--branch', String(o.branch));
      return git(a.concat(['--', url, dir]), o).then(failIfError);
    },
    status: function (dir) { return git(['status', '--porcelain=v1', '--branch'], { dir: dir }).then(failIfError).then(function (r) {
      var lines = r.stdout.split('\n').filter(Boolean);
      var branch = lines.length && lines[0].indexOf('## ') === 0 ? lines.shift().slice(3) : '';
      return { branch: branch, files: lines.map(function (l) { return { status: l.slice(0, 2), path: l.slice(3) }; }) };
    }); },
    add: function (dir, paths) { return git(['add', '--'].concat([].concat(paths || '.')), { dir: dir }).then(failIfError); },
    commit: function (dir, message, o) {
      var a = ['commit', '-m', String(message)];
      if (o && o.author) a.push('--author', o.author);
      return git(a, { dir: dir }).then(failIfError);
    },
    log: function (dir, n) {
      return git(['log', '-n', String(n || 50), '--format=%H%x1f%an%x1f%aI%x1f%s'], { dir: dir }).then(failIfError).then(function (r) {
        return r.stdout.split('\n').filter(Boolean).map(function (l) { var f = l.split('\u001f'); return { hash: f[0], author: f[1], date: f[2], subject: f[3] }; });
      });
    },
    diff: function (dir, o) { return git(['diff'].concat(o && o.staged ? ['--staged'] : []), { dir: dir }).then(failIfError).then(function (r) { return r.stdout; }); },
    branch: function (dir) { return git(['branch', '--format=%(HEAD)%(refname:short)'], { dir: dir }).then(failIfError).then(function (r) {
      return r.stdout.split('\n').filter(Boolean).map(function (l) { return { current: l.charAt(0) === '*', name: l.slice(1) }; });
    }); },
    checkout: function (dir, ref, o) { return git(['checkout'].concat(o && o.create ? ['-b'] : [], [String(ref)]), { dir: dir }).then(failIfError); },
    merge: function (dir, ref) { return git(['merge', '--no-edit', String(ref)], { dir: dir }); },
    pull: function (dir) { return git(['pull', '--ff-only'], { dir: dir }); },
    push: function (dir, o) { return git(['push'].concat(o && o.remote ? [o.remote] : [], o && o.branch ? [o.branch] : []), { dir: dir }); },
    /**
     * Guarda um token (GitHub/GitLab...) cifrado no cofre do app; os comandos de Quil.git passam a usá-lo para
     * https://<host>. Apaga o token do mesmo host que versões antigas tenham gravado em texto puro.
     */
    setCredentials: function (o) {
      o = o || {};
      var host = String(o.host || ''), user = String(o.username || ''), token = String(o.token || '');
      if (!/^[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?$/.test(host) || !user || !token || /[\t\r\n]/.test(user + token)) {
        return Promise.reject(QuilError('bad_args', 'Informe host (ex.: github.com), username e token, sem quebras de linha'));
      }
      return gitCredentials().then(function (saved) {
        saved[host] = { username: user, token: token };
        return call('secrets.set', { key: GIT_SECRET, value: JSON.stringify(saved) });
      }).then(function () { return removePlainGitToken(host); });
    },
    /** Esquece o token guardado para o host. */
    removeCredentials: function (host) {
      return gitCredentials().then(function (saved) {
        delete saved[String(host)];
        return call('secrets.set', { key: GIT_SECRET, value: JSON.stringify(saved) });
      }).then(function () { return removePlainGitToken(String(host)); });
    }
  };

  // apaga a linha do host no arquivo em texto puro de versões antigas (e desliga o "store" se não sobrar nada)
  function removePlainGitToken(host) {
    // cada linha é protocolo://usuario:senha@host[/caminho]; só sai a do host exato (github.com não leva github.com.br)
    return linux.exec('f="$HOME/.git-credentials"; [ -f "$f" ] || exit 0; ' +
      'alvo=$(printf %s "$1" | tr A-Z a-z); while IFS= read -r l || [ -n "$l" ]; do h=${l##*@}; h=${h%%/*}; ' +
      'h=$(printf %s "$h" | tr A-Z a-z | sed "s/%3a/:/g"); [ "$h" = "$alvo" ] || printf "%s\\n" "$l"; ' +
      'done < "$f" > "$f.quil"; cat "$f.quil" > "$f"; rm -f "$f.quil"; ' +
      'if [ ! -s "$f" ]; then rm -f "$f"; [ "$(git config --global credential.helper)" = store ] && git config --global --unset credential.helper; fi; true', { args: [host] })
      .then(failIfError);
  }

  // ------------------------------------------------------------------ SSH (Termux: openssh)

  function sshOpts(o) {
    var a = ['-o', 'BatchMode=yes', '-o', 'ConnectTimeout=' + Math.ceil((o.connectTimeout || 15000) / 1000)];
    a.push('-o', 'StrictHostKeyChecking=' + (o.strict ? 'yes' : 'accept-new'));
    if (o.identity) a.push('-i', String(o.identity), '-o', 'IdentitiesOnly=yes');
    return a;
  }
  function sshTarget(o) {
    if (!o.host) throw QuilError('bad_args', 'Informe host');
    return (o.user ? o.user + '@' : '') + o.host;
  }
  // (4.4.0) Motor nativo (JSch no Quil, sem Termux nem Linux): padrão para apps que não declaram linux/termux.
  // Chaves: nome de uma chave criada por keygen (fica no cofre do app, a privada nunca volta ao JavaScript).
  var sshInfoP = null;
  function sshEngine(o) {
    var e = o && o.engine;
    if (e === 'linux' || e === 'native') return Promise.resolve(e);
    // caminho de arquivo como identity = chave criada no Linux por versões antigas
    if (o && o.identity && /\//.test(String(o.identity))) return Promise.resolve('linux');
    return (sshInfoP || (sshInfoP = call('ssh.native.info').catch(function (err) { sshInfoP = null; throw err; })))
      .then(function (i) { return i.defaultEngine === 'linux' ? 'linux' : 'native'; });
  }
  function sshConn(o) {
    if (!o || !o.host) throw QuilError('bad_args', 'Informe host');
    return { host: String(o.host), port: o.port, user: o.user, identity: o.identity, password: o.password, privateKey: o.privateKey,
      passphrase: o.passphrase, hostKey: o.hostKey, strict: !!o.strict, connectTimeout: o.connectTimeout };
  }
  function sftpOp(o, op, extra) {
    return Promise.resolve().then(function () { return call('ssh.native.sftp', Object.assign(sshConn(o), { op: op }, extra)); });
  }
  var sshForwards = {};
  ext.ssh = {
    /** Quil.ssh.exec({host, user, port, identity|password, hostKey, strict, engine}, 'uname -a', {stdin, timeout}) */
    exec: function (o, command, opts) {
      return sshEngine(o).then(function (engine) {
        if (engine === 'native') return call('ssh.native.exec', Object.assign(sshConn(o), { command: String(command), stdin: opts && opts.stdin, timeout: opts && opts.timeout }));
        return runLinux('ssh', sshOpts(o).concat(o.port ? ['-p', String(o.port)] : [], ['--', sshTarget(o), String(command)]),
          Object.assign({ timeout: 120000 }, opts));
      });
    },
    /** Nativo: par de chaves no cofre (o: {type: 'ecdsa'|'rsa', replace}) -> {identity, publicKey, fingerprint}. Linux: ed25519 em ~/quil/<id>/ssh. */
    keygen: function (name, o) {
      return sshEngine(o).then(function (engine) {
        if (engine === 'native') return call('ssh.native.keygen', { name: name || 'id', type: o && o.type, replace: !!(o && o.replace) });
        return linuxKeygen(name);
      });
    },
    /** Nomes das chaves nativas guardadas no cofre. */
    keys: function () { return call('ssh.native.info').then(function (i) { return i.keys; }); },
    deleteKey: function (name) { return call('ssh.native.deleteKey', { name: String(name) }).then(function (r) { return r.deleted; }); },
    /** Esquece a chave guardada de um servidor (depois de reinstalá-lo, por exemplo). */
    forgetHost: function (host, port) { return call('ssh.native.forgetHost', { host: String(host), port: port || 22 }).then(function (r) { return r.removed; }); },
    /** Nativo: SFTP, arquivos locais da pasta privada do app. */
    list: function (o, remotePath) { return sftpOp(o, 'list', { remote: remotePath || '.' }).then(function (r) { return r.entries; }); },
    stat: function (o, remotePath) { return sftpOp(o, 'stat', { remote: String(remotePath) }); },
    remove: function (o, remotePath) { return sftpOp(o, 'remove', { remote: String(remotePath) }); },
    mkdir: function (o, remotePath) { return sftpOp(o, 'mkdir', { remote: String(remotePath) }); },
    rename: function (o, from, to) { return sftpOp(o, 'rename', { remote: String(from), to: String(to) }); },
    upload: function (o, localPath, remotePath) {
      return sshEngine(o).then(function (engine) {
        if (engine === 'native') return sftpOp(o, 'put', { local: String(localPath), remote: String(remotePath) });
        return runLinux('scp', sshOpts(o).concat(o.port ? ['-P', String(o.port)] : [], ['--', localPath, sshTarget(o) + ':' + remotePath]), { timeout: 600000 }).then(failIfError);
      });
    },
    download: function (o, remotePath, localPath) {
      return sshEngine(o).then(function (engine) {
        if (engine === 'native') return sftpOp(o, 'get', { remote: String(remotePath), local: String(localPath) });
        return runLinux('scp', sshOpts(o).concat(o.port ? ['-P', String(o.port)] : [], ['--', sshTarget(o) + ':' + remotePath, localPath]), { timeout: 600000 }).then(failIfError);
      });
    },
    /** Comandos sftp em texto, um por linha (só no motor linux; no nativo use list/upload/download/remove/mkdir/rename). */
    sftp: function (o, commands) {
      return runLinux('sftp', sshOpts(o).concat(o.port ? ['-P', String(o.port)] : [], ['-b', '-', '--', sshTarget(o)]), { stdin: [].concat(commands).join('\n') + '\n', timeout: 600000 });
    },
    /** Redireciona 127.0.0.1:localPort -> remoteHost:remotePort (do lado do servidor). network.server. */
    forward: function (o, localPort, remoteHost, remotePort) {
      return sshEngine(o).then(function (engine) {
        if (engine !== 'native') {
          var args = sshOpts(o).concat(o.port ? ['-p', String(o.port)] : [], ['-o', 'ExitOnForwardFailure=yes', '-N', '-L', '127.0.0.1:' + localPort + ':' + remoteHost + ':' + remotePort, '--', sshTarget(o)]);
          return linux.services.start('ssh-fw-' + localPort, 'exec ssh ' + args.map(shellQuote).join(' '));
        }
        return call('ssh.native.forward', Object.assign(sshConn(o), { localPort: localPort || 0, remoteHost: remoteHost || '127.0.0.1', remotePort: remotePort })).then(function (r) {
          sshForwards[r.localPort] = r.sid;
          r.close = function () { delete sshForwards[r.localPort]; return closeStream(r.sid); };
          return r;
        });
      });
    },
    stopForward: function (localPort) {
      var sid = sshForwards[localPort];
      if (sid) { delete sshForwards[localPort]; return closeStream(sid); }
      return linux.services.stop('ssh-fw-' + localPort);
    },
    /**
     * Servidor SSH. No Linux interno: Quil.ssh.serverStart({authorizedKeys: ['ssh-ed25519 AAAA...'], port: 8022, lanOnly})
     * -> {port, urls, user: 'root', fingerprint, close()}; só entra quem tem uma das chaves (senha não é aceita) e o
     * aparelho abre a porta com network.server. No Linux nativo: as mesmas opções (user 'root', porta 8022 se não vier outra);
     * o servidor atende em todas as redes do aparelho, por isso também pede network.server.
     */
    serverStart: function (o) {
      return linuxChoice().then(function (c) {
        if (c.backend === 'quil') return vmSshStart(o || {});
        return c.packages === 'apk' ? nativeSshStart(o || {}) : termux.run('sshd', [], { timeout: 20000 }).then(failIfError);
      });
    },
    serverStop: function () {
      return engine().then(function (e) {
        return e === 'quil' ? vmSshStop() : linux.services.stop('sshd').then(function () { return termux.run('pkill', ['-x', 'sshd'], { timeout: 20000 }); });
      });
    }
  };

  /** O sshd do Linux nativo: só chaves, sem senha; roda como serviço do app até serverStop(), revogação ou o fim do app. */
  function nativeSshStart(o) {
    var keys = [].concat(o.authorizedKeys || []).map(String), port = o.port === undefined ? 8022 : +o.port;
    if (!keys.length || keys.some(function (k) { return !/^(ssh-|ecdsa-|sk-)[^\r\n]{20,}$/.test(k); })) return Promise.reject(QuilError('bad_args', 'authorizedKeys: informe ao menos uma chave pública (ssh-ed25519 AAAA...)'));
    if (!(port >= 1024 && port <= 65535)) return Promise.reject(QuilError('bad_args', 'port: de 1024 a 65535'));
    return call('permissions.request', { permission: 'network.server' }).then(function (r) {
      if (r && r.state && r.state !== 'allow' && r.state !== 'granted') throw QuilError('permission_denied', 'O servidor SSH precisa da permissão network.server');
      return linux.exec('set -e; command -v sshd >/dev/null || pkg install -y openssh >&2; mkdir -p ~/.ssh ~/quil/sshd /var/empty; chmod 700 ~/.ssh; cat > ~/quil/sshd/chaves; chmod 600 ~/quil/sshd/chaves; ' +
        '[ -f ~/quil/sshd/host ] || ssh-keygen -q -t ed25519 -N "" -f ~/quil/sshd/host; ssh-keygen -lf ~/quil/sshd/host.pub', { stdin: keys.join('\n') + '\n', timeout: 300000 });
    }).then(function (r) {
      failIfError(r, 'preparar o servidor SSH');
      var fingerprint = r.stdout.trim();
      return linux.services.start('sshd', 'exec "$(command -v sshd)" -D -e -f /dev/null -p ' + port + ' -h ~/quil/sshd/host -o AuthorizedKeysFile=/root/quil/sshd/chaves -o PasswordAuthentication=no ' +
        '-o KbdInteractiveAuthentication=no -o PermitRootLogin=prohibit-password -o StrictModes=no -o PidFile=none -o Subsystem="sftp internal-sftp"', { network: true }).then(function () {
        return { port: port, user: 'root', fingerprint: fingerprint, close: function () { return ext.ssh.serverStop(); } };
      });
    });
  }

  function linuxKeygen(name) {
      return linux.workspace('ssh').then(function (dir) {
        var f = dir + '/' + String(name || 'id').replace(/[^A-Za-z0-9_-]/g, '_');
        return linux.exec('[ -f "$1" ] || ssh-keygen -q -t ed25519 -N "" -C quil -f "$1"; cat "$1.pub"', { args: [f] })
          .then(function (r) { failIfError(r, 'ssh-keygen'); return { identity: f, publicKey: r.stdout.trim() }; });
      });
  }

  var SSH_PUBLIC_KEY = /^(ssh-ed25519|ssh-rsa|ecdsa-sha2-nistp(256|384|521)|sk-ssh-ed25519@openssh\.com|sk-ecdsa-sha2-nistp256@openssh\.com) [A-Za-z0-9+\/]{20,}={0,3}( [^\r\n]{0,200})?$/;
  var SSHD_SCRIPT = [
    'set -e',
    'if [ ! -x /usr/sbin/sshd ]; then',
    '  ls /var/cache/apk/APKINDEX.* >/dev/null 2>&1 || apk update --no-progress >&2',
    '  apk add --no-progress openssh-server >&2',
    'fi',
    'mkdir -p /root/.ssh /etc/ssh /run && chmod 700 /root/.ssh',
    'cat > /root/.ssh/quil_authorized_keys && chmod 600 /root/.ssh/quil_authorized_keys',
    '[ -f /etc/ssh/ssh_host_ed25519_key ] || ssh-keygen -q -t ed25519 -N "" -f /etc/ssh/ssh_host_ed25519_key',
    "printf '%s\\n' 'Port 22' 'ListenAddress 127.0.0.1' 'HostKey /etc/ssh/ssh_host_ed25519_key' " +
      "'AuthorizedKeysFile /root/.ssh/quil_authorized_keys' 'PasswordAuthentication no' 'KbdInteractiveAuthentication no' " +
      "'PermitRootLogin prohibit-password' 'PidFile /run/sshd_quil.pid' 'Subsystem sftp internal-sftp' > /etc/ssh/sshd_quil.conf",
    '/usr/sbin/sshd -t -f /etc/ssh/sshd_quil.conf',
    'ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub'
  ].join('\n');
  var sshExposure = null;

  function vmSshStart(o) {
    var keys = [].concat(o.authorizedKeys || []).join('\n').split('\n').map(function (k) { return k.trim(); }).filter(Boolean);
    if (!keys.length || keys.length > 20 || !keys.every(function (k) { return SSH_PUBLIC_KEY.test(k); })) {
      return Promise.reject(QuilError('bad_args', 'Informe authorizedKeys: de 1 a 20 chaves públicas SSH ("ssh-ed25519 AAAA..."). Senha não é aceita.'));
    }
    var fingerprint;
    return linux.exec(SSHD_SCRIPT, { stdin: keys.join('\n') + '\n', timeout: 600000 }).then(function (r) {
      failIfError(r, 'servidor SSH');
      fingerprint = (r.stdout.trim().split('\n').pop().split(' ')[1]) || '';
      return linux.services.start('quil-sshd', 'exec /usr/sbin/sshd -D -e -f /etc/ssh/sshd_quil.conf');
    }).then(function () {
      // só publica a porta quando o servidor já responde
      return linux.exec('for i in $(seq 1 60); do (exec 3<>/dev/tcp/127.0.0.1/22 && read -r -t 5 l <&3 && [[ $l == SSH-* ]]) 2>/dev/null && exit 0; sleep 0.5; done; exit 1', { timeout: 120000 });
    }).then(function (r) {
      failIfError(r, 'o servidor SSH não respondeu');
      var previous = sshExposure;
      sshExposure = null;
      return (previous ? previous.close() : Promise.resolve()).then(function () {
        return vmLinux.expose(22, { port: o.port === undefined ? 8022 : o.port, lanOnly: o.lanOnly });
      });
    }).then(function (x) {
      sshExposure = x;
      return { ok: true, port: x.port, urls: x.urls, user: 'root', fingerprint: fingerprint, close: vmSshStop };
    });
  }
  function vmSshStop() {
    var open = sshExposure;
    sshExposure = null;
    return (open ? open.close() : Promise.resolve()).then(function () {
      return vmLinux.state().state === 'running' ? linux.services.stop('quil-sshd') : { name: 'quil-sshd', stopped: true };
    });
  }

  // ------------------------------------------------------------------ FFmpeg (Termux: ffmpeg)

  ext.ffmpeg = {
    run: function (args, o) { return runLinux('ffmpeg', ['-hide_banner', '-nostdin'].concat(args), Object.assign({ timeout: 900000 }, o)); },
    probe: function (path) {
      return runLinux('ffprobe', ['-v', 'quiet', '-print_format', 'json', '-show_format', '-show_streams', path], { timeout: 60000 })
        .then(function (r) { failIfError(r, 'ffprobe'); return JSON.parse(r.stdout); });
    }
  };

  // ------------------------------------------------------------------ link público (4.4.0: sem Termux)
  // Provedores por SSH reverso, nativos (JSch no Quil): localhost.run (padrão), pinggy, serveo e 'ssh' (servidor seu).
  // 'cloudflare': cloudflared (versão fixa, hash conferido) dentro do Linux interno, para uma porta DO Linux.
  // 'termux' (versões antigas): vira o provedor padrão (o Quil não chama o app Termux).

  var CLOUDFLARED = {
    version: '2026.11.2',
    url: 'https://github.com/cloudflare/cloudflared/releases/download/2026.11.2/cloudflared-linux-386',
    sha256: '6bfb8ee3731194223d9a07f4a70f52c203525db5cccccbd55647a0d3c01641b1'
  };
  var CLOUDFLARED_INSTALL = [
    'set -e',
    'B=/usr/local/bin/cloudflared',
    'if [ ! -x "$B" ] || [ "$(cat /usr/local/share/quil-cloudflared.sha 2>/dev/null)" != "$2" ]; then',
    '  mkdir -p /usr/local/bin /usr/local/share',
    '  wget -q -O /tmp/cloudflared.part "$1" || { echo "não foi possível baixar o cloudflared" >&2; exit 3; }',
    '  echo "$2  /tmp/cloudflared.part" | sha256sum -c - >/dev/null || { rm -f /tmp/cloudflared.part; echo "cloudflared com hash diferente do esperado" >&2; exit 4; }',
    '  chmod 755 /tmp/cloudflared.part && mv /tmp/cloudflared.part "$B" && echo "$2" > /usr/local/share/quil-cloudflared.sha',
    'fi',
    '"$B" --version'
  ].join('\n');
  var tunnels = {}; // porta -> {sid | service}

  function cloudflareTunnel(port) {
    var name = 'cf-' + port, url = null;
    return onlyOn('quil', 'Link público pelo Cloudflare').then(function () {
      return call('tunnel.confirm', { port: port, via: 'Cloudflare (cloudflared no Linux interno)' });
    }).then(function () {
      return linux.exec(CLOUDFLARED_INSTALL, { args: [CLOUDFLARED.url, CLOUDFLARED.sha256], timeout: 900000 });
    }).then(function (r) {
      failIfError(r, 'cloudflared');
      return linux.services.start(name, 'exec /usr/local/bin/cloudflared tunnel --no-autoupdate --protocol http2 --url http://127.0.0.1:' + Number(port) + ' 2>&1');
    }).then(function () {
      var end = Date.now() + 180000;
      function poll() {
        return linux.services.logs(name, 200).then(function (log) {
          var m = /https:\/\/[a-z0-9-]+\.trycloudflare\.com/.exec(log || '');
          if (m) return m[0];
          if (Date.now() > end) throw QuilError('tunnel_failed', 'O cloudflared não devolveu um endereço: ' + String(log || '').slice(-400));
          return sleep(1500).then(poll);
        });
      }
      return poll();
    }).then(function (u) {
      url = u;
      tunnels[port] = { service: name };
      return { url: url, port: port, provider: 'cloudflare', close: function () { return ext.tunnel.stop(port); } };
    });
  }

  ext.tunnel = {
    /**
     * Endereço https público temporário para um servidor DESTE app (Quil.server.start, Quil.tcp.listen ou
     * Quil.linux.expose). Pede confirmação ao usuário. o: {provider, host, user, sshPort, identity, password,
     * remotePort, hostKey} -> {url, port, provider, sid, close()}
     */
    start: function (port, o) {
      o = o || {};
      var provider = o.provider || 'localhost.run';
      if (provider === 'termux') provider = 'localhost.run';
      if (provider === 'cloudflare') return cloudflareTunnel(port);
      var p = { port: port, provider: provider, host: o.host, user: o.user, sshPort: o.sshPort, identity: o.identity, password: o.password,
        privateKey: o.privateKey, remotePort: o.remotePort, hostKey: o.hostKey, strict: !!o.strict };
      return call('tunnel.ssh.start', p).then(function (r) {
        tunnels[port] = { sid: r.sid };
        r.close = function () { return ext.tunnel.stop(port); };
        return r;
      });
    },
    stop: function (port) {
      var t = tunnels[port];
      delete tunnels[port];
      if (t && t.sid) return closeStream(t.sid);
      if (t && t.service) return linux.services.stop(t.service);
      return linux.services.stop('tunnel-' + port);
    },
    status: function (port) {
      var t = tunnels[port];
      if (t && t.sid) return call('tunnel.ssh.status', { sid: t.sid });
      if (t && t.service) return linux.services.status(t.service);
      return linux.services.status('tunnel-' + port);
    },
    /** [{id, host, note}] + ssh e cloudflare */
    providers: function () {
      return call('ssh.native.info').then(function (i) {
        return i.providers.concat([{ id: 'ssh', host: '(seu servidor)', note: 'GatewayPorts no servidor' },
          { id: 'cloudflare', host: 'trycloudflare.com', note: 'porta do Linux interno; baixa o cloudflared ' + CLOUDFLARED.version + ' uma vez (37,7 MB)' }]);
      });
    }
  };

  // ------------------------------------------------------------------ terminal interativo (PTY do motor do Quil)

  ext.terminal = {
    /**
     * Sessão de terminal real (PTY) no Linux do Quil (nativo ou máquina virtual). -> term.on('data', Uint8Array), term.write(texto), term.resize(c, r), term.close().
     * Ligue em um xterm.js: term.on('data', d => xterm.write(d)); xterm.onData(s => term.write(s)).
     */
    open: function (o) {
      o = o || {};
      return engine().then(function (e) { return e === 'termux-internal' ? internalTerminal(o) : vmTerminal(o); });
    }
  };

  /** Terminal real (PTY) do Linux nativo: sem ttyd e sem porta local. */
  function internalTerminal(o) {
    var command = o.command ? 'bash' : null, args = o.command ? ['-c', String(o.command)] : [];
    return internalSpawn(command, args, { pty: true, cols: o.cols || 80, rows: o.rows || 24, cwd: o.cwd, env: o.env, network: o.network }).then(function (proc) {
      var term = new Emitter();
      term.pid = proc.pid; term.backend = 'internal';
      proc.on('stdout', function (data) { term.emit('data', data); });
      proc.on('exit', function (r) { term.emit('exit', r); });
      term.write = function (s) { return proc.write(s); };
      term.resize = function (c, r) { return proc.resize(c, r); };
      term.interrupt = function () { return proc.write('\x03'); };
      term.close = function () { return proc.kill(); };
      return term;
    });
  }

  function vmTerminal(o) {
    var args = o.command ? ['-c', String(o.command)] : ['-l'];
    return vmLinux.spawn('/bin/bash', args, { pty: true, cols: o.cols || 80, rows: o.rows || 24, cwd: o.cwd }).then(function (proc) {
      var term = new Emitter();
      proc.on('stdout', function (data) { term.emit('data', data); });
      proc.on('exit', function () { term.emit('exit'); });
      term.write = function (s) { return proc.write(s); };
      term.resize = function (c, r) { return proc.resize(c, r); };
      term.close = function () { return proc.kill(9); };
      return term;
    });
  }

