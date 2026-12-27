# O app como plataforma: linguagens, motores, tela do Quil e continuidade (4.12.0)

Use `"minQuil": "4.12.0"`. Exemplos completos: [linguagem-ipe](../../examples/linguagem-ipe.html), [dois-motores](../../examples/dois-motores.html) e
[interface-propria](../../examples/interface-propria.html).

## Criar uma linguagem de programação: `Quil.forge` — testado
O app declara a linguagem; qualquer app do Quil passa a compilá-la. O compilador é um JavaScript que define `compile(input)` e roda num processo
isolado, sem rede e sem dados.
```json
"languages": [{ "id": "ipe", "name": "Ipê", "version": "1.0.0", "extensions": ["ipe"], "compiler": "#compilador", "library": "#biblioteca", "sample": "#exemplo" }]
```
```js
// compilador (arquivo do pacote ou <script type="quil+code" id="compilador">)
function compile({ source, path, files, options }) {
  // devolva js, wasm (bytes) ou html; map é opcional. Erro do programa vai em diagnostics, nunca como exceção
  return { ok: true, js: codigo, diagnostics: [{ line: 3, col: 5, message: 'Variável não usada', severity: 'warning' }] };
}
// em qualquer app
const r = await Quil.forge.compile({ language: 'ipe', source: texto });
if (!r.ok) return mostrar(r.diagnostics);
```
Rode o resultado num `<iframe sandbox="allow-scripts">` ou num Worker, nunca com `eval` na sua página: o código é do usuário.

## Criar um motor (jogo, simulação, som, animação): `engines` — testado
Um motor é um módulo ES que exporta `create(host)` e devolve só o que souber fazer. O laço, o tamanho, o toque, o relógio fixo e o salvar são do Quil.
```json
"engines": [{ "id": "faisca", "name": "Faísca", "version": "1.0.0", "module": "#motor", "handles": ["particulas"] }]
```
```js module
export function create(host) {                       // {canvas, project, size, clock: {now, fixed}, audio(), files(caminho), emit(nome, dados), quality}
  const g = host.canvas.getContext('2d'); let est = { x: 0 };
  return {
    load(projeto) {}, resize(w, h, dpr) {}, event(e) {},
    frame(dt) { est.x += dt * 60; g.clearRect(0, 0, host.size.width, host.size.height); g.fillRect(est.x, 20, 20, 20); },
    save: () => est, restore: e => { est = e; }, stop() {}
  };
}
```
```js
// quem usa
const m = await Quil.forge.engine({ id: 'faisca', canvas: palco, project: fase, fps: 60 });
m.on('pontos', d => placar.textContent = d.total);  m.pause();  const estado = await m.save();  await m.stop();
```
- `canvas` pode ser um elemento comum: cada motor recebe um canvas novo (um canvas que já desenhou em 2D não aceita WebGL).
- A versão fica fixada no app que usa (`update: true` troca). Escolha a qualidade por `(await Quil.hardware.tier()).choices`.
- Meça antes de prometer: `performance.now()` em volta de cada etapa, num laço com `m.step(1/60)`.

## O app como tela do Quil: `Quil.interface` (`interface`) — testado no emulador
O app desenha a tela que abre pelo ícone do Quil: lista de apps, pastas, busca. Importar, exportar, permissões e ajustes continuam sendo telas do Quil.
```js
const { apps, folders } = await Quil.interface.apps();
desenhar(apps, folders);
await Quil.interface.ready({ actions: { open: abrir, search: buscar, import: importar, organize: organizar, update: atualizar, export: exportar, original: voltar } });
botao.onclick = () => Quil.interface.native('import');      // telas do Quil: 'details', 'export', 'permissions', 'settings', 'games', 'files', 'performance', 'reading', 'central', 'original'…
await Quil.interface.onChange(recarregar);
```
- `status().essential` diz as ações que `ready()` exige. Sem `ready()` em 12 s, sem uma ação essencial ou se a página cair, a tela original volta sozinha.
- `apply()` pede a troca: a pessoa experimenta 30 s e só fica se aceitar. Deixe sempre à vista um botão para `native('original')`.

## Continuar em outro aparelho: `Quil.session` — testado entre duas instalações, não entre dois aparelhos físicos
`Quil.fs`, `Quil.sql` e, desde a 4.13.0, o que o navegador guarda (localStorage, IndexedDB, OPFS, caches) vão junto sozinhos. O que está só na tela ou na
memória precisa disto:
```js
Quil.session.onSave(() => ({ aba, rascunho: campo.value, tempo: video.currentTime }));
Quil.session.onRestore((e, info) => {
  if (!e) return comecarDoZero();                           // 4.13.0: info.switched, outra pessoa entrou e não tem nada guardado
  aba = e.aba; campo.value = e.rascunho;
  if (info.moved) { ajustar(info.here.choices); if (info.missing.length) avisar('Aqui não há: ' + info.missing.join(', ')); }
});
if (Quil.session.onError) Quil.session.onError(e => avisar('Não foi possível guardar: ' + e.message));   // 4.13.0
botao.onclick = () => Quil.session.send();                  // código na tela (rede local) ou arquivo
```
Com `Quil.login`, cada pessoa tem a própria sessão. Permissões, segredos e Service Workers **não** vão: peça de novo no aparelho novo. Os aparelhos não sincronizam: quem recebe escolhe entre substituir e guardar como cópia.
