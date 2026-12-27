# Modelos de linguagem, GPU e perfil do aparelho (Quil 4.0, `"minQuil": "4.0.0"`)

Sem permissões: usa só o aparelho e os arquivos do próprio app. Medidas abaixo: emulador x86_64 (Android 17);
celulares variam muito.

## Escolha o motor
| Tarefa | Use |
|---|---|
| Gerar texto, conversar, resumir, embeddings no aparelho | `Quil.llm` (GGUF, llama.cpp; CPU e, nos 64 bits, GPU Vulkan) |
| Classificar, detectar, modelos .onnx | `Quil.models` |
| Cálculo paralelo próprio (imagem, física, matrizes grandes) | `Quil.compute.vulkan.run` (GLSL 450 ou SPIR-V), `Quil.compute.gpu.run` (OpenGL ES 3.1), `Quil.compute.opencl.run` (se o aparelho tiver), Web Workers/WASM; `Quil.compute.route()` escolhe e explica |
| Modelo grande demais para o celular | `Quil.ai` com um servidor (peça rede e a chave ao usuário) |

## Perfil do aparelho
```js
const p = await Quil.hardware.profile();
// p.cpu {abis, cores, recommendedThreads, features:['asimd','asimddp','i8mm'...]}, p.memory, p.storage,
// p.cpu.clusters, p.vulkan (declarado; Quil.compute.vulkan.info() abre o driver de verdade), p.codecs,
// p.thermal {status, powerSave, batteryPercent}, p.npu (para NPU/DSP use Quil.compute.accelerators())
await Quil.hardware.watchThermal(t => { if (t.status !== 'none' && t.status !== 'light') reduzirCarga(); });
```
Ofereça "Exportar perfil" (`Quil.files.save(JSON.stringify(p))`) quando o usuário quiser que a IA gere uma versão
especializada. NPU/DSP: só diga que usou se `Quil.compute.accelerators().npuExecuted` for `true` (o Quil só afirma isso
depois de executar um modelo de teste no acelerador e conferir o resultado).

## Modelo de linguagem
O modelo é um arquivo `.gguf` na pasta do app: baixe (`Quil.download`, rede) ou peça ao usuário
(`Quil.files.pick` + `Quil.fs.write`). Um modelo carregado por app; em aparelhos de 32 bits o limite é 1 GB (não
testado em 32 bits). Confira sempre `maxModelBytes`.
```js
const info = await Quil.llm.info();            // {supported, maxModelBytes, recommendedThreads, models}
if (!info.supported) return aviso('Este processador não roda modelos de linguagem.');
const m = await Quil.llm.load('modelo.gguf', { contextSize: 2048 });   // threads automático
const r = await m.chat([{ role: 'system', content: 'Responda em português.' }, { role: 'user', content: pergunta }],
  { maxTokens: 300, temperature: 0.7, onToken: t => caixa.textContent += t, signal: parar.signal });
// r = {text, finishReason: 'stop'|'length'|'cancelled'|'timeout', promptTokens, tokens, firstTokenMs, tokensPerSecond}
await m.generate({ prompt: 'Era uma vez', stop: ['\n\n'] });
await m.tokenize('texto'); await m.close();

const e = await Quil.llm.load('modelo.gguf', { embeddings: true });
const v = await e.embed('frase');              // Float32Array normalizado (use produto escalar ou Quil.vector)
```
Medido com SmolLM2-135M Q4_K_M (105 MB): carga 0,3 s, ~90 tokens/s com 4 threads (com 6 threads caiu para ~20:
não force `threads`). Referência de tamanho: 0,5–1B Q4 para celulares comuns; 3B+ só em aparelhos com muita memória.
Erros: `unsupported`, `not_found`, `model_error`, `too_large`, `busy`, `timeout`, `sandbox_error` (memória).
Avise o usuário: modelos pequenos erram muito.

(4.12.0) **Antes de carregar**, pergunte se cabe; **para ler a resposta num programa**, peça JSON com esquema:
```js
const c = await Quil.llm.check('modelo.gguf');           // só lê o cabeçalho: {verdict: 'good'|'tight'|'no', message, needBytes, contextSize…}
if (c.verdict === 'no') return aviso(c.message);
const m = await Quil.llm.load('modelo.gguf', { contextSize: c.contextSize });
const r = await m.chat([{ role: 'user', content: 'Extraia nome e idade: Ana tem 31 anos.' }], { maxTokens: 120, temperature: 0,
  json: { type: 'object', properties: { nome: { type: 'string' }, idade: { type: 'integer' } }, required: ['nome', 'idade'] } });
r.json;                                                  // {nome: 'Ana', idade: 31}: a FORMA é garantida, o conteúdo não
```
`json_incomplete`: aumente `maxTokens`. Gramática própria: `{ grammar: textoGBNF }` (`Quil.llm.grammar(esquema)` mostra a gerada).
Conversas longas: mande a lista inteira de mensagens; o começo repetido é reaproveitado sozinho. Quanto o aparelho aguenta, para tudo
(IA, 3D, imagens): `(await Quil.hardware.tier()).choices` → `{quality, pixelRatio, fps, textureMax, threads, maxModelMb, contextSize}`.

