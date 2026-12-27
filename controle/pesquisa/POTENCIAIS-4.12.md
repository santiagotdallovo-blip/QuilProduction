# Potenciais para ampliar a liberdade de criação (pesquisa para a 4.12.0)

Data da pesquisa: 21/12/2026. Só leitura do projeto; nada aqui foi implementado, compilado nem medido no Quil.

**Como ler**
- Ordem: valor para quem cria apps ÷ esforço. Esforço: P (até uma frente curta), M (uma frente inteira), G (várias frentes).
- Versões e tamanhos conferidos no Google Maven, Maven Central, npm ou GitHub Releases em 21/12/2026. O tamanho é o do arquivo publicado; tamanho por ABI só aparece quando foi medido.
- "não confirmado" = não achei fonte ou não foi testado. Não tratar como fato.
- Caminhos curtos: `rt/` = `app/src/main/java/com/santiovox/quilproduction/runtime/`; `importer/`, `ui/`, `accounts/` ficam no mesmo pacote; `sdk/` = `app/src/main/assets/sdk/`; `skill/` = `skill/quil-app-builder/`.
- **Pacote comum** de todo método novo, não repetido abaixo: `rt/ModuleCatalog.kt` ou `rt/BridgeMethods.kt`, `permissions/QuilPermission.kt` (se pedir acesso), `skill/references/api/methods.md` e `quil.d.ts`, `scripts/validate.mjs`, um teste instrumentado e a linha na matriz.
- As frentes 1 a 10 do `controle/PLANO-4.12.md` já estão em curso. Onde a proposta cai numa delas, o texto traz só o que soma ao plano.

| # | Proposta | Esforço | Dependência nova | Frente do plano |
|---|---|---|---|---|
| 1 | APIs padrão da Web que o WebView não tem | P/M | nenhuma | — |
| 2 | WASM com threads e SharedArrayBuffer por app | P | webkit 1.18.0 | — |
| 3 | Resposta do modelo local presa a um formato JSON | P/M | nenhuma | — |
| 4 | Modo site antigo no importador e no servidor de arquivos | P/M | nenhuma | 9 |
| 5 | URL local que não envelhece | P, depois M | nenhuma na 1ª etapa | 8 |
| 6 | Live Updates como "ilha" oficial | P | core-ktx mais novo | 5 |
| 7 | Prontidão para Android 17 | P | nenhuma | 11 |
| 8 | Flash (.swf) com Ruffle embutido | P/M | Ruffle 0.8.0 | 9 |
| 9 | Perfil automático que vira decisão | P | core-performance 1.0.0 | 11 |
| 10 | Modo sofá: foco, saída reservada e teste por uinput | M | nenhuma | 4 |
| 11 | Importar por conteúdo e embrulhar em app | M | commons-compress, xz | 7 |
| 12 | DOS, .bat, .img e .iso no v86 já embutido | M | imagem do FreeDOS | 7 |
| 13 | Compositor de sobreposição: regras que evitam falhas | M | nenhuma | 5 |
| 14 | `Quil.ar.session` com cena three.js | M/G | nenhuma | 10 |
| 15 | Login pelo Auth Tab e perfil local com biometria | P/M | browser 1.10.0 | — |
| 16 | PWA e site viram app; atalhos e "Compartilhar com" | P/M | nenhuma | — |
| 17 | Picture-in-Picture | P/M | core-pip opcional | — |
| 18 | Resposta pela notificação, ícone do app e mídia ao vivo | P/M | nenhuma | 11 |
| 19 | Widgets por instância, imagem de canvas e prévia | M | nenhuma | 6 |
| 20 | Áudio em segundo plano com MediaSession | M | media3 1.11.2 | — |
| 21 | Fala local: transcrição e detecção de voz | M/G | sherpa-onnx 2.0.4 | — |
| 22 | Gatilhos do aparelho para automação | M | nenhuma | — |
| 23 | Toque fora do app: o que soma ao roteiro | M | nenhuma | 3 |
| 24 | IA local que vê imagens | G | nenhuma (libmtmd) | — |
| 25 | Sessão de GPU persistente para engines próprias | G | nenhuma | — |

---

## 1. APIs padrão da Web que o WebView não tem, ligadas ao Quil
- **Passa a conseguir:** código comum da Web funciona sem a IA conhecer o Quil: `navigator.share`, `new Notification()`, `navigator.mediaSession`, `navigator.getGamepads()` com `gamepadconnected`, depois Web Bluetooth/Serial. Bibliotecas prontas e apps importados deixam de falhar em silêncio.
- **Já existe:** as funções nativas (`Quil.share`, `Quil.notifications`, `Quil.display.gamepad`, `Quil.bluetooth`, `Quil.serial`). `skill/references/architecture.md:28-32` lista essas APIs como ausentes e manda trocar o código. Nenhum arquivo do SDK define os nomes padrão.
- **Mecanismo:** o MDN registra `webview_android: false` para share, Notification, mediaSession, bluetooth, serial e xr; `navigator.usb` aparece, mas não funciona. Um arquivo novo do SDK define cada nome somente se ele faltar (`if (!navigator.share)`), traduz para o método do Quil e mantém o pedido de permissão na primeira chamada. Para o gamepad, `getGamepads()` devolve um instantâneo no layout "standard" alimentado por `display.gamepad`; precisa abrir o fluxo no primeiro uso, não ao carregar.
- **Arquivos:** `sdk/25-web-standard.js` (novo), `rt/SdkAssembler.kt`, `architecture.md`, `limitations.md`.
- **Teste no emulador:** página que só usa os nomes padrão; `adb shell input gamepad keyevent 96` e controle virtual com eixos por `adb shell uinput -`.
- **Risco:** detecção de recurso de uma biblioteca passa a dar verdadeiro com cobertura parcial. Cobrir o contrato completo de cada API ou não defini-la. Web Bluetooth é grande: deixar para uma segunda etapa.
- **Esforço:** P (share, Notification, gamepad), M (com mediaSession e bluetooth).
- **Fontes:** https://github.com/mdn/browser-compat-data/tree/main/api · https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/cmds/uinput/README.md

