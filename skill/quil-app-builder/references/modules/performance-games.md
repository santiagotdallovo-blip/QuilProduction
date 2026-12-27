# Desempenho, jogos e programas de outros sistemas (4.13.0)

Use `"minQuil": "4.13.0"` se depender destas funções; ou detecte: `if (Quil.performance) …`.

## O perfil que a pessoa escolheu: `Quil.performance` — testado no emulador
Em Detalhes > Desempenho a pessoa escolhe Automático, Economia, Equilibrado, Desempenho sustentado ou Personalizado. **O Quil já aplica**:
`requestAnimationFrame` respeita o teto de quadros, `devicePixelRatio` a escala de desenho e `navigator.hardwareConcurrency` o número de threads.
Um jogo que usa isso não precisa de mais nada. Use a API para o que só o app sabe cortar:
```js
let sair;
// {mode: 'automatico' | 'economia' | 'equilibrado' | 'sustentado' | 'personalizado', fps (null = ritmo da tela), scale, threads, reduced: 0..3, reasons}
function qualidade(p) {
  renderer.setPixelRatio(devicePixelRatio);  // já vem com a escala do perfil
  sombras.enabled = p.reduced === 0;  maxParticulas = p.reduced > 1 ? 200 : 2000;
}
if (Quil.performance) { qualidade(Quil.performance.current()); sair = Quil.performance.onChange(qualidade); }
```
- `onChange` chega quando a pessoa troca o perfil e quando o Quil cede por calor ou bateria (`reasons` diz por quê). Não aumente a qualidade por conta
  própria logo depois: o Quil devolve aos poucos.
- Um laço dentro de um **Worker** não é alcançado pelo teto de quadros: mande `p.fps` para ele.
- `reasons` são frases prontas em português que explicam o plano inteiro; só diga "reduzido" quando `reduced > 0`.
- `stats()` traz a última medição (`fps`, `p50`, `p95`, `worst`, em ms) quando o medidor está ligado; senão `null`. Mostre "sem medição", nunca um número.
- Se quem desenha não é a página (um emulador, um motor em WASM), diga: `Quil.performance.renderer('DOSBox-X')`.
- Não existe API para clock, overclock ou prioridade do Android: não prometa.

## Controles — testado com controle virtual (`uinput`), não com um físico
`navigator.getGamepads()` e os eventos `gamepadconnected`/`gamepaddisconnected` seguem o padrão da Web no WebView e no GeckoView (o Quil os fornece),
com vibração em `pad.vibrationActuator.playEffect('dual-rumble', { duration, strongMagnitude, weakMagnitude })`. Leia o estado a cada quadro:
```js
const pad = navigator.getGamepads().find(p => p && p.connected);
if (pad) { mover(pad.axes[0], pad.axes[1]); if (pad.buttons[0].pressed) pular(); }
addEventListener('gamepaddisconnected', pausar);      // sempre: a pilha acaba no meio do jogo
```
- **App que não lê controles** recebe teclado e mouse no lugar (setas, WASD, ponteiro na alavanca direita), do jeito que a pessoa montou em Detalhes >
  Controles. Basta o app aceitar teclado e mouse direito, com `KeyboardEvent.code`.
- `Quil.display.gamepad(fn)` continua valendo para quem quer os eventos crus.
- Select + Start abre a Central do Quil e nunca chega ao app: não use essa combinação. O botão Xbox/PS também é do sistema.
- Controles na tela feitos pelo Quil: nascem com uma alavanca, ABXY, gatilhos, Exibir e Menu; o botão "+" (ou "Todos os botões", em Controles do app) traz a segunda alavanca, o direcional, L3 e R3. A página recebe tudo por `navigator.getGamepads()`, como de um controle físico. Diga no jogo quando ele precisa dos extras.

## Programas de Windows, MS-DOS e discos
Quem importa um `.exe`, `.msi`, `.bat`, `.com` ou `.jar` no Quil recebe um app pronto: **não escreva um app só para embrulhar um programa**. O Quil
escolhe o motor (Boxedwine para 16 e 32 bits, DOSBox-X para MS-DOS, Wine no Linux do Quil para 64 bits, .NET, instaladores e Direct3D 10 a 12) e a
pessoa pode trocar. Diga a ela o que esperar: jogo 3D pesado, proteção contra cópia, anti-trapaça e drivers não funcionam.
- O perfil de desempenho do app vale para o programa: o teto de quadros segura a tela nos três motores (e, com DXVK ou VKD3D-Proton, o próprio jogo); as threads valem para os programas que rodam no Linux do Quil. A resolução é a do programa, nos Ajustes dele.

## Provas de compatibilidade: `Quil.compat` — testado
Para um app que **é** um emulador ou motor. Registre só o que aconteceu; o Quil anota aparelho, GPU e versão:
```js
const t = performance.now();
try { await motor.abrir(jogo); await Quil.compat.record({ engine: 'meu-motor 2.1', opened: true, seconds: (performance.now() - t) / 1000 }); }
catch (e) { await Quil.compat.record({ engine: 'meu-motor 2.1', opened: false, failure: e.message }); }
```
Anote ao abrir, e não só ao fechar (a pessoa pode sair do app com o jogo aberto): `record` devolve `{ id, state }`, e chamar de novo com esse `id`
completa a mesma linha. O tempo de jogo o Quil conta sozinho, com o app na frente. `opened: true` chega no máximo a "iniciou". "Jogável" quem afirma é a pessoa.