## GPU (compute shader isolado)
OpenGL ES 3.1. O shader roda num processo separado; se travar ou derrubar o driver, só aquele processo cai.
```js
await Quil.compute.gpu.info();                 // {renderer, version, extensions, limites} ou erro unsupported
const dados = new Float32Array(1024 * 1024);
const r = await Quil.compute.gpu.run({
  shader: `#version 310 es
layout(local_size_x = 64) in;
layout(std430, binding = 0) buffer B { float v[]; };
void main() { uint i = gl_GlobalInvocationID.x; if (i < uint(v.length())) v[i] = sqrt(v[i]) * 2.0; }`,
  dispatch: [Math.ceil(dados.length / 64), 1, 1],
  buffers: [{ binding: 0, data: dados, read: true }], timeout: 30000
});
const saida = new Float32Array(r.outputs[0].buffer);   // r.computeMs, r.compileMs, r.renderer
```
Limites: 8 buffers, 128 MB no total, shader até 64 KB. **Os dados atravessam a ponte** (desde a 4.7 como bytes, sem
base64, quando o WebView aceita ArrayBuffer): para tarefas pequenas a CPU ganha. Medido no emulador (4.7.0, matmul
192×192, aquecido): CPU 16 ms, OpenGL ES 8 ms, Vulkan 13 ms. Meça no aparelho com `Quil.compute.benchmark()`.

```js
const c = await Quil.compute.matmul(a, b, m, k, n);            // 'auto': CPU até ~16 milhões de operações, senão GPU
await Quil.compute.matmul(a, b, m, k, n, { backend: 'gpu' });  // exige GPU: falha com unsupported, sem trocar escondido
const bench = await Quil.compute.benchmark({ size: 512 });     // mede CPU e GPU neste aparelho -> bench.best
```
Vulkan, OpenCL e NNAPI existem desde a 4.7 (seção abaixo); modelos .onnx na NPU/GPU, desde a 4.9 (última seção). QNN/Hexagon
(Qualcomm), ENN (Samsung) e NeuroPilot (MediaTek) **não são usados**: o Quil só informa se as bibliotecas existem no aparelho.

## Aceleração V5 (Quil 4.7, `"minQuil": "4.7.0"`)

```js
// LLM na GPU (Vulkan, 64 bits, Android 9+): 'auto' tenta a GPU e cai para a CPU; true exige a GPU
const m = await Quil.llm.load('modelo.gguf', { gpu: 'auto' });
console.log(m.info.backend, m.info.gpu);          // 'vulkan' + dispositivos, ou 'cpu' + motivo

// Vulkan Compute: GLSL 450 compilado no aparelho (com cache), buffers nos bindings 0..n-1
const r = await Quil.compute.vulkan.run({
  glsl: '#version 450\nlayout(local_size_x=64) in;\nlayout(std430,binding=0) buffer B{uint v[];};\n' +
        'layout(push_constant) uniform P{uint n;} pc;\nvoid main(){uint i=gl_GlobalInvocationID.x; if(i<pc.n) v[i]*=2u;}',
  dispatch: [Math.ceil(n / 64), 1, 1], push: new Uint32Array([n]), buffers: [{ data: dados, read: true }],
});
const saida = new Uint32Array(r.outputs[0].buffer, r.outputs[0].byteOffset, n);

// OpenCL do fabricante (quando existir; senão erro unsupported)
const info = await Quil.compute.opencl.info();

// NPU/DSP: o que o Android declara e se um modelo de teste executou de verdade em cada acelerador
const acc = await Quil.compute.accelerators();   // acc.npuExecuted só é true com execução conferida

// Roteador: escolhe e explica (usa a medição salva por Quil.compute.benchmark())
await Quil.compute.benchmark({ size: 384 });
const rota = await Quil.compute.route({ m: 1024, k: 1024, n: 1024 });   // {backend, reason, measured}
```

- Dados grandes vão e voltam como bytes (quadros binários da ponte), sem base64: mande `Uint8Array`/`Float32Array` direto.
- Tudo de GPU roda num processo isolado; um shader que trave é encerrado pelo `timeout` sem derrubar o app.
- Medidas do emulador não valem para celular: meça no aparelho com `Quil.compute.benchmark()`.
- QNN/Hexagon (Qualcomm), ENN (Samsung), NeuroPilot (MediaTek): `accelerators().vendorSdks.present` só diz se as
  bibliotecas existem; o Quil não as usa (`accelerators().qnn.reason` explica).

