# Qualidade: interface, offline, desempenho, dados e planos B

Leia antes de codar qualquer app que não seja um teste de uma tela.

## Tela: a política padrão (4.8.0)
Todo app novo nasce com isto, **sem o usuário precisar pedir** (o validador avisa quando falta; são avisos, o app abre assim mesmo):
- **Viewport**: `<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">`. Nunca largura em pixels
  (`width=1280`), nunca `user-scalable=no` / `maximum-scale=1` (o Quil já mantém a moldura estável e o zoom é opt-in, abaixo).
- **Layout fluido**: `box-sizing: border-box`; larguras em `%`, `rem`, `clamp()` ou `max-width`; nada de `width` fixo acima de ~480 px
  nem `min-width` acima de ~360 px (força rolagem lateral no celular); `@media (min-width: …)` à vontade para tablet e TV.
- **Altura**: `min-height: 100vh; min-height: 100dvh;` (a segunda vale onde existe; `vh` sozinho erra com a barra de endereço e o teclado).
- **Áreas seguras UMA vez**, no contêiner raiz, com `max()` para não somar com a margem do app:
  `padding: max(16px, env(safe-area-inset-top)) max(16px, env(safe-area-inset-right)) max(16px, env(safe-area-inset-bottom)) max(16px, env(safe-area-inset-left));`
  (`env()` só vale com `viewport-fit=cover`; sem ele o valor é sempre 0). Filhos não repetem o espaçamento do sistema. No Quil a página
  já fica fora das barras, do recorte da câmera e do teclado, então lá o valor é 0 e o `max()` cai nos 16 px; o `env()` é para o app
  também ficar certo fora do Quil (navegador, app exportado).
- **Foco e navegação**: contorno visível em `:focus-visible` (nunca só `outline: none`), ordem natural do HTML (nada de `tabindex` > 0),
  `<main>` como ponto de referência, `lang` no `<html>`, `alt` nas imagens, alvos de toque ≥ 48 px, tudo alcançável sem toque
  (controle, teclado, leitor de tela).
- **Texto**: `rem`/`em` (e `font: 1rem/1.5`); o Quil repassa a escala de fonte do Android ao texto da página (150% faz 16 px virar 24 px,
  inclusive em `px`), então o layout precisa aguentar texto maior: `min-height` em vez de `height` fixo nas caixas de texto, quebra de
  linha, nada cortado. Teste com a fonte grande.
- **Movimento**: respeite `@media (prefers-reduced-motion: reduce)`.
- **Zoom**: o documento não amplia sozinho (pinçar ou tocar duas vezes na barra, no menu ou num campo não muda nada). Onde ampliar faz
  sentido (mapa, foto, PDF, canvas, editor) marque o componente: `<div data-quil-zoom><img src="foto.jpg" style="width:100%"></div>`
  ou `Quil.zoom.attach(el, {max: 6})` (pinça com arrasto, toque duplo, Ctrl+roda, teclado `+ - 0` e setas, e três botões na tela para
  quem não faz o gesto). O `touch-action: none` vale só no componente; o resto da página rola e seleciona como sempre. Quem já tem zoom
  próprio (Leaflet, PDF.js) não precisa de nada. Pedir `"zoom": "page"` no manifesto só se a página inteira é um documento ampliável.
- **Tela cheia**: todo app novo declara `"display": "immersive"` no manifesto (vale antes do primeiro desenho; os modelos de `templates/` e os
  exemplos já declaram) em vez de só chamar `Quil.screen.immersive(true)` depois. Troque para `"standard"` apenas se o app precisa das barras
  do sistema, e anote o motivo em `quil.development.json`. O usuário pode trocar para "Sempre" ou "Nunca" em Detalhes. O ícone de sair some
  após 4 s e pode ter sido escondido: não reserve um canto para ele, não cite esse ícone nas instruções do app e dê a cada tela o seu próprio voltar;
  não dependa de tela cheia para o app funcionar; no Quil a página nunca fica embaixo do recorte da câmera (mantenha o `env(safe-area-inset-*)`
  do contêiner raiz para o resto: navegador e app exportado).

## Interface profissional e responsiva
- `box-sizing: border-box`; layout em coluna no celular; a partir de ~700 px (tablet, deitado) use `grid`/`flex-wrap`.
- Alvos de toque ≥ 48 px; campos com fonte ≥ 16 px; `inputmode`/`type` certos para abrir o teclado certo.
- Modo escuro (`color-scheme` + `prefers-color-scheme`), contraste legível, nada que só apareça no hover.
- Todo estado visível: carregando, vazio (com o próximo passo), erro (com o que fazer), concluído.
- Ações destrutivas pedem confirmação e, quando der, têm desfazer. Botão Voltar: use `history.pushState` nas telas internas.
- Listas grandes: renderize só o que aparece (paginação ou rolagem virtual).

