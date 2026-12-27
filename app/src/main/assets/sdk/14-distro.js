  // ============================================================ distribuições Linux completas (4.12.0, permissão termux)
  // Ubuntu, Debian, Fedora, Alpine, Arch... com o apt/dnf/apk/pacman de verdade e programas glibc comuns (rodas do pip, binários do GitHub).
  // Mesmas regras do Linux nativo: Modo de código confiável ligado pelo usuário e permissão termux em Permitir.

  var DISTRO_PM = {
    apt: {
      install: '[ -n "$(find /var/cache/apt/pkgcache.bin -mmin -720 2>/dev/null)" ] || apt-get -q update && apt-get install -y -q --no-install-recommends -- "$@"',
      remove: 'apt-get remove -y -q -- "$@"', update: 'apt-get -q update && apt-get -y -q upgrade', search: 'apt-cache search -- "$1"'
    },
    apk: { install: 'apk add --no-progress -- "$@"', remove: 'apk del --no-progress -- "$@"', update: 'apk upgrade -U --no-progress', search: 'apk search -v -- "$1"' },
    dnf: { install: 'dnf install -y -- "$@"', remove: 'dnf remove -y -- "$@"', update: 'dnf upgrade -y', search: 'dnf search -q -- "$1"' },
    pacman: { install: 'pacman -Sy --noconfirm --needed -- "$@"', remove: 'pacman -R --noconfirm -- "$@"', update: 'pacman -Syu --noconfirm', search: 'pacman -Ss -- "$1"' },
    zypper: { install: 'zypper --non-interactive install -- "$@"', remove: 'zypper --non-interactive remove -- "$@"', update: 'zypper --non-interactive update', search: 'zypper search -- "$1"' },
    xbps: { install: 'xbps-install -Sy -- "$@"', remove: 'xbps-remove -y -- "$@"', update: 'xbps-install -Syu', search: 'xbps-query -Rs "$1"' }
  };

  function distroHandle(info) {
    var name = info.name;
    function run(command, args, o) {
      if (args && !Array.isArray(args)) { o = args; args = []; }
      o = o || {};
      var p = { distro: name, command: String(command), args: (args || []).map(String), cwd: o.cwd, timeout: o.timeout, env: o.env, network: !!o.network, offline: !!o.offline, binary: !!o.binary, appFiles: !!o.appFiles };
      return withInput(p, o.stdin, 'stdin', 'stdinB64').then(function (q) { return call('termux.run', q); }).then(function (r) {
        if (o.binary) { r.stdout = b64ToBytes(r.stdoutB64 || ''); r.stderr = b64ToBytes(r.stderrB64 || ''); delete r.stdoutB64; delete r.stderrB64; }
        return r;
      });
    }
    function spawn(command, args, o) {
      if (args && !Array.isArray(args)) { o = args; args = []; }
      return internalSpawn(command, args, Object.assign({}, o, { distro: name }));
    }
    function pm(action, names, o) {
      var c = DISTRO_PM[info.manager];
      if (!c) return Promise.reject(new QuilError('unsupported', 'Gerenciador de pacotes não reconhecido nesta distribuição: use run()'));
      names = [].concat(names || []).map(String);
      var bad = names.filter(function (n) { return !/^[A-Za-z0-9@][A-Za-z0-9.+:_@\/=~-]{0,120}$/.test(n); });
      if (bad.length || (action !== 'update' && !names.length)) return Promise.reject(new QuilError('bad_args', bad.length ? 'Nome de pacote inválido: ' + bad[0].slice(0, 60) : 'Informe os pacotes'));
      return spawn('/bin/sh', ['-c', c[action], 'quil'].concat(names), { network: true, timeout: (o && o.timeout) || 1800000, signal: o && o.signal }).then(function (proc) {
        var text = '', dec = new TextDecoder();
        proc.on('data', function (b) { var t = dec.decode(b, { stream: true }); text = (text + t).slice(-200000); if (o && o.onoutput) o.onoutput(t); });
        return proc.done.then(function (r) {
          if (r.exitCode !== 0) throw new QuilError(r.timedOut ? 'timeout' : 'exit_nonzero', info.manager + ' terminou com código ' + r.exitCode + ': ' + text.trim().slice(-600));
          return { ok: true, output: text };
        });
      });
    }
    var h = {
      name: name, label: info.label, manager: info.manager, arch: info.arch, info: info,
      /** Programa com argumentos -> {ok, exitCode, stdout, stderr}. O mesmo formato de Quil.linux.run. */
      run: run,
      /** Script sh; os valores de o.args chegam como $1, $2... */
      sh: function (script, o) { return run('/bin/sh', ['-c', String(script), 'quil'].concat((o && o.args || []).map(String)), o); },
      spawn: spawn,
      /** Terminal de verdade (PTY) já dentro da distribuição; ligue num xterm.js. */
      terminal: function (o) {
        o = o || {};
        return internalSpawn(o.command ? '/bin/sh' : null, o.command ? ['-c', String(o.command)] : [], { distro: name, pty: true, cols: o.cols || 80, rows: o.rows || 24, cwd: o.cwd, env: o.env, network: o.network });
      },
      /** install(['python3', 'gcc'], {onoutput, timeout, signal}) pelo gerenciador da própria distribuição. */
      install: function (names, o) { return pm('install', names, o); },
      uninstall: function (names, o) { return pm('remove', names, o); },
      update: function (o) { return pm('update', [], o); },
      search: function (word, o) { return pm('search', [word], o).then(function (r) { return r.output; }); },
      readFile: function (path, o) { return call('termux.internal.readFile', { distro: name, path: String(path), maxBytes: (o && o.maxBytes) || 8 * 1024 * 1024 }).then(function (r) { return b64ToBytes(r.b64); }); },
      writeFile: function (path, data) { return toBytes(data).then(function (u8) { return call('termux.internal.writeFile', { distro: name, path: String(path), b64: bytesToB64(u8) }); }); },
      /** Programas que ficam rodando (um servidor, um banco); acompanhados e encerrados pelo Quil. */
      services: {
        start: function (n, command, o) { return call('termux.internal.service.start', { distro: name, name: String(n), command: String(command), cwd: o && o.cwd, env: o && o.env, network: !!(o && o.network) }); },
        status: function (n) { return call('termux.internal.service.status', { name: String(n) }); },
        logs: function (n, lines) { return call('termux.internal.service.logs', { distro: name, name: String(n), lines: lines || 200 }).then(function (r) { return r.text; }); },
        stop: function (n) { return call('termux.internal.service.stop', { name: String(n) }); }
      },
      /** Bytes ocupados no aparelho. */
      usage: function () { return call('distro.usage', { name: name }).then(function (r) { return r.bytes; }); },
      /** Apaga a distribuição inteira (o usuário confirma). */
      remove: function () { return call('distro.remove', { name: name }); }
    };
    return h;
  }

  /**
   * Abre uma distribuição, instalando na primeira vez (o usuário confirma):
   * `const u = await Quil.linux.distro('ubuntu', {onprogress: p => ...}); await u.install(['python3-numpy']); await u.run('python3', ['x.py'])`.
   * id: 'ubuntu', 'ubuntu-24.04', 'debian', 'alpine', 'fedora', 'arch', 'opensuse', 'kali', 'void' ou um id de available() ('debian/trixie').
   * o: {name (para ter mais de uma), url + sha256 (imagem .tar.gz/.tar.xz própria), onprogress({phase, bytes, total}), signal}
   */
  function distro(id, o) {
    o = o || {};
    var name = String(o.name || id || '').toLowerCase().replace(/\//g, '-');
    return (/^quil-/.test(name) ? call('distro.list', { name: name }).then(function (r) { return r.distros; }) : distro.list()).then(function (l) {
      var have = l.filter(function (d) { return d.name === name; })[0];
      if (have) return distroHandle(have);
      return call('distro.install', { id: String(id || ''), name: name, url: o.url, sha256: o.sha256 }).then(function (r) {
        if (r.already) return distro(id, o);
        return new Promise(function (ok, no) {
          listen(r.sid, function (ev, d) {
            if (ev === 'distro.progress') { if (o.onprogress) o.onprogress({ phase: d.phase, bytes: d.bytes, total: d.total }); }
            else if (ev === 'distro.done') { unlisten(r.sid); ok(distroHandle(d)); }
            else if (ev === 'distro.error') { unlisten(r.sid); no(new QuilError(d.code, d.message)); }
            else if (ev === 'stream.revoked') { unlisten(r.sid); no(new QuilError('permission_revoked', 'Permissão retirada durante a instalação', d.permission)); }
          });
          if (o.signal) o.signal.addEventListener('abort', function () { closeStream(r.sid); unlisten(r.sid); no(new QuilError('cancelled', 'Cancelado')); }, { once: true });
        });
      });
    });
  }
  /** Instaladas neste app: [{name, id, label, manager, arch, installedAt}] — sem permissão. */
  distro.list = function () { return call('distro.list').then(function (r) { return r.distros; }); };
  /** O que dá para instalar neste processador: [{id, label, bytes, source}]. */
  distro.available = function () { return call('distro.available').then(function (r) { return r.images; }); };
  ext.linux.distro = distro;

