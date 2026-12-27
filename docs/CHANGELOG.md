# Mudanças

## 4.13.0 (versionCode 65) — V5.0, checkpoint 8 (NÃO é a V5 final): interface nova, Linux próprio, Windows, jogos e IA medida

Sem aparelho físico: o que exige hardware real, conta real ou PC ligado continua fora. Provas só em emuladores (x86_64).

### Mudou de comportamento (leia antes de atualizar)
- **O Linux nativo agora é do Quil** (Alpine, com musl), e não mais o do Termux. Python, Git e Node vêm no APK. Programas compilados para o Termux e pacotes `.deb` dele precisam ser trocados pelos da Alpine. Um ambiente antigo continua guardado até você pedir para passar ou apagar, em Linux.
- **A interface mudou inteira:** cinco áreas embaixo (ou na lateral, em telas largas): Início, Jogos, Criar, Ferramentas e Ajustes. Nada foi retirado.
- **Tela inteira no DeX** é o padrão para jogos, apps com `"display": "fullscreen"` e o que você abrir pela Central.

### Novo
- **Interface nova:** início, jogos, criar, ferramentas, ajustes, detalhes, desempenho, arquivos, leitura, Linux e Central redesenhados para telefone, tablet, dobrável, janela e TV, em claro e escuro, com letra grande e controle.
- **Programas do Windows (AD-11, AD-12, AD-13):** `.exe` de 16 e 32 bits pelo Boxedwine; 64 bits, .NET e instaladores `.msi` pelo Wine no Linux do Quil; Direct3D 9 a 12 e OpenGL pelo caminho mais rápido medido neste aparelho; som, teclado, mouse, toque e controle. O Wine é baixado na primeira vez.
- **Jogos (AD-08 a AD-10, AD-15, AD-16):** biblioteca com capas, busca, favoritos e pastas; conexão com a Steam pelo site dela, sem o Quil ver a senha; instalação com pausa, conferência e reparo; progresso guardado, com histórico e escolha em conflito; banco de compatibilidade que só registra o que foi provado.
- **Controles (AD-21):** Xbox, PlayStation e genéricos; perfil por app, controle que vira teclado e mouse, giroscópio, vibração, controles na tela com todos os botões (duas alavancas, direcional, L3 e R3; o "+" mostra ou esconde os extras), teste de botões e modo console.
- **Desempenho por app (AD-17 a AD-20):** Automático, Economia, Equilibrado, Desempenho sustentado e Personalizado; medidor na tela com mediana e p95; o automático reduz com o calor e devolve quando esfria.
- **IA medida neste aparelho (AD-02):** o Quil mede CPU, XNNPACK e NNAPI com o seu modelo, compara com a CPU e usa o que ganhou; mostra o que foi pedido, o que existe e o que rodou de fato.
- **Agente e MCP (AD-04):** programas do seu aparelho podem usar o Quil por MCP, com chave, escopo e prazo; importação de APIs descritas em OpenAPI, com a chave no cofre; o agente cria, testa, corrige com `.quilpatch` e desfaz.
- **Motor por app (AD-22):** WebView do Android ou GeckoView, que vem no APK, escolhido em Detalhes. Num aparelho de WebView antigo os apps abrem no GeckoView sozinhos e continuam nele, com os dados, mesmo depois de a loja atualizar o WebView.
- **Arquivos e voz (AD-07, AD-23):** central de arquivos; abre RAR, CAB, LHA, ISO e 7z; leitura em voz alta sem internet (`Quil.tts`, eSpeak NG).
- **Barreira por app (AD-24):** no Linux do Quil, cada app só enxerga os próprios arquivos e processos, por uma regra do núcleo do Android (Linux 5.19 ou mais novo); onde ela não existe, a tela avisa. Parada de emergência na Central.
- **Ficha do aparelho (AD-05):** provas executadas no seu aparelho, com o que funciona, o que não existe e o que falhou, para copiar ou salvar.
- **Cópia de segurança (AD-03):** leva também os dados dos sites e apps (IndexedDB, localStorage, cookies) e continua de onde parou se a rede cair.
- **SDK 4.13.0:** `Quil.performance`, `Quil.compat`, `Quil.archive`, `Quil.linux`, `Quil.models.qualify`, controles e sessão; a `.skill` ensina cada um, com três apps novos de exemplo (estante de jogos, painel de desempenho e leitor em voz alta) e o guia do servidor MCP.
- **Licenças:** lista tirada da compilação real, com os pacotes do Linux, inventário no formato CycloneDX e as fontes correspondentes dos componentes GPL, LGPL e MPL na pasta de entrega.

