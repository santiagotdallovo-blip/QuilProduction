# Decisões de arquitetura

Cada decisão: contexto, decisão, alternativas recusadas, consequências. As antigas estão no código e em `docs/`.

## AD-001 — Termux interno com proot na identidade do Quil (29/11/2026)

**Contexto.** O proprietário quer criar e executar programas que dependeriam do Termux sem o app Termux. O Android 10+
proíbe `execve` de arquivos gravados pelo app (W^X para targetSdk ≥ 29); só os arquivos `lib*.so` instalados do APK
(`nativeLibraryDir`) podem ser executados. Os pacotes do Termux têm o caminho `/data/data/com.termux/files/usr` gravado
dentro (RUNPATH, scripts, configuração do apt/dpkg).

**Decisão.** `proot` 5.1.107 (pacote do Termux) vai no APK como `libquilproot.so`, com o carregador como
`libquilprootloader.so`. O proot traduz caminhos e troca cada `execve` do programa pelo carregador, que mapeia o
executável (o Android permite mapear com PROT_EXEC; não permite `execve`). O bootstrap oficial do Termux
(`bootstrap-<arch>.zip`, SHA-256 conferido) vai como `libquiltermuxboot.so` e é extraído na primeira vez para a pasta do
app. A raiz vista pelos programas é uma pasta vazia com só: `/system`, `/apex`, `/vendor` (e parentes), `/proc`, `/sys`,
dispositivos escolhidos em `/dev`, o `usr` do app em `/data/data/com.termux/files/usr` (e `/usr`, `/bin`, `/etc`,
`/lib`, `/tmp`, `/var`) e a pasta pessoal do app em `/data/data/com.termux/files/home` e `/home`.

**Por app, não compartilhado.** Cada app tem o próprio `usr` (~90 MB descomprimido + pacotes). Com um `usr`
compartilhado, um app poderia trocar o `bash` ou o `python` e executar código com a pasta de outro app montada.

**Rede.** Sem a permissão `network.internet` em Permitir, um filtro seccomp (instalado entre o fork e o exec, vale para
o proot e todos os descendentes, e o kernel aplica mesmo que o proot seja enganado) recusa `socket(AF_INET/AF_INET6)`
com EACCES, e `/dev/socket/dnsproxyd` não é montado (sem consultas DNS). Com a permissão, os programas alcançam a
internet, a rede local e serviços deste aparelho (o Android não deixa filtrar por destino num processo nativo).

**Sempre.** O filtro também recusa `openat2` e `io_uring_setup` (ENOSYS), que o proot não traduziria; `/dev/binder`
não é montado.

**Alternativas recusadas.**
- APK companheiro com UID próprio: mais seguro, recusado pelo proprietário.
- Processo isolado do Android: não alcança arquivo nenhum, logo não há `usr` gravável; inviável para o Termux.
- `linker64 <programa>` + LD_PRELOAD do termux-exec (modo da versão da Play do Termux): não resolve o caminho
  `/data/data/com.termux` gravado nos pacotes.
- Recompilar os pacotes para o prefixo do Quil: milhares de pacotes; perderia o repositório oficial.

**Consequências e riscos (documentados ao usuário na confirmação).** O proot não é fronteira de segurança: um programa
mal-intencionado pode contorná-lo e agir com a identidade do Quil (ler dados de todos os apps do Quil e usar as
permissões do Android dadas ao Quil). Por isso: só com `termux` em Permitir (não "só desta vez"), confirmação explícita
na primeira vez por app, e a recomendação de usar só com apps confiáveis. Chamadas de sistema passam pelo ptrace:
programas com muitas chamadas ficam mais lentos que no Termux; o cálculo roda na velocidade nativa.

## AD-002 — Bootstrap como biblioteca, não como asset (29/11/2026)

O zip dentro de `jniLibs/<abi>/` faz o pacote AAB levar ao aparelho só o da arquitetura dele (~30 MB em vez de ~128 MB
com as quatro). No APK universal (distribuição direta) as quatro vão juntas. O zip fica instalado em
`nativeLibraryDir` e é lido de lá (sem cópia).

## AD-003 — Backends do Termux (29/11/2026)

`external` (app Termux instalado, comportamento atual), `internal` (AD-001) e `linux` (máquina virtual v86 com a
compatibilidade de caminhos e `pkg → apk`, comportamento atual). Escolha automática para apps que declaram `termux`:
externo se instalado, senão interno. `linux` continua para apps que declaram `linux` e por escolha explícita.