## 2. WASM com threads e SharedArrayBuffer, ligado por app
- **Passa a conseguir:** rodar builds multi-thread de ffmpeg.wasm, Godot, ONNX Runtime Web, emuladores e engines próprias, com vários núcleos.
- **Já existe:** tudo o que é WASM de uma thread. O projeto declara o recurso impossível em `controle/LIMITES.md:39` (L31), `architecture.md:30`, `limitations.md:36`, `runtimes/embedded.md:68` e `runtimes/shell-and-wasm.md:28`. A medição foi correta para COOP/COEP; o caminho abaixo é outro e é recente.
- **Mecanismo:** `androidx.webkit:webkit:1.18.0` (o projeto usa 1.12.1) traz `Profile.setCrossOriginIsolatedAllowlist(Set<String>)`, com a verificação `WebViewFeature.CROSS_ORIGIN_ISOLATED_ALLOWLIST`. Junto, a resposta do documento leva `Document-Isolation-Policy: isolate-and-credentialless` (ou `isolate-and-require-corp`). No código do Chromium o recurso está presente no WebView 157, a versão do emulador atual. A política vale por documento e não quebra iframes como COOP/COEP.
- **Arquivos:** `app/build.gradle.kts`, `rt/WebViewFactory.kt`, `rt/SecurityHeaders.kt`, `rt/AppRequestHandler.kt`, manifesto (`threads: true`), os cinco documentos acima.
- **Teste no emulador:** `crossOriginIsolated === true`, `new SharedArrayBuffer(8)`, `Atomics.wait` num worker e o mesmo app sem a opção continuando igual.
- **Risco:** o WebView compartilha o processo de renderização entre origens; por isso ligar só no app que pedir e **nunca** usar `*`. Fonte secundária diz que não vale em aparelho com menos de 2 GB de RAM. Herança da política por workers: não confirmado. O MDN ainda marca o cabeçalho como ausente no WebView, então **medir antes de prometer** e trocar L31 só com o resultado.
- **Esforço:** P.
- **Fontes:** https://developer.android.com/jetpack/androidx/releases/webkit · https://developer.android.com/reference/androidx/webkit/Profile · https://developer.chrome.com/blog/document-isolation-policy

## 3. Resposta do modelo local presa a um formato JSON, e chamada de ferramentas
- **Passa a conseguir:** `Quil.llm.chat(m, {schema})` devolve sempre JSON válido no formato pedido; a IA local escolhe uma ferramenta do app sem `JSON.parse` quebrar. É a diferença entre uma demonstração e um agente local que funciona.
- **Já existe:** llama.cpp embutido com CPU e Vulkan (`rt/LlmModule.kt`, `cpp/quil_llm.cpp`). A cadeia de amostragem (linhas 262 a 269) só tem greedy, top-k, top-p, temperatura e dist.
- **Mecanismo:** a função `llama_sampler_init_grammar` **já está no código embutido** (`native/llama.cpp/include/llama.h:1566`), assim como `llama_sampler_init_grammar_lazy_patterns` (1574), útil para ferramentas. Basta aceitar uma gramática GBNF e acrescentá-la à cadeia. A conversão de JSON Schema para GBNF pode ficar em JavaScript no SDK, com um subconjunto declarado. Licença MIT, sem tamanho extra.
- **Arquivos:** `cpp/quil_llm.cpp`, `rt/LlmModule.kt`, `rt/LlmSandbox.kt`, `sdk/15-ai.js`, `skill/references/ai/*`.
- **Teste no emulador:** modelo GGUF minúsculo já usado nos testes; 50 gerações com temperatura alta e todas passando no validador do schema. A qualidade do conteúdo não importa, só a forma.
- **Risco:** gramática inválida derruba a geração: validar e devolver erro claro. Gramática ambígua fica lenta: limitar tamanho e profundidade.
- **Esforço:** P com GBNF; M com JSON Schema e ferramentas.
- **Fontes:** https://github.com/ggml-org/llama.cpp/tree/master/grammars · https://github.com/ggml-org/llama.cpp/blob/master/include/llama.h

## 4. Modo site antigo no importador e no servidor de arquivos
- **Passa a conseguir:** importar sites de 1998 a 2012 como vieram no ZIP, sem converter nada à mão.
- **Já existe:** importador de HTML e ZIP. Pontos que recusam ou quebram página antiga hoje:
  - `importer/ImportStager.kt:353-364`: recusa UTF-16 e página cujos primeiros 64 KB só tenham `<frameset`, `<title` ou `<table`.
  - `importer/ImportStager.kt:290-299`: sem `index.html`, só aceita se houver **um** HTML na raiz; `index.htm` ou `default.htm` com outras páginas falha.
  - `importer/BundleExtractor.kt:72` e `110`: nomes em CP437, CP850 ou Shift-JIS são recusados.
  - `rt/PathResolver.kt:27-36`: pasta só abre `index.html` e a busca diferencia maiúsculas (`IMG/Logo.GIF` citado como `img/logo.gif` não abre).
  - `rt/AppRequestHandler.kt:99-103`: CSS e JS saem sempre como UTF-8, mesmo com o app marcado como não UTF-8.
- **Mecanismo:** `legacy: true` detectado e mostrado na revisão. Ordem de entrada `index.html`, `index.htm`, `default.htm`, `default.html`, `home.htm`; índice de caminhos sem diferenciar maiúsculas, usado só depois da busca exata; `ZipInputStream(in, charset)` tentando UTF-8, depois CP437 e windows-1252; charset por BOM, `<meta>` e por fim windows-1252; sem o cabeçalho de charset em CSS/JS legado; tipos que faltam em `MimeTypes` (swf, mht e afins). `http://dominio-do-proprio-site/...` pode ser remapeado para o arquivo local.
- **Arquivos:** os quatro acima e `ui/` da revisão.
- **Teste no emulador:** JVM com ZIPs montados no teste (cada codificação e cada nome de entrada) e uma página com frames no WebView.
- **Risco:** afrouxar para todos os apps mudaria o comportamento atual; valer só em app legado. Dois arquivos que diferem só por maiúsculas: a busca exata vence.
- **Esforço:** P para entrada, maiúsculas e ZIP; M com charset e remapeamento.
- **Fontes:** https://docs.oracle.com/javase/8/docs/api/java/util/zip/ZipInputStream.html · https://encoding.spec.whatwg.org/

