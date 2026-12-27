# Android: notificações, agendamento, segundo plano, eventos, IPC, sistema, aparelho

Status (emulador): notificações, eventos, recursos, lanterna, agendamento (com o app aberto), IPC, compartilhar, imprimir,
abrir arquivo, configurações e discador verificados; `composeSms`/`composeEmail` não exercitados. Confira `Quil.capabilities()`.

## Notificações e agendamento
```js
await Quil.notifications.show({ title: 'Pronto', body: 'Exportação concluída', tag: 'exp' });
await Quil.scheduler.set('remedio', { at: new Date(2027, 0, 10, 8), repeat: 24 * 3600e3,
  notification: { title: 'Remédio', body: 'Tomar 1 comprimido' } });
await Quil.scheduler.set('resumo', { inMs: 3600e3, requireCharging: true,
  script: { engine: 'python', code: 'import quil\nquil.write_text("resumo.txt", "ok")\nprint(json.dumps({"ok": True}))' } });
await Quil.scheduler.list();  await Quil.scheduler.cancel('remedio');
```
- (4.12.0) Notificação rica, sempre com o nome do app:
  ```js
  await Quil.notifications.show({ tag: 'exp', category: 'progresso', title: 'Exportando', body: '40 de 100',
    progress: { value: 40, max: 100 }, actions: [{ id: 'cancelar', title: 'Cancelar', open: false }] });
  Quil.notifications.onAction(a => { if (a.action === 'cancelar') pararExportacao(); });   // também ao voltar à tela
  ```
  Categorias `geral`, `mensagem`, `lembrete`, `progresso` viram canais DO APP no Android: o usuário silencia uma delas ou o
  app inteiro, e aí `show` falha com `channel_muted` (consulte `Quil.notifications.channels()`). `visibility` decide o que
  aparece na tela bloqueada (`private`, o padrão, mostra só "Nova notificação" com o nome do app). Ações tocadas ficam
  numa fila do app até `takeActions`/`onAction` (sobrevivem a fechar o app e a reiniciar); a de outro app nunca chega.
  `image` (arquivo do app) mostra uma imagem grande; `messages: [{from, text, at}]` vira uma conversa; `route` faz o toque
  abrir o app e entregar `{action: 'abrir', route}` em `onAction` (leve o usuário à tela certa). Sem estilo de mídia
  (controles de tocar/pausar) aqui: o player é `navigator.mediaSession` ([media](media.md)).
  O ícone do app já vai na notificação; `icon`, `badge` (silhueta) e `color` trocam. Uma ação pode ter `reply: 'Escreva…'` (a
  resposta chega em `text`) ou `run: '<id do agendamento>'` (roda o script sem abrir o app).
- (4.12.0) **Ao vivo** (entrega, corrida, cronômetro); no Android 16+ pode ficar em destaque na barra (`n.state.promoted`), antes disso é fixa:
  ```js
  const n = await Quil.notifications.live({ tag: 'entrega', title: 'A caminho', short: '12 min', progress: { value: 30, max: 100 } });
  await n.update({ short: '9 min', progress: { value: 55, max: 100 } });  await n.end({ title: 'Chegou' });
  ```
- (4.12.0) **Quando algo acontece**, com o app fechado, em vez de hora marcada:
  ```js
  await Quil.scheduler.set('backup', { when: 'charging', script: { code: codigo, fetch: ['https://exemplo.com/dados.json'] } });
  await Quil.scheduler.set('carro', { when: { event: 'bluetooth', device: 'Meu Carro' }, notification: { title: 'Boa viagem' } });
  await Quil.scheduler.runNow('backup');  await Quil.scheduler.history('backup');   // testar e ver atraso, causa e erro
  ```
  Acontecimentos: `charging`, `internet`, `unmetered`, `bluetooth`, `boot`; `once: true` e `cooldownMs` limitam. Tela ligada, fone com fio e
  lugar ficam de fora: o Android não avisa um app fechado.
- (3.5.0) `script: { code, input, fetch }` executa código isolado com o app fechado e guarda o resultado
  (`Quil.scheduler.result`). Veja [runtimes/embedded](../runtimes/embedded.md).
- Dispara com o app fechado, então exige **"Permitir sempre"** (`schedule` e `notifications`). "Só desta vez"
  devolve `permission_not_permanent`: explique ao usuário e peça para ajustar em Detalhes do app.
