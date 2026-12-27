# Câmera nativa, leitor de códigos, widgets, gravação de tela, saúde, VPN e RA (3.5.0)

Use `"minQuil": "3.5.0"`.

## Desenhar QR e códigos de barras (sem permissão, 4.12.0)
`const { svg } = await Quil.camera.encode('https://exemplo.com', { format: 'qr' }); caixa.innerHTML = svg;`

## Câmera (`camera`) — foto e vídeo testados
```js
const f = await Quil.camera.capture({ mode: 'photo', flash: 'auto' });        // {path, size}
img.src = Quil.fs.url(f.path);
const v = await Quil.camera.capture({ mode: 'video', maxSeconds: 30, audio: true });  // + microphone
const c = await Quil.camera.scan({ formats: ['qr', 'ean13'], title: 'Aponte para o produto' });  // {text, format}
const lidos = await Quil.camera.decode('comprovante.png');                     // sem permissão
```
A leitura ao vivo de um código físico ainda não foi validada em aparelho real (a análise de quadros e a decodificação,
sim). Prefira `getUserMedia` para vídeo dentro da própria página.

## Widgets (`widgets`) — testado
```js
await Quil.widgets.update({ title: 'Caixa', lines: ['Vendas: R$ 1.250'], progress: 60, action: 'Nova venda' });
await Quil.widgets.pin();                                   // o launcher pede confirmação
Quil.app.onLaunch(acao => { if (acao === 'Nova venda') abrirVenda(); });
```
(4.12.0) Um app pode ter até 20 widgets diferentes, cada um com um `id`, e o usuário escolhe fundo, opacidade e tamanho do texto de cada cópia
(menu do Quil → Widgets, ou segurando o widget). Publique TODOS na primeira abertura: é assim que eles aparecem na lista.
```js
await Quil.widgets.update({ id: 'vendas', icon: '💰', title: 'Hoje', value: '1.250', unit: 'R$', trailing: '+8%', chart: [3, 5, 4, 8, 9], accent: '#3ddc97' });
await Quil.widgets.update({ id: 'tarefas', title: 'Tarefas', items: tarefas.map(t => ({ id: 'ver:' + t.id, title: t.nome, subtitle: t.hora, on: t.feita })) });
await Quil.widgets.update({ id: 'agua', title: 'Água', value: String(copos), unit: 'copos', buttons: [{ id: 'mais', label: '+1 copo', run: 'somar' }] });
await Quil.widgets.update({ id: 'relogio', clock: 'HH:mm', text: 'Bom dia', background: '#101820' });       // anda sozinho, sem gastar bateria
await Quil.widgets.update({ id: 'arte', image: meuCanvas, grid: { columns: 2, rows: 1, actions: ['anterior', 'proxima'] } });   // desenho livre
await Quil.widgets.pin({ id: 'vendas', size: 'large' });
```
**Botão que age sem abrir o app:** `run` é o id de um agendamento seu (`Quil.scheduler.set`). O script recebe `input.action` (id do botão) e
`input.previous` (último resultado) e devolve `{ widget: {...} }` para redesenhar:
```js
await Quil.scheduler.set('somar', { inMs: 24 * 3600e3, repeat: 24 * 3600e3, script: { code: `
  const antes = (input.previous && input.previous.copos) || 0;
  const copos = input.action === 'mais' ? antes + 1 : 0;                 // no disparo diário (sem botão) zera
  return { copos, widget: { id: 'agua', title: 'Água', value: String(copos), unit: 'copos', buttons: [{ id: 'mais', label: '+1 copo', run: 'somar' }] } };` } });
```
Exige `schedule` e `widgets` em "Permitir sempre". O Android leva de instantes a alguns segundos para rodar o script.

O conteúdo aparece na tela inicial para quem olhar o aparelho. O toque no widget abre o app (inclusive com o Quil
encerrado). Depois de "Forçar parada" o Android desativa o widget até o app ser aberto de novo.

## Gravar a tela (`screen.record`) — testado
```js
const g = await Quil.screen.record.start({ maxSeconds: 60, audio: false });   // o Android pergunta toda vez
const r = await g.done;          // ou await g.stop();  r.reason: user (notificação), app, max_duration, revoked…
if (r.ok) video.src = Quil.fs.url(r.path);
```
Uma gravação por vez. Telas protegidas aparecem pretas.

## Saúde (`health.read` / `health.write`) — testado no Android 17; exige Android 14+
```js
const s = await Quil.health.status(); if (!s.available) return aviso('Precisa de Android 14');
await Quil.health.request({ read: ['steps'], write: ['weight'] });
const passos = await Quil.health.total('steps', { from: inicioDoDia, to: Date.now() });
await Quil.health.write({ type: 'weight', time: Date.now(), kg: 70.2 });
```
Quem tiver também permissão de rede pode enviar esses dados: peça as duas só se fizer sentido e diga ao usuário.

## VPN WireGuard (`vpn`) — testado contra um servidor de teste
```js
const k = await Quil.vpn.keypair(); await Quil.secrets.set('wgPriv', k.privateKey);
const v = await Quil.vpn.start({ config: textoWgQuick });     // só o tráfego do Quil
v.on('down', () => status('VPN desligada'));
(await Quil.vpn.status()).lastHandshake;
await v.stop();
```
`allApps: true` envia o tráfego do aparelho inteiro (o usuário confirma). O app precisa de um servidor WireGuard do
próprio usuário. Só um app do Quil por vez.

## Realidade aumentada (`camera`) — testada no emulador com câmera + sensores e em 3D; ARCore em aparelho real não
Uma API só, com queda automática: ARCore → câmera + sensores → 3D sem câmera. Declare `"runtimes": ["three"]` e `"minQuil": "4.12.0"`.
```js
// vitrine pronta (instruções, foto, fechar)
const r = await Quil.ar.show({ model: 'cadeira.glb', title: 'Cadeira', size: 0.9 });      // metros; {mode, placed, photos: [Blob]}

// cena sua, com three.js, luz, sombra e gestos
const cena = await Quil.ar.scene({ onframe: (c, s) => girar(s) });
const mesa = await cena.add({ model: 'mesa.glb', size: 1.2, at: 'tap', draggable: true, resizable: true });
cena.on('tap', d => destacar(d));   const foto = await cena.photo();   await cena.stop();

// baixo nível: você desenha (matrizes prontas para WebGL)
const s = await Quil.ar.session();  s.on('frame', () => desenhar(s.view, s.projection));
const [h] = await s.hit(0.5, 0.5);  const ancora = await s.anchor(0.5, 0.5);              // ancora.matrix acompanha as correções
```
- Mostre ao usuário o modo real (`session.mode`): com `sensors` o chão é estimado e o objeto escorrega um pouco ao andar.
- Código WebXR pronto (three.js `ARButton`, `hit-test`, âncoras, `dom-overlay`) roda sem mudança: o Quil implementa `navigator.xr` para `immersive-ar`.
- `import * as THREE from 'three'` funciona com um import map: `{"imports": {"three": "/_quil/runtime/three/three.module.js", "three/addons/": "/_quil/runtime/three/jsm/"}}`.
- Medir pontos numa tela do Quil: `const m = await Quil.ar.measure({ maxPoints: 2 }); m.segments[0]` (metros). Só com ARCore: ofereça digitar a medida.