## 5. URL local que não envelhece
- **Passa a conseguir:** um endereço fixo por app (mesma porta sempre), o endereço certo depois de trocar de Wi-Fi, e um diagnóstico que diz por que outro aparelho não abre.
- **Já existe:** `rt/ServerModule.kt` (HTTP, WebSocket, TLS, token), `rt/DiscoveryModule.kt` (mDNS), túnel. O app já pode pedir uma porta fixa de 1024 a 65535 (linha 198); falta guardar a que o Quil escolheu. **Defeito atual:** `urls` é calculado uma vez no início (linha 255) e `server.info` (320-323) devolve só porta, websockets e pedidos, embora `SKILL.md:45` mande usar `srv.info()` para obter a URL.
- **Mecanismo, etapa 1 (P):** `server.info` recalcula `urls`; evento quando a rede muda (`ConnectivityManager.registerDefaultNetworkCallback`); a porta escolhida pelo Quil passa a ser guardada por app e por nome de servidor, com aviso se estiver ocupada; autoteste que abre a própria URL pelo endereço da rede local; QR com o ZXing já presente. **Etapa 2 (M):** nome `meuapp.local`. O Android não tem API pública para escolher o nome (`NsdServiceInfo.getHostname()` só informa), então exige respondedor mDNS próprio ou `org.jmdns:jmdns:3.6.5` (215 KB, Apache-2.0).
- **Arquivos:** `rt/ServerModule.kt`, `rt/MiniServer.kt`, `rt/NetModule.kt`, `assets/quil-sdk.js`, `skill/references/networking/server.md`.
- **Teste no emulador:** `adb forward`; `svc wifi disable` e `enable` com o servidor ligado; segundo servidor na mesma porta.
- **Risco:** autoteste no próprio aparelho não prova alcance externo (isolamento de clientes do roteador): dizer isso na tela. Resolução de `.local` por outros Androids: não confirmado.
- **Esforço:** P e M.
- **Fontes:** https://developer.android.com/reference/android/net/nsd/NsdServiceInfo · https://github.com/jmdns/jmdns

## 6. Live Updates do Android 16 como "ilha" oficial
- **Passa a conseguir:** cronômetro, entrega, corrida, download ou jogo ao vivo aparecem como chip na barra de status, na tela de bloqueio e no topo das notificações, sem permissão de sobreposição.
- **Já existe:** `notifications.show` com canais, barra de progresso e atualização pela mesma tag (`rt/Notifier.kt`). Nada pede promoção.
- **Mecanismo:** `setRequestPromotedOngoing(true)`, `setShortCriticalText` (curto, até 7 caracteres para caber inteiro), `ProgressStyle`, cronômetro por `setWhen`; permissão de manifesto `POST_PROMOTED_NOTIFICATIONS`, que não é pedida em tela; `canPostPromotedNotifications()` para saber se vale. Precisa de `androidx.core` 1.17.0 ou mais novo (projeto em 1.15.0; atual 1.20.0) ou das APIs da plataforma 36. Em Android anterior, cai para notificação contínua comum.
- **Arquivos:** `rt/Notifier.kt`, `rt/BridgeMethods.kt`, manifesto, `sdk/30-android.js` (`Quil.notifications.live`).
- **Teste no emulador:** API 36 e 37; `dumpsys notification` e captura da barra.
- **Risco:** o sistema recusa se for colorida, tiver RemoteViews, for resumo de grupo ou canal mínimo; não serve para anúncio, conversa ou atalho. Vários fabricantes podem não mostrar o chip: não confirmado.
- **Esforço:** P.
- **Fontes:** https://developer.android.com/develop/ui/views/notifications/live-update · ideia vista em https://github.com/appsfolder/livebridge (GPL-3.0: só a ideia, sem copiar código)

## 7. Prontidão para Android 17
- **Passa a conseguir:** apps que mexem em volume, áudio de fundo, rede local e widgets continuam funcionando, e o Quil diz quando o sistema recusou.
- **Já existe:** o emulador atual já é API 37, então dá para medir agora.
- **Mecanismo:**
  - Para todos os apps: tocar áudio ou mudar volume sem tela visível nem serviço em primeiro plano **falha em silêncio**. `controlcenter.volume` devolve sucesso sem conferir. Ler o valor antes e depois e devolver `applied: false` com o motivo.
  - Para todos: limite de memória por app; ler `ApplicationExitInfo` e explicar o fechamento.
  - Ao subir o alvo para 37: `ACCESS_LOCAL_NETWORK` em tempo de execução (servidor, mDNS, WebView), teto de bitmap de widget em 6 × largura × altura bytes.
- **Arquivos:** `rt/ControlCenterModule.kt`, `rt/BackgroundKeeper.kt`, `rt/ServerModule.kt`, `rt/Diagnostics.kt`.
- **Teste no emulador:** `adb shell cmd audio set-enable-hardening throw`; app em segundo plano chamando volume.
- **Risco:** baixo; é diagnóstico. Não subir o alvo para 37 nesta versão.
- **Esforço:** P.
- **Fontes:** https://developer.android.com/about/versions/17/behavior-changes-all · https://developer.android.com/about/versions/17/behavior-changes-17 · https://developer.android.com/about/versions/17/changes/bg-audio · https://developer.android.com/privacy-and-security/local-network-permission

