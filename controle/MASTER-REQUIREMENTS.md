# Requisitos mestres — Quil Production V4.5 e V5.0 (OMEGA)

Fonte: "QUIL PRODUCTION V4.5 E V5.0 DEFINITIVA — ORDEM EXECUTIVA DE DESENVOLVIMENTO PARA TODOS OS AGENTES" (29/11/2026),
somada às especificações anteriores (V4.5 em 70 seções, ordem de continuidade), que continuam valendo.

Arquivos de controle (esta pasta): este, `IMPLEMENTATION-MATRIX.json`, `AGENTS-STATUS.md`, `CURRENT-BUILD.md`,
`NEXT-ACTIONS.md`, `KNOWN-ISSUES.md`, `TEST-EVIDENCE.md`, `ARCHITECTURE-DECISIONS.md`, `SECURITY-STATUS.md`.
O histórico de versões fica em [`docs/CHANGELOG.md`](../docs/CHANGELOG.md) (um só changelog, sem cópia).
A matriz detalhada da especificação V4.5 por seção continua em [`docs/MATRIZ-V45.md`](../docs/MATRIZ-V45.md).

## Estados (só estes)

PENDENTE · EM DESENVOLVIMENTO · IMPLEMENTADO · COMPILADO · PARCIAL · TESTADO EM EMULADOR · TESTADO EM HARDWARE REAL ·
VALIDADO · EXPERIMENTAL · BLOQUEADO · INCOMPATÍVEL · NÃO IMPLEMENTADO.

PARCIAL = parte do requisito existe ou só parte do aceite foi executada (já era usado nas linhas V5-* e agora consta da lista). TESTADO EM EMULADOR só quando o aceite do mestre foi executado no emulador; o que o emulador não alcança vai para `lacunas.externo` ou para `bloqueio` na matriz.

"VALIDADO" exige teste em hardware real ou aceite do proprietário com os limites escritos. Checkpoint não é release.

## Decisões do proprietário (29/11/2026)

| Pergunta | Resposta |
|---|---|
| Distribuição | APK direto: pode usar acessos especiais públicos que a Play recusaria (o AAB continua sendo gerado) |
| Downloads | Imagens de emulador Android TV API 36 x86_64 e Android 8 API 26 x86; bootstrap do Termux (4 ABIs) + proot, libtalloc, libandroid-shmem |
| Termux | "Termux interno do Quil Production e com Linux interno também, além do comportamento atual": criar e executar programas que dependeriam do Termux **sem o Termux no aparelho** — objetivo principal |
| Segurança do Termux interno | Permissão forte: só apps com `termux` em Permitir; confirmação na primeira vez explicando o risco; pasta própria por app; proot sem as pastas do Quil; risco documentado. APK companheiro isolado recusado |

## V4.5 — objetivos (nenhum pode ser adiado para a V5.0)

Os 12 requisitos V45-* (V45-TERMUX … V45-SKILL) estão na matriz canônica como linhas históricas, com o texto completo no campo `requisito`; o estado de cada um é o da matriz (vista gerada no fim deste arquivo).


Critério de aceite da V4.5: testes sem Termux e sem root; aparelhos físicos; release só validado ou com limites aceitos.

## V5.0 — depois da V4.5

Vulkan/OpenCL/NPU/Hexagon/DSP; IA local; sensores/GPS; OAuth, conectores, Google Drive (Órbita Drive); MCP; AI Agent
Studio; desenvolvimento dentro do Quil; chat e prévia; backup `.quilbackup` e restauração; automação; desempenho;
segurança (WebRTC); skill profissional; 25 apps de referência.

## Proibições

APIs, stubs, testes ou benchmarks fictícios; dependência escondida do Termux; aceleração falsa; declarar concluído o que
não foi verificado.

## V4.5 — situação (30/11/2026)

O proprietário **recusou** aceitar os limites da 4.5.1 por escrito ("deve fazer testes"): a 4.5.1 continua candidata e
os testes que faltam são feitos (emulador quando possível; Samsung Galaxy A52 conectado por USB). Nada foi promovido.

## V5.0 DEFINITIVA — OMEGA (ordem de 30/11/2026, 81 seções)

Fonte: "QUIL PRODUCTION V5.0 DEFINITIVA — OMEGA" (colada pelo proprietário em 30/11/2026). Base: 4.5.1 (56).
Decisões: downloads "Tudo o necessário" (relatados); 30/11 (depois do checkpoint 4.6.0): "autorizo tudo" e
**"descarte a possibilidade de usar um smartphone real"** — não haverá aparelho físico: o que exige hardware real fica
BLOQUEADO com o motivo. Agente testado com o Unsloth Studio do PC (modelo LiquidAI/LFM3-1.7B-GGUF carregado pelo
proprietário). Google: o APK mostra as contas do aparelho; o acesso às APIs do Google exige um cliente OAuth Android
registrado (pacote + SHA-1) na conta Google Cloud do proprietário — o Quil não cria credenciais.

Agentes (seção 03): numerados 01–14 na coluna "Ag."; o trabalho é feito em sequência nesta sessão; a auditoria
independente (seção 77) vai para um agente revisor separado.

Checkpoints: 4.6.0 (57) = Fase 1 (segurança) + agente/MCP/backup/GNSS; **4.7.0 (58) = Fase 2 (runtimes e computação)
+ OAuth/contas (Fase 4, adiantado a pedido)**.

Os requisitos V5-* por seção (V5-TERMUX-INDEP … V5-AUDIT) também são linhas históricas da matriz canônica, com seção, prioridade, agente e próxima ação.

## MASTER COMANDO V5 OMEGA (17/12/2026) — V5 + V5.1 numa única entrega

Fonte: "MASTER COMANDO PARA OS AGENTES DO ANDROID STUDIO — V5 OMEGA | V5 + V5.1" (colado pelo proprietário em 17/12/2026), com 57 linhas: 01–24 (os 24 pedidos da rodada), H01–H25 (obrigações históricas e melhorias técnicas) e F01–F08 (propostas V5.1). Cada linha tem o id `M-<código>` na matriz (ex.: `M-01`, `M-H05`, `M-F02`) e liga às linhas históricas por `legacy`. Decisão atual: a independência integral do Termux supera qualquer obrigação antiga de chamar o app externo.

