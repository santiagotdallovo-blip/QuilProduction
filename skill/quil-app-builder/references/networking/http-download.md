# HTTP, streaming e downloads

A permissão depende do DESTINO: internet pública `network.internet` (só https) · rede local `network.local` (http ok) ·
próprio aparelho `network.loopback` (declare no manifesto). Redirecionar de fora para o localhost é bloqueado.

```js
const r = await Quil.http.fetch('https://api.exemplo.com/x', { method: 'POST',
  headers: { 'content-type': 'application/json' }, body: JSON.stringify({ a: 1 }), timeout: 20000 });   // sem CORS
if (!r.ok) throw new Error('HTTP ' + r.status);
const dados = await r.json();
```
Resposta até 16 MB. Maior ou em tempo real:
```js
const ctrl = new AbortController();
const res = await Quil.http.stream(url, { signal: ctrl.signal });
for await (const pedaco of res.body) processar(pedaco);
await Quil.http.sse('https://exemplo.com/eventos', {}, e => console.log(e.event, e.data));
```
## Downloads grandes (retomáveis, com integridade)
```js
const d = await Quil.download.start('https://exemplo.com/modelo.gguf', {
  path: 'modelos/modelo.gguf', sha256: esperado, onProgress: (n, t) => barra.value = t > 0 ? n / t : 0 });
try { const { path, sha256 } = await d.done; }
catch (e) { if (e.resumable) botaoRetomar(); else if (e.code === 'integrity') aviso('arquivo corrompido'); }
d.cancel();                                    // o parcial fica para retomar; Quil.download.discard apaga
```
`downloadName: 'x.zip'` salva em Download/<app>/ (storage.files). Continua em segundo plano só com `background` permitido.
A `fetch()` da própria página também funciona (sujeita a CORS e à política de rede).