## Modelos .onnx na NPU, no DSP e na GPU (Quil 4.9, `"minQuil": "4.9.0"`)

```js
// o relatório do aparelho: provedores do ONNX Runtime, o NNAPI, e a recomendação (por disponibilidade e prova, não por velocidade)
const acc = await Quil.compute.accelerators();
acc.ort.providers;            // ['CPUExecutionProvider', 'NnapiExecutionProvider', 'XnnpackExecutionProvider', 'WebGpuExecutionProvider']
acc.recommendation;           // {modelInference: 'nnapi'|'xnnpack'|'cpu', why, note}
acc.qnn.usableByQuil;         // false: o runtime embutido não tem o provedor QNN

// cpu (padrão) e xnnpack (CPU otimizada) rodam ISOLADOS. nnapi roda num processo SEM isolamento e exige a permissão accelerator.
const m = await Quil.models.load('modelo.onnx', { accelerator: 'xnnpack' });
const saida = await m.run({ X: { data: x, dims: [1, 64] } });     // saida.Y.data etc.: TODAS as saídas do modelo, mesmo uma chamada "_meta"
Quil.models.timing(saida);    // {ms, runMs} (4.10.0): runMs é só a inferência no ONNX Runtime. Nunca colide com uma saída
m.accelerator;                // {requested, effective, isolated, npuOnly, fallbacks:[{tried, reason}]}
await m.report();             // em que provedor cada nó rodou: só o 'nnapi' mede (o processo isolado não tem onde gravar o perfil)
```

- **Meça antes de escolher (4.13.0).** `const q = await Quil.models.qualify('modelo.onnx', { runs: 30, npu: true })` roda o modelo em cada caminho deste
  aparelho e devolve `q.best`, `q.why` e, por caminho, os cinco estados (`requested`, `available`, `loaded`, `executed`, `fallback`), mediana, p95,
  memória, operadores e se a saída bate com a da CPU (`withinTolerance`). A escolha fica guardada e o `'auto'` passa a usá-la. Faça uma vez, na
  primeira abertura, com aviso na tela.
- `'auto'` **nunca pergunta**: usa a escolha medida; sem medição, o NNAPI só se a permissão `accelerator` JÁ estiver em Permitir e a sonda tiver provado um
  dispositivo NPU/GPU (`npu_executed` ou `gpu_executed`); senão XNNPACK; senão CPU. `accelerator.fallbacks` diz o que foi
  tentado e por que não valeu. Um pedido explícito (`'nnapi'`, `'xnnpack'`) nunca recua escondido: falha com o erro real.
- **NPU só se afirma com prova.** `report().verdict` diz o que o perfil prova. O perfil mostra o PROVEDOR do ONNX Runtime de
  cada nó, não o dispositivo: o NNAPI não informa qual dispositivo executou o quê. Medido no emulador (só a referência em
  CPU do NNAPI), um nó foi atribuído ao NNAPI **mesmo com `npuOnly`** — então `npuOnly` não garante nada sozinho. Só diga que
  usou a NPU se `Quil.compute.accelerators().npuExecuted` for `true` e o veredito disser "compatível com NPU".
- **Acelerar nem sempre é mais rápido.** Medido no emulador x86_64 (MLP 64→64→64→10, mediana de 30 rodadas após
  aquecimento): CPU 0,054 ms, XNNPACK 0,046 ms, NNAPI (referência em CPU) 0,36 ms — o NNAPI foi ~7 vezes mais LENTO que a
  CPU. A primeira rodada de um modelo no NNAPI inclui a compilação do grafo. Meça o seu modelo no aparelho.
- Permissão `accelerator` (alto risco): o NNAPI cai em processo isolado, então o modelo roda com a identidade do Quil. Peça-a
  só se a NPU compensar e só carregue modelos em que confia. Se o driver do fabricante derrubar o processo, os modelos
  acelerados de todos os apps se encerram (o Quil e os modelos isolados continuam).
- O ONNX Runtime embutido também traz o provedor WebGPU, mas ele **não está integrado**: no emulador nenhum dispositivo de
  GPU foi enumerado por ele (`acc.ort.epDevices`). Para GPU use Vulkan/OpenGL ES (`Quil.compute`) ou `Quil.llm` com `gpu`.
- Erros: `permission_denied` (nnapi sem a permissão), `bad_args` (accelerator inválido, ou npuOnly/fp16/nchw fora do nnapi/auto).