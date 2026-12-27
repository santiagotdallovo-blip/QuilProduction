# Limites medidos (V4.5, fases 1 e 2)

Medições no emulador `Quil_Limpo` (Android 17, x86_64, WebView `com.google.android.webview` 145.0.7632.218, tradutor
ARM "Berberis" 16.0.0), em 29/11/2026. Não foram repetidas em aparelho físico nem em outras versões do WebView.

## 1. WebRTC atravessa a permissão de internet — BLOQUEADO na arquitetura atual

**Requisito:** item 52 ("Corrigir e validar WebRTC"); a ordem de continuidade pede uma barreira real, não aviso.

**Efeito:** um app sem `network.internet` (negada ou ainda sem decisão) manda dados para fora com `RTCPeerConnection`.
Já acontecia nas versões 2.x a 4.2.

**Como foi medido:** um servidor UDP dentro do teste fez o papel de servidor STUN no IP do aparelho e contou os pacotes;
o app tentou pela janela principal e por quadros criados pela página.

| Tentativa | Pacotes com a internet negada | Versão |
|---|---|---|
| Nenhuma | 15 | 4.2.0 |
| `Content-Security-Policy: webrtc 'block'` | 15 (sem efeito e sem aviso) | 4.2.0 |
| Script antes da página removendo `RTCPeerConnection` em todos os quadros | 12 (um `about:blank` criado na hora traz o construtor de volta) | 4.2.0 |
| `WebSettings.setBlockNetworkLoads(true)` + recarga | 10 (igual ao controle da mesma rodada: 10) | 4.3.0 |
| `ProxyController.setProxyOverride` para um proxy inexistente, sem exceções + recarga | 10 | 4.3.0 |

**Causa:** no WebView, os soquetes UDP do WebRTC são abertos pela pilha de rede do Chromium **dentro do processo do
Quil**, com o UID do Quil. O Android dá ou tira rede por UID, não por página nem por processo. O `androidx.webkit` 1.12.1
não tem nenhum controle de WebRTC (lista completa de recursos conferida); nas notas da versão mais nova (1.18.0), pelos
trechos encontrados, também não. As políticas de WebRTC do Chromium (`WebRtcIPHandling`) existem para Chrome no Windows
e no macOS, não para quem embute o WebView.

**Alternativas consideradas e por que não servem:**
- Remover construtores por script: contornável (medido acima).
- VPN local (`VpnService`) filtrando o próprio Quil: o tráfego de todos os apps do Quil sai pelo mesmo UID, então não dá
  para saber qual app gerou o pacote; ocuparia a vaga de VPN do aparelho (conflita com `Quil.vpn` e com a VPN do
  usuário) e exigiria o consentimento de VPN a cada uso.
- WebView num processo isolado (UID sem rede): o Android não permite hospedar WebView nem atividade nesse processo.
- APK separado sem a permissão INTERNET para apps offline: quebra o requisito de APK único.

**Decisão:** BLOQUEADO. O Quil não declara isolamento completo de rede: a descrição da permissão e a tela de importação
avisam do WebRTC. **O que resolveria:** um controle de WebRTC no próprio WebView (pedido a acompanhar no
`androidx.webkit`), ou rodar apps não confiáveis num motor de página próprio sem rede.

## 2. Processos isolados enxergam a linha de comando uns dos outros — CORRIGIDO para o código do app

**Efeito (até a 4.1):** no `Quil.shell`, o comando de um app era legível pelo comando isolado de outro app em
`/proc/<pid>/cmdline`. O Android dá a todo processo isolado o grupo `readproc` e o mesmo contexto SELinux. Ambiente,
memória, arquivos abertos e sinais continuaram protegidos.

**Correção:** o shell recebe o texto por variável de ambiente (4.2.0); o Python nativo recebe o código por um descritor
próprio (4.3.0). A linha de comando é sempre a mesma. Testes: `IsolatedSlotsTest.anotherAppCannotReadTheCommandText`
(e `...OnAndroid8Path`) e `PythonNativeTest.theCodeTextIsNotVisibleToOtherIsolatedProcessesAndAndroid8PathWorks`.

