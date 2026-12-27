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

## Cobertura da especificação

939 itens (todas as listas das seções 1–15, 17 e 18; a seção 16 é a ordem de implementação e repete os módulos). Estados: ✅ verificado **505** (54%) · 🟡 não validado **129** (14%) · 🟠 parcial **202** (22%) · ❌ ausente **55** (6%) · ↔ desvio **48** (5%).

"Verificado" = executado (emulador, teste automatizado ou, em itens de documentação, presença conferida). Nada foi verificado em aparelho físico.

| Seção | ✅ | 🟡 | 🟠 | ❌ | ↔ |
|---|--:|--:|--:|--:|--:|
| 1 OBJETIVO PRINCIPAL | 2 | 0 | 9 | 0 | 0 |
| 2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX | 29 | 5 | 10 | 1 | 1 |
| 3.1 Quil.python | 6 | 4 | 2 | 0 | 0 |
| 3.2 Quil.node | 5 | 3 | 1 | 0 | 0 |
| 3.3 Quil.process | 8 | 0 | 4 | 1 | 0 |
| 3.4 Quil.shell | 4 | 0 | 4 | 0 | 0 |
| 3.5 Quil.terminal | 7 | 2 | 0 | 0 | 0 |
| 3.6 Quil.runtime | 9 | 4 | 10 | 0 | 0 |
| 3.7 Quil.compiler | 4 | 4 | 2 | 0 | 0 |
| 3.8 Quil.packages | 5 | 1 | 5 | 1 | 0 |
| 3.9 Quil.linux | 2 | 0 | 3 | 3 | 1 |
| 3.10 Quil.wasm | 8 | 0 | 0 | 0 | 1 |
| 4.1 Quil.bluetooth | 7 | 2 | 0 | 0 | 0 |
| 4.2 Quil.usb | 0 | 8 | 0 | 0 | 0 |
| 4.3 Quil.serial | 0 | 8 | 0 | 0 | 0 |
| 4.4 Quil.nfc | 0 | 4 | 1 | 1 | 0 |
| 4.5 Quil.midi | 2 | 3 | 1 | 0 | 0 |
| 4.6 Quil.hid | 0 | 0 | 2 | 3 | 0 |
| 4.7 Quil.camera | 4 | 2 | 3 | 1 | 0 |
| 4.8 Quil.audio | 1 | 0 | 7 | 1 | 0 |
| 4.9 Quil.sensors | 3 | 8 | 1 | 0 | 0 |
| 4.10 Quil.location | 2 | 3 | 4 | 1 | 0 |
| 4.11 Quil.device | 12 | 0 | 0 | 0 | 0 |
| 4.12 Quil.screen | 3 | 0 | 1 | 1 | 0 |
| 4.13 Quil.system | 5 | 0 | 3 | 0 | 0 |
| 4.14 Quil.contacts | 3 | 1 | 1 | 0 | 0 |
| 4.15 Quil.calendar | 5 | 1 | 0 | 0 | 0 |
| 4.16 Quil.telephony | 3 | 1 | 0 | 0 | 1 |
| 4.17 Quil.speech | 3 | 3 | 1 | 0 | 0 |
| 4.18 Quil.health | 5 | 0 | 0 | 0 | 0 |
| 4.19 Quil.ar | 1 | 3 | 1 | 1 | 0 |
| 5.1 Quil.tunnel | 0 | 8 | 2 | 0 | 0 |
| 5.2 Quil.ssh | 6 | 1 | 1 | 0 | 0 |
| 5.3 Quil.network | 12 | 1 | 2 | 0 | 0 |
| 5.4 Quil.server | 12 | 0 | 4 | 0 | 0 |
| 5.5 Quil.vpn | 4 | 0 | 0 | 2 | 0 |
| 5.6 Quil.download | 7 | 0 | 1 | 0 | 0 |
| 6.1 Quil.crypto | 9 | 1 | 0 | 0 | 0 |
| 6.2 Quil.secrets | 10 | 0 | 0 | 0 | 0 |
| 6.3 Quil.database | 8 | 0 | 3 | 1 | 1 |
| 6.4 Quil.archive | 9 | 0 | 0 | 0 | 1 |
| 6.5 Quil.media | 5 | 4 | 3 | 2 | 1 |
| 6.6 Quil.document | 0 | 0 | 9 | 1 | 0 |
| 6.7 Quil.ocr | 4 | 1 | 1 | 0 | 1 |
| 6.8 Quil.git | 9 | 2 | 1 | 0 | 1 |
| 6.9 Quil.print | 2 | 4 | 1 | 0 | 0 |
| 7.1 Quil.ai | 5 | 2 | 11 | 5 | 0 |
| 7.2 Quil.models | 4 | 0 | 5 | 6 | 0 |
| 7.3 Quil.vector | 5 | 0 | 4 | 0 | 0 |
| 8.1 Quil.scheduler | 5 | 3 | 1 | 0 | 1 |
| 8.2 Quil.background | 2 | 3 | 3 | 1 | 0 |
| 8.3 Quil.events | 6 | 1 | 3 | 1 | 0 |
| 8.4 Quil.automation | 0 | 1 | 5 | 2 | 0 |
| 8.5 Quil.ipc | 8 | 0 | 1 | 0 | 0 |
| 8.6 Quil.widgets | 4 | 0 | 1 | 0 | 1 |
| 8.7 Quil.backup | 7 | 0 | 1 | 1 | 0 |
| 9.1 Quil.permissions | 17 | 0 | 0 | 3 | 28 |
| 9.2 Quil.sandbox | 9 | 1 | 6 | 0 | 0 |
| 9.3 Quil.security | 14 | 0 | 4 | 0 | 0 |
| 9.4 Quil.logs | 11 | 0 | 1 | 0 | 0 |
| 9.5 Quil.resources | 4 | 1 | 4 | 2 | 0 |
| 10 EXPANSÃO DO FORMATO .QUIL | 24 | 0 | 6 | 8 | 0 |
| 11 ARQUITETURA TÉCNICA RECOMENDADA | 15 | 1 | 5 | 0 | 5 |
| 12 LIMITAÇÕES REAIS DO ANDROID | 9 | 0 | 3 | 0 | 4 |
| 13 ATUALIZAÇÃO DA QUIL APP BUILDER SKILL | 34 | 0 | 8 | 0 | 0 |
| 14 PADRONIZAÇÃO DO SDK JAVASCRIPT | 18 | 0 | 5 | 0 | 0 |
| 15 TESTES, AUDITORIA E VALIDAÇÃO | 31 | 0 | 5 | 4 | 0 |
| 17 REQUISITOS OBRIGATÓRIOS DO PROJETO | 20 | 0 | 7 | 1 | 0 |
| 18 RESULTADO FINAL ESPERADO | 8 | 24 | 9 | 0 | 0 |

## Anexo A — o que falta, item por item

### Ausente (55)

- **2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX:** Distribuições Linux (proot-distro só manualmente, não testado).
- **3.3 Quil.process:** Monitorar consumo de CPU e memória quando disponível.
- **3.8 Quil.packages:** Gerenciar cache.
- **3.9 Quil.linux:** Avaliar suporte a distribuições como Debian, Ubuntu e Alpine; Gerenciar sistemas de arquivos virtuais; Permitir importação e exportação de ambientes.
- **4.4 Quil.nfc:** Avaliar Host Card Emulation quando aplicável (HCE).
- **4.6 Quil.hid:** Comunicação com dispositivos HID compatíveis (sem Quil.hid); Integração com controles e periféricos autorizados (sem Quil.hid); Leitura de eventos suportados (sem Quil.hid).
- **4.7 Quil.camera:** Controle de foco e exposição quando disponíveis.
- **4.8 Quil.audio:** Seleção de dispositivos de áudio.
- **4.10 Quil.location:** Localização em segundo plano quando autorizada.
- **4.12 Quil.screen:** Compartilhamento de tela.
- **4.19 Quil.ar:** Realidade aumentada.
- **5.5 Quil.vpn:** Implementar túneis compatíveis; Controlar o encaminhamento do próprio tráfego autorizado.
- **6.3 Quil.database:** Bancos de dados criptografados.
- **6.5 Quil.media:** Avaliar integração com OpenCV (OpenCV); Aproveitar aceleração de hardware quando disponível.
- **6.6 Quil.document:** Manipular documentos.
- **7.1 Quil.ai:** Avaliar aceleração por GPU e outros aceleradores disponíveis; LiteRT; ExecuTorch; ML Kit; Bibliotecas Vulkan compatíveis.
- **7.2 Quil.models:** Consultar quantização (sem Quil.models); Consultar requisitos de memória (sem Quil.models); Gerenciar cache (sem Quil.models); Compartilhar modelos somente quando autorizado (sem Quil.models); Informar incompatibilidades de hardware (sem Quil.models); Outros formatos suportados pelos runtimes selecionados.
- **8.2 Quil.background:** Recuperar tarefas interrompidas quando possível.
- **8.3 Quil.events:** Eventos de tarefas agendadas.
- **8.4 Quil.automation:** Criar fluxos de automação (sem Quil.automation); Permitir cancelamento e revisão dos fluxos.
- **8.7 Quil.backup:** Criar backups gerais do Quil.
- **9.1 Quil.permissions:** hardware.hid (sem HID); location.background; system.install_packages (instalar APK não é oferecido).
- **9.5 Quil.resources:** Monitorar processos; Gerenciar cache.
- **10 EXPANSÃO DO FORMATO .QUIL:** Manifestos de serviços; Manifestos de tarefas; Serviços em segundo plano; Tarefas agendadas; Configurações de servidores; Configurações de isolamento; Limites de recursos; Estratégias alternativas de execução (sem campo; a skill exige plano B).
- **15 TESTES, AUDITORIA E VALIDAÇÃO:** Testes de consumo de bateria; Falta de internet; Falta de armazenamento; Aplicativo fechado inesperadamente.
- **17 REQUISITOS OBRIGATÓRIOS DO PROJETO:** Validar todas as funcionalidades antes de declarar conclusão (NÃO cumprido: há itens sem validação).

### Desvio declarado (48)

- **2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX:** Acesso root — root não é exigido nem oferecido.
- **3.9 Quil.linux:** Avaliar integração com PRoot — avaliado: PRoot não isola; não integrado.
- **3.10 Quil.wasm:** Avaliar runtimes como WAMR e Wasmtime, conforme viabilidade — WAMR/Wasmtime exigiriam NDK.
- **4.16 Quil.telephony:** Avaliar funcionalidades adicionais conforme permissões, funções padrão do Android e políticas de distribuição — sem SMS/chamada direta (documentado).
- **6.3 Quil.database:** Avaliar integração com DuckDB — DuckDB só em WASM na página.
- **6.4 Quil.archive:** Avaliar BZIP2, XZ, Zstandard e 7z — recusados com unsupported_format.
- **6.5 Quil.media:** Utilizar MediaCodec quando apropriado — sem MediaCodec direto.
- **6.7 Quil.ocr:** Avaliar ML Kit e Tesseract — Tesseract no Termux; sem ML Kit.
- **6.8 Quil.git:** Avaliar libgit2, JGit e Git nativo — git nativo no Termux.
- **8.1 Quil.scheduler:** Utilizar WorkManager — AlarmManager; sem WorkManager.
- **8.6 Quil.widgets:** Avaliar criação de widgets na tela inicial — avaliado: não implementado.
- **9.1 Quil.permissions:** runtime.python — coberto por termux; runtime.node — termux; runtime.wasm — WASM é parte da web; runtime.install — termux + confirmação; process.execute — shell.sandbox / termux; process.background — background; shell.execute — shell.sandbox; terminal.access — termux + network.loopback; compiler.execute — termux; packages.install — termux + confirmação; hardware.bluetooth.scan — bluetooth; hardware.bluetooth.connect — bluetooth; hardware.usb — usb; hardware.serial — usb; hardware.nfc — nfc; hardware.midi — midi; network.ssh — termux; network.tunnel — termux + network.server + confirmação; network.public_server — network.server + confirmação (lanOnly:false); network.discovery — network.local / network.server; screen.capture — só a própria tela; ai.inference — sem permissão própria; ai.models.install — sem permissão própria; crypto.keys — chaves são do próprio app; secrets.access — cofre é do próprio app; automation.schedule — schedule; ipc.communicate — ipc; storage.backup — backup só do próprio app.
- **11 ARQUITETURA TÉCNICA RECOMENDADA:** Android NDK — sem NDK; JNI — sem JNI; C e C++ quando necessário — sem C/C++; Runtimes WebAssembly — WASM do WebView; Runtimes de linguagens de programação — Termux externo.
- **12 LIMITAÇÕES REAIS DO ANDROID:** Bibliotecas nativas distribuídas no APK — sem runtimes nativos no APK; Interpretadores incorporados; Android NDK e JNI; Componentes nativos assinados.

### Parcial (202)