Lacunas de fonte registradas (nada foi inventado): o projeto não tem `AGENTS.md`; a distribuição Órbita Drive 1.0.0 original (id `br.orbita.drive`) e a proposta original da V5.1 não estão no projeto, então as linhas F01–F08 não afirmam equivalência com um documento original; o texto do comando está no registro da sessão e nesta pasta de controle.

## Matriz (gerada)

Fonte única: `controle/IMPLEMENTATION-MATRIX.json`. Inventário de restrições L01–L53: `controle/LIMITES.json` (vista `controle/LIMITES.md`). Conferência e vistas: `python tools/matriz.py --vista` e `python tools/limites.py --vista`.

<!-- MATRIZ:INICIO -->
Build 4.12.0 (63); matriz atualizada em 2026-12-24. **Gerado por `tools/matriz.py` a partir de `IMPLEMENTATION-MATRIX.json`: não edite aqui.**

Legenda dos estados: PARCIAL = parte do requisito existe ou parte do aceite foi executada; só 'TESTADO EM EMULADOR' quando o aceite do mestre foi executado no emulador (o que o emulador não alcança fica em 'lacunas.externo' ou 'bloqueio'). '—' em 'lacunas' = nenhuma registrada (não prova ausência).

### Linhas do MASTER COMANDO V5 OMEGA (57) — resumo: PARCIAL 32, TESTADO EM EMULADOR 24, BLOQUEADO 1

