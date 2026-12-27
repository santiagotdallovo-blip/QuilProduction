# Catálogo: o que dá para fazer com o Quil Production 3.5

Este documento lista, por categoria, os tipos de app que o Quil permite construir, com a honestidade de cada um.
**176 tipos de app/recurso** em 14 categorias. A lista nasceu na versão 2.0 e foi revista na 3.5.0 nas linhas que os
módulos novos mudaram. A referência atual das funções está na skill (`quil-app-builder`).

**Legenda:** ✅ possível com os módulos do Quil · 🟡 possível com ressalvas (peso, desempenho, depende do aparelho/biblioteca) · ❌ fora do alcance (o motivo está no item).

**Como ler:** "possível" significa que a arquitetura e o SDK permitem. Verificado no aparelho (emulador Android 17): arquivos privados e
compartilhados (`storage.all`), SQLite, HTTP/WebSocket/TCP/UDP, servidor HTTP+WebSocket com SQLite (CRM), pacote `.quil` (módulos ES, Worker,
WASM, Range, Service Worker), sensores, voz, área de transferência, câmera/microfone/GPS pelo diálogo de permissão. O restante é consequência
dessas peças, não foi construído um a um; o desempenho de IA/jogos pesados depende do aparelho.

## Os cinco padrões de arquitetura (combine-os)

1. **Offline puro**: interface + `Quil.sql`/`Quil.fs`. Sem permissões.
2. **Cliente da internet** (`network.internet`): APIs, Cloudflare Workers/Pages/R2/D1, bots, RSS.
3. **Cliente da rede local** (`network.local`): roteador, NAS, Home Assistant, impressoras, ESP32, Wake-on-LAN.
4. **Servidor no aparelho** (`network.server`): site + API + SQLite + WebSocket servidos a outros dispositivos ("nuvem no celular").
5. **Híbrido/hub**: um aparelho serve, outros são clientes; sincronização, descoberta por UDP, túnel externo na frente.

## 8.1 Produtividade e utilitários

- ✅ Calculadora (simples, científica, gráfica, financeira, programador)
- ✅ Conversor de unidades/moedas (moeda: internet)
- ✅ Notas, cadernos, Markdown, wiki pessoal (SQLite+FTS4)
- ✅ Listas de tarefas, kanban, GTD, Pomodoro, hábitos
- ✅ Cronômetro, timer, relógio mundial, alarmes (🟡 exatos: só com o app vivo)
- ✅ Calendário/agenda (arquivo .ics)
- ✅ Planilha (SheetJS/grid próprio, importar/exportar XLSX/CSV)
- ✅ Editor de texto/código/JSON/hex
- ✅ Quadro branco/desenho/diagramas
- ✅ Gerenciador de senhas e cofre (WebCrypto/Argon2-WASM)
- ✅ TOTP/2FA
- ✅ Leitor de PDF (pdf.js), e-books (epub.js), quadrinhos (CBZ/zip.js)
- ✅ Scanner de QR/código de barras (câmera)
- ✅ OCR offline (`Quil.ocr`, português e inglês)
- 🟡 Scanner de documentos (OpenCV.js)
- ✅ Gerador de QR/códigos/senhas/UUID
- ✅ Compactador/descompactador zip
- ✅ Hash/checksum/Base64/JWT/regex/diff
- ✅ Cliente de e-mail via APIs HTTP (🟡 IMAP/SMTP com TLS: não há TLS em sockets)
- ✅ Gerador de PDF/relatórios/orçamentos (jsPDF/pdf-lib)
- ✅ Dicionários e enciclopédias offline (SQLite)
- ✅ Flashcards/SRS (estilo Anki)
- ✅ Leitor de feeds RSS/Atom (sem CORS)
- ✅ Lista de compras, receitas, controle de medicamentos com lembretes (🟡 lembretes: app vivo ou `background`).

## 8.2 Negócios, CRM, ERP e gestão (local e multiusuário)

