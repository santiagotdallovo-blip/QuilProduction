# Node.js nativo (`Quil.node` com `engine: 'native'`) — desde 4.4.0

Node.js 26.15.1 (compilação da Alpine com a musl; até a 4.12.0 era o 24.22.3) rodando no processador do aparelho, num **processo isolado** do Android. Não precisa de permissão nem do Linux interno.
Só em 64 bits (arm64-v8a, x86_64): confira antes.

```js
const e = await Quil.node.engines();       // {available, version, abi, translated, defaultEngine, reason}
if (!e.available) return aviso(e.reason);  // 32 bits: engine 'linux' (Quil.packages.install(['nodejs']))
const r = await Quil.node.run("console.log(require('os').cpus().length)", { args: ['a'], stdin: texto, timeout: 30000 });
// r = {ok, exitCode, stdout, stderr, timedOut, truncated, durationMs, engine: 'native'}
await Quil.node.run("const x = await Promise.resolve(42); console.log(x)", { module: true });   // ES module
await Quil.node.runTypeScript("const dobro = (n: number): number => n * 2; console.log(dobro(21))");
const soma = await Quil.node.call('console.log(JSON.stringify(INPUT.reduce((a, b) => a + b)))', [1, 2, 3]);
const p = await Quil.node.spawn("process.stdin.on('data', d => process.stdout.write(String(d).toUpperCase()))");
p.on('stdout', s => saida.textContent += s); await p.write('olá\n'); await p.end(); await p.done;   // p.kill()
```

## Qual motor escolher
| Precisa de | Motor |
|---|---|
| Lógica, JSON, `crypto`, `zlib`, `Intl`, `Buffer`, TypeScript sem compilar, ES modules | `native` (rápido, sem permissão) |
| Ler/gravar arquivos do app, chamar APIs HTTP | `native` com `require('quil')` e o `fetch` global (abaixo) |
| Pacotes do npm, servidor HTTP próprio, sockets, arquivos de um Linux de verdade | `linux` (permissão `linux`; emulado, mais lento) |
| Funcionar em aparelhos de 32 bits | `linux` |

Sem `engine`: apps que declaram `linux` ou `termux` continuam no Linux (como antes da 4.4); os demais usam o nativo.
`engine: 'auto'` usa o nativo se existir, senão o Linux. O resultado diz qual motor rodou (`r.engine`).

## O que o processo isolado NÃO tem
- **Nenhum arquivo gravável** e nenhum arquivo do app: `fs.writeFileSync('x')` falha. Use `quil.writeText`.
- **Nenhuma rede própria**: `net`, `http.request`, `dgram` e servidores falham. Use o `fetch` global (vai pelo Quil).
- **Sem npm**: `require` só acha os módulos internos do Node (e `quil`). Junte o código num arquivo só.
- `child_process` só alcança programas do Android (`/system/bin`), também isolados; a linha de comando deles fica
  visível a outros processos isolados (não passe segredos como argumento). O código e os `args` do app não aparecem.
- `runTypeScript` usa a remoção de tipos do Node: `enum`, `namespace` e parâmetros de construtor com modificador
  (TypeScript que gera código) dão erro.

## Módulo `quil` (dentro do Node)
Arquivos na **pasta privada do app** (a mesma de `Quil.fs`) e HTTP pela rede do Quil (sem CORS), com as permissões de
rede do app. As chamadas são síncronas (o processo espera a resposta do Quil). Em ES module use `globalThis.quil`.
```js
const quil = require('quil');
quil.writeText('saida/relatorio.txt', 'ok');            // cria as pastas
quil.appendText('log.txt', 'linha\n');
const dados = JSON.parse(quil.readText('entrada.json'));
const foto = quil.readBytes('foto.jpg');                 // Buffer, até 64 MB por chamada
quil.list('saida');      // [{name, isDir, size, mtime}]
quil.exists('x'); quil.stat('x'); quil.mkdir('d'); quil.remove('x'); quil.writeBytes('b.bin', buffer);
const r = await fetch('https://api.exemplo.com/v1', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ a: 1 }) });
console.log(r.status, await r.json());                  // Response padrão
try { quil.readText('../fora'); } catch (e) { console.log(e.code); }   // bad_path, not_found, permission_denied...
```
Sem a permissão de rede, `fetch` rejeita com `e.code === 'permission_denied'`; se o usuário ainda não decidiu, o Quil
pergunta e o programa espera.

## Limites
Código até 1 milhão de caracteres; `run` até 10 min e 8 MB de saída; `spawn` até 6 h; 2 programas Node por app ao
mesmo tempo (Android 8 e 9: 2 no aparelho inteiro); entrada até 8 MB por envio. O APK cresce cerca de 30 MB
comprimidos por arquitetura por causa do Node e dos dados do ICU (`Intl` completo).

## Testado
Emulador Android 17 x86_64: CommonJS, ES module, TypeScript, `crypto`, `zlib`, `Intl` pt-BR, entrada, código de saída,
rastro de erro em `/quil/main.js`, arquivos e HTTP pela ponte, permissão negada, isolamento (sem disco, sem rede, sem
pastas do Quil), tempo-limite, fluxo interativo, `kill`, caminho do Android 8/9 forçado e o texto do código invisível
a outros processos. **Não testado em aparelho físico nem nas bibliotecas ARM64.**
