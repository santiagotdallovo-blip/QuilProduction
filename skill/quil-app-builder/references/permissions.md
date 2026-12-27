# Permissões (ids exatos para o manifesto)

Declarar não concede: o usuário decide (Permitir / Perguntar / Negar). Gerado a partir do código do Quil.

## Arquivos

| id | nome | risco | o que concede |
|---|---|---|---|
| `storage.files` | Arquivos (seletor) | médio | Abrir arquivos que você escolher no seletor do Android, salvar arquivos (pasta Download/<app> ou onde você escolher) e baixar arquivos. |
| `storage.all` | Todos os arquivos do aparelho | alto | Ler, criar, alterar e apagar QUALQUER arquivo do armazenamento compartilhado (fotos, downloads, documentos, pastas de outros apps que o Android permita). Exige liberar "Acesso a todos os arquivos" para o Quil no Android. Um app mal-intencionado pode apagar ou copiar seus arquivos. |

## Rede e servidores

| id | nome | risco | o que concede |
|---|---|---|---|
| `network.internet` | Internet | médio | Carregar páginas, scripts, imagens e dados da internet (inclui Cloudflare Workers, Pages, R2 e D1), WebSocket e sockets para a internet, downloads grandes, inclusive pela rede nativa do Quil, que ignora as restrições de CORS dos sites. Sem esta permissão o Quil bloqueia esses acessos, mas no WebView NÃO o WebRTC (chamadas diretas) nem a conexão antecipada do navegador: um app ainda pode enviar dados por elas. O modo offline estrito, nos detalhes do app, fecha tudo. |
| `network.local` | Rede local | alto | Conversar com aparelhos da sua rede Wi-Fi (roteador, NAS, servidores locais, Tailscale) por HTTP, WebSocket, TCP e UDP, e descobrir serviços (mDNS). Aceita http puro só aqui. Não inclui o próprio aparelho (localhost). Atenção: com Internet também ligada, a página já pode alcançar dispositivos locais com HTTPS válido. |
| `network.loopback` | Serviços deste aparelho (localhost) | alto | Conectar a programas que rodam NESTE aparelho (127.0.0.1): servidores do Linux do Quil (terminal, Jupyter, IA local), e também de QUALQUER outro app que abra uma porta local confiando que só o próprio aparelho acessa. |
| `network.server` | Servidor no seu aparelho | alto | Abrir uma porta no aparelho e responder a outros dispositivos da rede (site, API, banco de dados, controle remoto, WebSocket, HTTPS). Qualquer pessoa na mesma rede (ou no hotspot) poderá tentar acessar. Mantém o Quil rodando em segundo plano com notificação fixa. |
| `vpn` | VPN (WireGuard) | alto | Ligar uma VPN com a configuração fornecida pelo app. Ela pode encaminhar o tráfego deste aparelho pelo servidor escolhido; quem controla o servidor vê para onde você se conecta. O Android pede autorização. |

## Linux e execução de comandos

| id | nome | risco | o que concede |
|---|---|---|---|
| `linux` | Linux isolado (máquina virtual) | médio | Rodar um Linux completo (Alpine, 32 bits) numa máquina virtual DENTRO deste app: Bash, Python, compiladores, FFmpeg, servidores e instalação de pacotes. Os arquivos do Linux ficam no espaço deste app, separados dos outros apps. A rede do Linux só funciona com as permissões de rede do app. Consome bastante memória, processador e bateria. |
| `termux` | Linux nativo | alto | Executar QUALQUER programa num Linux do próprio Quil: Python, Node.js, Git, SSH, compiladores, FFmpeg, instalar pacotes e abrir servidores. Não precisa do app Termux nem de internet para começar. Com o Modo de código confiável desligado (padrão), roda na máquina virtual isolada do Quil. Ligado (em Ajustes, só por você), roda no Linux nativo, muito mais rápido, com a pasta e a confirmação de cada app. Em aparelhos com Linux 5.19 ou mais novo, o próprio sistema impede o programa de abrir os dados dos outros apps do Quil; nos demais, um programa mal-intencionado poderia lê-los. Só permita a apps em que você confia. |
| `shell.sandbox` | Comandos isolados (shell) | baixo | Rodar comandos do Android (sh e utilitários) num processo ISOLADO pelo próprio sistema: sem acesso aos seus arquivos, aos dados do Quil, aos dados de outros apps nem à rede. Como em qualquer processo isolado do Android, ele enxerga o nome e os argumentos dos programas que outros comandos isolados estejam rodando naquele momento. Pode gastar processador e bateria. |
| `accelerator` | Aceleração de modelos (NPU/GPU) | alto | Rodar modelos de IA (.onnx) no NNAPI do Android para usar a NPU, o DSP ou a GPU do aparelho. Isso exige um processo SEM isolamento, com a identidade do Quil: um modelo malformado que explore uma falha do leitor do ONNX Runtime poderia ler dados dos outros apps do Quil. Sem esta permissão os modelos rodam isolados, só na CPU (inclusive com XNNPACK). Só permita a apps em que você confia totalmente. |