- Condições (`requireCharging`, `requireNetwork`, `requireUnmetered`) não atendidas adiam 15 minutos.
- Horário exato só com "Alarmes e lembretes exatos" ligado para o Quil (medido: 18 ms, até em repouso profundo); sem isso o Android
  escolhe o momento (medido: ~2 min depois). Os alarmes são recriados após reiniciar o aparelho e quando o Quil é aberto. Uma falha do script agendado aparece em Feedback e Erros e em `Quil.logs.read()`. A opção antiga
  `termux:` é recusada (`bad_args`): o Quil não agenda comandos em outro app; use `script` com `engine`.

## Segundo plano
```js
await Quil.background.keepAlive(true);   // com o app na tela; notificação "Parar". Fechar o app encerra.
await Quil.background.keepAlive(true, { afterClose: true });   // (4.1) o usuário confirma; continua depois de fechado
```
Com `afterClose`, detalhes e limites em [runtimes/linux](../runtimes/linux.md#continuar-rodando-com-o-app-fechado).

## O app no menu Compartilhar e nos atalhos do Android (4.12.0)
No manifesto: `"share": {"accept": ["image/*"], "text": true}` e `"shortcuts": [{"id": "nova", "name": "Nova nota"}]`.
```js
await Quil.app.shared(item => abrir(item.files, item.text));            // o que outro app mandou: {title, text, at, files: [File]}
await Quil.app.onLaunch(a => { if (a === 'shortcut:nova') novaNota(); });
await Quil.app.pinShortcut('nova');                                     // pede para pôr o atalho na tela inicial
```

## Eventos do sistema
```js
const ev = await Quil.events.on(['network', 'battery', 'thermal', 'memory'], (tipo, d) => atualizar(tipo, d));
await ev.stop();
const r = await Quil.device.resources();   // memória, armazenamento, temperatura, economia de energia
```

## Entre apps do Quil (`ipc`, os dois abertos)
```js
await Quil.ipc.listen(({ from, data }) => console.log(from.name, data));
await Quil.ipc.send('com.exemplo.outro-app', { pedido: 'sincronizar' });   // devolve quantos receberam
```

## Sistema, compartilhar, imprimir, tela
```js
await Quil.system.openUrl('geo:-23.55,-46.63?q=parque');
await Quil.system.settings('bluetooth');
await Quil.system.dial('+551130000000');                     // o usuário liga
await Quil.system.composeSms('+5511900000000', 'Estou chegando');
await Quil.system.composeEmail({ to: 'a@b.com', subject: 'Relatório', body: texto });
await Quil.share.text('Olha isto', 'https://exemplo.com');
await Quil.share.file(['relatorios/mes.pdf'], { text: 'Relatório' });
await Quil.system.openFile('relatorios/mes.pdf');
await Quil.print.page('Pedido 42');                         // diálogo de impressão / salvar PDF (use @media print)
const foto = await Quil.screen.capture('telas/agora.png');  // só a tela do próprio app
```

## Aparelho e tela
```js
await Quil.screen.keepOn(true);  await Quil.screen.orientation('landscape');  await Quil.screen.immersive(true);
await Quil.device.vibrate([0, 80, 40, 80]);
const lanterna = await Quil.device.torch();  await lanterna.off();
await Quil.clipboard.write('copiado');       // clipboard
const t = await Quil.tts.speak('Olá', { lang: 'pt-BR' });  await t.done;
// 4.13.0: voz offline própria do Quil (eSpeak NG), usada sozinha quando o Android não tem voz ou idioma
const f = await Quil.tts.speak(texto, { engine: 'quil', rate: 1.2, onWord: w => marcar(w.start, w.end) });  await f.pause();  await f.resume();
await Quil.tts.toFile(texto, 'audio/capitulo1.wav', { lang: 'pt-BR' });
// falar com o app fora da tela (Android 15+): permissão background e keepAlive ligado ANTES de sair; sem isso, o Android pode recusar (unavailable_background) ou congelar a página até o app voltar
await Quil.background.keepAlive(true);
```
A voz do Quil é sintética e clara, não natural: para narração bonita use a do Android (`engine: 'system'`), que `voices()` lista.

## Janela flutuante (`overlay`)
O usuário abre pelo botão em Detalhes. Nela não há diálogos, seletores, câmera, NFC ou impressão.

## Registro
```js
await Quil.logs.add('sincronização concluída');
const atividade = await Quil.logs.read(100);
```