## Offline primeiro
- Sem `network.internet` o app roda sem rede: ponha bibliotecas, fontes e ícones **dentro do pacote** (nada de CDN).
- Guarde o estado em `Quil.sql` ou `Quil.fs` (sobrevivem a atualizações; `localStorage` serve só para preferências).
- App conectado: mostre os dados locais primeiro e sincronize depois; marque o que ainda não foi enviado; trate
  `network_error` e `timeout` com "tentar de novo". Observe a rede com `Quil.events.on(['network'], …)`.

## Desempenho e memória
- Nada pesado na thread da página: Web Worker para cálculo, WASM e leitura de arquivos grandes.
- Arquivos grandes: use `Quil.fs.url(caminho)` (streaming com `Range`) em vez de ler tudo; `Quil.download` em vez de
  `Quil.http.fetch` (limite de 16 MB); grave no SQLite em lotes (`db.batch`) com índices nas colunas consultadas.
- Libere o que abrir: `close()`/`stop()` em sockets, servidores, sensores e bancos; pare sensores ao esconder a tela
  (`visibilitychange`); `URL.revokeObjectURL`.
- Aparelho modesto: consulte `Quil.device.resources()` e o evento `memory` antes de carregar modelos ou mídias grandes.

## Dados do usuário
- Senhas, tokens e chaves só em `Quil.secrets`; nunca no HTML, no `localStorage`, no SQLite sem cifra ou no registro
  (`Quil.logs.add`).
- Ofereça exportar e importar (`Quil.backup`, com senha) e apagar tudo.
- Dados que vêm de fora (rede, Bluetooth, arquivos, outro app via `ipc`) são **não confiáveis**: mostre com `textContent`,
  nunca `innerHTML`; use parâmetros no SQL; valide antes de executar qualquer coisa. Nunca monte comando de shell ou
  Python concatenando entrada: passe por `args` ou `Quil.python.call(codigo, entrada)`.
- Servidor no aparelho: use `token`, mantenha `lanOnly` e avise quando estiver ligado.

## Falhas e permissões negadas
```js
async function tentar(acao, rotulo) {
  try { return await acao(); }
  catch (e) {
    if (e.code === 'permission_denied') aviso(`${rotulo}: permita em Detalhes do app (${e.permission}).`);
    else if (e.code === 'cancelled') return null;
    else aviso(`${rotulo} falhou: ${e.message}`);
    return null;
  }
}
```
Não repita pedidos em laço: um "não" é um "não". O app continua útil sem a permissão.

## Detectar o que existe
```js
if (!window.Quil) return aviso('Abra este arquivo no Quil.');
const c = await Quil.capabilities();                       // módulos, status, permissões, limites, não suportados
const ble = (await Quil.bluetooth.status()).le;            // hardware presente?
const linux = await Quil.termux.check();                   // {ready} ou {ready:false, code, message}
const temFfmpeg = linux.ready && (await Quil.linux.which('ffmpeg')).ffmpeg;
```

## Escolher onde rodar o código

| Precisa de | 1ª opção (funciona sem nada) | 2ª opção (poder total) |
|---|---|---|
| Cálculo, jogos, parsing | JavaScript / WASM em Worker | — |
| Python | Pyodide no pacote (offline) | `Quil.python` (motor nativo isolado, 64 bits; `pip` no Linux do Quil) |
| Node / npm | bibliotecas web no pacote | `Quil.node` (motor nativo isolado; `npm` no Linux do Quil) |
| C, C++, Rust, Go | WASM compilado antes | `Quil.compiler` (Linux do Quil: clang, rust, go) |
| Vídeo/áudio | `Quil.media`, MediaRecorder, WebCodecs | `Quil.ffmpeg` (Linux do Quil) |
| IA | modelo WASM no pacote ou API na nuvem (`Quil.ai`) | `Quil.llm` (GGUF no aparelho, CPU ou GPU Vulkan) |
| Comandos Linux | `Quil.shell` (só utilitários do Android, isolado) | `Quil.linux` (máquina virtual isolada; nativo só com o Modo de código confiável) |

## Declarar dependências no manifesto
`runtimes`, `termuxPackages` (informativos), `requires.features` (bloqueia a instalação se faltar), `optional`
(só avisa), `requires.memoryMb`/`storageMb`. O Quil **não instala nada sozinho**: se depender de pacote, o app confere
(`Quil.linux.which`) e oferece `Quil.packages.install`, que pede confirmação.

## Plano B obrigatório
Para cada recurso condicional (Linux nativo, hardware, internet, permissão), diga na tela o que falta, como resolver e o que o
app faz sem isso. Nunca simule um resultado que deveria vir do recurso real.

## Antes de entregar
1. `node scripts/validate.mjs <app>` sem erros.
2. Abra o app e percorra: primeira execução sem permissões; negar cada permissão; sem internet; fechar e reabrir.
3. Diga o que foi testado e o que não foi.