## AD-004 — Atalhos da raiz falsa como links e ambiente limpo (30/11/2026, 4.5.1)

Medido: montar `usr` duas vezes no proot (no caminho do Termux e em `/usr`, `/lib`...) faz o proot devolver o caminho
curto ao programa; o linker do Android põe executáveis de `/data` e `/tmp` no namespace isolado "system" do
`ld.config.txt` e recusa bibliotecas fora de `/data` — só programas em `bin/` funcionavam. Decisão: uma única montagem
de `usr`; `/usr`, `/bin`, `/etc`, `/lib`, `/share`, `/tmp`, `/var` e `/home` são links simbólicos na raiz falsa. As
variáveis que só o proot usa (`LD_LIBRARY_PATH`, `PROOT_*`) são retiradas pelo `env` do sistema antes do programa (mesmo
pid; uma troca de programa a mais por comando). Alternativa recusada: `LD_LIBRARY_PATH=$PREFIX/lib` para todos —
quebraria programas do `/system` que carregariam bibliotecas do Termux.

## AD-005 — Bloquear a tela por administrador do aparelho, não por acessibilidade (30/11/2026, 4.5.1)

`DevicePolicyManager.lockNow` com um administrador de UMA política (`force-lock`), ativado pelo usuário. Alternativa
recusada: serviço de acessibilidade (`GLOBAL_ACTION_LOCK_SCREEN`), que manteria a digital, mas daria ao Quil a leitura de
tudo o que aparece na tela — risco muito maior que o benefício. Consequência: o Android pode exigir o PIN depois do
bloqueio; desinstalar o Quil exige desligar o administrador antes (o Android oferece).
## AD-006 — V5: o app Termux deixa de existir para o Quil (30/11/2026)

A ordem V5 §06 exige o mesmo comportamento com ou sem o Termux instalado. Removidos: `RUN_COMMAND` do manifesto, o
`<queries>` de `com.termux` (o Quil nem consegue saber se ele está instalado no Android 11+), o receptor de resultados,
o cliente, `termux.open`, o túnel e o agendamento pelo app Termux. Os nomes `termux.*` ficam como adaptador para os
motores do Quil (`backend: 'external'` vale como `'auto'`; provedor de túnel `'termux'` vira o padrão). Garantido por
teste estático (`TermuxIndependenceTest`). Custo: comandos agendados no app Termux por apps antigos não rodam mais
(o Quil registra e indica `script.engine`).

## AD-007 — V5: Modo de código confiável para o Linux nativo (30/11/2026)

O proot não é fronteira de segurança e não existe fronteira real por processo dentro do mesmo UID com a raiz em
`/data` (processo isolado não abre arquivos de app por caminho; medido nas versões 4.x). Por isso (V5 §09) o Linux
nativo só existe com um modo global, desligado por padrão, que SÓ a tela Ajustes liga (sem método da ponte), com aviso
permanente na tela inicial, mais a permissão `termux` em Permitir e a confirmação por app (opcional: a cada execução).
Desligado, tudo cai nos motores isolados (máquina virtual v86, Python/Node em `isolatedProcess`). Desligar encerra todos
os programas do Linux nativo. Quem vinha da 4.5.x com apps no Termux interno passa a usar a máquina virtual até ligar o
modo (sem ativação automática, exigência da ordem).

## AD-008 — V5: processo selado pelo kernel para o modo offline estrito (30/11/2026)

As 4 barreiras de WebRTC tentadas na 4.2/4.3 eram dentro do processo do Quil. A 5ª: um processo `:selado` que instala,
no início do `Application.onCreate`, um filtro seccomp com TSYNC (todas as threads, sem volta) recusando
`socket(AF_INET/AF_INET6/AF_PACKET)` e `connect()` (este último fecha o DNS pelo netd, que usa socket local). Medido
(NetSealTest): controle 5 UDP + 4 TCP da página, selado 0/0; Java e DNS com EACCES. Os apps em modo estrito abrem
nesse processo (`RunnerActivitySealed`). Consequências aceitas e escritas: armazenamento web por processo (por isso
apps antigos não mudam sozinhos); Room com invalidação entre processos; no processo selado a porta de permissões nega
rede, janela flutuante, tela inicial, widgets de outros apps, segundo plano e VPN; a manutenção (limpeza, diagnóstico)
só roda no processo principal; dados web de app removido são apagados por um serviço dentro do processo selado.
x86 de 32 bits fica sem o modo (o filtro não distingue o tipo de socket pelo `socketcall`).

