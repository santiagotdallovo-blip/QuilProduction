  // ============================================================ Linux interno (máquina virtual, permissão linux)

  var vmLinux = (function () {
    var worker = null, starting = null, info = null, sid = null, state = 'stopped';
    var pending = new Map(), tasks = new Map(), conns = new Map();
    var seq = 1, nextTask = 1;
    var events = new Emitter();
    var OUTPUT_LIMIT = 4 * 1024 * 1024;

    function setState(s) { if (state !== s) { state = s; events.emit('state', s); } }

    function send(message, transfer) { if (worker) worker.postMessage(message, transfer || []); }

    function post(op, args, transfer) {
      if (!worker) return Promise.reject(QuilError('linux_stopped', 'O Linux está desligado'));
      var id = seq++;
      return new Promise(function (resolve, reject) {
        pending.set(id, { resolve: resolve, reject: reject });
        worker.postMessage({ id: id, op: op, args: args }, transfer || []);
      });
    }

    // a máquina pede conexões e nomes; quem abre é a página, pelas APIs do Quil (com as permissões do app)
    function network(m) {
      if (m.t === 'net.resolve') {
        if (/^[0-9.]+$/.test(m.name)) { send({ t: 'net.resolved', cid: m.cid, addresses: [m.name] }); return; }
        net.resolve(m.name).then(
          function (a) { send({ t: 'net.resolved', cid: m.cid, addresses: a.filter(function (x) { return x.family === 4; }).map(function (x) { return x.address; }) }); },
          function (e) { send({ t: 'net.resolved', cid: m.cid, error: e.message, code: e.code }); });
        return;
      }
      if (m.t === 'net.connect') {
        var entry = { conn: null, closed: false, chain: Promise.resolve() };
        conns.set(m.cid, entry);
        tcp.connect(m.host, m.port, { timeout: 30000 }).then(function (c) {
          if (entry.closed || !worker) { c.close().catch(function () {}); return; }
          entry.conn = c;
          c.on('data', function (d) { var copy = d.slice(); send({ t: 'net.data', cid: m.cid, data: copy }, [copy.buffer]); });
          c.on('close', function () { if (conns.delete(m.cid)) send({ t: 'net.closed', cid: m.cid }); });
          send({ t: 'net.connected', cid: m.cid });
        }, function (e) {
          conns.delete(m.cid);
          events.emit('network', { host: m.host, port: m.port, error: e.message, code: e.code });
          send({ t: 'net.closed', cid: m.cid, error: e.message });
        });
        return;
      }
      var link = conns.get(m.cid);
      if (!link) return;
      if (m.t === 'net.send') {
        link.chain = link.chain.then(function () { return link.conn.send(m.data); }).then(
          function () { send({ t: 'net.sent', cid: m.cid }); },
          function (e) { if (conns.delete(m.cid)) { send({ t: 'net.closed', cid: m.cid, error: e.message }); link.conn.close().catch(function () {}); } });
      } else if (m.t === 'net.close') {
        link.closed = true;
        conns.delete(m.cid);
        if (link.conn) link.conn.close().catch(function () {});
      }
    }

    function onMessage(event) {
      var m = event.data;
      if (m.t === 'reply') {
        var p = pending.get(m.id);
        if (!p) return;
        pending.delete(m.id);
        if (m.ok) p.resolve(m.result); else p.reject(QuilError(m.code, m.error));
      } else if (m.t === 'out') {
        var t = tasks.get(m.task);
        if (t) t.output(m.s, m.data);
      } else if (m.t === 'exit') {
        var done = tasks.get(m.task);
        if (done) { tasks.delete(m.task); done.exit(m); }
      } else if (m.t === 'console') {
        events.emit('console', m.data);
      } else if (m.t === 'state') {
        if (m.state === 'ready') events.emit('worker-ready'); else setState(m.state);
      } else if (m.t === 'fail') {
        events.emit('fail', m.message);
      } else if (m.t && m.t.indexOf('net.') === 0) {
        network(m);
      }
    }

    function teardown(error) {
      if (worker) { worker.terminate(); worker = null; }
      conns.forEach(function (l) { l.closed = true; if (l.conn) l.conn.close().catch(function () {}); });
      conns.clear();
      pending.forEach(function (p) { p.reject(error); });
      pending.clear();
      var open = Array.from(tasks.values());
      tasks.clear();
      open.forEach(function (t) { t.exit({ error: error.message, code: error.code }); });
      Array.from(exposures).forEach(function (x) { x.close().catch(function () {}); });
      if (sid) { var s = sid; sid = null; closeStream(s).catch(function () {}); }
      starting = null;
      info = null;
      setState('stopped');
    }

    function start(o) {
      o = o || {};
      if (starting) return starting;
      setState('loading');
      starting = call('linux.open', { memoryMb: o.memoryMb || 0 }).then(function (r) {
        sid = r.sid;
        listen(r.sid, function (ev) {
          if (ev === 'stream.revoked') { sid = null; teardown(QuilError('permission_denied', 'A permissão linux foi revogada')); }
        });
        return new Promise(function (resolve, reject) {
          var timer = setTimeout(function () { reject(QuilError('linux_error', 'O motor do Linux não carregou')); }, 60000);
          worker = new Worker(r.url + 'worker.js', { type: 'module' });
          worker.onmessage = onMessage;
          worker.onerror = function (e) { reject(QuilError('linux_error', 'Falha no motor do Linux: ' + (e.message || 'erro ao carregar'))); };
          events.once('worker-ready', function () { clearTimeout(timer); resolve(r); });
        });
      }).then(function (r) {
        worker.onerror = function (e) { teardown(QuilError('linux_error', 'O motor do Linux parou: ' + (e.message || 'erro'))); };
        return post('start', { memoryMb: r.memoryMb, network: o.network !== false, persist: o.persist !== false }).then(function (booted) {
          info = Object.assign({ engine: r.engine, distro: r.distro, arch: r.arch }, booted);
          return info;
        });
      }).catch(function (e) { teardown(e); throw e; });
      return starting;
    }

    function stop() {
      if (!worker) return Promise.resolve({ stopped: true });
      var wait = starting ? starting.catch(function () {}) : Promise.resolve();
      return wait.then(function () {
        if (!worker) return null;
        setState('stopping');
        return Promise.race([post('stop'), sleep(45000).then(function () { return { stopped: true, clean: false }; })]);
      }).then(function (r) { teardown(QuilError('linux_stopped', 'O Linux foi desligado')); return r || { stopped: true }; });
    }

    function bytesOf(data) {
      return data === undefined || data === null ? Promise.resolve(null) : toBytes(data).then(function (u8) { return u8.slice(); });
    }

    /** Processo no Linux: proc.on('stdout'|'stderr', Uint8Array), proc.write, proc.end, proc.kill, proc.done. */
    function spawn(command, args, o) {
      if (args && !Array.isArray(args)) { o = args; args = []; }
      o = o || {};
      var argv = [String(command)].concat((args || []).map(String));
      return start(o.start).then(function () { return bytesOf(o.stdin); }).then(function (stdin) {
        var id = nextTask++;
        var proc = new Emitter();
        var resolve, reject;
        proc.done = new Promise(function (a, b) { resolve = a; reject = b; });
        proc.done.catch(function () {});
        tasks.set(id, {
          output: function (stream, data) { proc.emit(stream === 2 ? 'stderr' : 'stdout', data); proc.emit('data', data); },
          exit: function (m) {
            var result = m.info ? { exitCode: m.info.code, signal: m.info.signal, durationMs: m.info.ms, timedOut: !!m.info.timedOut, message: m.info.message } : null;
            if (result) { resolve(result); proc.emit('exit', result); }
            else { var e = QuilError(m.code || 'linux_error', m.error); reject(e); proc.emit('exit', { exitCode: -1, error: e.message }); }
          }
        });
        proc.write = function (data) { return bytesOf(data).then(function (u8) { return post('stdin', { task: id, data: u8 }); }); };
        proc.end = function () { return post('eof', { task: id }); };
        proc.kill = function (signal) { return tasks.has(id) ? post('kill', { task: id, signal: signal }) : Promise.resolve({}); };
        proc.resize = function (cols, rows) { return post('resize', { task: id, cols: cols, rows: rows }); };
        if (o.signal) {
          if (o.signal.aborted) setTimeout(proc.kill, 0);
          else o.signal.addEventListener('abort', function () { proc.kill(); }, { once: true });
        }
        var options = {
          argv: argv, cwd: expandHome(o.cwd || o.dir), env: o.env, timeout: o.timeout, pty: !!o.pty, cols: o.cols, rows: o.rows,
          keepStdin: !!o.keepStdin
        };
        if (o.onProcess) o.onProcess(proc); // quem precisa da primeira saída liga os tratadores antes de o processo começar
        var started = post('exec', { task: id, options: options, stdin: stdin }).catch(function (e) { tasks.delete(id); reject(e); throw e; });
        return started.then(function () { return proc; });
      });
    }

    function expandHome(path) {
      if (!path) return undefined;
      path = String(path);
      return path === '~' ? '/root' : path.indexOf('~/') === 0 ? '/root/' + path.slice(2) : path;
    }

    /** Mesmo formato de resposta da ponte do Termux. */
    function run(command, args, o) {
      if (args && !Array.isArray(args)) { o = args; args = []; }
      o = o || {};
      var detached = !!o.detached;
      var options = Object.assign({}, o, { timeout: o.timeout || 120000 });
      if (detached) {
        args = ['-c', 'nohup "$@" >/dev/null 2>&1 </dev/null & echo $!', 'sh', String(command)].concat(args || []);
        command = '/bin/sh';
      }
      var out = { 1: [], 2: [] }, size = { 1: 0, 2: 0 };
      var decoders = { 1: new TextDecoder(), 2: new TextDecoder() };
      return start(o.start).then(function () { return spawn(command, args, options); }).then(function (proc) {
        function keep(stream) {
          return function (data) {
            if (size[stream] < OUTPUT_LIMIT) {
              var part = data.subarray(0, OUTPUT_LIMIT - size[stream]);
              out[stream].push(decoders[stream].decode(part, { stream: true }));
              if (stream === 1 && o.onStdout) o.onStdout(data);
              if (stream === 2 && o.onStderr) o.onStderr(data);
            }
            size[stream] += data.length;
          };
        }
        proc.on('stdout', keep(1));
        proc.on('stderr', keep(2));
        return proc.done.then(function (r) {
          var stdout = out[1].join('') + decoders[1].decode(), stderr = out[2].join('') + decoders[2].decode();
          if (r.message) stderr += r.message;
          return {
            ok: r.exitCode === 0 && !r.timedOut, exitCode: r.exitCode, stdout: stdout, stderr: stderr, timedOut: r.timedOut,
            truncated: size[1] > OUTPUT_LIMIT || size[2] > OUTPUT_LIMIT, durationMs: r.durationMs, backend: 'quil'
          };
        });
      });
    }

    function writeFile(path, data) {
      return start().then(function () { return bytesOf(data === undefined ? '' : data); })
        .then(function (u8) { return post('write', { path: expandHome(path), data: u8 }, [u8.buffer]); });
    }
    function readFile(path, o) {
      return start().then(function () { return post('read', { path: expandHome(path), max: (o && o.maxBytes) || 8 * 1024 * 1024 }); })
        .then(function (r) { return r.data; });
    }

    /** Pedido HTTP a um servidor que roda dentro do Linux. */
    function http(port, o) {
      o = o || {};
      return start().then(function () { return bytesOf(o.body); }).then(function (body) {
        return post('request', { op: 'http', args: { port: port, method: o.method || 'GET', path: o.path || '/', headers: o.headers || {}, timeout: o.timeout || 30000 }, data: body || undefined });
      }).then(function (r) {
        var bytes = r.data || new Uint8Array(0);
        return {
          status: r.status, ok: r.status >= 200 && r.status < 300, headers: r.headers, body: bytes,
          text: function () { return Promise.resolve(dec.decode(bytes)); },
          json: function () { return Promise.resolve(JSON.parse(dec.decode(bytes))); }
        };
      });
    }

    function stats() {
      if (!worker) return Promise.reject(QuilError('linux_stopped', 'O Linux está desligado'));
      return Promise.all([post('request', { op: 'stats', args: {} }), post('usage')]).then(function (r) {
        var s = r[0];
        return { memory: s.memory, disk: s.disk, load: s.load, uptime: s.uptime, tasks: s.tasks, processes: s.processes, storage: r[1] };
      });
    }

    function reset(o) {
      return stop().then(function () { return call('linux.open', {}); }).then(function (r) {
        var w = new Worker(r.url + 'worker.js', { type: 'module' });
        return new Promise(function (resolve, reject) {
          w.onerror = function (e) { reject(QuilError('linux_error', e.message || 'erro ao carregar')); };
          w.onmessage = function (event) {
            var m = event.data;
            if (m.t === 'state' && m.state === 'ready') w.postMessage({ id: 1, op: 'reset', args: { data: !!(o && o.data) } });
            else if (m.t === 'reply') { if (m.ok) resolve(m.result); else reject(QuilError(m.code, m.error)); }
          };
        }).finally(function () { w.terminate(); closeStream(r.sid).catch(function () {}); });
      });
    }

    // ---------------------------------------------------------------- portas para a rede

    var exposures = new Set();
    // O `nc` do BusyBox não encerra quando o servidor fecha e a entrada segue aberta (medido): o repasse é feito pelo
    // bash, que termina assim que o lado do servidor acaba.
    var RELAY = 'exec 3<>"/dev/tcp/127.0.0.1/$1" || exit 1\nexec 4<&0\ncat <&4 >&3 & W=$!\ncat <&3\nkill $W 2>/dev/null';

    /** Liga uma conexão que chegou ao aparelho a um serviço de dentro da máquina (um processo por conexão). */
    function relay(conn, port, done) {
      var early = [], proc = null, ready = false, ended = false;
      var toVm = Promise.resolve(), toNet = Promise.resolve();
      var link = { end: end };
      function end() {
        if (ended) return;
        ended = true;
        if (proc) proc.kill(9).catch(function () {});
        conn.close().catch(function () {});
        done(link);
      }
      function write(data) { toVm = toVm.then(function () { return proc.write(data); }).catch(end); }
      conn.on('data', function (d) { if (ended) return; if (ready) write(d); else early.push(d); });
      conn.on('close', end);
      spawn('bash', ['-c', RELAY, 'quil-porta', String(port)], {
        keepStdin: true,
        onProcess: function (p) {
          p.on('stdout', function (d) { var copy = d.slice(); toNet = toNet.then(function () { return conn.send(copy); }).catch(end); });
          p.done.then(function () { toNet.then(end, end); }, end); // entrega o que falta e fecha
        }
      }).then(function (p) {
        proc = p;
        if (ended) { p.kill(9).catch(function () {}); return; }
        ready = true;
        early.splice(0).forEach(write);
      }, end);
      return link;
    }

    /** Abre uma porta no aparelho que leva a um serviço (127.0.0.1:port) de dentro da máquina. */
    function expose(port, o) {
      o = o || {};
      port = Number(port);
      if (!(port >= 1 && port <= 65535 && port % 1 === 0)) return Promise.reject(QuilError('bad_port', 'Porta do Linux inválida'));
      return start(o.start).then(function () { return tcp.listen(o.port || 0, { lanOnly: o.lanOnly !== false }); }).then(function (server) {
        var links = new Set(), closed = false;
        var exposure = new Emitter();
        exposure.port = server.port;
        exposure.urls = server.urls;
        exposure.vmPort = port;
        exposure.connections = function () { return links.size; };
        exposure.close = function () {
          if (closed) return Promise.resolve();
          closed = true;
          exposures.delete(exposure);
          Array.from(links).forEach(function (l) { l.end(); });
          return server.close().catch(function () {}).then(function () { exposure.emit('close'); });
        };
        server.on('connection', function (conn) {
          if (closed) { conn.close().catch(function () {}); return; }
          links.add(relay(conn, port, function (l) { links.delete(l); }));
          exposure.emit('connection', { remote: conn.remote, remotePort: conn.remotePort });
        });
        exposures.add(exposure);
        return exposure;
      });
    }

    if (window.addEventListener) window.addEventListener('pagehide', function () { if (worker) worker.postMessage({ id: 0, op: 'stop' }); });

    return {
      start: start, stop: stop, spawn: spawn, run: run, writeFile: writeFile, readFile: readFile, http: http, stats: stats, reset: reset,
      expose: expose,
      state: function () { return { state: state, info: info }; },
      on: function (name, fn) { events.on(name, fn); },
      off: function (name, fn) { events.off(name, fn); },
      sendConsole: function (data) { return bytesOf(data).then(function (u8) { return post('console', { data: u8 }); }); }
    };
  })();