### Corrigido
- **Segurança, vale para as versões anteriores:** outro app, com "Exibir sobre outros apps", podia cobrir a pergunta de permissão com um desenho que deixa o toque passar, e você permitia sem ver. Agora nada do Quil fica por cima de uma pergunta e, do Android 12 em diante, nada de outro app; no 8 a 11, o toque que passou por outra janela não vale e o Quil avisa.
- **Segurança, vale desde a 4.11.0:** uma chamada entre apps ainda podia começar no instante em que você tirava a permissão.
- **Segurança, vale para todas as versões anteriores:** um app com a internet negada ainda conseguia mandar dados para fora por uma página de erro do próprio endereço. Fechado, com 20 caminhos de saída testados nos dois motores. Apps em modo offline estrito nunca foram afetados.
- **Segurança e perda de dados, vale para as versões anteriores:** apagar uma pasta ou remover um app seguia os atalhos (links) criados ali por um programa do Linux e apagava também o que eles apontavam, até arquivos de outro app. Agora só o atalho é apagado.
- **Perda de recurso, vale para todas as versões anteriores:** num aparelho lento ou ocupado, o banco, a conexão ou o sensor que um app abria logo ao começar podia ser fechado sozinho, e o app recebia "Banco não aberto". Medido com a tela ocupada: 19 de 24 aberturas antes, nenhuma depois, nos dois motores.
- **Android 14 e mais novos:** a tela de configuração de alguns widgets de outros apps era bloqueada pelo Android 14 e o widget aparecia como cancelado; tocar numa notificação dentro da Central não abria nada no Android 17. O Quil agora autoriza essas telas quando é você quem toca.
- **Android 14, vale para todas as versões anteriores:** os comandos isolados (`Quil.shell`), as ferramentas em shell entre apps e os programas abertos pelo Node e pelo Python isolados falhavam com "sem permissão", porque só essa versão do Android fecha o shell do sistema. O Quil leva agora o mesmo shell e os mesmos comandos do Android e os usa ali.
- **WebView antigo:** o aviso pedia a versão 83, que não bastava. A versão mínima real é a 101.
- **Rede:** quando a conexão caía no meio da resposta, `Quil.accounts.fetch` dizia "Erro interno" e `Quil.http.fetch` dizia erro de arquivo. Agora o app recebe `network_error` ou `timeout` e sabe que pode tentar de novo. O mesmo vale para o fim de um login e para a conversa com a IA.
- **Biblioteca de jogos:** sair do app com o programa do Windows ou do DOS aberto não registrava a partida; o tempo, "Jogar de novo" e a compatibilidade só valiam para quem terminava o programa. Agora contam ao abrir e enquanto o app está na frente.
- **GeckoView:** notificações, compartilhar e o player na tela bloqueada não funcionavam em apps abertos por ele. Agora fazem o mesmo que no WebView.
- **Android 8 e 9:** escolher uma pasta abria uma lista vazia, sem a memória do aparelho.
- **WebView antigo:** os compiladores do Forge, `Quil.wasm` e os scripts agendados em JavaScript não rodavam. Em aparelhos de 64 bits usam agora o Node do próprio Quil.
- Cancelar um script agendado em Python ou Node não o encerrava.
- **Remover um app aberto** deixava a janela dele nos recentes, e a página ainda podia gravar enquanto os dados eram apagados. Agora o app é fechado antes; o mesmo vale para voltar a uma versão com os dados.
- **Cópia de segurança antes de atualizar:** com o app gravando, o banco copiado podia sair estragado ou a cópia não ser feita, sem aviso. O backup do Quil inteiro tinha o mesmo problema. Agora a cópia é conferida, e a tela avisa se não deu para guardar a versão anterior.
- **Atualização que falha no meio:** podia voltar para uma versão mais antiga do que a que estava instalada. Agora só volta para a cópia feita naquela hora.
- **Dados de apps removidos** podiam ficar no GeckoView e no WebView antigo. A limpeza agora é conferida no disco, alcança também o Cache Storage e continua na próxima abertura se o Quil for fechado no meio.
- **Cofre, cifra e assinatura no Android 9:** acima de 128 KB por vez, o Android guardava o conteúdo cortado sem avisar. Agora vai em pedaços e confere igual até 700 KB. O que já tinha sido guardado cortado por uma versão anterior não tem como voltar: guarde de novo.
- **Tarefas agendadas antes do Android 12:** com o aparelho em repouso profundo, o alarme tocava na hora, mas o script esperava alguém acordar a tela. Agora roda na hora, com a notificação de segundo plano.
- **GeckoView:** páginas de texto claro sem cor de fundo ficavam ilegíveis; `navigator.vibrate` e `navigator.getBattery` não existiam e paravam jogos que os chamam; a câmera da realidade aumentada dizia estar aberta sem aparecer, e agora o erro explica o que fazer.
- **Android 9:** abrir um app por atalho ou notificação criava uma segunda tela do mesmo app.
- O servidor de vídeo do Linux se dizia pronto em aparelhos em que não conseguia desenhar.
- **Privacidade:** o WebView podia mandar medições de uso ao Google, se o aparelho tivesse essa opção ligada. O Quil agora pede que ele não mande.
- Uma resposta da IA cortada pelo limite de tokens parecia completa; agora a conversa avisa.
- A lista de licenças trazia versões antigas e deixava de fora 26 bibliotecas.
- O APK levava duas ferramentas do WireGuard que só servem com root e nunca eram usadas.
- Direct3D 9 pela GPU do aparelho saía com a cor lavada.
- As telas voltavam ao topo ao girar o aparelho ou mudar o tamanho da janela.
- Um conselho do navegador no console aparecia como "este app teve um erro" (4.12.0 e antes).
- As janelas flutuantes e o roteiro usavam símbolos de texto que cada fonte desenhava de um jeito; agora são ícones.
- Programas do Windows de 16 e 32 bits demoravam mais de um minuto para abrir a janela; agora levam cerca de 21 segundos no mesmo emulador.
- O limite de quadros do perfil de desempenho não chegava aos programas do Windows e do DOS. Agora vale também neles, e muda com o programa aberto.
- Cancelar a abertura de um arquivo compactado logo no começo, num aparelho lento, esperava 20 segundos e mostrava o erro errado. Agora cancela na hora.
- **Android 8 e 9, vale para as versões anteriores:** comandos e programas isolados curtos, um logo depois do outro, podiam ser recusados com `busy`. Agora esperam a vez.
- **Vale para as versões anteriores:** se o Android encerrasse o navegador por falta de memória bem no instante em que o Quil apagava os dados de um app ou conferia o aparelho, o Quil inteiro fechava. Agora continua aberto e termina a limpeza depois.
- **Android 8:** a voz sem internet e a prova da GPU fechavam ao começar. Voltaram a funcionar.
- **Android 8 e 9:** os botões de navegação do sistema ficavam por cima do texto das telas; agora têm fundo.
- **TV, controle e teclado:** as setas não alcançavam o que não tem botão (as medidas no alto de Desempenho, textos longos); o teclado da tela subia só de passar por um campo; o começo de várias telas nascia escondido; o modo console mostrava dois contornos. Tudo corrigido, e em telas largas o botão Importar foi para a barra, sem cobrir um app.
- O que um programa manda para a página (tela, som, saída do terminal, downloads em pedaços) atravessava em texto, a 11 MB por segundo; agora vai em bytes, a 38 MB por segundo no mesmo emulador, e uma saída rápida demais espera a página em vez de encher a memória.
- Nos ajustes de um programa do Windows, a opção de limite de quadros não fazia nada, e "Aplicar" sem mudar nada reabria o programa.
- **Android 8 e 9:** abrir dois arquivos compactados em seguida podia dizer "ocupado"; agora o Quil espera a vaga.
- **Arquivos compactados danificados passavam sem aviso (4.12.0 e antes):** um `.zip`, `.tar.gz` ou backup do `Quil.backup` com um byte trocado podia ser aberto como se estivesse bom. Agora a soma de cada arquivo é conferida em zip, 7z, tar.gz, RAR 4 e 5, CAB e LHA, e nada é gravado se ela não bater. `.tar`, `.iso` e `.cpio` puros não guardam soma: neles não há o que conferir.
- **GeckoView:** escolher um arquivo numa página não entregava nada; a página recebia "cancelado". Escolher, baixar e usar a câmera agora funcionam nos dois motores.
- O agente podia continuar lendo o guia da `.skill` da versão anterior depois de o Quil ser atualizado.
- Abrir Detalhes, Desempenho, Controles ou Continuidade de um app que já foi apagado mostrava uma tela vazia. Agora diz o que houve e volta.
- Tocar em "Abrir" depois de instalar um programa do Windows, "Abrir de novo" ou "Tentar com" não mostrava nada por alguns segundos, com o botão ainda tocável. Agora a resposta é imediata.
- O menu do ícone de sair da tela cheia oferecia "Fazer o ícone sumir sozinho" mesmo quando ele já sumia sozinho.
- O cartão de boas-vindas do Início se repetia dentro das pastas.
- Num aparelho x86_64 com páginas de memória de 16 KB, o Node e o Linux embutidos falhavam sem explicação. Agora o Quil diz por que não abrem e usa a máquina virtual.
- **GeckoView:** uma página que pede uma pasta inteira recebia um seletor de arquivo. Agora o Quil avisa que esse motor não entrega pastas.
- Voltar da tela de um programa do Windows ou do DOS e abri-lo de novo logo em seguida podia trazer o estado de antes da última mudança. Agora a abertura espera o progresso anterior terminar de ser guardado.
- O diálogo de feedback, as perguntas e listas das páginas, a câmera, a realidade aumentada e o painel dos roteiros ainda tinham o visual antigo do Android. Agora seguem o do Quil, e os botões passam para a linha de baixo quando não cabem.
- O guia da `.skill` prometia formatos compactados (zst, lz4 e .z01) que o Quil nunca abriu.
- **Android 8 e 9, desempenho automático:** o sistema não informa o calor aos apps, e o Quil não reduzia nada quando o aparelho esquentava. Agora usa a temperatura da bateria.
- **Android 8 e 9, leitor de tela:** com dois apps falando, a voz do Quil escolhida como voz do sistema ficava muda, e quem pediu a fala esperava para sempre. Agora ela tem processo próprio e toda falha é avisada.
- **WebView antigo:** um app importado sem permissão de rede não abria nem oferecia o GeckoView. Agora abre, e a tela explica.
- **GeckoView:** uma página sem a marca `viewport` abria com letra minúscula; agora usa a largura do aparelho, como no WebView.
- `Quil.controlCenter.dnd` devolvia o modo antigo; agora devolve o que está em vigor.
- O guia da `.skill` dizia que WebGL 2 existe em todo aparelho; agora ensina a testar e a alternativa.
- No GeckoView, um app com outro na frente congelava (som, servidor, ferramentas emprestadas). Agora continua, como no WebView.
- Uma ferramenta do Nexus pedida logo depois de instalar o app que a oferece podia ser dada como inexistente.
- O leitor de tela que pedia ao Quil uma voz inexistente ficava esperando para sempre.
- Medidor sobre o app: em tela pequena, o resultado e os botões "Medir", "Perfil" e "Esconder" ficavam abaixo da borda, sem aviso; e 30 quadros apareciam em vermelho para quem tinha pedido 30.
- Início sem apps: usava um desenho diferente das outras telas vazias e mostrava dois botões de importar.
- Feedback e Erros contava duas vezes o erro crítico, contava avisos como "se repetem" e somava as repetições como erros diferentes: o número não batia com o do Início.
- Em aparelhos com o WebView antigo, o aviso do Início dizia que os apps não abriam mesmo quando abririam no GeckoView. Agora diz o que acontece e como atualizar, sem termos técnicos.
- As perguntas das páginas (`alert`, `confirm`, `prompt`) mostravam o endereço técnico do app e botões em inglês. Agora são iguais nos dois motores, com o nome do app, e uma página que insiste ganha o botão "Não mostrar mais".
- **Formulário de feedback:** refeito. O texto não corta com letra grande, os campos são legíveis no tema claro e o teclado não cobre mais os botões.
- O seletor de data e hora das páginas usava as cores antigas do Android.
- O exemplo "Estúdio Python" da `.skill` usava a máquina virtual sem declarar a permissão.

### Limites desta versão
- Direct3D 10 e 11 pela GPU do aparelho exigem OpenGL ES 3.2; sem ele, o programa usa o processador. DXVK só em programas de 64 bits.
- Num programa do Windows, o limite de quadros segura a tela; o programa em si só desacelera quando desenha pelo DXVK (Direct3D 8 a 11). No Direct3D 12, o VKD3D-Proton descarta os quadros a mais e o jogo só desacelera se a sincronia vertical dele estiver ligada. Em programas de 32 bits com OpenGL no motor leve, o limite não alcança o desenho.
- RAR com senha não abre: o leitor livre não decifra. O progresso guardado na Steam Cloud não é acessível a apps de terceiros.
- Transmitir do PC abre o Steam Link ou o Moonlight; o Quil não transmite sozinho.
- NPU por QNN fica fora até haver aceite da licença da Qualcomm e um aparelho para medir.

## 4.12.0 (versionCode 63) — V5.0, checkpoint 7 (NÃO é a V5 final): os 24 aprimoramentos do proprietário

Sem aparelho físico: o que exige hardware real fica BLOQUEADO. Provas só em emuladores (x86_64).

### Mudou de comportamento (leia antes de atualizar)
- **Apps abrem em tela cheia por padrão** quando não declaram nada. Quem declara `"display": "standard"` continua com as barras. Em Ajustes dá para voltar ao de antes.
- **O ícone de sair da tela cheia some sozinho após 4 segundos.** Em Ajustes, ou por app em Detalhes → Janela: mostrar sempre, some sozinho ou nunca mostrar. Com o TalkBack ligado ele fica à vista.
- **O botão Xbox/Guia abre a Central do Quil** dentro dos apps. Em Ajustes → Controle dá para devolvê-lo ao app.

