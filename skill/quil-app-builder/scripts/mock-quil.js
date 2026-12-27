/*
 * Mock de window.Quil para testar a INTERFACE no navegador do computador. NÃO simula o comportamento real:
 * arquivos e segredos ficam em memória; o que depende do aparelho rejeita com {code:'unavailable'}.
 * Uso (só em teste; remova na entrega): <script src="mock-quil.js"></script> antes do seu script.
 */
(function () {
  if (window.Quil) return;
  const unavailable = (name) => Object.assign(new Error(name + ' só funciona no Quil (mock)'), { name: 'QuilError', code: 'unavailable' });
  const mem = new Map(), secrets = new Map();
  const toText = async (d) => (typeof d === 'string' ? d : await new Response(d).text());
  const implemented = {
    version: '3.5.0-mock',
    'app.info': async () => ({ id: 'mockmockmockmock', manifestId: 'mock', name: document.title || 'Mock', version: '0', origin: location.origin, kind: 'single', sdk: '3.5.0-mock', methods: [] }),
    capabilities: async () => ({ sdk: '3.5.0-mock', androidSdk: 0, abis: [], methods: [], modules: [], permissions: [], unsupported: [], limits: {} }),
    'permissions.list': async () => ({ declared: [], granted: [], denied: [], states: {} }),
    'permissions.has': async () => true,
    'permissions.request': async () => true,
    'fs.writeFile': async (p, d, o) => { mem.set(p, (o && o.append ? mem.get(p) || '' : '') + (await toText(d))); return {}; },
    'fs.writeText': async (p, t) => { mem.set(p, String(t)); return {}; },
    'fs.writeJSON': async (p, v) => { mem.set(p, JSON.stringify(v)); return {}; },
    'fs.readText': async (p) => { if (!mem.has(p)) throw Object.assign(new Error('não encontrado'), { code: 'not_found' }); return mem.get(p); },
    'fs.readJSON': async (p) => JSON.parse(await implemented['fs.readText'](p)),
    'fs.exists': async (p) => mem.has(p),
    'fs.list': async () => ({ entries: [...mem.keys()].map((n) => ({ name: n, isDir: false, size: mem.get(n).length, mtime: Date.now() })), truncated: false }),
    'fs.remove': async (p) => ({ removed: mem.delete(p) }),
    'fs.url': (p) => '/_quil/data/' + p,
    'secrets.set': async (k, v) => { secrets.set(k, v); },
    'secrets.get': async (k) => (secrets.has(k) ? secrets.get(k) : null),
    'secrets.delete': async (k) => secrets.delete(k),
    'files.save': async (d, o) => { const a = document.createElement('a'); a.href = URL.createObjectURL(new Blob([d])); a.download = (o && o.name) || 'arquivo'; a.click(); return { path: a.download }; },
    'files.pick': async () => [],
    'http.fetch': (u, i) => fetch(u, i),
    'clipboard.write': (t) => navigator.clipboard.writeText(t),
    'device.info': async () => ({ manufacturer: 'mock', model: 'navegador', androidSdk: 0, locale: navigator.language }),
    'device.vibrate': async () => ({ vibrated: false }),
    'notifications.show': async (o) => { console.log('[mock notificação]', o); return { id: 1 }; },
    'location.distance': (a, b) => { const R = 6371008.8, r = Math.PI / 180; const s = Math.sin((b.latitude - a.latitude) * r / 2) ** 2 + Math.cos(a.latitude * r) * Math.cos(b.latitude * r) * Math.sin((b.longitude - a.longitude) * r / 2) ** 2; return 2 * R * Math.asin(Math.sqrt(s)); },
  };
  function node(path) {
    const target = function () {};
    return new Proxy(target, {
      get(_, key) {
        if (key === 'then' || typeof key === 'symbol') return undefined;
        const full = path ? path + '.' + key : key;
        if (full === 'version') return implemented.version;
        return node(full);
      },
      apply(_, __, args) {
        const impl = implemented[path];
        if (impl) return impl(...args);
        return Promise.reject(unavailable('Quil.' + path));
      },
    });
  }
  window.Quil = node('');
  console.info('mock-quil ativo: funções sem simulação rejeitam com code "unavailable"');
})();