## 8. Flash (.swf) com Ruffle embutido
- **Passa a conseguir:** importar um `.swf` e ele abre como app; sites antigos com `<object>` ou `<embed>` voltam a tocar, sem internet.
- **Já existe:** `rt/BuiltinRuntimes.kt` já entrega Pyodide e TypeScript embutidos por caminho; o Ruffle segue o mesmo molde.
- **Mecanismo:** `ruffle-0.8.0-web-selfhosted.zip` (10,6 MB; MIT ou Apache-2.0). `<script src="ruffle.js">` substitui sozinho `<object>` e `<embed>`; `window.RufflePlayer.config` define `publicPath`, `autoplay`, `letterbox`, `allowScriptAccess: false`. Um `.swf` solto ganha uma página-embrulho.
- **Arquivos:** `assets/runtimes/ruffle/`, `rt/BuiltinRuntimes.kt`, `rt/PathResolver.kt` (tipo swf), `importer/ImportStager.kt`, `assets/licencas`.
- **Teste no emulador:** SWF próprio, gerado para o teste, com texto, animação e clique; o mesmo dentro de `<object>`.
- **Risco:** a política de conteúdo tem `object-src 'none'` (`rt/SecurityHeaders.kt:31` e `37`); se o Ruffle troca a etiqueta antes do bloqueio: não confirmado, medir. A cobertura de ActionScript 3 é parcial. A IA não deve baixar jogos de terceiros.
- **Esforço:** P/M.
- **Fontes:** https://github.com/ruffle-rs/ruffle/wiki/Using-Ruffle · https://ruffle.rs/downloads

## 9. Perfil automático do aparelho que vira decisão
- **Passa a conseguir:** `Quil.hardware.tier()` devolve faixa (básico, médio, alto), motivo e escolhas prontas: resolução de render, quadros por segundo, threads, tamanho de modelo que cabe na memória e motor de IA.
- **Já existe:** medidas ricas em `rt/HardwareProfile.kt` (com `recommendedThreads`), recomendação de motor para ONNX em `rt/AcceleratorReport.kt:210` e `hardware.watchThermal`. Falta a decisão geral: faixa do aparelho, gráficos e tamanho de modelo.
- **Mecanismo:** `androidx.core:core-performance:1.0.0` (5 KB, Apache-2.0) informa a Media Performance Class (0 quando o fabricante não declara; é o caso comum, então serve de sinal, não de base). Somar RAM livre, núcleos, Vulkan, microteste curto guardado por versão e estado térmico. O usuário pode trocar a faixa em Ajustes e por app.
- **Arquivos:** `rt/HardwareProfile.kt`, `rt/HardwareModule.kt`, `ui/SettingsScreen.kt`, `sdk/40-hardware.js`.
- **Teste no emulador:** função pura com tabelas de entrada em JVM; no emulador deve cair em "básico" ou "médio" com o motivo escrito.
- **Risco:** faixa errada piora app bom: sempre mostrar a causa e permitir trocar.
- **Esforço:** P.
- **Fontes:** https://developer.android.com/topic/performance/performance-class

## 10. Modo sofá: o que soma ao plano
- **Passa a conseguir:** navegar pela Central e por qualquer app só com o controle, e sair sempre pelo mesmo gesto.
- **Já existe:** `Quil.display.gamepad`. O código do app não tem nenhum tratamento de foco por direcional. **Armadilha:** com `display.gamepad` ativo, `rt/DisplayModule.kt:119-131` consome **todo** botão, inclusive Guia e B.
- **Mecanismo:**
  - Verificar o gesto reservado (Guia, ou Select+Start por 600 ms) **antes** de `deliverKey`.
  - O mapa padrão do Android converte botão não consumido: A vira centro do direcional, B vira Voltar, **Guia vira Home**. Fora do Quil, o Guia vai para a tela inicial do aparelho e o app não recebe; dentro do Quil é preciso consumir.
  - Direcional chega por tecla **ou** por eixo HAT: tratar os dois. Controles no estilo Switch trocam a letra impressa, não o código.
  - Para apps que não conhecem controle: navegação espacial por foco no WebView, com botão A enviando clique.
- **Arquivos:** `RunnerActivity.kt`, `rt/DisplayModule.kt`, `ui/HomeScreen.kt`, `ui/HomeLibrary.kt`.
- **Teste no emulador:** `adb shell input gamepad keyevent 110` (Guia); controle virtual com eixos por `adb shell uinput -`, com identificação de um controle comum.
- **Risco:** alguns controles nunca entregam o Guia ao app: manter Select+Start. Jogo que use Select+Start: tempo de pressão e ajuste por app.
- **Esforço:** M.
- **Fontes:** https://developer.android.com/games/sdk/game-controller/controller-input · https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/data/keyboards/Generic.kcm

## 11. Importar por conteúdo e embrulhar em app
- **Passa a conseguir:** o mesmo botão "Importar" aceita `.py`, `.js`, `.ts`, `.wasm`, `.ipynb`, `.md`, `.gguf`, `.onnx`, `.sql`, vídeo, áudio, `.7z`, `.tar.xz` e `.rar`, e cria um app que **executa** ou abre aquilo com o motor que já existe.
- **Já existe:** o seletor já aceita qualquer arquivo; Python, Node, WASM, TypeScript, SQL, ONNX e GGUF já rodam. `importer/ImportStager.kt` só distingue ZIP de HTML. `rt/Archives.kt:43-49` reconhece 7z e xz só para recusar.
- **Mecanismo:** detector por assinatura (não pela extensão) → adaptador → página-embrulho gerada, com o arquivo original intacto. `org.apache.commons:commons-compress:1.28.0` (1,1 MB, Apache-2.0) e `org.tukaani:xz:1.13` (165 KB) para 7z e xz; RAR com `com.github.junrar:junrar:8.1.2`, sob a licença do UnRAR: uso e distribuição livres, mas não é licença de código aberto comum e proíbe usar o código para criar um compactador RAR; decisão do dono. Os filtros do manifesto (linhas 171-206) precisam dos tipos novos para "Abrir com".
- **Arquivos:** `importer/FormatSniffer.kt` e `importer/Wrappers.kt` (novos), `ImportStager.kt`, `rt/Archives.kt`, `AndroidManifest.xml`.
- **Teste no emulador:** JVM com uma amostra mínima por formato; no aparelho, importar um `.py` e ver a saída.
- **Risco:** importar não pode executar; só ao abrir, com as permissões revisadas. Aplicar em 7z e RAR os limites que o ZIP já tem contra bomba e caminho que escapa. Filtro `*/*` amplo demais polui o "Abrir com".
- **Esforço:** M.
- **Fontes:** https://commons.apache.org/proper/commons-compress/ · https://repo1.maven.org/maven2/com/github/junrar/junrar/

