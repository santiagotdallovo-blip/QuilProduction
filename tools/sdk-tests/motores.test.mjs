// As peças da Web que o Quil entrega no lugar das do motor. O GeckoView traz Notification, share e mediaSession, mas as dele param no motor (K106):
// lá as do Quil têm de entrar; num WebView que as tenha, as do motor ficam.
import test from 'node:test';
import assert from 'node:assert/strict';
import vm from 'node:vm';
import { assemble } from '../sdk-check.mjs';

function pagina(engine) {
  const pedidos = [], bridge = { postMessage(x) { const { m, p, params, id } = JSON.parse(x); pedidos.push([m, p || params]); this.onmessage({ data: JSON.stringify({ id, ok: true, result: { granted: true } }) }); } };
  class Navigator { share() { return Promise.reject(new Error('do motor')); } canShare() { return 'do motor'; } get mediaSession() { return 'do motor'; } }
  class Notification {} class MediaMetadata {} class HTMLMediaElement { play() {} }
  const janela = { addEventListener() {}, __quilNative: bridge, __quilApp: { engine, notifications: 'granted' }, console, DOMException, Event, EventTarget, File, Blob, URL, TextEncoder, TextDecoder, atob, btoa, setTimeout, clearTimeout,
    Navigator, Notification, MediaMetadata, HTMLMediaElement, HTMLAnchorElement: class {}, navigator: new Navigator(), location: { href: 'https://x.invalid/' }, document: { readyState: 'loading', addEventListener() {} } };
  janela.window = janela; vm.createContext(janela); vm.runInContext(assemble(), janela, { filename: 'quil-sdk.js', timeout: 5000 });
  return { janela, pedidos, Notification };
}

test('no GeckoView entram as peças do Quil', async () => {
  const { janela, pedidos, Notification } = pagina('gecko');
  assert.notEqual(janela.Notification, Notification); assert.equal(janela.Notification.permission, 'granted');
  assert.equal(typeof janela.navigator.mediaSession.setActionHandler, 'function'); assert.equal(janela.navigator.canShare({}), false);
  await janela.navigator.share({ text: 'oi' }); assert.ok(pedidos.some(([m]) => m === 'share.text'), JSON.stringify(pedidos));
});
test('num WebView que já tem as peças, as do motor ficam', () => {
  const { janela, Notification } = pagina('webview');
  assert.equal(janela.Notification, Notification); assert.equal(janela.navigator.mediaSession, 'do motor'); assert.equal(janela.navigator.canShare({}), 'do motor');
});
test('vibrar e ler a bateria funcionam onde o motor não tem', async () => {
  const { janela, pedidos } = pagina('gecko'); const v = (...a) => { pedidos.length = 0; const r = janela.navigator.vibrate(...a); return [r, pedidos.at(-1)[0], [...(pedidos.at(-1)[1]?.pattern || [])]]; };
  assert.deepEqual(v(50), [true, 'device.vibrate', [0, 50]]); assert.deepEqual(v([30, 20, 40]), [true, 'device.vibrate', [0, 30, 20, 40]]);
  for (const nada of [0, [], [0, 100]]) assert.deepEqual(v(nada), [true, 'device.cancelVibration', []]); // o padrão usa isto para parar
  assert.ok(v(Array(30).fill(2000))[2].reduce((a, b) => a + b) <= 5000, 'o nativo recusa mais de 5 s');
  janela.setInterval = () => 1; const b = await janela.navigator.getBattery(); assert.equal(b.level, 1); assert.equal(b.charging, true); assert.equal(await janela.navigator.getBattery(), b);
});