| ID | Pri. | Título | Estado | Testes | Próximo passo |
|---|---|---|---|---|---|
| M-01 | P0 | Perfil automático | **PARCIAL** | 5 | Simular troca de monitor e aquecimento; medir em aparelho real. |
| M-02 | P0 | Exportar app limpo | **TESTADO EM EMULADOR** | 2 | Reimportar o pacote exportado em outro AVD limpo; medir pacote grande (centenas de MB). |
| M-03 | P1 | Central pelo controle Xbox | **PARCIAL** | 4 | Controle Bluetooth/USB real em telefone e TV. |
| M-04 | P1 | Notificações com identidade | **TESTADO EM EMULADOR** | 4 | Rodar NotificationsTest em Android 12 e 13. |
| M-05 | P1 | Interação fora do Quil | **TESTADO EM EMULADOR** | 3 | Conferir as regras de distribuição para serviços de acessibilidade se o app for para a Play. |
| M-06 | P1 | Sobreposição e central funcional | **TESTADO EM EMULADOR** | 3 | Medir latência e energia em aparelho real. |
| M-07 | P0 | Linux independente | **PARCIAL** | 6 | Cadeia própria de build e repositório; instalar as outras distribuições. |
| M-08 | P0 | Laboratório de IA local | **PARCIAL** | 5 | Medir em ARM64 real. |
| M-09 | P0 | Endereços locais e fixos | **TESTADO EM EMULADOR** | 6 | Exercitar os outros provedores de link público quando houver conta. |
| M-10 | P1 | Sites antigos e renderização | **TESTADO EM EMULADOR** | 5 | Decisão do proprietário sobre GeckoView. |
| M-11 | P1 | Criação e atualização (datas) | **TESTADO EM EMULADOR** | 2 | — |
| M-12 | P0 | Login nativo sem servidor próprio | **PARCIAL** | 3 | Google real quando o proprietário registrar o cliente OAuth Android. |
| M-13 | P1 | Central de widgets | **TESTADO EM EMULADOR** | 2 | Conferir em launchers de fabricantes. |
| M-14 | P1 | Ícones e trabalho de fundo | **TESTADO EM EMULADOR** | 4 | Economia de bateria de fabricantes em aparelho real. |
| M-15 | P0 | Tela cheia nativa | **PARCIAL** | 2 | AVD dobrável e televisor real; janela flutuante e desktop dependem de modos do sistema. |
| M-16 | P0 | Limitações percebidas pelas IAs | **TESTADO EM EMULADOR** | 2 | — |
| M-17 | P1 | Importação universal e compiladores | **TESTADO EM EMULADOR** | 5 | RAR depende de decisão sobre licença. |
| M-18 | P0 | Padrão da geração por IA | **TESTADO EM EMULADOR** | 2 | Medir com uma IA real (modelo do Unsloth) a geração sem mencionar a tela. |
| M-19 | P1 | AR e Google Play Services para RA | **PARCIAL** | 1 | Aparelho certificado para ARCore. |
| M-20 | P1 | Engines próprias e hardware | **PARCIAL** | 4 | Tempo por operação dentro do Vulkan (timestamp). |
| M-21 | P0 | Migração consciente de SDK | **PARCIAL** | 3 | Migrar o Órbita Drive original quando existir no projeto; inferir permissões realmente usadas (função → permissão). |
| M-22 | P0 | Zoom seletivo | **PARCIAL** | 1 | Gestos físicos e dobrável reais ficam BLOQUEADOS; demais cenários rodados. |
| M-23 | P1 | Boas-vindas e novidades | **TESTADO EM EMULADOR** | 2 | Restauração de backup não leva o estado do card (preferência local); retorno do OAuth e notificação não foram exercitados com o card aberto. |
| M-24 | P1 | Pastas e visualizações | **TESTADO EM EMULADOR** | 1 | Conferir na TV com controle. |
| M-H01 | P0 | APK universal | **PARCIAL** | 1 | Rodar em imagens do Android 9 a 15 e em aparelho ou imagem com páginas de 16 KB. |
| M-H02 | P0 | Catálogo único e .skill viva | **PARCIAL** | 1 | Comparar parâmetros, retornos e erros com a ponte real; exportação com hash e versão para a IA externa. |
| M-H03 | P0 | Isolamento e acessos especiais | **PARCIAL** | 5 | Teste de controle com tráfego sintético (DNS, WebSocket, workers) e a exceção x86 de 32 bits. |
| M-H04 | P0 | Execução unificada | **PARCIAL** | 5 | Interface única de tarefa e prova de paralelismo em Android 8/9 com quota excedida e processo morto. |
| M-H05 | P1 | Dependências e ambientes | **TESTADO EM EMULADOR** | 3 | Restauração offline de apk; conteúdo de signatures().apk; ARM64. |
| M-H06 | P1 | Sistemas convidados e WASM | **PARCIAL** | 2 | Avaliar QEMU de sistema sem root e um runtime WASI próprio. |
| M-H07 | P0 | Computação adaptativa | **PARCIAL** | 3 | ADPF/AHardwareBuffer quando houver aparelho; modo manual estrito já respeitado. |
| M-H08 | P1 | NPU, DSP e Hexagon | **BLOQUEADO** | 1 | Trocar o AAR por um build do ONNX Runtime com QNN só com Snapdragon para validar (afetaria todos os aparelhos ARM64). |
| M-H09 | P1 | Bibliotecas de IA e multimídia | **PARCIAL** | 4 | Escolher a biblioteca adicional e demonstrar carga própria (licença e tamanho). |
| M-H10 | P0 | Backup e restauração integral | **PARCIAL** | 3 | Falta de espaço (cota) e ABI diferente/outro aparelho físico (BLOQUEADO sem hardware); restauração seletiva. |
| M-H11 | P0 | Cofre e criptografia | **TESTADO EM EMULADOR** | 3 | Desbloqueio por digital em aparelho real. |
| M-H12 | P0 | Feedback e Erros | **PARCIAL** | 2 | Depurador (mapa de fontes, console, rede, consumo); queda do processo e reabertura localizando o evento. |
| M-H13 | P0 | Atualizar app e .quilpatch | **TESTADO EM EMULADOR** | 5 | Matar o processo durante a troca real (K60) em teste de estresse; aparelho físico. |
| M-H14 | P1 | Agent Studio e chat | **PARCIAL** | 3 | Visão e toque na prévia; cenários de falha de endpoint, modelo e memória. |
| M-H15 | P1 | MCP e automações | **PARCIAL** | 1 | Fluxos por evento, condição e ação, fila offline e webhook assinado com repetição idempotente. |
| M-H16 | P1 | APIs e conectores | **PARCIAL** | 2 | GraphQL, gRPC, SOAP, IMAP/SMTP e Graph; conta de teste real. |
| M-H17 | P1 | Rede e publicação | **PARCIAL** | 3 | Eco em LAN com segundo AVD; TLS inválido e DNS alterado. |
| M-H18 | P1 | Processos e Execução | **PARCIAL** | 0 | Teste com dois servidores, execução longa e IA, parando um fluxo. |
| M-H19 | P1 | Sensores, GPS e háptica | **PARCIAL** | 1 | Fusão de sensores e ampliação; medições reais exigem aparelho. |
| M-H20 | P1 | Bluetooth, USB e IoT | **PARCIAL** | 0 | Peripheral BLE e HCE de teste; Modbus TCP e HID. |
| M-H21 | P1 | Câmera, som e tela | **PARCIAL** | 0 | Teste com imagem de referência (OCR), gravação e parada; prévia embutida. |
| M-H22 | P1 | Serviços Android | **PARCIAL** | 0 | Testes de ausência de serviço e cancelamento por módulo. |
| M-H23 | P1 | Launchers, temas e personalização | **PARCIAL** | 3 | Falha em loop e TV sem papel Home. |
| M-H24 | P1 | Arquivos e bancos | **PARCIAL** | 2 | Streaming de arquivo maior que o heap e formatos adicionais. |
| M-H25 | P0 | Qualidade e regressões | **PARCIAL** | 2 | Relatório por modelo; completar os apps de referência (V5-REFAPPS); reduzir os avisos do lint. |
| M-F01 | P1 | Nexus e catálogo de ferramentas | **TESTADO EM EMULADOR** | 9 | K52–K57: runtime WASM isolado e política de `shell`; publicar as ferramentas no MCP do agente; guardar escolhas no backup; exercitar a exportação da skill pela tela. |
| M-F02 | P1 | Execução sob demanda entre apps | **TESTADO EM EMULADOR** | 10 | Rodar a mesma bateria num aparelho ARM64 real (K53) e as ferramentas de rede fora da JVM (K56). |
| M-F03 | P1 | Morph e interface do próprio Quil | **TESTADO EM EMULADOR** | 1 | Conferir em tela grande e TV. |
| M-F04 | P1 | Language Forge | **TESTADO EM EMULADOR** | 2 | Alvo WASM de exemplo. |
| M-F05 | P1 | Forge e extensões de engine | **TESTADO EM EMULADOR** | 1 | Motor em WASM de exemplo. |
| M-F06 | P1 | Horizon e continuidade | **PARCIAL** | 2 | Prévia em tela externa e perfil por tela. |
| M-F07 | P1 | Interoperabilidade sem engessar a criação | **TESTADO EM EMULADOR** | 1 | Registro de serviços entre apps por nome, se houver demanda. |
| M-F08 | P0 | Evolução assistida contínua | **TESTADO EM EMULADOR** | 3 | Ligar o dossiê ao resultado dos testes instrumentados. |

### Bloqueios (condição de desbloqueio e teste que falta)

