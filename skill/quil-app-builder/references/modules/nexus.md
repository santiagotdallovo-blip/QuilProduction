# Nexus: ferramentas de um app usadas por outro app (4.11.0)

Status: veja `Quil.capabilities()` (módulo `nexus`) e o que cada seção diz sobre limites. Permissão do chamador: `nexus`
(`Quil.nexus.exports()`, que mostra o que o próprio app oferece, não exige nenhuma). Feito para: um app de notas pedir OCR a outro app, sem abrir a tela dele.

## Como funciona (em uma linha por peça)
- O app que **oferece** declara as ferramentas em `quil.exports.json` (ou num bloco inerte do HTML). O Quil só as anuncia depois de
  conferir que o arquivo de `entry`, o `runtime` e o `handler` existem no pacote.
- O app que **usa** chama `Quil.nexus.invoke('imagem.ocr', input, { files })`. Se mais de um app oferece a ferramenta, **o Quil pergunta ao
  usuário qual usar**: ele nunca escolhe sozinho, nunca repete a chamada e nunca troca de provedor no meio.
- A ferramenta roda num **processo isolado** (Node ou Python nativos), sem abrir a tela do provedor, com as permissões do **provedor**.
  O chamador recebe só o resultado; o provedor recebe só a entrada e os arquivos que o chamador emprestou **naquela chamada**.
- O catálogo está sempre em dia: instalar, atualizar, revogar permissão, desligar ou remover um app muda a lista sem reiniciar nada
  (`Quil.nexus.watch`). Revogar no meio de uma chamada a interrompe com um erro claro e o resultado tardio é descartado.

## Oferecer uma ferramenta
`quil.exports.json` na raiz do pacote (esquema em `schemas/quil.exports.schema.json`):
```json
{
  "schemaVersion": 1,
  "tools": [{
    "id": "imagem.ocr",
    "version": "1.2.0",
    "title": "Reconhecer texto em imagem",
    "description": "Extrai o texto de uma imagem emprestada pelo chamador (português e inglês).",
    "entry": "tools/ocr.mjs",
    "handler": "extract",
    "runtime": "node",
    "inputSchema": { "type": "object", "required": ["imagem"], "properties": { "imagem": { "type": "string" }, "lang": { "type": "string", "enum": ["por", "eng", "por+eng"] } }, "additionalProperties": false },
    "outputSchema": { "type": "object", "required": ["text"], "properties": { "text": { "type": "string" }, "confidence": { "type": "number" } } },
    "effects": ["read_granted_file", "compute"],
    "network": false,
    "timeoutMs": 60000,
    "cost": { "kind": "local", "estimatedMs": 1500, "memoryMb": 120 },
    "languages": ["pt", "en"],
    "idempotent": true
  }]
}
```
| Campo | Regra |
|---|---|
| `id` | `dominio.acao` em minúsculas (`imagem.ocr`). Dois apps com o mesmo `id` oferecem a **mesma** ferramenta: o usuário escolhe quem atende. |
| `version` | Versionamento semântico. Mudar a **maior**, o esquema, os efeitos, a rede ou as permissões invalida a escolha do usuário (ele confirma de novo). |
| `entry`, `handler` | Arquivo do pacote e a função exportada; ou `#id` de um bloco `<script type="application/quil-tool" id="id">` no HTML (inerte: a página nunca o executa). |
| `runtime` | `node`, `python`, `js`, `wasm` e `shell` rodam (desde a 4.12.0 para `wasm` e `shell`; `js`, `wasm` e `shell` dentro do Node nativo isolado; veja as seções abaixo). Todos só em processadores de 64 bits (arm64-v8a, x86_64): num aparelho de 32 bits a ferramenta aparece como inválida, com o motivo. |
| `inputSchema`, `outputSchema` | JSON Schema: `type`, `properties`, `required`, `additionalProperties`, `items`, `enum`, `const`, mínimos e máximos, `anyOf`/`oneOf`/`allOf`. **Sem `$ref` nem `pattern`.** O Quil valida a entrada antes e a saída depois. |
| `effects` | Lista de textos. `read_*`, `write_private`, `compute*` e `none` não mudam nada fora da ferramenta; **qualquer outro** efeito é externo: nunca é repetido nem passa para outro provedor sozinho. |
| `network` | `true` se a ferramenta usa a internet (o provedor precisa de `network.internet` em Permitir). Um chamador sem rede só a usa com o aceite explícito do usuário; um app em modo offline estrito nunca. |
| `permissions` | Permissões do Quil que o **provedor** precisa ter em **Permitir** (o Quil não pergunta no meio de uma chamada: sem elas a ferramenta fica `blocked`). |
| `cost`, `locality` | `kind` local, network ou paid; tempo e memória estimados; para onde vão os dados (`device`, `lan`, `internet`). Aparecem na escolha do usuário. |
| `timeoutMs` | De 100 a 600000. O chamador pode pedir menos, nunca mais. |