## 12. DOS, .bat, .img e .iso no v86 que já está embutido
- **Passa a conseguir:** rodar programas `.exe` e `.com` de DOS, `.bat` de verdade, disquetes e CDs antigos, sem internet. É a resposta honesta a ".exe" que não depende de licença nem de ARM64.
- **Já existe:** v86 com `seabios.bin` e `vgabios.bin` em `assets/linux/`, hoje usado só com terminal de texto para o Alpine (`worker.js`, `vm.js`).
- **Mecanismo:** o v86 (BSD-2-Clause) emula VGA/SVGA, Sound Blaster 16, disquete e CD, e monta uma ISO a partir de arquivos. Acrescentar tela em canvas, teclado, mouse e som, e ligar com FreeDOS. Uma imagem de disquete do FreeDOS usada pelo próprio v86 tem 0,7 MB. O arquivo importado entra como segundo disco; o `.bat` é chamado por `AUTOEXEC.BAT`. Também sobem Windows 1 a 2000 se o usuário tiver a imagem.
- **Arquivos:** `assets/linux/worker.js`, `vm.js`, página nova de tela, `importer/`, `assets/licencas`.
- **Teste no emulador:** `.com` escrito no teste que imprime uma frase; `.bat` com `IF` e `GOTO`; ISO gerada no teste.
- **Risco:** 32 bits e lento: serve a DOS e a programas leves. Programa Win32 atual **não** roda aqui; dizer isso na tela. FreeDOS é GPL: incluir a oferta do código-fonte e conferir a licença de cada utilitário da imagem.
- **Esforço:** M.
- **Fontes:** https://github.com/copy/v86 · https://github.com/copy/v86/blob/master/docs/dos.md · https://www.freedos.org/download/

## 13. Compositor de sobreposição: regras que evitam falhas
- **Passa a conseguir:** ilha, painel, bolha e filtro ao mesmo tempo, sem sumir ao girar nem travar o toque do aparelho.
- **Já existe:** `rt/FloatingService.kt`, com uma janela, três tamanhos e só arrasto. O plano (frente 5) cria os componentes.
- **Mecanismo (o que soma):**
  - Desde o Android 12, toque que atravessa uma sobreposição é **bloqueado** se a opacidade passar de 0,8. Filtro de tela: no máximo 0,8, ou janela do serviço de acessibilidade.
  - Recalcular ao girar: `sizePx` (linha 216) só roda ao criar e ao trocar de tamanho; não há `onConfigurationChanged`.
  - Ilha alinhada ao recorte com `DisplayCutout.getBoundingRects`, uma janela só do tamanho do conteúdo.
  - Uma janela por componente; o WebView fica só no painel, a ilha é nativa, para gastar pouca memória.
  - Alternativa ao arrasto para TalkBack e controle: mover por botões.
  - "Interpolador de tela" real (gerar quadros de outro app) não tem API pública: declarar como limite, não simular.
- **Arquivos:** `rt/FloatingService.kt`, `rt/ControlCenterModule.kt`.
- **Teste no emulador:** girar com a janela na borda; filtro a 0,79 e a 0,85 conferindo "Untrusted touch" no logcat.
- **Risco:** desligar a proteção de toque só por depuração em testes; nunca pedir isso ao usuário.
- **Esforço:** M.
- **Fontes:** https://developer.android.com/about/versions/12/behavior-changes-all · ideias em https://github.com/agupta07505/SmartIsland (GPL-3.0: sem copiar código)

## 14. `Quil.ar.session` com cena three.js
- **Passa a conseguir:** uma IA escreve AR em cerca de 20 linhas: abre a sessão, recebe pose e planos, desenha com three.js. Sem ARCore, a mesma cena continua com câmera e sensores.
- **Já existe:** `Quil.ar.status` e `measure` (`ArActivity.kt`, `rt/ArModule.kt`, `com.google.ar:core:1.57.0`). A frente 10 cria `Quil.ar.view` e a queda.
- **Mecanismo:** WebXR não existe no WebView (MDN), então a AR precisa vir do nativo. O ARCore desenha a câmera numa superfície atrás do WebView transparente; por quadro, enviar **só** as matrizes de vista e projeção em mensagem binária pequena, nunca imagem nem JSON. Métodos: toque → plano (`hitTest`), âncora, luz. Nível de queda: ARCore → giroscópio com `getUserMedia` → marcador com AR.js (MIT) ou imagem com MindAR 1.2.5 (MIT, sem novidade desde 06/2024). Expor também como `navigator.xr` é possível, mas grande: deixar fora.
- **Arquivos:** `ArActivity.kt` ou camada no `RunnerActivity.kt`, `rt/ArModule.kt`, `sdk/30-android.js`, modelo pronto na skill.
- **Teste no emulador:** a queda por sensores já dá para testar. ARCore no emulador x86_64 é documentado pelo Google com câmera traseira `virtualscene` e o APK de emulador do ARCore 1.58.0 (101,5 MB): exige um AVD próprio e autorização para baixar. `Session.setPlaybackDatasetUri` repete uma gravação e daria teste estável; no emulador: não confirmado.
- **Risco:** atraso entre câmera e desenho (WebView e superfície não são sincronizados): medir. CameraX e ARCore não podem disputar a câmera.
- **Defeito a corrigir junto:** `ArActivity.kt:176-178` descarta a sessão sem `close()`.
- **Esforço:** M (queda e pose), G (âncoras, luz e imagens).
- **Fontes:** https://developers.google.com/ar/develop/java/emulator · https://developers.google.com/ar/develop/java/recording-and-playback/developer-guide · https://github.com/AR-js-org/AR.js · https://github.com/hiukim/mind-ar-js