## AD-009 — V5: revisão do AD-005 — bloqueio pela acessibilidade, medido (30/11/2026)

Medido (K15, Android 17 com PIN e digital): depois do `lockNow` do administrador o Android marca
`strongAuthRequired=0x2` e a digital não desbloqueia; o botão liga/desliga e `GLOBAL_ACTION_LOCK_SCREEN` ficam em
`0x0` e a digital desbloqueia. O argumento do AD-005 ("a acessibilidade daria ao Quil a leitura de tudo o que aparece
na tela") estava exagerado: um serviço só recebe o que declara. O serviço do Quil não pede tipos de evento e declara
`canRetrieveWindowContent=false`; só executa a ação global de bloquear. Decisão: os dois métodos, escolha do app
(`method`), e `auto` prefere a acessibilidade (Android 9+). O administrador continua para Android 8 e para quem quer o
PIN obrigatório.

## AD-010 — Quadros binários na ponte (30/11/2026, 4.7.0)

Bytes grandes iam em base64 (+33%, CPU nos dois lados) e esbarravam no limite de 4 MB de texto por mensagem. Agora,
quando o WebView tem WEB_MESSAGE_ARRAY_BUFFER, o SDK manda um quadro `"QB" 1 0 | u32 cabeçalho | JSON | blocos` e os
parâmetros citam `{"$bin": i}`; a resposta volta no mesmo formato (o handler usa `ctx.blob`). Sem a capacidade, tudo
segue em base64 (mesmos handlers: `ctx.bytes` aceita os dois). Limite de quadro: 160 MB. Medido: 48 MB ida e volta em 1,2 s.

## AD-011 — Sonda NNAPI fora do processo isolado (30/11/2026)

A biblioteca do Android cai num processo isolado (K25). A sonda roda no processo `:acel`, não isolado, mas só executa o
modelo de teste fixo do Quil (nenhum código ou dado de app chega lá) e encerra o processo ao terminar. O relatório só
diz "NPU executou" com execução real conferida; SDKs de fabricante (QNN/ENN/NeuroPilot) ficam como presença.

## AD-012 — Gateway OAuth com handles opacos e segredos por destino (30/11/2026)

Authorization Code + PKCE S256 pelo navegador do sistema (padrão AppAuth: OAuthFlowActivity abre a Custom Tab e a fecha
no retorno), state/nonce de uso único, id_token conferido (RS256/ES256 pelo JWKS, iss, aud/azp, exp, iat, nonce). O app
recebe só o id da conta; `accounts.fetch` injeta o token. **Revisão depois da auditoria (mesmo dia): cada conexão pertence a UM app** (login, tokens e escopos próprios) — a versão inicial com conexão compartilhada e autorização por app deixava um app usar o token com escopos de outro; provedores propostos por app são do app e imutáveis (impressão SHA-256 na conexão); cliente HTTP sem redirecionamentos e com guarda de DNS. No cofre, o access token só pode sair para os hosts de API da
conta (+ userinfo e revogação) e o refresh token só para o servidor de token/revogação. Autorização por conta **e** por
app, com escopos; provedor proposto por app só entra com confirmação. Google usa o seletor de contas do Android e o
AuthorizationClient do Play services (sem client_id no APK: o Google identifica o Quil por pacote + SHA-1). Tokens fora
do backup (K30).

## AD-013 — LLM na GPU opcional e carregado sob demanda (30/11/2026)

O backend Vulkan do llama.cpp vira `libquilggmlvk.so` (nome que o carregador automático do ggml não pega) e só é aberto
quando o app pede `gpu`. Sem pedido, a lista de dispositivos do modelo é vazia (nem pesos, nem cache, nem operações vão
para a GPU) — o modo CPU de antes não muda e um driver ruim não o afeta. Gerador de shaders compilado no PC (MSVC) e
usado pelo CMake do Android (patch documentado em native/llama.cpp/ORIGEM.txt); ligado à libvulkan da API 28 (K29).

## AD-014 — Uma única matriz canônica, vistas geradas (17/12/2026, 4.8.0)

**Contexto.** O MASTER COMANDO V5 OMEGA (§01 item 3) manda reconciliar os arquivos de controle em "uma única matriz canônica e views
geradas". As tabelas de `MASTER-REQUIREMENTS.md` e o `IMPLEMENTATION-MATRIX.json` já tinham divergido (medido: V5-PERMS-LAYERS e
V5-RUNTIMES "TESTADO EM EMULADOR" no .md e PARCIAL no JSON; V5-DEPS/V5-EMU/V5-AUDIT "IMPLEMENTADO" no .md e outros estados no JSON; o
estado PARCIAL era usado por 12 linhas e não constava da lista de estados).