### Novo
- **Sobre outros apps (M-06):** ilha, bolha, alça na borda com central própria, filtro de cor, informações ao vivo e páginas do app por cima dos outros (`Quil.overlay`, permissão `overlay.elements`).
- **Toques em outros apps (M-05):** roteiros de toque, arraste, pinça, texto e espera (`Quil.touch`, permissão `touch.outside`). Quem inicia é sempre o usuário, num painel com Parar; bancos, senhas, pagamentos, instalador e Configurações são recusados.
- **Controle (M-03):** Central do Quil com recentes, favoritos e todos os apps, navegável pelo controle; opção de abrir também fora do Quil.
- **Widgets (M-13):** até 20 por app, em três tamanhos, com gráfico, lista, botões que agem sem abrir o app, relógio e cronômetro que andam sozinhos e desenho livre; tela Widgets para escolher conteúdo, fundo, opacidade e tamanho do texto.
- **Importar qualquer arquivo (M-17):** um botão só, decidido pelo conteúdo: HTML, zip, tar, gz, xz, 7z, MHTML, Markdown, mídia, PDF, código, dados, .bat, programas e discos de DOS. `.exe` de Windows não roda no Android e o Quil diz por quê.
- **Receber pelo navegador (M-17):** o celular ou o computador abre um endereço da rede local e envia o app, qualquer arquivo ou o código que a IA escreveu; não precisa do Quil do outro lado. Em ⋮ → Receber de outro aparelho. Na Android TV, que não tem seletor de arquivos, é o que o Importar abre. O envio não é cifrado: a tela avisa.
- **Sites antigos (M-10):** Flash pelo Ruffle, React sem compilar e o modo `legacy`, com APIs que os navegadores retiraram.
- **Endereços locais (M-09):** porta lembrada por nome, `http://nome.local`, teste de cada endereço, QR pronto e aviso quando a rede muda.
- **Pastas e visualização (M-24):** pastas, grade, lista, ordem e favoritos na tela inicial.
- **Notificações por app (M-04, M-14):** o ícone do app na notificação e na barra de status, categorias, progresso, ações, resposta escrita na própria notificação, imagem, conversa e atualização ao vivo (`Quil.notifications.live`; em destaque no Android 16+). Categorias separadas por app: silenciar um não cala os outros.
- **Agendamentos e gatilhos (M-14):** tarefas na hora marcada ou quando algo acontece (tomada, internet, Wi-Fi, Bluetooth, aparelho ligado), com histórico, motivo do atraso e botão de testar no painel Processos.
- **Realidade aumentada (M-19):** cena 3D com three.js, luz, sombra, gestos e foto; vitrine pronta numa linha; código WebXR funciona sem mudança. Usa ARCore, ou câmera e sensores, ou 3D sem câmera, conforme o aparelho.
- **Distribuições Linux completas (M-07):** Ubuntu, Debian, Fedora, Arch e outras com o gerenciador delas (`Quil.linux.distro`), no Linux nativo.
- **IA local (M-08):** a tela Modelos de IA diz, antes de baixar ou carregar, se o modelo cabe; `Quil.llm` responde em JSON com o formato garantido e reaproveita a conversa anterior.
- **Entrar com um perfil do Quil (M-12):** `Quil.login()` abre a tela de perfis do Quil, sem servidor e sem conta; cada app recebe um identificador só dele.
- **Faixa do aparelho (M-01):** o Quil mede o aparelho e entrega aos apps a qualidade, os quadros por segundo, a memória e o tamanho de modelo certos; dá para trocar em Ajustes e por app.
- **O app no Android (M-20, M-22):** menu Compartilhar, atalhos com nome, janela compacta por cima dos outros, player na tela bloqueada e no fone, "salvar no mesmo arquivo" e escolher uma pasta.
- **Código comum da Web funciona:** `navigator.share`, `Notification`, `mediaSession`, seletores de arquivo e pasta, `wakeLock`, controles, Web Serial e Web Bluetooth, onde o WebView não tem. `threads` no manifesto liga `SharedArrayBuffer` e WASM com várias threads (provado no WebView 159; o 145 não tem).
- **Sites PWA e miniapps W3C (M-F07):** o .zip importa direto, com nome, ícone, cores, atalhos e Compartilhar do próprio manifesto.
- **Linguagens e motores feitos por apps (M-20, M-F04, M-F05):** um app pode criar uma linguagem de programação ou um motor e os outros usam (`Quil.forge`); arquivo na linguagem nova vira app pelo botão Importar.
- **Interface por app (M-F03):** um app pode ser a tela do Quil (`Quil.interface`), com 30 segundos de experiência e volta automática se falhar.
- **Continuar em outro aparelho (M-F06):** app, dados e o que estava na tela vão por código na rede local ou por arquivo (`Quil.session`); nenhuma permissão nem segredo vai junto.
- **Limitações do Quil (M-F08):** história de cada uma, conferência a cada versão, união de relatos parecidos (sempre reversível), dossiê e pedido revisado para a IA.
- **Correções `.quilpatch`, exportar o app sem dados (M-02), limitações percebidas pelas IAs (M-16)** e `Quil.sql` com transação de leitura e escrita (`db.transaction`).

### Corrigido
- **Permissão dada sem querer:** com controle ou teclado, o pedido abria com o foco em "Permitir sempre", e apertar o botão A sem parar num jogo concedia a permissão. Agora o foco abre em "Negar" e, em qualquer pedido que um app provoque, autorizar só vale depois de 0,7 segundo.
- **Android TV:** Importar, abrir e salvar arquivos não faziam nada, e os apps recebiam "cancelado". O foco do controle quase não se via nos botões, menus e diálogos; o primeiro OK depois de instalar se perdia; do Importar não se voltava aos apps com as setas.
- **TalkBack ligado com um app já aberto:** se outro serviço de acessibilidade já estivesse em uso, a página ficava muda. O Quil agora avisa e reabre o app.
- **Restaurar backup e desfazer:** o Android 16 podia impedir o Quil de voltar sozinho depois de reiniciar.
- **Formulários com o teclado aberto:** os botões Cancelar e Gravar ficavam escondidos atrás do teclado. Os diálogos encolhem, e Ajustes, Limitações, Feedback e a busca também recuam para o teclado.
- **Segurança:** retirar câmera, microfone, sensores, localização, internet ou área de transferência de um app aberto agora vale sempre na hora; às vezes a página continuava com o acesso até ser fechada. Duas permissões mudadas juntas não se desfazem mais, e um toque dado antes de o pedido aparecer nunca conta como "Permitir".
- **TV:** o botão Menu do controle abre as ações do app ou da pasta em foco, como segurar o OK.
- **Conversa com o agente:** um erro do servidor aparecia como código JSON, e sobrava um balão vazio de "digitando". Agora o Quil diz em português o que houve e o que fazer (contexto pequeno, endereço errado, chave recusada) e fecha o balão.
- **App instalado logo depois de abrir o Quil:** podia perder a pasta do Linux nativo, ou deixar de ser o app inicial, porque a limpeza de abertura usava uma lista de apps já velha. A tela dizia "Espaço insuficiente" com espaço sobrando.
- **Botão Xbox:** com um menu, diálogo ou pedido de permissão aberto, abre a Central em vez de sair do Quil.
- **SDK:** se uma API complementar da Web falhar num WebView antigo, o resto do `window.Quil` continua funcionando.
- Desfazer a restauração, apagar versões guardadas, conexões do agente, serviços de login e conversas agora pede confirmação.
- O botão Xbox saía do Quil nas telas de câmera, de receber arquivos e de configurar widget.
- **SDK e migração** (em Detalhes) não reconhecia `Quil.login()` e mostrava `Quil.login.current()` e `Quil.linux.distro.list()` como desconhecidas. Agora reconhece as duas formas e pede o Quil 4.12.0.
- **Instalar programas no Linux nativo** falhava, com um código sem sentido, quando o repositório do Termux estava sendo atualizado naquele minuto. Agora o Quil espera e tenta de novo até três vezes, e a mensagem diz o motivo.
- O teclado e o controle não chegavam à página até o primeiro toque: o app abria sem foco.
- `Quil.controlCenter`: `volume({ delta: 5 })` andava um passo só; em aparelhos com flash na frente, a lanterna podia acender o frontal.
- A sessão de realidade aumentada ficava aberta quando a tela falhava ao iniciar.
- Textos escuros sobre fundo escuro na Central.
- **Alarmes que sumiam:** a parada forçada e a retirada do acesso "Alarmes e lembretes exatos" apagavam os agendamentos para sempre; agora voltam quando o Quil é aberto.
- **Segredos no registro do sistema:** o que um app escrevia no console ia inteiro para o registro do Android; agora passa pela mesma máscara dos relatórios.
- **Botão Importar mudo no TalkBack** quando a lista estava rolada: agora tem nome sempre.
- Notificações demais eram descartadas pelo Android em silêncio: o Quil junta as atualizações e mostra sempre a última.
- `showSaveFilePicker` e `showDirectoryPicker` do WebView cancelam sozinhos: o Quil põe os seus no lugar.
- Página sem cor de fundo ficava ilegível no modo escuro.
- **Lista de apps fora do alcance:** em tela pequena com letra grande, o cartão de novidades ocupava a tela inteira e não rolava. Avisos e novidades agora rolam com os apps.
- **Envio preso:** se o outro aparelho sumia no meio da transferência, um novo aparelho esperava até 2 minutos. Agora quem prova ter o código assume na hora.
- Widget: com a letra do Android ampliada, a última linha saía cortada.
- Botões escolhidos e cartões usavam o roxo padrão do Android, fora da paleta e com pouco contraste.
- Nome de pasta quebrava no meio da palavra em tablet; opções de rádio tinham área de toque menor que 48 dp; o código de pareamento deixava uma letra sozinha na segunda linha.
- Limitações: o que um app não faz ficava para sempre "aguardando classificação". Agora dá para dizer que o limite é do próprio app, e quem traz a lista separada não aparece ali. Lista vazia não gera mais alerta ao importar.
- Central de permissões: nomes das permissões do Android no idioma do aparelho.
- Gatilho de Bluetooth: tratava a falta da permissão de aparelhos próximos sem deixar isso explícito (erro do lint).
- Na skill: o exemplo da linguagem Ipê não conseguia abrir nem salvar arquivos; guias que negavam recursos que já existem.

## 4.11.0 (versionCode 62) — V5.0, checkpoint 6 (NÃO é a V5 final): Nexus, ferramentas executáveis entre apps (M-F01, M-F02)

Mesma decisão do proprietário: sem aparelho físico; o que exige hardware real fica BLOQUEADO. Provas só em emuladores (x86_64).
Antes deste checkpoint só existiam o validador do `quil.exports.json` e o `Quil.ipc`; agora o contrato é EXECUTÁVEL.

### Novo
- **Nexus: ferramentas entre apps (M-F01, M-F02).** Um app declara em `quil.exports.json` (ou num bloco `<script type="application/quil-exports+json">` do
  próprio HTML) as ferramentas que oferece e outro app as usa por `Quil.nexus` (permissão `nexus`): `list`/`inspect` (catálogo vivo, com custo,
  permissões, esquemas e quem oferece), `invoke` (chama uma ferramenta; arquivos só por handle ou `{ path }` emprestado, progresso, `cancel`),
  `choose`, `bindings`/`unbind`/`history` e `watch` (o catálogo muda sem reiniciar) e, no provedor, `Quil.nexus.exports()` para conferir o que o Quil leu do
  pacote. A ferramenta roda num processo isolado do Quil (Node ou Python nativos, um por chamada), e não dentro da página do provedor.
  Contrato: campos opcionais novos `title`, `permissions`, `cost` (`kind`, `estimatedMs`, `memoryMb`), `locality`, `languages`, `idempotent`; `entry`
  pode ser `#id` de um bloco inerte `<script type="application/quil-tool" id>` (app de um arquivo só). Runtimes executáveis: `node`, `python`, `js`
  (rodado no Node); `wasm` e `shell` são aceitos pelo contrato mas NÃO executam nesta versão (o catálogo os mostra como indisponíveis).