- **1 OBJETIVO PRINCIPAL:** As ferramentas de desenvolvimento do Termux — faltam HID e áudio nativo; realidade aumentada não validada; Os recursos nativos do Android — Python, Node, TS, C/C++ testados; Rust e Go não; A execução de múltiplas linguagens de programação — BLE e MIDI virtuais; USB, serial e NFC sem hardware; O acesso controlado ao hardware — ONNX e OCR nativos testados; LLM só por Termux ou API; A execução de modelos de inteligência artificial — sem runtime próprio: API estilo OpenAI, WASM ou Termux; A criação de servidores e serviços — agendador com scripts isolados; sem motor de fluxos; A automação de tarefas — agendador e eventos; sem motor de fluxos; Um SDK completo, padronizado e seguro — ver seções 9 e 14; Uma skill profissional para geração de aplicativos por IA — conferida por testes; não avaliada com outra IA gerando apps.
- **2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX:** Rust, Go, Java, Lua, Ruby, PHP e outras linguagens — Rust/Go com funções; demais só por linux.run; Outros bancos de dados — só bibliotecas na página; Acesso ao armazenamento compartilhado — verificado na V2; não repetido inteiro; Bluetooth clássico e BLE — BLE testado com periférico virtual; clássico não; MIDI — instrumento virtual; hardware não; Janelas flutuantes — verificadas na V2; não repetidas; Atalhos individuais na tela inicial — da V2; não repetidos; Processamento nativo de áudio, vídeo e imagens — imagem, PDF e quadros; codecs só por FFmpeg; Inteligência artificial local — ONNX nativo testado; LLM pelo Termux; Computação científica — Python no Termux e embutido (biblioteca padrão); NumPy não testado.
- **3.1 Quil.python:** Executar arquivos Python presentes em pacotes .quil — arquivos do pacote precisam ser copiados ao Termux; Cancelar tarefas e estabelecer limites de execução — tempo limite sim; o Termux não permite cancelar.
- **3.2 Quil.node:** Integrar eventos e resultados com a interface HTML — volta por Promise ou servidor local; sem eventos do Node.
- **3.3 Quil.process:** Consultar processos pertencentes ao aplicativo — só serviços do Linux são listáveis; Encerrar e cancelar processos — shell encerra; Termux não cancela; Controlar argumentos e variáveis de ambiente — argumentos no Termux; sem API de variáveis; Encerrar processos órfãos — no Termux, processos fora de linux.services continuam.
- **3.4 Quil.shell:** Configurar diretório de trabalho autorizado — pasta de trabalho só no Termux; Suportar ferramentas Linux compatíveis — utilitários do Android; Linux completo no Termux; Realizar automações — pelo código do app; Executar operações sobre arquivos autorizados — isolado não vê arquivos (só stdin).
- **3.6 Quil.runtime:** Consultar runtimes disponíveis — capabilities, linux.which, python.version; Verificar integridade — dependências do pacote por SHA-256 (testado); apt/pip/npm conferem as suas; Detectar incompatibilidades — requisitos e versão de runtime conferidos na importação; Lua — instalar e chamar por linux.run; Ruby — instalar e chamar por linux.run; PHP — instalar e chamar por linux.run; Perl — instalar e chamar por linux.run; R — instalar e chamar por linux.run; Java/JVM — instalar e chamar por linux.run; Runtimes especializados em IA — ONNX nativo; llama.cpp manual.
- **3.7 Quil.compiler:** Executar testes — sem executor de testes; Gerenciar ferramentas de build compatíveis — make/cmake por linux.exec.
- **3.8 Quil.packages:** Verificar assinaturas e hashes — só o que apt/pip/npm já fazem; Suportar repositórios confiáveis — repositórios padrão; Suportar arquivos de dependências e lockfiles — sem API de lockfile; Permitir dependências individuais por aplicativo — pip/npm por app; pkg é global; Avaliar integração com PIP, NPM, APT e PKG — pkg testado; pip e npm pela internet não.
- **3.9 Quil.linux:** Gerenciar ambientes Linux — pasta de trabalho por app; Gerenciar variáveis de ambiente — variáveis dentro do script; Permitir ambientes individualizados por aplicativo — o Termux é compartilhado.
- **4.4 Quil.nfc:** Interagir com tecnologias NFC suportadas — identifica tecnologias; sem comandos brutos.
- **4.5 Quil.midi:** Criar instrumentos virtuais — som pela Web Audio; o app não vira dispositivo MIDI.
- **4.6 Quil.hid:** Integração com leitores de código de barras — leitor em modo teclado; não testado; Suporte complementar a teclados, mouses e gamepads — teclado pela web; gamepad não verificado.
- **4.7 Quil.camera:** Controle de resolução — resolução fixa (HD no vídeo); Leitura de códigos QR e códigos de barras — leitura de imagem testada; ao vivo analisou quadros, sem código físico; Reconhecimento de imagens — modelo na página.
- **4.8 Quil.audio:** Gravação de áudio — MediaRecorder; Streaming — web; Processamento de sinais — Web Audio, não testado; Análise de frequência — AnalyserNode; Conversão de formatos — FFmpeg; Síntese sonora — Web Audio, não testado; Captura de áudio em tempo real conforme permissões — getUserMedia.
- **4.9 Quil.sensors:** Detecção de movimento — derivar do acelerômetro.
- **4.10 Quil.location:** Localização aproximada e precisa — precisa verificada; aproximada não; Geofencing — em JS, com o app aberto; não testado; Registro de trajetos — toGpx; não testado; Integração com mapas offline — mapas no pacote; sem motor.
- **4.12 Quil.screen:** Captura de tela mediante MediaProjection e consentimento — gravação com consentimento; sem captura de quadro único da tela inteira.
- **4.13 Quil.system:** Abrir aplicativos externos mediante intents — links e abrir arquivo; sem intents livres; Gerenciar atalhos — atalho pelo menu do Quil; sem API; Integrar com seletores nativos — arquivos e contatos.
- **4.14 Quil.contacts:** Criar e editar contatos mediante autorização — criar verificado; editor não.
- **4.17 Quil.speech:** Integração com assistentes e aplicativos de acessibilidade — sem serviço de acessibilidade.
- **4.19 Quil.ar:** Detecção de superfícies — só marcadores e linhas sobre a imagem; não validado.
- **5.1 Quil.tunnel:** Avaliar alternativas compatíveis — só cloudflared; Gerenciar autenticação — o túnel não autentica; use token.
- **5.2 Quil.ssh:** Gerenciamento de chaves — gerar chave; sem listar/apagar.
- **5.3 Quil.network:** Diagnóstico de conexões — sem ping/traceroute nativos; HTTP/2 e HTTP/3 quando suportados — HTTP/2 não verificado; HTTP/3 ausente.
- **5.4 Quil.server:** Streaming — sem resposta em fluxo; Configuração de certificados — autoassinado; não importa certificado; Gerenciamento de sessões — sessões a cargo do app; Execução em segundo plano quando permitida — em segundo plano verificado na V2.
- **5.6 Quil.download:** Downloads em segundo plano — com permissão background; não testado fora da tela.
- **6.3 Quil.database:** Migrações — SQL + user_version pelo app; Importação e exportação — via backup e arquivos; Avaliar outros bancos de dados embarcados — só em WASM na página.
- **6.5 Quil.media:** Extração de metadados — dimensões verificadas; EXIF não; Processamento de áudio — web ou FFmpeg; Processamento de vídeo — web ou FFmpeg.
- **6.6 Quil.document:** Gerar arquivos PDF — imprimir > salvar em PDF; Ler arquivos PDF — página vira imagem; Processar planilhas — biblioteca no pacote; Processar arquivos CSV — JavaScript do app; Processar JSON e XML — APIs da web; Avaliar suporte a DOCX, XLSX e PPTX — bibliotecas no pacote; Extração de texto — pdftotext no Termux; Criação de relatórios — HTML + impressão; Conversão de documentos conforme bibliotecas disponíveis — bibliotecas no pacote.
- **6.7 Quil.ocr:** Reconhecer documentos — só texto.
- **6.8 Quil.git:** Gerenciar credenciais — token em texto puro no Termux.
- **6.9 Quil.print:** Impressão de PDF — PDF pronto abre no visualizador.
- **7.1 Quil.ai:** Gerar textos — cliente verificado com servidor falso; Gerar embeddings — idem; Classificar textos — por LLM ou modelo ONNX do app; Analisar imagens — multimodal no servidor ou ONNX do app (não testado com visão); Detectar objetos — com detector ONNX do app (não testado); Processar áudio — com modelo ONNX do app (não testado); Executar modelos multimodais compatíveis — idem; Gerenciar memória utilizada — limite de 2 modelos e tamanho; processo isolado; Executar modelos quantizados — no Termux; llama.cpp — manual no Termux; MediaPipe — MediaPipe web no pacote.
- **7.2 Quil.models:** Baixar modelos autorizados — Quil.download; Remover modelos — Quil.fs; Consultar formatos — só ONNX; GGUF — depende do runtime; TFLite — depende do runtime.
- **7.3 Quil.vector:** Indexação vetorial — busca exata, sem índice aproximado; Recuperação semântica — embeddings externos; Suporte a sistemas RAG — peças sem pipeline; Gerenciamento de índices — criar, limpar, contar.
- **8.1 Quil.scheduler:** Executar tarefas conforme condições configuradas — carregando, rede, não tarifada.
- **8.2 Quil.background:** Gerenciar tarefas de longa duração — keepAlive + WakeLock (8 h); Monitorar consumo de recursos — device.resources; Persistir estado de execução — o app grava o estado.
- **8.3 Quil.events:** Comunicação entre módulos — só ipc; Eventos de hardware — usb/midi/nfc; Eventos de ciclo de vida — visibilitychange.
- **8.4 Quil.automation:** Integrar eventos e ações — código do app; Executar sequências de tarefas autorizadas — código do app; Configurar condições — condições do agendador; Configurar gatilhos — agendador e eventos; Registrar resultados — logs.add.
- **8.5 Quil.ipc:** Registrar serviços — lista quem ouve.
- **8.6 Quil.widgets:** Integrar notificações e atalhos — notificações e atalho.
- **8.7 Quil.backup:** Permitir migração entre dispositivos — entre aparelhos não testado.
- **9.2 Quil.sandbox:** Separação de dependências quando necessário — pkg é global; Controle de acesso à rede — WebRTC fora da CSP; Isolamento de processos — só shell e Termux têm processo próprio; Limites de CPU e memória quando tecnicamente aplicáveis — memória e tempo no WASM isolado; modelos em processo próprio; Encerramento de operações abusivas — prazos e limites; Proteção contra acesso aos dados de outros aplicativos — 28 vetores bloqueados em teste instrumentado; no Termux os apps com permissão compartilham tudo.
- **9.3 Quil.security:** Controle de carregamento de código externo — CSP; no Termux o app baixa o que quiser; Controle de dependências maliciosas — confirmação e repositórios; Validação de parâmetros em todas as APIs nativas — por método; sem fuzzing; Revisão das limitações de isolamento de rede do WebView, incluindo WebRTC — documentado; WebRTC não bloqueado.
- **9.4 Quil.logs:** Logs de rede — conexões, servidores, downloads; cada pedido HTTP não.
- **9.5 Quil.resources:** Monitorar conexões — teto fixo; Monitorar tarefas — scheduler.list; Definir cotas — cotas fixas; Adaptar operações ao dispositivo — o app decide.
- **10 EXPANSÃO DO FORMATO .QUIL:** Scripts Python — Python por Pyodide (texto lido do pacote) ou Termux; Scripts Shell — idem; Código-fonte de outras linguagens suportadas — idem; Bancos de dados — o app não abre um .db do pacote direto; Modelos de inteligência artificial — ONNX copiado para a pasta privada; até 512 MB por arquivo; Testes — não executa.
- **11 ARQUITETURA TÉCNICA RECOMENDADA:** Gerenciador de processos — shell e Termux; Gerenciador de dependências — pkg/pip/npm; Gerenciador de modelos de IA — Quil.models: listar, carregar, executar, fechar; Gerenciador de recursos — limites e recursos; Gerenciador de ambientes de execução — venv/pasta por app.
- **12 LIMITAÇÕES REAIS DO ANDROID:** Compatibilidade com ARM64 e outras ABIs selecionadas — ver 'APK' na evidência; Compatibilidade com páginas de memória de 16 KB — 28 bibliotecas de 64 bits alinhadas (verificação estática); sem aparelho de 16 KB; Políticas de distribuição da Google Play — instalação direta; políticas da Play não analisadas.
- **13 ATUALIZAÇÃO DA QUIL APP BUILDER SKILL:** Finalidade — nem todos com texto; Eventos — nos guias; Permissões — parte; Limitações — parte; Erros possíveis — lista geral; Exemplos funcionais — por módulo, não por método; Compatibilidade com versões do Android — Android 10+ geral; Recursos experimentais — sem categoria 'experimental'.
- **14 PADRONIZAÇÃO DO SDK JAVASCRIPT:** Cancelamento — Termux e OCR não cancelam; Timeout — nem todas; Progresso — download, IA, shell; Runtimes instalados — linux.which/python.version; Funcionalidades experimentais — sem marcação própria.
- **15 TESTES, AUDITORIA E VALIDAÇÃO:** Testes de concorrência — downloads e servidores simultâneos; Recurso de hardware indisponível — Termux ausente; hardware só listado; Manifesto Android — indireta; Esquema quil.json — sem cruzar o schema; Documentação — parcial.
- **17 REQUISITOS OBRIGATÓRIOS DO PROJETO:** Não executar códigos nativos não confiáveis sem isolamento — Termux é compartilhado entre apps; Não instalar dependências sem validação — confirmação; sem análise de segurança; Respeitar licenças de software de terceiros — inventário feito; tela de licenças não; Priorizar desempenho, segurança e estabilidade — medido (docs/BENCHMARKS.md); sem metas definidas; Evitar bloqueio da thread principal — StrictMode não rodado; Evitar vazamentos de memória — não medido; Evitar processos órfãos — Termux fora do alcance.
- **18 RESULTADO FINAL ESPERADO:** Sistemas de automação — agendador e eventos; Aplicativos IoT — MQTT/TCP verificados; hardware não; Aplicativos de inteligência artificial — API ou modelo na página; Assistentes locais — idem; Sistemas RAG — vetores + embeddings externos; Editores de áudio — web/FFmpeg; Editores de vídeo — web/FFmpeg; Ferramentas de processamento multimídia — web/FFmpeg; Aplicativos de diagnóstico de redes autorizadas — sem ping nativo.

### Implementado, não validado (129)