Escrita da ferramenta (`tools/ocr.mjs`): `export async function extract(input, ctx)`:
```js module
export async function extract(input, ctx) {
  ctx.progress(0.1, 'lendo a imagem');
  const r = await ctx.ocr(input.imagem, { lang: input.lang || 'por' });   // input.imagem é o handle emprestado a ESTA chamada
  ctx.progress(1);
  return { text: r.text, confidence: r.confidence };
}
```
`ctx` (Node; no Python é o mesmo em minúsculas e com `_`):
- `ctx.call` — `{ id, tool, version, consumer: { name } }`.
- `ctx.progress(fração, texto)` — chega ao `onProgress` do chamador (até 10 por segundo).
- `ctx.file(handle)` — `{ name, size, mime, read(offset, length), readAll() }` do arquivo emprestado. Nunca há caminho nem Uri.
- `ctx.ocr(handleOuCaminho, { lang, psm, words })` — o OCR do Quil (Tesseract local; por e eng vêm no Quil).
- `ctx.invoke(ferramenta, entrada, { provider, files })` — chama a ferramenta de **outro** app e devolve o mesmo objeto de `Quil.nexus.invoke` (`{ output, provider, ... }`). Exige `nexus` em Permitir no provedor; ciclos terminam com `cycle`; até 3 apps na corrente.
- `ctx.quil` — a ponte crua: arquivos privados do próprio app (`readText`, `writeText`...) e `fetch` (só se `network: true`).

Em Python: `def extract(input, ctx): r = ctx.ocr(input["imagem"], lang="por"); return {"text": r["text"]}`.
Uma ferramenta que lança erro devolve `tool_failed` com a mensagem; uma que termina sem resultado também.

## Usar a ferramenta de outro app
Declare `"nexus"` em `permissions` do manifesto (o usuário decide). Depois:
```js
const { tools } = await Quil.nexus.list({ tool: 'imagem.ocr' });    // quem oferece, com status e motivo
const [foto] = await Quil.files.pick({ accept: 'image/*' });
const ctl = new AbortController();
const r = await Quil.nexus.invoke('imagem.ocr', { lang: 'por' }, {
  files: { imagem: foto },                 // campo do inputSchema -> arquivo emprestado só a esta chamada (ou { path: 'fotos/a.png' }, da pasta privada do app)
  signal: ctl.signal,                      // abortar cancela a chamada
  onProgress: (p) => console.log(p.fraction, p.text),
});
console.log(r.output.text, 'por', r.provider.name, r.ms, 'ms');
```
- Com **um** provedor ativo, o primeiro uso ainda pede o consentimento do usuário. Com **mais de um**, a lista aparece e nada vem marcado.
  O diálogo mostra app, versão, custo, para onde vão os dados, permissões usadas e o que já foi medido. "Sempre usar este app" guarda a escolha;
  sem marcar, vale até o app ser fechado.
- `Quil.nexus.choose('imagem.ocr')` pergunta de novo agora; `Quil.nexus.unbind('imagem.ocr')` desfaz a escolha; `Quil.nexus.bindings()` lista as escolhas.
- `Quil.nexus.watch(({ revision, changes }) => ...)` avisa quando o catálogo muda (`installed`, `updated`, `removed`, `revoked`, `granted`, `disabled`...).
- `Quil.nexus.history()` mostra as chamadas deste app; o histórico **continua** quando o provedor é atualizado (o id interno do app não muda).

### Erros (`QuilError.code`)
| code | quando |
|---|---|
| `permission_denied` | o chamador não tem `nexus`, ou o provedor perdeu a permissão `nexus` ao chamar outra ferramenta |
| `no_provider`, `provider_not_found`, `provider_unavailable` | ninguém oferece; o app pedido não oferece; está desligado, bloqueado ou inválido |
| `not_chosen` | o usuário cancelou a escolha (ou não há tela para perguntar: janela flutuante, app fechado) |
| `bad_input`, `bad_output` | a entrada ou a saída não confere com o contrato; saída vazia ou grande demais |
| `network_blocked` | a ferramenta usa a rede e o chamador não tem rede sem o seu aceite, ou está em modo offline estrito |
| `revoked`, `provider_gone`, `contract_changed` | durante a chamada: permissão revogada, ferramenta desligada, app removido ou contrato mudou |
| `cycle`, `depth_exceeded` | A chama B que chama A; mais de 3 apps na corrente |
| `busy`, `rate_limited`, `timeout`, `cancelled`, `too_large` | orçamento (2 por chamador, 3 por provedor, 6 no total), 40 por minuto, prazo, cancelamento, entrada acima de 8 MB |
| `tool_failed`, `unsupported_runtime`, `grant_invalid` | a ferramenta falhou; runtime sem execução; arquivo não emprestado a esta chamada |

