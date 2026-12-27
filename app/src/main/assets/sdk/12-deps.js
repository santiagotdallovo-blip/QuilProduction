  // ============================================================ gerenciador universal de dependências (V5 §08)
  // Quil.packages.inventory / lock / verify / restore / conflicts / licenses / cache.
  // Camadas: pip (ambiente Python só do app) e npm (pasta só do app) têm lock com hash e voltam OFFLINE a partir do
  // depósito de rodas e do cache npm do app; pkg (Termux nativo) e apk (Linux interno) são os pacotes do sistema do
  // Linux do app. Nada é compartilhado entre apps: o depósito, os caches e os ambientes são sempre de um app só.

  var DEPS = (function () {
    var LOCK_FORMAT = 'quil-lock/2';
    var INVENTORY_FORMAT = 'quil-inventory/1';
    var MANAGERS = ['pip', 'npm', 'pkg', 'apk'];
    var STORE_QUOTA = 512 * 1024 * 1024; // depósito de rodas de um app

    // ---------------------------------------------------------------- utilidades puras

    function canonical(v) {
      if (Array.isArray(v)) return '[' + v.map(canonical).join(',') + ']';
      if (v && typeof v === 'object') {
        return '{' + Object.keys(v).sort().filter(function (k) { return v[k] !== undefined; })
          .map(function (k) { return JSON.stringify(k) + ':' + canonical(v[k]); }).join(',') + '}';
      }
      return JSON.stringify(v === undefined ? null : v);
    }

    function sha256Hex(text) {
      return crypto.subtle.digest('SHA-256', new TextEncoder().encode(text)).then(function (buf) {
        return Array.prototype.map.call(new Uint8Array(buf), function (b) { return ('0' + b.toString(16)).slice(-2); }).join('');
      });
    }

    function entryKey(e) { return e.manager + ':' + e.name + '@' + e.version + (e.path ? '#' + e.path : ''); }

    function sortEntries(list) {
      return list.slice().sort(function (a, b) {
        var x = a.manager + '\u0000' + String(a.name).toLowerCase() + '\u0000' + a.version + '\u0000' + (a.path || '');
        var y = b.manager + '\u0000' + String(b.name).toLowerCase() + '\u0000' + b.version + '\u0000' + (b.path || '');
        return x < y ? -1 : x > y ? 1 : 0;
      });
    }

    function lockBody(lock) { return { format: lock.format, engine: lock.engine, entries: lock.entries, npm: lock.npm || null }; }
    function lockDigest(lock) { return sha256Hex(canonical(lockBody(lock))).then(function (h) { return 'sha256:' + h; }); }

    function depsError(code, message, details) {
      var e = QuilError(code, message);
      if (details !== undefined) e.details = details;
      return e;
    }

    // ---------------------------------------------------------------- licenças

    var ALIASES = {
      'mit license': 'MIT', 'the mit license': 'MIT', 'expat': 'MIT', 'isc license': 'ISC', 'isc license (iscl)': 'ISC', 'iscl': 'ISC',
      'apache software license': 'Apache-2.0', 'apache license 2.0': 'Apache-2.0', 'apache license, version 2.0': 'Apache-2.0',
      'apache 2.0': 'Apache-2.0', 'apache2': 'Apache-2.0', 'apache-2': 'Apache-2.0',
      'new bsd license': 'BSD-3-Clause', 'modified bsd license': 'BSD-3-Clause', 'simplified bsd license': 'BSD-2-Clause',
      'bsd': 'LicenseRef-BSD', 'bsd license': 'LicenseRef-BSD',
      'python software foundation license': 'PSF-2.0', 'psf': 'PSF-2.0', 'psfl': 'PSF-2.0', 'python-2.0': 'PSF-2.0',
      'mozilla public license 2.0 (mpl 2.0)': 'MPL-2.0', 'mpl 2.0': 'MPL-2.0', 'mpl-2.0': 'MPL-2.0',
      'zlib/libpng license': 'Zlib', 'zlib license': 'Zlib', 'public domain': 'LicenseRef-PublicDomain', 'the unlicense (unlicense)': 'Unlicense',
      'unlicense': 'Unlicense', 'cc0': 'CC0-1.0', 'artistic': 'Artistic-2.0'
    };

    /** 'GPL-3+' -> 'GPL-3.0-or-later'; 'LGPL-2.1' -> 'LGPL-2.1-only'... (só quando o texto diz a versão) */
    function gnuId(token) {
      var m = /^(a|l)?gpl[-\s]?v?(\d(?:\.\d)?)(\+|[-\s]or[-\s]later|[-\s]only)?$/i.exec(token);
      if (!m) return null;
      var family = (m[1] ? m[1].toUpperCase() : '') + 'GPL';
      var version = m[2].indexOf('.') < 0 ? m[2] + '.0' : m[2];
      var suffix = m[3] ? (/^\+|later/i.test(m[3]) ? '-or-later' : '-only') : '';
      return family + '-' + version + suffix;
    }

    function normalizeToken(raw) {
      var t = String(raw || '').trim();
      if (!t) return '';
      var paren = /\(([A-Za-z0-9.+-]{2,30})\)\s*$/.exec(t);
      var low = t.toLowerCase().replace(/\s+/g, ' ');
      if (ALIASES[low]) return ALIASES[low];
      var gnu = gnuId(t) || (paren && gnuId(paren[1]));
      if (gnu) return gnu;
      if (paren && /^[A-Za-z0-9.+-]+$/.test(paren[1]) && /[-0-9]/.test(paren[1]) && ALIASES[paren[1].toLowerCase()] === undefined && low.indexOf('license') >= 0) return paren[1];
      return t;
    }

    // [expressão regular sobre o id em minúsculas, classe]; a ordem importa (exceções antes da GPL)
    var CLASS_RULES = [
      [/^(unlicense|cc0-1\.0|licenseref-publicdomain|public-domain)$/, 'public-domain'],
      [/^(agpl-.*|sspl-.*)$/, 'network-copyleft'],
      [/^a?l?gpl-[^ ]+ with .*exception/, 'weak-copyleft'],
      [/^(lgpl-.*|mpl-.*|epl-.*|cddl-.*|eupl-.*|cecill-.*|osl-.*|ms-rl|cpl-.*)$/, 'weak-copyleft'],
      [/^(gpl-.*)$/, 'strong-copyleft'],
      [/^(mit|mit-0|x11|isc|zlib|0bsd|bsl-1\.0|wtfpl|postgresql|ijg|tcl|ncsa|openssl|curl|hpnd|libpng.*|libtiff|ssleay|artistic-.*|bsd-[0-9]-clause.*|bzip2-.*|apache-.*|psf-.*|python-.*|blueoak-.*|unicode-.*|ofl-.*|boost.*|licenseref-bsd)$/, 'permissive']
    ];
    var RANK = { 'public-domain': 0, permissive: 1, 'weak-copyleft': 2, 'strong-copyleft': 3, 'network-copyleft': 4, unknown: 5 };

    function classOf(id) {
      var low = String(id).toLowerCase();
      for (var i = 0; i < CLASS_RULES.length; i++) if (CLASS_RULES[i][0].test(low)) return CLASS_RULES[i][1];
      return 'unknown';
    }

    /** Divide "A OR (B AND C)" no nível mais externo. */
    function splitTop(expr, word) {
      var out = [], depth = 0, cur = '', re = new RegExp('^\\s+' + word + '\\s+', 'i');
      for (var i = 0; i < expr.length; i++) {
        var ch = expr[i];
        if (ch === '(') depth++;
        if (ch === ')') depth--;
        if (depth === 0 && ch === ' ') {
          var m = re.exec(expr.slice(i));
          if (m) { out.push(cur); cur = ''; i += m[0].length - 1; continue; }
        }
        cur += ch;
      }
      out.push(cur);
      return out;
    }

    /** -> {expression, ids, class} (class: permissive | weak-copyleft | strong-copyleft | network-copyleft | public-domain | unknown) */
    function normalizeLicense(raw) {
      var text = String(raw == null ? '' : raw).trim();
      if (!text || text.length > 300) return { expression: text.slice(0, 80), ids: [], class: 'unknown' };
      var ids = [];
      function one(expr) {
        expr = expr.trim();
        while (expr[0] === '(' && expr[expr.length - 1] === ')' && splitTop(expr.slice(1, -1), 'OR').length >= 1 && balanced(expr.slice(1, -1))) expr = expr.slice(1, -1).trim();
        var ors = splitTop(expr, 'OR');
        if (ors.length > 1) return ors.map(one).reduce(function (a, b) { return RANK[b] < RANK[a] ? b : a; }); // escolha do licenciado: a mais permissiva
        var ands = splitTop(expr, 'AND');
        if (ands.length > 1) return ands.map(one).reduce(function (a, b) { return RANK[b] > RANK[a] ? b : a; }); // todas valem: a mais restritiva
        var withs = expr.split(/\s+WITH\s+/i);
        var id = normalizeToken(withs[0]);
        if (withs.length > 1) id = id + ' WITH ' + withs[1];
        // texto livre de metadados ("GNU General Public License v3 (GPLv3)", "MIT/X11"): tenta as palavras conhecidas
        var cls = classOf(id);
        if (cls === 'unknown' && /[ /,;]/.test(id)) {
          var parts = id.split(/[ /,;]+/).map(normalizeToken).filter(function (p) { return classOf(p) !== 'unknown'; });
          if (parts.length === 1) { id = parts[0]; cls = classOf(id); }
        }
        ids.push(id);
        return cls;
      }
      function balanced(s) { var d = 0; for (var i = 0; i < s.length; i++) { if (s[i] === '(') d++; if (s[i] === ')') { d--; if (d < 0) return false; } } return d === 0; }
      var klass = one(text);
      return { expression: text, ids: ids, class: klass };
    }

    // ---------------------------------------------------------------- lock: validação e compatibilidade

    function validateLock(lock) {
      if (!lock || typeof lock !== 'object') return 'o lock precisa ser um objeto';
      if (lock.format !== LOCK_FORMAT) return 'formato ' + String(lock.format) + ' (esperado ' + LOCK_FORMAT + ')';
      if (!Array.isArray(lock.entries)) return 'entries precisa ser uma lista';
      if (!lock.engine || typeof lock.engine !== 'object') return 'engine ausente';
      for (var i = 0; i < lock.entries.length; i++) {
        var e = lock.entries[i];
        if (!e || MANAGERS.indexOf(e.manager) < 0) return 'entrada ' + i + ': gerenciador desconhecido';
        if (typeof e.name !== 'string' || !e.name || typeof e.version !== 'string' || !e.version) return 'entrada ' + i + ': nome e versão são obrigatórios';
        if (e.manager === 'pip' && e.artifact && (!/^[0-9a-f]{64}$/.test(e.artifact.sha256 || '') || !/^[\w.+-]+\.whl$/.test(e.artifact.file || ''))) return 'entrada pip ' + e.name + ': artifact inválido';
        if (e.manager === 'npm' && e.integrity && !/^sha(256|384|512)-[A-Za-z0-9+/=]+$/.test(e.integrity)) return 'entrada npm ' + e.name + ': integrity inválido';
      }
      if (lock.entries.some(function (e) { return e.manager === 'npm'; }) && (!lock.npm || !lock.npm.packageLock || !lock.npm.packageJson)) return 'entradas npm sem o package.json/package-lock.json';
      return null;
    }

    /** Problemas de compatibilidade do lock com o motor de agora (antes de mexer em qualquer coisa). */
    function compatProblems(lock, now) {
      var out = [];
      lock.entries.forEach(function (e) {
        if (e.manager === 'pkg' && now.libc !== 'bionic') out.push({ code: 'engine_mismatch', manager: 'pkg', name: e.name, detail: 'pacote do ambiente antigo (Termux) e este app roda na Alpine' });
        if (e.manager === 'apk' && now.libc !== 'musl') out.push({ code: 'engine_mismatch', manager: 'apk', name: e.name, detail: 'pacote da Alpine e este app roda no ambiente antigo (Termux)' });
        if ((e.manager === 'pkg' || e.manager === 'apk') && e.arch && ['all', 'noarch'].indexOf(e.arch) < 0 && now.arch && e.arch !== now.arch && lock.engine.kind === now.kind) {
          out.push({ code: 'abi_mismatch', manager: e.manager, name: e.name, expected: e.arch, actual: now.arch, detail: 'arquitetura do pacote ' + e.arch + ', deste aparelho ' + now.arch });
        }
        if (e.manager === 'pip' && e.artifact && e.artifact.pure === false) {
          if (lock.engine.pythonAbi && now.pythonAbi && lock.engine.pythonAbi !== now.pythonAbi) out.push({ code: 'abi_mismatch', manager: 'pip', name: e.name, expected: lock.engine.pythonAbi, actual: now.pythonAbi, detail: 'roda compilada para ' + lock.engine.pythonAbi });
          else if (lock.engine.pythonPlatform && now.pythonPlatform && lock.engine.pythonPlatform !== now.pythonPlatform) out.push({ code: 'abi_mismatch', manager: 'pip', name: e.name, expected: lock.engine.pythonPlatform, actual: now.pythonPlatform, detail: 'roda compilada para ' + lock.engine.pythonPlatform });
        }
        if (e.manager === 'npm') {
          if (e.os && e.os.length && now.nodePlatform && e.os.indexOf(now.nodePlatform) < 0 && e.os.indexOf('!' + now.nodePlatform) < 0 && !e.os.every(function (x) { return x[0] === '!'; })) out.push({ code: 'abi_mismatch', manager: 'npm', name: e.name, expected: e.os.join(','), actual: now.nodePlatform, detail: 'o pacote só roda em ' + e.os.join(', ') });
          if (e.cpu && e.cpu.length && now.nodeArch && e.cpu.indexOf(now.nodeArch) < 0 && !e.cpu.every(function (x) { return x[0] === '!'; })) out.push({ code: 'abi_mismatch', manager: 'npm', name: e.name, expected: e.cpu.join(','), actual: now.nodeArch, detail: 'o pacote só roda em ' + e.cpu.join(', ') });
        }
        if (e.manager === 'pip' && !e.artifact) out.push({ code: 'build_blocked', manager: 'pip', name: e.name, detail: 'sem roda conferida por hash no lock (foi instalado do código-fonte ou a roda não pôde ser obtida); a restauração só usa rodas' });
      });
      return out;
    }

    function licensePolicyProblems(lock, policy) {
      if (!policy) return [];
      var deny = (policy.deny || []).map(function (x) { return String(x).toLowerCase(); });
      var out = [];
      lock.entries.forEach(function (e) {
        var l = normalizeLicense(e.license);
        var hit = deny.indexOf(l.class) >= 0 || l.ids.some(function (id) { return deny.indexOf(id.toLowerCase()) >= 0; });
        if (hit) out.push({ code: 'license_denied', manager: e.manager, name: e.name, detail: 'licença ' + (e.license || '?') + ' (' + l.class + ') recusada pela política' });
        else if (l.class === 'unknown' && policy.allowUnknown === false) out.push({ code: 'license_denied', manager: e.manager, name: e.name, detail: 'licença desconhecida recusada pela política' });
      });
      return out;
    }

    // ---------------------------------------------------------------- leitura das saídas dos scripts

    function parseJson(text, what) {
      var lines = String(text || '').trim().split('\n').filter(Boolean);
      for (var i = lines.length - 1; i >= 0; i--) {
        try { return JSON.parse(lines[i]); } catch (e) { /* tenta a linha de cima (avisos antes do JSON) */ }
      }
      throw depsError('deps_failed', what + ': saída inesperada: ' + String(text || '').slice(0, 200));
    }

    /** O banco do apk (só as linhas de identificação) com o world na frente -> [{name, version, arch, license, origin, checksum, size, installedSize, url, direct}] */
    function parseApk(text) {
      var parts = String(text || '').split('\n##\n'), world = {};
      (parts[0] || '').split(/\s+/).forEach(function (w) { if (w) world[w.replace(/[=<>~].*$/, '')] = true; });
      return (parts[1] || '').split('\n\n').map(function (block) {
        var f = {};
        block.split('\n').forEach(function (l) { if (l[1] === ':' && !(l[0] in f)) f[l[0]] = l.slice(2); });
        return f.P && { name: f.P, version: f.V || '', arch: f.A || '', license: f.L || '', origin: f.o || f.P, checksum: f.C || '', size: +f.S || 0, installedSize: +f.I || 0, url: f.U || '', direct: !!world[f.P] };
      }).filter(Boolean).sort(function (a, b) { return a.name < b.name ? -1 : 1; });
    }

    /** O fim da saída de sys_apk.sh: nome e versão do que a instalação do Linux trouxe -> {nome: versão} */
    function parseApkBase(text) {
      var m = {};
      (String(text || '').split('\n##\n')[2] || '').split('\n').forEach(function (l) { var p = l.split('\t'); if (p[1]) m[p[0]] = p[1]; });
      return m;
    }

    /** Linhas TSV de sys_dpkg.sh -> {base, rows[]} */
    function parseDpkg(text) {
      var base = '', rows = [];
      String(text || '').split('\n').forEach(function (line) {
        if (!line) return;
        if (line.indexOf('#base\t') === 0) { base = line.slice(6).trim(); return; }
        var c = line.split('\t');
        if (c.length < 11) return;
        rows.push({
          name: c[0], version: c[1], arch: c[2], installedKiB: +c[3] || 0, direct: c[4] === '1', sha256: /^[0-9a-f]{64}$/.test(c[5]) ? c[5] : null,
          file: c[6] || null, size: +c[7] || 0, license: c[8] === 'desconhecida' ? '' : c[8], licenseSource: c[9], layer: c[10]
        });
      });
      return { base: base, rows: rows };
    }

    function parsePipCheck(text) {
      var out = [];
      String(text || '').split('\n').forEach(function (l) {
        var m = /^(\S+) (\S+) requires (.+?), which is not installed\.?$/.exec(l.trim());
        if (m) { out.push({ manager: 'pip', kind: 'missing', package: m[1], version: m[2], requirement: m[3], detail: l.trim() }); return; }
        m = /^(\S+) (\S+) has requirement (.+?), but you have (.+?)\.?$/.exec(l.trim());
        if (m) out.push({ manager: 'pip', kind: 'version', package: m[1], version: m[2], requirement: m[3], installed: m[4], detail: l.trim() });
      });
      return out;
    }

    function parseNpmProblems(text) {
      try {
        var j = JSON.parse(String(text).trim());
        return (j.problems || []).map(function (p) {
          var kind = /^(\w+):/.exec(p);
          return { manager: 'npm', kind: kind ? kind[1] : 'problem', detail: String(p).slice(0, 300) };
        });
      } catch (e) { return []; }
    }

    /** Saída de `npm audit signatures`: verificadas, inválidas e ausentes (rc 0 = nenhuma inválida). */
    function parseNpmSignatures(section) {
      if (!section || section.rc === 'skip') return { status: 'absent', detail: 'sem pacotes npm instalados pelo app' };
      var text = section.text || '', count = function (re) { var m = re.exec(text); return m ? parseInt(m[1], 10) : 0; };
      var verified = count(/(\d+) packages? ha(?:s|ve) (?:a )?verified registry signatures?/);
      var invalid = count(/(\d+) packages? ha(?:s|ve) (?:an )?invalid registry signatures?/);
      var missing = count(/(\d+) packages? ha(?:s|ve) (?:a )?missing registry signatures?/);
      var attested = count(/(\d+) packages? ha(?:s|ve) (?:a )?verified attestations?/);
      var audited = count(/audited (\d+) packages?/);
      if (invalid > 0 || (section.rc !== '0' && /invalid|mismatch|EINTEGRITY/i.test(text))) return { status: 'invalid', audited: audited, verified: verified, invalid: invalid, missing: missing, attested: attested, detail: text.slice(0, 600) };
      if (section.rc !== '0') return { status: 'unavailable', detail: text.replace(/\s+/g, ' ').slice(0, 300) || 'npm audit signatures falhou (sem internet?)' };
      return { status: verified + missing > 0 && missing === 0 ? 'verified' : (verified > 0 ? 'partial' : 'unsigned'), audited: audited, verified: verified, invalid: 0, missing: missing, attested: attested };
    }

    /** Linhas "chave=valor" das seções ##apt e ##apk: o índice do repositório é assinado e as chaves estão instaladas? */
    function parseSystemSignatures(section, kind) {
      if (!section || section.rc === 'skip') return { status: 'absent', detail: kind + ' não existe neste Linux' };
      var kv = {};
      String(section.text || '').split('\n').forEach(function (l) { var m = /^(\w+)=(\d+)$/.exec(l.trim()); if (m) kv[m[1]] = parseInt(m[2], 10); });
      if (kind === 'apt') {
        var insecure = kv.insecure > 0;
        return { status: insecure ? 'insecure' : (kv.inrelease > 0 && kv.keys > 0 ? 'signed-index' : 'unknown'), signedIndexes: kv.inrelease || 0, keys: kv.keys || 0, insecureOptions: kv.insecure || 0,
          detail: 'o apt só instala o que bate com o SHA256 do índice, e o índice (InRelease) é conferido com as chaves do repositório' };
      }
      return { status: kv.untrusted > 0 ? 'insecure' : (kv.keys > 0 ? 'signed-index' : 'unknown'), keys: kv.keys || 0, insecureOptions: kv.untrusted || 0, detail: 'o apk confere os pacotes com as chaves de /etc/apk/keys' };
    }

    function sections(text) {
      var out = {}, cur = null;
      String(text || '').split('\n').forEach(function (l) {
        var m = /^##(\w+)$/.exec(l);
        if (m) { cur = m[1]; out[cur] = []; return; }
        if (cur) out[cur].push(l);
      });
      Object.keys(out).forEach(function (k) {
        var lines = out[k], rc = null;
        for (var i = lines.length - 1; i >= 0; i--) { var m = /^rc=(\w+)$/.exec(lines[i]); if (m) { rc = m[1]; lines.splice(i, 1); break; } }
        out[k] = { rc: rc, text: lines.join('\n') };
      });
      return out;
    }

    return {
      LOCK_FORMAT: LOCK_FORMAT, INVENTORY_FORMAT: INVENTORY_FORMAT, MANAGERS: MANAGERS, STORE_QUOTA: STORE_QUOTA,
      canonical: canonical, sha256Hex: sha256Hex, entryKey: entryKey, sortEntries: sortEntries, lockDigest: lockDigest, depsError: depsError,
      normalizeLicense: normalizeLicense, classOf: classOf, validateLock: validateLock, compatProblems: compatProblems,
      licensePolicyProblems: licensePolicyProblems, parseJson: parseJson, parseDpkg: parseDpkg, parseApk: parseApk, parseApkBase: parseApkBase, parsePipCheck: parsePipCheck,
      parseNpmProblems: parseNpmProblems, sections: sections, parseNpmSignatures: parseNpmSignatures, parseSystemSignatures: parseSystemSignatures
    };
  })();

  if (typeof __quilTest !== 'undefined') __quilTest.deps = DEPS;

  // ------------------------------------------------------------------ execução nos motores

  function depsContext() {
    return Promise.all([myAppId(), linuxChoice()]).then(function (r) {
      var dpkg = r[1].packages === 'dpkg'; r[1] = r[1].backend;
      if (r[1] !== 'quil' && r[1] !== 'termux-internal') throw QuilError('unsupported', 'Dependências: só no Linux interno do Quil (permissão linux) e no Linux nativo (Modo de código confiável com termux)');
      return { id: r[0], kind: r[1], system: dpkg ? 'pkg' : 'apk' }; // quem cuida dos pacotes do sistema
    });
  }

  function depsRun(script, args, o) {
    return ext.linux.exec(script, Object.assign({ timeout: 300000 }, o, { args: args })).then(function (r) { return failIfError(r, 'dependências'); });
  }

  /** Executa com uma carga JSON no stdin (por arquivo se for grande, por causa do limite do stdin). */
  function depsRunWithPayload(script, args, payload, o) {
    var text = typeof payload === 'string' ? payload : JSON.stringify(payload);
    if (text.length < 120000) return ext.linux.exec(script, Object.assign({ timeout: 300000 }, o, { args: args, stdin: text }));
    var file;
    return ext.linux.workspace('deps').then(function (dir) {
      file = dir + '/payload-' + randomToken(4) + '.json';
      return ext.linux.writeFile(file, text);
    }).then(function () {
      return ext.linux.exec('exec <"$1"; shift\n' + script, Object.assign({ timeout: 300000 }, o, { args: [file].concat(args) }));
    }).then(function (r) {
      return ext.linux.exec('rm -f "$1"', { args: [file], timeout: 20000 }).then(function () { return r; }, function () { return r; });
    });
  }

  function describeEngine(c) {
    return depsRun(DEPS_SCRIPTS['engine_info.sh'], [c.id, c.kind], { timeout: 60000 }).then(function (r) { return DEPS.parseJson(r.stdout, 'motor'); });
  }

  function collectPip(c) {
    var script = 'V="$HOME/quil/$1/venv/bin/python"; [ -x "$V" ] || { echo \'{"missing":true}\'; exit 0; }\nexec "$V" -I -c "$2"';
    return depsRun(script, [c.id, DEPS_SCRIPTS['pip_collect.py']], { timeout: 120000 }).then(function (r) { return DEPS.parseJson(r.stdout, 'pip'); });
  }

  function collectNpm(c, full) {
    var script = 'command -v node >/dev/null 2>&1 || { echo \'{"missing":true}\'; exit 0; }\nD="$HOME/quil/$1/node"; [ -d "$D" ] || { echo \'{"missing":true}\'; exit 0; }\nexec node -e "$2" -- "$D" "$3"';
    return depsRun(script, [c.id, DEPS_SCRIPTS['npm_collect.js'], full ? 'full' : ''], { timeout: 120000 }).then(function (r) { return DEPS.parseJson(r.stdout, 'npm'); });
  }

  /** Pacotes do sistema do Linux do app -> lista de entradas normalizadas (com a camada: bootstrap/base ou app). */
  function collectSystem(c) {
    if (c.system === 'pkg') {
      return depsRun(DEPS_SCRIPTS['sys_dpkg.sh'], [], { timeout: 180000 }).then(function (r) {
        var p = DEPS.parseDpkg(r.stdout);
        return p.rows.map(function (x) {
          return {
            manager: 'pkg', name: x.name, version: x.version, arch: x.arch, direct: x.direct, layer: x.layer, scope: 'app',
            license: x.license, licenseSource: x.licenseSource, sha256: x.sha256, size: x.size, installedKiB: x.installedKiB,
            origin: x.file && p.base ? p.base.replace(/\/?$/, '/') + x.file : null
          };
        });
      });
    }
    // o que já veio pronto: na máquina virtual, a lista da imagem; no Linux do Quil, a que a instalação gravou (vem no próprio inventário)
    var baseline = c.kind === 'termux-internal' ? Promise.resolve(null) : fetch('/_quil/linux/pacotes.json').then(function (r) { return r.ok ? r.json() : []; }, function () { return []; })
      .then(function (list) { var m = {}; (Array.isArray(list) ? list : []).forEach(function (p) { m[p.nome] = p.versao; }); return m; });
    return Promise.all([depsRun(DEPS_SCRIPTS['sys_apk.sh'], [], { timeout: 120000 }), baseline]).then(function (r) {
      var base = r[1] || DEPS.parseApkBase(r[0].stdout);
      return DEPS.parseApk(r[0].stdout).map(function (x) {
        return {
          manager: 'apk', name: x.name, version: x.version, arch: x.arch, direct: x.direct, scope: 'app',
          layer: base[x.name] === x.version ? 'base' : (Object.keys(base).length ? 'app' : 'desconhecida'),
          license: x.license, origin: x.origin, checksum: x.checksum || null, size: x.size, installedKiB: Math.round((x.installedSize || 0) / 1024)
        };
      });
    });
  }

  function pipEntries(pip) {
    return (pip.packages || []).map(function (p) {
      return {
        manager: 'pip', name: p.name, version: p.version, direct: !!p.direct, base: !!p.base, scope: 'app', license: p.license || '',
        requires: p.requires, origin: p.url || 'https://pypi.org/project/' + encodeURIComponent(p.name) + '/' + encodeURIComponent(p.version) + '/',
        abi: { tags: p.tags, pure: !!p.pure }
      };
    });
  }

  function npmEntries(npm) {
    return (npm.packages || []).map(function (p) {
      return {
        manager: 'npm', name: p.name, version: p.version, path: p.path, direct: !!p.direct, dev: !!p.dev, optional: !!p.optional, scope: 'app',
        license: p.license || '', origin: p.resolved || null, integrity: p.integrity || null, installScript: !!p.installScript, os: p.os, cpu: p.cpu
      };
    });
  }

  function withClasses(entries) {
    entries.forEach(function (e) { e.licenseClass = DEPS.normalizeLicense(e.license).class; });
    return entries;
  }

  function wantManagers(o, all) {
    var list = o && o.managers ? [].concat(o.managers) : all;
    var bad = list.filter(function (m) { return DEPS.MANAGERS.indexOf(m) < 0; })[0];
    if (bad !== undefined) throw QuilError('bad_args', 'managers: pip, npm, pkg ou apk (recebi ' + bad + ')');
    return list;
  }

  // ------------------------------------------------------------------ inventário

  function depsInventory(o) {
    o = o || {};
    return depsContext().then(function (c) {
      var system = c.system;
      var want = wantManagers(o, ['pip', 'npm', system]);
      var jobs = [describeEngine(c),
        want.indexOf('pip') >= 0 ? collectPip(c) : Promise.resolve(null),
        want.indexOf('npm') >= 0 ? collectNpm(c, false) : Promise.resolve(null),
        want.indexOf(system) >= 0 ? collectSystem(c) : Promise.resolve(null)];
      return Promise.all(jobs).then(function (r) {
        var entries = [], notes = [];
        if (r[1] && !r[1].missing) entries = entries.concat(pipEntries(r[1]));
        else if (r[1]) notes.push({ manager: 'pip', note: 'sem ambiente pip neste app (Quil.packages.install([...], {manager: "pip"}) cria)' });
        if (r[2] && !r[2].missing) entries = entries.concat(npmEntries(r[2]));
        else if (r[2]) notes.push({ manager: 'npm', note: 'sem pasta npm neste app (ou sem Node instalado)' });
        if (r[3]) entries = entries.concat(r[3]);
        withClasses(entries);
        var totals = { all: entries.length };
        DEPS.MANAGERS.forEach(function (m) { totals[m] = entries.filter(function (e) { return e.manager === m; }).length; });
        return { format: DEPS.INVENTORY_FORMAT, createdAt: new Date().toISOString(), app: c.id, engine: r[0], entries: DEPS.sortEntries(entries), totals: totals, notes: notes };
      });
    });
  }

  // ------------------------------------------------------------------ lock

  function depsLock(o) {
    o = o || {};
    return depsContext().then(function (c) {
      var system = c.system;
      var want = wantManagers(o, ['pip', 'npm', system]);
      return Promise.all([describeEngine(c),
        want.indexOf('pip') >= 0 ? collectPip(c) : Promise.resolve(null),
        want.indexOf('npm') >= 0 ? collectNpm(c, true) : Promise.resolve(null),
        want.indexOf(system) >= 0 ? collectSystem(c) : Promise.resolve(null)]).then(function (r) {
        var engineInfo = r[0], warnings = [], entries = [], npmFiles = null;
        var pipList = r[1] && !r[1].missing ? pipEntries(r[1]).filter(function (e) { return !e.base; }) : [];
        var storeStep = Promise.resolve();
        if (pipList.length) {
          storeStep = depsRunWithPayload(DEPS_SCRIPTS['pip_store.sh'], [c.id, DEPS_SCRIPTS['pip_store.py'], 'lock'],
            { offline: !!o.offline, entries: pipList.map(function (e) { return { name: e.name, version: e.version }; }) }, { timeout: 900000 })
            .then(function (x) {
              var res = DEPS.parseJson(x.stdout, 'depósito pip');
              var by = {};
              (res.results || []).forEach(function (a) { by[a.name.toLowerCase() + '@' + a.version] = a; });
              pipList.forEach(function (e) {
                var a = by[e.name.toLowerCase() + '@' + e.version];
                if (a) e.artifact = { file: a.file, sha256: a.sha256, tags: a.tags, pure: a.pure };
                else e.artifact = null;
              });
              (res.problems || []).forEach(function (p) { warnings.push({ code: p.code, manager: 'pip', name: p.name, version: p.version, detail: p.detail }); });
            });
        }
        return storeStep.then(function () {
          entries = entries.concat(pipList);
          if (r[2] && !r[2].missing) {
            var n = npmEntries(r[2]);
            if (r[2].hasLock && r[2].packageLock && r[2].packageJson) npmFiles = { packageJson: r[2].packageJson, packageLock: r[2].packageLock };
            else if (n.length) warnings.push({ code: 'lock_invalid', manager: 'npm', detail: 'a pasta npm não tem package-lock.json; as entradas npm não podem ser restauradas' });
            entries = entries.concat(npmFiles ? n : []);
          }
          if (r[3]) {
            var sys = r[3].filter(function (e) { return e.layer === 'app'; });
            if (r[3].length && r[3].every(function (e) { return e.layer === 'desconhecida'; })) warnings.push({ code: 'baseline_missing', manager: system, detail: 'este Linux foi criado antes da linha de base do bootstrap: os pacotes do sistema ficaram fora do lock' });
            entries = entries.concat(sys.map(function (e) { var x = Object.assign({}, e); delete x.layer; delete x.installedKiB; return x; }));
          }
          entries = DEPS.sortEntries(withClasses(entries.map(function (e) { var x = Object.assign({}, e); delete x.base; delete x.requires; return x; })));
          var lock = { format: DEPS.LOCK_FORMAT, createdAt: new Date().toISOString(), app: c.id, engine: engineInfo, entries: entries };
          if (npmFiles) lock.npm = npmFiles;
          return DEPS.lockDigest(lock).then(function (d) { lock.digest = d; lock.warnings = warnings; return lock; });
        });
      });
    });
  }

  // ------------------------------------------------------------------ verificação

  function depsCheckDigest(lock) {
    return DEPS.lockDigest(lock).then(function (d) { return !lock.digest || lock.digest === d ? null : { code: 'lock_tampered', detail: 'o digest do lock não confere com o conteúdo (esperado ' + lock.digest + ', calculado ' + d + ')' }; });
  }

  function depsVerify(lock, o) {
    o = o || {};
    var invalid = DEPS.validateLock(lock);
    if (invalid) return Promise.reject(DEPS.depsError('lock_invalid', 'Lock inválido: ' + invalid));
    return depsContext().then(function (c) {
      var managers = DEPS.MANAGERS.filter(function (m) { return lock.entries.some(function (e) { return e.manager === m; }); });
      var system = c.system;
      return Promise.all([depsCheckDigest(lock), depsInventory({ managers: managers.filter(function (m) { return m === 'pip' || m === 'npm' || m === system; }) }), describeEngine(c)]).then(function (r) {
        var problems = [];
        if (r[0]) problems.push(r[0]);
        var inv = r[1], now = r[2];
        DEPS.compatProblems(lock, now).forEach(function (p) { problems.push(p); });
        var have = {};
        inv.entries.forEach(function (e) { have[DEPS.entryKey(e)] = e; });
        var want = {};
        lock.entries.forEach(function (e) { want[DEPS.entryKey(e)] = e; });
        var sameName = {};
        inv.entries.forEach(function (e) { (sameName[e.manager + ':' + e.name + ':' + (e.path || '')] = sameName[e.manager + ':' + e.name + ':' + (e.path || '')] || []).push(e); });
        lock.entries.forEach(function (e) {
          if (have[DEPS.entryKey(e)]) {
            var h = have[DEPS.entryKey(e)];
            if (e.manager === 'npm' && e.integrity && h.integrity && e.integrity !== h.integrity) problems.push({ code: 'hash_mismatch', manager: 'npm', name: e.name, expected: e.integrity, actual: h.integrity });
            return;
          }
          var other = sameName[e.manager + ':' + e.name + ':' + (e.path || '')];
          if (other && other.length) problems.push({ code: 'drift', manager: e.manager, name: e.name, expected: e.version, actual: other[0].version, detail: 'versão instalada difere do lock' });
          else problems.push({ code: 'missing', manager: e.manager, name: e.name, expected: e.version, detail: 'no lock, mas não instalado' });
        });
        inv.entries.forEach(function (e) {
          if (e.manager === 'pip' && e.base) return;
          if ((e.manager === 'pkg' || e.manager === 'apk') && e.layer !== 'app') return;
          if (managers.indexOf(e.manager) < 0) return;
          if (!want[DEPS.entryKey(e)] && !(sameName[e.manager + ':' + e.name + ':' + (e.path || '')] && lock.entries.some(function (x) { return x.manager === e.manager && x.name === e.name && (x.path || '') === (e.path || ''); }))) {
            problems.push({ code: 'extra', manager: e.manager, name: e.name, actual: e.version, detail: 'instalado, mas fora do lock' });
          }
        });
        var pipEntriesInLock = lock.entries.filter(function (e) { return e.manager === 'pip' && e.artifact; });
        var storeCheck = pipEntriesInLock.length && o.artifacts !== false
          ? depsRunWithPayload(DEPS_SCRIPTS['pip_store.sh'], [c.id, DEPS_SCRIPTS['pip_store.py'], 'check'],
            { entries: pipEntriesInLock.map(function (e) { return { name: e.name, version: e.version, file: e.artifact.file, sha256: e.artifact.sha256 }; }) }, { timeout: 300000 })
            .then(function (x) { return DEPS.parseJson(x.stdout, 'depósito pip').problems || []; }, function () { return []; })
          : Promise.resolve([]);
        return storeCheck.then(function (extra) {
          extra.forEach(function (p) { problems.push({ code: p.code, manager: 'pip', name: p.name, expected: p.expected, actual: p.actual, detail: p.detail || 'depósito de rodas do app' }); });
          return { ok: problems.length === 0, problems: problems, checked: lock.entries.length };
        });
      });
    });
  }

  // ------------------------------------------------------------------ restauração

  var CODE_FROM_PROBLEM = { hash_mismatch: 'hash_mismatch', abi_mismatch: 'abi_mismatch', artifact_missing: 'artifact_missing', build_blocked: 'build_blocked', engine_mismatch: 'engine_mismatch', license_denied: 'license_denied', lock_tampered: 'lock_tampered' };

  function firstCode(problems) {
    var order = ['lock_tampered', 'engine_mismatch', 'abi_mismatch', 'hash_mismatch', 'license_denied', 'build_blocked', 'artifact_missing'];
    for (var i = 0; i < order.length; i++) if (problems.some(function (p) { return p.code === order[i]; })) return order[i];
    return 'restore_failed';
  }

  function summarize(lock, plan) {
    var lines = [];
    ['pip', 'npm', 'pkg', 'apk'].forEach(function (m) {
      var list = lock.entries.filter(function (e) { return e.manager === m; });
      if (!list.length) return;
      lines.push(m + ': ' + list.length + ' pacote(s) — ' + list.slice(0, 6).map(function (e) { return e.name + ' ' + e.version; }).join(', ') + (list.length > 6 ? '…' : ''));
    });
    lines.push(plan.offline ? 'modo offline: só o que o app já guardou (sem internet)' : 'pode baixar da internet');
    return lines;
  }

  var KNOWN_CODES = ['hash_mismatch', 'abi_mismatch', 'artifact_missing', 'build_blocked', 'engine_mismatch', 'license_denied', 'lock_tampered', 'manager_missing', 'version_unavailable'];

  /** Falha devolvida pelos scripts de restauração ({ok:false, rolledBack, result:{code, message, problems}}) -> QuilError. */
  function mapRestoreFailure(res, what) {
    var r = (res && res.result) || {};
    var problems = r.problems || [];
    var code = KNOWN_CODES.indexOf(r.code) >= 0 ? r.code : 'restore_failed';
    var text = problems.length
      ? problems.map(function (p) { return (p.name ? p.name + ' ' : '') + '(' + p.code + (p.detail ? ': ' + String(p.detail).slice(0, 160) : '') + ')'; }).join('; ')
      : r.message || 'falhou';
    var e = DEPS.depsError(code, what + ': ' + text + (res && res.rolledBack ? ' — o ambiente de antes foi mantido' : ''), problems.length ? problems : r);
    e.rolledBack = !!(res && res.rolledBack);
    return e;
  }

  function depsRestore(lock, o) {
    o = o || {};
    // lock antigo do Linux interno (só apk, sem hashes): continua aceito
    if (lock && lock.format === 'quil-apk-lock/1' && Array.isArray(lock.packages)) {
      return ext.packages.install(lock.packages.map(function (p) { return p.name + '=' + p.version; }), Object.assign({}, o, { manager: 'apk' }));
    }
    var invalid = DEPS.validateLock(lock);
    if (invalid) return Promise.reject(DEPS.depsError('lock_invalid', 'Lock inválido: ' + invalid));
    return depsContext().then(function (c) {
      var system = c.system;
      var restoreList = o.managers ? wantManagers(o, []) : DEPS.MANAGERS;
      var scoped = { format: lock.format, engine: lock.engine, npm: lock.npm, entries: lock.entries.filter(function (e) { return restoreList.indexOf(e.manager) >= 0; }) };
      var offline = !!o.offline;
      return Promise.all([depsCheckDigest(lock), describeEngine(c)]).then(function (r) {
        var blocking = [];
        if (r[0]) blocking.push(r[0]);
        DEPS.compatProblems(scoped, r[1]).forEach(function (p) { blocking.push(p); });
        DEPS.licensePolicyProblems(scoped, o.policy).forEach(function (p) { blocking.push(p); });
        if (blocking.length) throw DEPS.depsError(firstCode(blocking), 'Restauração recusada antes de mexer em qualquer coisa: ' + blocking.slice(0, 5).map(function (p) { return (p.name || 'lock') + ' (' + p.code + ')'; }).join(', ') + (blocking.length > 5 ? '…' : ''), blocking);
        var plan = {
          offline: offline, allowScripts: !!o.allowScripts,
          counts: { pip: 0, npm: 0, pkg: 0, apk: 0 }, entries: scoped.entries.map(function (e) { return { manager: e.manager, name: e.name, version: e.version }; })
        };
        scoped.entries.forEach(function (e) { plan.counts[e.manager]++; });
        var scripts = scoped.entries.filter(function (e) { return e.manager === 'npm' && e.installScript; }).map(function (e) { return e.name; });
        plan.scripts = o.allowScripts ? scripts : [];
        plan.scriptsSkipped = o.allowScripts ? [] : scripts;
        if (o.dryRun) return { ok: true, dryRun: true, plan: plan, applied: {}, warnings: [] };
        var auth = c.kind === 'termux-internal'
          ? call('packages.confirm', { lines: summarize(scoped, plan), action: 'restore', backend: 'internal' })
          : Promise.resolve(null);
        return auth.then(function () {
          var applied = {}, offlineFlag = offline ? '1' : '0';
          var offlineOpt = offline ? { offline: true } : {};
          // Pacotes do sistema: o repositório é a única fonte (o app não guarda os arquivos). Só instala o que falta ou difere do lock;
          // o que já está na versão exata não precisa de nada (por isso um lock com pacotes do sistema ainda restaura offline).
          function sys() {
            var list = scoped.entries.filter(function (e) { return e.manager === system; });
            if (!list.length || restoreList.indexOf(system) < 0) return Promise.resolve();
            return collectSystem(c).then(function (now) {
              var have = {};
              now.forEach(function (e) { have[e.name] = e.version; });
              var todo = list.filter(function (e) { return have[e.name] !== e.version; });
              applied[system] = list.length - todo.length;
              if (!todo.length) return null;
              if (offline) throw DEPS.depsError('artifact_missing', 'Pacotes do sistema (' + system + ') não voltam offline: o repositório é a única fonte e o app não guarda os arquivos', todo.map(function (e) { return { code: 'artifact_missing', name: e.name, manager: system, expected: e.version, actual: have[e.name] || null }; }));
              return ext.packages.install(todo.map(function (e) { return e.name + '=' + e.version; }), { manager: system, timeout: 1500000 }).then(function (res) {
                if (!res.ok) {
                  var text = (res.stdout || '') + (res.stderr || '');
                  var gone = /not found|no such package|unable to select|Version '.*' for|E: Unable to locate/i.test(text);
                  throw DEPS.depsError(gone ? 'version_unavailable' : 'restore_failed', 'Pacotes do sistema: ' + (res.hint || LANG.failure(text)), { stdout: res.stdout, stderr: res.stderr });
                }
                applied[system] += todo.length;
              });
            });
          }
          function pip() {
            var list = scoped.entries.filter(function (e) { return e.manager === 'pip'; });
            if (!list.length && restoreList.indexOf('pip') < 0) return Promise.resolve();
            if (restoreList.indexOf('pip') < 0) return Promise.resolve();
            return depsRunWithPayload(DEPS_SCRIPTS['restore_pip.sh'], [c.id, DEPS_SCRIPTS['pip_store.py']],
              { offline: offline, entries: list.map(function (e) { return { name: e.name, version: e.version, file: e.artifact.file, sha256: e.artifact.sha256 }; }) },
              Object.assign({ timeout: 1200000 }, offlineOpt)).then(function (x) {
              var res = DEPS.parseJson(x.stdout, 'restauração pip');
              if (!res.ok) throw mapRestoreFailure(res, 'pip');
              applied.pip = list.length;
            });
          }
          function npm() {
            var list = scoped.entries.filter(function (e) { return e.manager === 'npm'; });
            if (restoreList.indexOf('npm') < 0 || !lock.npm) return Promise.resolve();
            return depsRunWithPayload(DEPS_SCRIPTS['restore_npm.sh'], [c.id, DEPS_SCRIPTS['npm_precheck.js'], offlineFlag, o.allowScripts ? '1' : '0'],
              { packageJson: lock.npm.packageJson, packageLock: lock.npm.packageLock }, Object.assign({ timeout: 1200000 }, offlineOpt)).then(function (x) {
              var res = DEPS.parseJson(x.stdout, 'restauração npm');
              if (!res.ok) throw mapRestoreFailure(res, 'npm');
              applied.npm = list.length;
            });
          }
          // sistema primeiro (Python e Node podem vir dele), depois pip e npm
          return sys().then(pip).then(npm).then(function () {
            return depsVerify(scoped, { artifacts: true }).then(function (v) {
              var warnings = [];
              if (plan.scriptsSkipped.length) warnings.push({ code: 'scripts_skipped', detail: 'scripts de instalação não executados (allowScripts: true os libera): ' + plan.scriptsSkipped.join(', ') });
              return { ok: v.ok, dryRun: false, plan: plan, applied: applied, warnings: warnings, problems: v.problems };
            });
          });
        });
      });
    });
  }

  // ------------------------------------------------------------------ conflitos e licenças

  function depsConflicts() {
    return depsContext().then(function (c) {
      return depsRun(DEPS_SCRIPTS['conflicts.sh'], [c.id], { timeout: 180000 }).then(function (r) {
        var s = DEPS.sections(r.stdout), list = [];
        if (s.pip && s.pip.rc !== 'skip') list = list.concat(DEPS.parsePipCheck(s.pip.text));
        if (s.npm && s.npm.rc !== 'skip') list = list.concat(DEPS.parseNpmProblems(s.npm.text));
        if (s.dpkg && s.dpkg.text.trim()) {
          s.dpkg.text.split('\n').filter(function (l) { return l.trim(); }).slice(0, 20).forEach(function (l) { list.push({ manager: 'pkg', kind: 'broken', detail: l.trim().slice(0, 300) }); });
        }
        if (s.apt && s.apt.rc !== 'skip' && s.apt.rc !== '0') {
          var text = s.apt.text.split('\n').filter(function (l) { return l.trim(); }).slice(0, 8).join(' | ');
          list.push({ manager: 'pkg', kind: 'broken', detail: ('apt-get check: ' + (text || 'falhou')).slice(0, 300) });
        }
        if (s.apk && s.apk.rc !== 'skip') {
          s.apk.text.split('\n').filter(function (l) { return /^\(\d+\/\d+\) /.test(l.trim()); }).slice(0, 20).forEach(function (l) { list.push({ manager: 'apk', kind: 'broken', detail: l.trim().slice(0, 300) }); });
        }
        return { ok: list.length === 0, conflicts: list };
      });
    });
  }

  function depsLicenses(o) {
    o = o || {};
    return depsInventory(o).then(function (inv) {
      var groups = {};
      inv.entries.forEach(function (e) {
        if (e.manager === 'pip' && e.base) return;
        var l = DEPS.normalizeLicense(e.license);
        var key = (l.ids[0] || l.expression || 'desconhecida');
        (groups[key] = groups[key] || { license: key, class: l.class, packages: [] }).packages.push(e.manager + ':' + e.name + '@' + e.version);
      });
      var summary = Object.keys(groups).map(function (k) { var g = groups[k]; return { license: g.license, class: g.class, count: g.packages.length, packages: g.packages }; })
        .sort(function (a, b) { return b.count - a.count; });
      var out = {
        summary: summary,
        copyleft: summary.filter(function (g) { return ['weak-copyleft', 'strong-copyleft', 'network-copyleft'].indexOf(g.class) >= 0; }),
        unknown: summary.filter(function (g) { return g.class === 'unknown'; }), total: inv.entries.length
      };
      if (o.policy) out.violations = DEPS.licensePolicyProblems({ entries: inv.entries }, o.policy);
      return out;
    });
  }

  // ------------------------------------------------------------------ depósito e caches (só do app)

  function depsCacheUsage() {
    return depsContext().then(function (c) {
      return depsRun(DEPS_SCRIPTS['cache_usage.sh'], [c.id, c.kind], { timeout: 120000 }).then(function (r) {
        var j = DEPS.parseJson(r.stdout, 'cache'), kib = 1024;
        return {
          storeBytes: j.storeKiB * kib, pipCacheBytes: j.pipCacheKiB * kib, npmCacheBytes: j.npmCacheKiB * kib, systemCacheBytes: j.systemCacheKiB * kib,
          environmentBytes: (j.venvKiB + j.nodeKiB) * kib, quotaBytes: DEPS.STORE_QUOTA,
          totalBytes: (j.storeKiB + j.pipCacheKiB + j.npmCacheKiB + j.systemCacheKiB) * kib, shared: false
        };
      });
    });
  }

  /** o: {store, pip, npm, system (true para limpar), keep: lock cujas rodas o depósito deve manter} */
  function depsCacheClean(o) {
    o = o || {};
    var what = ['store', 'pip', 'npm', 'system'].filter(function (k) { return o[k]; });
    if (!what.length) return Promise.reject(QuilError('bad_args', 'Diga o que limpar: {store, pip, npm, system}'));
    var keep = (o.keep && o.keep.entries ? o.keep.entries : []).filter(function (e) { return e.manager === 'pip' && e.artifact; }).map(function (e) { return e.artifact.file; });
    return depsContext().then(function (c) {
      return depsRunWithPayload(DEPS_SCRIPTS['cache_clean.sh'], [c.id, c.kind, what.join(',')], keep.join('\n'), { timeout: 300000 }).then(function (r) {
        var j = DEPS.parseJson(r.stdout, 'limpeza');
        return { ok: !!j.ok, freedBytes: (j.freedKiB || 0) * 1024, cleaned: what };
      });
    });
  }

  /**
   * Assinaturas onde o ecossistema oferece: npm (assinaturas do registro, precisa de internet), apt/apk (índice assinado e chaves).
   * O PyPI não assina rodas: o que vale ali é o hash fixado no lock.
   */
  function depsSignatures() {
    return depsContext().then(function (c) {
      return depsRun(DEPS_SCRIPTS['signatures.sh'], [c.id], { timeout: 300000 }).then(function (r) {
        var s = DEPS.sections(r.stdout);
        var out = {
          pip: { status: 'unavailable', detail: 'o PyPI não assina rodas (só atestações opcionais): vale o sha256 fixado no lock, conferido a cada restauração' },
          npm: DEPS.parseNpmSignatures(s.npm)
        };
        if (c.system === 'pkg') out.pkg = DEPS.parseSystemSignatures(s.apt, 'apt');
        else out.apk = DEPS.parseSystemSignatures(s.apk, 'apk');
        out.ok = out.npm.status !== 'invalid' && !(out.pkg && out.pkg.status === 'insecure') && !(out.apk && out.apk.status === 'insecure');
        return out;
      });
    });
  }

  var legacyApkLock = ext.packages.lock;
  ext.packages.inventory = depsInventory;
  /** o: {legacy: true} devolve o formato antigo quil-apk-lock/1 (só apk, sem hashes). */
  ext.packages.lock = function (o) { return o && o.legacy ? legacyApkLock() : depsLock(o); };
  ext.packages.verify = depsVerify;
  ext.packages.signatures = depsSignatures;
  ext.packages.restore = depsRestore;
  ext.packages.conflicts = depsConflicts;
  ext.packages.licenses = depsLicenses;
  ext.packages.cache = { usage: depsCacheUsage, clean: depsCacheClean };