## Hardware

| id | nome | risco | o que concede |
|---|---|---|---|
| `bluetooth` | Bluetooth | alto | Procurar aparelhos Bluetooth por perto, conectar e trocar dados (BLE e Bluetooth clássico/serial). |
| `usb` | USB e serial | alto | Falar com aparelhos ligados por cabo USB/OTG (Arduino, ESP32, adaptadores seriais, equipamentos). O Android ainda pede autorização por aparelho. |
| `nfc` | NFC | médio | Ler e gravar etiquetas NFC encostadas no aparelho enquanto o app está na tela. |
| `midi` | MIDI | baixo | Enviar e receber mensagens de instrumentos e controladores MIDI (USB, Bluetooth ou virtuais). |
| `camera` | Câmera | alto | Usar a câmera do aparelho (imagem, vídeo, leitura de QR). |
| `microphone` | Microfone | alto | Gravar áudio pelo microfone e reconhecer fala. |
| `sensors` | Sensores de movimento e ambiente | médio | Acelerômetro, giroscópio, magnetômetro, luz, proximidade, pressão, umidade, temperatura e rotação. Taxas altas (até 200 Hz) permitidas. |

## Dados pessoais

| id | nome | risco | o que concede |
|---|---|---|---|
| `location` | Localização | alto | Saber onde você está (GPS), inclusive acompanhar o trajeto enquanto o app está aberto. |
| `contacts.read` | Ler contatos | alto | Ver nomes, telefones e e-mails da sua agenda. |
| `contacts.write` | Criar e alterar contatos | alto | Adicionar contatos à sua agenda (e ler para isso). |
| `calendar.read` | Ler agenda (calendário) | alto | Ver seus calendários e compromissos. |
| `calendar.write` | Criar e alterar compromissos | alto | Criar, alterar e apagar compromissos no seu calendário. |
| `sensors.body` | Sensores do corpo | alto | Batimentos cardíacos e outros sensores de saúde do aparelho. |
| `sensors.activity` | Passos e atividade física | médio | Contador de passos e detector de passos. |
| `health.read` | Ler dados de saúde | alto | Ler do Conexão Saúde (Health Connect) os tipos que você autorizar no Android: passos, batimentos, exercícios, peso, distância. |
| `health.write` | Gravar dados de saúde | alto | Criar registros no Conexão Saúde (passos, batimentos, exercícios, peso, distância). |
| `notifications.read` | Ler notificações de outros apps | alto | Ver as notificações de TODOS os apps do aparelho (de quem é, título e texto) e dispensá-las. Exige liberar "Acesso a notificações" para o Quil no Android. Notificações podem conter mensagens, códigos de verificação e dados pessoais. |
| `apps.usage` | Uso dos apps | alto | Saber quais apps você usou e por quanto tempo (para telas iniciais mostrarem recentes e mais usados). Exige liberar "Acesso ao uso" para o Quil no Android. |

## Aparelho e sistema