## 15. Login pelo Auth Tab e perfil local com biometria
- **Passa a conseguir:** login por provedor sem perder o retorno para o app e, para quem não quer servidor, "entrar" num perfil local protegido por digital.
- **Já existe:** OAuth com PKCE por Custom Tabs (`accounts/OAuthActivities.kt:28`, `accounts/OAuthGateway.kt`), cofre em `rt/SecretVault.kt`, confirmação por digital ou PIN em `rt/AuthModule.kt` (`auth.confirm`).
- **Mecanismo:** `androidx.browser:browser:1.10.0` (282 KB; projeto em 1.8.0). `AuthTabIntent` devolve o resultado direto por `ActivityResultLauncher`, aceita esquema próprio sem verificação de domínio e cai sozinho para Custom Tabs onde não houver suporte (Chrome 137 ou mais novo). Perfil local: hoje `auth.confirm` só devolve verdadeiro ou falso; usar `BiometricPrompt.CryptoObject` com chave do Keystore para que os dados do perfil só abram com a digital.
- **Arquivos:** `accounts/OAuthActivities.kt`, `accounts/OAuthGateway.kt`, `sdk/45-accounts.js`.
- **Teste no emulador:** provedor falso no servidor local; digital por `adb emu finger touch 1`.
- **Risco:** retorno por `https` exige domínio do dono. Perfil local não é conta: não sincroniza e some sem backup; escrever isso.
- **Esforço:** P/M.
- **Fontes:** https://developer.chrome.com/docs/android/custom-tabs/guide-auth-tab

## 16. PWA e site viram app; atalhos e "Compartilhar com"
- **Passa a conseguir:** importar um PWA mantém nome, ícone, cor, orientação e atalhos; um app do Quil recebe texto, imagem e link vindos de qualquer outro app.
- **Já existe:** `quil.json`, atalho fixado (`rt/Shortcuts.kt:34`). Não há atalho dinâmico nem alvo de compartilhamento por app.
- **Mecanismo:** ler `manifest.webmanifest` e preencher o que o `quil.json` não trouxer (`name`, `icons`, `theme_color`, `display`, `orientation`, `shortcuts`, `share_target`). `ShortcutManagerCompat.pushDynamicShortcut` com categoria de compartilhamento cria a entrada direta por app; a entrega usa `Quil.app.onLaunch`, que já existe.
- **Arquivos:** `importer/`, `manifest/`, `rt/Shortcuts.kt`, `rt/LaunchActions.kt`, `AndroidManifest.xml`, `res/xml/shortcuts.xml`.
- **Teste no emulador:** `adb shell am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT teste` e escolha do app.
- **Risco:** limite de atalhos por aplicativo: mostrar os mais usados. Service worker de PWA não tem a mesma vida aqui: avisar.
- **Esforço:** P/M.
- **Fontes:** https://www.w3.org/TR/appmanifest/ · https://developer.android.com/training/sharing/direct-share-targets

## 17. Picture-in-Picture
- **Passa a conseguir:** vídeo, cronômetro, mapa ou chamada continuam numa janelinha ao sair do app, sem permissão de sobreposição.
- **Já existe:** só a leitura do estado em `rt/DisplayModule.kt:104`. Não há entrada em PiP.
- **Mecanismo:** `supportsPictureInPicture`, `PictureInPictureParams` com proporção, `setAutoEnterEnabled` (Android 12), `setSourceRectHint` e até alguns botões por `RemoteAction`. `androidx.core:core-pip:1.0.0-beta01` (44 KB) é opcional; a API da plataforma basta.
- **Arquivos:** `AndroidManifest.xml`, `RunnerActivity.kt`, `rt/DisplayModule.kt`, `sdk/30-android.js`.
- **Teste no emulador:** entrar, sair, tocar em ação e girar; captura.
- **Risco:** dentro do PiP não há foco para digitar; interface precisa de versão compacta, avisada por evento. Conferir convívio com o ícone de tela cheia da frente 1.
- **Esforço:** P/M.
- **Fontes:** https://developer.android.com/develop/ui/views/picture-in-picture

## 18. Resposta pela notificação, ícone do app e mídia ao vivo
- **Passa a conseguir:** responder uma mensagem digitando na própria notificação, ver o ícone do app criado (e não só o do Quil) e reagir na hora em que a música muda.
- **Já existe:** em `rt/Notifier.kt`: canais, até 3 botões, imagem grande, conversa, progresso, grupo e rota. **Faltam** o texto digitado no botão e o ícone próprio (`setLargeIcon`). `controlcenter.media.list` é consulta pontual, então uma ilha de música teria de consultar em laço.
- **Mecanismo:** `RemoteInput` nos botões, com o texto entrando na fila por app que já existe; `setLargeIcon` com o ícone do app; `controlcenter.media.watch` com `MediaController.Callback`, capa reduzida e posição.
- **Arquivos:** `rt/Notifier.kt`, `rt/ControlCenterModule.kt`, `rt/QuilNotificationListener.kt`.
- **Teste no emulador:** UiAutomator abre a gaveta e responde; sessão de mídia falsa criada pelo teste.
- **Risco:** o `PendingIntent` da resposta precisa ser mutável: usar intent explícito. Capa de outro app é dado de terceiros: não guardar.
- **Esforço:** P/M.
- **Fontes:** https://developer.android.com/develop/ui/views/notifications/build-notification

## 19. Widgets por instância, imagem de canvas e prévia
- **Passa a conseguir:** dois widgets do mesmo app com conteúdos diferentes (São Paulo e Lisboa), visual livre desenhado em canvas e prévia real na lista de widgets.
- **Já existe:** `rt/Widgets.kt`. O conteúdo é guardado por app (linhas 24-28), então todos os widgets do app ficam iguais. A frente 6 cria modelos e central.
- **Mecanismo:** chave `appId + widgetId`; escolha do modelo na tela de configuração; `Quil.widgets.image(id, canvas)` com PNG reduzido ao tamanho do widget; `TextClock` e `Chronometer` para hora viva sem acordar o app; `setWidgetPreview` no Android 15 (cerca de 2 chamadas por hora). `glance-appwidget` 1.2.0 não é necessário: `RemoteViews` basta. RemoteCompose ainda está em alfa: esperar.
- **Arquivos:** `rt/Widgets.kt`, `res/xml/quil_widget_info.xml`, tela nova, `sdk/30-android.js`.
- **Teste no emulador:** dois widgets do mesmo app com textos diferentes, depois reinício do aparelho.
- **Risco:** migrar o conteúdo antigo por app como valor inicial. Teto de memória do bitmap: calcular antes de enviar.
- **Esforço:** M.
- **Fontes:** https://developer.android.com/develop/ui/compose/glance/generated-previews · https://developer.android.com/reference/android/widget/RemoteViews