- **2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX:** Gerenciamento de bibliotecas PIP e NPM — Termux; Túneis de rede e Cloudflared — Termux; USB e OTG; Comunicação serial; NFC.
- **3.1 Quil.python:** Gerenciar dependências compatíveis — Termux; Suportar automações e computação científica — Termux; Suportar bibliotecas como NumPy, Pandas, SciPy, Pillow e outras, quando tecnicamente compatíveis — Termux; Permitir execução offline — depois de instalar.
- **3.2 Quil.node:** Gerenciar dependências NPM compatíveis — Termux; Suportar bibliotecas de rede e processamento de dados — Termux; Suportar frameworks como Express e Fastify, quando compatíveis — não testado.
- **3.5 Quil.terminal:** Suportar múltiplas sessões — ttyd no Termux; Integrar com interfaces HTML, incluindo xterm.js — bytes crus para xterm.js; sem exemplo.
- **3.6 Quil.runtime:** Atualizar runtimes; Remover runtimes; Consultar versões; Gerenciar dependências.
- **3.7 Quil.compiler:** Avaliar suporte a Rust e Go — Termux; Realizar validação de código — retorna o log; Retornar erros e avisos de compilação; Permitir criação de IDEs locais.
- **3.8 Quil.packages:** Remover dependências — pkg/pip/npm.
- **4.1 Quil.bluetooth:** Bluetooth clássico; Integração com sensores, ESP32 e equipamentos compatíveis — programa para ESP32 incluído, não compilado.
- **4.2 Quil.usb:** Detectar dispositivos USB — listagem rodou vazia; USB Host e OTG — sem hardware; Solicitar autorização individual do dispositivo — sem hardware; Consultar interfaces e endpoints — sem hardware; Transferir dados — sem hardware; Detectar conexão e desconexão — sem hardware; Comunicação com equipamentos externos — sem hardware; Suportar dispositivos compatíveis com a API USB do Android — sem hardware.
- **4.3 Quil.serial:** Comunicação serial — sem hardware; USB Serial — sem hardware; UART mediante adaptadores compatíveis — sem hardware; Configuração de baud rate — sem hardware; Configuração de paridade e stop bits — sem hardware; Recebimento contínuo de dados — sem hardware; Integração com Arduino, ESP32 e equipamentos industriais — sem hardware; Suporte a protocolos como Modbus RTU mediante bibliotecas — Modbus RTU incluído; quadros e CRC testados em JS.
- **4.4 Quil.nfc:** Detectar tags NFC; Ler e escrever registros NDEF; Identificar tags compatíveis; Criar aplicativos de inventário e automação.
- **4.5 Quil.midi:** Suportar dispositivos MIDI USB e Bluetooth compatíveis; Integrar controladores musicais; Criar sequenciadores e ferramentas de produção musical — envio com atraso não medido.
- **4.7 Quil.camera:** Seleção de câmera — frontal/traseira não exercitado; Controle de zoom — parâmetro zoom não exercitado.
- **4.9 Quil.sensors:** Giroscópio — mesma API; não lido; Magnetômetro — mesma API; não lido; Barômetro — mesma API; não lido; Sensor de luminosidade — mesma API; não lido; Sensor de proximidade — mesma API; não lido; Orientação e rotação — mesma API; não lido; Contagem de passos — mesma API; não lido; Sensores corporais autorizados — permissão própria.
- **4.10 Quil.location:** Altitude — campo devolvido; Velocidade — campo devolvido; Direção — campo devolvido.
- **4.14 Quil.contacts:** Selecionar contatos.
- **4.15 Quil.calendar:** Gerenciar lembretes — lembrete não conferido.
- **4.16 Quil.telephony:** Preparar mensagens SMS — composeSms não aberto.
- **4.17 Quil.speech:** Reconhecimento de voz; Conversão de fala em texto; Avaliar processamento offline.
- **4.19 Quil.ar:** Avaliar integração com ARCore — ARCore integrado; o emulador não cria sessões; Rastreamento espacial — detecção de planos não validada; Posicionamento de objetos virtuais — medição em RA não validada.
- **5.1 Quil.tunnel:** Criar e gerenciar túneis de rede — Termux; Avaliar integração com Cloudflared — cloudflared; Encaminhar portas autorizadas; Publicar servidores locais mediante autorização explícita — pede confirmação; Consultar endereço público; Monitorar estado das conexões; Encerrar túneis; Impedir exposição pública acidental — permissões e confirmação.
- **5.2 Quil.ssh:** Verificar a identidade dos servidores — Termux.
- **5.3 Quil.network:** Multicast quando permitido — multicast.
- **6.1 Quil.crypto:** Autenticação criptográfica — chave com autenticação.
- **6.5 Quil.media:** Compressão — qualidade não medida; Filtros — efeito não conferido; Conversão de codecs compatíveis — FFmpeg; Avaliar integração com FFmpeg — FFmpeg no Termux.
- **6.7 Quil.ocr:** Processar imagens da câmera — foto da câmera + OCR não testados juntos.
- **6.8 Quil.git:** Comparar arquivos — git no Termux; Integrar GitHub, GitLab e outros serviços Git.
- **6.9 Quil.print:** Avaliar impressoras térmicas; Avaliar suporte ao protocolo ESC/POS; Impressão via Bluetooth, USB ou rede; Geração de etiquetas e recibos.
- **7.1 Quil.ai:** Reconhecer fala — voz do Android; Cancelar inferências — signal.
- **8.1 Quil.scheduler:** Executar tarefas periódicas — repetição não disparada; Executar tarefas quando houver internet — requireNetwork gravado, condição não forçada; Executar tarefas quando o dispositivo estiver carregando.
- **8.2 Quil.background:** Controlar Wake Locks; Encerrar serviços associados a aplicativos removidos — limpeza na remoção; Respeitar Doze e restrições de bateria.
- **8.3 Quil.events:** Eventos de carregamento — evento power.
- **8.4 Quil.automation:** Integrar scripts Python, JavaScript e Shell — Termux.
- **9.2 Quil.sandbox:** Limites de armazenamento — cota de 16 GB não exercitada.
- **9.5 Quil.resources:** Detectar condições de pouca memória — evento memory.
- **11 ARQUITETURA TÉCNICA RECOMENDADA:** Serviços de hardware.
- **18 RESULTADO FINAL ESPERADO:** Aplicativos comerciais; Sistemas empresariais; ERP; PDV; Sistemas financeiros; Sistemas de estoque; IDEs — Termux; Editores de código; Terminais — Termux; Ferramentas de desenvolvimento — Termux; Ambientes de programação — Termux; Sistemas de integração com Arduino e ESP32; Aplicativos de comunicação serial; Aplicativos Bluetooth; Aplicativos USB; Ferramentas científicas; Ferramentas matemáticas; Sistemas de análise de dados; Editores de imagens; Aplicativos de realidade aumentada — medição em RA não validada; Jogos 2D e 3D; Aplicativos educacionais; Ferramentas de administração de servidores; Sistemas de monitoramento.

## Anexo B — matriz completa


### 1 OBJETIVO PRINCIPAL

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | A flexibilidade das tecnologias web. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | O poder computacional do ambiente Linux. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 3 | As ferramentas de desenvolvimento do Termux. | 🟠 parcial | faltam HID e áudio nativo; realidade aumentada não validada |
| 4 | Os recursos nativos do Android. | 🟠 parcial | Python, Node, TS, C/C++ testados; Rust e Go não |
| 5 | A execução de múltiplas linguagens de programação. | 🟠 parcial | BLE e MIDI virtuais; USB, serial e NFC sem hardware |
| 6 | O acesso controlado ao hardware. | 🟠 parcial | ONNX e OCR nativos testados; LLM só por Termux ou API |
| 7 | A execução de modelos de inteligência artificial. | 🟠 parcial | sem runtime próprio: API estilo OpenAI, WASM ou Termux |
| 8 | A criação de servidores e serviços. | 🟠 parcial | agendador com scripts isolados; sem motor de fluxos |
| 9 | A automação de tarefas. | 🟠 parcial | agendador e eventos; sem motor de fluxos |
| 10 | Um SDK completo, padronizado e seguro. | 🟠 parcial | ver seções 9 e 14 |
| 11 | Uma skill profissional para geração de aplicativos por IA. | 🟠 parcial | conferida por testes; não avaliada com outra IA gerando apps |

### 2 COMPARAÇÃO ENTRE QUIL PRODUCTION V2 E TERMUX

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Interface gráfica HTML, CSS e JavaScript | ✅ verificado |  |
| 2 | Importação de aplicativos HTML | ✅ verificado |  |
| 3 | Importação de pacotes multifarquivo | ✅ verificado | pacote de teste: 17/17 |
| 4 | SDK para recursos nativos do Android | ✅ verificado |  |
| 5 | Permissões individualizadas por aplicativo | ✅ verificado |  |
| 6 | JavaScript | ✅ verificado |  |
| 7 | TypeScript | ✅ verificado | Quil.ts embutido e Termux |
| 8 | WebAssembly | ✅ verificado | no pacote e em Worker; sem threads |
| 9 | Python | ✅ verificado | Pyodide embutido e Termux |
| 10 | Node.js nativo | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 11 | Bash e Shell nativos | ✅ verificado | Bash no Termux; sh isolado |
| 12 | Terminal interativo | ✅ verificado | ttyd no Termux: PTY e redimensionamento |
| 13 | Git | ✅ verificado | init a merge, clone, push e pull |
| 14 | Compiladores C e C++ | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 15 | Rust, Go, Java, Lua, Ruby, PHP e outras linguagens | 🟠 parcial | Rust/Go com funções; demais só por linux.run |
| 16 | Gerenciamento de pacotes APT e PKG | ✅ verificado | instalar, listar e buscar pacotes |
| 17 | Gerenciamento de bibliotecas PIP e NPM | 🟡 não validado | Termux |
| 18 | Distribuições Linux | ❌ ausente | proot-distro só manualmente, não testado |
| 19 | Servidor HTTP | ✅ verificado |  |
| 20 | WebSocket | ✅ verificado |  |
| 21 | Comunicação TCP e UDP | ✅ verificado |  |
| 22 | Servidor SSH e SFTP | ✅ verificado | execução, SCP, SFTP e encaminhamento contra sshd local |
| 23 | Túneis de rede e Cloudflared | 🟡 não validado | Termux |
| 24 | Requisições HTTP sem limitações de CORS do navegador | ✅ verificado |  |
| 25 | Banco de dados SQLite nativo | ✅ verificado |  |
| 26 | Outros bancos de dados | 🟠 parcial | só bibliotecas na página |
| 27 | Sistema de arquivos privado | ✅ verificado |  |
| 28 | Acesso ao armazenamento compartilhado | 🟠 parcial | verificado na V2; não repetido inteiro |
| 29 | Bluetooth clássico e BLE | 🟠 parcial | BLE testado com periférico virtual; clássico não |
| 30 | USB e OTG | 🟡 não validado |  |
| 31 | Comunicação serial | 🟡 não validado |  |
| 32 | NFC | 🟡 não validado |  |
| 33 | MIDI | 🟠 parcial | instrumento virtual; hardware não |
| 34 | Câmera | ✅ verificado | CameraX: foto e vídeo no emulador |
| 35 | Microfone | ✅ verificado | gravação de tela com microfone; getUserMedia na V2 |
| 36 | GPS e localização | ✅ verificado |  |
| 37 | Sensores físicos | ✅ verificado | acelerômetro |
| 38 | Notificações | ✅ verificado |  |
| 39 | Execução em segundo plano | ✅ verificado |  |
| 40 | Janelas flutuantes | 🟠 parcial | verificadas na V2; não repetidas |
| 41 | Atalhos individuais na tela inicial | 🟠 parcial | da V2; não repetidos |
| 42 | Processamento nativo de áudio, vídeo e imagens | 🟠 parcial | imagem, PDF e quadros; codecs só por FFmpeg |
| 43 | Inteligência artificial local | 🟠 parcial | ONNX nativo testado; LLM pelo Termux |
| 44 | Computação científica | 🟠 parcial | Python no Termux e embutido (biblioteca padrão); NumPy não testado |
| 45 | Acesso root | ↔ desvio | root não é exigido nem oferecido |
| 46 | Importação direta de aplicativos gerados por IA | ✅ verificado |  |

### 3.1 Quil.python

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Executar scripts Python. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | Executar código Python a partir de JavaScript. | ✅ verificado | Quil.python.call e Quil.pyodide.run |
| 3 | Receber parâmetros e retornar resultados estruturados. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 4 | Capturar stdout, stderr e códigos de saída. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 5 | Executar arquivos Python presentes em pacotes .quil. | 🟠 parcial | arquivos do pacote precisam ser copiados ao Termux |
| 6 | Gerenciar dependências compatíveis. | 🟡 não validado | Termux |
| 7 | Suportar ambientes de dependências individualizados. | ✅ verificado | venv no Termux |
| 8 | Processar arquivos e dados. | ✅ verificado | run e runFile |
| 9 | Suportar automações e computação científica. | 🟡 não validado | Termux |
| 10 | Suportar bibliotecas como NumPy, Pandas, SciPy, Pillow e outras, quando tecnicamente compatíveis. | 🟡 não validado | Termux |
| 11 | Permitir execução offline. | 🟡 não validado | depois de instalar |
| 12 | Cancelar tarefas e estabelecer limites de execução. | 🟠 parcial | tempo limite sim; o Termux não permite cancelar |

### 3.2 Quil.node

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Executar scripts JavaScript fora do WebView. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | Executar aplicações Node.js. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 3 | Suportar módulos CommonJS e ES Modules. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 4 | Gerenciar dependências NPM compatíveis. | 🟡 não validado | Termux |
| 5 | Suportar TypeScript mediante transpilação. | ✅ verificado | runTypeScript e Quil.ts |
| 6 | Executar serviços e backends locais. | ✅ verificado | linux.services |
| 7 | Suportar bibliotecas de rede e processamento de dados. | 🟡 não validado | Termux |
| 8 | Integrar eventos e resultados com a interface HTML. | 🟠 parcial | volta por Promise ou servidor local; sem eventos do Node |
| 9 | Suportar frameworks como Express e Fastify, quando compatíveis. | 🟡 não validado | não testado |

### 3.3 Quil.process

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Iniciar processos autorizados. | ✅ verificado | shell isolado; Termux não |
| 2 | Consultar processos pertencentes ao aplicativo. | 🟠 parcial | só serviços do Linux são listáveis |
| 3 | Encerrar e cancelar processos. | 🟠 parcial | shell encerra; Termux não cancela |
| 4 | Monitorar consumo de CPU e memória quando disponível. | ❌ ausente |  |
| 5 | Capturar stdout e stderr. | ✅ verificado | shell |
| 6 | Enviar dados para stdin. | ✅ verificado | shell |
| 7 | Consultar código de saída. | ✅ verificado | shell |
| 8 | Definir tempo máximo de execução. | ✅ verificado | shell |
| 9 | Limitar processos simultâneos. | ✅ verificado | 4 no shell, 8 no Termux |
| 10 | Controlar argumentos e variáveis de ambiente. | 🟠 parcial | argumentos no Termux; sem API de variáveis |
| 11 | Identificar o aplicativo proprietário de cada processo. | ✅ verificado | canais e registro por app |
| 12 | Encerrar processos órfãos. | 🟠 parcial | no Termux, processos fora de linux.services continuam |
| 13 | Controlar processos em segundo plano. | ✅ verificado | linux.services |