- **Quem atende é sempre escolha do usuário.** Com mais de um provedor o Quil NUNCA escolhe sozinho: abre o diálogo "Qual app deve atender…?" sem nada
  marcado, com versão, custo, permissões e para onde vão os dados. Mesmo com um provedor só, o primeiro uso pede consentimento. "Sempre usar este
  app" (marcado por padrão) grava a escolha; desmarcado, vale só na sessão. A escolha cai se a promessa do provedor muda (hash do contrato):
  o diálogo volta a perguntar (`contract_changed`). Sem tentativa automática em outro app, sem failover.
- **Permissões e custo declarados.** O provedor só roda com as permissões que JÁ estão concedidas a ele (sem pedido no meio da chamada: falta de
  permissão vira `provider_unavailable`/bloqueado no catálogo); ferramentas de rede exigem aceite explícito e são recusadas para app em modo offline
  estrito (`network_blocked`), mesmo com escolha antiga gravada. Orçamento: 2 chamadas por app chamador, 3 por provedor, 6 no total, 40 por minuto,
  profundidade máxima 3 apps (ciclo A→B→A recusado com `cycle`; um app não usa as próprias ferramentas pelo Nexus).
- **Revogação no meio da chamada.** Revogar uma permissão que a chamada usa (do provedor ou do chamador) interrompe a ferramenta em andamento: o
  processo é encerrado, o chamador recebe `revoked`/`permission_denied` com mensagem clara, o resultado tardio é descartado e o histórico registra
  `ok=false`. Desligar, desativar ou REMOVER o provedor tira a ferramenta do catálogo na hora (eventos de `watch`), sem reiniciar nada.
- **Atualizar o provedor não perde o histórico.** O histórico e as escolhas são ligados ao app, não à versão: atualização que mantém a promessa
  conserva tudo; a que muda a promessa pergunta de novo. Remover o app apaga as suas escolhas e o histórico.
- **Ferramentas dos apps (tela nova).** No menu da tela inicial: catálogo por app, ligar/desligar cada ferramenta, escolhas gravadas, histórico de
  chamadas, processos "nexus-tool" e a chave "Incluir o catálogo na skill exportada" (desligada por padrão).
- **Catálogo vivo na skill e no agente.** A skill exportada leva `references/nexus-catalogo-vivo.md|json` (os apps e ferramentas DESTE aparelho,
  atualizados a cada instalação, atualização, desativação e remoção) só se o usuário ligar a chave acima; o agente interno ganhou a ferramenta de
  leitura `nexus_catalog`. Ao importar um app que oferece ferramentas, o aviso de aprovação diz quais.
- **Validador e SDK.** `validate.mjs` entende blocos embutidos, aponta ambiguidade entre arquivo e bloco, `wasm`/`shell` sem arquivo, handler que não
  existe e avisa de rede, permissões e do que não executa; schema `quil.exports.schema.json`, exemplos `nexus-leitor.html` e `nexus-consumidor.html`,
  `references/modules/nexus.md`, tipos em `quil.d.ts` e `SDK_VERSION` 4.11.0 (módulo `35-nexus.js`).

### Corrigido
- Lacuna encontrada nos testes: um app em modo offline estrito poderia, com uma escolha antiga de ferramenta de rede aceita enquanto o app ainda podia usar
  a rede, chegar a essa ferramenta; agora candidatas de rede saem da lista para o processo selado (`network_blocked`).
- O progresso da ferramenta (limitado a um por 100 ms) perdia o ÚLTIMO aviso; agora o último sempre chega.

### Limites desta versão (ver `controle/KNOWN-ISSUES.md`)
- `wasm` e `shell` só no contrato; publicar as ferramentas por MCP não foi feito; as escolhas do Nexus não entram no `.quilbackup`.
- Provado só no emulador x86_64 (Android 17): ARM64 e Android 8/9 (apenas 2 processos isolados) não foram exercitados; ferramentas `js` rodam no Node
  (só 64 bits); ferramentas de rede não foram exercitadas ponta a ponta; app fechado ou em janela flutuante não consegue abrir o diálogo (`not_chosen`).

## 4.10.0 (versionCode 61) — V5.0, checkpoint 5 (NÃO é a V5 final): as seis regressões R1–R6 da 4.9.0

Mesma decisão do proprietário: sem aparelho físico; o que exige hardware real fica BLOQUEADO. Provas só em emuladores. Este checkpoint corrige o que o
kit de verificação da V5 (`controle/kit-v5/verificacao`) reprovou na 4.9.0 (9 de 17); a prova final é rodá-lo contra o APK desta versão.

### Novo
- **Saídas de modelo e tempos (R1):** uma saída de `model.run()` chamada `_meta` era sobrescrita pelos tempos (`ms`, `runMs`) e a do modelo se perdia
  em silêncio. Agora todas as saídas do modelo chegam como são (um tensor chamado `__proto__` também não troca mais o protótipo do objeto) e os tempos
  saem por `Quil.models.timing(saidas)` → `{ ms, runMs }` (ou `null` se o objeto não veio de `run()`). `saidas._meta` continua trazendo os tempos,
  só que apenas quando o modelo não tem uma saída com esse nome. Função nova do SDK: 435 funções.
- **Validador do pacote (R2, R4):** `Quil.models.load` com `accelerator: "nnapi"` sem a permissão `accelerator` é ERRO (`cpu`, `xnnpack` e `auto` não
  exigem); valor de `accelerator` desconhecido e `npuOnly`/`fp16`/`nchw` fora de `nnapi`/`auto` também; `nnapi`, `report()` e as opções novas com
  `minQuil` abaixo de 4.9.0 são ERRO (sem `minQuil`, aviso). Em `quil.exports.json`, `entry` que não existe no pacote, handler não exportado
  (módulo `js`/`node`/`python`), extensão que não combina com o `runtime`, WASM sem o cabeçalho `\0asm`, esquema malformado e `network: true`
  sem permissão de rede passam a ser apontados, na pasta e no `.quil`.
- **Tela cheia e manifesto (R3, R5):** os modelos (`single.html`, `templates/bundle`) e os 7 exemplos declaram `"display": "immersive"`; a instrução de criação
  manda todo app novo declarar (o botão Sair e o Esc continuam sempre). O schema do manifesto passou a conhecer `created`, `display` e `zoom`.
- **Versão exata por função (R6, M-21/K48):** o catálogo (`assets/sdk-catalog.json`, `scripts/api.json`) guarda a versão em que cada método, função
  pública e opção (`models.load#accelerator`, 4.9.0) entrou, gerada dos fontes de cada versão 4.x (`tools/since-historico.py`), em vez de tudo da
  4.x como "4.0.0 ou mais nova" (`packages.confirm` é 4.8.0, não 4.0.0). O inventário de SDK por app usa as versões exatas e enxerga `models.load` com
  `accelerator`. Visto no emulador: o modelo oficial `single.html` (que testa `if (!Quil.feedback)` antes de usar) aparecia com ✖ em Detalhes, porque a
  leitura de texto não via o teste; agora uma função cujo módulo é testado em algum ponto do código (`if (Quil.x)`, `Quil.x &&`, `typeof Quil.x`) e que não é
  chamada por `Quil.call` não sobe o piso (a mesma regra do validador do pacote); aparece como informação, e a tela diz que a leitura não prova a ordem.

### Verificação desta versão
- `verificar.py` do kit contra o APK final: 17 de 17 (a 4.9.0 teve 9 de 17); `tools/sdk-tests/regressoes-v5.test.mjs` (22, com controles positivos e negativos); `testDebugUnitTest` 283 testes, 0 falhas; `lintDebug` 0 erros.
- No emulador (`Quil_Limpo`, Android 17, x86_64): atualização por cima do 4.9.0 (60) com a mesma assinatura, sem perder app nem permissão concedida; `ModelOutputNamesTest` (novo, ONNX Runtime real) 2/2, `AcceleratedModelsTest`, `SdkSectionUiTest`, `SdkMigrationFlowTest`, `WindowZoomTest` 22/22, `IsolatedAiTest`, `AcceleratedComputeTest`, `LimitationsTest`, `IsolatedSlotsTest` passaram; o modelo `single.html` abre em tela cheia e o botão sai dela. Detalhes em `controle/TEST-EVIDENCE.md`.

### Não verificado / bloqueado
- Nenhum aparelho físico: NPU/DSP/Hexagon, ARM64 real e hardware seguem BLOQUEADOS. `.aab` não gerado nesta versão.
- Testes instrumentados NÃO reexecutados na 4.10.0 (nada neles foi alterado): `AgentTest`, `AgentLocalModelTest`, `OAuthGatewayTest`, `LanguagesTest`, `DependenciesTest`, `LinuxVmLanguagesTest`, `LlmGpuTest`, `SystemScreensTest`, `WelcomeFlowTest` e os de Termux interno, Python, Node e SSH nativos.
- O validador distingue função protegida por teste de existência por leitura de texto (basta o módulo aparecer sozinho em algum ponto); não prova a ordem. O inventário de SDK continua sem ligar função a permissão (K48).
- Funções de 3.5.0 ou antes sem método de mesmo nome não têm versão registrada.

## 4.9.0 (versionCode 60) — V5.0, checkpoint 4 (NÃO é a V5 final): aceleração de modelos, boas-vindas e inventário de SDK por app

Mesma decisão do proprietário: sem aparelho físico; o que exige hardware real fica BLOQUEADO. Provas só em emuladores.

### Novo
- **Aceleração de modelos (V5 §12):** `Quil.models.load(path, { accelerator })` com `cpu` (padrão), `xnnpack` (CPU otimizada, isolado), `nnapi`
  (NPU/DSP/GPU pelo Android, num processo NÃO isolado `:onnxacc`, só com a nova permissão `accelerator`, de alto risco) e `auto` (nunca pergunta:
  NNAPI só com a permissão já em Permitir e um dispositivo NPU/GPU provado pela sonda; senão XNNPACK; senão CPU; cada recuo vem em
  `accelerator.fallbacks`). `model.report()` diz em que provedor do ONNX Runtime cada nó rodou (perfil por nó) e o veredito só afirma NPU
  com prova do dispositivo. `Quil.compute.accelerators()` ganhou `ort` (provedores), `qnn` (por que não está integrado) e `recommendation`.
  **Medido no emulador x86_64** (MLP 64→64→64→10, mediana de 30 rodadas): CPU 0,054 ms, XNNPACK 0,046 ms (3 de 5 nós), NNAPI na referência em
  CPU 0,36 ms (~7× mais lento); `npuOnly` não impediu o NNAPI de rodar o nó na referência em CPU. NPU de fabricante, QNN/Hexagon e o provedor
  WebGPU do ONNX Runtime NÃO foram validados nem integrados (K43–K47).