**Limite que resta:** argumentos de programas externos (`grep CHAVE arquivo`, `subprocess`) ficam visíveis enquanto
rodam. Segredos vão por `stdin`.

## 3. ONNX (`Quil.models`) com bibliotecas ARM64 sob tradutor — CAUSA ISOLADA; celular real NÃO TESTADO

**Efeito:** com o APK instalado como `arm64-v8a` num processador x86_64 (tradutor Berberis), o processo morre com
`SIGSEGV` (endereço `0x8`) ao carregar `libonnxruntime.so`.

**Comparação das versões (pedida na ordem de continuidade):**

| | 3.5.0 | 4.1.0 | 4.2.0 |
|---|---|---|---|
| ONNX Runtime | 1.32.0 | 1.32.0 | 1.32.0 |
| `libonnxruntime.so` ARM64 | bytes do AAR da Microsoft | mesmo código, 8 bytes menor | idêntica à 4.1 |
| `libonnxruntime4j_jni.so` ARM64 | com `.symtab` (122 KB) | sem `.symtab` (92 KB) | idêntica à 4.1 |
| Alinhamento LOAD | 16 KB | 16 KB | 16 KB |

A diferença da 3.5 é só a remoção da tabela de símbolos pelo empacotador, que passou a fazer isso quando o NDK entrou no
projeto (4.0). Dependências: só `libdl`, `liblog`, `libandroid`, `libm`, `libc`.

**O que se mediu** (`tools/diagnostico/sonda_cpu.c`, compilado com o NDK para cada arquitetura e executado pelo
`adb shell`, fora do Quil, carregando a biblioteca extraída do AAR):

| Ambiente | `/proc/cpuinfo` visto | `/sys/devices/system/cpu/present` | `dlopen("libonnxruntime.so")` |
|---|---|---|---|
| ARM64 pelo tradutor | 2 processadores ARM | 0-5 (6) | **morre (sinal 11)** |
| x86_64 nativo | 6 processadores x86 | 0-5 (6) | ok |

**Conclusão:** a queda acontece com a biblioteca original da Microsoft, num `dlopen` simples, sem nada do Quil — não é o
processo isolado, o strip, o JNI nem os 16 KB. O tradutor mostra um processador ARM com 2 núcleos enquanto o sistema diz
6; a biblioteca inclui a detecção de processador `cpuinfo` (a mensagem "Failed to initialize PyTorch cpuinfo" está no
binário) e a última ação antes da queda é a leitura de `ro.hardware.chipname`, feita por essa detecção. Num celular ARM
não há tradutor e as duas fontes concordam. **Hipótese forte, não comprovada no celular.**

**Correção no Quil (4.3.0):** quando as bibliotecas rodam traduzidas (`Quil.capabilities().translated`), `Quil.models`
responde `unsupported` com a explicação, em vez de um processo que cai. O APK universal leva as bibliotecas x86_64, então
um aparelho x86 comum nunca usa as ARM64.

**Para fechar:** rodar `exemplos/v4/diagnostico-aparelho.html` num celular ARM64 ("IA: modelo ONNX").

## 4. Python nativo — o que o processo isolado não tem (por projeto)

Sem disco gravável, sem rede, sem pastas do Quil (medido: `os.listdir` nas pastas do Quil, `/sdcard` e
`/data/local/tmp` negados; gravar em `/` e `/data/local/tmp` negado; `socket` para a rede local bloqueado). Arquivos da
pasta privada do app e HTTP passam pelo módulo `quil`, que o Quil atende com a identidade e as permissões do app.

O Node nativo (4.4.0) tem o mesmo isolamento, medido pelo `NodeNativeTest`: `process.getuid()` de processo isolado,
`fs.readdirSync` nas pastas do Quil, `/sdcard` e `/data/local/tmp` negados, gravação negada, `net.connect` direto
bloqueado; arquivos e `fetch` passam por `require('quil')`.