- ✅ CRM
- ✅ ERP leve
- ✅ PDV/frente de caixa
- ✅ Estoque/almoxarifado (leitor de código de barras pela câmera)
- ✅ Financeiro pessoal e empresarial (fluxo de caixa, contas a pagar/receber)
- ✅ Emissão de orçamentos, faturas, recibos (PDF)
- ✅ Ordem de serviço/assistência técnica
- ✅ Agenda de clientes e de atendimentos (salão, clínica, oficina)
- ✅ Prontuário/cadastro de pacientes
- ✅ Gestão de projetos/tarefas/tickets (helpdesk)
- ✅ Controle de ponto/escala/RH
- ✅ Cardápio digital + comandas de restaurante em tempo real (um celular servidor, garçons no navegador)
- ✅ Delivery/pedidos
- ✅ Reservas/filas/senhas de atendimento (painel + ticket)
- ✅ Controle de acesso/portaria/visitantes
- ✅ Biblioteca/empréstimos
- ✅ Escola: notas, frequência, boletim
- ✅ Academia/igreja/associação/condomínio (cadastros, mensalidades)
- ✅ Pesquisa/formulários/enquetes (servidor local)
- ✅ Dashboards de BI com SQL
- 🟡 Integração fiscal/bancária (depende de APIs e certificados; certificados digitais A1 exigem cuidado)
- ✅ Impressão pelo diálogo do Android (`Quil.print`); impressora térmica por rede, Bluetooth ou USB (ESC/POS; 🟡 hardware não validado).

## 8.3 Servidores no celular

- ✅ Site estático/portfólio/blog (SSG)
- ✅ Site dinâmico com API REST + SQLite ("back e front end")
- ✅ Backend de aplicativo (CRUD, autenticação própria, filas)
- ✅ "Nuvem privada"/NAS: servir e receber arquivos pelo Wi-Fi (upload por navegador)
- ✅ Servidor de mídia (vídeo/áudio com Range, HLS pronto)
- ✅ Chat/fórum/rede social de intranet (WebSocket)
- ✅ Receptor de webhooks → notificação/banco
- ✅ Painel IoT/hub (HTTP/WS/UDP/TCP)
- ✅ Servidor de jogos multiplayer em rede local
- ✅ Sinalização WebRTC (chamadas P2P entre navegadores)
- ✅ Proxy/relay simples (`Quil.http.fetch` + `Quil.server`)
- ✅ Pastebin, encurtador de links, wiki, CMS headless, servidor de formulários
- ✅ Servidores de protocolo próprio em TCP (FTP/Telnet/MQTT/SMTP de teste, em portas ≥ 1024)
- 🟡 Exposição pela internet (seção 7.5)
- ❌ Portas < 1024 (80/443/21/25...), sem root
- ✅ HTTPS com certificado autoassinado (`Quil.server` com `tls`); ❌ importar certificado próprio
- 🟡 Nginx, Node, Python e PHP nativos só no Termux (`Quil.linux.services`); dentro do Quil, equivalentes em JS/WASM
- ❌ DNS, DHCP e firewall do aparelho (VPN WireGuard: ✅ `Quil.vpn`).

## 8.4 Bancos de dados

- ✅ SQLite nativo (CRUD, FTS4, JSON1, índices, triggers, views, transações)
- ✅ Banco de documentos/chave-valor sobre SQLite ou IndexedDB (PouchDB/LokiJS/Dexie)
- ✅ DuckDB-WASM/SQL.js sobre arquivos em `Quil.fs` (CSV/Parquet)
- ✅ Banco vetorial/embeddings (SQLite + WASM)
- ✅ Banco "de nuvem" servido a outros aparelhos (7.4)
- ✅ Backup/restauração, import/export CSV/JSON/XLSX, migrações de esquema
- ✅ Sincronização entre aparelhos (7.6)
- 🟡 Replicação estilo CouchDB (feita em JS)
- 🟡 PostgreSQL/MariaDB só no Termux (instalação manual, não testada).