## 20. Áudio em segundo plano com MediaSession
- **Passa a conseguir:** tocador de música, rádio, podcast ou audiolivro com tela apagada, botões do fone, tela de bloqueio e Android Auto como passo futuro.
- **Já existe:** `Quil.media` e `background.keepAlive`. Não há MediaSession; o áudio depende do WebView vivo.
- **Mecanismo:** `androidx.media3:media3-session:1.11.2` (931 KB) e `media3-exoplayer:1.11.2` (1,7 MB), Apache-2.0. `MediaSessionService` toca a fila enviada pelo app; a página só comanda e recebe eventos. Resolve também a regra de áudio de fundo do Android 17.
- **Arquivos:** `rt/PlayerService.kt` e `rt/PlayerModule.kt` (novos), manifesto (`mediaPlayback`), `sdk/30-android.js`.
- **Teste no emulador:** WAV gerado; `adb shell cmd media_session dispatch pause`; tela apagada.
- **Risco:** arquivo do app fica em `https://<id>.invalid`: precisa de `DataSource` que use o mesmo resolvedor de caminhos, com as mesmas barreiras.
- **Esforço:** M.
- **Fontes:** https://developer.android.com/media/media3/session/background-playback · https://developer.android.com/jetpack/androidx/releases/media3

## 21. Fala local: transcrição e detecção de voz sem internet
- **Passa a conseguir:** ditado, legendas, comandos e agente de voz em português, sem nuvem e sem depender do serviço do fabricante.
- **Já existe:** `rt/SpeechModule.kt`, que usa o `SpeechRecognizer` do sistema, e o ONNX Runtime 1.32.0.
- **Mecanismo:** `sherpa-onnx` 2.0.4 (Apache-2.0). AAR do GitHub: 58 MB com todas as ABIs, ou 42 MB com ONNX Runtime estático; não está no Maven Central. Modelos importados pelo usuário: Silero VAD 0,6 MB; Whisper tiny 111 MB e base 198 MB (compactados, com variantes); Parakeet v3 int8 466 MB. Alternativa: whisper.cpp 1.9.6 (MIT; tiny 75 MB, cerca de 273 MB de RAM).
- **Voz sintética em português:** há vozes Piper pt_BR (faber 64 MB, 20 MB em int8; dados CC0). **Atenção:** a partir da linha 2.0 o sherpa-onnx removeu o espeak-ng; a voz passa a exigir léxico ou fonemas prontos. Léxico em português: não confirmado. Usar espeak-ng traria GPL-3.0.
- **Arquivos:** `app/libs`, `rt/SpeechLocalModule.kt` (novo), processo isolado no molde de `rt/OnnxSandbox.kt`, `sdk/15-ai.js`.
- **Teste no emulador:** WAV fixo com frase conhecida, sem microfone.
- **Risco:** duas cópias do ONNX Runtime no APK se conflitarem: preferir a variante estática e conferir símbolos. RAM em aparelho básico: usar a proposta 9.
- **Esforço:** M/G.
- **Fontes:** https://github.com/k2-fsa/sherpa-onnx/releases · https://github.com/ggml-org/whisper.cpp

## 22. Gatilhos do aparelho para automação
- **Passa a conseguir:** "quando conectar no carregador", "ao chegar em casa", "ao plugar o fone", "ao entrar neste Wi-Fi" → roda uma ação do app. É o que Tasker e MacroDroid fazem; o mecanismo interno deles não foi pesquisado.
- **Já existe:** agenda por horário com condições de carga e rede (`rt/Scheduler.kt:191-205`), scripts com o app fechado (`rt/ScriptJobs.kt`) e eventos de rede, bateria e áudio **com o app aberto** (`rt/SystemModule.kt:49`). Falta o evento disparar com o app fechado.
- **Mecanismo:** `JobScheduler` com a condição como gatilho (carga, rede), receptor registrado no serviço ativo para fone e Bluetooth, `ConnectivityManager` com `PendingIntent` para rede, `GeofencingClient` ou `addProximityAlert` para lugar. Regra declarada no manifesto e ligada pelo usuário, com histórico.
- **Arquivos:** `rt/Scheduler.kt`, `rt/ScriptJobs.kt`, `rt/LaunchActions.kt`, tela de automações.
- **Teste no emulador:** `adb shell dumpsys battery set ac 1`, `adb emu geo fix`, `svc wifi`.
- **Risco:** localização em segundo plano exige justificativa na loja: separar em fase própria. Economia de bateria do fabricante atrasa: mostrar "última execução".
- **Esforço:** M.
- **Fontes:** https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work

## 23. Toque fora do app: o que soma ao roteiro do plano
- **Passa a conseguir:** repetir toques, rolar e preencher em outros apps, com roteiro visível e botão Parar.
- **Já existe:** `rt/QuilAccessibility.kt` só bloqueia a tela. A frente 3 cria serviço separado e roteiro fixo, que é o desenho certo.
- **Mecanismo (o que soma):** `dispatchGesture` com confirmação de término; alvo por texto ou identificador (`findAccessibilityNodeInfosByText`) antes de coordenada, para sobreviver a outra resolução; condição de espera ("até aparecer X"), sem laço livre.
- **Limites que definem o texto da tela:** a política da Play proíbe planejar e executar ações de forma autônoma pela acessibilidade, mas aceita roteiro determinístico; exige aviso com consentimento, declaração e vídeo. Fontes secundárias dizem que o modo de Proteção Avançada do Android 17 bloqueia serviços que não sejam ferramenta de acessibilidade. **Portanto a IA pode escrever o roteiro, mas não decidir o próximo toque durante a execução.**
- **Arquivos:** serviço novo, `res/xml/`, painel do usuário.
- **Teste no emulador:** app-alvo do próprio teste; interromper por Parar, bloqueio de tela, troca de app e revogação.
- **Risco:** o mais alto da lista em abuso e em loja. Recusar campo de senha e apps financeiros.
- **Esforço:** M.
- **Fontes:** https://support.google.com/googleplay/android-developer/answer/10964491 · https://developer.android.com/reference/android/accessibilityservice/AccessibilityService

