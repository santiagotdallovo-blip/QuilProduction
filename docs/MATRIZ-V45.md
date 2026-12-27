# Matriz de requisitos da especificação V4.5 — estado real na 4.5.1 (candidata a release)

**4.5.1 (30/11/2026, candidata a release da V4.5; falta aparelho físico ARM):** pacotes reais no Termux interno (pkg,
pip, npm, git, clang) e duas correções do Termux interno (linker com atalhos duplicados; variáveis do proot vazando),
`Quil.customization` (tema do sistema, CSS, gestos), `Quil.lockscreen.lock` (administrador só para bloquear), prévia do
papel de parede corrigida, testes com toques reais na interface do Android (diálogo de launcher, bloco rápido, configuração
de widget, mídia de outro app), exemplo de tela inicial 2.0.

| Seção | 4.5.0 | 4.5.1 |
|---|---|---|
| 05 Termux: pacotes pela internet | não testado | I `TermuxPackagesTest`: python, pip (venv do app), git (clone https), nodejs + npm, clang |
| 23 Personalização | NÃO IMPLEMENTADO (gestos e temas) | I `CustomizationTest`: tema do sistema, CSS, modo escuro ao vivo, gestos com toques reais |
| 23 Tela de bloqueio | aparecer sobre o bloqueio | + bloquear a tela de verdade (I `CustomizationTest`); substituir a tela segura continua BLOQUEADO |
| 23 Launchers / blocos / widgets / papel de parede | diálogo, toque, configuração e prévia não exercitados | I `SystemScreensTest` (toques reais na interface do Android) |
| 13 Exemplos | — | I `ExamplesTest`: os 7 exemplos da V4 abrem sem erro |

**4.5.0 (30/11/2026, checkpoint, não é a release final):** Termux interno sem o app Termux, Processos e Execução,
Central de permissões e acessos especiais, central de controle, notificações de outros apps, uso dos apps, telas
iniciais com recuperação, widgets de outros apps, papel de parede com recorte/prévia/animado, `Quil.display` e
controles, Android TV. Estado por requisito da ordem V4.5/V5.0 em [`controle/IMPLEMENTATION-MATRIX.json`](../controle/IMPLEMENTATION-MATRIX.json);
testes em [`controle/TEST-EVIDENCE.md`](../controle/TEST-EVIDENCE.md). As linhas abaixo continuam valendo, com estas mudanças:

| Seção | 4.4.0 | 4.5.0 |
|---|---|---|
| 05 Sem Termux: pacotes e programas do Termux | Linux interno (Alpine emulado) | **Termux interno** nativo (bootstrap oficial + proot): I `TermuxInternalTest` (Android 17 x86_64 e Android TV 16), `TermuxInternalNativeTest` (também Android 8 x86, com falhas intermitentes do proot); ARM não executável no emulador |
| 23 Tela inicial | um launcher | gerenciador (histórico, lista do Quil, recuperação): I `LauncherTest` 4/4 |
| 23 Widgets de outros apps | NÃO IMPLEMENTADO | I `AppWidgetsTest` |
| 23 Papel de parede | estático | recorte, prévia e animado: I `WallpaperLiveTest` |
| 23 Central de controle | BLOQUEADO (Android) | continua BLOQUEADO substituir a do sistema; central DENTRO do app: I `ControlCenterTest` |
| 51/53 Permissões e central de gerenciamento | por app | Central de permissões em duas camadas, Processos e Execução, Telas iniciais (capturas 01–03, 08–09) |
| 54 Experiência dos apps | tela cheia e orientação | `Quil.display`, controles, TV: I `DisplayTest` (Android 17 e TV) |

Atualizada em 29/11/2026 (4.4.0). 4.2.0: Fase 1 (fundação, Android 8, 4 arquiteturas). 4.3.0: CPython nativo isolado,
diagnóstico do ONNX em ARM64, barreiras de WebRTC medidas. 4.4.0: **Central Feedback e Erros** (Fase 7), **Node.js
nativo**, **SSH/SFTP, link público e Python/Node agendados nativos** (nenhum recurso exige mais o Termux) e **tela
inicial, papel de parede, tela de bloqueio e blocos rápidos**.
**As fases 2 a 9 não estão concluídas.** Não há percentual de conclusão: cada linha tem um estado e a evidência.

## Próximo trabalho, em ordem (item 13 da ordem de continuidade)

1. **Backup integral `.quilbackup`** (Fase 6) — sem bloqueio externo: reaproveitar `ChunkedAead`, `SafeRestore`,
   `VersionStore`; incluir o disco do Linux (OPFS), a central Feedback e Erros e o armazenamento do WebView recuperável.
2. **Depurador profissional** (item 48) — inspeção de chamadas do SDK, rede e armazenamento sobre o `DebugRecorder`.
3. **Validar o que só compilou** — abrir pela interface: tela da central, formulário de feedback, `.quilrepair` salvo
   pelo seletor, toque num bloco rápido na cortina, a escolha do launcher no diálogo do Android; Node nas bibliotecas
   ARM64 (tradutor do emulador); provedores pinggy, serveo, `ssh` próprio e `cloudflare`.