## 8.5 IA, aprendizado de máquina e voz

- ✅ Cliente de LLMs/APIs (OpenAI, Anthropic, Gemini, Ollama/LM Studio na LAN, Workers AI)
- ✅ Agentes, copilotos, chats, RAG sobre SQLite/arquivos locais
- ✅ Reconhecimento/síntese de voz (`Quil.tts`, `SpeechRecognition` quando houver, Whisper/Piper WASM)
- 🟡 Inferência local: transformers.js, onnxruntime-web, TensorFlow.js, MediaPipe, wllama/llama.cpp-WASM (modelos pequenos; lento em aparelhos fracos; WebGPU varia)
- 🟡 Visão: detecção de objetos/poses/rostos/mãos com a câmera
- 🟡 OCR, tradução offline, classificadores, anomalias em sensores
- 🟡 Stable Diffusion/modelos grandes no aparelho (memória/tempo costumam inviabilizar)
- ✅ Notebooks de dados, AutoML simples (JS)
- ✅ Modelos ONNX no aparelho (`Quil.models`, CPU, testado); 🟡 llama.cpp/Ollama no Termux; ❌ aceleração por NPU/GPU.

## 8.6 Linguagens, compiladores e ferramentas de desenvolvimento

- ✅ IDEs/editores (Monaco/CodeMirror)
- ✅ Terminal web (xterm.js) com shell em JS/WASM
- ✅ Playgrounds JS/TS/HTML/CSS/React
- ✅ Interpretadores WASM: Python (Pyodide), Lua, Ruby, PHP, R (webR), Scheme/Lisp, Prolog, Brainfuck...
- 🟡 Compiladores WASM para C/C++/Rust/Go/Zig (pesados)
- 🟡 .NET/Java no navegador (Blazor WASM, CheerpJ; pesado)
- ✅ Bundlers/minificadores/linters (esbuild-wasm, swc, prettier)
- ✅ Git no aparelho (isomorphic-git + `Quil.fs`)
- ✅ Clientes REST/GraphQL/WebSocket/MQTT (estilo Postman)
- ✅ Visualizadores de logs/JSON/Base64/JWT
- ✅ Gerador de código/projetos que o usuário salva ou serve
- ✅ Documentação e REPLs
- 🟡 Programas Linux no Termux (testado); ❌ binários ELF dentro do Quil, APKs e Docker
- 🟡 Pacotes apt no Termux (testado) e pip/npm (não testados pela internet); Python e TypeScript embutidos (`Quil.pyodide`, `Quil.ts`).

## 8.7 Jogos

- ✅ 2D/3D em Canvas/WebGL (Phaser, Pixi, Three.js, Babylon, PlayCanvas, Godot/Defold/Construct/GDevelop com exportação web)
- ✅ Puzzle, plataforma, corrida, tiro, RPG, estratégia, cartas, tabuleiro, idle/clicker, roguelike, educativos, visual novels, jogos de texto/MUD (cliente TCP/WebSocket)
- ✅ Multiplayer em rede local (um celular é o servidor)
- ✅ Controles: toque, teclado, mouse, gamepad Bluetooth/USB, giroscópio, acelerômetro, microfone, câmera, GPS
- 🟡 Emuladores em WASM (NES/SNES/GB/GBA/Mega Drive, DOS via js-dos, ScummVM) — ROMs/ISOs do próprio usuário; desempenho varia
- 🟡 Unity WebGL / jogos pesados
- ✅ Jogos baseados em localização (GPS)
- ❌ AR/VR com WebXR (indisponível no WebView); 🟡 medição em realidade aumentada (`Quil.ar`, não validada)
- ❌ Jogos com anti-cheat/DRM de lojas.

## 8.8 Mídia e criatividade