### 3.4 Quil.shell

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Executar comandos autorizados. | ✅ verificado |  |
| 2 | Executar scripts Shell. | ✅ verificado |  |
| 3 | Suportar pipelines quando disponíveis no ambiente isolado. | ✅ verificado |  |
| 4 | Capturar resultados e erros. | ✅ verificado |  |
| 5 | Configurar diretório de trabalho autorizado. | 🟠 parcial | pasta de trabalho só no Termux |
| 6 | Suportar ferramentas Linux compatíveis. | 🟠 parcial | utilitários do Android; Linux completo no Termux |
| 7 | Realizar automações. | 🟠 parcial | pelo código do app |
| 8 | Executar operações sobre arquivos autorizados. | 🟠 parcial | isolado não vê arquivos (só stdin) |

### 3.5 Quil.terminal

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Criar sessões reais de terminal. | ✅ verificado | ttyd |
| 2 | Suportar pseudoterminais PTY. | ✅ verificado | ttyd |
| 3 | Receber entrada e saída em tempo real. | ✅ verificado | ttyd |
| 4 | Suportar sequências ANSI. | ✅ verificado | ttyd |
| 5 | Suportar redimensionamento do terminal. | ✅ verificado | redimensionamento verificado |
| 6 | Suportar múltiplas sessões. | 🟡 não validado | ttyd no Termux |
| 7 | Integrar com interfaces HTML, incluindo xterm.js. | 🟡 não validado | bytes crus para xterm.js; sem exemplo |
| 8 | Suportar Bash e outras shells compatíveis. | ✅ verificado | Bash no Termux |
| 9 | Controlar encerramento e tempo de vida das sessões. | ✅ verificado | iniciar e parar a sessão |

### 3.6 Quil.runtime

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Consultar runtimes disponíveis. | 🟠 parcial | capabilities, linux.which, python.version |
| 2 | Instalar componentes autorizados e verificados. | ✅ verificado | packages.install no Termux |
| 3 | Atualizar runtimes. | 🟡 não validado |  |
| 4 | Remover runtimes. | 🟡 não validado |  |
| 5 | Consultar versões. | 🟡 não validado |  |
| 6 | Consultar arquiteturas suportadas. | ✅ verificado | capabilities().abis |
| 7 | Gerenciar dependências. | 🟡 não validado |  |
| 8 | Verificar integridade. | 🟠 parcial | dependências do pacote por SHA-256 (testado); apt/pip/npm conferem as suas |
| 9 | Detectar incompatibilidades. | 🟠 parcial | requisitos e versão de runtime conferidos na importação |
| 10 | Permitir runtimes opcionais para reduzir o tamanho do APK. | ✅ verificado | runtimes ficam no Termux |
| 11 | Python. | ✅ verificado | Termux e Pyodide |
| 12 | Node.js. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 13 | Lua. | 🟠 parcial | instalar e chamar por linux.run |
| 14 | Ruby. | 🟠 parcial | instalar e chamar por linux.run |
| 15 | PHP. | 🟠 parcial | instalar e chamar por linux.run |
| 16 | Perl. | 🟠 parcial | instalar e chamar por linux.run |
| 17 | R. | 🟠 parcial | instalar e chamar por linux.run |
| 18 | Java/JVM. | 🟠 parcial | instalar e chamar por linux.run |
| 19 | JavaScript independente. | ✅ verificado | Node no Termux e Quil.wasm.script isolado |
| 20 | WebAssembly independente. | ✅ verificado | Quil.wasm em processo isolado, com WASI |
| 21 | Bash. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 22 | SQLite. | ✅ verificado | Quil.sql |
| 23 | Runtimes especializados em IA. | 🟠 parcial | ONNX nativo; llama.cpp manual |

### 3.7 Quil.compiler

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Compilar C e C++. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | Avaliar suporte a Rust e Go. | 🟡 não validado | Termux |
| 3 | Transpilar TypeScript. | ✅ verificado | Quil.ts transpila (testado) |
| 4 | Compilar WebAssembly. | ✅ verificado | C para wasm executado na página e no processo isolado |
| 5 | Realizar validação de código. | 🟡 não validado | retorna o log |
| 6 | Executar testes. | 🟠 parcial | sem executor de testes |
| 7 | Retornar erros e avisos de compilação. | 🟡 não validado |  |
| 8 | Produzir arquivos e artefatos autorizados. | ✅ verificado | artefato .wasm produzido e executado |
| 9 | Gerenciar ferramentas de build compatíveis. | 🟠 parcial | make/cmake por linux.exec |
| 10 | Permitir criação de IDEs locais. | 🟡 não validado |  |

### 3.8 Quil.packages

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Instalar dependências compatíveis. | ✅ verificado | pkg no Termux |
| 2 | Atualizar dependências. | ✅ verificado | pkg upgrade sem perguntas interativas |
| 3 | Remover dependências. | 🟡 não validado | pkg/pip/npm |
| 4 | Consultar versões. | ✅ verificado | list e search |
| 5 | Resolver dependências. | ✅ verificado | resolução do apt |
| 6 | Gerenciar cache. | ❌ ausente |  |
| 7 | Verificar assinaturas e hashes. | 🟠 parcial | só o que apt/pip/npm já fazem |
| 8 | Suportar repositórios confiáveis. | 🟠 parcial | repositórios padrão |
| 9 | Suportar arquivos de dependências e lockfiles. | 🟠 parcial | sem API de lockfile |
| 10 | Manter inventário dos componentes instalados. | ✅ verificado | list |
| 11 | Permitir dependências individuais por aplicativo. | 🟠 parcial | pip/npm por app; pkg é global |
| 12 | Avaliar integração com PIP, NPM, APT e PKG. | 🟠 parcial | pkg testado; pip e npm pela internet não |

### 3.9 Quil.linux

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Disponibilizar ferramentas de linha de comando compatíveis. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | Gerenciar ambientes Linux. | 🟠 parcial | pasta de trabalho por app |
| 3 | Avaliar integração com PRoot. | ↔ desvio | avaliado: PRoot não isola; não integrado |
| 4 | Avaliar suporte a distribuições como Debian, Ubuntu e Alpine. | ❌ ausente |  |
| 5 | Gerenciar sistemas de arquivos virtuais. | ❌ ausente |  |
| 6 | Gerenciar variáveis de ambiente. | 🟠 parcial | variáveis dentro do script |
| 7 | Executar serviços Linux autorizados. | ✅ verificado | linux.services |
| 8 | Permitir importação e exportação de ambientes. | ❌ ausente |  |
| 9 | Permitir ambientes individualizados por aplicativo. | 🟠 parcial | o Termux é compartilhado |

### 3.10 Quil.wasm

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Executar módulos WASM. | ✅ verificado | WASM da página |
| 2 | Avaliar suporte a WASI. | ✅ verificado | WASI preview1 próprio no processo isolado (teste instrumentado) |
| 3 | Definir limites de memória e processamento. | ✅ verificado | tempo e memória: erros timeout e memory_limit testados |
| 4 | Executar tarefas computacionais. | ✅ verificado | Worker |
| 5 | Interromper execuções excessivas. | ✅ verificado | o processo isolado é encerrado no tempo limite |
| 6 | Disponibilizar acesso a arquivos mediante capacidades. | ✅ verificado | arquivos virtuais entregues e devolvidos (teste WASI) |
| 7 | Controlar individualmente acesso à rede. | ✅ verificado | o módulo isolado não tem rede |
| 8 | Integrar linguagens compiladas para WebAssembly. | ✅ verificado | C para wasm no Termux executado |
| 9 | Avaliar runtimes como WAMR e Wasmtime, conforme viabilidade. | ↔ desvio | WAMR/Wasmtime exigiriam NDK |

### 4.1 Quil.bluetooth

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Bluetooth clássico. | 🟡 não validado |  |
| 2 | Bluetooth Low Energy (BLE). | ✅ verificado | periférico BLE virtual no emulador |
| 3 | Descoberta de dispositivos. | ✅ verificado | periférico BLE virtual |
| 4 | Conexão e desconexão. | ✅ verificado | inclusive o aviso de desconexão |
| 5 | Leitura e escrita GATT. | ✅ verificado | leitura, escrita com e sem resposta |
| 6 | Serviços e características BLE. | ✅ verificado | descoberta de serviços |
| 7 | Comunicação bidirecional. | ✅ verificado | periférico virtual |
| 8 | Notificações de dispositivos conectados. | ✅ verificado | periférico virtual |
| 9 | Integração com sensores, ESP32 e equipamentos compatíveis. | 🟡 não validado | programa para ESP32 incluído, não compilado |

### 4.2 Quil.usb

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Detectar dispositivos USB. | 🟡 não validado | listagem rodou vazia |
| 2 | USB Host e OTG. | 🟡 não validado | sem hardware |
| 3 | Solicitar autorização individual do dispositivo. | 🟡 não validado | sem hardware |
| 4 | Consultar interfaces e endpoints. | 🟡 não validado | sem hardware |
| 5 | Transferir dados. | 🟡 não validado | sem hardware |
| 6 | Detectar conexão e desconexão. | 🟡 não validado | sem hardware |
| 7 | Comunicação com equipamentos externos. | 🟡 não validado | sem hardware |
| 8 | Suportar dispositivos compatíveis com a API USB do Android. | 🟡 não validado | sem hardware |

### 4.3 Quil.serial

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Comunicação serial. | 🟡 não validado | sem hardware |
| 2 | USB Serial. | 🟡 não validado | sem hardware |
| 3 | UART mediante adaptadores compatíveis. | 🟡 não validado | sem hardware |
| 4 | Configuração de baud rate. | 🟡 não validado | sem hardware |
| 5 | Configuração de paridade e stop bits. | 🟡 não validado | sem hardware |
| 6 | Recebimento contínuo de dados. | 🟡 não validado | sem hardware |
| 7 | Integração com Arduino, ESP32 e equipamentos industriais. | 🟡 não validado | sem hardware |
| 8 | Suporte a protocolos como Modbus RTU mediante bibliotecas. | 🟡 não validado | Modbus RTU incluído; quadros e CRC testados em JS |

### 4.4 Quil.nfc

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Detectar tags NFC. | 🟡 não validado |  |
| 2 | Ler e escrever registros NDEF. | 🟡 não validado |  |
| 3 | Interagir com tecnologias NFC suportadas. | 🟠 parcial | identifica tecnologias; sem comandos brutos |
| 4 | Identificar tags compatíveis. | 🟡 não validado |  |
| 5 | Avaliar Host Card Emulation quando aplicável. | ❌ ausente | HCE |
| 6 | Criar aplicativos de inventário e automação. | 🟡 não validado |  |

### 4.5 Quil.midi

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Detectar dispositivos MIDI. | ✅ verificado | instrumento virtual |
| 2 | Enviar e receber mensagens MIDI. | ✅ verificado | instrumento virtual |
| 3 | Suportar dispositivos MIDI USB e Bluetooth compatíveis. | 🟡 não validado |  |
| 4 | Criar instrumentos virtuais. | 🟠 parcial | som pela Web Audio; o app não vira dispositivo MIDI |
| 5 | Integrar controladores musicais. | 🟡 não validado |  |
| 6 | Criar sequenciadores e ferramentas de produção musical. | 🟡 não validado | envio com atraso não medido |

### 4.6 Quil.hid

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Comunicação com dispositivos HID compatíveis. | ❌ ausente | sem Quil.hid |
| 2 | Integração com controles e periféricos autorizados. | ❌ ausente | sem Quil.hid |
| 3 | Leitura de eventos suportados. | ❌ ausente | sem Quil.hid |
| 4 | Integração com leitores de código de barras. | 🟠 parcial | leitor em modo teclado; não testado |
| 5 | Suporte complementar a teclados, mouses e gamepads. | 🟠 parcial | teclado pela web; gamepad não verificado |

### 4.7 Quil.camera

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Captura de imagens. | ✅ verificado | CameraX no emulador |
| 2 | Captura de vídeo. | ✅ verificado | vídeo com limite de duração |
| 3 | Visualização em tempo real. | ✅ verificado | tela nativa com pré-visualização |
| 4 | Seleção de câmera. | 🟡 não validado | frontal/traseira não exercitado |
| 5 | Controle de resolução. | 🟠 parcial | resolução fixa (HD no vídeo) |
| 6 | Controle de zoom. | 🟡 não validado | parâmetro zoom não exercitado |
| 7 | Controle de foco e exposição quando disponíveis. | ❌ ausente |  |
| 8 | Leitura de códigos QR e códigos de barras. | 🟠 parcial | leitura de imagem testada; ao vivo analisou quadros, sem código físico |
| 9 | Reconhecimento de imagens. | 🟠 parcial | modelo na página |
| 10 | Integração com CameraX. | ✅ verificado | Quil.camera.capture e scan |

### 4.8 Quil.audio

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Gravação de áudio. | 🟠 parcial | MediaRecorder |
| 2 | Reprodução de áudio. | ✅ verificado | áudio com busca (diagnóstico V2) |
| 3 | Streaming. | 🟠 parcial | web |
| 4 | Processamento de sinais. | 🟠 parcial | Web Audio, não testado |
| 5 | Seleção de dispositivos de áudio. | ❌ ausente |  |
| 6 | Análise de frequência. | 🟠 parcial | AnalyserNode |
| 7 | Conversão de formatos. | 🟠 parcial | FFmpeg |
| 8 | Síntese sonora. | 🟠 parcial | Web Audio, não testado |
| 9 | Captura de áudio em tempo real conforme permissões. | 🟠 parcial | getUserMedia |

### 4.9 Quil.sensors

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Acelerômetro. | ✅ verificado |  |
| 2 | Giroscópio. | 🟡 não validado | mesma API; não lido |
| 3 | Magnetômetro. | 🟡 não validado | mesma API; não lido |
| 4 | Barômetro. | 🟡 não validado | mesma API; não lido |
| 5 | Sensor de luminosidade. | 🟡 não validado | mesma API; não lido |
| 6 | Sensor de proximidade. | 🟡 não validado | mesma API; não lido |
| 7 | Orientação e rotação. | 🟡 não validado | mesma API; não lido |
| 8 | Contagem de passos. | 🟡 não validado | mesma API; não lido |
| 9 | Sensores corporais autorizados. | 🟡 não validado | permissão própria |
| 10 | Detecção de movimento. | 🟠 parcial | derivar do acelerômetro |
| 11 | Frequência configurável de leitura. | ✅ verificado |  |
| 12 | Consulta de sensores disponíveis. | ✅ verificado |  |