- **Boas-vindas e novidades (V5 M-23):** um card DENTRO da tela inicial (nunca uma janela por cima), uma vez por versão: "Bem-vindo" em instalação nova,
  "Novidades" ao atualizar. Fechar vale até a próxima versão (preferência local); "Ajuda e novidades" no menu ⋮ mostra o mesmo conteúdo sempre,
  offline (`assets/novidades.json`, cada novidade aponta a seção deste CHANGELOG que a comprova, conferido por teste). Quem abre o Quil por widget,
  notificação ou retorno do OAuth não passa por ele.
- **Inventário e migração de SDK por app (V5 M-21):** em Detalhes, "SDK e migração": o que o manifesto declara (versão, `minQuil`, permissões,
  runtimes, dependências) ao lado do que o CÓDIGO chama de fato (`Quil.<espaço>.<função>` e `Quil.call('...')`, comentários ignorados), com o
  catálogo do SDK gerado do código (`assets/sdk-catalog.json`). Mostra o piso de versão inferido (exato até a 3.5.0; "4.0.0" é "ou mais nova",
  salvo os métodos de `tools/since-methods.txt`), funções que o catálogo não tem, uso dinâmico que a leitura do texto não resolve e o que NÃO foi
  analisado. A única mudança aplicável é o campo `minQuil` do manifesto, depois de confirmar: pelo caminho normal de atualização (o `id`, os dados e
  as permissões concedidas ficam; o Quil guarda antes o código e os dados e "Versões guardadas" volta; se a instalação falha, desfaz sozinho).
  Pacote assinado e app sem manifesto são recusados sem mexer em nada.

### Corrigido
- O catálogo de limitações do agente ainda dizia que modelo em GPU/NPU e Vulkan/OpenCL/NNAPI "não estavam implementados": corrigido para o que existe.
- `ExamplesTest` (tela inicial de exemplo): o arrasto injetado levava ~740 ms num emulador carregado (0,22 px/ms contra o mínimo de 0,3 do gesto);
  o teste agora arrasta 320 px. O limiar do SDK não mudou.

### Não verificado / bloqueado
- Qualquer NPU, DSP ou Hexagon real (Qualcomm QNN, Samsung ENN, MediaTek NeuroPilot), OpenCL de fabricante, ARM64 (só x86_64), o provedor WebGPU do
  ONNX Runtime e o comportamento de um driver NNAPI de fabricante dentro do `:onnxacc`: sem aparelho. O QNN do ONNX Runtime NÃO está no AAR usado.
- Migração do Órbita Drive: o original (`br.orbita.drive`) não está no projeto (K41); só um HTML antigo e um pacote .quil foram migrados nos testes.
- O inventário de SDK não liga função a permissão (permissões realmente usadas não são inferidas) e não conhece a versão exata de cada função 4.x.
- A seção "SDK e migração" e o card de boas-vindas foram exercitados pela árvore de acessibilidade só no emulador (instalação limpa e atualização). Não exercitados: restauração de backup (o estado do card é preferência local), retorno do OAuth e notificação com o card aberto, e qualquer aparelho real.
- Testes instrumentados NÃO reexecutados na 4.9.0 (nada neles foi alterado; sem prova de regressão nesta build): `AgentTest`, `AgentLocalModelTest`, `OAuthGatewayTest`, `LanguagesTest`, `DependenciesTest`, `LinuxVmLanguagesTest`, `WindowZoomTest`, `LlmGpuTest`, `SystemScreensTest` e os de Termux interno, Python, Node e SSH nativos. Lista completa em `controle/TEST-EVIDENCE.md`.

## 4.8.0 (versionCode 59) — V5.0, checkpoint 3 (NÃO é a V5 final): linguagens, dependências, app limpo, datas, tela cheia nativa e zoom seletivo

Mesma decisão do proprietário: sem aparelho físico; o que exige hardware real fica BLOQUEADO. Provas só em emuladores.

### Novo
- **Linguagens (V5 §07):** `Quil.languages` (`list/ensure/run/spawn`), um contrato só para bash, Python, Node, TypeScript, C, C++, Go,
  Rust, Java, Kotlin, Lua, Perl, Ruby, PHP e R: `stdin` inteiro (depois dele vem EOF), `args` sem passar pelo shell, `files`, `env`,
  `stdout`/`stderr`/`exitCode` separados, `truncated` acima de 16 MB, eventos em fluxo, `timeout` e `signal` que encerram o grupo de
  processos inteiro, `limits` impostos pelo sistema, pasta própria apagada no fim, `offline` imposto pelo sistema. `ensure` instala o que
  falta (com a confirmação do Quil) e, se o programa novo pede uma biblioteca mais nova que a do bootstrap, roda `pkg upgrade` uma vez
  (`updated: true`). TypeScript roda no próprio Node; Go compila com `go build` (o `exit` do programa chega intacto). Vale no Linux
  nativo (permissão `termux` + Modo de código confiável) e na máquina virtual (permissão `linux`).
- **Gerenciador universal de dependências (V5 §08):** `Quil.packages.inventory/lock/verify/restore/conflicts/licenses/signatures/cache`.
  Cada app tem o próprio ambiente (pip, npm, pkg ou apk) e nada é compartilhado entre apps por cache. `lock()` devolve `quil-lock/2`
  (versão + sha256 da roda no pip, `integrity` no npm, versão exata nos pacotes do sistema; `lock({ legacy: true })` devolve o
  `quil-apk-lock/1` antigo e `restore` aceita os dois). `restore` confere tudo ANTES de mexer (digest do lock, motor e ABI, política de
  licenças, confirmação do usuário no Linux nativo), troca cada camada de uma vez e volta ao que estava se algo falhar; `offline: true`
  é imposto pelo sistema operacional. Roda compilada para outra ABI nunca é instalada e o Quil não compila código baixado por conta
  própria. Inventário de licenças em classes (triagem, não parecer jurídico), linha de base do bootstrap, `signatures()` (npm audit
  signatures, índice assinado do pkg), cota de 512 MB para o depósito de rodas por app. Documentação: references/runtimes/dependencies.md.
- **Exportar app limpo (V5 item 02):** em Detalhes, o app PARA DISTRIBUIR, sem nada do uso. Por lista positiva: só sai o que veio no
  pacote instalado (manifesto, código, ícones, assets, dependências incluídas); dados, bancos, cofres, versões guardadas, prévia, logs,
  caches e o armazenamento do WebView (localStorage, IndexedDB, OPFS) ficam fora por construção, e as permissões concedidas também. Prévia
  com a lista de arquivos, os endereços externos citados e os segredos suspeitos achados no código; o resultado é conferido (mesmos
  nomes e mesmos SHA-256) antes de entregar; a assinatura só segue junto se ainda for válida e a chave for a mesma. Compartilha por um
  endereço do FileProvider que serve exatamente o arquivo exportado e nada mais.
- **Datas do app (V5 item 11):** três datas com significado próprio: criação declarada pelo autor (`created` no manifesto; nunca
  inventada, "desconhecida" quando falta), primeira instalação neste Quil (não muda em atualização nem em restauração) e última
  atualização aplicada (uma atualização que falha não mexe nela). Guardadas em UTC e mostradas no fuso do aparelho na hora (trocar o
  fuso muda o texto, não o valor). `Quil.app.info().dates`, ordenação e filtro na tela inicial. Room 6 com migração testada.
- **Registro de limitações (V5 item 16):** o app traz `quil.limitations.json` (ou um bloco `<script type="application/quil-limitations+json">`)
  com o que a IA que o gerou não conseguiu fazer no Quil; o Quil lê como dado inerte (nunca vira código, permissão, link clicável nem
  instrução para outra IA), agrega por recurso e causa, conta apps e versões e mostra na tela Limitações.
- **Padrão de geração por IA (V5 item 18):** a skill e o validador passam a cobrar a política de tela (viewport, layout fluido, altura,
  áreas seguras, foco e navegação, texto, movimento, zoom, tela cheia). Só avisos: o app abre assim mesmo.
- **Tela cheia nativa (V5 item 15):** o manifesto declara `"display": "immersive"` e a janela já abre sem as barras, ANTES do primeiro
  desenho; quem decide, do mais forte ao mais fraco: o botão "Sair da tela cheia" (canto da tela, dentro da área segura, 48 dp, com nome
  para o TalkBack; no teclado, a tecla Esc faz o mesmo e não chega à página; BACK não sai da tela cheia), a escolha do usuário por app em Detalhes → Janela ("Seguir o app", "Sempre", "Nunca"), o
  pedido do app em tempo de execução e o manifesto. A página fica sempre dentro da área segura (barras, recorte da câmera e teclado, em qualquer
  rotação); em tela cheia o fundo é preto. `Quil.screen.immersive` agora devolve a política que vale (`source`). Ao voltar de um seletor,
  de um diálogo ou de outro app a política é aplicada de novo. Room 7 (`declaredDisplay`, `declaredZoom`) com migração testada;
  `display.info().window`.
- **Zoom seletivo (V5 item 22):** a escala da página é fixa por padrão (pinçar ou tocar duas vezes na barra, nos menus, nos botões e nos
  campos não muda nada); `Quil.zoom.attach` e `[data-quil-zoom]` ampliam só o componente marcado (pinça com arrasto, toque duplo, Ctrl+roda,
  teclado `+ - 0` e setas, três botões na tela para quem não faz o gesto, aviso para leitor de tela). O usuário libera o zoom da página em
  Detalhes → Janela; o manifesto pode pedir `"zoom": "page"`. O texto da página segue a escala de fonte do Android (`textZoom`).
  A hora dos toques é a carimbada pelo navegador, não a do processamento: a página ocupada não desfaz um toque duplo.
- **Ferramentas:** `tools/gesto_emulador.py` (gestos de toque de verdade pelo console do emulador, que o TalkBack enxerga como um dedo),
  serviço de teste que controla a lupa do Android, atividade de comparação com um WebView puro.
- **Inventário de limites (V5 §06):** `controle/LIMITES.json` e `LIMITES.md` com os 53 limites L01–L53 (origem: Android, produto, hardware,
  provedor, licença ou técnica; como foi verificado; valor real; alternativas que o Quil oferece); `python tools/limites.py` confere as
  constantes no Kotlin/JS, os testes e as alternativas citados e o valor escrito no guia (9 avisos: limite com a constante certa e sem teste
  em cima do valor).
