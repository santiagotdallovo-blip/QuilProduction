# Auditoria do Quil Production (v0.6.0 → v2.0.0)

Lista de **erros, bugs e inconsistências** encontrados e o que foi feito com cada um. Três fontes:
(1) leitura do código antes da V2, (2) testes unitários escritos durante a V2, (3) testes **no aparelho** (emulador Android 17,
WebView Chrome 157) com a bateria `exemplos/v2/*`. Cada item diz como foi verificado. Nada aqui é suposição: o que não foi
verificado está na seção "Não verificado".

Legenda: **[corrigido]** · **[removido]** (o recurso não funciona na plataforma) · **[documentado]** (limite real, dito ao usuário/LLM) · **[aberto]**.

## 1. Achados da leitura do código (antes de construir a V2)

| # | Onde | Problema | Impacto | Estado |
|---|---|---|---|---|
| A1 | `QuilWebViewClient.shouldOverrideUrlLoading` | comparava o host do app com `==` (diferencia maiúsculas) | uma URL do próprio app em MAIÚSCULAS era tratada como "externa" | **[corrigido]** compara em minúsculas (sem teste no aparelho) |
| A2 | `QuilWebViewClient` / `openExternal` | `http://<id>.invalid` (esquema errado do próprio host) caía no caminho "externo" e abria o navegador num host que nunca resolve | toque morto, confuso | **[corrigido]** reescreve para https; hosts `.invalid` nunca abrem fora (sem teste no aparelho) |
| A3 | `NativeHttp` (redirecionamento) | ao seguir um redirecionamento para OUTRA origem só `Authorization` era removido; `Cookie`, `X-Api-Key`, `*-Token`, `*-Secret` vazavam | vazamento de credencial para terceiro | **[corrigido]** `isCredentialHeader`; teste `NetworkTest` |
| A4 | Revogar/conceder permissão com o app aberto | CSP e Permissions-Policy só mudam ao recarregar a página | permissão dada/tirada no meio da execução só valia na próxima carga | **[documentado]** (Detalhes avisa; chamadas do SDK valem na hora) |
| A5 | `AppRegistry.get` | cai em `runBlocking(dao)` quando o app não está na foto; podia ser chamado na thread principal | risco pequeno de ANR | **[documentado]** só acontece em app recém-instalado; o caminho normal é a foto em memória |
| A6 | `SDK_VERSION` (Kotlin) × `VERSION` (JS) | duas constantes sem teste de igualdade | podiam divergir | **[corrigido]** `SkillTest.skillAndSdkVersionsMatch` |
| A7 | Servir arquivos | sem Range, sem índice de pasta, sem vários arquivos, sem Service Worker | sem vídeo/áudio com seek, sem WASM grande, sem sites | **[corrigido]** pacote `.quil`, Range, índice, SPA, Service Worker |
| A8 | Permissões | decisão só na importação (liga/desliga); sem "perguntar ao usar" | pedido da V2 | **[corrigido]** três estados + diálogo na hora |

## 2. Achados pelos testes unitários da V2 (109 testes)

| # | Problema | Como apareceu | Correção |
|---|---|---|---|
| B1 | `ConcurrentHashMap.keys.toList()` (Kotlin) pode lançar `NoSuchElementException` se um item sai entre o `size` e o iterador | `MiniServerTest` (corrida no desligamento do servidor) | `ArrayList(coleção)` em `MiniServer.close` e `StreamHub.closeAll` **[corrigido]** |
| B2 | `ZipOutputStream` do Java não cria entradas repetidas (o teste de "nome duplicado" não rodava) | `BundleExtractorTest` | o teste fabrica o zip trocando bytes do nome **[corrigido]** |
| B3 | Teste da skill quebrava a cada mudança de API | mudança de SDK | `SkillTest` agora cruza SDK × Kotlin × skill (nomes de método, namespaces, funções citadas, sensores, versão, exemplos de manifesto) **[corrigido]** |

