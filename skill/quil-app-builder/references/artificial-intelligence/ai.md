# Inteligência artificial

## Caminhos
0. **Nativo no Quil:** `Quil.llm` (modelos GGUF, llama.cpp, em processo isolado; CPU e, nos 64 bits, GPU Vulkan com
   `{ gpu: 'auto' }`), `Quil.models` (ONNX em processo isolado), `Quil.ocr` (Tesseract) e `Quil.compute` (Vulkan,
   OpenGL ES, OpenCL, NPU quando houver). Veja [runtimes/embedded](../runtimes/embedded.md) e
   [llm-compute](llm-compute.md). É o caminho mais simples: sem rede e sem permissão.
1. **Na página (offline após instalar):** transformers.js, onnxruntime-web, TensorFlow.js, MediaPipe, whisper/llama em
   WASM, WebGPU quando houver. Modelos em `Quil.fs` (baixe com `Quil.download`, confira sha256) servidos em
   `/_quil/data/…`. Conte com uma thread só (várias só com `"threads": true` num WebView que aceite): modelos pequenos/médios. Rode em Web Worker.
2. **Servidor de modelo no Linux do Quil:** `llama-server` ou Ollama instalados com `Quil.packages` (só se o repositório
   tiver o pacote: confira com `Quil.packages.search`), servidos em `127.0.0.1` e usados por `Quil.ai.client`
   (`network.loopback`). Só vale a pena quando `Quil.llm` não atende. O app Termux nunca é necessário.
3. **Rede local ou nuvem:** qualquer API compatível com OpenAI (LM Studio, Ollama ou Unsloth Studio no computador; provedores na nuvem).

```js
// 0) nativo: arquivo .gguf na pasta do app (CPU; 'auto' usa a GPU Vulkan quando houver)
const modelo = await Quil.llm.load('modelo.gguf', { gpu: 'auto' });
const resposta = await modelo.chat([{ role: 'user', content: pergunta }], { maxTokens: 300 });

// 2) llama-server no Linux do Quil (instalado com Quil.packages, se o repositório tiver o pacote)
await Quil.linux.services.start('llm', 'llama-server -m ~/modelos/modelo.gguf --host 127.0.0.1 --port 8080');
const local = Quil.ai.client({ baseUrl: 'http://127.0.0.1:8080/v1' });     // network.loopback

// 3) nuvem: chave do usuário no cofre
await Quil.secrets.set('llmKey', campo.value);
const ia = Quil.ai.client({ baseUrl: 'https://api.provedor.com/v1', apiKeySecret: 'llmKey', model: 'nome-do-modelo' });

const ctrl = new AbortController();
await ia.chat([{ role: 'user', content: pergunta }], { onToken: t => saida.textContent += t, signal: ctrl.signal });
const [vetor] = await ia.embed('texto');                                  // + Quil.vector = RAG
```
O formato exato (cabeçalhos, nomes de modelo) é do provedor; APIs fora do padrão OpenAI: use `Quil.http` direto.

## Voz e visão
`Quil.speech.listen` (fala→texto do aparelho), `Quil.tts.speak`, OCR nativo offline:
```js
const r = await Quil.ocr.recognize('nota.jpg', { lang: 'por', words: true });   // r.text, r.confidence, r.words
```
`Quil.camera.scan/decode` para QR e códigos de barras; `Quil.models`, MediaPipe ou onnxruntime-web para
detecção/segmentação.

## Seja honesto
Diga o tamanho do modelo, memória necessária e velocidade esperada; meça no aparelho; ofereça um modelo menor.