| ID | Motivo | Desbloqueio | Teste que falta |
|---|---|---|---|
| M-03 Central pelo controle Xbox | A aceitação exige controle físico por Bluetooth e por USB e um aparelho (telefone e TV) sem emulação do botão Guia. | Implementação do modo sofá + controle físico (ou eventos injetados que o Android entregue ao app). | Abrir, alternar e fechar três apps sem toque; registrar o evento que chegou por Bluetooth e por USB; Home concedido e recusado. |
| M-07 Linux independente | A cadeia própria de build/repositório/cache exige infraestrutura de compilação cruzada e hospedagem de pacotes que não existem no projeto. | Decisão do proprietário sobre a infraestrutura (compilar as receitas e publicar o repositório) e licenças revistas. | Em instalação limpa, instalar do repositório próprio sem acesso ao do Termux, reiniciar e restaurar. |
| M-08 Laboratório de IA local | Rodar um modelo pequeno em ARM64 real e medir tempo até o primeiro token e tokens/s exige aparelho ARM64. | Aparelho ARM64 físico (descartado pelo proprietário). | Modelo pequeno offline em ARM64 comparado com CPU: TTFT, tokens/s, pico de RAM, backend real. |
| M-12 Login nativo sem servidor próprio | Falta o cliente OAuth Android do proprietário (pacote com.santiovox.quilproduction + SHA-1 33:E6:19:0E:48:7D:8C:5B:91:0B:89:61:9F:28:EB:A0:F9:96:3D:EE) e uma conta Google no aparelho; o Quil não cria credenciais nem aceita termos pelo usuário. | O proprietário cria o cliente OAuth Android no Google Cloud e informa o ID. | Conta Google real com o APK assinado: listar, baixar, enviar, exportar documento, cancelar, revogar e trocar de conta; drive.file versus leitura da unidade. |
| M-19 AR e Google Play Services para RA | O ARCore exige câmera de id 0 e aparelho certificado; o emulador não o oferece e o proprietário descartou aparelho físico. | Aparelho certificado para ARCore. | Posicionar, mover e reencontrar objeto; medir referência conhecida e publicar o erro. |
| M-H08 NPU, DSP e Hexagon | Não há aparelho com NPU/Hexagon; o emulador x86_64 não tem QNN e o proprietário descartou aparelho físico. | Aparelho Snapdragon compatível com QNN/HTP e licença de redistribuição das bibliotecas da Qualcomm. | Modelo conhecido em QNN confrontado com a saída em CPU, com profiling provando o operador e o provedor e detectando fallback parcial. |
| M-H20 Bluetooth, USB e IoT | A validação exige periféricos físicos (BLE, USB, NFC) e leitor de bancada. | Aparelho e periféricos físicos (descartados). | Periférico real: desconexão, pareamento recusado, pacote fragmentado, reconexão; loopback HCE em leitor de bancada. |

### O que o Android, o provedor, a licença ou o aparelho restringe (e não foi verificado)

- **M-01 Perfil automático**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-02 Exportar app limpo**: A reimportação foi no mesmo emulador (app apagado e reinstalado), não em outro aparelho.
- **M-03 Central pelo controle Xbox**: Eventos sintéticos: nenhum controle físico. O botão Guia é muitas vezes consumido pelo sistema.
- **M-04 Notificações com identidade**: API 37 e, nas partes nativas, API 26; Android 12/13 não exercitados. Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-05 Interação fora do Quil**: Regras da Play para acessibilidade não verificadas. Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-06 Sobreposição e central funcional**: Janela flutuante não abre seletores, câmera, diálogos, NFC nem impressão (L52). Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-07 Linux independente**: ARM64 real e Android 8 (falhas intermitentes do proot). Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-08 Laboratório de IA local**: ARM64 real BLOQUEADO; só modelos pequenos em x86_64.
- **M-09 Endereços locais e fixos**: Links públicos: só o localhost.run foi exercitado, e ele é intermitente (K40). Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-10 Sites antigos e renderização**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-12 Login nativo sem servidor próprio**: O Órbita Drive original não existe no projeto. Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-13 Central de widgets**: Só o launcher do emulador. Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-14 Ícones e trabalho de fundo**: Horário exato depende do acesso que a pessoa concede (L51). Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-15 Tela cheia nativa**: Dobrável real, hinge, monitor externo, janela flutuante e modo desktop: sem aparelho nem configuração no emulador.
- **M-17 Importação universal e compiladores**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-19 AR e Google Play Services para RA**: ARCore (planos, âncoras persistentes, profundidade e oclusão) BLOQUEADO: o emulador não cria sessão.
- **M-20 Engines próprias e hardware**: OpenCL e GPU de celular reais BLOQUEADOS.
- **M-21 Migração consciente de SDK**: Órbita Drive (br.orbita.drive) ausente do projeto (K41): migração dele não testada.
- **M-22 Zoom seletivo**: Triplo toque da lupa e gestos físicos: não reproduzidos no emulador.
- **M-23 Boas-vindas e novidades**: Instalação limpa em aparelho real e restauração de backup: não testadas (só emulador).
- **M-24 Pastas e visualizações**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-H01 APK universal**: Aparelhos de 16 KB e versões intermediárias do Android: sem imagem/aparelho.
- **M-H03 Isolamento e acessos especiais**: O WebRTC fura a permissão de internet no WebView comum (medido): só o modo estrito o impede (L13).
- **M-H05 Dependências e ambientes**: A assinatura do registro npm vale para o que o REGISTRO publicou (o npm não relê os bytes locais): a adulteração local é pega pelo hash do lock (hash_mismatch, testado); o pip não oferece assinatura (unavailable).
- **M-H06 Sistemas convidados e WASM**: SharedArrayBuffer só em WebView recente: provado no 159, ausente no 145 (L31); sem KVM, Docker nem root (L15).
- **M-H07 Computação adaptativa**: O proprietário descartou aparelho físico (30/11/2026): tudo que exige hardware real fica BLOQUEADO.
- **M-H10 Backup e restauração integral**: Outro aparelho físico: BLOQUEADO; chaves do Keystore nunca são exportáveis.
- **M-H11 Cofre e criptografia**: Troca de bloqueio de tela e digital reais não exercitadas. Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-H14 Agent Studio e chat**: Os testes dependem de llama-server/Unsloth rodando no PC (10.0.2.2).
- **M-H19 Sensores, GPS e háptica**: O proprietário descartou aparelho físico (30/11/2026): tudo que exige hardware real fica BLOQUEADO.
- **M-H22 Serviços Android**: Health Connect antes do Android 14 depende do app separado (L19).
- **M-H23 Launchers, temas e personalização**: Não substitui a cortina nem a tela de bloqueio segura (L03).
- **M-H25 Qualidade e regressões**: Sem hardware real, as linhas de hardware seguem BLOQUEADAS.
- **M-F01 Nexus e catálogo de ferramentas**: Emulador x86_64 apenas: ARM64 e Android 8/9 não exercitados (K53); ferramentas de rede não executadas ponta a ponta (K56).
- **M-F02 Execução sob demanda entre apps**: Emulador x86_64 apenas (K53); ferramentas de rede só na JVM e na recusa do processo selado (K56).
- **M-F03 Morph e interface do próprio Quil**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-F04 Language Forge**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-F05 Forge e extensões de engine**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-F06 Horizon e continuidade**: Provado na mesma máquina, não entre dois aparelhos.
- **M-F07 Interoperabilidade sem engessar a criação**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.
- **M-F08 Evolução assistida contínua**: Aparelho físico: não há (decisão do proprietário, 30/11/2026); só emulador x86_64.