## 3. Achados pelos testes NO APARELHO (emulador Android 17, WebView Chrome 157)

| # | Problema | Evidência | Correção |
|---|---|---|---|
| C1 | **`NetworkOnMainThreadException`** em `server.ws.send`/`broadcast`/`close`: o dispatcher roda na thread principal e a escrita no soquete é bloqueante | log `QuilBridge: falha em server.ws.send`; WebSocket sem resposta | toda E/S bloqueante agora em `Dispatchers.IO` (também `stream.close` e `sql.close`) **[corrigido]**; teste do eco WebSocket passa |
| C2 | **`sql.exec` devolvia `changes = 0` após INSERT** (o `SELECT changes()` caía em outra conexão do pool, modo WAL) | diagnóstico: `esperado: 0 !== 1` | o INSERT roda numa transação que fixa a conexão primária **[corrigido]** |
| C3 | **Limite de bancos abertos (16) não era aplicado** (`MAX_DBS` existia, nada o usava): 20 bancos abriam | diagnóstico "17º banco": abriu 20 | `StreamHub.countPrefix("db")` **[corrigido]** |
| C4 | **FTS5 não existe no SQLite do Android** (só FTS3/FTS4). A documentação prometia FTS5 | `no such module: fts5` | skill, catálogo e teste corrigidos para FTS4; JSON1 confirmado **[corrigido]** |
| C5 | **Range em `shouldInterceptRequest`**: o Chromium pula o começo do fluxo SOZINHO (por `skip()`); a 1ª implementação também pulava, devolvendo bytes errados (`bytes=1-2` de "abc" → "c"; arquivos grandes → "Failed to fetch") | sondas CDP (`dbg3.js`) | fluxo do início até o fim do trecho + 206/Content-Range nossos + `LimitedInputStream.skip` contando no limite **[corrigido]**; teste unitário e teste no aparelho |
| C6 | **Isolamento COOP/COEP (SharedArrayBuffer, WASM com threads) NÃO funciona no WebView do Android**: com os cabeçalhos presentes, `crossOriginIsolated=false` e `SharedArrayBuffer` indefinido | sonda CDP: cabeçalhos presentes, `typeof SharedArrayBuffer === 'undefined'` | **[removido]** o campo `isolation` do manifesto, a coluna do banco e os cabeçalhos; a skill avisa o limite |
| C7 | `Quil.http.fetch('http://site-publico')` **pedia permissão de Internet e só depois** recusava por "cleartext" | leitura do fluxo no diagnóstico | recusa ANTES de perguntar (`cleartext_blocked`) **[corrigido]** |
| C8 | `tcp.listen` aceitava portas < 1024 (falharia ao abrir, sem root, com erro confuso) | revisão | só 1024–65535 (ou 0) **[corrigido]** |
| C9 | Fetch do WebView para um Range inicial além do fim falha ("Failed to fetch") em vez de 416 | sonda `bytes=50-` | **[documentado]** (comportamento do Chromium para fluxos interceptados) |
| C10 | **`Quil.server.start({root, onrequest})` nunca chamava `onrequest`**: `dynamic` só ligava sem `root`; o CRM de exemplo respondia 404/405 em toda rota da API (a própria skill ensinava esse uso) | teste do CRM do PC: POST → 405 | o SDK liga `dynamic` quando há `onrequest` **[corrigido]**; skill ajustada |
| C11 | Arquivos de texto servidos pelo MiniServer saíam sem `charset` (acentos viram lixo em navegadores que adivinham) | `content-type: text/html` | texto sai com `; charset=utf-8` **[corrigido]** |
| C12 | Detalhes escondia permissões que o usuário JÁ decidiu no diálogo mas o app não declarou (câmera/microfone aparecia só no ícone da grade) | tela de Detalhes do pacote de teste | o que tem decisão aparece em cima, com o seletor de 3 estados **[corrigido]** |
| C13 | Cartão da grade dizia "🔒 sem permissões" para app que declara permissões e passou a PERGUNTAR | grade com o app "Rede local" | "pergunta ao usar" **[corrigido]** |
| C14 | Uma resposta antiga "só desta vez" podia contradizer uma decisão permanente mudada nos Detalhes com o app aberto | revisão do `PermissionGate` | a decisão permanente sempre vence; as temporárias só valem em "perguntar" **[corrigido]** |
| C15 | `storage.all` no Android 10 (sem "Acesso a todos os arquivos") liberaria `/storage` sem checagem nenhuma | lint `InlinedApi` + revisão | recusa com `android_too_old` abaixo do Android 11 **[corrigido]** |
| C16 | O build debug não instalava ao lado do release (mesma chave diferente) | `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | `applicationIdSuffix ".debug"` **[corrigido]** |

## 4. Decisões de segurança revisadas durante a V2

| # | Tema | Decisão |
|---|---|---|
| D1 | Consentimento | 3 estados por permissão (permitir/perguntar/negar); importação NÃO concede nada sozinha; uso sem declarar também pergunta, com aviso |
| D2 | Rede da página em "perguntar" | CSP "só https": cada pedido passa pelo Quil e o primeiro abre o diálogo; WebSocket/EventSource/http da PÁGINA ficam bloqueados até a permissão ser dada (o SDK `Quil.ws`/`Quil.http` pergunta sozinho) |
| D3 | Destino de rede | classe do endereço decide a permissão (internet pública × rede local); loopback, multicast e faixas reservadas nunca; DNS conferido contra rebinding; sockets conectam direto ao IP já conferido |
| D4 | Servidor no aparelho | portas 1024–65535, só LAN + próprio aparelho por padrão, `token` opcional (cookie `HttpOnly; SameSite=Strict`), CORS desligado, `Origin` do WebSocket = mesmo host, limites de conexões/WS/requisições por IP/corpo/cabeçalhos, anti request smuggling |
| D5 | SQLite | `SqlGuard` bloqueia ATTACH/DETACH/load_extension/VACUUM INTO/PRAGMAs perigosos e múltiplos comandos |
| D6 | Arquivos | `scope:'private'` sem permissão (pasta do app); `scope:'all'` exige `storage.all` + "Acesso a todos os arquivos" do Android, só `/storage/...`, raiz protegida contra apagar/mover |
| D7 | Pacotes | extração com defesa de zip-slip, bomba de descompressão (contada nos bytes REAIS), nomes duplicados, espaço livre; links simbólicos nunca criados |
| D8 | Handles | `files.read/write/finish/close` valem só para handles criados por chamadas com permissão; o handle é a capacidade |
| D9 | Permissão "só desta vez" | vale até fechar o app; a decisão permanente (Detalhes) sempre vence a temporária |
| D10 | Limites de recurso | 48 canais abertos, 16 bancos, 60 conexões novas/10 s, 5 aberturas de link/min |

## 5. Não verificado (dito com honestidade)

- **Gamepad físico**, Bluetooth e USB OTG: o emulador não tem; a Gamepad API é padrão do WebView.
- **Sensores do corpo/passos** (`heart_rate`, `step_*`): o emulador expõe o acelerômetro e outros, mas sem dados reais de saúde.
- **Servidor acessado por OUTRO aparelho na rede**: testado por `adb forward` e pelo próprio emulador (IP 10.0.2.15); não por um segundo celular.
- **Desempenho** de WASM/IA/jogos pesados em aparelhos reais; **bateria** com servidor em segundo plano por horas.
- **Cloudflared embutido**: NÃO existe no Quil (limite declarado); túneis rodam fora do app (Termux, roteador) apontando para a porta do servidor.
- **Bluetooth/BLE, USB, serial, NFC, MIDI, WebXR**: fora do alcance do WebView/SDK (declarado na skill).
