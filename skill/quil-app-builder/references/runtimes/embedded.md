# Processamento sem Termux: WASM isolado, Python e TypeScript embutidos, modelos ONNX, scripts agendados (3.5.0)

Use `"minQuil": "3.5.0"`.

## Isolado: `Quil.wasm` (sem permissão) — testado
Roda num processo separado do Android, sem DOM, sem rede, sem arquivos e sem a API Quil. Só recebe o que você passar.
```js
const s = await Quil.wasm.status();   // {supported, engine: 'webview' | 'node'}: com o WebView antigo, o Quil 4.13.0 usa o Node isolado dele (64 bits)
if (!s.supported) return aviso('Este aparelho não tem motor isolado');
const r = await Quil.wasm.run(bytesDoModulo, { args: ['prog', '-n', '3'], stdin: 'entrada\n',
  files: { 'dados.csv': { path: 'dados.csv' } }, timeout: 10000, memoryMb: 128 });
console.log(r.exitCode, r.stdout, r.files['saida.txt']);          // módulo WASI (_start)
const soma = (await Quil.wasm.run(bytes, { fn: 'add', fnArgs: [2, 40] })).result;   // função exportada
const x = (await Quil.wasm.script('return input.n * 2', { n: 21 })).result;          // JavaScript isolado
```
Erros: `timeout`, `memory_limit`, `script_error`, `too_large`, `unsupported`.

## Python embutido: `Quil.pyodide` — testado
Manifesto: `"runtimes": ["pyodide"]`. Offline, na própria página, só a biblioteca padrão (sem pip). Carrega em ~2 s no
emulador. Para pacotes nativos (numpy, pandas) use o Pyodide completo no seu pacote ou o Python nativo (`Quil.python`, motor `native`) e `pip` no Linux do Quil.
```js
const r = await Quil.pyodide.run('import statistics\nstatistics.mean(INPUT["v"])', { v: [1, 2, 3] });
const py = await Quil.pyodide.load({ stdout: t => log(t) });   // objeto do Pyodide (runPythonAsync...)
```
Rode cálculos longos num Web Worker seu; esta função usa a thread da página.

## TypeScript embutido: `Quil.ts` — testado
Manifesto: `"runtimes": ["typescript"]`. Transpila um arquivo (não checa tipos entre arquivos).
```js
const { js, diagnostics } = await Quil.ts.transpile(codigoTs);
if (diagnostics.length) mostrar(diagnostics);
const r = await Quil.wasm.script(js.replace('export default', 'return'), dados);   // execute o resultado isolado
```
`Quil.runtimes.list()` mostra versões e licenças (Pyodide MPL-2.0, TypeScript Apache-2.0).

## Sites antigos, Flash, React e programas de DOS (4.12.0) — testado no emulador
- **Flash (.swf):** `"runtimes": ["ruffle"]` (Ruffle 0.8.0, offline). `<embed>`/`<object>` com .swf passam a funcionar sozinhos; ou `Quil.runtimes.list()` traz
  a `url` para usar a API do Ruffle. ActionScript 3 ainda é parcial no próprio Ruffle.
- **React sem compilar:** `"runtimes": ["react"]` e `<script src="/_quil/runtime/react/react.js">` (define `React` e `ReactDOM` 18.3.1; `tailwind.js` fica
  na mesma pasta).
  Um `.jsx`/`.tsx` importado sozinho vira app com ele.
- **Site antigo:** `"legacy": true` no manifesto (veja [manifest.md](../manifest.md)). Sem manifesto, o Quil reconhece marcas da época e avisa.
- **.bat, .com e .exe de DOS, .img e .iso:** o botão Importar do Quil cria o app com o runtime `abridor` (interpretador de lote e FreeDOS 1.4 numa
  máquina virtual). **.exe de Windows não roda** no Android: o Quil explica e, se houver HTML dentro, importa o HTML.

O botão **Importar** aceita qualquer arquivo e decide pelo conteúdo, não pela extensão: HTML, zip, tar, gz, xz, 7z, MHTML, Markdown, imagem, áudio,
vídeo, PDF, SVG, JS, TS, Python, WASM, SQLite, CSV, JSON, .bat, DOS e discos.

## Scripts agendados com o app fechado — testado
```js
await Quil.scheduler.set('cotacao', { inMs: 3600e3, repeat: 3600e3,
  script: { code: 'const f = input.fetched[0]; const v = JSON.parse(f.body).valor;' +
                  'return { v, notify: v > input.data.alvo ? { title: "Alvo", body: String(v) } : undefined };',
            input: { alvo: 100 }, fetch: ['https://exemplo.com/cotacao.json'] } });
const ultimo = await Quil.scheduler.result('cotacao');
```
Permissões "Permitir sempre": `schedule`, as de rede dos endereços de `fetch` e `notifications` para avisar. Até 60 s,
64 MB, 5 endereços de 512 KB. Não é um serviço contínuo e não tem horário exato.

**Python ou Node agendados (4.4.0, sem Termux, só 64 bits):** `script.engine: 'python' | 'node'`. O código recebe
`INPUT` (o mesmo `{data, fetched, previous, now}`), usa o módulo `quil` (pasta privada do app; HTTP só com a permissão
de rede já em "Permitir" — com o app fechado o Quil não pergunta) e devolve o JSON da **última linha impressa**.
Até 3 min por disparo; falha (código de saída ≠ 0) vai para Feedback e Erros. [testado com a tela do app fechada]
```js
await Quil.scheduler.set('resumo', { inMs: 6 * 3600e3, repeat: 24 * 3600e3, script: { engine: 'python', input: { limite: 10 },
  code: 'import quil\nitens = json.loads(quil.read_text("itens.json"))\nquil.write_text("resumo.txt", str(len(itens)))\n' +
        'print(json.dumps({"total": len(itens), "notify": {"title": "Resumo", "body": f"{len(itens)} itens"} if len(itens) > INPUT["data"]["limite"] else None}))' } });
```

## Modelos de IA no aparelho: `Quil.models` (ONNX) — testado
```js
await (await Quil.download.start(url, { path: 'modelos/m.onnx', sha256 })).done;
const m = await Quil.models.load('modelos/m.onnx');          // processo isolado, até 2 modelos
const out = await m.run({ X: { data: new Float32Array([1, 1, 1]), dims: [1, 3] } });
out.Y.data;   // Float32Array
await m.close();
```
Não há tokenizador nem geração de texto: o app prepara os tensores. Saídas acima de 8 MB: `{ outputDir: 'saida' }`.
Para modelos generativos use `Quil.llm` (GGUF, llama.cpp, CPU ou GPU) ou bibliotecas WebAssembly.

## WebAssembly com várias threads
Sempre funciona: dividir o trabalho entre Web Workers (cada um com sua instância do módulo) e trocar `ArrayBuffer` por
`postMessage` com transferência: 4 Workers renderam 3,4 vezes no teste.

(4.12.0) `"threads": true` no manifesto pede `SharedArrayBuffer` só para este app. Depende do WebView do aparelho: teste
`self.crossOriginIsolated` ao abrir e escolha entre a versão com e sem threads do módulo. Ligado, recursos de outros sites
sem CORS podem deixar de carregar: traga-os no pacote. No emulador (WebView 145) o recurso não existe, então o caminho sem
threads é obrigatório.