4. **OAuth/Google Drive (Órbita Drive)** (Fase 5) — bloqueado por você: client ID OAuth do Google (tipo Android,
   pacote `com.santiovox.quilproduction`, SHA-1 33:E6:19:0E:48:7D:8C:5B:91:0B:89:61:9F:28:EB:A0:F9:96:3D:EE e o SHA-1
   da chave de assinatura da Play, se usar a Play).
5. **Vulkan Compute** (Fase 3) — sem bloqueio externo (o NDK tem os cabeçalhos); QNN/Hexagon exige o SDK da Qualcomm
   (licença e download a autorizar) e um aparelho Snapdragon.
6. **Tamanho do APK** — o Node trouxe ~60 MB comprimidos (ICU completo de 32 MB por arquitetura): avaliar ICU
   reduzido (`small-icu`) ou baixar o Node sob demanda.
7. **Validação real** — Android 8 (imagem de sistema API 26, ~1 GB, a autorizar) e um celular ARM64 físico
   (`exemplos/v4/diagnostico-aparelho.html`).

**Como ler o estado** (item 67): IMPLEMENTADO E VALIDADO = há teste automatizado desta versão exercitando o
comportamento no emulador Android 17 x86_64 (não vale para aparelho físico nem para outras versões do Android);
IMPLEMENTADO E TESTADO PARCIALMENTE = existe no código, com parte exercitada agora ou em versões anteriores;
IMPLEMENTADO SEM TESTE FÍSICO = existe, nunca exercitado com o hardware; PARCIAL = só uma parte do requisito existe;
BLOQUEADO = depende de algo que só você pode dar (autorização, credencial, aparelho) ou que o Android não oferece;
NÃO IMPLEMENTADO = não há código.

**Evidências citadas**
- `U`: testes de unidade (`gradlew testDebugUnitTest`), nesta versão: 187 testes, 0 falhas.
- `I`: testes no aparelho, `app/src/androidTest` (emulador `Quil_Limpo`, Android 17, x86_64, WebView 145). 4.4.0: 57 testes, 0 falhas em x86_64 (+ IA isolada 6/6 com o modelo de teste); com as bibliotecas ARM64 no tradutor: Node nativo 7/7 e agendados 2/2. 4.3.0: 38/38. 4.2.0: 31/31.
- `M`: verificado à mão no release 4.4.0 pela interface, com capturas em `entrega/teste/capturas-4.4.0` (central, formulário nativo, aviso "Contar" no app, captura anexada, `.quilrepair` salvo).
- `L`: lint, nesta versão: 0 erros, 107 avisos.
- `ANT`: exercitado em versão anterior ([AUDITORIA-V3.md](AUDITORIA-V3.md), [AUDITORIA-V4.md](AUDITORIA-V4.md));
  **não repetido agora** a menos que apareça também `I` ou `U`.

Caminhos abreviados: `rt/` = `app/src/main/java/com/santiovox/quilproduction/runtime/`.

## Fase 1 — o que mudou nesta versão

