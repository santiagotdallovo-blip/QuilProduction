# Auditoria do Quil Production V3 (3.5.0)

Emulador Android 17 (API 37, x86_64), 25 a 28/11/2026. **Nenhum aparelho físico.** Não houve auditor independente: a
revisão adversarial foi feita por quem escreveu o código.

## O que mais importa saber

1. **A ponte com o Termux agora foi validada contra o Termux real** (0.118.3, no emulador): 19 testes passaram (Python,
   Node, Git, SSH, compiladores, FFmpeg, pacotes, terminal, OCR). Túnel público e `pip`/`npm` pela internet não foram
   testados.
2. **Sem teste em hardware real:** USB, serial, NFC, Bluetooth clássico, aparelhos BLE físicos, impressora térmica, MIDI
   físico, biometria, reconhecimento de fala, leitura ao vivo de um código impresso. BLE e MIDI foram testados contra
   dispositivos virtuais.
3. **Realidade aumentada não validada:** o emulador usado expõe as câmeras como 1 e 10 e o ARCore exige a câmera 0; o
   Quil devolve `ar_unavailable`. Bateria também não foi medida.
4. A V3 **não é um Termux embutido** nem cobre a especificação inteira (ver a tabela abaixo). Faltam, entre outros: HID,
   `Quil.automation`, banco cifrado, distribuições Linux, áudio nativo e runtimes nativos (Python/Node) dentro do APK.
5. O requisito "validar todas as funcionalidades antes de declarar conclusão" **não está cumprido** (itens 2 e 3).

## Decisões de arquitetura

- Linux pela ponte com o app Termux (`RUN_COMMAND`): UID separado é a fronteira. Código nativo no processo do Quil
  alcançaria os dados de todos os apps.
- Código não confiável só em processos isolados do Android: shell (`isolatedProcess`), modelos ONNX
  (`isolatedProcess`), JavaScript/WASM (motor isolado do WebView).
- Python e TypeScript embutidos rodam como WebAssembly/JavaScript **dentro da página do próprio app**, só para quem os
  declara.
- Recursos sensíveis têm duas travas: permissão do Quil por app e o consentimento do Android (gravação a cada vez, VPN,
  saúde por tipo).
- targetSdk 36, sem root. Dependências novas (Maven Central, Google, JitPack) listadas em `docs/DEPENDENCIAS.md`.

## Erros encontrados e corrigidos nesta rodada (3.5.0)

| # | Problema | Correção e evidência |
|---|---|---|
| N1 | **Privacidade:** o ONNX Runtime 1.32 traz um provedor que ligava a telemetria da Microsoft (1DS) em todo início do Quil, no processo com internet | provedor removido do manifesto, `setTelemetry(false)`; log nativo confirma "telemetria indisponível"; teste que trava qualquer provedor novo |
| N2 | Revogar a rede no meio de um `http.fetch` só respondia quando o tempo limite estourava, e a conexão continuava | pedido cancelável e recusa enviada na hora; teste instrumentado (falhou antes, passa agora) |
| N3 | Revogação não fechava arquivos abertos, publicação de download, efeitos com o app fechado nem chamadas em andamento | revisão do `PermissionGate`/`StreamHub`/`FileSession`; testes instrumentados |
| N4 | OCR nativo falhava ("erro interno"): o idioma é um asset comprimido | cópia marcada por instalação; OCR com 95% de confiança |
| N5 | Depois de estourar a memória no WASM isolado, a chamada seguinte falhava | o motor morto é descartado na hora; verificado |
| N6 | Gravação de tela com limite de 5 s produzia 7 s com a tela parada | limite pelo relógio; 5,0 s |
| N7 | Funções MIDI aceitavam canal 100 e enviavam uma mensagem inválida | validação (`bad_args`) |
| N8 | `crypto.randomBytes` acima de 64 KB falhava; `linux.readFile` corrompia arquivos acima de ~51 mil caracteres | leitura em pedaços; teste no Termux |
| N9 | `pkg install`/`update` travava numa pergunta do `dpkg` e falhava em instalação nova do Termux | modo não interativo e dica de `pkg upgrade`; Termux real |
| N10 | `cwd: '~'` no Termux virava `/~` | normalizado; teste |

### Correções da revisão 3.0.0 (mantidas)

| # | Problema |
|---|---|
| R1–R4 | download retomado misturando versões; restauração de backup destrutiva; rotação de segredos perdendo o cofre; agendamento "só desta vez" que nunca disparava |
| R5–R8 | servidor aberto à internet sem confirmação; textos de permissão e da skill; conexões fora do registro de atividade |
| D1–D9 | layout da importação; app atualizado aberto; localização sem GPS; quadro de vídeo ampliado; intent antigo; apps V2 e loopback; assinatura; exemplo sem permissão; falso positivo de lint |

## Segurança: riscos que continuam abertos