- ✅ Players de áudio/vídeo com playlists, legendas, seek (Range), podcasts, rádios web
- ✅ Gravador de voz/áudio, afinador, decibelímetro, karaokê (microfone)
- ✅ Sintetizadores, drum machines, sequenciadores, DAWs simples (WebAudio)
- ✅ MIDI por `Quil.midi` (testado com instrumento virtual; Web MIDI não existe no WebView)
- ✅ Editores de imagem/foto (filtros, recorte, camadas), pixel art, desenho, memes
- ✅ Editor de vídeo/áudio com ffmpeg.wasm (🟡 pesado)
- ✅ Visualizadores de música, shaders/arte generativa
- ✅ Galerias/álbuns/leitores de HQ
- ✅ Câmera com filtros/QR/documentos (`getUserMedia`, `Quil.camera`)
- ✅ Streaming local (servidor HTTP+HLS)
- ✅ Videochamada P2P (WebRTC com sinalização via `Quil.server`; STUN/TURN: internet)
- ✅ Gravar a tela com consentimento do Android (`Quil.screen.record`); ❌ transmitir a tela ao vivo
- ✅ Modelagem 3D, CAD paramétrico (JSCAD/OpenCascade-WASM 🟡), visualizadores GLB/STL, fatiadores 3D (🟡).

## 8.9 Sensores, hardware e IoT

- ✅ Bússola, nível/bolha, inclinômetro, sismógrafo/vibração, detector de metais (magnetômetro), barômetro/altímetro, luxímetro, detector de proximidade
- ✅ Pedômetro e contador de passos (`sensors.activity`)
- ✅ Monitor cardíaco (`sensors.body`, onde houver sensor)
- ✅ Rastreador de GPS/rotas/odômetro/mapas offline (PMTiles/MapLibre com Range)
- ✅ Painéis IoT (HTTP/WebSocket/MQTT-over-WS), Home Assistant, Node-RED/Shelly/Tasmota/ESPHome/Tuya local
- ✅ Controle de ESP32/Arduino/Raspberry Pi por Wi-Fi (HTTP/TCP/UDP/WebSocket)
- ✅ Wake-on-LAN, Art-Net/DMX/OSC/sACN (UDP), Modbus TCP, SNMP (UDP), RAW 9100 (impressoras/etiquetas/ESC-POS)
- ✅ Controle remoto de PC/TV/projetor via rede
- ✅ Câmeras IP (REST/MJPEG via `Quil.http`)
- 🟡 mDNS/Bonjour/Chromecast/AirPlay (sem multicast: descubra por broadcast UDP/IP fixo)
- ✅ Bluetooth LE (testado com periférico virtual); 🟡 serial Bluetooth, USB/serial/OTG e NFC (hardware não validado); ❌ infravermelho
- 🟡 Gravar firmware por USB serial (biblioteca como esptool-js; não testado)
- ❌ ICMP ping (use TCP connect)
- 🟡 Tentativas em massa na rede são limitadas (60 conexões/10 s).

## 8.10 Redes, comunicação e automação

- ✅ Chats P2P/servidor local, mural de recados, walkie-talkie por rede local (WebRTC/WebSocket)
- ✅ Clientes de Matrix/Mastodon/Telegram/Discord/Slack (APIs HTTP/WebSocket) e bots (long-poll)
- ✅ Monitores de uptime/ping TCP/HTTP, painéis de status, medidores de latência
- ✅ Scrapers/crawlers de páginas e APIs (sem executar o JS do site)
- ✅ Webhooks → notificações, automações estilo IFTTT/n8n/Node-RED-lite em JS
- ✅ Gerenciadores de downloads/torrents via API de um cliente na LAN
- ✅ Clientes Jellyfin/Plex/Nextcloud/WebDAV/Syncthing/Home Assistant/Pi-hole/Docker API
- 🟡 Scanner de portas/dispositivos da LAN (limitado por taxa; só com `network.local`)
- ❌ Automação de OUTROS apps (macros, toque simulado, leitura de tela)
- ✅ Contatos e agenda do sistema (permissões); 🟡 discador e SMS preenchidos; ❌ ler SMS ou ligar sozinho
- ✅ VPN WireGuard (`Quil.vpn`); ❌ proxy do sistema e bloqueador de anúncios do sistema
- 🟡 Agendamentos aproximados, inclusive scripts isolados com o app fechado (`Quil.scheduler`); ❌ horário exato

