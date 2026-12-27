# Fora do app: elementos sobre outros apps, toques em outros apps e controle (4.12.0)

Use `"minQuil": "4.12.0"`.

## Elementos sobre outros apps: `Quil.overlay` (`overlay.elements`) — testado no emulador

O Android exige também "Exibir sobre outros apps" para o Quil: na primeira chamada o Quil abre a tela e a chamada falha com
`android_special_permission_needed`. Explique antes, com um botão "Ativar", e tente de novo quando o app voltar (`visibilitychange`).

```js
// ilha no topo: recolhida mostra ícone, título e tempo; o toque expande com texto, barra e botões
const ilha = await Quil.overlay.island({ id: 'forno', icon: '🍕', title: 'Forno', text: 'Pizza de muçarela', persist: true,
  timer: { until: Date.now() + 12 * 60e3 }, progress: 0, buttons: [{ id: 'mais5', label: '+5 min' }, { id: 'parar', label: 'Parar' }],
  onevent: (tipo, d) => { if (tipo === 'action' && d.button === 'parar') ilha.close(); } });
await ilha.update({ progress: 40 });                       // só o que muda

// central de controle própria: alça na borda que abre uma página do app
await Quil.overlay.edge({ gravity: 'right', persist: true, color: '#8B7CFF',
  open: { kind: 'web', id: 'central', page: 'central.html', gravity: 'bottom', width: 'full', height: 420, closeOnOutside: true } });
await Quil.overlay.bubble({ icon: '💬', badge: '3', open: { kind: 'web', id: 'chat', page: 'chat.html', width: 320, height: 460 } });

await Quil.overlay.filter({ color: '#ff9329', opacity: 0.25, persist: true });      // luz noturna; o toque passa. Todo elemento some sozinho enquanto o Quil pergunta algo à pessoa
await Quil.overlay.hud({ gravity: 'top-left', live: ['clock', 'battery', 'ram', 'net', 'hz'] });   // informações ao vivo; o toque passa
```
- `kind: 'web'` roda uma página do SEU app com o SDK inteiro (chame `Quil.controlCenter` dentro dela para brilho, volume, mídia e lanterna).
  Converse com a página principal por `BroadcastChannel`. Janela grande tem sempre a barra com o nome do app e ✕.
- Sem `persist` o elemento some quando a página que o criou fecha. Com `persist`, um botão tocado com o app fechado abre o app e chega em
  `Quil.app.launchAction()` como `overlay:<id>:<botão>`.
- Segurar qualquer elemento mostra de qual app ele é, com Abrir e Fechar. A notificação fixa tem Parar.
- Girar, dobrar ou dividir a tela reposiciona tudo dentro da área visível.
- **O Android não permite:** substituir a cortina de notificações, cobrir a tela de bloqueio ou as Configurações, desenhar em cima de telas de senha,
  nem **gerar quadros intermediários de outro app** (interpolação): nenhum app comum recebe os quadros de outro. O que dá é pedir a taxa de
  atualização da SUA janela (`Quil.display.refreshRate`) e interpolar o SEU próprio vídeo ou jogo com `Quil.compute`.

## Tocar em outros apps: `Quil.touch` (`touch.outside`) — testado no emulador

```js
await Quil.touch.prepare({
  name: 'Coletar recompensa', repeat: 20, pause: 200, apps: ['com.exemplo.jogo'],
  steps: [
    { waitFor: 'Coletar', timeout: 15000 }, { tap: 'Coletar' },
    { if: 'Fechar anúncio', then: [{ tap: 'Fechar anúncio' }] },
    { swipe: [[0.5, 0.8], [0.5, 0.3]], ms: 300 }, { wait: 1000 }
  ],
  onevent: (tipo, d) => { if (tipo === 'stopped') mostrar(d.reason, d.message); }
});
```
`prepare` só mostra um painel do Quil com o resumo do roteiro. **Quem inicia é o usuário**, com o outro app aberto na frente. Para sozinho em
Parar, ao trocar de app, ao tocar na tela durante um gesto, ao bloquear a tela, ao revogar a permissão ou quando um `waitFor` vence.
- Prefira texto ou `id` a posições: funciona em qualquer tamanho de tela. Posições vão de 0 a 1 (fração da tela). Jogos desenhados em canvas
  não expõem texto: aí só posição.
- Recusado sempre: campos de senha, bancos, carteiras, pagamentos, loja e instalador, permissões e Configurações (`not_allowed`).
- O roteiro não devolve o texto da tela ao app: não serve para ler outros apps.
- O usuário liga "Quil: toques fora do app" em Acessibilidade. No Android 13+, por o Quil vir de um APK, antes é preciso abrir Informações do app
  Quil → ⋮ → **Permitir configurações restritas**. Ensine isso na tela do seu app.
- Muitos jogos e serviços proíbem automação nos termos de uso: avise o usuário quando for o caso.

## Controle: a Central do Quil

O botão Xbox/Guia (ou Select + Start segurados por 0,6 s) abre a Central do Quil por cima do app, com os apps recentes, favoritos e todos; B volta. Por
isso, no Quil, **não use o botão `mode` como comando do jogo**: ele só chega à página se o usuário escolher "Deixar para o app" em Ajustes →
Controle. Pause o jogo em `visibilitychange`/`blur`. Fora do Quil o botão só funciona com a opção e o serviço de acessibilidade ligados; em alguns
aparelhos o próprio Android fica com o botão e nenhum app o recebe.