**Decisão.** `controle/IMPLEMENTATION-MATRIX.json` é a única fonte: 61 linhas históricas (V45-*, V5-*) com os ids, testes e histórico
preservados e 57 linhas do comando (`M-01…M-24`, `M-H01…M-H25`, `M-F01…M-F08`) com os campos exigidos (origem, build observado,
cenário, esperado e medido, componente, responsável, dependências, API, risco, custo, estado, testes, evidência, bloqueio, correção,
próximo passo) e as quatro lacunas separadas (o que a IA não descobre, o usuário não faz, o motor não executa, o Android/provedor/
licença/aparelho restringe). `tools/matriz.py` confere (ids únicos; estado na lista; TESTADO exige teste e evidência; BLOQUEADO exige
motivo, condição de desbloqueio e teste faltante; PARCIAL/PENDENTE exigem próximo passo; testes, arquivos e APIs citados existem) e gera
`MATRIZ-VISTA.md` e o bloco entre `<!-- MATRIZ:INICIO -->` e `<!-- MATRIZ:FIM -->` de `MASTER-REQUIREMENTS.md`. `PARCIAL` entrou na
lista de estados. `V45-TERMUX-EXTERNAL` passou a NÃO IMPLEMENTADO (superado pela independência do Termux, V5 §06).

**Alternativas recusadas.** Gerar o JSON a partir do .md (perde a estrutura e o vínculo com testes); manter duas tabelas à mão (a
divergência já aconteceu). **Consequência.** Mudar um estado é editar o JSON e rodar `python tools/matriz.py --vista`; um estado
"TESTADO EM EMULADOR" sem evidência não passa na conferência. Não é prova de que o requisito está certo: é prova de que o registro é
coerente e de que cada citação existe.

## AD-015 — Limites medidos no código, não escritos de cabeça (17/12/2026, 4.8.0)

**Contexto.** V5 §06 pede o inventário L01–L53 e a correção das divergências na mesma mudança que atualiza as APIs.
**Decisão.** `controle/LIMITES.json` guarda cada limite com a origem (Android, produto, hardware, provedor, licença ou técnica), como foi
verificado (teste, leitura do código ou documental), o valor real, as alternativas oferecidas e as constantes com arquivo e nome;
`tools/limites.py` avalia as constantes no Kotlin/JS, exige que os testes e as alternativas citados existam e que o texto do guia
(`references/limitations.md`) traga o valor. Divergências achadas e corrigidas no mesmo trabalho: corpo do servidor (2 MiB por padrão, até
16 MiB com `maxBody`; o guia dizia 16 MB), "WASM saída 4 MB" (o limite de 4 MiB é da máquina virtual Linux), limites do shell isolado,
limites em caracteres e não em KB. **Consequência.** Constante mudada sem atualizar o inventário falha na conferência; 9 limites ainda
não têm teste em cima do valor (aviso, não erro).

## AD-016 — Política nativa de janela: tela cheia, zoom e texto (17/12/2026, 4.8.0)

**Decisão.** Antes do primeiro desenho a janela já sabe se abre sem as barras (`display` no manifesto, escolha do usuário por app,
pedido do app em execução e o botão "Sair da tela cheia", do mais fraco ao mais forte); a página ocupa sempre a área segura (barras
quando visíveis, recorte da câmera e teclado) e `env(safe-area-inset-*)` vale 0 por desenho. A escala da página é fixa por padrão: só o
componente marcado (`data-quil-zoom`/`Quil.zoom.attach`) amplia. O texto segue a escala de fonte do Android por `textZoom`. BACK mantém o
significado de sempre (voltar na página ou fechar a tela), não sai da tela cheia.
**Medido que decidiu o desenho.** `setSupportZoom(false)` sozinho NÃO impede a pinça (escala 2,64 medida): um script de início de
documento fixa `touch-action: pan-x pan-y` na raiz. O WebView não segue a fonte do sistema sem `textZoom`. O Tab fica dentro da página e
nunca chega ao botão nativo de saída (o WebView entrega o foco por busca direcional e o botão fica dentro da área dele): por isso a
tecla Esc, tratada na Activity antes do WebView, faz o mesmo que o botão e só enquanto ele existe.
**Não verificado.** TV, dobrável, janela flutuante, modo desktop, monitor externo e gestos físicos (ver matriz M-15 e M-22).

