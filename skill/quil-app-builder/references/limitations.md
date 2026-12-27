# Limites (diga ao usuário ANTES se o pedido bater aqui)

## Não implementado nesta versão (com alternativa)
| Pedido | Situação | Alternativa |
|---|---|---|
| Compiladores, pacotes pip e npm na velocidade nativa do aparelho | só com o **Linux nativo** (permissão `termux`, com o Modo de código confiável ligado pelo usuário em Ajustes; medido no emulador: clang compila e roda C em 6 s). A máquina virtual é emulada e bem mais lenta; os motores Python e Node nativos isolados só têm a biblioteca padrão | peça o Modo de código confiável ao usuário, ou Python e Node nativos (`engine: 'native'`), `Quil.wasm`/`Quil.pyodide`; máquina virtual para pacotes e ferramentas |
| Python e Node nativos em aparelhos de 32 bits | não (as compilações para Android usadas são só 64 bits; medido num Android 8 de 32 bits, onde o Linux do Quil funciona) | `Quil.pyodide`, `engine: 'linux'` ou `apk add python3 nodejs` no Linux do Quil |
| Substituir a central de controle (cortina) ou a tela de bloqueio segura | o Android não permite a nenhum app comum | `Quil.tiles`, `Quil.lockscreen.show`, `Quil.launcher` (tela inicial), `Quil.wallpaper` |
| Python/Node agendados longos | até 3 min por disparo (o Android limita trabalho com o app fechado) | divida em disparos; `Quil.background.keepAlive(true, {afterClose: true})` |
| Linux de 64 bits, SSE4/AVX, vários núcleos, CMake do Alpine | o emulador é um PC de 32 bits | `make`/`samu`; código portável |
| apt/Debian/Ubuntu na **máquina virtual** | a máquina virtual é Alpine (apk). No Linux **nativo** (permissão `termux` e Modo de código confiável) há distribuições completas desde a 4.12.0: `Quil.linux.distro('ubuntu')`, com o apt de verdade | `Quil.packages` traduz os nomes na máquina virtual |
| Link público com endereço fixo | os provedores sem conta trocam o endereço a cada conexão | `Quil.tunnel` com `provider: 'ssh'` num servidor seu |
| Servidor que volta sozinho depois de reiniciar o aparelho | não | o usuário reabre o app |
| PTY no shell isolado | exigiria código nativo | `Quil.terminal` (permissão linux) |
| Esconder de outros comandos isolados os argumentos de programas externos | o Android não permite | segredos por `stdin`, usados em comandos internos do `sh` |
| NPU, DSP/Hexagon, QNN, Vulkan, OpenCL, NNAPI | **Vulkan** (GLSL/SPIR-V) e **OpenGL ES** em processo isolado: implementados e testados no emulador. **OpenCL** por dlopen: o emulador não tem, só o "indisponível" foi testado. **NNAPI** lista os aceleradores e só conta "executou" quando um modelo de teste rodou e conferiu (no emulador, só a referência em CPU). **QNN/Hexagon (Qualcomm), ENN (Samsung) e NeuroPilot (MediaTek) não são usados** (o Quil só vê se as bibliotecas existem). Nada disso foi validado num celular | `Quil.compute.route()` e `Quil.compute.accelerators()`; `Quil.llm` com `{ gpu: 'auto' }`; `Quil.models` (CPU) |
| Modelos de linguagem acima de 1 GB em aparelhos de 32 bits | não (memória do processo); até 1 GB não foi testado | modelo menor ou servidor via `Quil.ai` |
| Bloquear o WebRTC com a internet negada (WebView comum) | o WebView não oferece como | **modo offline estrito** (V5): o kernel isola o processo; apps sem permissão de rede nascem estritos |
| `Quil.models` (ONNX) garantido em celular ARM | **não validado**: no tradutor ARM do emulador a biblioteca derruba o processo ao carregar | trate `sandbox_error`; tenha outro caminho (WASM, `Quil.llm`, servidor) |
| Docker, KVM, root | Android não permite | servidor remoto via SSH |
| Código não confiável no Linux nativo | o proot não isola; desde a 4.13.0 o núcleo do Android separa os apps (`status().internal.barrier === 'kernel'`), mas só em aparelhos com Linux 5.19 ou mais novo | para código não confiável use a máquina virtual ou os motores isolados |
| Pré-visualização de câmera nativa dentro da página, AudioRecord cru | não | `Quil.camera.capture/scan` (tela própria); getUserMedia, Web Audio |
| RA com a precisão do ARCore em aparelho sem ARCore | `Quil.ar` (4.12.0) cai sozinho para câmera + sensores (o chão é estimado, os objetos escorregam um pouco) ou 3D sem câmera; ARCore num aparelho real não foi testado | mostre `session.mode` e não prometa medida exata fora do ARCore |
| Conexão Saúde no Android 13 ou anterior | não | — |
| VPN que não seja WireGuard | não | app de VPN do usuário |
| Ler a tela de outros apps, teclado (IME) | o Quil não entrega ao app o que está escrito em outros apps. Tocar em outros apps existe (`Quil.touch`, 4.12.0), só com roteiro que o usuário inicia. Teclado (IME) não está implementado | `Quil.touch`, `Quil.overlay`, widget ou atalho |
| Telefonar/enviar SMS sozinho, ler SMS/chamadas | não implementado por privacidade | abrir discador/SMS preenchido |
| Capturar ou gravar a tela sem o consentimento do Android | não | `Quil.screen.record` (pergunta a cada vez); `Quil.screen.capture` (só o próprio app) |
| Emulação de cartão NFC (HCE), cartões bancários | não implementado | só etiquetas NDEF |
| Bluetooth como periférico (servidor GATT) | não implementado | o aparelho como central |
| OCR em outros idiomas sem arquivo treinado | só português e inglês incluídos | `trainedData` (arquivo .traineddata do app) ou `engine: 'termux'` (tesseract no Linux do Quil) |
| Modelos generativos grandes no celular | `Quil.llm` roda GGUF na CPU e, nos 64 bits com Android 9+, na GPU (Vulkan); o limite é a memória (3/4 da RAM em 64 bits, 1 GB em 32 bits) e o desempenho em celular não foi medido | modelos menores/quantizados ou `Quil.ai` com servidor |
| Código agendado rodando continuamente | só execuções curtas (60 s) | `Quil.background.keepAlive(true, {afterClose: true})` (sem garantia do Android) |
| zst, lz4, RAR com senha e criar RAR pelo `Quil.archive` | não. Desde a 4.13.0 ele lê zip, 7z, rar (4 e 5), tar, gz, bz2, xz, cab, lha, iso e cpio, e cria zip, 7z, tar e tar.gz | pacotes no Linux do Quil (`zstd`, `lz4`) |
| DuckDB nativo | não | duckdb-wasm na página |
| `SharedArrayBuffer`, WASM com threads em qualquer aparelho | exige `"threads": true` (4.12.0) e um WebView que aceite isolar a origem: medido no 159 (4 workers em paralelo, 3,2 vezes mais rápido que um por vez) e ausente no 145 | teste `self.crossOriginIsolated`; sem ele, builds sem threads e Web Workers |

