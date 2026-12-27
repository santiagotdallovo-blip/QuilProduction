// A extensão embutida que diz ao Quil qual app abriu cada conexão no GeckoView (K120).
import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';

const code = readFileSync(new URL('../../app/src/main/assets/gecko/porta/porta.js', import.meta.url), 'utf8');
const A = 'aaaaaaaaaaaaaaaa', B = 'bbbbbbbbbbbbbbbb', page = id => `http://${id}.localhost/index.html`;

function load(answers) {
  let listener, filter, asked = 0;
  const browser = { runtime: { sendNativeMessage: async () => { const r = answers[Math.min(asked++, answers.length - 1)]; if (r instanceof Error) throw r; return r; } }, proxy: { onRequest: { addListener: (f, x) => { listener = f; filter = x; } } } };
  vm.runInNewContext(code, { browser, URL, setTimeout: (f, _ms, ...a) => setTimeout(f, 0, ...a) });
  return { ask: d => listener({ url: 'https://example.com/', ...d }), filter, asked: () => asked };
}

test('cada conexão leva o nome do app que está na tela de cima', async () => {
  const p = load(['4321:chave']);
  const who = async d => (await p.ask(d))?.username;
  assert.equal(await who({ documentUrl: page(A), originUrl: page(A) }), A);
  assert.equal(await who({ documentUrl: 'https://site.com/x', originUrl: 'https://site.com/x', frameAncestors: [{ url: page(A) }] }), A, 'site dentro de um quadro do app');
  assert.equal(await who({ documentUrl: page(B), originUrl: page(B), frameAncestors: [{ url: 'https://meio.com/' }, { url: page(A) }] }), A, 'quem manda é o de cima, não o quadro');
  assert.equal(await who({ originUrl: `http://${B}.localhost/sw.js` }), B, 'service worker');
  assert.equal(await who({ originUrl: `blob:http://${B}.localhost/0a1b` }), B, 'worker de blob');
  const r = await p.ask({ documentUrl: page(A) });
  assert.deepEqual({ ...r }, { type: 'socks', host: '127.0.0.1', port: 4321, username: A, password: 'chave', proxyDNS: true, connectionIsolationKey: A });
});

test('endereço que só parece de um app não ganha assinatura', async () => {
  const p = load(['1:k']);
  for (const u of [undefined, null, '', 'about:blank', 'https://site.com/', `http://${A}.localhost:x@site.com/`, `http://${A}.localhost.site.com/`, `https://${A}.localhost/`, `http://x.${A}.localhost/`, 'http://curto.localhost/', `http://site.com/${page(A)}`])
    assert.equal(await p.ask({ documentUrl: u, originUrl: u }), undefined, String(u));
});

test('espera a chave do Quil e não assina sem ela', async () => {
  const late = load([new Error('ainda não'), null, '77:abc']);
  assert.equal((await late.ask({ documentUrl: page(A) })).port, 77); assert.equal(late.asked(), 3);
  const never = load([new Error('nunca')]);
  assert.equal(await never.ask({ documentUrl: page(A) }), undefined);
});

test('as páginas do app (*.localhost) não passam pela extensão, só o que sai', () => {
  const { filter } = load(['1:k']);
  assert.deepEqual([...filter.urls], ['https://*/*', 'wss://*/*', 'http://127.0.0.1/*', 'http://localhost/*', 'ws://127.0.0.1/*', 'ws://localhost/*']);
});