## 5. SSH no Android com o JSch — o que faltou e o que foi feito (4.4.0)

Medido no emulador Android 17 (log `QuilJSch` da build de depuração):
- **Sem EdDSA:** o JSch não acha `ssh-ed25519` no Android (precisa de Java 15+ ou do Bouncy Castle). Servidores só com
  chave ed25519 — o padrão do OpenSSH atual, e o servidor do Linux interno — eram recusados
  (`Algorithm negotiation fail ... serverProposal="ssh-ed25519"`). **Feito:** verificação Ed25519 própria
  (`rt/Ed25519Verify.kt`, RFC 8032, só verificação), conferida com os vetores da RFC (`Ed25519Test`) e contra o
  OpenSSH 10.3 (`ssh_eddsa_verify: ssh-ed25519 signature true`).
- **Sem curve25519/ML-KEM/sntrup:** a troca de chaves cai para `ecdh-sha2-nistp256` (OpenSSH) ou
  `diffie-hellman-group-exchange-sha256` (localhost.run). Funciona, mas sem a troca pós-quântica do OpenSSH 10.
- **Chaves do usuário:** geradas em ECDSA P-256 (ou RSA 3072), porque gerar ed25519 exigiria o mesmo EdDSA.
- **localhost.run (servidor russh 0.64.1) nunca confirma os pedidos de canal** (`pty-req`, `shell`): o OpenSSH não
  espera a confirmação, o JSch espera e desiste em 15 s (`channel request: timeout`). **Feito:** o pedido vai numa
  linha de execução à parte e o endereço é lido do texto que o serviço escreve. Formato medido em 29/11/2026:
  `https://<id>.app.lhr.life`.
- **Servidor SSH do Linux interno sem SFTP** (defeito desde a 4.1): a configuração gerada não declarava o subsistema.
  **Corrigido** com `Subsystem sftp internal-sftp`.

## 6. Erros de scripts de outra origem chegam mascarados à página

O navegador entrega `window.onerror` como `"Script error."`, sem arquivo, linha nem rastro, para código de outra
origem (CDN sem `crossorigin`, e também o código rodado por `evaluateJavascript`). O console do WebView recebe a
mensagem completa, sem o rastro. **Feito:** a central registra pelos dois caminhos e conta uma vez (mesmo erro em até
3 s); o rastro só existe quando o navegador o mostra ao SDK.

## 7. Ponte com no máximo 64 chamadas em andamento por página

Medido no `DiagnosticsTest`: 300 chamadas sem `await` seguidas — só ~64 entram, as outras voltam `busy`. É proteção
da ponte (já existia). Apps que registram em rajada devem esperar cada chamada ou agrupar.

## 8. Tamanho do Node nativo

ICU completo (`libicudata79.so`, 32 MB por arquitetura) e o binário do Node (44 MB) somam, comprimidos no APK,
~30 MB por arquitetura (medido no APK de depuração: 13,2 + 16,1 MB em arm64-v8a). Reduzir exigiria um ICU menor
(recompilar o Node) ou baixar o Node sob demanda.

## 9. Captura do console e agendados nativos

- O WebView entrega `console.debug` com o nível LOG (medido no `DiagnosticsTest`): a central registra os dois como
  `console.log`. `console.info` também chega como LOG.
- Python/Node agendados rodam num trabalho "expresso" do Android com o app fechado: o Quil corta em 3 min por
  disparo (o Android pode parar antes; não medido o teto real neste emulador). O disparo foi exercitado pelo mesmo
  caminho do alarme (`Scheduler.fire`) com a tela do app fechada, não com o processo do Quil morto.

## 10. Termux interno (4.5.0) — o que foi medido