| id | nome | risco | o que concede |
|---|---|---|---|
| `screen.record` | Gravar a tela | alto | Gravar em vídeo a tela do aparelho, inclusive o que outros apps mostrarem. O Android pede autorização a cada gravação e uma notificação fica visível enquanto grava. Telas protegidas aparecem em preto. |
| `widgets` | Widgets na tela inicial | baixo | Mostrar informações deste app num widget da tela inicial (visíveis a quem olhar o aparelho). |
| `clipboard` | Área de transferência | médio | Ler e escrever o que você copiou (senhas copiadas podem aparecer). |
| `notifications` | Notificações | baixo | Mostrar notificações (limite de 10 por minuto); junto com "Lembretes agendados", também com o app fechado. O nome do app aparece em cada uma. |
| `schedule` | Lembretes agendados | médio | Agendar notificações para horas futuras, mesmo com o app fechado (o Android pode atrasar alguns minutos). |
| `ipc` | Conversar com outros apps do Quil | médio | Trocar mensagens com outros apps do Quil que também tenham esta permissão e estejam abertos. |
| `nexus` | Usar ferramentas de outros apps | médio | Pedir a outros apps do Quil que executem as ferramentas que eles declaram em quil.exports.json (ex.: reconhecer texto numa imagem). Você escolhe qual app atende cada ferramenta; ela recebe só o que este app enviar naquela chamada e nada mais. Uma ferramenta que usa a internet só roda com o seu aceite quando este app não tem rede. |
| `background` | Segundo plano | médio | Manter o app rodando com o Quil quando você sai dele (aparece uma notificação fixa com o botão Parar). Gasta bateria. Fechar o app o encerra, a menos que ele peça e você confirme que continue rodando fechado. |
| `overlay` | Tela flutuante | alto | Permitir que VOCÊ abra o app numa janela flutuante sobre outros apps (botão nos detalhes). Exige liberar "Exibir sobre outros apps" para o Quil no Android. |
| `overlay.elements` | Elementos sobre outros apps | alto | Mostrar, por conta própria, elementos sobre outros apps: ilha no topo, bolha, alça na borda, painel, filtro de cor e informações na tela. Uma notificação fixa diz quais apps estão fazendo isso, com o botão Parar. Exige liberar "Exibir sobre outros apps" para o Quil no Android. |
| `touch.outside` | Tocar na tela fora do Quil | alto | Executar roteiros de toques, gestos e textos em outros apps. Cada roteiro só começa quando VOCÊ aperta Iniciar num painel do Quil, fica no app que você escolheu e para com um toque em Parar ou ao bloquear a tela. Não atua em senhas, bancos, pagamentos, instalação de apps nem nas Configurações. Exige ligar o serviço "Quil: toques fora do app" na acessibilidade do Android. |
| `interface` | Ser a interface do Quil | alto | Ver a lista dos seus apps do Quil (nomes, ícones, pastas e datas), abri-los, organizá-los e, se VOCÊ aceitar, ser a tela que abre pelo ícone do Quil. Não vê os dados dos outros apps nem muda permissões. Para voltar: segure o ícone do Quil e toque em Interface original. |
| `launcher` | Tela inicial e apps instalados | alto | Ver a lista de apps instalados no aparelho (ela revela o que você usa), abri-los e, se VOCÊ escolher, ser a tela inicial do Android (botão Início). Para voltar ao launcher de antes: Configurações do Android > Apps padrão > Tela inicial. |
| `wallpaper` | Papel de parede | baixo | Trocar o papel de parede da tela inicial e da tela de bloqueio. |
| `lockscreen` | Aparecer sobre a tela de bloqueio | alto | Mostrar este app por cima da tela de bloqueio sem desbloquear (relógio, alarme, painel de casa). Quem pegar o aparelho bloqueado verá o que o app mostrar. O app NÃO substitui a tela de bloqueio do Android e não desbloqueia o aparelho. |
| `tiles` | Blocos nas configurações rápidas | baixo | Pôr até 3 blocos do app nas configurações rápidas (a cortina do Android). Você escolhe adicioná-los; o toque abre o app. |
| `controlcenter` | Central de controle | médio | Ver e mudar o volume, a lanterna, o brilho da tela (com o acesso especial "Alterar configurações do sistema" dado ao Quil) e o modo Não Perturbe (com o acesso a "Não perturbe"); controlar a mídia que toca em outros apps (com o acesso a notificações); abrir os painéis de Wi-Fi, internet, NFC e volume do Android. |
| `widgets.host` | Widgets de outros apps | alto | Mostrar dentro deste app widgets de outros apps instalados (relógio, agenda, e-mail, música...), como numa tela inicial. O widget mostra o que mostraria na tela inicial (pode incluir mensagens e compromissos). O Android pede a sua autorização para cada widget. |
| `lockscreen.lock` | Bloquear a tela | médio | Apagar a tela e bloquear o aparelho na hora, como o botão liga/desliga (por exemplo, dois toques numa tela inicial). Exige ativar o Quil como administrador do aparelho só com a política "bloquear a tela": com ela o Quil não apaga dados, não muda a senha e não vê nada. Depois do bloqueio, o Android pode pedir o PIN em vez da digital. |
