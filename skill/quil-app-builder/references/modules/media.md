# Mídia: câmera, imagens, vídeo, PDF, galeria

```js
const foto = await Quil.camera.takePhoto();                       // File JPEG (permissão camera)
await Quil.fs.writeFile('fotos/orig.jpg', foto);
await Quil.media.transform('fotos/orig.jpg', 'fotos/mini.webp', { resize: { maxSide: 640 }, quality: 80 });
await Quil.media.transform('fotos/orig.jpg', 'fotos/pb.jpg', { grayscale: true, contrast: 1.2 });
const info = await Quil.media.imageInfo('fotos/orig.jpg');          // dimensões + EXIF
const v = await Quil.media.videoInfo('videos/a.mp4');
await Quil.media.videoFrame('videos/a.mp4', 'videos/capa.jpg', { timeMs: 1500 });
const { pages } = await Quil.media.pdfInfo('docs/manual.pdf');
await Quil.media.pdfPage('docs/manual.pdf', 0, 'docs/p1.png', { width: 1200 });
await Quil.media.saveToGallery('fotos/mini.webp');                  // storage.files
```
`transform` também converte formato e remove EXIF (não é copiado).

## Ao vivo, gravação e processamento
Use as APIs web: `getUserMedia` (camera/microphone), `MediaRecorder` (webm), `<canvas>`, Web Audio (`AnalyserNode` = FFT),
`BarcodeDetector` quando existir (senão uma biblioteca como jsQR). Transcodificação pesada: `Quil.ffmpeg` (Linux do Quil).

## Player na notificação, na tela bloqueada e no fone (4.12.0)
Use o padrão da Web; o Quil cria a sessão de mídia do Android enquanto há áudio ou vídeo tocando:
```js
navigator.mediaSession.metadata = new MediaMetadata({ title: 'Faixa', artist: 'Autora', artwork: [{ src: 'capa.png', sizes: '512x512' }] });
navigator.mediaSession.setActionHandler('nexttrack', proxima);     // play, pause, previoustrack, nexttrack, seekto, stop
await Quil.background.keepAlive(true);                             // para seguir tocando fora do app (permissão background)
```
Janela compacta por cima dos outros apps, sem permissão: `Quil.display.pip({ aspect: [16, 9], auto: true, actions: [{ id: 'pausar', title: 'Pausar', icon: 'pause' }] })`
e `Quil.display.onPip((tipo, d) => …)` (esconda a interface quando `d.active`; nela a página não recebe toques).

## Documentos
PDF: gere com jsPDF/pdf-lib ou `Quil.print.page` (salvar como PDF); leia com pdf.js ou `Quil.media.pdfPage`.
Planilhas/DOCX: SheetJS, docx, mammoth (inclua a biblioteca no pacote para funcionar offline).
