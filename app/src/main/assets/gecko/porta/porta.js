// Extensão embutida do Quil no GeckoView: assina cada conexão externa com o app que a pediu, para a permissão de internet ser de cada um
// (runtime: gecko/GeckoGate.kt, `socks`). Sem ela, o proxy só veria "alguém do Gecko". As páginas não a alcançam: não há mensagens entre elas e isto.
// Mudou este arquivo? Suba a versão do manifesto: o GeckoView guarda a lista de endereços vigiados da versão instalada.
'use strict';
let door = null;

// `http://<id>.localhost` (ou blob dele); pelo endereço já lido, e não pelo texto: `http://<id>.localhost:x@outro.com` é de outro.com
function app(u) {
  try { const x = new URL(String(u || '').replace(/^blob:/, '')), m = x.protocol === 'http:' && /^([a-z][a-z2-7]{15})\.localhost$/.exec(x.hostname); return m ? m[1] : null; } catch (_) { return null; }
}

// O documento de cima manda: um site aberto num quadro usa a permissão do app que o abriu. Service worker não tem documento: vale a origem dele.
function owner(d) {
  for (const u of [...(d.frameAncestors || []).map(x => x.url).reverse(), d.documentUrl, d.originUrl]) { const id = app(u); if (id) return id; }
  return null;
}

const ready = new Promise(ok => {
  const ask = n => browser.runtime.sendNativeMessage('quil', { m: 'porta' }).then(r => { const m = /^(\d+):(.+)$/.exec(r); if (!m) throw new Error('sem resposta'); door = { port: +m[1], key: m[2] }; ok(); })
    .catch(() => { if (n < 100) setTimeout(ask, 50 + n * 10, n + 1); else ok(); });
  ask(0);
});

browser.proxy.onRequest.addListener(async d => {
  if (!door) await ready;
  const id = owner(d);
  // sem dono certo: cai no proxy comum, que só passa se todos os apps abertos puderem
  return door && id ? { type: 'socks', host: '127.0.0.1', port: door.port, username: id, password: door.key, proxyDNS: true, connectionIsolationKey: id } : undefined;
  // também os servidores do próprio aparelho, como no WebView
}, { urls: ['https://*/*', 'wss://*/*', 'http://127.0.0.1/*', 'http://localhost/*', 'ws://127.0.0.1/*', 'ws://localhost/*'] });