### 4.10 Quil.location

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Localização GPS. | ✅ verificado |  |
| 2 | Localização aproximada e precisa. | 🟠 parcial | precisa verificada; aproximada não |
| 3 | Altitude. | 🟡 não validado | campo devolvido |
| 4 | Velocidade. | 🟡 não validado | campo devolvido |
| 5 | Direção. | 🟡 não validado | campo devolvido |
| 6 | Monitoramento de posição. | ✅ verificado |  |
| 7 | Geofencing. | 🟠 parcial | em JS, com o app aberto; não testado |
| 8 | Registro de trajetos. | 🟠 parcial | toGpx; não testado |
| 9 | Integração com mapas offline. | 🟠 parcial | mapas no pacote; sem motor |
| 10 | Localização em segundo plano quando autorizada. | ❌ ausente |  |

### 4.11 Quil.device

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Informações do dispositivo. | ✅ verificado |  |
| 2 | Arquitetura do processador. | ✅ verificado |  |
| 3 | Memória disponível. | ✅ verificado |  |
| 4 | Armazenamento disponível. | ✅ verificado |  |
| 5 | Estado da bateria. | ✅ verificado |  |
| 6 | Estado térmico quando disponível. | ✅ verificado |  |
| 7 | Informações de tela. | ✅ verificado |  |
| 8 | Estado de carregamento. | ✅ verificado |  |
| 9 | Controle de vibração. | ✅ verificado | V2 |
| 10 | Controle autorizado da lanterna. | ✅ verificado |  |
| 11 | Estado da conectividade. | ✅ verificado |  |
| 12 | Consulta de capacidades do hardware. | ✅ verificado |  |

### 4.12 Quil.screen

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Captura da própria interface. | ✅ verificado |  |
| 2 | Captura de tela mediante MediaProjection e consentimento. | 🟠 parcial | gravação com consentimento; sem captura de quadro único da tela inteira |
| 3 | Gravação de tela mediante autorização. | ✅ verificado | limite de tempo, parada pelo app e pela notificação, com microfone |
| 4 | Compartilhamento de tela. | ❌ ausente |  |
| 5 | Integração com processamento de imagens. | ✅ verificado | media.transform |

### 4.13 Quil.system

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Abrir configurações do Android. | ✅ verificado |  |
| 2 | Abrir aplicativos externos mediante intents. | 🟠 parcial | links e abrir arquivo; sem intents livres |
| 3 | Compartilhar conteúdo. | ✅ verificado |  |
| 4 | Abrir documentos. | ✅ verificado |  |
| 5 | Gerenciar atalhos. | 🟠 parcial | atalho pelo menu do Quil; sem API |
| 6 | Consultar informações permitidas do sistema. | ✅ verificado |  |
| 7 | Integrar com seletores nativos. | 🟠 parcial | arquivos e contatos |
| 8 | Solicitar abertura de arquivos em aplicativos externos. | ✅ verificado |  |

### 4.14 Quil.contacts

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Consultar contatos autorizados. | ✅ verificado |  |
| 2 | Selecionar contatos. | 🟡 não validado |  |
| 3 | Criar e editar contatos mediante autorização. | 🟠 parcial | criar verificado; editor não |
| 4 | Importar e exportar contatos. | ✅ verificado | vCard |
| 5 | Suportar permissões individualizadas. | ✅ verificado |  |

### 4.15 Quil.calendar

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Consultar calendários autorizados. | ✅ verificado |  |
| 2 | Criar eventos. | ✅ verificado |  |
| 3 | Editar eventos. | ✅ verificado |  |
| 4 | Excluir eventos mediante autorização. | ✅ verificado |  |
| 5 | Gerenciar lembretes. | 🟡 não validado | lembrete não conferido |
| 6 | Integrar aplicativos de produtividade. | ✅ verificado |  |

### 4.16 Quil.telephony

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Consultar informações de telefonia permitidas. | ✅ verificado |  |
| 2 | Abrir o discador. | ✅ verificado |  |
| 3 | Preparar mensagens SMS. | 🟡 não validado | composeSms não aberto |
| 4 | Consultar o estado da conexão móvel quando permitido. | ✅ verificado |  |
| 5 | Avaliar funcionalidades adicionais conforme permissões, funções padrão do Android e políticas de distribuição. | ↔ desvio | sem SMS/chamada direta (documentado) |

### 4.17 Quil.speech

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Reconhecimento de voz. | 🟡 não validado |  |
| 2 | Conversão de fala em texto. | 🟡 não validado |  |
| 3 | Conversão de texto em fala. | ✅ verificado |  |
| 4 | Seleção de idiomas. | ✅ verificado | TTS |
| 5 | Seleção de vozes. | ✅ verificado | tts.speak({voice}) |
| 6 | Avaliar processamento offline. | 🟡 não validado |  |
| 7 | Integração com assistentes e aplicativos de acessibilidade. | 🟠 parcial | sem serviço de acessibilidade |

### 4.18 Quil.health

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Integração opcional com Health Connect. | ✅ verificado | plataforma do Android 14+ (testado no 17) |
| 2 | Consulta de dados de saúde expressamente autorizados. | ✅ verificado | leitura de 5 tipos e totais |
| 3 | Registro de atividades compatíveis. | ✅ verificado | gravação de 5 tipos |
| 4 | Integração com aplicativos de exercícios e bem-estar. | ✅ verificado | sessões de exercício |
| 5 | Controle específico de consentimento e privacidade. | ✅ verificado | permissão por app no Quil mais autorização do Android |

### 4.19 Quil.ar

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Avaliar integração com ARCore. | 🟡 não validado | ARCore integrado; o emulador não cria sessões |
| 2 | Rastreamento espacial. | 🟡 não validado | detecção de planos não validada |
| 3 | Detecção de superfícies. | 🟠 parcial | só marcadores e linhas sobre a imagem; não validado |
| 4 | Posicionamento de objetos virtuais. | 🟡 não validado | medição em RA não validada |
| 5 | Realidade aumentada. | ❌ ausente |  |
| 6 | Consulta de compatibilidade do dispositivo. | ✅ verificado | device.capabilities().hardware.ar |

### 5.1 Quil.tunnel

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Criar e gerenciar túneis de rede. | 🟡 não validado | Termux |
| 2 | Avaliar integração com Cloudflared. | 🟡 não validado | cloudflared |
| 3 | Avaliar alternativas compatíveis. | 🟠 parcial | só cloudflared |
| 4 | Encaminhar portas autorizadas. | 🟡 não validado |  |
| 5 | Publicar servidores locais mediante autorização explícita. | 🟡 não validado | pede confirmação |
| 6 | Consultar endereço público. | 🟡 não validado |  |
| 7 | Monitorar estado das conexões. | 🟡 não validado |  |
| 8 | Gerenciar autenticação. | 🟠 parcial | o túnel não autentica; use token |
| 9 | Encerrar túneis. | 🟡 não validado |  |
| 10 | Impedir exposição pública acidental. | 🟡 não validado | permissões e confirmação |

### 5.2 Quil.ssh

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Cliente SSH. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 2 | Cliente SFTP. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 3 | Gerenciamento de chaves. | 🟠 parcial | gerar chave; sem listar/apagar |
| 4 | Transferência de arquivos. | ✅ verificado | SCP e SFTP |
| 5 | Execução remota autorizada. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 6 | Encaminhamento de portas. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 7 | Avaliar servidor SSH opcional. | ✅ verificado | sshd local no Termux |
| 8 | Verificar a identidade dos servidores. | 🟡 não validado | Termux |

### 5.3 Quil.network

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Informações de interfaces de rede. | ✅ verificado |  |
| 2 | Endereços IP. | ✅ verificado |  |
| 3 | DNS. | ✅ verificado | net.resolve |
| 4 | TCP. | ✅ verificado |  |
| 5 | UDP. | ✅ verificado |  |
| 6 | WebSocket. | ✅ verificado |  |
| 7 | TLS. | ✅ verificado |  |
| 8 | Multicast quando permitido. | 🟡 não validado | multicast |
| 9 | Descoberta de serviços na rede local. | ✅ verificado | emulador |
| 10 | mDNS. | ✅ verificado |  |
| 11 | NSD. | ✅ verificado |  |
| 12 | Monitoramento de conectividade. | ✅ verificado |  |
| 13 | Diagnóstico de conexões. | 🟠 parcial | sem ping/traceroute nativos |
| 14 | HTTP/2 e HTTP/3 quando suportados. | 🟠 parcial | HTTP/2 não verificado; HTTP/3 ausente |
| 15 | MQTT mediante implementação compatível. | ✅ verificado | MQTT 3.1.1 contra broker de teste |

### 5.4 Quil.server

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Servidores HTTP. | ✅ verificado |  |
| 2 | Servidores HTTPS. | ✅ verificado |  |
| 3 | WebSocket. | ✅ verificado |  |
| 4 | APIs REST. | ✅ verificado |  |
| 5 | Arquivos estáticos. | ✅ verificado |  |
| 6 | Rotas dinâmicas. | ✅ verificado |  |
| 7 | Autenticação. | ✅ verificado |  |
| 8 | Upload e download. | ✅ verificado | corpo até 16 MB |
| 9 | Streaming. | 🟠 parcial | sem resposta em fluxo |
| 10 | Configuração de certificados. | 🟠 parcial | autoassinado; não importa certificado |
| 11 | Logs de acesso. | ✅ verificado |  |
| 12 | Gerenciamento de sessões. | 🟠 parcial | sessões a cargo do app |
| 13 | Limitação de requisições. | ✅ verificado | teste unitário |
| 14 | Controle de conexões. | ✅ verificado |  |
| 15 | Gerenciamento de múltiplos servidores. | ✅ verificado | dois juntos |
| 16 | Execução em segundo plano quando permitida. | 🟠 parcial | em segundo plano verificado na V2 |

### 5.5 Quil.vpn

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Avaliar integração com Android VpnService. | ✅ verificado | interface tun0 do WireGuard |
| 2 | Criar interfaces virtuais de rede autorizadas. | ✅ verificado | aperto de mão e HTTP pelo túnel contra servidor de teste |
| 3 | Implementar túneis compatíveis. | ❌ ausente |  |
| 4 | Integrar filtros de rede. | ✅ verificado | WireGuard |
| 5 | Gerenciar conexões privadas. | ✅ verificado | só o UID do Quil entrou na VPN (dumpsys) |
| 6 | Controlar o encaminhamento do próprio tráfego autorizado. | ❌ ausente |  |

### 5.6 Quil.download

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Downloads nativos. | ✅ verificado |  |
| 2 | Downloads em segundo plano. | 🟠 parcial | com permissão background; não testado fora da tela |
| 3 | Pausar, retomar e cancelar. | ✅ verificado | retomar e cancelar; pausar = cancelar |
| 4 | Exibir progresso. | ✅ verificado |  |
| 5 | Gerenciar múltiplos downloads. | ✅ verificado | três juntos |
| 6 | Verificar integridade. | ✅ verificado |  |
| 7 | Validar redirecionamentos. | ✅ verificado | teste unitário |
| 8 | Controlar destinos e permissões de armazenamento. | ✅ verificado |  |

### 6.1 Quil.crypto

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Hashes SHA-256, SHA-512 e algoritmos compatíveis. | ✅ verificado |  |
| 2 | HMAC. | ✅ verificado |  |
| 3 | Criptografia AES-GCM. | ✅ verificado |  |
| 4 | Assinaturas digitais. | ✅ verificado |  |
| 5 | Geração de chaves. | ✅ verificado |  |
| 6 | Geração segura de números aleatórios. | ✅ verificado |  |
| 7 | Criptografia assimétrica. | ✅ verificado |  |
| 8 | Integração com Android Keystore. | ✅ verificado |  |
| 9 | Autenticação criptográfica. | 🟡 não validado | chave com autenticação |
| 10 | Armazenamento seguro de chaves privadas. | ✅ verificado |  |

### 6.2 Quil.secrets

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Armazenamento seguro de credenciais. | ✅ verificado |  |
| 2 | Tokens de acesso. | ✅ verificado |  |
| 3 | Chaves de API. | ✅ verificado |  |
| 4 | Senhas. | ✅ verificado |  |
| 5 | Separação por aplicativo. | ✅ verificado |  |
| 6 | Proteção mediante Android Keystore. | ✅ verificado |  |
| 7 | Rotação de credenciais. | ✅ verificado |  |
| 8 | Revogação de credenciais. | ✅ verificado |  |
| 9 | Impedir leitura por aplicativos não autorizados. | ✅ verificado |  |
| 10 | Impedir exposição de segredos em logs. | ✅ verificado |  |

### 6.3 Quil.database

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Transações. | ✅ verificado |  |
| 2 | Consultas preparadas. | ✅ verificado |  |
| 3 | Operações em lote. | ✅ verificado |  |
| 4 | Índices. | ✅ verificado |  |
| 5 | Migrações. | 🟠 parcial | SQL + user_version pelo app |
| 6 | Backup. | ✅ verificado |  |
| 7 | Restauração. | ✅ verificado |  |
| 8 | Importação e exportação. | 🟠 parcial | via backup e arquivos |
| 9 | Bancos de dados criptografados. | ❌ ausente |  |
| 10 | Busca textual conforme SQLite disponível. | ✅ verificado | FTS4 |
| 11 | Avaliar integração com DuckDB. | ↔ desvio | DuckDB só em WASM na página |
| 12 | Avaliar outros bancos de dados embarcados. | 🟠 parcial | só em WASM na página |
| 13 | Suporte a armazenamento vetorial quando viável. | ✅ verificado | Quil.vector |

