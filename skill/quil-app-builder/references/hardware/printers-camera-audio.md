# Impressoras, câmera e áudio ao vivo

## Impressora térmica (ESC/POS) — não validado em impressora
```js
const doc = Quil.escpos.builder().init().align('center').size(2, 2).line('LOJA').size(1, 1)
  .align('left').line('Café .......... 7,00').line('Pão ........... 3,50').bold(true).line('Total ........ 10,50').bold(false)
  .align('center').qr('https://exemplo.com/pedido/42').feed(3).cut().bytes();
const rede = await Quil.tcp.connect('192.168.0.50', 9100);  await rede.send(doc);  await rede.close();
const bt = await Quil.bluetooth.openSerial(endereco);       await bt.write(doc);    await bt.close();
const usb = await Quil.usb.open(nome);  await usb.claim(0);  await usb.transferOut(0x01, doc);
```
Largura 58 mm = 384 pontos; 80 mm = 576 (`.image(canvas)`). Etiquetas (ZPL/TSPL): envie o texto do comando por TCP.
Impressora comum: `Quil.print.page`.

## Câmera e microfone ao vivo
```js
const stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 1920 } } });
video.srcObject = stream;
const [track] = stream.getVideoTracks();
const caps = track.getCapabilities();           // zoom, torch, focusMode... quando o aparelho oferecer
if (caps.zoom) await track.applyConstraints({ advanced: [{ zoom: 2 }] });
const rec = new MediaRecorder(stream, { mimeType: 'video/webm' });
const ctx = new AudioContext();  const fft = ctx.createAnalyser();  ctx.createMediaStreamSource(stream).connect(fft);
```
Permissões `camera`/`microphone` (o diálogo do Quil aparece no primeiro uso).
