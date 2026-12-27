# Shell isolado e WebAssembly (sem Termux)

## `Quil.shell` (permissão `shell.sandbox`)
`sh` + utilitários do Android (toybox: ls, grep, sed, awk, sort, sha256sum, date, bc…) num processo isolado:
**sem** arquivos graváveis, **sem** rede, **sem** dados de apps. Entrada por `stdin`, saída por `stdout`.
```js
const r = await Quil.shell.exec('sort | uniq -c | sort -rn', { stdin: texto, timeout: 10000 });
if (!r.ok) mostrarErro(r.stderr);
const p = await Quil.shell.spawn('while read x; do echo "$x" | rev; done');
p.on('stdout', s => saida.textContent += s);
await p.write('quil\n');  await p.end();  await p.done;   // p.kill() encerra
```
Passe dados por stdin, nunca interpolando no comando.

**Segredos:** o Android deixa um processo isolado ver os argumentos dos programas que outros processos isolados (inclusive
de outros apps) estejam rodando. O Quil esconde o texto do seu comando, mas `grep MINHA_CHAVE` mostra a chave enquanto
roda: entregue valores sigilosos por `stdin` (`read chave`) e use-os só em comandos internos do `sh`.

No Android 14 o sistema fecha o `sh` dele a processos isolados; o Quil usa ali o próprio, igual, sem mudança no seu código
(até a 4.12.0, tudo aqui falhava nessa versão).

No Android 8 e 9 cabem no máximo 4 comandos isolados ao mesmo tempo no aparelho (erro `busy` além disso).

Para WASM **isolado** (fora da página), Python e TypeScript embutidos, veja [embedded](embedded.md).

## WebAssembly na própria página (sem permissão, funciona offline)
- Carregue `.wasm` do pacote: `WebAssembly.instantiateStreaming(fetch('/lib.wasm'), imports)`.
- Runtimes prontos: Pyodide (Python), ruby.wasm, wasmoon (Lua), php-wasm, WebR, sql.js, DuckDB-wasm, esbuild-wasm,
  TypeScript compiler, onnxruntime-web, transformers.js, ffmpeg.wasm (versão sem threads).
- Rode em Web Worker para não travar a interface; interrompa com `worker.terminate()` (limite de tempo).
- `SharedArrayBuffer` só com `"threads": true` (4.12.0) e WebView que aceite: teste `self.crossOriginIsolated` e tenha a versão sem threads.
- Compilar C para WASM no aparelho: `Quil.compiler.wasm` (Linux do Quil: clang + lld).
```js
const w = new Worker('/executa.js');            // o worker importa o runtime WASM
const t = setTimeout(() => { w.terminate(); mostrar('tempo esgotado'); }, 5000);
w.onmessage = e => { clearTimeout(t); mostrar(e.data); };
w.postMessage({ codigo });
```