| Requisito | Estado | Onde | Evidência | Limites e próximo passo |
|---|---|---|---|---|
| 03 `minSdkVersion = 26` | IMPLEMENTADO E TESTADO PARCIALMENTE | `app/build.gradle.kts`; ajustes em `rt/LegacyStorage.kt`, `MediaModule`, `AuthModule`, `ScreenRecordService`, `HardwareModule`, `SystemModule`, `FileSession`, `QuilPermission` | L: 0 erros de `NewApi`; manifesto mesclado sem `tools:overrideLibrary` | **Nunca rodou em Android 8 a 16.** Falta imagem de sistema API 26 (download não autorizado) ou aparelho |
| 03 Um APK universal com 4 arquiteturas | IMPLEMENTADO E TESTADO PARCIALMENTE | `abiFilters`; `cpp/CMakeLists.txt`; correção em `native/llama.cpp` (ver `ORIGEM.txt`) | release conferido (4.2.0 e 4.3.0); ARM64 executado no tradutor: banco cifrado, OCR, shell, LLM, GPU e Python passaram; ONNX recusa com `unsupported` sob tradutor | armeabi-v7a e x86 nunca executaram (o emulador não aceita) |
| 03 Páginas de 4 KB e 16 KB | IMPLEMENTADO E TESTADO PARCIALMENTE | bibliotecas nativas comprimidas no APK e extraídas na instalação (`useLegacyPackaging`) | `llvm-readelf`: todas as bibliotecas de `arm64-v8a` (27) e `x86_64` (25) com segmentos LOAD em 16 KB (as de 32 bits não precisam) | não testado num aparelho ou emulador com páginas de 16 KB |
| 03 Recursos opcionais não bloqueiam instalação | IMPLEMENTADO E TESTADO PARCIALMENTE | `AndroidManifest.xml` (`uses-feature required="false"`) | inspeção estática | testar em aparelho sem NFC/Play Services |
| 03 Bibliotecas carregadas só quando usadas | IMPLEMENTADO E TESTADO PARCIALMENTE | `SqlEngine.load`, `LlmSandbox` (`System.loadLibrary` tardio), `QuilApp.container` preguiçoso | inspeção estática | sem medição de memória na abertura |
| 03 Assinatura e atualização preservadas | IMPLEMENTADO E TESTADO PARCIALMENTE | assinatura de release existente | release 4.2.0 instalado por cima do 4.1.0 no emulador: `localStorage`, arquivo e banco preservados ([captura](../entrega/teste/capturas-4.2.0/atualizacao-depois-4.2.0.png)); mesmo certificado | — |
| 50 Processo isolado exclusivo no Android 8/9 | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/IsolatedBinding.kt` (`SlotPool`, serviços `*Slot*`) | U `IsolationSlotsTest`; I `IsolatedSlotsTest.concurrentSessions...` (caminho **forçado** no Android 17) | testar num Android 8/9 real; limite de 4/2/2/2 sessões |
| 50 Comando de um app ilegível para outro | IMPLEMENTADO E VALIDADO | `rt/ShellSandbox.kt` (`ShellProtocol.RUNNER`, `COMMAND_VAR`), `ShellModule` | I `anotherAppCannotReadTheCommandText` e `...OnAndroid8Path` | argumentos de programas externos continuam visíveis (limite do Android) — [V45-LIMITES-MEDIDOS.md](V45-LIMITES-MEDIDOS.md) |
| 49 Token do Git fora do texto puro | IMPLEMENTADO E VALIDADO (Linux interno) | `assets/sdk/10-compute.js` (`GIT_HELPER`, `removeCredentials`), cofre `rt/SecretVault.kt` | I `GitCredentialsTest` | no Termux não testado; `git` chamado direto por `Quil.linux.exec` não recebe o token |
| 52 WebRTC dentro da política de rede | BLOQUEADO | — | 4 barreiras medidas, todas furadas: CSP `webrtc 'block'`, script, `setBlockNetworkLoads`, proxy forçado ([detalhes](V45-LIMITES-MEDIDOS.md)) | sem controle no WebView; rede é por UID e as páginas usam o UID do Quil; avisos na permissão e na importação |
| 64 Contradições na skill e no catálogo | PARCIAL | `rt/ModuleCatalog.kt`, `skill/quil-app-builder/references` | U `SkillTest`; `sdk-check`, `dts-check`, `build-skill --check` | corrigidas as achadas nesta fase; não houve releitura completa da skill |

## Fases 2 a 9 — por seção

### Fundação, compatibilidade e execução (01–10)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 02 App de um único arquivo gerado por IA | IMPLEMENTADO E TESTADO PARCIALMENTE | importador (`.html`/`.quil`), SDK, skill | U, I | formato ainda sem notas de IA, dependências e testes declarados |
| 04 Quil Compatibility Engine | PARCIAL | `manifest/Compatibility.kt` (requires: Android, ABIs, recursos, memória, `minQuil`), `Quil.capabilities()` | U `V3FoundationTest` | perfis, níveis por app, motor de alternativas |
| 05 Sem Termux: Bash, Shell, Git, pacotes, terminal | IMPLEMENTADO E TESTADO PARCIALMENTE | Linux interno (`rt/LinuxModule.kt`, `assets/linux`), `Quil.shell` | I `LinuxTest`, `IndependenceTest`, `GitCredentialsTest`; ANT | emulado e lento |
| 05 Sem Termux: Python, Node, compiladores, FFmpeg | IMPLEMENTADO E TESTADO PARCIALMENTE | Python e Node **nativos** isolados (4.3/4.4); pacotes `apk` na máquina virtual; Pyodide na página | I `PythonNativeTest`, `NodeNativeTest`, `BenchmarkTest`; ANT (C/C++) | FFmpeg e compiladores só no Linux emulado; Rust e Go não testados; pip/npm pela internet não testados |
| 05 Sem Termux: SSH e SFTP | IMPLEMENTADO E VALIDADO (cliente nativo) | `rt/SshModule.kt` (JSch 0.2.25: exec, SFTP, `-L`, chave no cofre não exportável, chave do servidor guardada por app e conferida), `rt/Ed25519Verify.kt` (o Android não traz EdDSA para o JSch — medido —: verificação própria, vetores da RFC 8032); servidor SSH da VM agora com SFTP (`internal-sftp`) | I `SshNativeTest.execSftpKeys...` contra o OpenSSH 10.3 do Linux interno; U `Ed25519Test` | cliente openssh do Linux (engine linux) e servidor externo real não testados |
| 05 Sem Termux: túnel público | IMPLEMENTADO E TESTADO PARCIALMENTE | `tunnel.ssh.start` (SSH reverso nativo: localhost.run, pinggy, serveo, servidor próprio); `provider: 'cloudflare'` baixa o cloudflared 2026.11.2 para o Linux interno com SHA-256 fixo; só portas do próprio app (`not_owner`); confirmação a cada vez | I `SshNativeTest.publicLink...` (localhost.run pela internet: o pedido chegou ao servidor do app e a resposta voltou) | pinggy, serveo, servidor próprio e cloudflare **não testados** |
| 05 Segundo plano | IMPLEMENTADO E TESTADO PARCIALMENTE | `keepAlive(..., afterClose)`, `RetainedSessions`, `Quil.scheduler` (JS isolado e, desde a 4.4.0, Python/Node nativos: `rt/NativeJobs.kt`) | I `IndependenceTest`, `ScheduledNativeTest` (2: com a tela fechada; falha vai para a central) | sem garantia do Android; Python/Node agendados até 3 min; disparo pelo alarme real com o processo morto não repetido para Python/Node |
| 05 Sem Termux: comando agendado | IMPLEMENTADO E TESTADO PARCIALMENTE | `script.engine: 'python' \| 'node'` no `Quil.scheduler` | I `ScheduledNativeTest` | o comando do Termux continua só para apps antigos que o têm |
| 05 Apps antigos do Termux | IMPLEMENTADO E TESTADO PARCIALMENTE | `LinuxModule.choose`, `compatRun`, atalho `pkg` | I `oldTermuxAppRunsOnTheInternalLinux...` | comandos específicos do Termux sem equivalente |
| 06 Quil Execution Engine unificado | PARCIAL | `rt/NativeSpawn.kt` + `cpp/quil_spawn.c`, `rt/RuntimeSandbox.kt` (um serviço isolado para Python e Node: stdin/stdout/stderr, código de saída, tempo-limite, cancelamento, ponte `quil`) | I `PythonNativeTest`, `NodeNativeTest`, `IsolatedSlotsTest` | wasm, linux e llm ainda têm contratos próprios |
| 07 CPython nativo (arm64-v8a, x86_64) | IMPLEMENTADO E TESTADO PARCIALMENTE (emulador) | `rt/PythonSandbox.kt`, `rt/PythonModule.kt`, `cpp/quil_python.c`, `native/python/quil/*.py`, `src/main/jniLibsPython/`, `tools/python/preparar.py`; SDK `Quil.python` com `engine`, `spawn`, `engines` | I `PythonNativeTest` (7) em x86_64 e em ARM64 traduzido; exemplo `exemplos/v4/python-lab.html` | sem pip (só biblioteca padrão); sem disco gravável no processo; 32 bits sem Python nativo; **sem teste em aparelho físico** |
| 07 Node.js nativo (arm64-v8a, x86_64) | IMPLEMENTADO E TESTADO PARCIALMENTE (emulador) | Node 24.22.3 LTS dos pacotes Android do Termux (sem o app Termux), `tools/node/preparar.py` (SHA-256 conferido, nomes trocados, RUNPATH apagado), `native/node/quil-boot.js`, `src/main/jniLibsNode/`; SDK `Quil.node` com `engine`, `spawn`, `call`, `engines`, ES module e TypeScript | I `NodeNativeTest` (7) em x86_64 | sem npm; sem rede/disco próprios no processo; 32 bits sem Node nativo; ARM64: ver evidência I; **sem aparelho físico**; APK +~60 MB (ICU completo) |
| 07 Pyodide e WASM | IMPLEMENTADO E TESTADO PARCIALMENTE | `Quil.pyodide`, `Quil.wasm` (isolado) | I `BenchmarkTest`, `RuntimeTest` | — |
| 07 Lua, Ruby, PHP, Perl, R, Rust, Go, Java | PARCIAL | WASM na página ou pacotes do Linux interno | não testados nesta versão | avaliar um a um |
| 08 Quil Linux Core (ferramentas nativas) | PARCIAL | Alpine 3.24 i686 na v86 | I `LinuxTest` | nenhuma ferramenta nativa fora de `/system/bin`; gerenciador próprio não existe |
| 09 v86 preservada | IMPLEMENTADO E TESTADO PARCIALMENTE | `assets/linux` | I `LinuxTest`, `RemovalTest` | — |
| 09 QEMU, convidado 64 bits, vários núcleos, snapshots, tela gráfica | NÃO IMPLEMENTADO | — | — | — |
| 10 Quil Execution Router | PARCIAL | Python, Node e SSH: `engine` 'native'/'linux'/'auto', padrão que não muda apps antigos, motor devolvido em `r.engine`, `engines()` explica a indisponibilidade | I `appsThatDeclareLinuxKeepTheLinuxEngineByDefault` (Python e Node) | WASM, GPU/NPU |

### Computação e IA (11–17)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 11 Adaptive Compute Engine | PARCIAL | `Quil.hardware.profile` (JSON exportável), `Quil.compute.gpu` | ANT; `rt/HardwareProfile.kt` | `cpu`, `npu`, `dsp`, `benchmark`, `profiler`, `autotune` |
| 12 CPU Engine | PARCIAL | llama.cpp escolhe a variante do processador (arm64: 7; x86_64: 5; 32 bits: 1) | U `ComputeTest` | API de CPU, XNNPACK, OpenBLAS, FFT |
| 13 GPU: OpenGL ES 3.1 compute isolado | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/GpuSandbox.kt` | I `IsolatedAiTest.computeShader...` (GPU do emulador) | transferência por Base64 na ponte; GPU de celular não testada |
| 13 Vulkan, OpenCL, SPIR-V, AHardwareBuffer | NÃO IMPLEMENTADO | — | — | NDK Vulkan já disponível; OpenCL depende do fabricante |
| 14 NPU, Hexagon, QNN | BLOQUEADO | nenhum uso de NPU (e o Quil não afirma usar) | — | SDK da Qualcomm (licença, download a autorizar) e aparelho Snapdragon |
| 15 IA local: modelos GGUF na CPU (llama.cpp) | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/LlmSandbox.kt` | I `IsolatedAiTest.languageModel...` em x86_64 e ARM64 traduzido; U `ComputeTest` | 32 bits e celular real não testados |
| 15 IA local: ONNX Runtime | PARCIAL — **sem teste em ARM real** | `rt/OnnxSandbox.kt`, `rt/NativeBridge.kt` | I `IsolatedAiTest.onnx...` passa em x86_64; sob tradutor ARM a biblioteca da Microsoft cai até num `dlopen` fora do Quil (causa isolada: detecção de processador sob tradutor); o Quil agora recusa com `unsupported` | confirmar num celular ([V45-LIMITES-MEDIDOS.md](V45-LIMITES-MEDIDOS.md), item 3) |
| 15 LLM na GPU, LiteRT, ExecuTorch, MNN, NCNN, MediaPipe, OpenCV | NÃO IMPLEMENTADO | — | — | — |
| 16 Kernels próprios | PARCIAL | GLSL (`compute.gpu`), módulos WASM | I `RuntimeTest` (WASI) | SPIR-V, OpenCL, C/C++ nativo no aparelho |
| 17 ADPF, benchmarks, autotune | PARCIAL | estado térmico (`hardware.thermal`) | ANT | `PerformanceHintManager`, armazenamento de resultados, ajuste automático |

### Recursos do Android (18–23)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 19 Vibração | PARCIAL | `device.vibrate` (padrão até 5 s) e cancelamento, `rt/DeviceModule.kt` | ANT | `Quil.vibration/haptics`, intensidade, efeitos, composição |
| 20 NFC | PARCIAL / sem teste físico | NDEF ler e escrever (`rt/NfcModule.kt`) | — | tecnologias A/B/F/V, ISO-DEP, APDU, HCE |
| 21 Bluetooth LE central | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/BluetoothModule.kt` | ANT (periférico virtual) | aparelho real; GATT server, anúncio |
| 21 Bluetooth clássico, USB, serial, ESC/POS | IMPLEMENTADO SEM TESTE FÍSICO | `BluetoothModule`, `UsbModule` | — | hardware |
| 21 MIDI | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/MidiModule.kt` | ANT (virtual) | hardware |
| 21 HID, Modbus TCP, IoT | PARCIAL | Modbus RTU e MQTT em JavaScript | ANT | `Quil.hid/iot` |
| 22 Sensores, localização, câmera, OCR, TTS, tela | IMPLEMENTADO E TESTADO PARCIALMENTE | módulos respectivos | I `BenchmarkTest` (OCR); ANT | controles finos de câmera, AudioRecord/AAudio, geofencing |
| 22 Realidade aumentada e reconhecimento de voz | IMPLEMENTADO SEM TESTE FÍSICO | `ArModule`, `SpeechModule` | — | aparelho; renderização 3D não existe |
| 23 Notificações, widgets, atalhos, janela flutuante, contatos, agenda, saúde, VPN, impressão, biometria | IMPLEMENTADO E TESTADO PARCIALMENTE | módulos respectivos | I `RevocationTest`; ANT | PiP, Wi-Fi Direct, acessibilidade e IME (não implementados) |
| 23 App do Quil como tela inicial (launcher), apps instalados | IMPLEMENTADO E TESTADO PARCIALMENTE | `HomeActivity` (HOME, desligada até o usuário escolher; sem app abre o Quil), `rt/LauncherModule.kt` (`Quil.launcher`: lista com ícones, abrir só o que está na gaveta, `setAsHome` com confirmação + papel de tela inicial do Android, `clearHome`, `openQuil`), permissão `launcher`; exemplo `exemplos/v4/tela-inicial.html` | I `LauncherTest` (3) | a escolha no diálogo do Android não foi feita pelo teste; o papel de parede não aparece por trás da página |
| 23 Papel de parede, sobre a tela de bloqueio, blocos rápidos | IMPLEMENTADO E TESTADO PARCIALMENTE | `Quil.wallpaper` (tela inicial e de bloqueio), `Quil.lockscreen` (`show` sem desbloquear, `requestUnlock`), `Quil.tiles` (3 vagas `QuilTile1..3`, toque abre o app com a ação) | I `LauncherTest.wallpaperTilesAndLockScreen` | papel da tela de bloqueio, toque no bloco e `requestUnlock` não exercitados |
| 23 Substituir a central de controle ou a tela de bloqueio segura | BLOQUEADO (Android) | — | o Android não oferece a apps comuns | alternativas acima, documentadas na skill |

### Conectividade e automação (24–29)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 24, 26 HTTP(S), WebSocket, TCP, TLS, UDP, MQTT, mDNS, servidor | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/NetModule.kt`, `NativeHttp.kt`, `MiniServer` | U `NetworkTest`, `MiniServerTest`; I `BenchmarkTest`; ANT | — |
| 25 OAuth 2.0, OpenID Connect, PKCE, central de contas | NÃO IMPLEMENTADO | — | — | precisa de client IDs registrados por você nos provedores |
| 26 GraphQL, gRPC, SOAP, OpenAPI, MCP, conectores, retomada | NÃO IMPLEMENTADO | o app pode falar HTTP cru | — | — |
| 27 Google, Microsoft, armazenamento, e-mail, automação, comércio | NÃO IMPLEMENTADO | nenhum conector (e nenhum fictício) | — | idem 25; SMB/IMAP etc. |
| 28 Comunicação com outros apps | PARCIAL | compartilhar, abrir arquivo, `Quil.ipc` entre apps do Quil | ANT | Intents com resultado, AIDL, provedores |
| 29 Automações, sincronização, webhooks | PARCIAL | `Quil.scheduler`, `background`, `events` | ANT; I `revokingScheduleWithTheAppClosed...` | fluxos, filas, `Quil.sync` |

### Formato, dependências, backup e versões (30–37)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 30 Pacote `.quil` e manifesto | PARCIAL | `ManifestScanner`, `BundleExtractor`, assinatura de pacote | U `ManifestScannerTest`, `BundleExtractorTest` | manifesto versionado com integrações, migrações, notas |
| 31 Gerenciador de dependências | PARCIAL | `Quil.packages` (apk no Linux) | I `LinuxTest` | lockfiles, hashes, componentes compartilhados |
| 32–33 Exportação integral `.quilbackup` e 15 modos | NÃO IMPLEMENTADO | existe só `Quil.backup`: arquivos e bancos **do próprio app** | U/ANT | tela no hospedeiro; todos os apps, versões, localStorage, IndexedDB, discos Linux, modelos |
| 34 Segurança do backup | PARCIAL (só no backup por app) | senha com PBKDF2-SHA256 (310 mil) e AEAD em blocos (`ChunkedAead`); limites de descompressão | U `DataFormatsTest` | inventário, hashes por arquivo |
| 35 Restauração | PARCIAL | transacional por app (`SafeRestore`) | U `V3ReliabilityTest` | seletiva, entre aparelhos, relatório |
| 36 Portabilidade dos dados | NÃO IMPLEMENTADO | — | — | investigar WebView e disco Linux (OPFS) |
| 37 Versões dos apps | IMPLEMENTADO E TESTADO PARCIALMENTE | `data/VersionStore.kt`, tela Detalhes; atualização mantém identidade e pede permissão nova | I `updateThatDropsAPermission...`; ANT (`VersionStore` não tem teste próprio) | comparação, notas, canais estável/experimental |

### Feedback, erros e depuração (38–48)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 41 Interface da central | IMPLEMENTADO E TESTADO PARCIALMENTE | abas Visão geral, Erros, Logs, Feedbacks (filtro Sugestões), Correções, Notas da IA; filtros app/gravidade/versão/estado/texto; detalhe com cópia, estado, exclusão, anexo e análise; exportação JSON; limpar por app; indicadores (críticos, erros abertos, feedbacks e sugestões pendentes, recorrentes, corrigidos, apps com mais falhas) | M: capturas 03, 05, 13 e 14 | filtros por runtime/motor/backend e período; agrupamento visual |
| 42 Feedback nativo sem depender do app | IMPLEMENTADO E TESTADO PARCIALMENTE | Detalhes ("Contar um problema"), tela de falha ("Contar o que aconteceu"), aviso no primeiro erro de cada abertura ("Contar"), central ("Novo feedback"); captura da tela anexada só se o usuário marcar | I `DiagnosticsTest.consoleLogs...` (caminho nativo de gravação) | o formulário em si não foi tocado por teste |
| 47 Diagnóstico local | PARCIAL | `ui/FeedbackCenterScreen.kt` `DiagHints`: causa confirmada (o Quil registrou), provável, hipótese ou informação insuficiente; agrupamento por impressão digital | inspeção | sem IA local na análise |
| 38, 40–45 Central **Feedback e Erros**, registros estruturados, feedback obrigatório, notas da IA, ciclo e correções | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/Diagnostics.kt` (banco próprio `diagnostics.db`, agrupamento por impressão digital, 120/min e 3000 por app, estados do item 45, notas por versão, `fixedIssues`, reabertura), `rt/DiagnosticsModule.kt` (`Quil.feedback/errors/diagnostics`, `logs.write`), `rt/FeedbackDialog.kt`, `ui/FeedbackCenterScreen.kt` (visão geral, erros, logs, feedbacks, notas com diferença entre versões; entradas no ⋮ da tela inicial, em Detalhes e na tela de falha), `rt/RepairPackage.kt` (`.quilrepair`); contrato obrigatório na skill, nos modelos e no validador | I `DiagnosticsTest` (4); U `DiagnosticsUnitTest` (4) | formulário nativo e telas da central exercitados à mão no release (M), não por teste automático; nada sai do aparelho (por desenho) |
| 39 Captura de diagnóstico | IMPLEMENTADO E TESTADO PARCIALMENTE | erros não tratados (SDK com rastro + console para os mascarados, contados uma vez), falhas de chamadas do SDK, saída ≠ 0 do Python/Node, queda e falha de carregamento da página, falhas do Quil (arquivo pendente) e `ApplicationExitInfo` (Android 11+, processos isolados identificados) | I `DiagnosticsTest` | queda do processo e `ApplicationExitInfo` não provocados em teste |
| 46 Privacidade dos registros | IMPLEMENTADO E TESTADO PARCIALMENTE | `rt/Redactor.kt` (autorização, bearer/basic, chave=valor, JWT, credenciais em URL, chaves conhecidas, PEM) antes de gravar e de novo no `.quilrepair`; cada app só lê os próprios registros; remover o app apaga | U `DiagnosticsUnitTest`; I `DiagnosticsTest` | segredo sem formato conhecido pode passar (melhor esforço) |
| 47, 48 Diagnóstico e depurador | PARCIAL | painel de depuração | ANT | — |

### Segurança, interface, skill e qualidade (49–63)

| Seção / requisito | Estado | Onde / o que existe | Evidência | Falta |
|---|---|---|---|---|
| 49 Cofre | PARCIAL | AES-GCM com Android Keystore por app | I `IsolationTest`; U | handles opacos, rotação, credenciais por conta, injeção |
| 50 Isolamento entre apps | PARCIAL | origem por app, ponte só para a origem, serviços isolados | I `anotherAppCannotReadStorageFilesSecretsKeysOrDatabases`, `LinuxTest` | WebRTC; argumentos visíveis entre processos isolados; revisão externa não feita |
| 51 Permissões granulares | PARCIAL | por app: permitir, perguntar, negar, "só desta vez", revogação efetiva | I `RevocationTest` | por destino, conta, aparelho, operação |
| 52 SSRF, DNS rebinding, rede local | IMPLEMENTADO E TESTADO PARCIALMENTE | `NetGuard` (resolve uma vez e confere todos os endereços) | U `NetworkTest` | WebRTC (acima) |
| 52 Importação: caminho, zip slip, bomba, nomes | IMPLEMENTADO E TESTADO PARCIALMENTE | `importer/BundleExtractor.kt` | U `BundleExtractorTest` | modelos maliciosos |
| 53 Central de gerenciamento | PARCIAL | Início (menu ⋮ com Feedback e Erros, Skill, Sobre; aviso de erros abertos), Importar, Detalhes (botão Feedback e Erros com contagem), Feedback e Erros | ANT; telas novas só compiladas | busca, categorias, favoritos; áreas de runtimes, modelos, contas, backup |
| 54 Experiência dos apps | PARCIAL | tela cheia, atalhos e ícones, voltar, orientação | ANT | revisão em tablets e acessibilidade |
| 55–57 Skill e catálogos | PARCIAL | `skill/quil-app-builder` (4.2.0): SKILL.md, `quil.d.ts`, `api.json`, `quil.schema.json`, permissões, erros | U `SkillTest`; `sdk-check`; `dts-check` | não é a "V4.5": faltam contratos, esquemas de feedback/notas/backup e as pastas pedidas |
| 58 Validador | PARCIAL | `scripts/validate.mjs` (APIs inventadas, permissões, manifesto, segredos expostos; 4.4.0: avisa sem botão de feedback e sem notas da versão, e recusa notas que não são JSON) | `node --test` (9); modelos e exemplo novos validados sem aviso | hardware, fallback |
| 59 Retrocompatibilidade | IMPLEMENTADO E TESTADO PARCIALMENTE | APIs preservadas | I `oldStyleAppWithoutManifestStillRuns`; atualização 4.1.0 → 4.2.0 (acima) | sem bateria com apps reais de cada versão |
| 60 Doze aplicativos de referência | PARCIAL (2 de 12) | `exemplos/v4/python-lab.html` (Quil Python Lab); `exemplos/v4/tela-inicial.html` (launcher: relógio, busca, grade de apps, virar tela inicial, papel de parede, bloco rápido, feedback); diagnósticos em `exemplos/` | validador da skill; Python Lab rodado à mão na 4.3.0; tela inicial só validada (APIs testadas por `LauncherTest`) | os outros 10 |
| 63 Otimização do APK | PARCIAL | inicialização preguiçosa; R8 desligado | tamanho medido: 4.4.0 APK 251,7 MB e AAB 324,2 MB (4.3.0: 196 MB; o Node nativo soma ~30 MB comprimidos por arquitetura de 64 bits) | R8; ICU menor ou Node sob demanda |

## 61–62 Testes de aceitação

| Teste | Situação | Motivo |
|---|---|---|
| A Compatibilidade (Android 8 e modernos) | **PENDENTE** | só Android 17 |
| B Independência (Python, Node, Shell, Git, FFmpeg sem Termux) | PARCIAL | Python e Node nativos, SSH/SFTP e link público nativos, Shell, Git e Pyodide agora; FFmpeg só no Linux e em versão anterior; no emulador |
| C Computação CPU e GPU | PARCIAL | GPU do emulador |
| D NPU | **PENDENTE** | não implementado; sem aparelho |
| E Kernels | PARCIAL | GLSL e WASM |
| F Google Drive | **PENDENTE** | não implementado |
| G Hardware físico | **PENDENTE** | nenhum aparelho físico |
| H Backup integral | **PENDENTE** | não implementado |
| I Feedback · J Diagnóstico · K Notas da IA | PARCIAL | I `DiagnosticsTest`: captura automática com rastro, feedback pelo SDK, logs, segredos mascarados, isolamento entre apps, notas com `fixedIssues` e reabertura; formulário e telas não abertos pelo teste |
| L Atualização preservando identidade e dados | PARCIAL | atualização do Quil 4.1.0 → 4.2.0 preservou dados; atualização de um app com versão e dados: ANT |
| M Isolamento | PARCIAL | arquivos, segredos, chaves, bancos e texto de comando validados; WebRTC fora |
| N Modo offline | PARCIAL | sem bateria dedicada; WebRTC não é bloqueado |
| O Revogação | IMPLEMENTADO E VALIDADO | I `RevocationTest` (6) e `IndependenceTest` |
| P Reparação por IA | PARCIAL | `.quilrepair` gerado e conferido por I `DiagnosticsTest` (código, erros, notas, ambiente, `quil.d.ts`; sem dados nem segredos); a ida e volta com uma IA de verdade não foi feita |

## 64 Pendências da 4.1 conferidas no código

| Pendência | Situação na 4.2.0 |
|---|---|
| Restos do Termux | 4.4.0: link público, SSH/SFTP e Python/Node agendados nativos; nenhum recurso exige o Termux |
| CPython nativo · Node nativo | ambos **implementados** (4.3.0 e 4.4.0, sem pip/npm) |
| Dependência do Linux emulado · convidado de 32 bits · um núcleo | permanecem |
| Vulkan · OpenCL · QNN · Hexagon · LLM na GPU | ausentes |
| OAuth · Google · conectores · MCP · sincronização | ausentes |
| Base64 em computação | permanece |
| **Credenciais Git em texto puro** | **corrigido** (Linux interno testado) |
| Backups e persistência de dependências do Linux incompletos | permanecem |
| Isolamento WebRTC | BLOQUEADO: 4 barreiras medidas e furadas; documentado com as alternativas |
| Contradições na skill | as encontradas foram corrigidas |
| Componentes carregados sem necessidade | não encontrado carregamento antecipado (inspeção) |
| Validação em hardware físico | não feita |

## 69 Arquivos pedidos na entrega

| Item | Situação |
|---|---|
| APK universal de release, código-fonte, skill, catálogo de APIs, `quil.d.ts`, esquema do manifesto | entregues em `entrega/` (como 4.4.0, não 4.5.0) |
| Esquemas de backup, feedback e notas da IA; aplicativos de referência | feedback e notas: tipos em `quil.d.ts` (`FeedbackData`, `DiagRecord`) e guia `modules/feedback-errors.md` (sem JSON Schema próprio); backup: não existe; apps de referência: 2 de 12 |
| Matriz, changelog, limitações, pendências | este arquivo, [CHANGELOG.md](CHANGELOG.md), [V45-LIMITES-MEDIDOS.md](V45-LIMITES-MEDIDOS.md) |
| Relatórios de testes | `entrega/teste/resultado.txt` |
| Relatórios de segurança, desempenho e compatibilidade | só o que está nestes documentos; sem relatório de desempenho novo (ver [BENCHMARKS.md](BENCHMARKS.md), da V3) |
| Compilação, instalação, migração | [LEIA-ME.txt](../LEIA-ME.txt); migração: instalar por cima |
| Licenças e inventário | tela Sobre, [DEPENDENCIAS.md](DEPENDENCIAS.md) |

## O que depende de você para as próximas fases

1. Imagem de sistema Android 8 (API 26) para o emulador, ou um aparelho antigo.
2. Aparelho físico ARM64 (de preferência Snapdragon recente) para hardware, GPU, NPU, Node e Python nativos.
3. Autorização de downloads para o SDK da Qualcomm e o que mais cada fase pedir.
4. Client IDs OAuth (Google, Microsoft) registrados na sua conta.
5. Decidir o tamanho do APK: manter o Node no APK (+~60 MB) ou baixá-lo sob demanda.
