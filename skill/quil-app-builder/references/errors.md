# Códigos de erro

Toda falha rejeita com `QuilError { code, message, permission? }`. Gerado a partir do código.

| code | significado |
|---|---|
| `accel_error` | A sonda de aceleradores (NNAPI) falhou dentro do próprio processo; a mensagem diz o motivo. O Quil segue normal. |
| `ai_http_error` | A API de IA respondeu com erro. |
| `already` | Não há o que fazer: por exemplo, `Quil.termux.internal.migrate()` num app que já usa o Linux do Quil. |
| `already_exists` | Já existe um item com esse nome (use replace: true quando disponível). |
| `ambiguous` | Mais de um app instalado oferece a linguagem ou o motor pedido: informe `from` com o id do app (a mensagem lista as opções). |
| `android_permission_denied` | Permissão do Android negada (o Quil sugere abrir as Configurações). |
| `android_special_permission_needed` | Falta um acesso especial do Android (o Quil abre a tela dele, no máximo 1 vez por minuto por app; antes de consultas automáticas, confira Quil.access.status()). |
| `android_too_old` | Exige uma versão mais nova do Android. |
| `app_not_found` | O app foi removido enquanto rodava. |
| `ar_install` | O Google Play vai instalar o Google Play Services para RA; volte ao app e tente de novo. `mode: 'sensors'` ou `'3d'` funciona sem ele. |
| `ar_unavailable` | ARCore indisponível, recusado ou incompatível. |
| `artifact_missing` | O arquivo do pacote não está no depósito ou no cache do app e o modo offline não deixa baixar. |
| `audio_busy` | O som está em uso por uma ligação ou outro app: tente de novo depois. |
| `auth_failed` | A autenticação falhou. |
| `auth_required` | A chave exige Quil.auth.confirm recente. |
| `auth_unavailable` | Sem bloqueio de tela configurado. |
| `backpressure` | Fila do WebSocket cheia ou fechado. |
| `bad_alias` | Alias de chave inválido. |
| `bad_archive` | Arquivo compactado inválido ou recusado. |
| `bad_args` | Parâmetros inválidos (a mensagem diz qual). |
| `bad_backup` | Backup inválido ou cortado. |
| `bad_code` | O código para continuar em outro aparelho foi digitado errado (32 letras e números). |
| `bad_data` | Dados, iv ou aad não conferem. |
| `bad_document` | O documento está danificado, incompleto ou não é do formato que a extensão diz. |
| `bad_engine` | O módulo do motor não exporta `create(host)`. |
| `bad_handle` | Canal, arquivo ou conexão já fechado. |
| `bad_image` | (4.12.0) O arquivo não é uma imagem que o Android consiga ler (PNG, JPEG, WebP, GIF, BMP, HEIF). |
| `bad_input` | Nexus: a entrada não confere com o inputSchema da ferramenta (a mensagem lista os campos). |
| `bad_key_type` | A chave não faz esta operação. |
| `bad_media` | Mídia não reconhecida. |
| `bad_method` | Método HTTP não aceito. |
| `bad_mode` | Modo inválido. |
| `bad_name` | Nome inválido (banco de dados ou coleção). |
| `bad_output` | Nexus: a saída do provedor não confere com o outputSchema, veio vazia ou passou do limite; o resultado é descartado. |
| `bad_package` | Nome de pacote recusado. |
| `bad_param` | Parâmetro SQL inválido. |
| `bad_password` | Senha errada ou arquivo alterado. |
| `bad_path` | Caminho inválido ou fora da área permitida. |
| `bad_peer` | Quem respondeu na rede não é o Quil do outro aparelho; gere outro código. |
| `bad_port` | Porta inválida. |
| `bad_provider` | Provedor OAuth inválido: client_id, endpoints https ou hosts de API faltando. |
| `bad_redirect` | Redirecionamento inválido. |
| `bad_request` | Pedido HTTP inválido. |
| `bad_scope` | scope deve ser private ou all. |
| `bad_shader` | O shader do papel de parede animado não compila neste aparelho (a mensagem traz o erro do compilador GLSL). |
| `bad_token` | Token do servidor fora das regras. |
| `bad_type` | Tipo de sensor desconhecido. |
| `bad_url` | URL inválida ou esquema não aceito. |
| `blocked` | Ação bloqueada por segurança. |
| `bluetooth_error` | Falha Bluetooth. |
| `bluetooth_off` | Bluetooth desligado. |
| `body_too_large` | Corpo do pedido grande demais. |
| `bridge_unavailable` | A ponte do Quil não existe nesta página. |
| `busy` | Já há uma operação igual em andamento, ou muitas ao mesmo tempo. |
| `camera_error` | A câmera falhou ao fotografar ou gravar. |
| `camera_unavailable` | Nenhum app de câmera. |
| `cancelled` | Cancelado pelo usuário, por stream.close ou por revogação. |
| `changed` | Outra pessoa entrou no app enquanto a sessão era guardada: nada foi gravado por cima. Guarde de novo. |
| `channel_muted` | (4.12.0) O usuário silenciou, nas configurações do Android, esta categoria de notificação do app (ou o app inteiro). Não insista: `Quil.notifications.channels()` mostra o que está silenciado. |
| `checksum_mismatch` | A imagem da distribuição baixada não confere com o SHA-256 publicado e foi apagada. Tente de novo; se repetir, a rede está alterando o arquivo. |
| `chunk_too_large` | Pedaço de arquivo grande demais. |
| `cleartext_blocked` | http/ws só na rede local ou no próprio aparelho. |
| `close_databases_first` | Feche os bancos antes. |
| `closed` | Conexão encerrada. |
| `compiler_error` | O compilador da linguagem falhou ou não devolveu `{js, diagnostics}`: é defeito do compilador, não do programa (erros do programa vêm em `diagnostics`). |
| `contract_changed` | Nexus: durante a chamada, o provedor foi atualizado com um contrato diferente; chame de novo e confirme a escolha. |
| `crc_error` | CRC inválido. |
| `crypto_error` | Erro do Keystore/criptografia. |
| `cycle` | Nexus: A chama B que chama A (ou o mesmo app duas vezes na corrente de chamadas); a mensagem mostra o caminho. |
| `denied` | O usuário não autorizou o vínculo na página do serviço. Siga sem ele e só peça de novo se o usuário tocar. |
| `deps_failed` | A saída de uma ferramenta de dependências veio em formato inesperado. |
| `depth_exceeded` | Nexus: mais de 3 apps na corrente de chamadas. |
| `disconnected` | A conta foi desconectada (ou os tokens não vieram no backup): conecte de novo. |
| `empty` | O documento não tem texto (por exemplo, um PDF só de imagens): ofereça OCR com `Quil.ocr`. |
| `exists` | Já existe (use overwrite quando disponível). |
| `exit_nonzero` | O programa terminou com erro (e.result tem a saída). |
| `gpu_error` | O shader não compilou ou a GPU falhou ao executar (a mensagem traz o registro do driver). |
| `grant_invalid` | Nexus: o arquivo emprestado não existe, não é de texto no inputSchema, ou deixou de estar aberto no app que chamou. |
| `health_error` | O Conexão Saúde recusou a operação. |
| `host_key_changed` | A chave do servidor SSH não é a guardada (ou a fixada em hostKey): possível ataque ou servidor reinstalado. Confirme com o usuário antes de Quil.ssh.forgetHost. |
| `host_key_unknown` | Servidor SSH desconhecido e strict: true. |
| `http_error` | O servidor respondeu com erro (downloads). |
| `install_failed` | A instalação da linguagem falhou ou o programa não executa depois de instalado (a mensagem traz o motivo dado pelo gerenciador de pacotes). Se o repositório estava sendo publicado naquele minuto, o Quil já esperou e tentou de novo até três vezes. Se o erro for "CANNOT LINK EXECUTABLE", o Quil já tentou atualizar os pacotes uma vez; tente de novo ou Quil.termux.internal.reset(). |
| `integrity` | SHA-256 diferente do esperado. |
| `internal` | Erro inesperado no Quil (registrado em Atividade). |
| `io_error` | Erro de leitura ou gravação. |
| `is_directory` | O caminho é uma pasta. |
| `json_incomplete` | O modelo parou antes de fechar o JSON pedido em `json`: aumente `maxTokens` ou simplifique o esquema. |
| `key_invalidated` | A chave foi invalidada pelo Android. |
| `language_missing` | A linguagem pedida não está instalada neste Linux e a chamada proibiu instalar (install:false), ou ela não existe no repositório deste Linux. Quil.languages.ensure(id) instala; Quil.languages.list() diz o que existe. |
| `limit_reached` | Limite de canais ou itens atingido. |
| `linux_error` | O Linux interno não ligou ou parou (a mensagem diz o motivo). |
| `linux_install_failed` | O Linux que vem no Quil não ficou pronto (a mensagem traz o fim da saída). Quase sempre é falta de espaço: libere e tente de novo. |
| `linux_stopped` | O Linux interno está desligado. |
| `location_disabled` | Localização desligada no aparelho. |
| `lock_invalid` | O lock de dependências não tem o formato quil-lock/2 ou está incompleto (a mensagem diz o que falta). |
| `manager_missing` | Python, Node ou o gerenciador pedido não está instalado neste app (instale com Quil.packages.install). |
| `memory_limit` | O programa isolado passou do limite de memória. |
| `midi_error` | Falha MIDI. |
| `migrate_failed` | A passagem do ambiente antigo para o Linux do Quil falhou e nada mudou: o antigo continua valendo. |
| `missing_actions` | `Quil.interface.ready()` não trouxe todas as ações essenciais (`status().essential`); a tela original do Quil volta se elas não vierem. |
| `missing_volume` | Falta uma parte do arquivo dividido (a mensagem diz qual): todas precisam estar na mesma pasta. |
| `modbus_exception` | Exceção Modbus. |
| `model_error` | O modelo ONNX não carregou ou não executou (formato, formas ou tipos). |
| `mqtt_refused` | O broker recusou. |
| `network_blocked` | Destino bloqueado pela política de rede (permissão do destino). |
| `network_error` | Falha de rede. |
| `nfc_error` | Falha na etiqueta. |
| `nfc_off` | NFC desligado. |
| `no_calendar` | Nenhum calendário gravável. |
| `no_lock` | O perfil do usuário não tem PIN nem digital; ele pode pôr um em Ajustes → Perfis do Quil. Siga sem a confirmação ou explique por que precisa. |
| `no_provider` | Nexus: nenhum app instalado oferece a ferramenta pedida. |
| `no_public_key` | Chave simétrica não tem parte pública. |
| `no_space` | Pouco espaço no aparelho. |
| `not_allowed` | O Android não permite isto agora (ex.: app fora da tela). |
| `not_chosen` | Nexus: o usuário não escolheu um provedor (cancelou o diálogo) ou não há tela para perguntar (janela flutuante, app fechado). |
| `not_empty` | A pasta escolhida pelo usuário não está vazia: use `removeEntry(nome, { recursive: true })` só depois de confirmar com ele. |
| `not_found` | Arquivo, item ou aparelho não encontrado. |
| `not_owner` | A porta não é de um servidor deste app (Quil.tunnel só publica portas do próprio app). |
| `not_signed_in` | Ninguém entrou neste app: chame `Quil.login()` a partir de um toque. |
| `notifications_disabled` | Notificações desligadas no Android. |
| `ocr_language` | Idioma de OCR indisponível (incluídos: por, eng; outros com trainedData). |
| `other_app` | Backup de outro app (allowOtherApp). |
| `out_of_memory` | Memória insuficiente. |
| `password` | O arquivo tem senha, ou a senha passada em `password` está errada. Peça a senha ao usuário; não a guarde. |
| `password_required` | Backup cifrado: informe a senha. |
| `path_blocked` | Caminho protegido. |
| `permission_denied` | O usuário negou (ou revogou) a permissão em e.permission. |
| `permission_not_permanent` | Agendamentos exigem "Permitir sempre" (e.permission) — peça para ajustar em Detalhes do app. |
| `permission_revoked` | O usuário retirou a permissão no meio da operação, que foi encerrada. |
| `port_in_use` | Porta ocupada. |
| `provider_gone` | Nexus: durante a chamada, o app provedor foi removido ou deixou de oferecer a ferramenta. |
| `provider_not_found` | Nexus: o app indicado em provider não oferece a ferramenta (ou a escolha do usuário já não existe). |
| `provider_unavailable` | Nexus: a ferramenta existe, mas não pode rodar agora (desligada, sem permissão do provedor, pacote inválido ou runtime ausente); a mensagem diz o motivo. |
| `quota` | O navegador do aparelho não aceitou o tamanho dos dados do app que vieram na cópia ou do outro aparelho. |
| `quota_exceeded` | Cota de armazenamento do app atingida. |
| `rate_limited` | Nexus: mais de 40 chamadas por minuto deste app. |
| `rate_not_allowed` | Taxa de sensor recusada. |
| `read_only` | Etiqueta protegida. |
| `record_error` | A gravação de tela não iniciou ou falhou. |
| `redirect_blocked` | Redirecionamento recusado (redirect: 'error'). |
| `refused` | O outro lado recusou: código de continuidade já usado ou vencido, ou o Android não abriu a janela compacta (o app precisa estar à vista e o recurso ligado). |
| `request_expired` | Pedido já respondido ou expirado (30 s). |
| `response_too_large` | Resposta maior que o limite (use stream ou download). |
| `result_too_large` | Resultado da consulta grande demais: pagine com LIMIT. |
| `revoked` | Nexus: durante a chamada, o usuário revogou a permissão, desligou a ferramenta ou desfez a escolha; o resultado tardio foi descartado. |
| `runtime_error` | O runtime embutido não carregou. |
| `runtime_not_declared` | Declare o runtime em "runtimes" no manifesto. |
| `sandbox_error` | O processo isolado falhou. |
| `script_error` | O código (isolado ou Python) terminou com exceção; a mensagem traz o rastro. |
| `secret_expired` | O segredo passou da validade (expiresAt). |
| `secret_host_denied` | O segredo não pode ir para este destino (regra hosts). |
| `secret_not_exportable` | Segredo preso a destinos ou não exportável: use Quil.secrets.placeholder no cabeçalho. |
| `sensor_unavailable` | O aparelho não tem o sensor. |
| `sftp_error` | O servidor recusou a operação de SFTP. |
| `spawn_failed` | O Android não deixou iniciar o programa (o número do erro vem na mensagem). |
| `speech_error` | Reconhecimento de fala falhou (speech_<motivo>). |
| `sql_blocked` | Comando SQL proibido. |
| `sql_error` | Erro do SQLite (a mensagem diz qual). |
| `ssh_error` | Falha da conexão ou do canal SSH (a mensagem diz qual; ex.: servidor sem SFTP). |
| `tampered` | O que chegou do outro aparelho veio incompleto ou alterado e foi descartado; nada mudou aqui. Envie de novo. |
| `termux_internal_needs_allow` | O Linux nativo exige a permissão termux em Permitir (não "só desta vez"): peça para ajustar em Detalhes do app. |
| `timeout` | Tempo esgotado. |
| `tls_error` | Certificado recusado ou TLS falhou. |
| `too_large` | Dados maiores que o limite. |
| `too_long` | Duração acima do limite. |
| `too_many_attempts` | Muitas tentativas seguidas com código ou PIN errado: espere o tempo que a mensagem diz. |
| `too_many_entries` | Entradas demais no arquivo. |
| `too_many_redirects` | Redirecionamentos demais. |
| `too_many_requests` | Requisições simultâneas demais. |
| `tool_failed` | Nexus: a ferramenta lançou um erro ou terminou sem resultado (a mensagem traz o que ela disse). |
| `trusted_mode_off` | O Linux nativo (proot) só roda com o Modo de código confiável, que só o usuário liga em Ajustes; sem ele use a máquina virtual (backend 'linux') ou Python/Node isolados. Não peça ao usuário para ligar sem explicar o risco. |
| `tts_error` | Falha ao falar. |
| `tts_language` | Idioma de voz indisponível. |
| `tts_unavailable` | Sem mecanismo de voz. |
| `tts_voice` | A voz pedida não existe neste aparelho (veja Quil.tts.voices()). |
| `tunnel_failed` | O serviço do link público não devolveu um endereço (a mensagem traz o texto dele). |
| `type_mismatch` | Foi pedido um arquivo onde há uma pasta, ou o contrário (em `showDirectoryPicker`, vira `TypeMismatchError`). |
| `unavailable` | Indisponível nesta situação (ex.: janela flutuante). |
| `unavailable_background` | O app está rodando fechado (sem tela): reabra para fazer isto. |
| `unavailable_floating` | Não funciona na janela flutuante: abra o app inteiro. |
| `unknown_method` | Método nativo inexistente (nome errado em Quil.call). |
| `unknown_permission` | Id de permissão inexistente. |
| `unreachable` | O outro aparelho não respondeu: os dois precisam estar na mesma rede, com o código ainda aberto na tela. Sem rede comum, envie por arquivo. |
| `unsupported` | O aparelho ou o Android não oferece isto. |
| `unsupported_encryption` | Tipo de cifra que o Quil não abre: RAR com senha e misturas raras de zip. Descompacte em outro programa ou use zip AES ou 7z. |
| `unsupported_format` | Formato de compactação não suportado. |
| `unsupported_runtime` | Nexus: o runtime da ferramenta não tem execução neste aparelho ou nesta versão (wasm e shell; Node e Python só em 64 bits). |
| `usb_error` | Falha USB. |
| `vault_corrupted` | O cofre não pôde ser lido. |
| `vpn_error` | A VPN não ligou (configuração, servidor ou Android). |
| `wrong_key` | Senha ou chave errada, ou o banco não está no modo (cifrado/comum) pedido. |
| `ws_failed` | WebSocket não conectou. |
| `zip_bomb` | Compressão suspeita. |
