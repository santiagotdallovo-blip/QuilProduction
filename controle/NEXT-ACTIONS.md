# Próximas ações (em ordem)

Feito até 18/12/2026:
- 4.6.0 (checkpoint 1): Fase 1 (Termux independente, modo confiável, offline estrito), agente + MCP, backup integral, GNSS.
- 4.7.0 (checkpoint 2): Fase 2 — Vulkan isolado com GLSL compilado no aparelho, OpenCL por dlopen, NNAPI com prova de
  execução, perfil com clusters, roteador com medição salva, quadros binários na ponte, LLM na GPU (Vulkan); contas
  OAuth 2.0/OIDC (PKCE, handles opacos, renovação, revogação) e contas Google do aparelho; Órbita Drive; agente testado
  com o modelo do Unsloth (§69 B e C).
- 4.8.0 (checkpoint 3): `Quil.languages` (§07) e gerenciador universal de dependências (§08) no Linux nativo e na máquina
  virtual; exportar app limpo (item 02); datas do app (11); registro de limitações (16); padrão de geração por IA (18);
  tela cheia nativa (15) e zoom seletivo (22); inventário de limites L01–L53; matriz canônica de 118 linhas
  (`controle/IMPLEMENTATION-MATRIX.json`, validada por `tools/matriz.py`); inventário de dependências e de licenças sem
  "conferir" (POMs conferidos em `tools/pom_verificados.json`).
- 4.9.0 (checkpoint 4): aceleração de modelos ONNX (`accelerator` cpu|xnnpack|nnapi|auto, permissão `accelerator`, relatório por nó,
  `compute.accelerators` com `ort`/`qnn`/`recommendation`; NPU de fabricante e QNN continuam BLOQUEADOS, K43–K47); boas-vindas e
  novidades (M-23); inventário e migração de SDK por app (M-21, PARCIAL: K48).
- 4.10.0 (checkpoint 5): as seis regressões R1–R6 que o kit de verificação reprovou na 4.9.0 (`verificar.py` 9 → 17 de 17): saída de modelo
  `_meta` e `Quil.models.timing`, validador (nnapi sem `accelerator`, `minQuil` x 4.9.0, `quil.exports.json` x arquivos), modelos e exemplos com
  `display: immersive`, schema do manifesto e versão exata de cada função/opção (M-21/K48). Build em N: com `tools/gradle-em-n.gradle` (C: quase cheio).

- 4.11.0 (checkpoint 6): Nexus (M-F01 TESTADO EM EMULADOR, M-F02 PARCIAL) — `quil.exports.json` executável entre apps: catálogo vivo por app, escolha
  explícita do usuário (nunca automática com mais de um provedor), execução em Node/Python isolados, permissões e custo declarados, revogação no meio da
  chamada, atualização sem perder o histórico, tela Ferramentas dos apps, catálogo na skill (opt-in) e no agente (`nexus_catalog`); limites K52–K57.

- 4.12.0 (entregue em 22/12, NÃO LIBERADO): N1–N5 da auditoria; M-F02 Nexus `wasm`/`shell` TESTADO EM EMULADOR (K52 resolvido); backup com estado do Nexus (K58/K59);
  M-H13 `.quilpatch` transacional com Desfazer e "Atualizar app…" no toque longo TESTADO EM EMULADOR (K60: troca interrompida provada por estados simulados);
  25 apps de referência em `exemplos/referencia-v5/` com `RefAppsTest` (importa, abre, caso negativo).

- 4.13.0 (checkpoint 8, NÃO LIBERADO): complemento AD-01…AD-26 e interface nova; Linux próprio (Alpine) no lugar do Termux; Windows (Boxedwine e Wine), DOS,
  jogos com Steam, controles, desempenho medido, GeckoView por app, MCP servidor, arquivos (RAR) e voz sem internet; falhas K115 a K142 corrigidas.

Decisão do proprietário (30/11): sem aparelho físico — tudo o que exige hardware real fica BLOQUEADO (K32, K1).

Depende do proprietário:
1. **Google (Órbita Drive, Gmail)**: criar no Google Cloud um cliente OAuth **Android** com o pacote e o SHA-1 que
   aparecem em Ajustes > Contas conectadas — release: `com.santiovox.quilproduction` + SHA-1
   `33:E6:19:0E:48:7D:8C:5B:91:0B:89:61:9F:28:EB:A0:F9:96:3D:EE` (a depuração tem outro pacote e outro certificado), ativar Drive API/Gmail API,
   configurar a tela de consentimento e adicionar a conta de teste; entrar com uma conta Google no emulador.
2. **Chrome do emulador**: aceitar uma vez os termos do Chrome (tela de primeiro uso) para o OAuth pela Custom Tab real (K24).
3. **Contas e licença**: conta Steam real, conta de teste para um conector com renovação de login, aceite da licença Qualcomm (QNN). Os componentes GPL, o GeckoView
   e o RAR já foram autorizados e estão na 4.13.0. M-05 (toques fora) entrou na 4.12.0:
   se o Quil for para a Play Store, a política de acessibilidade dela precisa ser revista.

Sem bloqueio (próximo trabalho, na ordem da matriz — `controle/MATRIZ-VISTA.md` tem o texto de cada linha):
4. Fora da 4.12.0, registrado: tempo por operação (M-20), sessão de GPU persistente, Android 17 (targetSdk 37), sherpa-onnx e visão no modelo de
   linguagem (libmtmd). M-05, M-24 e M-F03…M-F07 foram feitos na 4.12.0. M-21 ficou PARCIAL: falta migrar o Órbita Drive original (K41) e inferir as permissões
   realmente usadas (K48); a versão exata de cada função 4.x já existe (4.10.0).
5. Linguagens: Rust, Kotlin e R sob `Quil.languages` nunca rodaram; ARM64 real é BLOQUEADO.
6. Túnel (K40): o `localhost.run` é um serviço gratuito intermitente (porta 22 aceita cerca de metade das conexões novas, nos 3 endereços; o roteador deste PC não resolve `*.lhr.life`). O failover entre endereços foi feito e testado; falta exercitar um segundo provedor (pinggy, serveo ou `ssh` num servidor do proprietário) para ter um caminho que não dependa de um serviço só (K4).
7. TV: na 4.12.0 rodaram em `Quil_TV_36` a tela inicial, a biblioteca, o recebimento de arquivos, os pedidos de permissão, a execução, a revogação, Nexus e Forge (ver `TEST-EVIDENCE.md`). Falta um televisor real com controle remoto físico.
8. Fase 3: sensores (batching, filtros, fusão) e geofencing (M-H19).
9. Fase 4 restante: IMAP/SMTP com XOAUTH2; Microsoft (MSAL/Graph). A importação de OpenAPI foi feita na 4.13.0 (AD-04).
10. Agente: §69 D–K completos (Python/Node, hardware, logs + correção, feedback + atualização, visão/interação, revogação).
11. (feito na 4.12.0) Notificações com identidade por app (M-04) e alcance de rede (M-09).
12. Auditoria independente final (nenhuma foi feita por terceiros nesta rodada) e a liberação da V5.
