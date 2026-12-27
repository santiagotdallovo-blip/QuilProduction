# Erros, inconsistências e faltas da 4.12.0 (63)

Lista do que foi ACHADO nesta versão (21 e 22/12/2026) e do que continua aberto. "Prova" diz como se sabe que foi corrigido. Tudo medido em
emulador (x86_64); nada em aparelho físico. Os limites conhecidos, com causa e contorno, ficam em `KNOWN-ISSUES.md`.

## A. Defeitos do app, corrigidos

### Perda de dados, de avisos ou de acesso
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E01 | Alarmes e tarefas agendadas sumiam para sempre depois de uma parada forçada ou de tirar o acesso a alarmes exatos | o Android apaga os alarmes e nada os regravava | `ScheduledNativeTest`: 1 alarme antes, 0 depois da parada, 1 ao reabrir |
| E02 | Em tela pequena com letra grande, a lista de apps e o botão "Fechar" ficavam inalcançáveis | avisos e novidades fixos acima da grade | fotos em 720×1280 a 360 dpi, letra 150 %; agora são o primeiro item da grade |
| E03 | Com uma pasta criada e nenhum app, a tela inicial não mostrava o botão Importar | o estado vazio não contava com pastas | `WelcomeFlowTest` |
| E04 | Uma rajada de atualizações ao vivo perdia justamente a última | o Android descarta acima de cerca de 5 por segundo | `SystemIntegrationTest` |
| E05 | Continuar em outro aparelho: se um lado sumia no meio, outro aparelho esperava até 2 minutos | uma conexão por vez, sem prazo por lado | `ContinuityTest` |
| E06 | Continuar em outro aparelho podia copiar um banco pela metade | cópia com o app ainda aberto | agora o app fecha antes; `ContinuityFlowTest` |
| E07 | `showSaveFilePicker` e `showDirectoryPicker` cancelavam sozinhos | defeito do WebView | o Quil põe os seus no lugar; `WebStandardTest` |
| E59 | Enviar um app para outro aparelho podia falhar com "O app ainda está fechando" num aparelho lento | o Quil esperava 8 s, e o Android dá até 10 s para a tela do app fechar; agora 15 s | `ContinuityFlowTest` (a falha apareceu com o emulador congelado) |

| E62 | Desfazer a última restauração (que descarta tudo o que veio depois), apagar a cópia anterior, uma versão guardada, a conversa do agente ou uma conexão com a chave dela: um toque só, sem perguntar | botões ligados direto à ação | `ConfirmTextButton` nos oito pontos; o foco do teclado e do controle começa em Cancelar; foto |

### Segurança e privacidade
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E08 | O texto que um app escrevia no console ia inteiro para o registro do Android, com senhas e chaves | a máscara só valia nos relatórios | `CredentialsTest` |
| E09 | Retirar a permissão não fechava a câmera da realidade aumentada | a página não era recarregada | `ArSessionTest` |
| E10 | Retirar a permissão de ser a interface do Quil com ela aberta deixava a tela do app no lugar da original | a troca só era conferida ao abrir | `MorphTest` |
| E11 | A sessão de realidade aumentada ficava aberta quando a tela falhava ao iniciar | faltava fechar no caminho de erro | revisão e `ArSessionTest` |
| E12 | O gatilho de Bluetooth lia o nome do aparelho sem tratar a falta da permissão | exceção não tratada | `lintDebug` (era o único erro do lint) |

### Controle, teclado e acessibilidade
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E13 | Teclado e controle não chegavam à página até o primeiro toque | o WebView abre sem foco | `RuntimeTest` |
| E14 | Na Central aberta pelo controle, o botão A não abria o app e o B não fechava | foco do Compose em modo de toque | `OutsideTest`, com botões de controle injetados |
| E15 | Texto preto sobre fundo escuro na Central | cor padrão fora do tema | foto |
| E16 | O botão Importar ficava sem nome no TalkBack com a lista rolada | o botão recolhido perde o texto | árvore de acessibilidade |
| E17 | Opções de rádio com menos de 48 dp de altura | altura mínima ausente | foto |
| E18 | O botão de depuração não dizia quantos erros havia ao TalkBack | descrição fixa | só revisão do código |

