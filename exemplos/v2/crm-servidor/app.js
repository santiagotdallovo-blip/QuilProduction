// CRM Local: servidor HTTP + WebSocket + SQLite dentro do celular (Quil V2).
(function () {
  'use strict';
  const $ = (id) => document.getElementById(id);
  const msg = (t) => { $('msg').textContent = t || ''; };
  let srv = null, db = null, token = null;

  const rand = () => Array.from(crypto.getRandomValues(new Uint8Array(12)), (b) => b.toString(36).padStart(2, '0')).join('').slice(0, 16);
  const clean = (v, max) => String(v == null ? '' : v).trim().slice(0, max);

  async function count() { $('count').textContent = (await db.get('SELECT COUNT(*) AS c FROM clientes')).c; }

  async function api(req, res) {
    const url = req.path;
    if (url === '/api/clientes' && req.method === 'GET') {
      const q = '%' + clean(req.params().get('busca'), 60) + '%';
      return res.json(await db.query('SELECT id, nome, tel, email, criado FROM clientes WHERE nome LIKE ? OR tel LIKE ? ORDER BY nome LIMIT 500', [q, q]));
    }
    if (url === '/api/clientes' && req.method === 'POST') {
      let c; try { c = req.json(); } catch (_) { return res.status(400).json({ erro: 'JSON inválido' }); }
      const nome = clean(c.nome, 120);
      if (!nome) return res.status(422).json({ erro: 'nome é obrigatório' });
      const r = await db.exec('INSERT INTO clientes(nome, tel, email) VALUES (?, ?, ?)', [nome, clean(c.tel, 40), clean(c.email, 120)]);
      srv.ws.broadcast(JSON.stringify({ tipo: 'novo', id: r.lastInsertId, nome }));
      count();
      return res.status(201).json({ id: r.lastInsertId });
    }
    const m = url.match(/^\/api\/clientes\/(\d+)$/);
    if (m && req.method === 'DELETE') {
      const r = await db.exec('DELETE FROM clientes WHERE id = ?', [Number(m[1])]);
      if (r.changes) { srv.ws.broadcast(JSON.stringify({ tipo: 'removido', id: Number(m[1]) })); count(); }
      return res.status(r.changes ? 200 : 404).json({ removidos: r.changes });
    }
    if (url === '/api/stats') return res.json({ clientes: (await db.get('SELECT COUNT(*) AS c FROM clientes')).c, conectados: (await srv.info()).websockets });
    return res.status(404).json({ erro: 'rota não encontrada' });
  }

  async function iniciar() {
    msg('');
    if (!(await Quil.permissions.request('network.server'))) { msg('Sem a permissão de servidor, o CRM não pode atender a equipe.'); return; }
    try {
      db = await Quil.sql.open('crm.db');
      await db.exec('CREATE TABLE IF NOT EXISTS clientes(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, tel TEXT, email TEXT, criado TEXT DEFAULT CURRENT_TIMESTAMP)');
      token = localStorage.getItem('crm-token') || rand();
      localStorage.setItem('crm-token', token);
      srv = await Quil.server.start({
        port: 8088, root: '@app/cliente', token, cors: false,
        onrequest: async (req, res) => { if (req.path.startsWith('/api/')) return api(req, res); res.status(404).send('Não encontrado'); },
        ws: {
          onopen: async () => { $('conn').textContent = (await srv.info()).websockets; },
          onclose: () => setTimeout(async () => { if (srv) $('conn').textContent = (await srv.info()).websockets; }, 300)
        }
      });
      await Quil.background.keepAlive(true).catch(() => {});
      $('info').innerHTML = 'Abra no navegador de qualquer aparelho do Wi-Fi:<br>' + srv.urls.map((u) => '<code>' + u + '/?token=' + token + '</code>').join('<br>');
      $('start').disabled = true; $('stop').disabled = false;
      await count();
    } catch (e) {
      msg(e.code === 'port_in_use' ? 'A porta 8088 já está em uso.' : e.code === 'permission_denied' ? 'Permissão negada.' : 'Falhou: ' + e.message);
    }
  }

  async function parar() {
    if (srv) { await srv.stop(); srv = null; }
    if (db) { await db.close(); db = null; }
    await Quil.background.keepAlive(false).catch(() => {});
    $('info').textContent = ''; $('start').disabled = false; $('stop').disabled = true;
  }

  $('start').onclick = iniciar;
  $('stop').onclick = parar;
  // Ganchos para teste automatizado
  window.__crm = { iniciar, parar, info: () => ({ urls: srv && srv.urls, port: srv && srv.port, token }) };
})();
