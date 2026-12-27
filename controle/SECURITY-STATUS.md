# Estado de segurança

Atualizado em 24/12/2026 (4.13.0; a tabela S1–S10 é da 4.5.1 e continua valendo; os achados da 4.7.0 e as superfícies novas da 4.8.0 e da 4.13.0 estão abaixo). Itens abertos em ordem de impacto.

| # | Risco | Estado | Mitigação atual | O que falta |
|---|---|---|---|---|
| S1 | Linux nativo (ex-Termux interno) roda na identidade do Quil (AD-001): fuga do proot dá acesso aos dados de todos os apps do Quil e às permissões do Android dadas ao Quil | V5: SÓ COM O MODO DE CÓDIGO CONFIÁVEL (AD-007), desligado por padrão e ligado só pelo usuário em Ajustes, com aviso permanente | `termux` só em Permitir; confirmação explícita por app; raiz falsa sem as pastas do Quil (medido: `/proc/self/root` e `/proc/1/root` não escapam); `usr` por app; seccomp (rede, `openat2`, `io_uring`); sem `/dev/binder`; remoção sem seguir links (isca intacta no teste) | revisão externa; fugas conhecidas do proot em aparelho ARM |
| S2 | Com `network.internet`, programas do Termux interno alcançam rede local e localhost e podem abrir servidores (sem o NetGuard) | DOCUMENTADO | aviso na confirmação; sem a permissão o seccomp corta AF_INET/AF_INET6 e não há DNS (medido); revogar a internet encerra os programas com rede | filtro por destino exigiria VPN local ou proxy obrigatório |
| S3 | `notifications.read` entrega notificações de TODOS os outros apps (mensagens, códigos) | DOCUMENTADO, risco alto | exige a permissão do Quil para o app + o acesso especial ligado pelo usuário; as do próprio Quil nunca (isolamento entre apps do Quil, testado) | — |
| S4 | WebRTC fura a política de rede do WebView | **RESOLVIDO NO MODO OFFLINE ESTRITO (V5)**; no WebView comum continua possível | processo `:selado` com seccomp (sem socket de rede nem `connect`): medido 0 pacotes (NetSealTest, StrictOfflineTest); apps sem permissão de rede nascem estritos; `Quil.app.info().isolation` diz a garantia | A52 (ARM64); apps antigos continuam no WebView comum até o usuário ligar o modo |
| S5 | `widgets.host` mostra conteúdo de outros apps dentro de um app do Quil | DOCUMENTADO | o Android pede autorização por widget; o widget do próprio Quil não é oferecido (seria outro app do Quil) | — |
| S6 | Argumentos de programas visíveis entre processos isolados | DOCUMENTADO | texto do comando do shell isolado ilegível a outros apps | limite do Android |
| S7 | x86 de 32 bits: o filtro não lê o domínio de `socketcall`, então sem rede também falham sockets locais (AF_UNIX) por esse caminho | DOCUMENTADO | recusa `socketcall(SYS_SOCKET)` inteiro só no i686 sem rede | — |
| S9 | Administrador do aparelho (4.5.1, `lockscreen.lock`): um app com a permissão pode apagar a tela | DOCUMENTADO | uma única política (`force-lock`: sem apagar dados, sem senha, sem câmera); ativado pelo usuário na tela do Android; desligar na Central de permissões; no máximo 1 bloqueio a cada 10 s por app (um app não prende o usuário) | o Android pode exigir PIN em vez de digital depois do bloqueio (não medido) |
| S10 | (corrigido na 4.5.1) Variáveis do proot (`LD_LIBRARY_PATH` com a pasta do APK, `PROOT_TMP_DIR` com a pasta interna do Quil) chegavam aos programas do Termux interno | CORRIGIDO | `env -u` do sistema antes do programa; conferido no teste (nenhuma variável `LD_LIBRARY_PATH`/`PROOT_*`) | — |
| S8 | Build de depuração é "debuggable": um programa do Termux interno poderia ler a memória do Quil por /proc | SÓ DEPURAÇÃO | no release o processo do Quil não é "dumpable" (padrão do Android) | — |

Segredos: keystore e senhas nunca saem de `keystore/` e `keystore.properties` (fora do código-fonte entregue).

## Auditoria independente da 4.7.0 (30/11/2026, agente revisor separado, só leitura)