| E60 | TalkBack ligado com um app já aberto não lia nem explorava a página, se outro serviço de acessibilidade já estivesse ligado (os toques fora do app do próprio Quil, por exemplo) | o WebView lê a lista de serviços uma vez por processo; o Chromium só registra o observador no Chrome (código conferido na versão 145.0.7632.218) | o Quil avisa numa tela que o TalkBack lê e reabre o app; feito à mão só com gestos do TalkBack, e `WindowZoomTest#aReaderTurnedOnAfter…`, `ScreenReaderStateTest` |
| E61 | O Quil que se reinicia (restaurar backup, desfazer) podia não voltar: o Android 16 recusou a abertura agendada ("Background activity launch blocked") | alarme com PendingIntent; não vale mais com o alvo 36 | `RestartActivity`, em processo próprio; restaurar e desfazer pela tela, os dois voltaram sozinhos |

### Telas e widgets
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E19 | Texto dos widgets cortado; com letra ampliada, a última linha também | altura da linha fixa em dp | `QuilWidgetsTest`, `OutsideSpecsTest` |
| E20 | Ícones pretos na barra de status, na configuração do widget | tema claro herdado | foto |
| E21 | A ilha fixa perdia a proteção em segundo plano quando o app fechava | serviço preso ao app | `OutsideTest` |
| E22 | Botões escolhidos e cartões no roxo padrão do Android | cores secundárias não definidas | fotos |
| E23 | Nome de pasta quebrado no meio da palavra em tablet | símbolo, nome e menu na mesma linha | foto em 1600×2560 |
| E24 | Menu principal com 16 itens sem separação | falta de agrupamento | foto |
| E25 | Código de pareamento com uma letra sozinha na segunda linha | quebra automática | foto |
| E26 | Permissões do Android com o nome técnico na Central de permissões | faltava o rótulo do sistema | foto |
| E27 | Alerta "0 item(ns)" e nome de arquivo temporário ao importar um app sem limitações | a lista vazia gerava aviso | `LimitationsTest`, foto |
| E28 | O que um app não faz ficava para sempre "aguardando classificação" nas limitações do Quil | não havia como dizer que o limite é do app | `LimitationsTest` |
| E29 | Página sem cor de fundo ilegível no modo escuro | fundo do WebView | foto |
| E63 | "Backup conferido: 59 arquivos, 0 MB" para um arquivo de 46 KB | conta em megabytes inteiros | mesma função de tamanho das outras telas |
| E64 | Com o teclado aberto, os botões Cancelar e Gravar dos formulários ficavam atrás dele; em "Nova conexão", o rótulo de duas linhas passava por cima da borda | o diálogo do Material não encolhe com o teclado | corrigido no `AlertDialog` comum do projeto (vale para todos); fotos de "Nova conexão" e "Novo servidor MCP" com o teclado aberto |
| E65 | Com um menu ou diálogo aberto pelo teclado ou controle, o contorno de foco continuava também na tela de trás | o contorno não olhava qual janela está na frente | fotos |
| E66 | Em Ajustes, Limitações, Feedback e Erros e na busca da tela inicial, o teclado cobria o campo ou o fim da lista | só duas telas recuavam para o teclado | recuo comum (`screenPadding`) em seis telas; foto da senha do backup em Ajustes |
| E67 | Um complemento do SDK que falhasse ao carregar (WebView antigo, ambiente sem `navigator`) derrubava o `window.Quil` inteiro; a bateria do kit caía de 17/17 para erro, e o teste local não via porque fornecia um `navigator` falso | os complementos rodam dentro do mesmo bloco do SDK, sem proteção | `optional()` isola as APIs da Web e as de sites antigos; o teste local agora roda sem `navigator`, como o kit; `regressao.py` 17/17 e 5/5 |
| E69 | **Segurança:** retirar uma permissão com o app aberto às vezes não recarregava a página, e ela seguia com câmera, microfone, sensores, localização ou internet até ser fechada | duas leituras do banco em paralelo: a ponte via a permissão cair e perguntava ao registro geral, que ainda respondia "vale". O primeiro conserto só cobria a lista que ainda não tinha chegado; na TV, uma lista lida antes e entregue depois devolvia a permissão | `AppRegistry.refresh`: para um app já aberto, ler o banco e publicar é um passo só, e nenhuma lista atrasada volta atrás. A primeira forma deste conserto congelava a tela ao abrir um app enquanto outro mudava (trava presa na linha principal); pego na bateria e corrigido antes da entrega. `AppRegistryTest` 4/4 reproduz as duas ordens e o congelamento; `RevocationTest` faz 8 revogações seguidas com 25 apps instalados |
| E70 | Botão Xbox com um menu, diálogo ou pedido de permissão aberto saía do Quil para a tela inicial do Android | a janela do diálogo não passa as teclas à atividade, e o Android converte a tecla em "início" | `guideKey()` nos diálogos e menus comuns e nos cinco que não usam o comum; teste novo em `OutsideTest` com menu, diálogo e pedido de permissão |
| E71 | Na TV, o botão Menu do controle não abria as ações de um app ou de uma pasta (abrir, Detalhes, mover…); só segurar o OK abria | o código prometia a tecla num comentário e nunca a tratou | `menuKey()` nos cards de app e de pasta; `SdkSectionUiTest` chega aos Detalhes por ela na TV |
| E72 | Um arquivo recebido pela rede podia ficar corrompido se a gravação de um pedaço falhasse no meio (disco cheio) e a página o repetisse | a gravação só acrescentava no fim | o arquivo é cortado no ponto certo antes de cada pedaço; teste novo em `FileInboxTest` |
| E73 | **Segurança:** logo depois de uma permissão ser negada, o app ainda podia usá-la por alguns milésimos (e deixar um widget gravado depois de o Quil apagar o dele); duas permissões mudadas juntas em Detalhes podiam se desfazer; e atualizar ou restaurar uma versão podia devolver uma permissão negada durante a cópia | quem decide "vale ou não" só sabia da mudança quando o banco avisava, depois; e cada gravação troca as listas inteiras | a decisão é publicada antes de a gravação ser dada como feita, uma de cada vez, e a troca de versão respeita o que foi negado no meio; `RevocationTest` com 60 mudanças seguidas sem espera |
| E74 | **Segurança:** num aparelho lento, um toque dado ANTES de um pedido de permissão aparecer podia valer como "Permitir" | a proteção de 0,7 s contava da montagem do diálogo (na TV o 1º quadro levou 1,3 s) e comparava com a hora em que o toque era processado | conta de quando o pedido está na tela até quando a pessoa apertou, nos quatro diálogos dos apps, e também no pedido de ferramenta do agente (aparecem em sequência) e no aviso de realidade aumentada, que não tinham proteção nenhuma; `OutsideSpecsTest` e `PromptSafetyTest` |
| E75 | Um app instalado logo depois de abrir o Quil podia perder a pasta do Linux nativo (e o que estivesse instalando nela), deixar de ser o app inicial ou a interface do Quil; o erro mostrado era "Espaço insuficiente" com 10 GB livres | a limpeza de abertura tirava a lista de apps, esvaziava a lixeira (segundos) e só então apagava o que não estava na lista, já velha. E o espaço livre era medido com `File.usableSpace`, que devolve 0 para uma pasta que não existe (10 lugares) | achado pela repetição de `LinuxDistroTest` no código final; `TermuxInternalNativeTest` (app instalado durante a limpeza) e `FreeSpaceTest`; antes e depois em `controle/provas-4.12/e75-*.txt` |
| E76 | Na conversa com o agente, um erro do servidor do modelo aparecia como JSON cru, e depois de um erro ou de tocar em Parar sobrava para sempre um balão vazio de "digitando" | a mensagem do servidor era mostrada sem ler o JSON e ninguém fechava a resposta que estava chegando | `httpFailure` e `explain` (`AgentNet.kt`) tiram a frase de dentro do JSON e explicam contexto pequeno, endereço errado, excesso de pedidos e chave recusada, igual na conversa, no botão Testar e nos avisos de MCP; `endStreaming` (`AgentSession.kt`) fecha o balão. Testes: `AgentNetTest#serverErrorsBecomePlainText`, `AgentTest#aFailedAnswerLeavesNoEmptyBubble` |
| E68 | `tools/alinhamento16k.py` acusava 8 bibliotecas sem alinhamento de 16 KB | contava como biblioteca de 64 bits três pacotes de dados com nome `.so` e o carregador de 32 bits do proot | separa os dois casos; 202 bibliotecas de 64 bits, 0 sem alinhamento |