- **Matriz canônica (V5 §01):** `controle/IMPLEMENTATION-MATRIX.json` passou a ser a única fonte (61 linhas históricas + as 57 linhas do
  comando, com cenário, esperado, medido, bloqueio e próximo passo); `python tools/matriz.py` confere e gera `controle/MATRIZ-VISTA.md` e o
  bloco de `MASTER-REQUIREMENTS.md`. As duas ferramentas entram em `tools\ci.ps1 -Rapido`.
- **Inventário de dependências e de licenças (V5 artefatos 23 e 24):** `docs/DEPENDENCIAS.md` (157 artefatos do APK de release) e
  `app/src/main/assets/licencas/inventario.json` (29 componentes embutidos, 157 bibliotecas, 87 pacotes do Linux) regenerados; os 19
  artefatos que apareciam como "POM não está no cache: conferir" (androidx e outros, que o Gradle resolve por `.module`) agora trazem a
  licença do POM baixado do repositório público de cada um, com endereço e SHA-256 em `tools/pom_verificados.json`.
- **Backup:** as datas do app, as escolhas de janela (`quil-window.json`) e o registro de limitações (`limitations.db`) já estavam nas
  pastas que o `.quilbackup` leva; o `BackupTest` em três fases passou a conferi-los depois de uma instalação limpa.

### Corrigido
- Uma atualização que falha não gasta o histórico de versões nem muda as datas do app.
- A tela cheia deixou de passar por baixo do recorte da câmera (medido: a página ficava por trás do furo; agora ocupa a tela menos o recorte
  em retrato, paisagem e paisagem invertida).
- `setSupportZoom(false)` sozinho não impedia o zoom da página no WebView (medido: escala 2,64 com uma pinça injetada): agora um script
  de início de documento fixa `touch-action: pan-x pan-y` na raiz; o componente marcado tem o próprio `touch-action: none`.
- O WebView não seguia a escala de fonte do sistema (medido: `rem` ficava em 24 px com a fonte em 1,5): agora `textZoom` acompanha.
- Textos de ajuda que diziam que o `env(safe-area-inset-*)` afasta a página do recorte (no Quil ele vale 0 e a página já é afastada) e o
  limite do "Termux" de ~51 mil caracteres (era do app Termux externo; o Linux nativo do Quil guarda até 16 MB por fluxo).
- Divergências entre o guia e o código achadas pelo inventário de limites: o corpo de um pedido ao servidor do app é de 2 MiB por padrão e
  vai até 16 MiB com `maxBody` (o guia dizia 16 MB sem condição); o teto de 4 MiB de saída é da máquina virtual Linux, não do WebAssembly; os
  limites do shell isolado e os limites em caracteres (não em KB) foram corrigidos.
- `Quil.gnss.info()` no Android 12 e 13: chamava `hasMeasurementCorrections()` e `hasSatelliteBlocklist()`, que só existem no Android 14 (API 34), dentro de um bloco que roda desde o Android 12; ali daria `NoSuchMethodError`. Os dois campos agora vêm `null` (desconhecido) antes do Android 14. Achado pelo lint (`NewApi`); o emulador API 37 não mostrava. O lint também achou um BOM literal no leitor do relatório de limitações (agora `'\uFEFF'`).
- Tela cheia sem saída para quem usa só o teclado: no WebView o Tab nunca chega ao botão nativo "Sair da tela cheia" (medido); a tecla Esc
  passou a sair da tela cheia enquanto o botão existe (fora disso a tecla é da página).
- Rede: um nome com vários registros A deixou de depender de um endereço só. `NetAccess.connectAny` tenta, em ordem (IPv4 primeiro, no máximo 4), cada
  endereço que o guarda de rede já conferiu, dividindo o prazo entre eles; só falha de conexão passa para o próximo (recusa de autenticação ou de chave de host
  nunca é mascarada). Vale para `Quil.tcp.connect` e para `Quil.ssh`/`Quil.tunnel` (fábrica de sockets do JSch). `NetFailoverTest` (6) e `TcpConnectTest` (3).
  Medido (18/12/2026): a porta 22 do localhost.run aceita só parte das conexões novas em qualquer um dos 3 endereços (3/8, 3/8 e 6/8 no emulador); o
  link público passou em 4 de 6 corridas seguidas e nas 2 que falharam os 3 endereços estouraram o prazo. O DNS do roteador do PC de testes não resolve
  `*.lhr.life`; com DNS privado `dns.google` no emulador o teste passa em cerca de 10 s (K40).

### Não verificado / bloqueado
- Janela flutuante, modo desktop, monitor externo, postura e dobradiça de um dobrável de verdade, tablet e TV de verdade e a TV (Android TV) com
  a política nova; tamanhos de tela só emulados por `wm size`/`wm density` (a imagem do emulador não traz `freeform_window_management`).
- TalkBack: o botão de saída foi lido e ativado com gestos reais (explorar e duplo toque); nos botões do zoom, o TalkBack explora o WebView
  como um todo (igual num WebView puro) e o duplo toque neles só foi provado com o foco de acessibilidade posto nos botões.
  O gesto de triplo toque da lupa do Android não foi exercitado (o emulador não o entregou); a lupa foi ligada por um serviço de teste.
- Rust, Kotlin e R nunca rodaram; ARM64 real; restauração e lock no apk da máquina virtual; `signatures().apk`.
- Continuam como na 4.7.0: Google real (cliente OAuth Android do proprietário), Custom Tab do Chrome (termos), NPU/OpenCL/GPU de celular.

## 4.7.0 (versionCode 58) — V5.0, checkpoint 2 (NÃO é a V5 final): Fase 2 (runtimes e computação) + contas OAuth/Google

Decisão do proprietário: sem aparelho físico; o que exige hardware real fica BLOQUEADO (controle/KNOWN-ISSUES K32).

### Novo
- **Vulkan Compute isolado (V5 §14):** `Quil.compute.vulkan.info/run` — GLSL 450 compilado no aparelho (shaderc do NDK,
  com cache) ou SPIR-V; buffers, push constants, tempo da GPU por timestamps. Estouro de tempo encerra o processo isolado
  sem liberar recursos ainda em uso pela GPU.
- **OpenCL do fabricante (V5 §14):** `Quil.compute.opencl.info/run` por dlopen (`<uses-native-library>`); sem driver, `unsupported`.
- **Aceleradores (V5 §12/§15):** `Quil.compute.accelerators()` lista o que o NNAPI declara (CPU/GPU/NPU/DSP) e executa um
  modelo de teste em CADA dispositivo, conferindo o resultado; QNN/Hexagon/ENN/NeuroPilot aparecem só como presença.
- **Roteador e benchmarks (V5 §10/§19):** `Quil.compute.route()` escolhe e explica (medição salva, disponibilidade real,
  aviso de extrapolação); `benchmark` com aquecimento, conferência com a CPU e medição salva; `matmul` com OpenCL.
- **Transferência binária (V5 §18):** quadros ArrayBuffer na ponte (sem base64); bytes nos parâmetros viram blocos.
- **LLM na GPU (V5 §16):** `Quil.llm.load(path, { gpu: true | 'auto' })` usa o backend Vulkan do llama.cpp (64 bits,
  Android 9+); sem pedido, nada vai para a GPU.
- **Perfil de CPU:** clusters por frequência e capacidade.
- **Contas conectadas (V5 §32–35):** `Quil.accounts` — OAuth 2.0/OIDC com PKCE pelo navegador do sistema, handles
  opacos, autorização por conta e por app, renovação, revogação; contas Google do aparelho pelo seletor do Android e o
  Play services; `Quil.google.drive` (pastas, busca, metadados, download, exportação, envio, pasta nova, renomear,
  armazenamento) e `Quil.google.gmail`. Ajustes > Contas conectadas. App de referência **Órbita Drive**.
- **Agente:** lê o raciocínio de modelos que "pensam" (`reasoning_content`) e avisa quando o limite de tokens acabou só
  pensando; testado com o LFM3 1.7B do Unsloth Studio.

### Segurança (auditoria independente da 4.7.0)
- Contas: cada conta conectada pertence a um app (login, tokens e escopos próprios) — a primeira versão compartilhava o
  token entre apps e deixava um app usar escopos de outro (crítico, corrigido antes da entrega). Provedores propostos por
  app são do app e imutáveis; hosts e servidores validados; cliente HTTP sem redirecionamentos e com guarda de DNS.
- Ponte: JSON aninhado demais e quadros enormes não derrubam mais o processo principal; teto de bytes em voo por página.
- Respostas dos processos isolados (GPU e LLM) conferidas antes de usar. Detalhes: controle/SECURITY-STATUS.md.

### Não verificado / bloqueado
- Google real (cliente OAuth Android do proprietário), Custom Tab do Chrome (termos não aceitos), NPU/OpenCL/GPU de
  celular, desempenho em aparelho. Detalhes: controle/KNOWN-ISSUES K24–K32.
## 4.6.0 (versionCode 57) — V5.0, checkpoint 1 (NÃO é a V5 final): Fase 1 + agente + MCP + backup integral

A 4.5.1 continua candidata: o proprietário recusou aceitar os limites; os testes possíveis sem celular foram feitos (K15,
K17) e o resto espera o Samsung A52 autorizar a depuração USB.

### Novo
- **Independência total do app Termux (V5 §06):** o Quil não procura, não chama e não pede permissão ao Termux
  (`RUN_COMMAND`, `<queries>`, receptor e cliente removidos; teste estático impede a volta). `Quil.termux.*` virou
  adaptador para os motores do Quil; `backend: 'external'` vale como `'auto'`.
- **Modo de código confiável (V5 §09):** o Linux nativo (proot com os pacotes do Termux) só existe com este modo,
  desligado por padrão, ligado SÓ pelo usuário em Ajustes, com aviso permanente na tela inicial e confirmação por app
  (opcional: a cada execução). Desligado, tudo vai para a máquina virtual isolada.
- **Modo offline estrito (V5 §54):** apps sem permissão de rede abrem num processo selado pelo kernel (seccomp:
  nenhum socket de rede, nenhum `connect`): WebRTC, WebSocket, fetch e DNS não saem (medido: 0 pacotes; no controle
  5 UDP + 4 TCP). Apps novos sem rede nascem estritos; Detalhes do app liga/desliga; `Quil.app.info().isolation`.