| # | Gravidade | Achado | Situação |
|---|---|---|---|
| 1 | crítico | Escopo por app não era aplicado: o token era da conexão (compartilhada entre apps); a renovação do Google usava a união dos escopos | **corrigido**: cada conexão pertence a um app (login, tokens e escopos próprios); handle de outro app = `permission_denied`; teste: o token do segundo app só tem `openid email` |
| 2 | alto | Provedor proposto por app substituía outro de mesmo id; conexões herdavam a definição nova | **corrigido**: provedores com dono e imutáveis (`provider_exists`); a conexão guarda a impressão SHA-256 do provedor (`provider_changed`); hosts do cofre fixados na conexão |
| 3 | alto | `addProvider` sem validação de hosts/endpoints; diálogo incompleto; mix-up | **corrigido**: hosts de API específicos (sem `.`/`.com`/`.co.uk`; IP local só em provedor local; loopback nunca); token no servidor da autorização ou do emissor; descoberta não troca servidores; diálogo lista login/token e hosts do token; texto sem caracteres de controle; `iss` da resposta conferido (RFC 9207) |
| 4 | alto | Cliente HTTP do OAuth seguia redirecionamentos, sem guarda de DNS, descoberta antes da confirmação, corpo sem limite | **corrigido**: sem redirecionamentos; DNS recusa loopback/reservados e rede local fora de provedor local; descoberta depois do "sim"; respostas JSON até 1 MB; erros sem eco do corpo; `network.local` exigida para provedor local; limite de taxa |
| 5 | médio | Ponte binária: OOM/StackOverflow derrubavam o processo principal; estouro na conta do bloco | **corrigido**: `Throwable` capturado; profundidade de JSON ≤ 64 antes do org.json (também nas mensagens de texto, problema anterior à 4.7.0); teto de 384 MB em voo por página com resposta `too_large`; `n <= size - offset` |
| 6 | médio | Respostas dos processos isolados (GPU, LLM) usadas sem conferir | **corrigido**: saídas conferidas contra o pedido (binding, tamanho, ordem, tamanho do arquivo); texto do LLM limitado a ~64 bytes por token pedido (excesso encerra o processo) |
| 7 | baixo | Qualquer app podia fechar um login em andamento por intent; lista de rejeições sem limite | **corrigido**: só um `state` pendente é entregue; últimas 50 rejeições |
| 8 | baixo | id_token: `azp` com audiência única, `nbf`, `iat` antigo | **corrigido** |
| 9 | baixo | Corridas nas gravações de contas | **corrigido**: trava única e `commit()` |
| 10 | baixo | SPIR-V do app vai ao driver sem `spvValidate` | **aberto** (K33) |
| 11 | baixo | `snprintf` acumulado podia passar do buffer na sonda de aceleradores | **corrigido** (`clampadd`) |
| 12 | baixo | `compute.accelerators` recriava o processo `:acel` a cada chamada | **corrigido**: resultado guardado; `refresh` no máximo a cada minuto |
| 13 | baixo | Cancelamento do LLM na GPU não parava o prompt | **corrigido** (conferido entre lotes); limite de camadas pela memória da GPU: aberto (K34) |
| 14 | baixo | Marcador `{"$bin": i}` dentro dos próprios dados | **aberto** (K35): só os métodos que usam `ctx.blob` devolvem blocos |
| 15 | baixo | `gmail.send` aceitava quebra de linha no destinatário; `drive.folder` sem escape de `\` | **corrigido** |
| 16 | baixo | `accounts.providers` mostrava provedores de outros apps | **corrigido**: só os do app e os do Quil |

## Superfícies novas da 4.8.0 (17/12/2026, só leitura do desenho e testes; sem auditoria independente desta rodada)

| # | Superfície | Risco | Mitigação medida | O que falta |
|---|---|---|---|---|
| S11 | Relatório de limitações que o app traz (`quil.limitations.json` ou bloco `application/quil-limitations+json`) | texto de um app lido pelo Quil e mostrado a pessoas e a outras IAs (injeção de instrução, link, código) | lido como dado inerte, com tamanho e profundidade limitados; nunca executa, nunca muda permissão, nunca vira link clicável nem instrução; exportação expurgada (`LimitationsTest`, `LimitationsParserTest`: vazio, inválido, repetido, malicioso) | auditoria independente |
| S12 | Exportar app limpo | vazar dados de uso, segredos ou concessões num pacote para distribuir | lista positiva (só o que veio no pacote); valores sentinela plantados em bancos, OPFS, arquivos, tokens, notas, logs e caches não saem (`CleanExportTest`); segredos suspeitos achados no código são só AVISADOS (um segredo que o autor escreveu no código sai com o código) | varredura de segredos é heurística: não prova ausência |
| S13 | Gerenciador de dependências e `Quil.languages` | código baixado executado; roda de outra ABI; cache envenenado entre apps | ambiente e cache por app (nenhum compartilhado); `restore` confere digest, motor, ABI e licenças antes de mexer e volta ao que estava; `offline` imposto pelo sistema; o Quil não compila código baixado por conta própria; hash errado e ABI errada recusados (`DependenciesTest`); timeout e cancelamento encerram o grupo de processos (`LanguagesTest`) | a assinatura do registro npm vale para o que o REGISTRO publicou (o npm não relê os bytes locais): a adulteração local é pega pelo hash do lock (`hash_mismatch`, testado); o pip não oferece assinatura (`unavailable`); ARM64 nunca executado |
| S14 | Tecla Esc para sair da tela cheia | um app preso em tela cheia sem saída para quem usa teclado | vale em tela cheia, também quando o ícone já sumiu sozinho; se o usuário escolheu esconder o ícone, a tecla é da página (a saída é o gesto da borda + Voltar); não amplia permissão; fora da tela cheia a tecla é da página (`WindowZoomTest`) | um app que usa Esc como único meio de fechar algo em tela cheia perde essa tecla (documentado) |
| S15 | Registro de limitações, preferências de janela e datas no backup | restaurar dados de um aparelho em outro | os três entram no `.quilbackup` cifrado por senha; os tokens e as chaves do Keystore continuam fora (K30) | `BackupTest` estendido: ver a linha da 4.8.0 em TEST-EVIDENCE.md |

Segue aberto da 4.7.0: K33 (SPIR-V sem `spvValidate`), K34 (camadas de GPU sem teto pela memória) e K35 (`$bin` dentro dos dados).

## Superfícies novas da 4.12.0 e da 4.13.0 (24/12/2026, revisão própria com testes; sem auditoria independente)

| # | Superfície | Risco | Mitigação medida | O que falta |
|---|---|---|---|---|
| S16 | Porta local do GeckoView (`GeckoGate`, 127.0.0.1) | outro programa do aparelho usar a porta como saída, ler o app ou falar com a ponte | chave aleatória de 24 bytes por processo; páginas só com cookie HttpOnly e SameSite; `Origin` conferido na ponte; saída por SOCKS5 com o id do app e a chave, comparada em tempo constante (`GeckoTest#theInternetPasses…`) | — |
| S17 | Internet por app no GeckoView (K121) | a permissão de um app servir a outro | extensão embutida identifica o app pelo documento de cima; sem identificação certa, só passa se todos os apps abertos puderem; revogar corta as conexões | WebSocket sem TLS para a internet fica fechado (igual ao WebView) |
| S18 | Página com a internet negada (K120, K122) | sair por um caminho que a política não cobre | 20 caminhos e WebRTC tentados nos dois motores, com controle | no WebView comum restam WebRTC e `preconnect`; o modo estrito fecha os dois |
| S19 | Servidor MCP (`McpHost`, porta 8765) | outro programa da rede ou do aparelho comandar o Quil | desligado por padrão; uma chave por programa, guardada só como SHA-256, com escopo e prazo; `Host` numérico e `Origin` local; limite de tentativas; fora do backup | sem TLS: a tela avisa para usar só em rede de confiança |
| S20 | APIs importadas por OpenAPI | app usar uma API em nome da pessoa | chave no cofre, nunca na página; leitura confirma uma vez por operação, escrita sempre | — |
| S21 | Programas do Windows e do Linux importados | código desconhecido alcançar dados de outros apps | nada roda na escolha do arquivo; pasta e processos por app pela regra Landlock do núcleo (Linux 5.19 ou mais novo); limite de processos e parada de emergência | em núcleo mais antigo só há o PRoot, que não é barreira: a tela diz isso |
| S22 | Compactados e voz (libarchive, eSpeak NG) | arquivo malicioso explorar o leitor | processo isolado, sem disco nem rede; 84 arquivos com um bit trocado não derrubam o Quil | — |
| S23 | Conta Steam | a senha passar pelo Quil | login no site da Steam, no navegador (OpenID); a chave da Web API é da pessoa e fica no cofre | não exercitado com conta real |
| S24 | Cofre no Android 9 (K113) | segredo grande guardado cortado sem aviso | pedaços de 16 KB; 11 tamanhos conferidos até 700.000 B | o que uma versão anterior já guardou cortado não tem recuperação |
| S25 | Perguntas que autorizam (K125) | outra janela cobrir o "Permitir" e deixar o toque passar | janelas do Quil somem durante a pergunta, nos dois processos; Android 12+ tira as dos outros apps; no 8 a 11 o toque atravessado é recusado; provado com uma janela de outro pacote no 17 e no 9 | no Android 8 a 11 o texto da pergunta ainda pode ficar encoberto por outro app: o toque não autoriza, e o aviso pede para tirá-lo |
| S26 | Revogação de MCP e Nexus (K126) | chamada já aceita começar depois de revogada | conferida de novo depois do registro | — |
| S27 | Chave de API devolvida pelo servidor (K127) | a chave chegar ao modelo ou ao registro | a chave e as formas codificadas dela viram "[chave]"; o link da próxima página sai sem o parâmetro | chaves com menos de 6 letras não são trocadas |
