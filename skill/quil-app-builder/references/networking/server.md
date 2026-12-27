# Servidor no aparelho e exposição pública (`network.server`)

```js
const db = await Quil.sql.open('loja.db');
const token = (await Quil.secrets.get('token')) || Quil.crypto.randomBytes(9).reduce((s, b) => s + b.toString(36), '');
await Quil.secrets.set('token', token);
const srv = await Quil.server.start({
  port: 8080, root: '@app', spa: true, token, tls: false, lanOnly: true,
  onrequest: async (req, res) => {
    if (req.path === '/api/itens' && req.method === 'GET') return res.json(await db.query('SELECT * FROM itens'));
    if (req.path === '/api/itens' && req.method === 'POST') {
      const x = req.json();
      if (typeof x.nome !== 'string' || x.nome.length > 120) return res.status(400).json({ erro: 'nome' });
      await db.exec('INSERT INTO itens(nome) VALUES (?)', [x.nome]);
      srv.ws.broadcast(JSON.stringify({ tipo: 'novo' }));
      return res.status(201).json({ ok: true });
    }
    return res.status(404).json({ erro: 'não encontrado' });
  },
  ws: { onmessage: (c, data) => c.send('eco: ' + data) }
});
mostrar(srv.urls.map(u => u + '/?token=' + encodeURIComponent(token)));
```
## Endereços que funcionam (4.12.0)

| Endereço | Quem abre | Muda? |
|---|---|---|
| `http://127.0.0.1:PORTA` | **só este aparelho** (o mesmo que `localhost`). Nunca mande a outra pessoa | não |
| `http://192.168.x.x:PORTA` | aparelhos no mesmo Wi-Fi | sim, quando o roteador troca o IP |
| `http://nome.local:PORTA` (com `hostname: 'nome'`) | mesmo Wi-Fi; Windows 10+, macOS, iOS, Linux e Android 12+ | **não** |
| `Quil.tunnel.start` | qualquer pessoa com o link | depende do provedor |

```js
const srv = await Quil.server.start({ name: 'principal', hostname: 'caixa', root: '@app', token, onnetwork: ({ urls }) => mostrarEnderecos(urls) });
const testados = await srv.check();                          // conecta em cada endereço de verdade
mostrarEnderecos(testados.filter(e => e.ok).map(e => e.url));
const { svg, url } = await srv.qr({ path: '/?token=' + encodeURIComponent(token) }); qrBox.innerHTML = svg;   // para o outro celular ler
```
- Não fixe `port`: com `name`, a porta escolhida na primeira vez é lembrada e volta igual (se estiver ocupada, muda e `urls` diz qual).
- Dentro do PRÓPRIO app não use o servidor para carregar arquivos seus: caminhos relativos (`fetch('dados.json')`) já funcionam.
- `check()` prova que o aparelho atende naquele endereço; **não** prova que o roteador deixa outro aparelho chegar (rede de visitantes e "isolamento de
  clientes" bloqueiam). Se o outro não abre: confira se é o mesmo Wi-Fi, se não é rede de visitantes, e o firewall do outro lado.
- Android só com dados móveis não tem endereço de rede local: use o link público.
- `root`: `'@app'` (arquivos do pacote) ou uma pasta de `Quil.fs`. Range/ETag automáticos.
- `token`: Bearer, `X-Quil-Token` ou `?token=` (vira cookie).
- `tls: true`: HTTPS com certificado próprio (o navegador alerta; mostre `srv.fingerprint`; clientes Quil usam `pinnedSha256`).
- Upload: o cliente envia `fetch('/up', {method:'POST', body: file})`; salve `req.body` (2 MB por padrão; até 16 MB com `maxBody`; maior: em pedaços).
- Download de arquivos privados: `res.file('relatorios/x.pdf')`.
- `await srv.info()` traz os últimos 200 pedidos. Chame `Quil.background.keepAlive(true)` se deve durar com a tela apagada.
- Anuncie com `Quil.discovery.advertise`.

## Link público (4.4.0: sem Termux)
Permissões `network.server` + `network.internet`; o usuário **confirma cada vez**. Só portas de servidores DESTE app
(`Quil.server.start`, `Quil.tcp.listen`, `Quil.linux.expose`): outra porta dá `not_owner`.

```js
const t = await Quil.tunnel.start(srv.port);          // padrão: localhost.run (SSH reverso nativo, sem conta) [testado]
mostrar(t.url);                                        // https://xxxx.app.lhr.life — muda a cada conexão
// outros: { provider: 'pinggy' } (60 min), { provider: 'serveo' }, { provider: 'ssh', host, user, identity, remotePort }
// { provider: 'cloudflare' }: cloudflared no Linux interno (permissão linux), para uma porta DO Linux
await t.close();                                       // ou Quil.tunnel.stop(srv.port)
```
O link é alcançável por qualquer pessoa e o serviço do túnel vê o tráfego: **sempre** com `token`. Pelo túnel o pedido
chega como local (`lanOnly` não protege). `lanOnly: false` (aceitar conexões de fora da rede num aparelho com IPv6
público) também pede confirmação e `network.internet`. Endereço fixo: `provider: 'ssh'` num servidor seu.

**Disponibilidade (medida em 18/12/2026):** `localhost.run`, `pinggy` e `serveo` são serviços gratuitos de terceiros. A porta 22 do localhost.run aceitou só parte das conexões novas (de 3/8 a 6/8 por endereço no emulador); o Quil tenta os outros endereços do nome (até 4) e, se nenhum responde no prazo, falha com `timeout` ("Sem resposta de localhost.run:22"). Tente de novo depois de alguns segundos ou use `provider: 'ssh'` num servidor seu. O link só abre para quem consegue resolver o nome `*.lhr.life` (alguns roteadores domésticos não resolvem).
