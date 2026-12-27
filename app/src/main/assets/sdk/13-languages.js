  // ============================================================ linguagens de programação (V5 §07)
  // Quil.languages: o mesmo contrato para rodar código de qualquer linguagem do Linux do app (nativo ou máquina virtual):
  // entrada (stdin, argumentos, arquivos), saída (stdout, stderr, código de saída), eventos e fluxo (onStdout/onStderr),
  // cancelamento (AbortSignal), tempo limite, limites de memória/CPU/arquivo, processos filhos encerrados junto, pasta de
  // trabalho própria por execução e a instalação da linguagem sob pedido (pelo Quil.packages, com a confirmação dele).
  // Nada aqui é novo na ponte: usa Quil.linux.spawn/writeFile e Quil.packages, então vale o que valem eles (permissões,
  // rede só com network.internet, Modo de código confiável para o Linux nativo).

  var LANG = (function () {
    var MAX_OUTPUT = 16 * 1024 * 1024;
    var DEFAULT_TIMEOUT = 60000, MAX_TIMEOUT = 30 * 60000;
    var NAME = /^[A-Za-z0-9._-][A-Za-z0-9._-]{0,80}$/;

    // Cada receita: o que instalar e qual programa chamar em cada motor ('termux-internal' = Linux nativo, 'quil' = Alpine
    // na máquina virtual e no Linux do Quil; 'native' só onde o Linux do Quil usa outra), e o trecho de bash que roda o código ($CMD = o programa, $FILE = o arquivo, "$@" = argumentos).
    // O trecho roda dentro da pasta da execução, já sob os limites pedidos.
    var RECIPES = {
      lua: {
        name: 'Lua', ext: 'lua', kind: 'script', versionArgs: '-v',
        engines: { 'termux-internal': { packages: ['lua54'], commands: ['lua5.4', 'lua'] }, quil: { packages: ['lua5.4'], commands: ['lua5.4', 'lua'] } },
        run: 'exec "$CMD" "$FILE" "$@"'
      },
      perl: {
        name: 'Perl', ext: 'pl', kind: 'script', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['perl'], commands: ['perl'] }, quil: { packages: ['perl'], commands: ['perl'] } },
        run: 'exec "$CMD" "$FILE" "$@"'
      },
      ruby: {
        name: 'Ruby', ext: 'rb', kind: 'script', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['ruby'], commands: ['ruby'] }, quil: { packages: ['ruby'], commands: ['ruby'] } },
        run: 'exec "$CMD" "$FILE" "$@"'
      },
      php: {
        name: 'PHP', ext: 'php', kind: 'script', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['php'], commands: ['php'] }, quil: { packages: ['php85'], commands: ['php85', 'php84', 'php83', 'php'] } },
        // erros no stderr (o php-cli os manda para o stdout por padrão), como as outras linguagens
        run: 'exec "$CMD" -d display_errors=stderr -d log_errors=0 "$FILE" "$@"'
      },
      r: {
        name: 'R', ext: 'R', kind: 'script', versionArgs: '--version',
        engines: { quil: { packages: ['R'], commands: ['Rscript'] } },
        run: 'exec "$CMD" --vanilla "$FILE" "$@"'
      },
      python: {
        name: 'Python', ext: 'py', kind: 'script', versionArgs: '--version',
        engines: {
          'termux-internal': { packages: ['python'], commands: ['@HOME@/quil/@APP@/venv/bin/python', 'python3', 'python'] },
          quil: { packages: ['python3'], commands: ['@HOME@/quil/@APP@/venv/bin/python', 'python3', 'python'] }
        },
        run: 'exec "$CMD" -u "$FILE" "$@"'
      },
      node: {
        name: 'Node.js', ext: 'js', kind: 'script', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['nodejs-lts', 'npm'], commands: ['node'] }, quil: { packages: ['nodejs', 'npm'], commands: ['node'] } },
        run: 'export NODE_PATH="$HOME/quil/$QUIL_APP/node/node_modules"; exec "$CMD" ${QUIL_MEM_MB:+--max-old-space-size=$QUIL_MEM_MB} "$FILE" "$@"',
        memory: 'runtime'
      },
      typescript: {
        name: 'TypeScript', ext: 'ts', kind: 'script', prepare: langTypeScript, versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['nodejs-lts', 'npm'], commands: ['node'] }, quil: { packages: ['nodejs', 'npm'], commands: ['node'] } },
        // o compilador que vem no Quil (Quil.ts) vira o código em JavaScript antes: enum e namespace também valem, em qualquer versão do Node
        run: 'export NODE_PATH="$HOME/quil/$QUIL_APP/node/node_modules"; exec "$CMD" --no-warnings ${QUIL_MEM_MB:+--max-old-space-size=$QUIL_MEM_MB} "$FILE" "$@"',
        memory: 'runtime'
      },
      bash: {
        name: 'Bash', ext: 'sh', kind: 'script', versionArgs: '--version',
        engines: { 'termux-internal': { packages: [], commands: ['bash'] }, quil: { packages: ['bash'], commands: ['bash'] } },
        run: 'exec "$CMD" "$FILE" "$@"'
      },
      c: {
        name: 'C', ext: 'c', kind: 'compiled', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['clang'], commands: ['clang', 'cc'] }, quil: { packages: ['gcc', 'musl-dev'], commands: ['gcc', 'cc'] }, native: { packages: [], commands: ['gcc', 'clang', 'tcc'] } },
        run: '"$CMD" -O2 -o quil-programa "$FILE" -lm || exit $?; exec ./quil-programa "$@"'
      },
      cpp: {
        name: 'C++', ext: 'cpp', kind: 'compiled', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['clang'], commands: ['clang++', 'c++'] }, quil: { packages: ['g++', 'musl-dev'], commands: ['g++', 'c++'] } },
        run: '"$CMD" -O2 -std=c++17 -o quil-programa "$FILE" -lm || exit $?; exec ./quil-programa "$@"'
      },
      go: {
        name: 'Go', ext: 'go', kind: 'compiled', versionArgs: 'version',
        engines: { 'termux-internal': { packages: ['golang'], commands: ['go'] }, quil: { packages: ['go'], commands: ['go'] } },
        // módulo mínimo na pasta da execução (o modo GOPATH foi aposentado); o cache de compilação é do app, para a segunda execução não recompilar a biblioteca padrão.
        // compila e executa o binário (e não `go run`): o `go run` devolve 1 + "exit status N" em vez do código de saída do programa
        run: 'export GOCACHE="$HOME/.cache/go-build" GOPATH="$HOME/go" GOTOOLCHAIN=local GOTELEMETRY=off GOFLAGS=-mod=mod ${QUIL_MEM_MB:+GOMEMLIMIT=${QUIL_MEM_MB}MiB}; [ -f go.mod ] || printf "module quilrun\\n" > go.mod; "$CMD" build -o quil-programa "$FILE" || exit $?; exec ./quil-programa "$@"',
        memory: 'runtime'
      },
      rust: {
        name: 'Rust', ext: 'rs', kind: 'compiled', versionArgs: '--version',
        engines: { 'termux-internal': { packages: ['rust'], commands: ['rustc'] }, quil: { packages: ['rust'], commands: ['rustc'] } },
        run: '"$CMD" -O -o quil-programa "$FILE" || exit $?; exec ./quil-programa "$@"'
      },
      java: {
        name: 'Java', ext: 'java', kind: 'compiled', versionArgs: '-version',
        engines: { 'termux-internal': { packages: ['openjdk-17'], commands: ['java'] }, quil: { packages: ['openjdk11'], commands: ['java'] }, native: { packages: ['openjdk21-jdk'], commands: ['java'] } },
        // arquivo-fonte único (Java 11+): `java Arquivo.java` compila na memória e executa a primeira classe
        run: 'exec "$CMD" ${QUIL_MEM_MB:+-Xmx${QUIL_MEM_MB}m} "$FILE" "$@"',
        memory: 'runtime'
      },
      kotlin: {
        name: 'Kotlin', ext: 'kts', kind: 'compiled', versionArgs: '-version',
        engines: { 'termux-internal': { packages: ['kotlin'], commands: ['kotlin'] } },
        run: 'exec "$CMD" ${QUIL_MEM_MB:+-J-Xmx${QUIL_MEM_MB}m} "$FILE" "$@"',
        memory: 'runtime'
      }
    };

    // Trecho que roda DENTRO do bash e prepara a execução: $1 = pasta, $2 = limites ("v=KB t=s f=KB"), $3 = receita,
    // $4 = programa, $5 = arquivo, resto = argumentos do app. exec: o processo é o próprio programa (sinais e saída exatos).
    var WRAPPER = 'cd "$1" || exit 126\n' +
      'for kv in $2; do case "$kv" in v=*) ulimit -v "${kv#v=}";; t=*) ulimit -t "${kv#t=}";; f=*) ulimit -f "${kv#f=}";; esac; done 2>/dev/null\n' +
      'R="$3"; CMD="$4"; FILE="$5"; shift 5; export CMD FILE\n' +
      'exec bash -c "$R" quil "$@"';

    // Descobre qual programa de cada linguagem existe: "id<TAB>comando<TAB>caminho" para o primeiro que existir.
    var PROBE = 'for spec in "$@"; do id="${spec%%:*}"; list="${spec#*:}"; old=$IFS; IFS=,\n' +
      '  for c in $list; do c="${c//@HOME@/$HOME}"; c="${c//@APP@/$QUIL_APP}"; p=$(command -v "$c" 2>/dev/null) && { printf "%s\\t%s\\t%s\\n" "$id" "$c" "$p"; break; }; done\n' +
      '  IFS=$old\ndone';

    /** A receita da linguagem no motor; o Linux do Quil usa a da Alpine, menos onde tem a sua. */
    function on(r, e) { return e === 'native' ? (r.engines.native || r.engines.quil) : r.engines[e]; }

    function recipe(id) {
      var r = RECIPES[String(id).toLowerCase()];
      if (!r) throw QuilError('bad_args', 'Linguagem desconhecida: ' + id + ' (' + Object.keys(RECIPES).join(', ') + ')');
      return r;
    }

    /** O motivo de uma instalação que falhou: as linhas de erro do gerenciador; sem elas, o fim da saída. */
    function failure(text) {
      var t = String(text || '').trim(), errors = t.split('\n').filter(function (l) { return /^\s*(E:|ERROR|error:|fatal:|npm ERR!|npm error)/.test(l); });
      return (errors.length ? errors.slice(0, 3).join('\n') : t.slice(-400)).slice(0, 600);
    }
    return { RECIPES: RECIPES, WRAPPER: WRAPPER, PROBE: PROBE, MAX_OUTPUT: MAX_OUTPUT, DEFAULT_TIMEOUT: DEFAULT_TIMEOUT, MAX_TIMEOUT: MAX_TIMEOUT, NAME: NAME, on: on, recipe: recipe, failure: failure };
  })();

  /** O que o teste do projeto conferiu de verdade em cada motor (preenchido só com execuções reais; o resto é receita sem prova). */
  // Só entra aqui o que rodou POR ESTA API num teste do projeto (LanguagesTest no Linux nativo, LinuxVmLanguagesTest na máquina virtual),
  // no emulador Android 17 x86_64 e só no motor onde rodou. Rust, Kotlin e R nunca rodaram; ARM64 real também não.
  var LANG_VERIFIED = {
    'termux-internal': { bash: true, lua: true, perl: true, ruby: true, php: true, typescript: true, c: true, cpp: true, go: true, java: true },
    quil: { lua: true, perl: true }
  };

  function langEngine() {
    return linuxChoice().then(function (c) {
      var e = c.backend;
      // o Linux do Quil usa as receitas da Alpine; quem ainda está no ambiente antigo, as do Termux
      if (e === 'termux-internal' && c.packages === 'apk') return 'native';
      if (e !== 'termux-internal' && e !== 'quil') throw QuilError('unsupported', 'Linguagens só no Linux nativo (termux + Modo de código confiável) ou na máquina virtual (linux)');
      return e;
    });
  }

  /** O nome do motor para o app: o Linux nativo é um só, com a base do Quil ou com o ambiente antigo. */
  function langEngineName(e) { return e === 'native' ? 'termux-internal' : e; }

  function langProbe(ids, e) {
    var specs = ids.filter(function (id) { return LANG.on(LANG.RECIPES[id], e); }).map(function (id) { return id + ':' + LANG.on(LANG.RECIPES[id], e).commands.join(','); });
    if (!specs.length) return Promise.resolve({});
    return myAppId().then(function (app) {
      return linux.exec(LANG.PROBE, { args: specs, env: { QUIL_APP: app }, timeout: 60000 });
    }).then(function (r) {
      failIfError(r, 'detectar linguagens');
      var found = {};
      r.stdout.split('\n').forEach(function (l) { var p = l.split('\t'); if (p.length >= 3) found[p[0]] = { command: p[1], path: p[2] }; });
      return found;
    });
  }

  function langVersion(id, found) {
    var r = LANG.RECIPES[id];
    return linux.exec('"$1" $2 2>&1 | grep -m1 .', { args: [found.path, r.versionArgs], timeout: 60000 }).then(function (x) {
      return (x.stdout || '').trim().slice(0, 200) || null;
    }, function () { return null; });
  }

  function langList(o) {
    o = o || {};
    return langEngine().then(function (e) {
      var ids = Object.keys(LANG.RECIPES);
      var detect = o.detect === false ? Promise.resolve({}) : langProbe(ids, e);
      return detect.then(function (found) {
        var versions = o.versions === false || o.detect === false ? Promise.resolve({}) : Promise.all(Object.keys(found).map(function (id) {
          return langVersion(id, found[id]).then(function (v) { return [id, v]; });
        })).then(function (pairs) { var m = {}; pairs.forEach(function (p) { m[p[0]] = p[1]; }); return m; });
        return versions.then(function (v) {
          return ids.map(function (id) {
            var r = LANG.RECIPES[id], spec = LANG.on(r, e), f = found[id];
            return {
              id: id, name: r.name, kind: r.kind, ext: r.ext, engine: langEngineName(e),
              supported: !!spec, installed: !!f, command: f ? f.command : null, path: f ? f.path : null, version: v[id] || null,
              packages: spec ? spec.packages.slice() : [], verified: !!(LANG_VERIFIED[e] && LANG_VERIFIED[e][id])
            };
          });
        });
      });
    });
  }

  function langEnsure(id, o) {
    o = o || {};
    var r = LANG.recipe(id);
    id = String(id).toLowerCase();
    return langEngine().then(function (e) {
      var spec = LANG.on(r, e);
      if (!spec) throw QuilError('unsupported', r.name + ' não tem receita para ' + (e === 'quil' ? 'a máquina virtual' : 'o Linux nativo') + ' (pacotes: veja Quil.languages.list())');
      return langProbe([id], e).then(function (found) {
        if (found[id]) return { e: e, spec: spec, found: found[id], installed: false };
        if (o.install === false) throw QuilError('language_missing', r.name + ' não está instalada: Quil.languages.ensure(\'' + id + '\') instala (' + spec.packages.join(', ') + ')');
        if (!spec.packages.length) throw QuilError('language_missing', r.name + ' não foi encontrada neste Linux');
        return ext.packages.install(spec.packages, { timeout: o.timeout || 1500000 }).then(function (res) {
          if (res && res.ok === false) throw QuilError('install_failed', 'Instalar ' + spec.packages.join(' ') + ': ' + (res.hint || LANG.failure(res.stderr || res.stdout)));
          return langProbe([id], e);
        }).then(function (again) {
          if (!again[id]) throw QuilError('install_failed', r.name + ' foi instalada mas o programa não apareceu (' + spec.commands.join(', ') + ')');
          return { e: e, spec: spec, found: again[id], installed: true };
        });
      });
    }).then(function (x) {
      return langVersion(id, x.found).then(function (v) {
        if (!/CANNOT LINK EXECUTABLE/.test(v || '') || x.e !== 'termux-internal' || o.update === false) return { x: x, v: v };
        // o ambiente antigo do app é mais velho que o repositório: o programa novo pede uma biblioteca que ainda não existe. Atualiza uma vez.
        return ext.packages.update([], { timeout: o.timeout || 1500000 }).then(function () { return langVersion(id, x.found); }).then(function (v2) {
          if (/CANNOT LINK EXECUTABLE/.test(v2 || '')) throw QuilError('install_failed', r.name + ' instalada, mas não executa depois de atualizar os pacotes: ' + v2);
          return { x: x, v: v2, updated: true };
        });
      }).then(function (y) {
        return { language: id, engine: langEngineName(x.e), command: x.found.command, path: x.found.path, version: y.v, installed: x.installed, updated: !!y.updated, packages: x.spec.packages.slice() };
      });
    });
  }

  function langLimits(r, limits) {
    limits = limits || {};
    var kv = [], env = {};
    var mem = limits.memoryMb, cpu = limits.cpuSeconds, file = limits.fileMb;
    [['memoryMb', mem], ['cpuSeconds', cpu], ['fileMb', file]].forEach(function (p) {
      if (p[1] !== undefined && !(typeof p[1] === 'number' && isFinite(p[1]) && p[1] > 0)) throw QuilError('bad_args', 'limits.' + p[0] + ': número maior que zero');
    });
    if (mem) {
      env.QUIL_MEM_MB = String(Math.ceil(mem));
      // linguagens de máquina virtual própria (Node, Go, Java) controlam a memória por opção; as outras, pelo limite de endereços do Linux
      if (r.memory !== 'runtime') kv.push('v=' + Math.ceil(mem * 1024));
    }
    if (cpu) kv.push('t=' + Math.ceil(cpu));
    if (file) kv.push('f=' + Math.ceil(file * 1024));
    return { spec: kv.join(' '), env: env };
  }

  /** Arquivos .ts, .mts e .cts passam pelo compilador do Quil; o nome fica, para os imports do app continuarem valendo. */
  function langTypeScript(name, data) {
    if (typeof data !== 'string' || !/\.[mc]?ts$/.test(name)) return Promise.resolve(data);
    return ext.ts.transpile(data, { fileName: name }).then(function (r) {
      // o erro de sintaxe do compilador diz mais que o do Node sobre o código já alterado
      if (r.diagnostics.length) return 'throw new SyntaxError(' + JSON.stringify(name + ': ' + r.diagnostics.slice(0, 5).join('; ')) + ');';
      return r.js;
    });
  }

  function langWrite(dir, name, data) {
    if (!LANG.NAME.test(name) || name === '.' || name === '..') return Promise.reject(QuilError('bad_args', 'Nome de arquivo inválido (sem pastas): ' + name));
    return linux.writeFile(dir + '/' + name, data);
  }

  /** Prepara a pasta da execução com o código e os arquivos; devolve {dir, file, cleanup()}. */
  function langPrepare(r, source, o) {
    var token = randomToken(8);
    return linux.workspace('run/' + token).then(function (dir) {
      var main = o.main ? String(o.main) : 'main.' + r.ext;
      function put(n, data) { return (r.prepare ? r.prepare(n, data) : Promise.resolve(data)).then(function (d) { return langWrite(dir, n, d); }); }
      var work = [put(main, source).then(function () { return main; })];
      Object.keys(o.files || {}).forEach(function (n) { work.push(put(n, o.files[n])); });
      return Promise.all(work).then(function (res) {
        return {
          dir: dir, file: res[0],
          cleanup: function () { return o.keep ? Promise.resolve() : linux.exec('rm -rf "$1"', { args: [dir], timeout: 30000 }).then(function () {}, function () {}); }
        };
      }, function (e) { return linux.exec('rm -rf "$1"', { args: [dir], timeout: 30000 }).then(function () { throw e; }, function () { throw e; }); });
    });
  }

  /** Dispara o programa e devolve o processo (events stdout/stderr/exit, write, end, kill, done). */
  function langStart(id, source, o, interactive) {
    o = o || {};
    var r = LANG.recipe(id);
    id = String(id).toLowerCase();
    var timeout = o.timeout === undefined ? LANG.DEFAULT_TIMEOUT : o.timeout;
    if (typeof timeout !== 'number' || !(timeout > 0) || timeout > LANG.MAX_TIMEOUT) return Promise.reject(QuilError('bad_args', 'timeout: de 1 ms a ' + LANG.MAX_TIMEOUT + ' ms'));
    var args = (o.args || []).map(String);
    if (args.length > 200) return Promise.reject(QuilError('bad_args', 'No máximo 200 argumentos'));
    var limits;
    try { limits = langLimits(r, o.limits); } catch (e) { return Promise.reject(e); }
    if (o.signal && o.signal.aborted) return Promise.reject(QuilError('cancelled', 'Cancelado antes de começar'));
    return langEnsure(id, { install: o.install, timeout: o.installTimeout }).then(function (info) {
      return Promise.all([myAppId(), langPrepare(r, source, o)]).then(function (x) {
        var app = x[0], prep = x[1];
        var env = Object.assign({ QUIL_APP: app }, o.env, limits.env);
        var argv = ['-c', LANG.WRAPPER, 'quil', prep.dir, limits.spec, r.run, info.path, prep.file].concat(args);
        var spawnOptions = { timeout: timeout, env: env, stdin: o.stdin, signal: o.signal, network: !!o.network, offline: !!o.offline, eof: interactive ? (o.stdin !== undefined || !!o.eof) : true, onProcess: o.onProcess };
        return linux.spawn('bash', argv, spawnOptions).then(function (proc) {
          proc.language = id; proc.engine = info.engine; proc.command = info.command; proc.version = info.version; proc.dir = prep.dir;
          proc.cleanup = prep.cleanup;
          return proc;
        }, function (e) { return prep.cleanup().then(function () { throw e; }); });
      });
    });
  }

  function langRun(id, source, o) {
    o = o || {};
    var decoders = { out: new TextDecoder(), err: new TextDecoder() };
    var parts = { out: [], err: [] }, size = { out: 0, err: 0 };
    function keep(kind, cb) {
      return function (data) {
        var bytes = typeof data === 'string' ? new TextEncoder().encode(data) : data;
        if (size[kind] < LANG.MAX_OUTPUT) {
          var piece = bytes.subarray(0, LANG.MAX_OUTPUT - size[kind]);
          var text = decoders[kind].decode(piece, { stream: true });
          parts[kind].push(text);
          if (cb && text) { try { cb(text); } catch (e) { /* o tratador do app não derruba a execução */ } }
        }
        size[kind] += bytes.length;
      };
    }
    function attach(proc) {
      if (proc.quilAttached) return;
      proc.quilAttached = true;
      proc.on('stdout', keep('out', o.onStdout));
      proc.on('stderr', keep('err', o.onStderr));
    }
    return langStart(id, source, Object.assign({}, o, { onProcess: attach }), false).then(function (proc) {
      attach(proc);
      return proc.done.then(function (res) {
        return proc.cleanup().then(function () {
          var stdout = parts.out.join('') + decoders.out.decode(), stderr = parts.err.join('') + decoders.err.decode();
          if (res.message) stderr += (stderr && !/\n$/.test(stderr) ? '\n' : '') + res.message;
          var cancelled = !!(o.signal && o.signal.aborted);
          return {
            ok: res.exitCode === 0 && !res.timedOut && !cancelled, exitCode: res.exitCode, signal: res.signal === undefined ? null : res.signal,
            stdout: stdout, stderr: stderr, timedOut: !!res.timedOut, cancelled: cancelled,
            truncated: size.out > LANG.MAX_OUTPUT || size.err > LANG.MAX_OUTPUT, durationMs: res.durationMs,
            language: proc.language, engine: proc.engine, command: proc.command, version: proc.version
          };
        });
      }, function (e) { return proc.cleanup().then(function () { throw e; }); });
    });
  }

  function langSpawn(id, source, o) {
    return langStart(id, source, o, true).then(function (proc) {
      proc.done.then(function () { return proc.cleanup(); }, function () { return proc.cleanup(); });
      return proc;
    });
  }

  ext.languages = {
    /** Linguagens do Quil neste Linguagem/motor: [{id, name, kind, engine, supported, installed, command, version, packages, verified}]. */
    list: langList,
    /** Garante a linguagem instalada (instala pelo Quil.packages, com a confirmação dele) -> {language, engine, command, version, installed, packages}. */
    ensure: langEnsure,
    /**
     * Roda o código (uma execução, uma pasta própria) -> {ok, exitCode, stdout, stderr, timedOut, cancelled, truncated, durationMs,
     * language, engine, command, version}. o: {args, stdin, files, main, env, timeout, signal, limits, onStdout, onStderr, offline, network, install, keep}.
     */
    run: langRun,
    /** O mesmo com o processo vivo: proc.on('stdout'|'stderr'|'exit'), proc.write, proc.end, proc.kill, proc.done. */
    spawn: langSpawn
  };