### Complemento de 22/12/2026 (AD-01 a AD-26) — resumo: TESTADO EM EMULADOR 17, PARCIAL 6, EM DESENVOLVIMENTO 3

| ID | Pri. | Título | Estado | Testes | Vinculado a | Próximo passo |
|---|---|---|---|---|---|---|
| AD-01 | P0 | Independência integral do Termux | **TESTADO EM EMULADOR** | 7 | M-07, V45-TERMUX | Aparelho físico ARM64. Tela para passar ou apagar o ambiente antigo pronta em Ferramentas > Linux. |
| AD-02 | P0 | Computação real por CPU, GPU, NPU e DSP | **PARCIAL** | 0 | M-H07, M-H08 | QNN/HTP: exige aceite da licença da Qualcomm pelo dono e um aparelho Snapdragon; NNAPI com NPU de verdade só num aparelho. |
| AD-03 | P0 | Portabilidade e restauração | **TESTADO EM EMULADOR** | 8 | M-H10, M-F06, M-02 | Aparelho físico; registros de Service Worker não viajam (limite documentado). |
| AD-04 | P0 | Agent Studio, MCP, conectores e Nexus | **PARCIAL** | 0 | M-H14, M-H15, M-H16, M-F01, M-F02 | Login real e renovação de conta de teste: depende de uma conta que o dono forneça. |
| AD-05 | P0 | Homologação de produção | **EM DESENVOLVIMENTO** | 0 | M-H25 | Android 10 a 12, ARM64 e armv7 sem emulador próprio; aparelhos de verdade dependem do dono. |
| AD-06 | P1 | Interface moderna e central de controle | **TESTADO EM EMULADOR** | 2 | M-06, M-03, M-F03, M-H23 | DeX e controle reais; latência no APK final |
| AD-07 | P0 | Componentes GPL e RAR | **PARCIAL** | 5 | M-20, M-H09 | Medir o peso do GeckoView por ABI e a abertura no APK de entrega; repetir o SBOM nele. |
| AD-08 | P1 | Ajustes > Conexões > Steam | **TESTADO EM EMULADOR** | 1 | M-12 | Login com uma conta real, que só o dono pode fazer. |
| AD-09 | P1 | Biblioteca de jogos e aplicativos | **PARCIAL** | 0 | M-24 | Comparar uma conta real com o conjunto visível autorizado (conta do dono). |
| AD-10 | P0 | Aquisição legítima, instalação e atualizações | **TESTADO EM EMULADOR** | 2 | M-H18 | Falta de espaço real num jogo de vários GB; download pela Steam não é oferecido a apps de terceiros. |
| AD-11 | P1 | Execução local Windows x86 e x64 em ARM64 | **TESTADO EM EMULADOR** | 1 | M-H06 | ARM64 com Box64 exige aparelho: preparado e nunca executado. |
| AD-12 | P1 | Gráficos para PC | **TESTADO EM EMULADOR** | 3 | M-H07 | Vulkan na GPU do aparelho e drivers Turnip/Mali: só com aparelho físico. |
| AD-13 | P1 | Importação inteligente de .exe, .bat e .cmd | **TESTADO EM EMULADOR** | 4 | M-17 | Programas comerciais grandes e Win16: sem arquivo próprio para testar. |
| AD-14 | P1 | Transmissão remota opcional | **EM DESENVOLVIMENTO** | 0 | M-H17 | Medir latência, som e reconexão exige um PC com a Steam ou o Sunshine ligados. |
| AD-15 | P0 | Saves e conflitos | **TESTADO EM EMULADOR** | 1 | M-F06, M-H10 | Steam Cloud não é acessível a apps de terceiros: a tela diz isso. |
| AD-16 | P1 | Banco de compatibilidade baseado em evidências | **PARCIAL** | 3 | M-16 | Juntar provas de jogos reais em aparelho físico. |
| AD-17 | P1 | Painel de desempenho por aplicativo | **TESTADO EM EMULADOR** | 1 | M-01, M-H07 | aparelho real (sustentado do fabricante, 120 Hz) |
| AD-18 | P1 | Controles profissionais | **PARCIAL** | 0 | M-H07, M-08 | shaders/tradução de arquitetura (Box64) por programa, com o AD-12 |
| AD-19 | P1 | Ajuste automático por carga e aparelho | **TESTADO EM EMULADOR** | 1 | M-01 | carga de 20 min em aparelho físico |
| AD-20 | P1 | Monitor e laboratório de desempenho | **TESTADO EM EMULADOR** | 2 | M-20, M-H25 | GPU, consumo e 20 min em aparelho físico |
| AD-21 | P1 | Entrada, acessibilidade e modo console | **TESTADO EM EMULADOR** | 3 | M-03, M-15 | Controle físico Xbox/PlayStation e TV real (sem aparelho). |
| AD-22 | P1 | Seleção de motor de renderização por app | **TESTADO EM EMULADOR** | 4 | M-10, M-22 | Medir tamanho por ABI e abertura no build de release; janelas flutuantes continuam só no WebView. |
| AD-23 | P1 | Central de arquivos, voz e acessibilidade | **TESTADO EM EMULADOR** | 2 | M-H24, M-H09 | Aparelho real |
| AD-24 | P0 | Segurança dos programas importados | **TESTADO EM EMULADOR** | 4 | M-H03 | Repetir na regressão final; kernels abaixo de 5.19 ficam só com o PRoot e a tela avisa. |
| AD-25 | P1 | SDK e .skill atualizados junto de cada recurso | **TESTADO EM EMULADOR** | 1 | M-H02, M-18, M-21 | Repetir o aceite com uma IA que nunca viu o repositório (os três apps foram escritos por quem conhece o código). |
| AD-26 | P0 | Fechamento e evidências | **EM DESENVOLVIMENTO** | 1 | M-H25 | Aparelho incompatível (Android 8 x86), APK assinado, SBOM, fontes e relatório por APK. Título comercial e aparelho real dependem do dono. |