### Funções do SDK
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E30 | `Quil.controlCenter`: `volume({ delta: 5 })` andava um passo só; a lanterna podia ser a do flash frontal | o pedido virava "um passo acima"; usava a primeira câmera com flash | volume: `OutsideSpecsTest`; lanterna: só revisão (o emulador não tem flash) |
| E31 | O módulo de realidade aumentada não carregava | `import()` precisa de endereço absoluto | `ArSessionTest` |
| E52 | Instalar uma linguagem ou um programa falhava com um código sem sentido quando o repositório do Termux estava sendo publicado (medido em 22/12, às 06:37) | uma tentativa só; a mensagem era o fim da saída do apt | `TermuxProtocolTest` roda o script de verdade com um apt de mentira |
| E56 | "SDK e migração" (Detalhes) ignorava `Quil.login()` e `Quil.capabilities()` e apontava `Quil.login.current()` e `Quil.linux.distro.list()` como funções desconhecidas; o mínimo 4.12.0 não aparecia | a análise só olhava nomes com ponto, e o catálogo parava na primeira função | `SdkInventoryTest#aFunctionThatAlsoHasFunctionsInsideIsRecognizedInBothForms` |
| E57 | O validador da skill aceitava `Quil.login.nomeErrado()`; os tipos não traziam `Quil.login.logout()` | a mesma varredura incompleta | teste novo em `validate.test.mjs`; `tools/dts-check.mjs` sem diferenças |
| E32 | Linha errada nos erros das linguagens feitas por apps | deslocamento do invólucro | `ForgeTest` |