## AD-017 — Limitações percebidas, app limpo e dependências (17/12/2026, 4.8.0)

- **Limitações (item 16).** O relatório do app é dado inerte: nunca vira código, permissão, link clicável nem instrução para outra IA;
  guardado em `limitations.db` próprio, agregado por recurso e causa, exportado expurgado, incluído no backup.
- **App limpo (item 02).** Exportação por lista positiva (só o que veio no pacote); o que o uso criou nunca entra; o resultado é
  conferido (nomes e SHA-256) antes de entregar; a assinatura só segue se ainda for válida e a chave for a mesma.
- **Dependências (§08).** Ambiente por app, nenhum cache compartilhado entre apps (recusado: um app poderia envenenar o cache de outro);
  `quil-lock/2` com hash por pacote; `restore` confere antes de mexer e volta ao que estava se algo falhar; o Quil não compila código
  baixado por conta própria e nunca instala roda de outra ABI.

## AD-014 — Aceleração de modelos ONNX: isolado por padrão, NNAPI só com permissão (18/12/2026)

`Quil.models.load` ganhou `accelerator`: `cpu` e `xnnpack` ficam no processo ISOLADO de sempre; `nnapi` roda no processo
`:onnxacc` (não isolado, mesmo motivo do AD-011) e exige a permissão `accelerator` (alto risco), porque aqui o que roda é um
MODELO DE APP e não o modelo fixo do Quil: um modelo malformado que explore o leitor do ONNX Runtime teria a identidade do Quil.
`auto` nunca pergunta e nunca troca de isolamento sem a permissão já concedida; recua de NNAPI para XNNPACK e para CPU e
registra cada recuo. Um pedido explícito nunca recua escondido. Alternativas recusadas: (1) NNAPI no `:acel` junto com a sonda
(misturaria um modelo de app com o processo que só roda código do Quil); (2) trocar o ONNX Runtime pelo pacote com QNN (muda o
binário de todos os aparelhos ARM64 e não há Snapdragon para validar); (3) afirmar NPU pelo perfil do ONNX Runtime — o perfil
mostra o provedor, não o dispositivo (K43), então só a sonda do NNAPI, que compila para um dispositivo escolhido, prova NPU.

## AD-015 — Boas-vindas dentro da tela inicial, por versão, só local (18/12/2026)

O card de boas-vindas e novidades é um item da PRÓPRIA tela inicial (acima da grade), não uma janela por cima nem uma tela no
caminho: quem abre o Quil por widget, notificação ou retorno do OAuth nunca passa por ele, e quem o ignora usa a tela normalmente.
O estado é uma preferência local (`boas_vindas.fechada` = versionCode fechado), decidida por uma função pura
(`WelcomePolicy.decide`): voltar a uma versão mais antiga não reabre o que foi fechado numa mais nova. "Instalação nova" é
primeira instalação == última atualização do pacote. O texto vem de `assets/novidades.json` e cada novidade aponta a seção do
CHANGELOG que a comprova (um teste JVM confere versão, seção e tamanho). Recusado: diálogo na abertura (atrapalha o retorno do
OAuth e as telas iniciais substitutas), rede para buscar novidades (offline é requisito) e guardar o estado no banco do host
(exigiria migração Room só para um booleano por versão).

## AD-016 — Migração de SDK: inventário por leitura de texto e uma única mudança aplicável (18/12/2026)