- **Todos os apps com a permissão `termux` compartilham o mesmo Termux** (arquivos, serviços, credenciais). A permissão
  equivale a controle total do ambiente.
- Comando já enviado ao Termux não pode ser cancelado pela revogação (o Android não oferece); serviços iniciados fora de
  `Quil.linux.services` continuam rodando. O token do Git fica em texto puro no Termux.
- A CSP não cobre WebRTC. `system.openUrl` abre o navegador mesmo sem permissão de rede (visível, 5 por minuto).
- `ipc.send` não tem limite de taxa (só entre apps que aceitaram `ipc`).
- Um app com `health.read` **e** rede pode enviar dados de saúde; um app com `screen.record` grava o que outros apps
  mostrarem (o Android pergunta a cada gravação); `vpn` com `allApps` encaminha o tráfego do aparelho (confirmação).
- Licenças: o APK não traz tela de licenças; o ARCore exige avisar que a função roda sobre o Google Play Services para
  RA. Resolver antes de distribuir.

## Evidência

| Verificação | Resultado |
|---|---|
| Testes unitários (JVM) | 170 testes, 0 falhas |
| Testes instrumentados no emulador | 10 testes, 0 falhas: isolamento entre dois apps (28 vetores), revogação (6), WASI, benchmarks |
| Diagnóstico Termux (`exemplos/v3/diagnostico-termux.html`) | 19/19 com o Termux 0.118.3 |
| Bancada (`exemplos/v3/bancada-recursos.html`) | segredos, WASM, scripts agendados com o processo encerrado, Python, TypeScript, OCR, ONNX, foto, vídeo, QR de imagem, widgets, gravação de tela, Conexão Saúde, VPN, BLE e MIDI virtuais |
| VPN | `tools/vpn_teste.py` (primitivos conferidos com as RFCs 7748 e 8439): aperto de mão, HTTP pelo túnel; só o UID do Quil na VPN |
| Bluetooth LE | `tools/ble_periferico.py` na porta HCI do emulador: busca, GATT, notificações, desconexão |
| Depurador, versões anteriores, dependências por SHA-256 | verificados no emulador |
| Paridade SDK x Kotlin x `quil.d.ts` | 276 funções, 212 métodos, sem sobras |
| Testes da skill (Node) | 9/9 |
| Páginas de 16 KB | 28 bibliotecas de 64 bits alinhadas (verificação estática) |
| Lint | 0 erros, 95 avisos |
| Release 3.5.0 (40) assinado | instalado sobre o release 2.0.0 (20): dados de um app antigo preservados (localStorage, arquivo, SQLite); WASM isolado, Python, OCR e ONNX passaram no release; sem provedor de telemetria e sem componentes de depuração |

**Não verificado:** itens 2 e 3 do começo; túnel público; `pip`/`npm` pela internet; segredos com autenticação (o
emulador não tem bloqueio de tela); reinício do aparelho com scripts agendados; `takePhoto`, seletor e editor de
contatos, SMS/e-mail, `saveToGallery`, multicast, janela flutuante nesta versão; programas para ESP32 (não compilados).

## Registro dialético

| Objeção | Resposta |
|---|---|
| "Isto não é todo o suporte do Termux" | Correto. É uma ponte para o Termux, agora validada com ele no emulador; túnel e gerenciadores de linguagem pela internet seguem sem teste. |
| "Os dispositivos virtuais não provam hardware" | Verdade: provam o código do Quil contra a pilha Bluetooth e MIDI do Android, não rádios, antenas nem firmwares reais. |
| "Quem testou foi quem programou" | Verdade. Há contraprovas externas (servidor WireGuard próprio conferido por RFC, periférico BLE por HCI, assinatura gerada no Node), mas não substituem revisão independente. |
| "Emulador não é celular" | Verdade: nada aqui prova comportamento de fabricante, bateria ou hardware. |

## O que está em aberto e como resolver

1. Instalar no celular e rodar o diagnóstico de hardware (`exemplos/v3/hardware/`), com um ESP32 e uma etiqueta NFC.
2. Validar RA e bateria num aparelho compatível com ARCore.
3. Testar em ARM64 e em outras versões do Android (10 a 16).
4. Tela de licenças e aviso do ARCore antes de distribuir o APK.
5. Decidir quais ausentes valem a próxima versão (HID, banco cifrado, automação, áudio nativo).

## Fontes

- [Android 10: execução a partir da pasta do app](https://developer.android.com/about/versions/10/behavior-changes-10)
- [Termux: RUN_COMMAND Intent](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent)
- [Termux: versões](https://github.com/termux/termux-app/releases)
- [ARCore: requisitos de privacidade](https://developers.google.com/ar/develop/privacy-requirements)
- [WireGuard: protocolo](https://www.wireguard.com/protocol/)

<!-- COBERTURA -->