### Achados N1–N5 da auditoria da 4.11.0 — resumo: TESTADO EM EMULADOR 3, VALIDADO 2

| ID | Achado | Estado | Testes | Observado |
|---|---|---|---|---|
| N1 | Cancelamento durante a abertura de arquivos | **TESTADO EM EMULADOR** | 4 | SDK: sinal conferido antes e depois de cada abertura e logo antes do envio; cancelado na preparação termina em cancelled, fecha os handles próprios (inclusive um que chega depois) e envia zero nexus.invoke. Simulação do kit: antes []/durante [fs.openRead, files.close]/normal com 1 invoke. Android: provedor contador grava em arquivo privado; cancelado antes e durante (2 arquivos) → histórico não muda, nenhum processo de ferramenta, a chamada seguinte é a execução nº 2. |
| N2 | Permissão Nexus | **TESTADO EM EMULADOR** | 3 | api.json ganhou methodPermissions (139 métodos), lido do Kotlin (BridgeMethod(QuilPermission.X)); o validador avisa de QUALQUER API protegida sem a permissão (sem segunda lista manual), exceto o que NEEDS já cobre; exports() continua livre. Na ponte: Negar → permission_denied em list/invoke, nada executado; exports() funciona; revogação no meio da chamada interrompe. |
| N3 | Precisão do diagnóstico de versão | **VALIDADO** | 2 | modelSessionReports segue as variáveis que recebem a sessão (await, .then(m=>), apelido, namespace apelidado, desestruturação) sobre o código sem comentários nem strings; local.report() não dispara; receptor de origem desconhecida (parâmetro) gera só aviso quando minQuil < 4.9.0. É validação estática: não depende de Android. |
| N4 | Teste autônomo da skill | **VALIDADO** | 3 | Limites lidos do Kotlin por build-skill.py → fixture nexus-limites.json e linha NEXUS_LIMITS do validate.mjs (gerada, conferida por --check). A suíte extraída do APK roda 51 testes (46 anteriores + 5 novos), sem skip; adulterar fixture (tools 63) ou validador (schemaDepth 17) numa cópia reprova; fixture ausente reprova. |
| N5 | Exemplos oficiais | **TESTADO EM EMULADOR** | 2 | Os 9 exemplos (versão de patch +1) têm botão Enviar feedback com Quil.feedback.open, notas quil-dev+json e aviso fora do Quil; validador: 0 erros e 0 avisos (era 21). No emulador, os 9 lidos do ZIP da skill DENTRO do APK foram importados sem permissão, abriram sem erro registrado e o botão abriu o formulário nativo de feedback. |

### Suíte dos 25 apps de referência — resumo: PARCIAL 25

| Nº | Cenário | Arquivo | Estado | Próximo passo |
|---|---|---|---|---|
| 01 | 01. Diagnóstico do aparelho — perfil automático, modo econômico e mudança de temperatura. [01 H01 H07] | exemplos/referencia-v5/01-diagnostico.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 02 | 02. Órbita Drive — migrar o app real, consentir, listar, exportar e trocar conta. [12 21 H16] | exemplos/referencia-v5/02-orbita-drive.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de conta Google real (OAuth não registrado pelo proprietário) para o fluxo completo. |
| 03 | 03. Cofre offline — segredo protegido, banco cifrado e acesso negado ao segundo app. [H03 H11] | exemplos/referencia-v5/03-cofre-offline.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 04 | 04. Arquivos na rede — servir, autenticar, compartilhar em LAN e revogar. [09 H17] | exemplos/referencia-v5/04-arquivos-na-rede.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 05 | 05. Site histórico — importar ZIP com acentos, SPA, links antigos e recursos offline. [10 17] | exemplos/referencia-v5/05-site-historico | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 06 | 06. Estúdio Linux — terminal, projeto, pacote, processo persistente permitido e restauração. [07 H04 H05] | exemplos/referencia-v5/06-estudio-linux.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 07 | 07. Laboratório de compiladores — C, C++, Rust, Go, Python, Node e WASI com resultado verificável. [17 H04 H06] | exemplos/referencia-v5/07-lab-compiladores.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 08 | 08. Computador convidado — disco livre, snapshot, arquivo DOS, PE de teste e script batch compatível. [17 H06] | exemplos/referencia-v5/08-computador-convidado.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 09 | 09. Motor local de conversa — GGUF, histórico, streaming, privacidade, memória e cancelamento. [08 H09] | exemplos/referencia-v5/09-motor-conversa.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de modelo GGUF real para o fluxo completo. |
| 10 | 10. Classificador de imagens — ONNX e LiteRT, CPU contra acelerador e diagnóstico de delegação. [H07 H08 H09] | exemplos/referencia-v5/10-classificador-imagens.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de modelo ONNX real em NPU para o fluxo completo. |
| 11 | 11. Estúdio gráfico — WebGL, GLES, Vulkan e OpenCL quando disponível, medição de resultado e tempo. [10 20] | exemplos/referencia-v5/11-estudio-grafico.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de GPU física para o fluxo completo. |
| 12 | 12. Régua e cena AR — medir, posicionar modelo GLB, pausar e recuperar rastreamento. [19] | exemplos/referencia-v5/12-regua-ar.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de ARCore (o emulador não cria sessão) para o fluxo completo. |
| 13 | 13. Navegador por controle — Xbox, TV, foco, Home, favoritos, pastas e apps recentes. [03 11 23 24] | exemplos/referencia-v5/13-navegador-controle.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de controle/navegador real para o fluxo completo. |
| 14 | 14. Launcher de teste — widget próprio, widget Android de terceiro, tema, papel de parede e recuperação. [13 H23] | exemplos/referencia-v5/14-launcher-teste.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 15 | 15. Ilha de mídia — painel flutuante, notificação, progresso, comando de reprodução e minimizar. [04 06 14] | exemplos/referencia-v5/15-ilha-midia.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de acesso a notificações concedido pelo usuário para o fluxo completo. |
| 16 | 16. Painel de automação — tarefa definida pelo usuário em app de teste com parada e escopo visíveis. [05 H15] | exemplos/referencia-v5/16-painel-automacao.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 17 | 17. Estação de sensores — trilha GPS, háptica, orientação, perda de precisão e ritmo de amostragem. [H19] | exemplos/referencia-v5/17-estacao-sensores.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de sensores físicos para o fluxo completo. |
| 18 | 18. Bancada IoT — BLE, GATT, USB serial, NFC de teste, MIDI, impressão e MQTT. [H20] | exemplos/referencia-v5/18-bancada-iot.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. Depende de aparelho USB/serial real para o fluxo completo. |
| 19 | 19. Scanner local — câmera, OCR multilíngue, PDF e ferramenta publicada sem interface. [H21 F01] | exemplos/referencia-v5/19-scanner-local.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 20 | 20. Arquivo inteligente — consumir OCR de dois provedores, selecionar, cancelar e substituir. [F01 F02] | exemplos/referencia-v5/20-arquivo-inteligente.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 21 | 21. Organizador pessoal — agenda, serviços nativos, autenticação, widgets, notificação e sincronização. [H16 H18 H22] | exemplos/referencia-v5/21-organizador-pessoal.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 22 | 22. Estúdio de criação — modelo local, MCP, prévia, feedback, falha reproduzível e patch. [16 H12 H13 H14 F08] | exemplos/referencia-v5/22-estudio-criacao.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 23 | 23. Oficina de linguagens — criar interpretador e motor de desenho após a instalação do host. [20 F04 F05] | exemplos/referencia-v5/23-oficina-linguagens.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 24 | 24. Interface alternativa — aplicar visual do Quil, navegar por controle, restaurar e trocar tela. [15 18 22 F03 F06] | exemplos/referencia-v5/24-interface-alternativa.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |
| 25 | 25. Migração completa — app com bancos, arquivos, notas, dados web e versão anterior. Comparar pacote limpo e backup integral. [02 H10 H24 F07] | exemplos/referencia-v5/25-migracao-completa.html | **PARCIAL** | Executar o fluxo principal (resultado esperado do caso) no emulador com dados fictícios e guardar a prova; hoje só importação, abertura e caso negativo foram provados no Android. |