### 6.4 Quil.archive

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Compactar arquivos e diretórios. | ✅ verificado |  |
| 2 | Descompactar arquivos. | ✅ verificado |  |
| 3 | Suportar ZIP. | ✅ verificado |  |
| 4 | Suportar TAR. | ✅ verificado |  |
| 5 | Suportar GZIP. | ✅ verificado |  |
| 6 | Avaliar BZIP2, XZ, Zstandard e 7z. | ↔ desvio | recusados com unsupported_format |
| 7 | Listar conteúdo de arquivos compactados. | ✅ verificado |  |
| 8 | Proteger contra Zip Slip. | ✅ verificado |  |
| 9 | Proteger contra bombas de descompressão. | ✅ verificado | teste unitário |
| 10 | Impedir criação indevida de links simbólicos. | ✅ verificado |  |

### 6.5 Quil.media

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Redimensionamento de imagens. | ✅ verificado |  |
| 2 | Recorte e rotação. | ✅ verificado |  |
| 3 | Conversão de formatos. | ✅ verificado |  |
| 4 | Compressão. | 🟡 não validado | qualidade não medida |
| 5 | Filtros. | 🟡 não validado | efeito não conferido |
| 6 | Extração de metadados. | 🟠 parcial | dimensões verificadas; EXIF não |
| 7 | Processamento de áudio. | 🟠 parcial | web ou FFmpeg |
| 8 | Processamento de vídeo. | 🟠 parcial | web ou FFmpeg |
| 9 | Extração de quadros. | ✅ verificado |  |
| 10 | Criação de thumbnails. | ✅ verificado |  |
| 11 | Conversão de codecs compatíveis. | 🟡 não validado | FFmpeg |
| 12 | Avaliar integração com FFmpeg. | 🟡 não validado | FFmpeg no Termux |
| 13 | Avaliar integração com OpenCV. | ❌ ausente | OpenCV |
| 14 | Utilizar MediaCodec quando apropriado. | ↔ desvio | sem MediaCodec direto |
| 15 | Aproveitar aceleração de hardware quando disponível. | ❌ ausente |  |

### 6.6 Quil.document

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Gerar arquivos PDF. | 🟠 parcial | imprimir > salvar em PDF |
| 2 | Ler arquivos PDF. | 🟠 parcial | página vira imagem |
| 3 | Manipular documentos. | ❌ ausente |  |
| 4 | Processar planilhas. | 🟠 parcial | biblioteca no pacote |
| 5 | Processar arquivos CSV. | 🟠 parcial | JavaScript do app |
| 6 | Processar JSON e XML. | 🟠 parcial | APIs da web |
| 7 | Avaliar suporte a DOCX, XLSX e PPTX. | 🟠 parcial | bibliotecas no pacote |
| 8 | Extração de texto. | 🟠 parcial | pdftotext no Termux |
| 9 | Criação de relatórios. | 🟠 parcial | HTML + impressão |
| 10 | Conversão de documentos conforme bibliotecas disponíveis. | 🟠 parcial | bibliotecas no pacote |

### 6.7 Quil.ocr

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Reconhecimento óptico de caracteres. | ✅ verificado | Tesseract nativo |
| 2 | Extrair texto de imagens. | ✅ verificado | 95% de confiança no teste |
| 3 | Reconhecer documentos. | 🟠 parcial | só texto |
| 4 | Processar imagens da câmera. | 🟡 não validado | foto da câmera + OCR não testados juntos |
| 5 | Reconhecer múltiplos idiomas. | ✅ verificado | por+eng |
| 6 | Avaliar ML Kit e Tesseract. | ↔ desvio | Tesseract no Termux; sem ML Kit |
| 7 | Processamento local quando possível. | ✅ verificado | tudo no aparelho |

### 6.8 Quil.git

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Inicializar repositórios. | ✅ verificado | git no Termux |
| 2 | Clonar repositórios. | ✅ verificado | git no Termux |
| 3 | Consultar status. | ✅ verificado | git no Termux |
| 4 | Adicionar arquivos. | ✅ verificado | git no Termux |
| 5 | Criar commits. | ✅ verificado | git no Termux |
| 6 | Consultar histórico. | ✅ verificado | git no Termux |
| 7 | Gerenciar branches. | ✅ verificado | git no Termux |
| 8 | Realizar merge. | ✅ verificado | git no Termux |
| 9 | Realizar pull e push. | ✅ verificado | git no Termux |
| 10 | Comparar arquivos. | 🟡 não validado | git no Termux |
| 11 | Gerenciar credenciais. | 🟠 parcial | token em texto puro no Termux |
| 12 | Integrar GitHub, GitLab e outros serviços Git. | 🟡 não validado |  |
| 13 | Avaliar libgit2, JGit e Git nativo. | ↔ desvio | git nativo no Termux |

### 6.9 Quil.print

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Impressão de documentos. | ✅ verificado | diálogo |
| 2 | Integração com Android Print Framework. | ✅ verificado |  |
| 3 | Impressão de PDF. | 🟠 parcial | PDF pronto abre no visualizador |
| 4 | Avaliar impressoras térmicas. | 🟡 não validado |  |
| 5 | Avaliar suporte ao protocolo ESC/POS. | 🟡 não validado |  |
| 6 | Impressão via Bluetooth, USB ou rede. | 🟡 não validado |  |
| 7 | Geração de etiquetas e recibos. | 🟡 não validado |  |

### 7.1 Quil.ai

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Carregar modelos locais. | ✅ verificado | modelos ONNX |
| 2 | Executar inferência. | ✅ verificado | ONNX em processo isolado |
| 3 | Gerar textos. | 🟠 parcial | cliente verificado com servidor falso |
| 4 | Gerar embeddings. | 🟠 parcial | idem |
| 5 | Classificar textos. | 🟠 parcial | por LLM ou modelo ONNX do app |
| 6 | Analisar imagens. | 🟠 parcial | multimodal no servidor ou ONNX do app (não testado com visão) |
| 7 | Detectar objetos. | 🟠 parcial | com detector ONNX do app (não testado) |
| 8 | Reconhecer fala. | 🟡 não validado | voz do Android |
| 9 | Processar áudio. | 🟠 parcial | com modelo ONNX do app (não testado) |
| 10 | Executar modelos multimodais compatíveis. | 🟠 parcial | idem |
| 11 | Gerenciar memória utilizada. | 🟠 parcial | limite de 2 modelos e tamanho; processo isolado |
| 12 | Consultar progresso. | ✅ verificado | onToken, servidor falso |
| 13 | Cancelar inferências. | 🟡 não validado | signal |
| 14 | Executar modelos quantizados. | 🟠 parcial | no Termux |
| 15 | Avaliar aceleração por GPU e outros aceleradores disponíveis. | ❌ ausente |  |
| 16 | Suportar processamento offline. | ✅ verificado | ONNX e OCR offline |
| 17 | llama.cpp. | 🟠 parcial | manual no Termux |
| 18 | ONNX Runtime. | ✅ verificado | ONNX Runtime 1.32 com telemetria desativada |
| 19 | LiteRT. | ❌ ausente |  |
| 20 | MediaPipe. | 🟠 parcial | MediaPipe web no pacote |
| 21 | ExecuTorch. | ❌ ausente |  |
| 22 | ML Kit. | ❌ ausente |  |
| 23 | Bibliotecas Vulkan compatíveis. | ❌ ausente |  |

### 7.2 Quil.models

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Importar modelos. | ✅ verificado | arquivo na pasta privada (fs ou download) |
| 2 | Consultar modelos instalados. | ✅ verificado | Quil.models.list |
| 3 | Baixar modelos autorizados. | 🟠 parcial | Quil.download |
| 4 | Remover modelos. | 🟠 parcial | Quil.fs |
| 5 | Verificar hashes. | ✅ verificado | SHA-256 |
| 6 | Consultar formatos. | 🟠 parcial | só ONNX |
| 7 | Consultar quantização. | ❌ ausente | sem Quil.models |
| 8 | Consultar requisitos de memória. | ❌ ausente | sem Quil.models |
| 9 | Gerenciar cache. | ❌ ausente | sem Quil.models |
| 10 | Compartilhar modelos somente quando autorizado. | ❌ ausente | sem Quil.models |
| 11 | Informar incompatibilidades de hardware. | ❌ ausente | sem Quil.models |
| 12 | GGUF. | 🟠 parcial | depende do runtime |
| 13 | ONNX. | ✅ verificado | Quil.models |
| 14 | TFLite. | 🟠 parcial | depende do runtime |
| 15 | Outros formatos suportados pelos runtimes selecionados. | ❌ ausente |  |

### 7.3 Quil.vector

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Armazenamento de embeddings. | ✅ verificado |  |
| 2 | Busca por similaridade. | ✅ verificado |  |
| 3 | Indexação vetorial. | 🟠 parcial | busca exata, sem índice aproximado |
| 4 | Distância de cosseno. | ✅ verificado |  |
| 5 | Recuperação semântica. | 🟠 parcial | embeddings externos |
| 6 | Suporte a sistemas RAG. | 🟠 parcial | peças sem pipeline |
| 7 | Gerenciamento de índices. | 🟠 parcial | criar, limpar, contar |
| 8 | Persistência local. | ✅ verificado |  |
| 9 | Separação de dados por aplicativo. | ✅ verificado |  |

### 8.1 Quil.scheduler

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Agendar tarefas. | ✅ verificado |  |
| 2 | Executar tarefas periódicas. | 🟡 não validado | repetição não disparada |
| 3 | Cancelar tarefas agendadas. | ✅ verificado |  |
| 4 | Consultar tarefas pendentes. | ✅ verificado |  |
| 5 | Executar tarefas quando houver internet. | 🟡 não validado | requireNetwork gravado, condição não forçada |
| 6 | Executar tarefas quando o dispositivo estiver carregando. | 🟡 não validado |  |
| 7 | Executar tarefas conforme condições configuradas. | 🟠 parcial | carregando, rede, não tarifada |
| 8 | Utilizar WorkManager. | ↔ desvio | AlarmManager; sem WorkManager |
| 9 | Avaliar JobScheduler e AlarmManager. | ✅ verificado | AlarmManager inexato |
| 10 | Persistir tarefas após reinicialização quando permitido. | ✅ verificado | reinício do emulador: recriado e disparado |

### 8.2 Quil.background

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Gerenciar tarefas de longa duração. | 🟠 parcial | keepAlive + WakeLock (8 h) |
| 2 | Gerenciar serviços em primeiro plano. | ✅ verificado |  |
| 3 | Exibir notificações obrigatórias. | ✅ verificado |  |
| 4 | Controlar Wake Locks. | 🟡 não validado |  |
| 5 | Monitorar consumo de recursos. | 🟠 parcial | device.resources |
| 6 | Recuperar tarefas interrompidas quando possível. | ❌ ausente |  |
| 7 | Persistir estado de execução. | 🟠 parcial | o app grava o estado |
| 8 | Encerrar serviços associados a aplicativos removidos. | 🟡 não validado | limpeza na remoção |
| 9 | Respeitar Doze e restrições de bateria. | 🟡 não validado |  |

### 8.3 Quil.events

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Registrar eventos. | ✅ verificado |  |
| 2 | Remover ouvintes. | ✅ verificado |  |
| 3 | Comunicação entre módulos. | 🟠 parcial | só ipc |
| 4 | Eventos de conectividade. | ✅ verificado |  |
| 5 | Eventos de bateria. | ✅ verificado |  |
| 6 | Eventos de carregamento. | 🟡 não validado | evento power |
| 7 | Eventos de hardware. | 🟠 parcial | usb/midi/nfc |
| 8 | Eventos de processos. | ✅ verificado | saída do shell |
| 9 | Eventos de servidores. | ✅ verificado | onrequest |
| 10 | Eventos de tarefas agendadas. | ❌ ausente |  |
| 11 | Eventos de ciclo de vida. | 🟠 parcial | visibilitychange |

### 8.4 Quil.automation

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Criar fluxos de automação. | ❌ ausente | sem Quil.automation |
| 2 | Integrar eventos e ações. | 🟠 parcial | código do app |
| 3 | Executar sequências de tarefas autorizadas. | 🟠 parcial | código do app |
| 4 | Configurar condições. | 🟠 parcial | condições do agendador |
| 5 | Configurar gatilhos. | 🟠 parcial | agendador e eventos |
| 6 | Integrar scripts Python, JavaScript e Shell. | 🟡 não validado | Termux |
| 7 | Registrar resultados. | 🟠 parcial | logs.add |
| 8 | Permitir cancelamento e revisão dos fluxos. | ❌ ausente |  |

### 8.5 Quil.ipc

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Enviar mensagens. | ✅ verificado |  |
| 2 | Receber mensagens. | ✅ verificado |  |
| 3 | Registrar serviços. | 🟠 parcial | lista quem ouve |
| 4 | Compartilhar dados mediante autorização. | ✅ verificado |  |
| 5 | Criar integrações entre aplicativos .quil. | ✅ verificado |  |
| 6 | Controlar identidade dos participantes. | ✅ verificado |  |
| 7 | Autenticar comunicações. | ✅ verificado |  |
| 8 | Revogar autorizações. | ✅ verificado | teste unitário |
| 9 | Impedir comunicação não autorizada. | ✅ verificado |  |

### 8.6 Quil.widgets

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Avaliar criação de widgets na tela inicial. | ↔ desvio | avaliado: não implementado |
| 2 | Atualizar informações. | ✅ verificado | Quil.widgets.update |
| 3 | Criar ações rápidas. | ✅ verificado | botão do widget abre o app com a ação |
| 4 | Exibir dados de aplicativos. | ✅ verificado | visto na tela inicial |
| 5 | Integrar notificações e atalhos. | 🟠 parcial | notificações e atalho |
| 6 | Utilizar mecanismos nativos do Android quando disponíveis. | ✅ verificado | AppWidget do Android com fixação |

### 8.7 Quil.backup

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Exportar dados de aplicativos. | ✅ verificado |  |
| 2 | Importar backups. | ✅ verificado |  |
| 3 | Criar backups individuais. | ✅ verificado |  |
| 4 | Criar backups gerais do Quil. | ❌ ausente |  |
| 5 | Criptografar backups. | ✅ verificado |  |
| 6 | Verificar integridade. | ✅ verificado |  |
| 7 | Restaurar versões anteriores quando compatíveis. | ✅ verificado | Detalhes > Versões anteriores, código e dados |
| 8 | Excluir credenciais sensíveis por padrão. | ✅ verificado |  |
| 9 | Permitir migração entre dispositivos. | 🟠 parcial | entre aparelhos não testado |