### Permissões, Android TV e controle (última rodada, 22/12)
| # | O que acontecia | Causa | Prova |
|---|---|---|---|
| E41 | **Segurança:** com controle ou teclado, o pedido de permissão abria com o foco em "Permitir sempre". Apertar A sem parar num jogo concedia a permissão para sempre | o Compose dá o foco ao primeiro botão | `PromptSafetyTest`: sem a correção a permissão era concedida, com ela não |
| E42 | **Segurança:** um toque repetido respondia também ao pedido seguinte | o segundo diálogo nascia no mesmo lugar | `PromptSafetyTest`; os botões que autorizam (permissão, confirmação, escolha de ferramenta, login) esperam 0,7 s |
| E43 | TV: Importar não fazia nada | a Android TV declara o seletor de arquivos, mas ele só responde "cancelado" | agora recebe pela rede: um arquivo saiu do navegador do PC, foi instalado e aberto só com o controle (fotos); `ReceiveFilesTest`, `FileInboxTest` |
| E44 | TV: os apps recebiam `cancelled` ao pedir pasta ou câmera, como se a pessoa tivesse desistido | a mesma tela de mentira | `unsupported`; `ReceiveFilesTest` |
| E45 | Sem navegador no aparelho, tocar num link não fazia nada | falha silenciosa | aviso com o endereço |
| E46 | TV: o foco do controle quase não se via em botões, menus e diálogos | realce de 10 % do Material | contorno branco em todas as telas; fotos |
| E47 | O primeiro OK depois de instalar um app se perdia | o botão com o foco sumia da tela | o foco vai para "Abrir agora"; fotos |
| E48 | TV: do botão Importar não se voltava aos apps com as setas | a busca de foco do Compose pulava a grade | fotos: esquerda e cima voltam aos apps |
| E49 | O botão Xbox saía do Quil nas telas de câmera, de receber arquivos e de configurar widget | só a tela inicial e os apps o tratavam | fotos na TV |
| E50 | A tela de receber podia fechar com arquivos já recebidos | o limite de 15 minutos não olhava a lista | revisão do código |