`SdkInventory` compara o que o manifesto declara com o que o código chama, usando um catálogo gerado do código
(`assets/sdk-catalog.json`, mesma fonte de `api.json`). Ele só afirma o que o catálogo sabe (piso de versão, nunca "versão com
que o app foi gerado") e lista o que NÃO analisou. A única mudança aplicável é o campo `minQuil` do manifesto, pelo caminho
normal de atualização: o `id`, os dados e as permissões concedidas ficam, o Quil guarda antes o código e os dados
(`VersionStore`) e "Versões guardadas" volta; falha de instalação desfaz sozinha. Recusado: reescrever o código do app
automaticamente (é código gerado por IA, sem como provar que a reescrita mantém o comportamento), mexer em pacote assinado (o hash
quebraria) e aplicar sem confirmação.

## AD-021 — Tela cheia por padrão e ícone que some (22/12/2026, 4.12.0)

**Decisão (pedido do proprietário, M-15).** App que não declara `display` abre em tela cheia. O ícone de sair aparece por 4 s e some; a escolha
geral (Ajustes) ou por app (Detalhes → Janela) pode fixá-lo ou escondê-lo. Com o TalkBack ligado ele não some. Substitui a parte da AD-016
da janela que ligava o Esc ao botão visível: o Esc sai enquanto o ícone não foi ESCONDIDO de propósito.
**Consequência.** Muda o que o usuário vê ao atualizar; está no topo do CHANGELOG e no cartão de novidades.

## AD-022 — Avisos da tela inicial são um item da grade (22/12/2026, 4.12.0)

**Medido.** Em 720×1280 a 360 dpi com letra a 150 %, os avisos fixos acima da grade ocupavam a tela toda: "Fechar" e os apps ficavam
inalcançáveis. **Decisão.** Aviso de código confiável, WebView antigo, novidades e agente são o primeiro item da grade e rolam com ela. O arraste
ignora esse item. Substitui "acima da grade" na decisão das boas-vindas (18/12).

## AD-023 — Limite do app não é limite do Quil (22/12/2026, 4.12.0)

`limitations` do `quil.development.json` diz o que o APP não faz. Só entra na lista do Quil se o usuário disser que é do Quil, e ele pode dizer
"é do próprio app" para tirá-lo da espera. App que traz `quil.limitations.json` (mesmo vazio) conhece a diferença e não aparece ali.

## AD-024 — Continuidade: o último a provar o código assume (22/12/2026, 4.12.0)

A conexão de cada aparelho corre em linha própria (até 8). Quem prova ter o código toma o lugar do anterior: um aparelho que sumiu no meio não
segura os outros. Nada é fundido sozinho, e nenhuma permissão, senha ou chave vai junto.

## AD-025 — Dois motores de página, com a rede decidida por app (24/12/2026, 4.13.0)

O GeckoView não deixa interceptar pedidos como o WebView; por isso tudo passa por uma porta local do Quil. O proxy comum não diz qual app pediu, e o
GeckoView descarta em silêncio o cabeçalho de autorização por pedido quando o proxy não tem TLS. **Decisão.** Uma extensão embutida assina cada
conexão por SOCKS5 (usuário = id do app, senha = chave do processo). Custo medido: nenhum processo a mais e nenhuma demora mensurável na abertura.
Quem abriu num motor continua nele (os dados moram lá); trocar é escolha da pessoa e leva os dados.

## AD-026 — Linux próprio em Alpine (musl), sem Termux (23/12/2026, 4.13.0)

Python, Git e Node vêm no APK, com licença e fonte conhecidas. O id `termux-internal` e os nomes `Quil.termux.*` continuam por compatibilidade. Um
ambiente antigo nunca é apagado sem pedido.

## AD-027 — Programas do Windows: motor leve para 16 e 32 bits, Wine no Linux para o resto (23/12/2026, 4.13.0)

Boxedwine roda na página, isolado e sem permissão extra; Wine no Linux do Quil atende 64 bits, .NET, instaladores e Direct3D 10 a 12, e exige código
confiável. O automático escolhe; a preferência da pessoa vence.

## AD-028 — Leitores de arquivo e voz em processo isolado (23/12/2026, 4.13.0)

libarchive e eSpeak NG recebem dado de fora: rodam sem disco, sem rede e com vagas limitadas. O leitor de tela do sistema tem processo só dele.

## AD-029 — Steam pelo site dela (23/12/2026, 4.13.0)

Login por OpenID no navegador, com retorno em 127.0.0.1. O Quil não pede nem vê a senha. O que a Steam não abre a terceiros (Steam Cloud) é dito na tela.

## AD-030 — Desempenho só com o que o aparelho obedece (23/12/2026, 4.13.0)

Nenhum controle promete frequência fixa ou overclock. O que o motor ignora não aparece. A IA só sai da CPU isolada com ganho medido de 10% ou mais.

## AD-031 — Tarefa agendada em repouso roda no próprio alarme (24/12/2026, 4.13.0)

Antes do Android 12 o JobScheduler espera a tela acordar. Com a tela apagada, o script roda no alarme, sob a notificação de segundo plano, com prazo.