- **Bloquear a tela sem perder a digital:** `Quil.lockscreen.lock({method})` com acessibilidade mínima (sem eventos,
  sem ler a tela) — medido: o administrador força o PIN (`strongAuthRequired=0x2`), a acessibilidade não (`0x0`).
  `auto` prefere a acessibilidade; novo acesso especial "Acessibilidade (só bloquear a tela)".
- **Quil AI Agent Studio (V5 §37–47), primeira versão real:** Ajustes > Inteligência artificial e agente (desligado por
  padrão), conexões com servidores compatíveis com a OpenAI (Unsloth Studio, LM Studio, Ollama, llama-server, OpenAI…;
  chave no cofre presa ao host; http só para a rede local, marcado pelo usuário), pílula abaixo dos apps, conversa em
  fluxo com ferramentas reais (skill embutida por partes, catálogo do SDK, capacidades, hardware, apps, erros,
  workspace de projetos com histórico, validação, instalação com confirmação), instrução nativa do agente e auditoria.
- **Cliente MCP (V5 §36):** servidores Streamable HTTP em Ajustes; as ferramentas entram no agente e cada uma pede
  confirmação na primeira chamada da conversa.
- **Backup integral `.quilbackup` (V5 §48–50):** tudo o que o Quil guarda num arquivo (opcionalmente cifrado por
  senha, com os segredos recifrados no destino), inventário com SHA-256, relatório do que ficou de fora; restauração
  conferida antes de trocar, aplicada no reinício antes de bancos e WebView, com desfazer.
- **`Quil.gnss` (V5 §22):** satélites por constelação (C/N0, elevação, azimute, uso no fix, portadora), NMEA,
  medições brutas quando o chip oferece, capacidades e modelo do receptor; a posição ganhou `verticalAccuracy`,
  `speedAccuracy`, `bearingAccuracy`, `elapsedRealtimeNanos` e `ageMs`.
- Backup: agendamentos restaurados voltam PAUSADOS (Ajustes > Reativar); a fila do WorkManager não vai no backup.
- Agente: conversas longas tiram as voltas mais antigas inteiras para caber no contexto do modelo.
- Ajustes (nova tela), aviso de WebView antigo na tela inicial com "Atualizar o WebView".

### Corrigido
- O catálogo de capacidades dizia "Debian só pelo Termux" e "WebRTC sem bloqueio"; descrição do administrador dizia
  "como o botão liga/desliga" (medido: não é).

### Testes
- Novos: `TermuxIndependenceTest` (unidade), `NetSealTest`, `StrictOfflineTest`, `AgentTest` (contra o llama-server do
  Unsloth Studio e o servidor MCP de referência no PC), `AgentNetTest` (unidade), `BackupTest` (3 fases com instalação
  limpa), sondas `LockStrongAuthProbe` (K15) e `TvHomeChoiceProbe` (K17).
- K17 medido com controle remoto virtual no kernel (`uinput`): no diálogo da TV a linha do Quil não recebe foco.
- `GnssTest` (emulador: 6 satélites GPS, NMEA, campos de precisão; dados do receptor do emulador são sintéticos).
- Bateria completa no Android 17: 86 testes, 0 falhas; unidade: 193, 0 falhas.

## 4.5.1 (versionCode 56) — candidata a release da V4.5 (falta só o aparelho físico ARM; ver limites)

### Novo
- **Personalização** (`Quil.customization`, sem permissão): o tema do sistema para o app seguir — modo escuro, fonte,
  animações, contraste, a paleta do Material You (Android 12+, 5 famílias × 13 tons) e as cores do papel de parede (8.1+),
  com papéis prontos do Material 3; `applyCss()` põe tudo em variáveis CSS (`--quil-accent`, `--quil-surface`...) e
  acompanha as mudanças sem recarregar; `onChange()`; `gestures()` (toque, dois toques, pressionar, deslizar nos 4
  sentidos, pinça, borda) com `touch-action` escolhido pelos gestos pedidos.
- **Bloquear a tela** (`Quil.lockscreen.lock()`, permissão nova `lockscreen.lock`): o Quil como administrador do aparelho
  com UMA política (bloquear a tela), ativado pelo usuário na tela do Android e desligado na Central de permissões
  (novo acesso especial "Administrador do aparelho"); no máximo um bloqueio a cada 10 s por app.
- **Pacotes reais no Termux interno**, medidos sem o app Termux: `pkg install` python/git/nodejs/clang, pip no venv do
  app e npm na pasta do app; depois de instalar, o Quil apaga os `.deb` baixados (cada app tem o próprio Termux).
- Exemplo `exemplos/v4/tela-inicial.html` 2.0: tema do sistema, gestos, central rápida (volume, brilho, Não Perturbe,
  lanterna, mídia), widgets de outros apps, recentes e navegação por controle remoto.

### Corrigido
- **Termux interno: programas fora de `bin/` não achavam as bibliotecas** (ex.: `git clone` por https,
  `~/a.out`, tudo em `libexec/`). Os atalhos `/usr`, `/bin`, `/lib`... eram montagens duplicadas: o proot devolvia o
  caminho curto e o linker do Android (namespace "system" do `ld.config.txt` para `/data`) recusava. Agora são links na
  raiz falsa.
- **Termux interno: variáveis do proot vazavam para os programas** (`LD_LIBRARY_PATH` com a pasta do APK,
  `PROOT_LOADER`, `PROOT_TMP_DIR`...): `env -u` do sistema antes do programa. Um `proot` dentro do Termux interno
  (proot-distro) não herda mais o do Quil.
- **`Quil.wallpaper.preview` abria o seletor genérico "Usar como"** em vez do recortador do Android: a imagem ia com a
  extensão `.img` (o FileProvider dizia `application/octet-stream`) e o recortador não era visível ao Quil (falta de
  `<queries>` no Android 11+).
- Acesso especial ausente: o Quil abre a tela do Android no máximo uma vez por minuto por app e acesso (um app que
  consultava a mídia em intervalos prendia o usuário nas Configurações).
- **Android TV: `Quil.launcher.apps()` deixava de fora quase todos os apps** (só via a entrada de gaveta de celular;
  na TV os apps têm a entrada da TV): agora traz as duas, com o campo `tv`, e `launch` abre com a categoria certa.
- **Gestos:** a velocidade do deslizar vinha do relógio da página; com a página ocupada um deslizar rápido parecia
  lento e não era reconhecido (medido sob carga). Agora usa a hora do toque do sistema; "pressionar" só é confirmado
  depois de tratar toques atrasados (uma pinça virava "pressionar").

### Testes novos (emulador Android 17)
`TermuxPackagesTest` (pacotes reais), `CustomizationTest` (tema, CSS, modo escuro do sistema, gestos com toques reais,
bloqueio real), `SystemScreensTest` (mídia de outro app, tela de configuração de widget, prévia do papel de parede,
toque no bloco rápido, escolha do launcher no diálogo do Android — toques reais na interface do sistema), `ExamplesTest`
(os 7 exemplos da V4 instalados e abertos; a tela inicial usada por gesto).

## 4.5.0 (versionCode 55) — checkpoint da V4.5 (não é a release final da V4.5)

### Novo
- **Termux interno** (sem o app Termux): o bootstrap oficial do Termux 2026.11.29-r1 (83 pacotes: bash, coreutils,
  apt/dpkg/pkg, curl, OpenSSL, GnuPG, nano...) roda com o proot 5.1.107 do Termux, que vai no APK como biblioteca (o
  Android proíbe executar arquivos gravados pelo app). Cada app tem o próprio `$PREFIX` e `$HOME` (`files/termux/apps/<id>`).
  `Quil.termux.run` (saídas até 16 MB, env, binário), `Quil.termux.internal.*`, `Quil.linux.exec/spawn/readFile/writeFile/
  services`, `Quil.packages.*` (pkg/pip/npm) e `Quil.terminal.open` (PTY real, sem ttyd) usam o interno quando o app
  Termux não está instalado. Segurança: só com `termux` em **Permitir** e confirmação do risco na primeira vez (os
  programas rodam com a identidade do Quil; o proot não é fronteira de segurança); sem `network.internet` o sistema
  recusa sockets de rede (seccomp) e não há DNS; `openat2`/`io_uring` recusados; sem `/dev/binder`; remoção sem seguir
  links (lixeira + limpeza na abertura). Decisão AD-001 em `controle/ARCHITECTURE-DECISIONS.md`.
- **Processos e Execução** (⋮): programas do Termux interno e Python/Node nativos de todos os apps, com CPU, memória e
  quantidade de processos; encerrar um, os de um app ou tudo; o que mantém o Quil em segundo plano.
- **Central de permissões** (⋮): camada Android → Quil (8 acessos especiais e as permissões do Android) e camada
  Quil → apps (cada permissão e o estado em cada app).
- **Central de controle** dentro dos apps: `Quil.controlCenter` (volume, lanterna, brilho do sistema, Não Perturbe,
  mídia de outros apps, painéis do Android), `Quil.notificationListener` (notificações de outros apps; as do Quil nunca),
  `Quil.launcher.usage` (apps mais usados), `Quil.access` (acessos especiais). Permissões novas: `controlcenter`,
  `notifications.read`, `apps.usage`, `widgets.host`.
- **Telas iniciais** (⋮): escolher o launcher do Quil (ou a lista do Quil), histórico, voltar ao launcher do aparelho e
  **recuperação automática** (3 falhas ao carregar em 3 min fazem o Início abrir a lista do Quil).
- **Widgets de outros apps** num app do Quil: `Quil.appWidgets` (vincular com autorização do Android, configuração,
  posição sobre um elemento da página, remover).
- **Papel de parede**: recorte, prévia do Android e **animado por shader GLSL** (`Quil.wallpaper.live`, formato Shadertoy).
- **Tela adaptativa**: `Quil.display` (medidas, recorte da câmera, barras, teclado, taxa de atualização, brilho da
  janela, avisos de mudança) e controles (`Quil.display.gamepad`).
- **Android TV**: entrada no launcher da TV com banner; telas do Quil navegáveis pelo controle remoto.

### Corrigido
- Trocar o papel de parede (cores dinâmicas do Android 12+) recriava a tela do app e recarregava a página
  (`assetsPaths` em `configChanges`).