## B. Defeitos da documentação para as IAs (skill), corrigidos
- E33: os botões Abrir e Salvar do exemplo da linguagem Ipê nunca funcionariam: faltava a permissão no manifesto (achado pelo validador).
- E34: o guia citava um caminho do React que não existe.
- E35: guias diziam que recursos já existentes não existiam.
- E36: 12 exemplos não traziam a lista de limitações que a própria skill exige.
- E37: 12 dos 53 limites documentados estavam desatualizados em relação ao código; o conferidor agora exige reavaliação a cada versão.

## C. Defeitos dos testes, corrigidos
- E38: a migração do banco era testada desfazendo a versão nova à mão, e o teste quebrava a cada coluna nova. Agora monta os bancos das versões 1 a 7
  pelo esquema que o Room exportou na época.
- E39: medidas feitas com a tela já parada (widget) ou com o modelo girando (realidade aumentada).
- E40: três testes de unidade com valores de versões anteriores.
- E53: `executeShellCommand` não entende "|": dois testes esperavam uma tela que não conferiam, e o "Voltar" chegava cedo demais ao app.
- E54: o teste do zoom com o TalkBack usava um foco artificial e um toque de milissegundos. Agora pousa o dedo por um segundo, como uma pessoa. Conferido também à mão, com gestos reais: percorrer, explorar, ampliar, reduzir e chegar ao ícone de sair. O teste ligava o TalkBack depois de abrir a página, com a automação já contando como serviço: era o defeito E60 do app, que o teste só mascarava.
- O teste do botão Xbox apertava de novo antes de o foco voltar ao jogo; o das boas-vindas não rolava o menu numa tela baixa (TV). Os dois ajustados.
- E55: o teste da interface por app tocava no botão durante a animação da janela.
- E58: nove testes do SDK do Nexus e quatro de modelos (`tools/sdk-tests`) não carregavam mais o SDK, porque a página de mentira não tinha `navigator`; eles não estavam na minha lista de rodadas da 4.12. O primeiro conserto (dar um `navigator` falso ao teste) escondia o defeito real, corrigido em E67; os testes voltaram a rodar sem ele. 50 de 50, e `tools\ci.ps1 -Rapido` passa a ser parte da entrega.
- E51: um teste PULADO por falta de condição aparecia como aprovado. A contagem agora separa aprovado, falha, pulado e sem fim, com o motivo.

## D. Continua aberto
Ver `KNOWN-ISSUES.md` para o texto completo.
- **Sem aparelho físico (decisão de 30/11):** ARCore real, NPU, ARM64, Serial e Bluetooth reais, dois aparelhos numa rede Wi-Fi de verdade.
- **Depende da versão do WebView:** várias threads na página (K61) funcionam no WebView 159 (provado em 22/12) e não existem no 145.
- **Provado só em parte:** das distribuições Linux, só Ubuntu e Alpine foram instaladas (K63).
- **Fora da 4.12:** tempo por operação nos motores de cálculo (M-20), sessão de GPU que continua entre chamadas, visão no modelo de linguagem, sherpa-onnx, alvo Android 17.
- **Não vira app:** `.exe` de Windows. O Quil explica o motivo.