## Limites e o que ainda não existe
- A publicação das ferramentas por MCP e o estado do Nexus no `.quilbackup` não existem nesta versão.
- `wasm` e `shell` rodam sem disco do app e sem rede (o contrato não pode pedir `network: true`); o prazo `timeoutMs` encerra um módulo ou script que não termina.
- No Android 8 e 9 só há 2 processos isolados ao mesmo tempo: a terceira chamada simultânea volta `busy`.
- A ferramenta enxerga a pasta privada do **provedor** e nada do chamador além do que ele emprestou. Não há pedido de permissão durante a chamada.
- A lista das ferramentas dos apps instalados só entra na skill exportada para uma IA fora do Quil se o usuário ligar "Incluir o catálogo na skill exportada" (Ferramentas dos apps). Ligado, o pacote .zip traz `references/nexus-catalogo-vivo.md` e `.json` com a `revision` do catálogo; é uma foto de quando foi exportado, nunca o código das ferramentas. A IA do próprio Quil consulta o catálogo de agora pela ferramenta `nexus_catalog`.
- Ao importar um app que oferece ferramentas, a tela de aprovação diz quais são (e se alguma usa a rede) antes de instalar.

## Ferramentas wasm (ABI quil-wasm/1, Quil 4.12.0)

O arquivo `.wasm` vai no pacote (não cabe num bloco do HTML) e roda no WebAssembly do Node nativo, no mesmo processo isolado das
ferramentas Node: sem disco, sem rede e com o prazo do contrato. Duas formas:

| Forma | `handler` | Entrada | Saída |
|---|---|---|---|
| Comando WASI (Rust `wasm32-wasip1`, C com wasi-libc, Go `GOOS=wasip1`) | `"_start"` | JSON na entrada padrão | JSON na saída padrão (o resto do texto não pode vir junto); código de saída ≠ 0 vira erro com a saída de erro |
| Função pura | o nome exportado | o Quil chama `quil_alloc(len)` e copia o JSON (UTF-8) para lá | o handler `(ptr, len) -> i64` devolve `(ptrSaida << 32) \| lenSaida`, JSON em UTF-8 |

O módulo precisa exportar `memory`. Pode importar só `wasi_snapshot_preview1.*` (argv = id da ferramenta, sem ambiente, relógio e
aleatório liberados; `path_open` e demais operações de arquivo devolvem `ENOTCAPABLE`) e `quil.progress(fraction: f64)`. Qualquer
outra importação é recusada pelo validador e pelo Quil. Exemplo de função pura em C (sem libc):

```c
// clang --target=wasm32 -O2 -nostdlib -Wl,--no-entry -o contar.wasm contar.c
__attribute__((import_module("quil"), import_name("progress"))) void progress(double f);
static unsigned char heap[65536]; static unsigned long top;
__attribute__((export_name("quil_alloc"))) void *quil_alloc(unsigned long n) { void *p = heap + top; top += (n + 7) & ~7UL; return p; }
static char out[] = "{\"ok\":true}";
__attribute__((export_name("contar"))) unsigned long long contar(const char *in, unsigned long n) {
  progress(1.0);
  return ((unsigned long long)(unsigned long)out << 32) | (sizeof out - 1);
}
```

## Ferramentas shell (Quil 4.12.0)

O script `.sh` vai no pacote (até 120 mil bytes; não cabe num bloco do HTML) e roda em `/system/bin/sh -c` (o mksh/toybox do
Android), filho do processo isolado da ferramenta: UID isolado, sem rede, sem os arquivos do app nem do aparelho, pasta atual
`/`, ambiente só com `PATH=/system/bin:/system/xbin`, `LANG`, `QUIL_TOOL` e `QUIL_HANDLER`. O prazo e o cancelamento matam o
grupo inteiro (o `sh` e os filhos dele).

- Entrada: o JSON chega na entrada padrão. `$1` = id da ferramenta, `$2` = `handler` (um rótulo livre, ex.: `main`).
- Saída: só JSON na saída padrão. Código de saída ≠ 0 vira erro `tool_failed` com o começo da saída de erro.
- Progresso: uma linha `quil-progress 0.5 texto` na saída de erro.
- Não há `jq`, `curl`, `python` nem pacotes: só os comandos do toybox do sistema. Para mais, use `node`/`python` ou o Linux
  nativo do app (permissão `termux`).

```sh
#!/system/bin/sh
# quil.exports.json: { "entry": "tools/contar.sh", "handler": "main", "runtime": "shell", ... }
entrada=$(cat)
echo "quil-progress 0.5 contando" >&2
printf '{"bytes":%s}\n' "$(printf %s "$entrada" | wc -c)"
```

