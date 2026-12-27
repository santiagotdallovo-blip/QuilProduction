# Personalização: tema do sistema, gestos e bloquear a tela — desde 4.5.1

`Quil.customization` não precisa de permissão. O Android **não deixa** um app mudar o tema do sistema, substituir a
central de controle (cortina) nem a tela de bloqueio segura: o app **segue** o tema e oferece a própria interface.

## Seguir o tema do sistema

```js
const t = await Quil.customization.theme();
// {dark, fontScale, animationScale, reduceMotion, contrast, dynamicColors, source: 'system'|'wallpaper'|'default',
//  roles: {primary, onPrimary, primaryContainer, secondary, tertiary, surface, onSurface, surfaceVariant, outline, background...},
//  palette: {accent1, accent2, accent3, neutral1, neutral2} (tons '0'...'1000', Android 12+), wallpaper: {primary, secondary, tertiary}}
const css = await Quil.customization.applyCss();   // variáveis CSS + color-scheme, acompanhando as mudanças
```

```css
body { background: var(--quil-background, #fff); color: var(--quil-on-surface, #111);
       font-size: calc(16px * var(--quil-font-scale, 1)); }
.botao { background: var(--quil-accent, #6750a4); color: var(--quil-on-accent, #fff); }
.cartao { background: var(--quil-surface-variant, #eee); border: 1px solid var(--quil-outline, #888); }
html[data-quil-reduce-motion] * { animation: none !important; transition: none !important; }
```

- Android 12+: `source: 'system'` — os mesmos tons do Material You que o sistema usa (mudam com o papel de parede).
- Android 8.1–11: `source: 'wallpaper'` — só `primary` vem da cor do papel de parede; o resto é neutro.
- Sempre use um valor padrão no `var(..., padrão)`: no Android 8.0 ou fora do Quil não há variáveis.
- `onChange(fn)` avisa quando o usuário liga o modo escuro, muda a fonte ou o papel de parede (a página não recarrega).
- `reduceMotion` = animações desligadas nas opções do Android: respeite.

## Gestos

```js
const g = Quil.customization.gestures(document.querySelector('#area'), {
  swipeUp: () => abrirGaveta(), swipeDown: () => Quil.controlCenter.panel('volume'),
  doubleTap: () => Quil.lockscreen.lock().catch(() => {}), longPress: d => menu(d.x, d.y),
  pinchEnd: d => d.scale < 0.8 && visaoGeral(),
}, { doubleTapMs: 300 });
// cada função recebe {x, y, dx, dy, velocity, direction, edge, scale, pointerType}; g.destroy() solta tudo
```
- São eventos de ponteiro do navegador (dedo, mouse, caneta). `edge` diz se o gesto começou na borda (24 px).
- O elemento deixa de rolar no eixo do gesto: só `swipeLeft/Right` → `touch-action: pan-y` (a rolagem vertical continua);
  só `swipeUp/Down` → `pan-x`; `swipe`, `pinch` ou os dois eixos → `none`. Dentro de uma lista que rola, use só um eixo.
- Gestos na borda da tela competem com os do Android (voltar, início): deixe 24 px livres nas bordas laterais.
- Na TV não há toque: ofereça o mesmo por teclas (veja [display-tv](display-tv.md)).

## Bloquear a tela (permissão `lockscreen.lock`)

```js
const st = await Quil.lockscreen.status();   // {canLock, lockAccess, locked, secure}
try { await Quil.lockscreen.lock(); }
catch (e) {
  if (e.code === 'android_special_permission_needed') aviso('Ative "Quil: bloquear a tela" na tela que abriu e toque de novo.');
  else if (e.code === 'unsupported') aviso('Este aparelho não permite (TV).');
}
```
- Apaga a tela e bloqueia como o botão liga/desliga. Precisa ativar o Quil como **administrador do aparelho** com uma
  única política (bloquear a tela); o Quil abre a tela do Android na primeira vez. O usuário desliga na Central de
  permissões do Quil. Enquanto ligado, desinstalar o Quil pede para desligar antes (o Android oferece).
- No máximo um bloqueio a cada 10 s por app (`rate_limited`).
- Depois desse bloqueio o Android pode exigir o PIN em vez da digital/rosto (comportamento do sistema; não medido no
  emulador, que não tem digital configurada).
- Não desbloqueia nada: para pedir o desbloqueio use `Quil.lockscreen.requestUnlock()`.

Testado no emulador Android 17 (4.5.1): paleta e papéis iguais aos do sistema, variáveis CSS, troca do modo escuro sem
recarregar, gestos com toques reais injetados (toque, toque duplo, pressionar, deslizar, pinça), bloqueio real com a tela
apagando. Sem aparelho físico.