Arquitetura e risco: `controle/ARCHITECTURE-DECISIONS.md` (AD-001). Testes: `TermuxInternalTest` (Android 17 x86_64,
2/2), `TermuxInternalNativeTest` (sem WebView; Android 8.0 x86 e Android 17).

| Medição | Resultado |
|---|---|
| Instalar o bootstrap (extração + segunda etapa) | 2,2 s no Android 17 x86_64; 5,6 s no Android 8 x86 (emuladores com disco do PC: num celular, mais) |
| Montagens recusadas a apps | a pasta `/linkerconfig` e `/dev/full` ("can't sanitize binding: Permission denied"); só `ld.config.txt` é montado. `/apex` não é listável, mas é atravessável e precisa ser montado (`linker64` aponta para dentro dela). No Android 8 os sockets de `/dev/socket` não podem ser examinados: com rede, monta-se a pasta |
| Rede sem permissão | `socket: Permission denied` (seccomp, kernel) e `Could not resolve host` (sem dnsproxyd) |
| Rede com permissão | conexão criada (porta fechada responde "Connection refused"); DNS resolvido no Android 8 |
| Fugas de caminho | `/proc/self/root/data/user/0` e `/proc/1/root` não existem para o programa; `/dev/binder` não existe |
| umask | 077, como no app Termux (pastas nascem 0700) |
| Kernel < 4.8 (Android 8 do emulador: 3.18) | aceleração seccomp do proot quebra (`assertion "IS_IN_SYSENTER"`) → desligada automaticamente (`PROOT_NO_SECCOMP`); restam falhas intermitentes (segfault) em ~1–2% dos comandos encadeados por pipe, **com e sem** o filtro do Quil (30 execuções de cada): é o proot nesse kernel |
| ARM64 | **não testável no emulador**: o tradutor Berberis roda binários ARM pelo binfmt_misc e o proot ARM não consegue fazer ptrace do processo do tradutor (fica girando). Exige celular ARM |
| Android 12+ | os programas aparecem como `PhantomProcessRecord`: o "phantom process killer" do Android pode encerrá-los (mesmo problema do app Termux; o usuário pode desligar em Opções do desenvolvedor no Android 14+) |
| Android 8 do emulador | WebView = Chrome 69, abaixo do mínimo da ponte do Quil (`WEB_MESSAGE_LISTENER`; na prática WebView 101+, ver K143): apps não abrem nesse emulador; num aparelho, atualizar o WebView pela Play |

Não medido: desempenho comparado ao app Termux, aparelho físico, armeabi-v7a. (`pkg install` pela internet: medido na
4.5.1, §12.)

## 11. Tela inicial, papel de parede e central de controle (4.5.0)

- **Trocar o papel de parede recriava a tela do app** (Android 12+: as cores dinâmicas mudam e o Android recria as
  activities; medido no `WallpaperLiveTest`: a página recarregava e a chamada em andamento se perdia). Corrigido com
  `assetsPaths` em `android:configChanges` da `RunnerActivity` e da `HomeActivity` (valor não documentado, aceito pelo
  empacotador; medido: a página sobrevive). Se uma versão futura do Android ignorar o valor, a página volta a recarregar.
- Widgets de outros apps: o widget do próprio Quil não é oferecido (mostraria dados de outro app do Quil). A página
  reposiciona os widgets; na rolagem, o widget acompanha com o atraso de uma chamada da ponte (~1 quadro).
- Papel de parede animado: shader conferido num contexto GL fora da tela antes de aplicar; o motor para quando o papel
  de parede não está visível. Um por vez (o do último app). Sem redução de resolução.
- Central de controle: lanterna e mídia tocando não foram exercitadas (o emulador não tem lanterna nem mídia ativa).

## 12. 4.5.1 — pacotes reais, linker do Android, personalização e telas do sistema

