# Tela inicial, papel de parede, tela de bloqueio e blocos rápidos — desde 4.4.0

**Limite do Android (não do Quil):** nenhum app comum substitui a **central de controle** (a cortina das configurações
rápidas) nem a **tela de bloqueio segura**. O que existe e o Quil oferece:

| Quer | Use | Permissão |
|---|---|---|
| Ser a tela inicial (botão Início) | `Quil.launcher.setAsHome()` — o usuário confirma e escolhe o Quil como launcher | `launcher` |
| Lista e abertura dos apps instalados | `Quil.launcher.apps({icons: true})`, `Quil.launcher.launch(pkg)` | `launcher` |
| Papel de parede da tela inicial e da tela de bloqueio | `Quil.wallpaper.set(imagem, {target: 'home'\|'lock'\|'both'})` | `wallpaper` |
| Aparecer sobre a tela de bloqueio (relógio, painel) sem desbloquear | `Quil.lockscreen.show(true)` | `lockscreen` |
| Pedir o desbloqueio de verdade (PIN, digital) | `Quil.lockscreen.requestUnlock()` | — |
| Bloquear a tela agora (dois toques na tela inicial) — 4.5.1 | `Quil.lockscreen.lock()` ([customization](customization.md)) | `lockscreen.lock` |
| Seguir o tema do sistema, gestos — 4.5.1 | `Quil.customization` ([customization](customization.md)) | — |
| Bloco na cortina (configurações rápidas) | `Quil.tiles.set({label, action, add: true})`; o toque abre o app com `Quil.app.onLaunch` | `tiles` |

```js
// launcher: grade de apps
const apps = await Quil.launcher.apps({ icons: true, size: 96 });
grade.innerHTML = apps.map(a => `<button data-p="${a.package}"><img src="${a.icon}"><span>${a.label}</span></button>`).join('');
grade.onclick = e => { const b = e.target.closest('button'); if (b) Quil.launcher.launch(b.dataset.p); };
document.querySelector('#quil').onclick = () => Quil.launcher.openQuil();   // OBRIGATÓRIO: saída para o Quil

const st = await Quil.launcher.status();      // {chosen, quilIsDefault, isHome, runningAsHome}
if (!st.isHome) botaoVirarTelaInicial.hidden = false;   // chama Quil.launcher.setAsHome()
// Ao escolher o Quil no diálogo, o Android vai NA HORA para a tela inicial nova (este app, numa tela própria do Quil):
// a promessa de setAsHome() só responde quando a tela onde ela foi chamada volta à frente. Não espere por ela.

await Quil.wallpaper.set(await (await fetch('fundo.jpg')).blob(), { target: 'both' });
await Quil.tiles.set({ label: 'Luz da sala', subtitle: 'desligada', action: 'alternar-luz', add: true });
Quil.app.onLaunch(acao => { if (acao === 'alternar-luz') alternar(); });
```

## Central de controle, notificações, uso dos apps e acessos especiais (4.5.0)

A central do sistema não pode ser trocada; uma tela inicial do Quil pode ter a **sua própria** central:

| Quer | Use | Permissão do app | Acesso especial do Quil (o usuário liga no Android) |
|---|---|---|---|
| Volume, lanterna, painéis do Android | `Quil.controlCenter.volume({stream, value})`, `.torch(true)`, `.panel('wifi')` | `controlcenter` | — |
| Brilho do sistema | `Quil.controlCenter.brightness(0.6)` / `({auto: true})` | `controlcenter` | `writeSettings` |
| Não Perturbe | `Quil.controlCenter.dnd('priority')` | `controlcenter` | `dnd` |
| Mídia tocando em outros apps | `Quil.controlCenter.media.list()`, `.command('toggle')` | `controlcenter` | `notificationListener` |
| Notificações de outros apps | `Quil.notificationListener.list()`, `.subscribe(fn)`, `.dismiss(key)` | `notifications.read` | `notificationListener` |
| Apps mais usados | `Quil.launcher.usage({days: 7})` | `apps.usage` | `usageStats` |
| Ver/abrir os acessos especiais | `Quil.access.status()`, `Quil.access.open('dnd')` | — | — |