## Limites numéricos
| Recurso | Limite |
|---|---|
| Arquivo HTML / pacote | 64 MB / 1 GB |
| Canais abertos | 64 por app |
| `Quil.http.fetch` | resposta 16 MB, corpo ~700 KB, 4 simultâneas |
| `Quil.http.stream` | 256 MB por fluxo, 4 simultâneos |
| Downloads | 16 GB, 4 simultâneos |
| Conexões novas | 60 a cada 10 s |
| `Quil.fs` privado | 16 GB |
| Servidor | corpo 2 MB por padrão (até 16 MB com `maxBody`), 96 conexões, 48 WebSockets, mensagem WS 1 MB |
| Shell isolado | saída 4 MB, 4 processos, comando até 100 mil caracteres, stdin 1 MB, até 10 min (exec; padrão 20 s) |
| Linux na máquina virtual (`Quil.linux`, motor `quil`) | saída 4 MB por fluxo (stdout e stderr; passou disso, `truncated: true`) |
| Linux nativo (o do próprio Quil) | saída 16 MB por fluxo (stdout e stderr), entrada 32 MB, 12 programas e 8 serviços por app, `run` até 6 h (padrão 60 s) |
| Segredos | 500 itens de 64 mil caracteres |
| WASM isolado | módulo 64 MB, resultado 24 MB, até 10 min |
| Modelos ONNX | 512 MB por modelo, 2 por app, entradas 256 MB |
| Script agendado | 128 KB de código, 60 s, 5 endereços de 512 KB |
| Notificações | até 4 atualizações por segundo e 240 por minuto por app (o excesso é juntado; vale a última) |
| Sessão levada a outro aparelho (`Quil.session`) | estado até 2 MB; IndexedDB, permissões e segredos não vão |
| Gravação de tela | até 1 h por gravação |
| Agendamentos | 50 por app, repetição ≥ 15 min |
| IPC | 256 mil caracteres por mensagem |
| Cripto por chamada | 700 KB |

## Comportamentos do Android que você não controla
- Segundo plano pode ser encerrado por memória ou economia de bateria; fechar nos recentes encerra o app.
- Agendamentos só têm horário exato se o usuário ligar "Alarmes e lembretes exatos" para o Quil (medido: 18 ms de atraso em repouso
  profundo); sem isso o Android escolhe o momento. Forçar a parada do Quil apaga os alarmes; eles voltam quando ele é aberto.
- Em repouso profundo a internet só abre por alguns segundos quando o alarme toca: busque pouco e trate a falha.
- Janela flutuante não abre seletores, câmera, diálogos, NFC nem impressão.
- Hardware e sensores variam por aparelho.