| Medição | Resultado |
|---|---|
| `pkg install` sem o app Termux (Android 17 x86_64, repositório oficial) | python 3.14.10 (OpenSSL 3.6.5, SQLite 3.54.1) em 56 s; pip no venv do app (`six`) 7 s; git + `git clone` https 16 s; nodejs v26.13.1 + npm (`is-number`) 23 s; clang + compilar e rodar C 6 s. Tudo junto: ~837 MB em `usr` |
| Cache do apt depois de instalar | 0 bytes (o Quil roda `apt-get clean`: o Termux interno é de um app só) |
| Programas fora de `bin/` (4.5.0) | **quebravam**: `git-remote-https`, `~/a.out`, tudo em `libexec/` e `/tmp` não achavam bibliotecas ("library libpcre2-8.so not found"). Causa medida: o `ld.config.txt` põe executáveis em `/data` e `/tmp` no namespace isolado "system"; com `usr` montado duas vezes (em `/data/.../usr` e em `/lib`), o proot devolvia o caminho curto `/lib/...`, fora dos caminhos permitidos. Com os atalhos virando links: funcionam (regressão no `TermuxInternalTest`) |
| Ambiente dos programas (4.5.0) | recebiam `LD_LIBRARY_PATH` (pasta de bibliotecas do APK), `PROOT_LOADER`, `PROOT_TMP_DIR`. Agora: nenhuma (conferido com `env`) |
| Tema do sistema | paleta do Material You igual à do Android (cor a cor, `system_accent1_600`); trocar o modo escuro do sistema chega à página em ~1 s, sem recarregar |
| Gestos | toques reais injetados no sistema de entrada: toque, dois toques, pressionar 800 ms, deslizar para cima e para a esquerda, pinça; sem `touch-action` adequado o navegador cancela o gesto (por isso o Quil escolhe o `touch-action` pelos gestos pedidos) |
| Bloquear a tela | administrador com só `force-lock`: a tela apaga em < 1 s; sem o acesso, a tela de ativação do Android abre. Não medido: se o Android exige PIN em vez de digital depois (emulador sem digital) |
| Prévia do papel de parede (4.5.0) | **abria o seletor genérico "Usar como"**: arquivo `.img` → `application/octet-stream` → o recortador (só `image/*`) era descartado; e sem `<queries>` o Android 11+ esconde o recortador. Agora abre o recortador do Android |
| Escolha do launcher | ao aceitar no diálogo do Android, o Android abre na hora a tela inicial nova (a do Quil com o app); a promessa de `setAsHome()` só responde quando a tela que a chamou volta à frente |
| Toque no bloco rápido | pela cortina real (SystemUI): a ação chega a `Quil.app.onLaunch` da página aberta |
| Mídia de outro app | sessão de mídia de outro pacote listada; pausa e próxima faixa chegam a ela |
| Acesso especial ausente | antes, cada chamada abria as Configurações (um painel que consultava a mídia prendia o usuário nelas); agora no máximo 1 vez por minuto por app e acesso |
| "Apps de teste" no APK de teste | em Java: no processo próprio do APK de teste não existe a biblioteca do Kotlin (`kotlin.jvm.internal.Intrinsics` ausente) |
| Android TV: lista de apps | na 4.5.0 só 2 apps (Play Store e o Quil) apareciam: os demais só têm a entrada da TV (`LEANBACK_LAUNCHER`). Agora entram; `launch` usa a categoria que a tela declara (Android 14+ exige) |
| Android TV: diálogo de escolha do launcher | aparece com o Quil; durante a instrumentação ele ignora Voltar, OK e setas injetados (de dentro e de fora do teste). Escolha pela TV não exercitada; o caminho "Quil já é a tela inicial" foi |
| Gestos sob carga | com o processador ocupado, a pinça virava "pressionar" e o deslizar não era reconhecido (velocidade medida no relógio da página). Corrigido: hora do toque (`timeStamp`) e confirmação do "pressionar" depois do próximo quadro |
| Emulador | o emulador Android 17 congelou uma vez (0 s de CPU) depois de desligar outro emulador; reiniciado, os testes interrompidos passaram |
