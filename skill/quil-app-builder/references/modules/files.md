# Arquivos: `Quil.fs` (do app) e `Quil.files` (do usuário)

## Arquivos do próprio app — sem permissão
Pasta privada (cota 16 GB, apagada com o app). Também servida em `/_quil/data/<caminho>` com Range.
```js
await Quil.fs.writeJSON('dados/config.json', { tema: 'escuro' });
const cfg = await Quil.fs.readJSON('dados/config.json');
await Quil.fs.writeFile('fotos/a.jpg', blob);                  // Blob, ArrayBuffer, TypedArray ou string
await Quil.fs.writeFile('log.txt', 'linha\n', { append: true });
video.src = Quil.fs.url('videos/aula.mp4');                    // <video>/<img>/fetch/WASM leem direto
const { entries } = await Quil.fs.list('dados');
await Quil.fs.rename('a.txt', 'arquivo/a.txt');
await Quil.fs.remove('temp', { recursive: true });
```

## Armazenamento do aparelho (`storage.all`, Android 11+)
```js
const dl = await Quil.fs.list('/storage/emulated/0/Download', { scope: 'all' });
```
Erro `android_special_permission_needed`: o usuário precisa ligar "Acesso a todos os arquivos" (o Quil abre a tela).
Nunca alcança `Android/data`, dados do Quil ou de outros apps.

## Arquivos escolhidos pelo usuário (`storage.files`)
```js
const [info] = await Quil.files.pick({ accept: ['text/csv', '.csv'] });   // [] se cancelar
if (info) {
  const texto = await Quil.files.readText(info);
  const arquivo = await Quil.files.read(info, { onProgress: (n, total) => barra.value = n / total });
}
await Quil.files.save(csv, { name: 'relatorio.csv', mime: 'text/csv' });  // Download/<app>/
await Quil.files.save(blob, { name: 'foto.png', dialog: true });          // "Salvar como"
```
`<a download href="blob:…">` também funciona (o Quil converte em `files.save`).

**Android TV e aparelhos sem seletor de arquivos (4.12.0):** o mesmo código funciona. `pick` e `<input type="file">` abrem uma tela do Quil
com um endereço e um QR, e a pessoa envia o arquivo pelo navegador do celular ou do computador na mesma rede; "Salvar como" grava em
`Download/Quil`. `pickFolder()` e a câmera do Android não existem lá e falham com `unsupported`: tenha outro caminho.

## Uma pasta do usuário e "salvar no mesmo arquivo" (4.12.0, `storage.files`)
```js
const pasta = await Quil.files.pickFolder();                       // o mesmo que showDirectoryPicker(); a pessoa escolhe
for await (const [nome, item] of pasta.entries()) if (item.kind === 'file') ler(await item.getFile());
const h = await pasta.getFileHandle('notas.md', { create: true }); const w = await h.createWritable(); await w.write(texto); await w.close();

const [arq] = await showOpenFilePicker({ types: [{ accept: { 'text/plain': ['.txt', '.md'] } }] });   // abrir e gravar no MESMO arquivo
```
O acesso vale enquanto o app estiver aberto: ao reabrir, peça de novo (guardar o handle no IndexedDB não funciona). Cancelar rejeita com `AbortError`.