### 9.1 Quil.permissions

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | runtime.python | ↔ desvio | coberto por termux |
| 2 | runtime.node | ↔ desvio | termux |
| 3 | runtime.wasm | ↔ desvio | WASM é parte da web |
| 4 | runtime.install | ↔ desvio | termux + confirmação |
| 5 | process.execute | ↔ desvio | shell.sandbox / termux |
| 6 | process.background | ↔ desvio | background |
| 7 | shell.execute | ↔ desvio | shell.sandbox |
| 8 | terminal.access | ↔ desvio | termux + network.loopback |
| 9 | compiler.execute | ↔ desvio | termux |
| 10 | packages.install | ↔ desvio | termux + confirmação |
| 11 | hardware.bluetooth.scan | ↔ desvio | bluetooth |
| 12 | hardware.bluetooth.connect | ↔ desvio | bluetooth |
| 13 | hardware.usb | ↔ desvio | usb |
| 14 | hardware.serial | ↔ desvio | usb |
| 15 | hardware.nfc | ↔ desvio | nfc |
| 16 | hardware.midi | ↔ desvio | midi |
| 17 | hardware.hid | ❌ ausente | sem HID |
| 18 | network.ssh | ↔ desvio | termux |
| 19 | network.tunnel | ↔ desvio | termux + network.server + confirmação |
| 20 | network.vpn | ✅ verificado | permissão vpn |
| 21 | network.public_server | ↔ desvio | network.server + confirmação (lanOnly:false) |
| 22 | network.discovery | ↔ desvio | network.local / network.server |
| 23 | screen.capture | ↔ desvio | só a própria tela |
| 24 | contacts.read | ✅ verificado |  |
| 25 | contacts.write | ✅ verificado |  |
| 26 | calendar.read | ✅ verificado |  |
| 27 | calendar.write | ✅ verificado |  |
| 28 | location.background | ❌ ausente |  |
| 29 | health.read | ✅ verificado | health.read |
| 30 | health.write | ✅ verificado | health.write |
| 31 | ai.inference | ↔ desvio | sem permissão própria |
| 32 | ai.models.install | ↔ desvio | sem permissão própria |
| 33 | crypto.keys | ↔ desvio | chaves são do próprio app |
| 34 | secrets.access | ↔ desvio | cofre é do próprio app |
| 35 | automation.schedule | ↔ desvio | schedule |
| 36 | ipc.communicate | ↔ desvio | ipc |
| 37 | storage.backup | ↔ desvio | backup só do próprio app |
| 38 | system.install_packages | ❌ ausente | instalar APK não é oferecido |
| 39 | Ser individualizada por aplicativo. | ✅ verificado |  |
| 40 | Ser negada por padrão quando sensível. | ✅ verificado |  |
| 41 | Ser apresentada ao usuário de forma compreensível. | ✅ verificado |  |
| 42 | Permitir autorização permanente. | ✅ verificado |  |
| 43 | Permitir autorização temporária. | ✅ verificado | só desta vez |
| 44 | Permitir solicitar autorização durante o uso. | ✅ verificado |  |
| 45 | Permitir revogação. | ✅ verificado |  |
| 46 | Ser validada no código Kotlin. | ✅ verificado |  |
| 47 | Ser validada novamente no momento da operação. | ✅ verificado |  |
| 48 | Ser documentada na skill. | ✅ verificado |  |

### 9.2 Quil.sandbox

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Identidade individual por aplicativo. | ✅ verificado |  |
| 2 | Diretórios privados individualizados. | ✅ verificado |  |
| 3 | Separação de bancos de dados. | ✅ verificado |  |
| 4 | Separação de credenciais. | ✅ verificado |  |
| 5 | Separação de dependências quando necessário. | 🟠 parcial | pkg é global |
| 6 | Controle de acesso ao sistema de arquivos. | ✅ verificado |  |
| 7 | Controle de acesso à rede. | 🟠 parcial | WebRTC fora da CSP |
| 8 | Controle de acesso ao hardware. | ✅ verificado |  |
| 9 | Isolamento de processos. | 🟠 parcial | só shell e Termux têm processo próprio |
| 10 | Limites de CPU e memória quando tecnicamente aplicáveis. | 🟠 parcial | memória e tempo no WASM isolado; modelos em processo próprio |
| 11 | Limites de armazenamento. | 🟡 não validado | cota de 16 GB não exercitada |
| 12 | Limites de conexões. | ✅ verificado | teste unitário |
| 13 | Limites de tarefas simultâneas. | ✅ verificado |  |
| 14 | Encerramento de operações abusivas. | 🟠 parcial | prazos e limites |
| 15 | Proteção contra acesso aos dados de outros aplicativos. | 🟠 parcial | 28 vetores bloqueados em teste instrumentado; no Termux os apps com permissão compartilham tudo |
| 16 | Proteção contra acesso aos arquivos internos do Quil. | ✅ verificado |  |

### 9.3 Quil.security

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Verificação de integridade dos pacotes. | ✅ verificado |  |
| 2 | Assinatura digital opcional dos pacotes .quil. | ✅ verificado |  |
| 3 | Verificação de hashes. | ✅ verificado |  |
| 4 | Identificação de origem e desenvolvedor. | ✅ verificado |  |
| 5 | Validação de manifestos. | ✅ verificado |  |
| 6 | Proteção contra Path Traversal. | ✅ verificado |  |
| 7 | Proteção contra Zip Slip. | ✅ verificado |  |
| 8 | Proteção contra bombas de descompressão. | ✅ verificado |  |
| 9 | Proteção contra DNS Rebinding. | ✅ verificado |  |
| 10 | Proteção contra acesso indevido à rede local. | ✅ verificado |  |
| 11 | Proteção contra SSRF. | ✅ verificado |  |
| 12 | Proteção contra escalonamento de privilégios. | ✅ verificado |  |
| 13 | Controle de carregamento de código externo. | 🟠 parcial | CSP; no Termux o app baixa o que quiser |
| 14 | Controle de dependências maliciosas. | 🟠 parcial | confirmação e repositórios |
| 15 | Controle de exposição de servidores. | ✅ verificado |  |
| 16 | Validação de parâmetros em todas as APIs nativas. | 🟠 parcial | por método; sem fuzzing |
| 17 | Revisão das limitações de isolamento de rede do WebView, incluindo WebRTC. | 🟠 parcial | documentado; WebRTC não bloqueado |
| 18 | Revogação efetiva de permissões e recursos já abertos. | ✅ verificado |  |

### 9.4 Quil.logs

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Logs individualizados por aplicativo. | ✅ verificado |  |
| 2 | Logs de execução. | ✅ verificado |  |
| 3 | Logs de processos. | ✅ verificado |  |
| 4 | Logs de rede. | 🟠 parcial | conexões, servidores, downloads; cada pedido HTTP não |
| 5 | Logs de erros. | ✅ verificado |  |
| 6 | Logs de servidores. | ✅ verificado |  |
| 7 | Logs de permissões. | ✅ verificado |  |
| 8 | Logs de tarefas. | ✅ verificado |  |
| 9 | Exportação de diagnósticos. | ✅ verificado |  |
| 10 | Limitação de tamanho. | ✅ verificado |  |
| 11 | Rotação de logs. | ✅ verificado |  |
| 12 | Ocultação de credenciais e informações sensíveis. | ✅ verificado |  |

### 9.5 Quil.resources

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Consultar recursos disponíveis. | ✅ verificado | device.resources |
| 2 | Monitorar consumo de memória. | ✅ verificado |  |
| 3 | Monitorar armazenamento. | ✅ verificado |  |
| 4 | Monitorar processos. | ❌ ausente |  |
| 5 | Monitorar conexões. | 🟠 parcial | teto fixo |
| 6 | Monitorar tarefas. | 🟠 parcial | scheduler.list |
| 7 | Definir cotas. | 🟠 parcial | cotas fixas |
| 8 | Gerenciar cache. | ❌ ausente |  |
| 9 | Liberar recursos não utilizados. | ✅ verificado |  |
| 10 | Detectar condições de pouca memória. | 🟡 não validado | evento memory |
| 11 | Adaptar operações ao dispositivo. | 🟠 parcial | o app decide |

### 10 EXPANSÃO DO FORMATO .QUIL

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Arquivos HTML. | ✅ verificado |  |
| 2 | Arquivos CSS. | ✅ verificado |  |
| 3 | Arquivos JavaScript. | ✅ verificado |  |
| 4 | Arquivos TypeScript. | ✅ verificado | Quil.ts transpila |
| 5 | Arquivos WebAssembly. | ✅ verificado |  |
| 6 | Scripts Python. | 🟠 parcial | Python por Pyodide (texto lido do pacote) ou Termux |
| 7 | Scripts Shell. | 🟠 parcial | idem |
| 8 | Código-fonte de outras linguagens suportadas. | 🟠 parcial | idem |
| 9 | Bancos de dados. | 🟠 parcial | o app não abre um .db do pacote direto |
| 10 | Modelos de inteligência artificial. | 🟠 parcial | ONNX copiado para a pasta privada; até 512 MB por arquivo |
| 11 | Arquivos de mídia. | ✅ verificado |  |
| 12 | Documentos. | ✅ verificado |  |
| 13 | Dependências. | ✅ verificado | campo dependencies com SHA-256 (testado) |
| 14 | Configurações. | ✅ verificado |  |
| 15 | Arquivos de tradução. | ✅ verificado |  |
| 16 | Testes. | 🟠 parcial | não executa |
| 17 | Recursos gráficos. | ✅ verificado |  |
| 18 | Manifestos de serviços. | ❌ ausente |  |
| 19 | Manifestos de tarefas. | ❌ ausente |  |
| 20 | Arquivos de assinatura e integridade. | ✅ verificado |  |
| 21 | Versão do aplicativo. | ✅ verificado |  |
| 22 | Versão mínima do SDK Quil. | ✅ verificado |  |
| 23 | Permissões necessárias. | ✅ verificado |  |
| 24 | Runtimes necessários. | ✅ verificado | runtimes embutidos liberados e versão exigida |
| 25 | Dependências necessárias. | ✅ verificado | dependencies verificadas e listadas em Detalhes |
| 26 | Arquiteturas suportadas. | ✅ verificado |  |
| 27 | Requisitos de hardware. | ✅ verificado |  |
| 28 | Requisitos mínimos de memória. | ✅ verificado | aviso |
| 29 | Requisitos mínimos de armazenamento. | ✅ verificado | aviso |
| 30 | Serviços em segundo plano. | ❌ ausente |  |
| 31 | Tarefas agendadas. | ❌ ausente |  |
| 32 | Configurações de servidores. | ❌ ausente |  |
| 33 | Configurações de isolamento. | ❌ ausente |  |
| 34 | Limites de recursos. | ❌ ausente |  |
| 35 | Recursos opcionais. | ✅ verificado |  |
| 36 | Estratégias alternativas de execução. | ❌ ausente | sem campo; a skill exige plano B |
| 37 | Informações do desenvolvedor. | ✅ verificado |  |
| 38 | Informações de integridade. | ✅ verificado |  |

### 11 ARQUITETURA TÉCNICA RECOMENDADA

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Android Studio. | ✅ verificado |  |
| 2 | Kotlin. | ✅ verificado |  |
| 3 | Jetpack Compose. | ✅ verificado |  |
| 4 | Android WebView. | ✅ verificado |  |
| 5 | SDK JavaScript window.Quil. | ✅ verificado |  |
| 6 | QuilBridge. | ✅ verificado |  |
| 7 | BridgeMethods. | ✅ verificado |  |
| 8 | PermissionGate. | ✅ verificado |  |
| 9 | VirtualHost. | ✅ verificado |  |
| 10 | Sistema de importação HTML e .quil. | ✅ verificado |  |
| 11 | Android NDK. | ↔ desvio | sem NDK |
| 12 | JNI. | ↔ desvio | sem JNI |
| 13 | C e C++ quando necessário. | ↔ desvio | sem C/C++ |
| 14 | Serviços Android especializados. | ✅ verificado |  |
| 15 | Comunicação IPC e Binder. | ✅ verificado | serviço isolado |
| 16 | Runtimes WebAssembly. | ↔ desvio | WASM do WebView |
| 17 | Runtimes de linguagens de programação. | ↔ desvio | Termux externo |
| 18 | Gerenciador de processos. | 🟠 parcial | shell e Termux |
| 19 | Gerenciador de dependências. | 🟠 parcial | pkg/pip/npm |
| 20 | Gerenciador de modelos de IA. | 🟠 parcial | Quil.models: listar, carregar, executar, fechar |
| 21 | Gerenciador de recursos. | 🟠 parcial | limites e recursos |
| 22 | Gerenciador de permissões. | ✅ verificado |  |
| 23 | Gerenciador de ambientes de execução. | 🟠 parcial | venv/pasta por app |
| 24 | Serviços de hardware. | 🟡 não validado |  |
| 25 | Serviços de rede. | ✅ verificado |  |
| 26 | Sistema de auditoria. | ✅ verificado |  |

### 12 LIMITAÇÕES REAIS DO ANDROID

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | minSdk: 29. | ✅ verificado |  |
| 2 | targetSdk: 36. | ✅ verificado |  |
| 3 | compileSdk: 36. | ✅ verificado |  |
| 4 | Bibliotecas nativas distribuídas no APK. | ↔ desvio | sem runtimes nativos no APK |
| 5 | Interpretadores incorporados. | ↔ desvio |  |
| 6 | Android NDK e JNI. | ↔ desvio |  |
| 7 | Runtimes WebAssembly. | ✅ verificado |  |
| 8 | Execução de linguagens interpretadas. | ✅ verificado | Termux 0.118.3 no emulador (diagnóstico 19/19) |
| 9 | Componentes nativos assinados. | ↔ desvio |  |
| 10 | Serviços isolados. | ✅ verificado |  |
| 11 | Aplicativos complementares quando necessários. | ✅ verificado | Termux |
| 12 | Estratégias utilizadas pela versão moderna do Termux. | ✅ verificado | RUN_COMMAND |
| 13 | Compatibilidade com ARM64 e outras ABIs selecionadas. | 🟠 parcial | ver 'APK' na evidência |
| 14 | Compatibilidade com páginas de memória de 16 KB. | 🟠 parcial | 28 bibliotecas de 64 bits alinhadas (verificação estática); sem aparelho de 16 KB |
| 15 | Restrições de carregamento dinâmico de código. | ✅ verificado |  |
| 16 | Políticas de distribuição da Google Play. | 🟠 parcial | instalação direta; políticas da Play não analisadas |