## 24. IA local que vê imagens
- **Passa a conseguir:** app que descreve foto, lê recibo ou responde sobre a câmera, sem internet.
- **Já existe:** `Quil.llm` só com texto.
- **Mecanismo:** `libmtmd`, do próprio llama.cpp, aceita imagem e áudio com um segundo arquivo (`mmproj`). A pasta não está na cópia embutida (`native/llama.cpp`), então é preciso atualizar ou completar as fontes. Licença MIT. Alternativa: LiteRT-LM 0.21.0 (Apache-2.0, 9,5 MB), com CPU, GPU, NPU, visão e ferramentas, em formato próprio; ABIs e uso no emulador: não confirmado.
- **Arquivos:** `native/llama.cpp`, `cpp/CMakeLists.txt`, `cpp/quil_llm.cpp`, `rt/LlmModule.kt`, `rt/LlmSandbox.kt`.
- **Teste no emulador:** modelo de visão pequeno em CPU, imagem com texto grande; prova de funcionamento, não de velocidade.
- **Risco:** memória; dois arquivos que precisam combinar (conferir antes de carregar). Atualizar o llama.cpp mexe no backend Vulkan já testado.
- **Esforço:** G.
- **Fontes:** https://github.com/ggml-org/llama.cpp/blob/master/docs/multimodal.md · https://github.com/google-ai-edge/LiteRT-LM

## 25. Sessão de GPU persistente para engines próprias
- **Passa a conseguir:** criar engine de IA, física ou imagem que roda muitos passos por segundo: buffers e pipelines ficam na GPU entre chamadas.
- **Já existe:** `compute.vulkanRun`, `openclRun` e `gpuRun` (`rt/GpuSandbox.kt`, `rt/HardwareModule.kt`). O processo, o contexto e o SPIR-V compilado já ficam entre chamadas. O que se repete a cada passo: criar os buffers, montar o programa ou pipeline (`GpuSandbox.kt:170-242`, `quil_vk.c:304`) e copiar entrada e saída por arquivos temporários (`rt/HardwareModule.kt:278` em diante). Isso pesa em laços de muitos passos; o custo exato não foi medido.
- **Mecanismo:** `compute.open()` → `buffer`, `pipeline`, `dispatch` em lote, `read`, `close`, com cota de memória e tempo por lote no processo isolado; memória compartilhada (`SharedMemory`, API 27) para entrada e saída. Antes disso, um passo barato: modelo de WebGPU na skill com detecção (`navigator.gpu`), que o MDN espelha do Chrome 121 no WebView e depende do aparelho; no emulador: não confirmado.
- **Arquivos:** `rt/GpuSandbox.kt`, `cpp/quil_vk.c`, `rt/HardwareModule.kt`, `sdk/10-compute.js`.
- **Teste no emulador:** 1.000 passos com e sem sessão, comparando resultado bit a bit e tempo; Vulkan por software no emulador prova correção, não desempenho.
- **Risco:** shader que trava derruba o driver: manter no processo isolado e reiniciar. Vazamento entre apps: uma sessão por app.
- **Esforço:** G.
- **Fontes:** https://developer.android.com/ndk/guides/graphics/getting-started · https://github.com/mdn/browser-compat-data/blob/main/api/GPU.json

---

## À parte: exige hardware real, conta do dono ou decisão de licença

### Decisão de licença ou de tamanho
| Item | O que daria | O que decidir |
|---|---|---|
| Boxedwine 26R2 | Programas Windows de 16 e 32 bits (Wine 11, 32 bits) dentro do WebView; ganha com a proposta 2 | GPL-2.0; pacote web de 117,5 MB, ou 96,7 MB na variante TinyCore. Android não é citado pelo projeto: não confirmado |
| js-dos 8.5.4 | Jogos de DOS prontos em `.jsdos` | GPL-2.0; a proposta 12 cobre o essencial sem ela |
| Winlator 11.3.0 com Box64 0.4.4 | Windows de 64 bits em aparelho ARM64 | LGPL-2.1 e MIT; só funciona em ARM64 real; projeto grande |
| GeckoView 162 | Segundo motor de renderização | MPL-2.0; 91,8 MB só em arm64-v8a, 245 MB completo; x86 de 32 bits parou na 144 |
| Termux:X11 e Termux:GUI | Janelas do Linux | GPL-3.0; usar só a ideia. noVNC 1.7.0 (MPL-2.0) é o caminho mais leve |
| Voz pt_BR com espeak-ng | Fala natural sem depender do sistema | espeak-ng é GPL-3.0 (proposta 21) |
| junrar 8.1.2 | Abrir `.rar` | Licença do UnRAR (proposta 11) |
| SceneView 4.82.1 e Filament 1.82.0 | 3D nativo em AR | Apache-2.0, mas pedem compileSdk 37 e Kotlin 2.3; não subir por isso agora |

### Conta ou ação do dono
- **Login Google por código** (`device flow`): precisa de cliente do tipo "TV" no console do dono; só alguns escopos (perfil, `drive.file`, `drive.appdata`, YouTube). Fonte: https://developers.google.com/identity/protocols/oauth2/limited-input-device
- **Declaração de acessibilidade na Play**, com vídeo (proposta 23), e justificativa de localização em segundo plano (proposta 22).
- **Domínio próprio** para retorno de login por `https` (proposta 15).
- **Autorização para baixar** o APK do ARCore para emulador, 101,5 MB (proposta 14), e a imagem do FreeDOS (proposta 12).

### Hardware real
- AR com superfície e luz reais; atraso entre câmera e desenho.
- Botão Guia de cada modelo de controle; Bluetooth e USB de controle.
- NPU (NNAPI, QNN), ganho real de Vulkan e consumo térmico.
- Chip de Live Update nas interfaces dos fabricantes.
- Alcance da URL local entre dois aparelhos na mesma rede.

## O que esta pesquisa não cobriu
Mecanismos internos de Capacitor, Tauri Mobile, Hermit, Layla, KWGT/Kustom, Tasker e MacroDroid, a licença do WebContainers, e as ABIs de LiteRT-LM e ExecuTorch não foram verificados. Nada deve ser atribuído a eles com base neste documento.