## 8.11 Educação e ciência

- ✅ Simuladores de física/química/biologia/matemática (Canvas/WebGL)
- ✅ Calculadoras gráficas, CAS, álgebra simbólica (math.js/Pyodide)
- ✅ Quizzes, provas, flashcards, cursos offline com vídeos (pacote .quil)
- ✅ Linguagens de blocos (Blockly/Scratch-like), robótica por Wi-Fi
- ✅ Dicionários, enciclopédias e mapas offline
- ✅ Planetário/astronomia com sensores
- ✅ Coleta de dados de campo (sensores, GPS, câmera) com exportação CSV
- ✅ Estatística/visualização (D3/Chart.js/ECharts), notebooks
- ✅ Laboratórios com microfone/acelerômetro (osciloscópio de áudio, pêndulo).

## 8.12 Dados, finanças, saúde e viagem

- ✅ Dashboards e relatórios (SQL + gráficos)
- ✅ Controle de gastos, investimentos (cotações por API), simuladores de financiamento
- ✅ Carteiras/gerenciadores de chaves não-custodiais (cripto local; risco do usuário)
- ✅ Treinos, dietas, humor, sono (🟡 sem sensor de sono dedicado), medicação
- ✅ Diário de viagem, roteiros, mapas offline, conversores
- ✅ ETL local/limpeza de CSV
- ✅ Relatórios e planilhas exportados (XLSX/CSV/PDF)
- ✅ Conexão Saúde (Android 14+, `Quil.health`); ❌ Google Fit e Apple Health
- ❌ Pagamentos NFC/carteira do sistema.

## 8.13 Segurança, privacidade e arquivos

- ✅ Cofres criptografados (AES-GCM/Argon2), assinatura/verificação (WebCrypto, OpenPGP.js)
- ✅ Gerenciador de arquivos completo, buscador, renomeador em lote, deduplicador, visualizador hex, backup/sincronização por pasta, compactador (`storage.all`)
- ✅ Triturador seguro de arquivos (sobrescrever e apagar; em memória flash não há garantia)
- ✅ Auditoria local de hashes/integridade
- 🟡 "Limpadores de cache" (só o que o Android deixa o app ver)
- ❌ Antivírus/scanner de apps instalados, acesso a `/data` e `Android/data` de outros apps
- ❌ Root/ADB/mexer em configurações do sistema.

## 8.14 Interfaces e experiências do aparelho

- ✅ Quiosques/painéis dedicados (tela cheia, `keepOn`, `immersive`, orientação travada)
- ✅ Janelas flutuantes (`overlay`)
- ✅ Apps de voz (TTS + reconhecimento)
- ✅ Apps de câmera (visão computacional, QR, documentos)
- ✅ Apps com vibração/háptica
- ✅ Atalhos na tela inicial (o usuário fixa pelo Quil)
- ✅ Widgets na tela inicial (`Quil.widgets`); ❌ tela de bloqueio, blocos de configurações rápidas, acessibilidade, teclado (IME), launcher e proteção de tela.

## Resumo honesto dos limites

Veja `references/limitations.md` na skill: sem Python/Node nativos nem binários dentro do Quil (use Pyodide, WASM ou o Termux), sem WebXR, sem `SharedArrayBuffer`/WASM com threads, sem HID, sem áudio nativo, VPN só WireGuard, segundo plano e agendamentos limitados pelo Android.
