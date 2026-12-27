# Auditoria do Quil Production 4.1.0 (pedido da V4)

Emulador Android 17 (API 37, x86_64) recém-criado, **sem Termux**, 28/11/2026. **Nenhum aparelho físico.** Não houve
auditor independente: a revisão adversarial foi feita por quem escreveu o código.

## O que mais importa saber (problemas primeiro)

1. **O Linux interno é lento.** É um PC de 32 bits emulado, com 1 núcleo: ligar leva de 24 a 31 s no emulador; Python somando
   1 milhão de quadrados ≈ 8 s; `apk update` ≈ 45 s. Num celular real os números não foram medidos.
2. **Programas de 64 bits ou com SSE4/AVX não rodam** no Linux interno. O **CMake** do Alpine quebra ("instrução
   ilegal", `librhash` usa SSE4.1). `long` tem 32 bits.
3. **Link público na internet continua só pelo Termux** (`Quil.tunnel`): o Alpine usado não tem o `cloudflared`, e a
   alternativa é um serviço de terceiros que precisa da sua escolha. O Linux roda fechado e atende a rede só quando o
   app pede (e, para rodar fechado, quando você confirma).
4. **NPU, DSP/Hexagon, Vulkan, OpenCL, NNAPI e QNN não foram implementados.** A computação na GPU usa OpenGL ES 3.1 e
   copia os dados em base64: para tarefas pequenas a CPU ganha.
5. **Nada foi testado em celular ARM**: as bibliotecas ARM do llama.cpp compilam, mas não rodaram em lugar nenhum.
6. **O APK cresceu** (Linux ~60 MB, llama.cpp e SQLCipher nativos) e nada é instalável por partes.
7. **Pelo critério do pedido, a independência do Termux ainda não está completa** (ver a seção 4.1.0): faltam o link
   público, os comandos agendados com o app fechado e os comandos `termux-*` (Termux:API), que têm equivalentes nas
   APIs do Quil mas não no Linux interno.

## 4.1.0 — o que passou a funcionar sem o Termux

| Antes só pelo Termux | Agora | Como foi verificado |
|---|---|---|
| Atender o navegador e outros aparelhos | `Quil.linux.expose` (porta do aparelho → servidor da máquina; um processo por conexão) | teste instrumentado e PC por porta encaminhada; **outro aparelho na rede real não testado** |
| Servidor SSH | `Quil.ssh.serverStart` (só chave pública; `openssh-server` baixado na 1ª vez) | PC: chave certa entra, chave errada e senha recusadas, impressão digital conferida |
| Processos com o app fechado | `keepAlive(true, {afterClose: true})`, com confirmação; Parar, revogar, atualizar ou remover encerram | testes instrumentados e teste longo no release (abaixo) |
| Apps antigos com `termux` | sem o Termux instalado, usam o Linux interno (pedem `linux` na hora; `pkg` e caminhos do Termux) | teste instrumentado |

**Continua só pelo Termux:** `Quil.tunnel` (link público), comandos agendados (`scheduler.set({termux})`, agora com erro
explicando a alternativa), comandos `termux-*` e velocidade nativa. **Limites novos:** não volta sozinho depois de
reiniciar o aparelho; o Android pode encerrar o processo; o processador fica acordado por até 8 h seguidas; quem entra
por SSH controla a máquina daquele app, inclusive a rede dela. Com o Termux instalado, o comportamento antigo foi
mantido e **não foi retestado**.

**Defeito achado no teste longo e corrigido:** a primeira versão guardava a página sem janela; uns 5 minutos depois o
Chromium a congelava (web e SSH paravam de responder, com o processo vivo e 0% de processador, e voltavam ao reabrir).
Os testes de 20 s não pegavam. Agora a página fica numa janela de uma tela virtual particular do Quil (sem permissão
extra; outros apps não a veem). Consequência: para o app ela continua "visível".

## Parte 1 — independência do Termux

Estados: **pleno** · **parcial** · **ausente** · **desvio** (feito de outro jeito, com motivo).

| # | Item | Estado | Evidência ou motivo |
|---|---|---|---|
| 1 | Execution Engine | parcial | escolhe Linux interno ou Termux pela permissão e pelo que está instalado; pacotes via apk e lockfile; não detecta linguagem nem instala sozinho |
| 2 | Linux Core | desvio | Linux real (Alpine 3.24) em máquina virtual; binários do Alpine, não recompilados para o Quil |
| 3 | Native Runtime | parcial | llama.cpp e SQLCipher nativos; apps não executam código nativo próprio (isolaria mal) |
| 4 | Python | parcial | 3.14.10 no Linux (testado) e Pyodide; CPython nativo do python.org não integrado |
| 5 | Node.js | parcial | Node 24 instalado no Linux (testado); sem Node nativo |
| 6 | Shell | pleno | Bash 5.3, pipes, redirecionamentos, scripts (testado) |
| 7 | Compiladores | parcial | C no aparelho e C++ no emulador de PC (gcc); Rust, Go, Java, TypeScript e WASM não testados; CMake quebra |
| 8 | Gerenciador de pacotes | parcial | apk com assinaturas oficiais, lockfile e disco por app (testado); pip/npm pela internet não testados |
| 9 | Linux virtual | parcial | v86 com Alpine (testado). QEMU: avaliado, não compilado (ver abaixo). Debian ausente |
| 10 | WASM | pleno (3.x) | mantido: WASM isolado com WASI |
| 11 | Execution Router | parcial | Linux interno/Termux; `compute.matmul` automático. Sem roteador geral |
| 12 | Terminal | pleno | PTY real com xterm.js, redimensionar, ANSI, matar processos (testado) |

**Segurança exigida:** ambiente por app (disco próprio, origem própria) — testado; processos, arquivos e rede
isolados (a rede passa por `Quil.tcp`/permissões) — testado; limites de memória, disco e tempo — implementados;
revogar `linux` desliga a máquina — testado; sem PRoot como fronteira. **Falta:** auditoria dos comandos executados na
máquina (o registro anota só que ela ligou).

**Ferramentas pedidas:** testadas no Linux interno — Bash, coreutils, BusyBox, Python, Node.js, npm (pacote local),
Git, curl (HTTPS com certificado), apk, GCC, G++, Lua, FFmpeg, awk (G++ só fora do Android, no mesmo disco).
Disponíveis na imagem ou por `apk`, **não testadas** — SQLite, Dash, Zsh, TypeScript, Ruby, PHP, Perl, Rust, Go,
Java (só 8 e 11), Clang/LLVM, Make, Samurai (Ninja), PostgreSQL, ImageMagick, pip, OpenSSH, OpenSSL, wget, jq, zip, tar, gzip, xz, zstd, sed, grep,
findutils. **Não disponíveis** — DuckDB, apt. **Quebrada** — CMake.

**Critérios de aceitação** (Android limpo, sem Termux nem root): Bash, Python, Node, Git, FFmpeg, instalação de
dependências, compilar e rodar C, servidor local, terminal real, ligar o Linux, isolamento, revogação e encerramento
de processos — **passaram**. Segundo plano: com o app fechado, quando o usuário autoriza (4.1.0). Offline: os 13 testes
básicos passaram no release em modo avião. Memória medida; **bateria não medida**. Compatibilidade antiga: a
atualização do release 3.5.0 para o 4.0.0 por cima manteve `localStorage`, arquivo e banco de um app; código do Termux
mantido, mas **não retestado com o Termux** nesta versão.

**Distribuição modular:** ausente (Linux e motores vão no APK). **Skill:** atualizada e conferida por testes.

| Outra seção do pedido | Estado | Evidência ou motivo |
|---|---|---|
| Execução de código dentro dos apps | parcial | JavaScript, Python, Bash, C, Node e WASM no aparelho; C++ só fora do Android; TypeScript embutido (não retestado); Rust e Go não testados; servidores na própria tela ou numa porta do aparelho |
| Gerenciamento automático | parcial | executa, captura saída e erros, cancela, mede recursos e preserva dados (testado); quem instala pacotes é o app (`Quil.packages`): o manifesto não declara pacotes do Linux |
| Compatibilidade Linux | parcial | só Alpine de 32 bits; 64 bits e SSE4/AVX não rodam; binários feitos para glibc não testados; sem aplicativos gráficos |
| Android moderno | pleno | `targetSdk` 36 mantido; NDK/JNI, processos isolados e a restrição de execução foram medidos |
| Skill ampliada "drasticamente" | parcial | ganhou `runtimes/linux.md`, `llm-compute.md` e um exemplo com back-end Python; só documenta o que existe |

### QEMU (avaliação)
Sonda própria no Android 17: um processo isolado **executa binário empacotado no APK, com compilação em tempo de
execução**, sem ver arquivos do app nem abrir rede; arquivo gravado pelo app não executa. Isso permite um QEMU
isolado (64 bits, mais rápido), mas exige compilar QEMU, glib e pixman para o Android e levar discos e rede por
descritores. A ordem escolhida foi "v86 e depois QEMU": **a segunda parte não foi feita** (glib e pixman estão fora do
que foi autorizado baixar, o disco do PC tinha ~6 GB livres e faltou prazo).

## Parte 2 — computação heterogênea

| # | Item | Estado | O que existe |
|---|---|---|---|
| 1 | Computação heterogênea | parcial | CPU e GPU; sem NPU/DSP |
| 2 | Adaptive Compute Engine | parcial | perfil, threads recomendados, escolha automática no matmul, benchmark |
| 3 | `Quil.hardware` | parcial | aparelho, SoC, núcleos e frequências, extensões, RAM, disco, Vulkan declarado, codecs, temperatura, bateria, JSON exportável; GPU via `compute.gpu.info`; sem OpenCL, NPU, DSP |
| 4 | CPU | parcial | llama.cpp com variantes por geração de processador; sem `Quil.cpu` |
| 5 | GPU | parcial | compute shaders ES 3.1 em processo isolado (testado com a GPU do PC pelo emulador); Vulkan, OpenCL ausentes; WebGPU sem adaptador |
| 6 | NPU | ausente | sem hardware e com dúvida de licença das bibliotecas do fabricante |
| 7 | Hexagon | ausente | idem |
| 8 | DSP | ausente | |
| 9 | Motores de IA | parcial | llama.cpp (GGUF, testado) e ONNX; sem LiteRT, ExecuTorch, MNN, NCNN, OpenCV, MediaPipe, ML Kit |
| 10 | Kernels próprios | parcial | GLSL compute: validar, compilar, executar, limites e cancelamento por tempo; sem SPIR-V, OpenCL, cache |
| 11 | Motores declarados no .quil | ausente | |
| 12 | Compute Router | parcial | só `matmul` (auto/cpu/gpu, sem troca silenciosa) |
| 13 | Pipelines heterogêneos e zero-copy | ausente | |
| 14 | Memory Engine | ausente | dados atravessam a ponte em base64 |
| 15 | Performance Engine | parcial | estado térmico e aviso de mudança; sem ADPF nem perfis |
| 16 | Benchmark/autotune | parcial | benchmark real de matmul e tokens/s; sem autoajuste salvo |
| 17 | Modos | parcial | automático e estrito no matmul |
| 18 | Extensões do .quil | ausente | |
| 19 | Skill | pleno | documenta o que existe e o que não existe |
| 20 | Segurança | parcial | GPU e modelos em processos isolados, limites validados no Kotlin e no nativo; sem auditoria de cálculos |
| 21 | Módulos opcionais | ausente | |
| 22 | Testes em aparelhos físicos | ausente | |
| 23 | Resultado final esperado | parcial | perfil de hardware, CPU e GPU; sem NPU nem especialização por fabricante; velocidade nativa só nos motores nativos, não no Linux interno |

**Medidas (emulador):** SmolLM2-135M Q4_K_M — carga 0,3 s; 85–98 tokens/s com 2–4 threads e **21 com 6** (por isso o
padrão deixa 2 núcleos livres). No APK de release: 92–103 tokens/s (4 threads, 3 rodadas de 200 tokens); respostas de
7 tokens marcam só 33–38. Matmul 384×384, duas medições: CPU 96 e 95 ms; GPU 101 ms (debug) e 74 ms (release), com
1–2 ms de cálculo — o resto é transferência, e o ganho da GPU não é consistente nesse tamanho.

## Pendências da 3.5

| Pendência | Estado |
|---|---|
| Tela de licenças e aviso do ARCore | feito (tela **Sobre** e aviso antes da primeira sessão de RA) |
| Script agendado depois de reiniciar | testado: rodou sozinho ~2 min depois da hora |
| Banco de dados cifrado | feito (SQLCipher) e testado |
| Segredos com autenticação | recusa sem autenticação recente testada; desbloquear com PIN/digital não (precisa de você) |
| Programas para ESP32 | compilam (o de Bluetooth foi reescrito para a API nova); não testados em placa |
| Fotografia, seletor/editor de contatos, SMS/e-mail, galeria, multicast, janela flutuante | **não testados nesta versão** |
| HID, `Quil.automation`, áudio nativo, foco/exposição da câmera, backup geral | **ausentes** |
| USB, serial, NFC, Bluetooth clássico, RA, bateria | exigem aparelho físico |

## Evidência da 4.0.0

JVM: 177 testes, 0 falhas; lint 0 erros. Instrumentados no emulador: 15 testes, 0 falhas. Paridade SDK x Kotlin x
`quil.d.ts`: 300 funções, 225 métodos. Diagnósticos no aparelho: `exemplos/v4/`. Detalhes em
`entrega/teste/resultado.txt`. Remover um app apaga o disco do Linux dele (teste instrumentado).

**No APK de release assinado** (emulador): Linux 13/13 (e 13/13 em modo avião); rede 2/2 (GCC, Node e FFmpeg só foram
testados no debug); modelo de linguagem 7/7; aparelho e GPU 5/5; banco cifrado 3/3; atualização 3.5.0 → 4.0.0 com dados
preservados; nenhum registro de falha do app.

## Evidência da 4.1.0

JVM 178 testes, 0 falhas; lint 0 erros. Instrumentados: 21, 0 falhas (uma rodada teve uma falha intermitente no teste de
revogação de sensores; repetida, passou). Paridade: 301 funções, 225 métodos. **No release**, com o app fora dos
recentes e a tela apagada: aos 7 min, web em 0,3 s e SSH em 2,1 s; aos 12 min, em economia profunda de bateria forçada,
0,3 s e 1,7 s; batidas da página sem atraso. Acesso pelo PC por porta encaminhada, não por outro aparelho na rede.
Parar pela notificação e pelos Detalhes encerra tudo. Linux básico 13/13. Registros em `entrega/teste/`.

**Outros defeitos achados e corrigidos na 4.1.0:** o `nc` do BusyBox não encerrava a conexão repassada; no release a
notificação com Parar não aparecia sem a permissão de notificações (agora exigida para rodar fechado, e há um Parar nos
Detalhes); um diálogo de permissão aberto ao fechar travaria os pedidos seguintes; fechar a janela flutuante encerraria
a sessão guardada (corrigido na revisão, sem teste).

## Registro dialético

| Objeção | Resposta |
|---|---|
| "Emular um PC de 32 bits não é um Linux de verdade" | É um Linux real e sem alterações, mas lento e limitado; para desempenho o caminho é o QEMU, ainda não feito. |
| "O emulador não é um celular" | Verdade: nada aqui prova desempenho, bateria ou compatibilidade de fabricante. |
| "Quem testou foi quem programou" | Verdade. Há contraprovas externas (assinaturas do Alpine, hashes publicados), não revisão independente. |
| "Rodar fechado e abrir SSH dão ao app poderes demais" | Exigem `background`/`network.server`, uma confirmação para rodar fechado, ficam numa notificação com Parar e acabam ao revogar. A porta SSH só aceita as chaves que o app passa: um app malicioso poderia passar a chave do autor dele — permitir `network.server` a um app é confiar nele. |
| "A rede da máquina contorna as permissões?" | A máquina só alcança o que a página alcançaria: cada conexão passa por `Quil.tcp`, que confere a permissão no Kotlin. |

## Fontes

- [Android 10: execução a partir da pasta do app](https://developer.android.com/about/versions/10/behavior-changes-10)
- [Google Play: abuso de rede e dispositivo (código baixado)](https://support.google.com/googleplay/android-developer/answer/9888379)
- [v86](https://github.com/copy/v86)
- [llama.cpp](https://github.com/ggml-org/llama.cpp)
- [ARCore: requisitos de privacidade](https://developers.google.com/ar/develop/privacy-requirements)
- [SQLCipher: licença](https://www.zetetic.net/sqlcipher/license/)
