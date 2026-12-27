# Segurança

## Modelo de consentimento
Cada permissão, por app: **Permitir**, **Perguntar** (padrão) ou **Negar**.
- Importar não permite nada. Ao usar algo em "Perguntar", o Quil mostra: Permitir sempre / Só desta vez / Negar / Negar sempre.
- Revogar em Detalhes vale na hora: canais fechados (`stream.revoked`), página recarregada se a permissão valia para ela
  (internet, câmera, microfone, localização, sensores), serviços do Linux do app (máquina virtual ou nativo) encerrados.
- Permissões do Android (câmera, localização, contatos…) são pedidas depois, na primeira vez.
- Cada uso relevante vai para Detalhes > Atividade (sem conteúdo sensível).

Como o app deve se comportar:
1. Pedir no momento do uso, depois de um toque, explicando o motivo.
2. `await Quil.permissions.request('x')` para perguntar antes; `has` só consulta.
3. Negado → explicar o que fica sem funcionar e onde mudar. Nunca repetir em laço.

## O que os apps nunca conseguem
Dados do Quil ou de outros apps do Quil; `/data` de outros apps; root; permissões não concedidas; código nativo no
processo do Quil; falar com o próprio aparelho sem `network.loopback`; redirecionar um servidor remoto para o localhost.

## Obrigações do app que você escreve
- Nunca colocar segredo no arquivo; token do usuário em `Quil.secrets`.
- Servidor: `token` forte, `lanOnly` (padrão), `tls:true` quando houver dados sensíveis, validar e limitar TODA entrada,
  SQL só com parâmetros `?`.
- Conteúdo de terceiros na tela: `textContent`, nunca `innerHTML` com dados.
- Comandos: passar valores como argumentos (`Quil.linux.exec(script, {args})`), nunca concatenar texto do usuário no script.
- O Linux nativo (`termux`) roda com a identidade do Quil e só existe com o Modo de código confiável: peça `termux` só quando indispensável e mostre o que vai rodar.
- Túnel público (`Quil.tunnel`) expõe o servidor do app à internet e o serviço do túnel vê o tráfego: exija token no
  servidor atrás dele e não trafegue segredos.
- SSH: confira `hostKey` com o usuário na primeira conexão (ou fixe com `hostKey`); `host_key_changed` nunca deve ser
  contornado em silêncio com `forgetHost`.
- Tela inicial / sobre a tela de bloqueio: quem pega o aparelho vê o app; não mostre dados pessoais ali.
- Feedback e logs: nunca ponha senha, token ou dado pessoal em `context`, `data` ou mensagens (o Quil mascara os
  formatos conhecidos, mas não todos).

## Riscos que o usuário assume (explique)
- `termux` (V5): sem o Modo de código confiável (padrão) roda na máquina virtual isolada; com ele ligado pelo usuário
  em Ajustes, roda no Linux nativo: cada app tem a própria pasta e uma confirmação, e desde a 4.13.0 o núcleo do Android
  impede o programa de ler os outros apps (`status().internal.barrier === 'kernel'`; em aparelhos antigos, `'none'`: só o proot,
  que não protege). Revogar encerra os programas. O app Termux nunca é usado.
- `network.internet` + dados sensíveis: o app pode enviá-los para fora.
- `network.loopback`: alcança qualquer servidor local de outros apps.
- **Isolamento de rede (V5)**: no WebView comum, negar a internet bloqueia o que passa pelo Quil, mas o WebRTC da página
  e a conexão vazia de `<link rel="preconnect">` ainda saem (medido; no GeckoView, não). No **modo offline estrito** a página roda num processo que o kernel isola (seccomp: nem socket de
  rede nem `connect()`): WebRTC, WebSocket, fetch e DNS não saem (medido: 0 pacotes contra 5 UDP + 4 TCP no controle).
  Apps importados sem nenhuma permissão de rede nascem estritos; o usuário liga/desliga em Detalhes. Confira em
  `(await Quil.app.info()).isolation.networkGuarantee` (`'kernel'` ou `'best_effort_webrtc_possible'`). No modo estrito
  ficam negadas também: janela flutuante, tela inicial, widgets de outros apps, segundo plano e VPN. Para um app que
  promete "nada sai do aparelho", não declare permissões de rede e diga ao usuário que o Quil garante isso pelo sistema.
- Python nativo: o processo isolado não tem disco nem rede; o módulo `quil` alcança só a pasta privada do app e a rede
  permitida ao app. Ele tem os mesmos poderes da página (não mais).
- `shell.sandbox`: processos isolados do Android veem o nome e os argumentos dos programas uns dos outros (não os
  arquivos, o ambiente nem a memória). O Quil não põe o texto do comando na linha de comando; segredos vão por `stdin`.
- `Quil.git.setCredentials` guarda o token cifrado (Keystore) e o entrega só aos comandos de `Quil.git`; no Linux
  (máquina virtual ou nativo) ele chega ao processo de cada comando pela entrada padrão, nunca na linha de comando.
  Programas do mesmo app que rodem ao mesmo tempo no mesmo Linux podem lê-lo na memória do processo do git.
