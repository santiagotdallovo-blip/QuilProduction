# Ambiente de execução e arquitetura

## O que roda onde

| Camada | O que é | Isolamento |
|---|---|---|
| Página do app | HTML/CSS/JS/WASM no Android WebView | origem própria `https://<id-aleatório>.invalid`; dados web só dele |
| Ponte `window.Quil` | mensagens para o Kotlin do Quil | permissão conferida no Kotlin a cada chamada; o app não diz quem é |
| Módulos nativos | Kotlin no processo do Quil | agem só dentro do que a permissão cobre |
| `Quil.shell` | processo `isolatedProcess` do Android | sem arquivos, sem rede, sem dados; morto ao terminar |
| `Quil.python` / `Quil.node` (motor `native`), `Quil.models` (ONNX), `Quil.llm`, `Quil.compute` (Vulkan, OpenGL ES, OpenCL), WASM | processos `isolatedProcess` próprios (Python e Node só em 64 bits) | só a pasta do app e a rede que a permissão cobre, pela ponte; um travamento derruba só aquele processo. A sonda de aceleradores (NNAPI) roda no processo `:acel` (não isolado; só com o modelo de teste do Quil) |
| Linux, máquina virtual (`Quil.linux` etc., permissão `linux`) | v86 + Alpine de 32 bits **dentro da página** | isolada como a página; disco e rede só pela ponte. `Quil.termux.*` e `Quil.python` caem aqui quando o Modo de código confiável está desligado: um app que pede `termux` declara também `linux`, senão a pergunta avisa que ele não disse que usaria |
| Linux nativo (permissão `termux`; só com o **Modo de código confiável** ligado pelo usuário em Ajustes) | Alpine próprio do Quil por proot, sem nada do Termux (4.13.0) | sistema e `$HOME` próprios de cada app e confirmação do risco; o núcleo do Android (Landlock) impede de ler o Quil e os outros apps em Linux 5.19 ou mais novo; antes disso, só o proot, que não é proteção |
| App em modo offline estrito | processo `:selado` com filtro do kernel (seccomp) | nenhum socket de rede nem `connect()` (medido: 0 pacotes) |

Binários gravados no armazenamento do app não podem ser executados diretamente num app com targetSdk 29+ (restrição
W^X do Android). O Linux nativo funciona porque o proot é empacotado como biblioteca e abre os programas por meio do seu
carregador; por isso ele só existe com o Modo de código confiável (veja `barrier` em runtimes/termux.md). Para código não
confiável ou gerado na hora, use os motores isolados.

## Ambiente da página

- WebView (Chromium), contexto seguro: `crypto.subtle`, `getUserMedia`, Service Worker, módulos ES, IndexedDB, OPFS, Cache.
- Arquivos do pacote em `https://<id>.invalid/…` com MIME certo e `Range`; rotas sem extensão caem no `index.html`.
- Dados do app privado (Quil.fs) também em `/_quil/data/…`.
- `100vh/100dvh` funcionam; margens do sistema e teclado são tratados; botão Voltar usa o histórico (sem histórico, fecha).
- Links externos só com toque (ou `Quil.system.openUrl`); `window.open` retorna `null`; `alert/confirm/prompt` funcionam.
- **Desde a 4.12.0 o código padrão da Web funciona** onde o WebView não tem a API: o Quil a completa e pede a permissão no
  primeiro uso (o manifesto precisa declará-la): `navigator.share`/`canShare`, `Notification`, `navigator.getGamepads` e os
  eventos `gamepadconnected`, `navigator.mediaSession` (player na notificação e no fone), `showOpenFilePicker`,
  `showSaveFilePicker`, `showDirectoryPicker`, `navigator.wakeLock`, `screen.orientation.lock`, Web Serial, Web Bluetooth e
  WebXR (`immersive-ar`). Vale igual nos dois motores (WebView e GeckoView, 4.13.0). Num Quil anterior elas não existem: use o módulo `Quil.*` ou `minQuil: "4.12.0"`.
- Não existem: WebUSB cru (use `Quil.usb`), Web MIDI (use `Quil.midi`), WebHID, Background Sync e Push de servidor.
- `SharedArrayBuffer` e WASM com threads: só com `"threads": true` no manifesto **e** um WebView que aceite isolar a origem.
  Teste `self.crossOriginIsolated` e tenha sempre o caminho sem threads (medido: funciona no WebView 159 e não existe no 145).
- WebGL 2 exige OpenGL ES 3 no aparelho. Nos antigos `getContext('webgl2')` devolve `null`: caia para `webgl` ou para canvas 2D, sem supor que existe.
- Disponíveis: WebGL, WebAudio, MediaRecorder, DeviceMotion, `navigator.geolocation`. WebGPU: detecte antes de usar. Leitor de código de barras que age como teclado digita direto num campo.

## Ciclo de vida

- Tudo o que fica aberto (sockets, servidor, sensores, downloads, shell, Bluetooth…) é um **canal** (`sid`): fecha ao fechar
  o app, ao recarregar a página e **quando a permissão é revogada** (evento `stream.revoked`).
- Máx. 64 canais por app. Máx. 64 chamadas simultâneas à ponte.
- Atualizar o app aberto recarrega a tela com o código novo.
- Em segundo plano só continua com `background`, servidor aberto ou download com `background` permitido; temporizadores
  de páginas ocultas são desacelerados. Fechar o app encerra tudo, a menos que o usuário tenha confirmado
  `keepAlive(true, {afterClose: true})`. Para "daqui a horas", use `Quil.scheduler`.

## Padrões de arquitetura

- **Offline puro:** UI + `Quil.sql`/`Quil.fs`, sem permissões.
- **Cliente de nuvem:** `network.internet` + `Quil.http`; token do usuário em `Quil.secrets`.
- **Rede local / IoT:** `network.local`: REST, WebSocket, TCP (impressora 9100, Modbus TCP), UDP (Wake-on-LAN, Art-Net),
  MQTT, mDNS.
- **Nuvem no celular:** `Quil.server` serve o front-end do pacote (`root: '@app'`) + API sobre `Quil.sql`; outros aparelhos
  do Wi-Fi usam o navegador. HTTPS com `tls: true` (mostre a impressão digital).
- **Computação pesada:** Python e Node nativos (`Quil.python`/`Quil.node`, motor `native`), WASM na página (Pyodide,
  onnxruntime-web, transformers.js), `Quil.llm`; Linux interno para pacotes.
- **Automação:** `Quil.scheduler` (notificação, script JS, Python ou Node nativos), `Quil.events`, serviços do Linux interno.