```js
const cc = await Quil.controlCenter.status();          // volume, brilho, lanterna, dnd, media.canControl
await Quil.controlCenter.volume({ stream: 'music', value: Math.round(cc.volume.music.max / 2) });
try { await Quil.controlCenter.media.command('toggle'); }
catch (e) { if (e.code === 'android_special_permission_needed') aviso('Ligue "' + e.permission + '" na tela que o Android abriu'); }
const sub = await Quil.notificationListener.subscribe((tipo, n) => atualizarContador(tipo, n.package));
const acessos = await Quil.access.status();             // [{id, title, granted, supported}]
```
Sem o acesso especial, o método falha e o Quil abre a tela do Android (no máximo uma vez por minuto por app e acesso).
Em consultas automáticas (ao abrir um painel, em intervalos), confira `Quil.access.status()` antes e só chame quando
o acesso estiver ligado; deixe o pedido para um toque do usuário.
### Papel de parede: recorte, prévia e animado (4.5.0, permissão `wallpaper`)

```js
await Quil.wallpaper.set(foto, { target: 'home', crop: { x: 200, y: 0, width: 1080, height: 2400 } });
await Quil.wallpaper.preview(foto);                       // tela do Android: o usuário ajusta e aplica
await Quil.wallpaper.live.set({ fps: 30, shader: `
  void mainImage(out vec4 cor, in vec2 p) {
    vec2 uv = p / iResolution.xy;
    cor = vec4(0.5 + 0.5 * cos(iTime + uv.xyx + vec3(0, 2, 4)), 1.0);
  }` });                                                    // erro de compilação: e.code === 'bad_shader'
```
O papel de parede animado para quando não aparece; `iTouch` é o último toque e `iOffset` a página da tela inicial.

### Widgets de outros apps (permissão `widgets.host`)

```js
const lista = await Quil.appWidgets.providers();          // [{provider, label, app, minWidth, minHeight, ...}]
const relogio = lista.find(p => /clock|relógio/i.test(p.label));
const { widgetId } = await Quil.appWidgets.add(relogio.provider);   // o Android pede autorização
const vaga = document.querySelector('#vaga-relogio');      // um elemento com o tamanho do widget
const ligacao = Quil.appWidgets.attach(widgetId, vaga);     // o widget acompanha o elemento
// guarde widgetId (Quil.storage) e na próxima abertura: Quil.appWidgets.list() + attach de novo
```
O widget é uma view nativa por cima da página: elementos da página não ficam por cima dele. Remova com
`Quil.appWidgets.remove(id)`; remover o app do Quil apaga os vínculos.

O usuário vê e muda tudo em **Central de permissões** (menu ⋮ do Quil): a camada Android → Quil (acessos especiais e
permissões do Android) e a camada Quil → apps (cada permissão e o estado em cada app). Notificações do próprio Quil
(de outros apps do Quil) nunca são entregues.

## Regras
- Uma tela inicial **sempre** oferece um botão para o Quil (`Quil.launcher.openQuil()`); Voltar não fecha a tela inicial.
- Se o app for removido (ou nunca tiver sido escolhido) a tela inicial do Quil abre a lista do Quil: o usuário nunca
  fica sem launcher. Para voltar ao launcher anterior: Configurações do Android > Apps padrão > Tela inicial, ou
  `Quil.launcher.clearHome()`.
- A lista de apps instalados revela o que o usuário usa: só peça `launcher` se o app for mesmo um launcher.
- `lockscreen.show(true)` mostra o app a quem pegar o aparelho bloqueado: não mostre dados pessoais nessa tela.
- 3 blocos no total para todos os apps do Quil; cada app vê e altera só os seus.

## Testado
Emulador Android 17: lista com ícones, abertura recusada fora da gaveta, confirmação e recusa de `setAsHome`, a tela
inicial do Quil mostrando o app escolhido, `clearHome`, papel de parede da tela inicial, blocos (gravar, listar, outro
app recusado, remoção do app libera o bloco), `lockscreen.show`. Desde a 4.5.1, com toques reais na interface do
Android: a escolha do Quil no diálogo de launcher (o Android abre a tela inicial do Quil na hora), o toque num bloco na
cortina entregando a ação a `Quil.app.onLaunch`, a prévia do papel de parede abrindo o recortador do Android, a tela de
configuração de um widget (aceitar e cancelar) e a mídia de outro app controlada. **Não exercitados:** papel de parede
da tela de bloqueio e aparelho físico.
