# Tela adaptativa, controles e Android TV — desde 4.5.0

Sem permissão: tudo aqui afeta só a janela do próprio app (não funciona na janela flutuante).

## Tela

```js
const t = await Quil.display.info();
// {width, height (dp), density, rotation, orientation, refreshRate, refreshRates, systemBars, keyboard {visible, height},
//  cutout {top, left, bottom, right, rects}, cutoutMode, brightness, tv, hdr, wideColor, input {keyboard, mouse, touch, gamepads},
//  window {immersive, source, declared, user, zoom {page, source, declared, user}, multiWindow, pip}}   // window: desde 4.8.0
const obs = await Quil.display.onChange(info => relayout(info));   // rotação, tamanho, teclado físico
await Quil.display.brightness(1);        // leitor de QR, apresentação: só esta janela; null volta ao do sistema
await Quil.display.refreshRate(120);     // jogos e animações: o Android escolhe o modo mais próximo
await Quil.screen.immersive(true);       // PEDE tela cheia (barras somem); resolve com o que vale: {immersive, source, ...}
await Quil.display.cutout('shortEdges'); // modo do recorte da JANELA em tela cheia (a página continua fora do recorte; ver abaixo)
await Quil.screen.orientation('landscape'); /* ... */ await Quil.screen.orientation('auto');   // devolve a rotação
```
**A página fica sempre dentro da área segura**: o Quil a afasta das barras do sistema, do recorte da câmera e do teclado, em qualquer
rotação, dentro e fora da tela cheia (medido em retrato, paisagem, paisagem invertida e de volta, com um recorte de 136 px: a página ocupa
a tela menos o recorte e nenhum botão fica embaixo dele). Em tela cheia a faixa do recorte fica preta. `info().cutout` continua dando
as medidas, mas você não precisa desviar de nada: `env(safe-area-inset-*)` vale **0** aqui, com ou sem `viewport-fit=cover`.

### Tela cheia nativa (4.8.0)

A tela cheia deixou de depender de o app chamar `Quil.screen.immersive` depois de carregar. Quem decide, do mais forte ao mais fraco:
1. **o botão "Sair da tela cheia"** (canto da tela, dentro da área segura, alvo de 48 dp, com nome para o TalkBack; no teclado, a tecla
   Esc faz o mesmo): vale até o app fechar;
2. **a escolha do usuário** em Detalhes → Janela ("Seguir o app", "Sempre" ou "Nunca"); o aviso após sair oferece "Não pedir mais";
3. **o pedido do app** em tempo de execução (`Quil.screen.immersive(on)`, como sempre);
4. **a declaração no manifesto**: `"display": "immersive"`. Vale ANTES do primeiro desenho (a janela já abre sem as barras, indo até as
   bordas, e a página continua fora do recorte da câmera). Sem a declaração vale o ajuste geral do Quil, que desde a 4.12.0 é tela cheia
   (`info().window.declared` vem `null`).

**O ícone de sair (4.12.0):** o usuário escolhe em Ajustes, ou por app em Detalhes → Janela: mostrar, some sozinho após 4 s (padrão) ou esconder. Não
desenhe por cima do canto nem conte com ele visível; o Esc só sai da tela cheia enquanto o ícone não está escondido.

Consequências para o app: nunca dependa de tela cheia para funcionar; `Quil.screen.immersive(true)` pode responder `{immersive: false,
source: 'user'}`; mantenha o `max(16px, env(safe-area-inset-*))` do contêiner raiz mesmo assim: no Quil o valor é 0 e ele não atrapalha, e
fora dele (navegador, app exportado, outro hospedeiro) é ele que afasta o conteúdo do recorte. As barras voltam por um instante com o
gesto de borda. Ao voltar de um seletor de arquivos, de um diálogo ou de outro app a política é aplicada de novo. BACK NÃO sai da tela
cheia (continua sendo o voltar do app: histórico e depois fechar); a saída é o botão. Atualizar o app com outro `display` vale na hora,
mesmo com a janela aberta.

**Tamanhos de tela (medido no emulador, tela cheia):** telefone estreito de 320 dp, tablet de 10 pol. em retrato e em paisagem, dobrável
aberto (2208×1840) e meia tela de telefone: a página ocupa a janela inteira, o botão de saída fica inteiro dentro dela com 48 dp ou mais
e os botões do zoom têm 44 dp ou mais. Isto simula o TAMANHO e a densidade (`wm size`/`wm density`); **não** foram verificados a postura
nem a dobradiça de um dobrável de verdade, janela flutuante, modo desktop, monitor externo nem TV com esta política (a imagem do emulador
não traz `freeform_window_management`, e não há aparelho real).

### Zoom seletivo (4.8.0)

A escala da página é fixa: pinçar ou tocar duas vezes na barra, nos menus, nos botões ou nos campos não muda nada. Só os componentes
que o app marca ampliam, sem bloquear gestos no documento todo:

```html
<div data-quil-zoom data-quil-zoom-max="6" data-quil-zoom-label="Mapa" style="height:300px">
  <img src="mapa.jpg" style="width:100%">          <!-- o primeiro filho é o que amplia -->
</div>
```
```js
const z = Quil.zoom.attach(document.getElementById('foto'), { max: 8, controls: true });
z.onChange(({scale, x, y}) => salvar(scale)); z.zoomTo(3); z.reset();
```

Pinça (com arrasto junto), arrastar quando ampliado, toque duplo NO componente, Ctrl+roda, teclado (`+`, `-`, `0`, setas) e três botões
na tela (Ampliar, Reduzir, Restaurar o tamanho) para quem não consegue o gesto. O `touch-action: none` vale só no componente; o resto da
página continua rolando e selecionando. Quem já amplia sozinho (Leaflet, PDF.js, Mapbox) não precisa de nada.
O usuário pode liberar o zoom da PÁGINA inteira em Detalhes → Janela (acessibilidade): aí a pinça vale em qualquer lugar, mesmo que a
página tenha `user-scalable=no`.

**Acessibilidade (medido):**
- **TalkBack**: o botão "Sair da tela cheia" é lido, ativado por duplo toque e devolve o host ao normal. Nos controles do zoom o TalkBack
  explora por toque o WebView como um todo (o mesmo acontece num WebView puro, sem o Quil), e chega aos botões Ampliar, Reduzir e
  Restaurar o tamanho por navegação (deslizar); o duplo toque neles chega à página como um clique de verdade.
- **Teclado**: `Tab` alcança os três botões e o componente; `+`, `-`, `0` e as setas operam o zoom. Para **sair da tela cheia** use a tecla
  **Esc** (como no navegador): o `Tab` fica dentro da página e NÃO alcança o botão nativo "Sair da tela cheia" (medido: o WebView só
  entrega o foco por busca direcional e o botão fica dentro da área dele). Enquanto o botão está na tela o Esc é do Quil e não chega à
  página; fora da tela cheia o Esc é da página, como sempre. Não use o Esc como único meio de fechar algo importante do app em tela cheia.
- **Lupa do Android** (ampliação de tela): amplia a tela por cima do app; a escala, a largura e os pixels por dp da página não mudam e os
  botões do zoom continuam funcionando com ela ligada. O gesto de triplo toque que liga a lupa não foi exercitado (o emulador não o
  entregou à lupa); ela foi ligada por um serviço de acessibilidade de teste.
- **Tamanho do texto do sistema**: o Quil repassa a escala de fonte do Android ao texto da página (`textZoom`; medido: 16 px viram
  24 px com 150%, tanto em `rem` quanto em `px`). Dê às caixas de texto `min-height`, não `height` fixo, e deixe o texto quebrar linha.

## Teclado, mouse e controles

Teclado físico e mouse chegam à página como no navegador (`keydown`, `pointer*`, `wheel`). Controles: desde a 4.13.0 use o padrão da Web,
`navigator.getGamepads()` (o WebView puro não enxerga o controle; o Quil o fornece), com vibração e giroscópio: veja
[performance-games](performance-games.md). Para eventos crus, ou em versões anteriores:

```js
const ctrl = await Quil.display.gamepad((tipo, d) => {
  if (tipo === 'button' && d.pressed && d.button === 'a') pular();
  if (tipo === 'axes') mover(d.axes.lx, d.axes.ly);        // -1..1; também rx, ry, hatX, hatY, lt, rt
});
// ctrl.gamepads: [{id, name}]; enquanto aberto, os botões do controle vão para a página (não para o WebView)
await ctrl.close();
```

## Android TV

O Quil aparece no launcher da TV (banner próprio) e funciona sem tela de toque. Na TV:
- `Quil.display.info().tv === true`; a tela é grande (~960×540 dp) e vista de longe: letras de 24 px ou mais.
- O controle remoto (D-pad) chega à página como `keydown` com `ArrowUp/Down/Left/Right` e `Enter`; Voltar fecha o app
  (ou volta no histórico da página). Faça a navegação por foco: elementos com `tabindex="0"`, um `:focus` bem visível
  e `element.focus()` no primeiro item ao abrir.
- Tela inicial para TV: `Quil.launcher.apps()` traz também os apps que só têm a entrada da TV (`tv: true`; antes da
  4.5.1 eles ficavam de fora) e `launch` os abre.
- Um botão que se desativa ou some ao ser apertado leva o foco junto: devolva-o com `focus()` ao próximo item, senão o próximo OK não faz nada.
- A TV não tem seletor de arquivos: `Quil.files.pick` recebe pela rede (veja modules/files.md) e `pickFolder` falha com `unsupported`.
- Não dependa de toque, hover nem gestos; sem câmera, GPS, NFC, sensores e telefonia na maioria das TVs (confira com
  `Quil.capabilities()`).