- Agendamentos usam alarme exato quando o acesso "Alarmes e lembretes exatos" está ligado.

### Mudança de comportamento
- App que declara só `termux`, sem o app Termux: antes rodava na máquina virtual (Alpine) com os caminhos do Termux;
  agora usa o Termux interno. A máquina virtual continua com `{ backend: 'linux' }` (arquivos gravados nela não
  aparecem no Termux interno).

### Não verificado nesta versão
Aparelho físico (nenhum); Termux interno em ARM64/armv7 (o emulador não permite); `pkg install` pela internet (não
autorizado baixar pacotes no teste); lanterna e mídia tocando; tela de configuração de widgets; Android 8 só pelo teste
sem WebView (o emulador traz WebView 69, abaixo do mínimo do Quil). Limites medidos em `docs/V45-LIMITES-MEDIDOS.md` §10–11.

## 4.4.0 (versionCode 54) — Feedback e Erros, Node nativo, Termux dispensável, tela inicial

### Novo
- **Central Feedback e Erros** (local, nada sai do aparelho): erros não tratados da página com rastro, falhas de
  chamadas do SDK, falhas do Python/Node nativos, quedas da página e falhas do próprio Quil (inclusive
  `ApplicationExitInfo` no Android 11+). Erros iguais viram um registro com contagem; segredos mascarados; 120 por
  minuto e 3000 por app. Estados do item 45 (nada vira "validado" sozinho). Tela global (⋮ > Feedback e Erros) e por
  app (Detalhes), com visão geral, erros, logs, feedbacks e notas da IA por versão, com a diferença entre versões.
  **Preparar atualização com IA**: pacote `.quilrepair` (código, erros, feedbacks, notas, ambiente, `quil.d.ts` e o
  prompt para a IA; nunca dados, bancos ou segredos).
- SDK: `Quil.feedback.open/send/button`, `Quil.errors.report/capture`, `Quil.logs.write/info/warn/error`,
  `Quil.diagnostics.list/summary/notes`. Notas da versão em `quil.development.json` ou
  `<script type="application/quil-dev+json">`; `fixedIssues` marca "corrigido segundo o desenvolvedor".
- **Node.js 24.22.3 LTS nativo**, isolado, sem permissão (64 bits): `Quil.node.run/runFile/runTypeScript/call/spawn/engines`
  com `engine`, ES modules, TypeScript; `require('quil')` e o `fetch` global pela ponte do Quil. Pacotes Android do
  repositório do Termux, sem o app Termux.
- **SSH e SFTP nativos** (JSch 0.2.25): `Quil.ssh.exec`, `keygen` (chave no cofre, não exportável), `keys`, `deleteKey`,
  `forgetHost`, `list/stat/upload/download/remove/mkdir/rename`, `forward`; chave do servidor guardada no primeiro uso
  e conferida (`host_key_changed`), ou fixada com `hostKey`. Verificação Ed25519 própria (o Android não a oferece).
- **Link público sem Termux**: `Quil.tunnel.start(porta, {provider})` — localhost.run (padrão), pinggy, serveo,
  servidor SSH próprio, ou `cloudflare` (cloudflared 2026.11.2 baixado para o Linux interno com SHA-256 fixo). Só
  portas de servidores do próprio app; confirmação a cada vez.
- **Tela inicial**: um app do Quil pode ser o launcher do Android (`Quil.launcher.setAsHome`, lista e abertura dos
  apps instalados, `openQuil`); **papel de parede** (`Quil.wallpaper`), **sobre a tela de bloqueio** sem desbloquear
  (`Quil.lockscreen`) e **blocos nas configurações rápidas** (`Quil.tiles`, 3 vagas). Permissões novas: `launcher`,
  `wallpaper`, `lockscreen`, `tiles`. A central de controle e a tela de bloqueio segura não podem ser substituídas
  (limite do Android).
- **Python e Node agendados** (`Quil.scheduler`, `script.engine: 'python' | 'node'`): o motor nativo isolado com a
  tela do app fechada, até 3 min; módulo `quil` só com a pasta do app e as permissões de rede salvas como Permitir.
  Com isso nenhum recurso do Quil exige o Termux.
- Central: abas Correções e filtro de Sugestões, filtro por versão, exportação JSON, limpar erros e logs de um app,
  indicadores de recorrentes, sugestões pendentes e corrigidos, análise "causa confirmada / provável / hipótese",
  captura de `console.log/info/debug` (cota própria), anexo de captura da tela no formulário do Quil (só se o usuário
  marcar), feedback nativo em Detalhes e num aviso no primeiro erro de cada abertura; `.quilrepair` com versões
  anteriores do código, capacidades e capturas (opcionais). SDK: `Quil.crashes.list`, `Quil.developerNotes.list`.
- Exemplo `exemplos/v4/tela-inicial.html`.

### Mudanças de comportamento
- `Quil.node` sem `engine`: apps que declaram `linux`/`termux` seguem no Linux; os demais usam o nativo.
- `Quil.ssh` sem `engine`: idem; `identity` com caminho de arquivo continua indo para o Linux.
- `Quil.tunnel.start(porta)` sem `provider` usa o localhost.run (antes: só pelo Termux).
- `Quil.ssh.serverStart` (Linux interno) agora oferece SFTP.
- Tela inicial do Quil: Skill e Sobre foram para o menu ⋮; aparece "⚠ N" quando há erros abertos.

### Validador e skill
- Avisa quando o app não tem botão de feedback ou notas da versão; recusa notas que não são JSON. Modelos com botão
  de feedback, `Quil.errors.report` e notas. Guias novos: `runtimes/node-native.md`, `modules/feedback-errors.md`,
  `modules/launcher-home.md`.

## 4.3.0 (versionCode 53) — Python nativo (início da Fase 2)

### Novo
- **Python nativo**: CPython 3.14.10 (pacote oficial de python.org) no processador do aparelho, num processo isolado
  do Android, sem permissão. `Quil.python.run/call/runFile` com `engine: 'native' | 'linux' | 'auto'`,
  `Quil.python.spawn` (saída em fluxo e entrada interativa) e `Quil.python.engines()`. Biblioteca padrão com SQLite,
  OpenSSL, zlib, decimal, ctypes e afins. Só 64 bits (arm64-v8a, x86_64).
- Módulo `quil` dentro do Python: arquivos da pasta privada do app e HTTP, com a identidade e as permissões do app.
- `Quil.capabilities()` informa `libraryAbi` e `translated` (bibliotecas rodando por tradutor).
- Exemplo `exemplos/v4/python-lab.html` (Quil Python Lab).

### Mudanças de comportamento
- `Quil.python` sem `engine`: apps que declaram `linux` ou `termux` continuam no Python do Linux (como antes); os
  demais, que antes recebiam `permission_denied`, passam a usar o nativo. O resultado traz `engine`.
- `Quil.models` (ONNX) responde `unsupported` quando as bibliotecas rodam por tradutor (instalação forçada como ARM num
  processador x86): antes o processo isolado caía e o app recebia `sandbox_error`.

### Investigado
- ONNX em ARM64: a mesma versão (1.32.0) nas 3.5, 4.1 e 4.2; a queda acontece com a biblioteca original da Microsoft
  num `dlopen` fora do Quil, sob o tradutor. Celular real não testado.
- WebRTC: `setBlockNetworkLoads` e proxy forçado também não seguram (10 pacotes). Registrado como bloqueado.

### Validador da skill
- Não exige mais `linux` para `Quil.python` (só para `install`, `uninstall` e `list`); a mensagem cita a versão real do SDK.

## 4.2.0 (versionCode 52) — Fase 1 da especificação V4.5

Esta não é a 4.5.0: só a primeira fase está pronta. O que falta está em [MATRIZ-V45.md](MATRIZ-V45.md).

### Compatibilidade
- Android mínimo passa de 10 (API 29) para **8.0 (API 26)**.
- Um único APK com `arm64-v8a`, `armeabi-v7a`, `x86_64` e `x86`; o llama.cpp agora vai também nas de 32 bits. O
  arquivo ficou menor (177 MB; era 190 MB) porque, com Android mínimo 8, o código passa a ir comprimido.
- No Android 8 e 9: processos isolados em vagas fixas (shell 4, ONNX 2, LLM 2, GPU 2; erro `busy` além disso);
  permissão de armazenamento para salvar em Downloads/galeria; confirmação de identidade pela tela de bloqueio;
  estado térmico indisponível.
- Em processadores de 32 bits, `Quil.llm` aceita modelos de até 1 GB.

### Segurança
- `Quil.shell`: o texto do comando de um app deixou de ser visível para o comando isolado de outro app.
- `Quil.git.setCredentials`: o token fica cifrado no cofre do app; nada em `~/.git-credentials` (o que a versão antiga
  gravou para o mesmo host é apagado). Novo: `Quil.git.removeCredentials(host)`.
- A descrição da permissão de internet deixou de dizer "100% offline": o WebRTC passa mesmo com a internet negada
  (medido; ainda sem correção).

### Para conferir no seu aparelho
- `exemplos/v4/diagnostico-aparelho.html` testa o que só rodou no emulador. Em especial o ONNX (`Quil.models`), que
  **falhou com as bibliotecas ARM64 no tradutor do emulador** (ver [V45-LIMITES-MEDIDOS.md](V45-LIMITES-MEDIDOS.md)).

### Correções de textos
- `Quil.capabilities()` ainda anunciava como indisponíveis a porta do Linux na rede e a execução com o app fechado
  (existem desde a 4.1) e o `Quil.llm` como só 64 bits.
- Tela de importação: explica que um app sem manifesto começa sem permissão e que o Quil pergunta antes de liberar.

### Mudanças de comportamento que um app antigo pode notar
- `Quil.git.setCredentials`: comandos `git` chamados por `Quil.linux.exec` não recebem mais o token; use `Quil.git`.
- `Quil.shell`: o texto do comando chega por variável de ambiente e é executado com `eval`; saída, entrada padrão e
  código de saída são os mesmos (testado). `ps` não mostra mais o texto do comando.

## 4.1.0 (versionCode 51)
Fim da dependência do Termux, menos o link público: porta do Linux na rede, servidor SSH, execução com o app fechado.
Detalhes em [AUDITORIA-V4.md](AUDITORIA-V4.md).