### Linhas históricas (V4.5 e V5 por seção) — resumo: TESTADO EM EMULADOR 42, PARCIAL 11, BLOQUEADO 3, IMPLEMENTADO 2, NÃO IMPLEMENTADO 1, EXPERIMENTAL 1, EM DESENVOLVIMENTO 1

| ID | Estado | Título | Próxima ação / limites |
|---|---|---|---|
| V45-TERMUX | **TESTADO EM EMULADOR** | Termux interno sem o app Termux | ARM64/armv7 INCOMPATÍVEL com o tradutor do emulador (não executado; exige celular); kernel < 4.8 com falhas intermitentes do proot; proot não é fronteira de segurança (AD-001) |
| V45-TERMUX-EXTERNAL | **NÃO IMPLEMENTADO** | Termux externo (SUBSTITUÍDO: o Quil não chama mais o app Termux) | Decisão do proprietário (V5 §06): os nomes termux.* levam ao motor interno. O corte de ~51 mil caracteres era do RUN_COMMAND do app externo (medido na V4, não reproduzível); stdin 180 mil e argumentos 60 mil ficam no protocolo de compatibilidade. |
| V45-LINUX-VM | **TESTADO EM EMULADOR** | Linux interno v86 (Alpine i686) | emulado, lento |
| V45-RUNTIMES | **TESTADO EM EMULADOR** | pip/npm e dependências | medido só no emulador x86_64; ~840 MB com tudo instalado (por app) |
| V45-LAUNCHERS | **TESTADO EM EMULADOR** | Gerenciador de launchers | setAsHome só responde quando a tela volta à frente (K14); telas do sistema variam por fabricante; escolha pela TV não exercitada (K17) |
| V45-WIDGETS | **TESTADO EM EMULADOR** | AppWidgetHost (widgets de outros apps) | reposicionamento na rolagem com atraso de uma chamada; arrastar widgets fica para o app |
| V45-WALLPAPER | **TESTADO EM EMULADOR** | Papéis de parede (recorte, prévia, animado) | aplicar é feito pelo usuário na tela do Android; recortador varia por fabricante |
| V45-CUSTOM | **TESTADO EM EMULADOR** | Personalização e central de controle | substituir a central do sistema e mudar o tema do sistema: BLOQUEADO pelo Android; lanterna sem hardware no emulador |
| V45-LOCK | **TESTADO EM EMULADOR** | Tela de bloqueio | trocar a tela de bloqueio segura é BLOQUEADO; depois do bloqueio o Android pode pedir PIN em vez de digital (não medido) |
| V45-PERMS | **TESTADO EM EMULADOR** | Central de permissões e acessos especiais | instalar APKs e acessibilidade não oferecidos; abertura automática das Configurações limitada a 1/min por app e acesso |
| V45-PROC | **TESTADO EM EMULADOR** | Processos e Execução | tela com processos rodando sem captura; Linux v86 não aparece (roda na página) |
| V45-UI | **TESTADO EM EMULADOR** | Tela cheia e interface adaptativa | controle físico não testado (injetado); HDR não |
| V45-TV | **TESTADO EM EMULADOR** | Android TV | TV física não testada; diálogo de escolha do launcher na TV não aceita teclas injetadas no teste (K17); apps da página dependem de tratar o D-pad |
| V45-SKILL | **TESTADO EM EMULADOR** | Skill da V4.5 | releitura completa da skill feita nos módulos tocados pela V4.5 (termux, launcher-home, customization, display-tv); módulos antigos sem nova releitura |
| V5-TERMUX-INDEP | **TESTADO EM EMULADOR** | Independência absoluta do app Termux | testar no A52 |
| V5-TRUSTED | **TESTADO EM EMULADOR** | Modo de código confiável (Linux nativo com a identidade do Quil) | captura da tela Ajustes; A52 |
| V5-NETSEAL | **TESTADO EM EMULADOR** | Isolamento real de rede (WebRTC, WebSocket, DNS) — modo offline estrito | A52 (ARM64); Android 8 |
| V5-ONNX-ARM64 | **BLOQUEADO** | Falha do ONNX Runtime em ARM64 | — |
| V5-PROOT-A8 | **EXPERIMENTAL** | Falhas intermitentes do proot no Android 8 | medir em aparelho Android 8 físico, se houver |
| V5-WEBVIEW-OLD | **IMPLEMENTADO** | Detecção de WebView antigo e orientação | abrir no Quil_Android8 e capturar |
| V5-PERMS-LAYERS | **PARCIAL** | Cinco camadas de permissão (Android→Quil, Quil→app, agente, runtime, conector) | criar com o agente e os conectores |
| V5-RUNTIMES | **TESTADO EM EMULADOR** | Execution Engine: CPython, Node, Pyodide, JS isolado, WASM, shell, Linux nativo e emulado | Ruby, PHP, C, C++, Go e Java na VM; Rust, Kotlin e R; ARM64: não testados |
| V5-DEPS | **TESTADO EM EMULADOR** | Gerenciador universal de dependências (lockfiles, hashes, inventário) | restauração offline de pacotes apk; conteúdo de signatures().apk; ARM64 |
| V5-ROUTER | **TESTADO EM EMULADOR** | Quil Execution Router (escolha explicada do motor) | — |
| V5-EMU | **PARCIAL** | Emulação complementar (v86; QEMU) | avaliar QEMU depois da Fase 4 |
| V5-COMPUTE | **TESTADO EM EMULADOR** | Adaptive Compute Engine (perfil, sondas, exportação JSON) | — |
| V5-CPU | **TESTADO EM EMULADOR** | CPU: NEON/SVE/dotprod/i8mm, threads por aparelho | BLOQUEADO: sem aparelho |
| V5-VULKAN | **TESTADO EM EMULADOR** | Vulkan Compute | — |
| V5-OPENCL | **IMPLEMENTADO** | OpenCL (aparelhos compatíveis) | BLOQUEADO: aparelho com driver OpenCL |
| V5-NPU | **BLOQUEADO** | NPU/Hexagon/QNN/DSP | sem aparelho com o chip |
| V5-AI-LOCAL | **TESTADO EM EMULADOR** | IA local (llama.cpp, ONNX, gerenciador de modelos) | — |
| V5-KERNELS | **TESTADO EM EMULADOR** | Kernels e motores personalizados | — |
| V5-MEMORY | **TESTADO EM EMULADOR** | Transferências binárias sem Base64 | — |
| V5-PERF | **TESTADO EM EMULADOR** | Performance Engine e benchmarks reproduzíveis | — |
| V5-SENSORS | **PARCIAL** | Sensor Engine (batching, filtros, fusão) | ampliar |
| V5-GNSS | **TESTADO EM EMULADOR** | GPS/GNSS avançado (satélites, NMEA, medições brutas, geofencing) | A52 (constelações reais, medições brutas); fusão com sensores |
| V5-HW | **PARCIAL** | Hardware (vibração, NFC, BLE, USB, multimídia) | A52 (NFC, vibração, lanterna) |
| V5-LAUNCHERS | **TESTADO EM EMULADOR** | Launchers definitivos | A52 com autorização |
| V5-WIDGETS-WALL | **TESTADO EM EMULADOR** | Widgets nativos e papéis de parede | emulador + A52 |
| V5-CUSTOM | **TESTADO EM EMULADOR** | Personalização avançada | A52 |
| V5-ACCESS | **TESTADO EM EMULADOR** | Acessos especiais | avaliar acessibilidade para bloquear sem forçar PIN (K15) |
| V5-PROC | **TESTADO EM EMULADOR** | Process Manager | registro entre processos |
| V5-FULLSCREEN | **TESTADO EM EMULADOR** | Tela cheia nativa e interfaces universais | A52 |
| V5-TV | **TESTADO EM EMULADOR** | Android TV / Google TV | teclas pelo console do emulador |
| V5-CONNECT | **PARCIAL** | Universal Connectivity Engine | Quil.api |
| V5-OAUTH | **TESTADO EM EMULADOR** | OAuth 2.0/OIDC com PKCE e Central de Contas | cliente OAuth Android do proprietário |
| V5-CONNECTORS | **PARCIAL** | Conectores declarativos e serviços externos | OpenAPI, IMAP/SMTP, Microsoft |
| V5-ORBITA | **BLOQUEADO** | Órbita Drive (Google Drive real) | cliente OAuth Android + conta Google no aparelho |
| V5-MCP | **TESTADO EM EMULADOR** | MCP universal (cliente, host, servidor opcional) | servidor MCP opcional do Quil (pareamento, sem exposição pública) |
| V5-AUTOMATION | **PARCIAL** | Automações, workflows, sincronização e webhooks | workflows |
| V5-VAULT | **TESTADO EM EMULADOR** | Cofre universal de credenciais | — |
| V5-BACKUP | **TESTADO EM EMULADOR** | .quilbackup integral | backup seletivo/incremental; migração entre aparelhos (A52) |
| V5-RESTORE | **TESTADO EM EMULADOR** | Restauração e migração | restauração seletiva por app; testar desfazer |
| V5-FORMAT | **PARCIAL** | .quil definitivo, versionamento e atualização | campos novos do manifesto |
| V5-AGENT | **TESTADO EM EMULADOR** | Quil AI Agent Studio (Ajustes, pílula, provedores, ferramentas, workspace, chat, prévia) | visão/interação |
| V5-SKILL | **PARCIAL** | Skill profissional V5 | módulos novos + arquiteturas |
| V5-APK | **TESTADO EM EMULADOR** | APK universal Android 8+, 4 ABIs, 16 KB | A52 |
| V5-UI | **TESTADO EM EMULADOR** | Interface do Quil (Ajustes e áreas novas) | — |
| V5-REFAPPS | **PARCIAL** | 30 aplicativos de referência | criar os que faltam com APIs reais |
| V5-ACCEPT | **PARCIAL** | Testes de aceitação, segurança e regressão | A52 |
| V5-AUDIT | **EM DESENVOLVIMENTO** | Auditoria independente antes do release | rodada 4.7.0 |
<!-- MATRIZ:FIM -->