### 13 ATUALIZAÇÃO DA QUIL APP BUILDER SKILL

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Como criar aplicativos HTML. | ✅ verificado | documentado |
| 2 | Como criar pacotes .quil. | ✅ verificado | documentado |
| 3 | Como utilizar os módulos do SDK. | ✅ verificado | documentado |
| 4 | Como declarar permissões. | ✅ verificado | documentado |
| 5 | Como declarar dependências. | ✅ verificado | documentado |
| 6 | Como selecionar runtimes. | ✅ verificado | documentado |
| 7 | Como criar interfaces profissionais. | ✅ verificado | documentado |
| 8 | Como utilizar recursos nativos. | ✅ verificado | documentado |
| 9 | Como criar backends locais. | ✅ verificado | documentado |
| 10 | Como criar bancos de dados. | ✅ verificado | documentado |
| 11 | Como criar aplicações offline. | ✅ verificado | documentado |
| 12 | Como criar aplicações conectadas. | ✅ verificado | documentado |
| 13 | Como integrar inteligência artificial. | ✅ verificado | documentado |
| 14 | Como integrar hardware. | ✅ verificado | documentado |
| 15 | Como lidar com falhas. | ✅ verificado | documentado |
| 16 | Como lidar com permissões negadas. | ✅ verificado | documentado |
| 17 | Como detectar recursos indisponíveis. | ✅ verificado | documentado |
| 18 | Como validar os aplicativos antes da entrega. | ✅ verificado | documentado |
| 19 | Como criar aplicativos responsivos. | ✅ verificado | documentado |
| 20 | Como otimizar memória e processamento. | ✅ verificado | documentado |
| 21 | Como proteger dados do usuário. | ✅ verificado | documentado |
| 22 | Como evitar APIs inexistentes. | ✅ verificado | documentado |
| 23 | Como criar estratégias alternativas de funcionamento. | ✅ verificado | documentado |
| 24 | Nome. | ✅ verificado |  |
| 25 | Finalidade. | 🟠 parcial | nem todos com texto |
| 26 | Parâmetros. | ✅ verificado |  |
| 27 | Tipos. | ✅ verificado |  |
| 28 | Retorno. | ✅ verificado |  |
| 29 | Eventos. | 🟠 parcial | nos guias |
| 30 | Permissões. | 🟠 parcial | parte |
| 31 | Limitações. | 🟠 parcial | parte |
| 32 | Erros possíveis. | 🟠 parcial | lista geral |
| 33 | Exemplos funcionais. | 🟠 parcial | por módulo, não por método |
| 34 | Versão mínima do SDK. | ✅ verificado | † = desde 2.0 |
| 35 | Compatibilidade com versões do Android. | 🟠 parcial | Android 10+ geral |
| 36 | Recursos implementados e testados. | ✅ verificado |  |
| 37 | Recursos implementados, mas ainda não validados em aparelhos. | ✅ verificado |  |
| 38 | Recursos experimentais. | 🟠 parcial | sem categoria 'experimental' |
| 39 | Recursos condicionados ao hardware. | ✅ verificado |  |
| 40 | Recursos condicionados às permissões. | ✅ verificado |  |
| 41 | Recursos ainda não implementados. | ✅ verificado |  |
| 42 | Recursos tecnicamente indisponíveis. | ✅ verificado |  |

### 14 PADRONIZAÇÃO DO SDK JAVASCRIPT

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Nomenclatura. | ✅ verificado |  |
| 2 | Parâmetros. | ✅ verificado |  |
| 3 | Retornos. | ✅ verificado |  |
| 4 | Promises. | ✅ verificado |  |
| 5 | Eventos. | ✅ verificado |  |
| 6 | Operações assíncronas. | ✅ verificado |  |
| 7 | Cancelamento. | 🟠 parcial | Termux e OCR não cancelam |
| 8 | Timeout. | 🟠 parcial | nem todas |
| 9 | Progresso. | 🟠 parcial | download, IA, shell |
| 10 | Tratamento de erros. | ✅ verificado |  |
| 11 | Gerenciamento de recursos. | ✅ verificado |  |
| 12 | Identificadores de operações. | ✅ verificado |  |
| 13 | Verificação de permissões. | ✅ verificado |  |
| 14 | Verificação de disponibilidade. | ✅ verificado |  |
| 15 | Versionamento. | ✅ verificado |  |
| 16 | Versão do SDK. | ✅ verificado |  |
| 17 | Métodos disponíveis. | ✅ verificado |  |
| 18 | Módulos disponíveis. | ✅ verificado |  |
| 19 | Runtimes instalados. | 🟠 parcial | linux.which/python.version |
| 20 | Permissões concedidas. | ✅ verificado |  |
| 21 | Capacidades do dispositivo. | ✅ verificado |  |
| 22 | Funcionalidades experimentais. | 🟠 parcial | sem marcação própria |
| 23 | Limitações conhecidas. | ✅ verificado |  |

### 15 TESTES, AUDITORIA E VALIDAÇÃO

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Testes unitários. | ✅ verificado |  |
| 2 | Testes de integração. | ✅ verificado | diagnósticos no emulador e testes instrumentados |
| 3 | Testes instrumentados. | ✅ verificado | androidTest: isolamento, revogação, WASI, benchmarks |
| 4 | Testes de permissões. | ✅ verificado |  |
| 5 | Testes de isolamento. | ✅ verificado |  |
| 6 | Testes de segurança. | ✅ verificado |  |
| 7 | Testes de desempenho. | ✅ verificado | BenchmarkTest |
| 8 | Testes de consumo de memória. | ✅ verificado | PSS do Quil e do renderizador |
| 9 | Testes de consumo de bateria. | ❌ ausente |  |
| 10 | Testes de cancelamento. | ✅ verificado | shell e download |
| 11 | Testes de concorrência. | 🟠 parcial | downloads e servidores simultâneos |
| 12 | Testes de compatibilidade. | ✅ verificado |  |
| 13 | Testes de regressão. | ✅ verificado |  |
| 14 | Aplicativos de demonstração. | ✅ verificado |  |
| 15 | Documentação atualizada. | ✅ verificado |  |
| 16 | Permissão concedida. | ✅ verificado |  |
| 17 | Permissão negada. | ✅ verificado |  |
| 18 | Permissão revogada durante a execução. | ✅ verificado |  |
| 19 | Recurso de hardware indisponível. | 🟠 parcial | Termux ausente; hardware só listado |
| 20 | Runtime não instalado. | ✅ verificado |  |
| 21 | Dependência incompatível. | ✅ verificado | pacote adulterado recusado; versão de runtime incompatível bloqueia |
| 22 | Falta de internet. | ❌ ausente |  |
| 23 | Falta de armazenamento. | ❌ ausente |  |
| 24 | Memória insuficiente. | ✅ verificado | memory_limit no processo isolado |
| 25 | Processo interrompido pelo Android. | ✅ verificado | widget e script agendado com o processo encerrado |
| 26 | Aplicativo fechado inesperadamente. | ❌ ausente |  |
| 27 | Reinicialização do dispositivo. | ✅ verificado | emulador |
| 28 | Múltiplos aplicativos executando simultaneamente. | ✅ verificado | IPC |
| 29 | Tentativa de acesso aos dados de outro aplicativo. | ✅ verificado | IsolationTest: dois apps abertos ao mesmo tempo |
| 30 | Pacotes maliciosos ou corrompidos. | ✅ verificado |  |
| 31 | Atualização de aplicativos existentes. | ✅ verificado |  |
| 32 | Compatibilidade com aplicativos criados para a V2. | ✅ verificado |  |
| 33 | Código Kotlin. | ✅ verificado | sdk-check |
| 34 | SDK JavaScript. | ✅ verificado | dts-check |
| 35 | Manifesto Android. | 🟠 parcial | indireta |
| 36 | Permissões Quil. | ✅ verificado | SkillTest |
| 37 | Esquema quil.json. | 🟠 parcial | sem cruzar o schema |
| 38 | Skill. | ✅ verificado |  |
| 39 | Documentação. | 🟠 parcial | parcial |
| 40 | Exemplos. | ✅ verificado | validate.mjs |

### 17 REQUISITOS OBRIGATÓRIOS DO PROJETO

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Preservar todas as funcionalidades existentes que sejam seguras e tecnicamente compatíveis. | ✅ verificado | 61 métodos e 54 funções da V2 presentes |
| 2 | Preservar compatibilidade com aplicativos antigos. | ✅ verificado |  |
| 3 | Não substituir funcionalidades existentes por simulações. | ✅ verificado |  |
| 4 | Não criar APIs fictícias. | ✅ verificado | validador |
| 5 | Não apresentar funções incompletas como implementadas. | ✅ verificado | estado por módulo |
| 6 | Não ignorar erros de compilação. | ✅ verificado |  |
| 7 | Não ignorar erros de execução. | ✅ verificado |  |
| 8 | Não desabilitar mecanismos de segurança para facilitar testes. | ✅ verificado |  |
| 9 | Não conceder permissões automaticamente. | ✅ verificado |  |
| 10 | Não exigir root como requisito principal. | ✅ verificado |  |
| 11 | Não permitir que aplicativos importados tenham acesso irrestrito aos privilégios do Quil. | ✅ verificado |  |
| 12 | Não executar códigos nativos não confiáveis sem isolamento. | 🟠 parcial | Termux é compartilhado entre apps |
| 13 | Não instalar dependências sem validação. | 🟠 parcial | confirmação; sem análise de segurança |
| 14 | Não expor servidores publicamente sem autorização. | ✅ verificado | confirmação |
| 15 | Não adicionar funcionalidades incompatíveis sem documentar suas limitações. | ✅ verificado |  |
| 16 | Utilizar bibliotecas confiáveis e mantidas. | ✅ verificado |  |
| 17 | Respeitar licenças de software de terceiros. | 🟠 parcial | inventário feito; tela de licenças não |
| 18 | Manter inventário de dependências. | ✅ verificado | docs/DEPENDENCIAS.md |
| 19 | Utilizar código modular e sustentável. | ✅ verificado |  |
| 20 | Priorizar desempenho, segurança e estabilidade. | 🟠 parcial | medido (docs/BENCHMARKS.md); sem metas definidas |
| 21 | Garantir tratamento adequado de falhas. | ✅ verificado |  |
| 22 | Utilizar operações assíncronas quando necessário. | ✅ verificado |  |
| 23 | Evitar bloqueio da thread principal. | 🟠 parcial | StrictMode não rodado |
| 24 | Evitar vazamentos de memória. | 🟠 parcial | não medido |
| 25 | Evitar processos órfãos. | 🟠 parcial | Termux fora do alcance |
| 26 | Garantir liberação dos recursos utilizados. | ✅ verificado |  |
| 27 | Atualizar a skill após cada mudança do SDK. | ✅ verificado |  |
| 28 | Validar todas as funcionalidades antes de declarar conclusão. | ❌ ausente | NÃO cumprido: há itens sem validação |

### 18 RESULTADO FINAL ESPERADO

| # | Item | Estado | Observação |
|--:|---|---|---|
| 1 | Aplicativos comerciais. | 🟡 não validado |  |
| 2 | Sistemas empresariais. | 🟡 não validado |  |
| 3 | CRM. | ✅ verificado | CRM de exemplo: 26/26 |
| 4 | ERP. | 🟡 não validado |  |
| 5 | PDV. | 🟡 não validado |  |
| 6 | Sistemas financeiros. | 🟡 não validado |  |
| 7 | Sistemas de estoque. | 🟡 não validado |  |
| 8 | Ferramentas de produtividade. | ✅ verificado | cofre de notas |
| 9 | IDEs. | 🟡 não validado | Termux |
| 10 | Editores de código. | 🟡 não validado |  |
| 11 | Terminais. | 🟡 não validado | Termux |
| 12 | Ferramentas de desenvolvimento. | 🟡 não validado | Termux |
| 13 | Ambientes de programação. | 🟡 não validado | Termux |
| 14 | Servidores locais. | ✅ verificado |  |
| 15 | Backends. | ✅ verificado |  |
| 16 | APIs REST. | ✅ verificado |  |
| 17 | Sistemas de automação. | 🟠 parcial | agendador e eventos |
| 18 | Aplicativos IoT. | 🟠 parcial | MQTT/TCP verificados; hardware não |
| 19 | Sistemas de integração com Arduino e ESP32. | 🟡 não validado |  |
| 20 | Aplicativos de comunicação serial. | 🟡 não validado |  |
| 21 | Aplicativos Bluetooth. | 🟡 não validado |  |
| 22 | Aplicativos USB. | 🟡 não validado |  |
| 23 | Ferramentas científicas. | 🟡 não validado |  |
| 24 | Ferramentas matemáticas. | 🟡 não validado |  |
| 25 | Sistemas de análise de dados. | 🟡 não validado |  |
| 26 | Aplicativos de inteligência artificial. | 🟠 parcial | API ou modelo na página |
| 27 | Assistentes locais. | 🟠 parcial | idem |
| 28 | Sistemas RAG. | 🟠 parcial | vetores + embeddings externos |
| 29 | Editores de imagens. | 🟡 não validado |  |
| 30 | Editores de áudio. | 🟠 parcial | web/FFmpeg |
| 31 | Editores de vídeo. | 🟠 parcial | web/FFmpeg |
| 32 | Ferramentas de processamento multimídia. | 🟠 parcial | web/FFmpeg |
| 33 | Aplicativos de realidade aumentada. | 🟡 não validado | medição em RA não validada |
| 34 | Jogos 2D e 3D. | 🟡 não validado |  |
| 35 | Aplicativos educacionais. | 🟡 não validado |  |
| 36 | Ferramentas de administração de servidores. | 🟡 não validado |  |
| 37 | Aplicativos de diagnóstico de redes autorizadas. | 🟠 parcial | sem ping nativo |
| 38 | Sistemas de monitoramento. | 🟡 não validado |  |
| 39 | Aplicativos offline. | ✅ verificado |  |
| 40 | Aplicativos conectados à internet. | ✅ verificado |  |
| 41 | Aplicativos híbridos. | ✅ verificado |  |
