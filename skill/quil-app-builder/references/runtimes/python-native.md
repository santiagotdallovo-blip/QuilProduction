# Python nativo (`Quil.python` com `engine: 'native'`) — desde 4.3.0

CPython 3.14.10 (pacote oficial de python.org) rodando no processador do aparelho, num **processo isolado** do Android.
Não precisa de permissão, de Termux nem do Linux interno. Só em 64 bits (arm64-v8a, x86_64): confira antes.

```js
const e = await Quil.python.engines();     // {available, version, abi, translated, defaultEngine, reason}
if (!e.available) return aviso(e.reason);  // 32 bits: use Quil.pyodide ou engine 'linux'
const r = await Quil.python.run(codigo, { engine: 'native', stdin: texto, args: ['a'], timeout: 30000 });
// r = {ok, exitCode, stdout, stderr, timedOut, truncated, durationMs, engine: 'native'}
const dados = await Quil.python.call('print(json.dumps(sum(INPUT)))', [1, 2, 3], { engine: 'native' });
const p = await Quil.python.spawn('for l in __import__("sys").stdin: print(l.upper(), end="")');
p.on('stdout', s => saida.textContent += s); await p.write('olá\n'); await p.end(); await p.done;   // p.kill()
```

## Qual motor escolher
| Precisa de | Motor |
|---|---|
| Cálculo, texto, JSON, CSV, SQLite em memória, regex, datas, `decimal`, `statistics`, hashes | `native` (rápido, sem permissão) |
| Ler/gravar arquivos do app, chamar APIs HTTP | `native` com o módulo `quil` (abaixo) |
| Pacotes do pip (numpy, pandas, requests...), arquivos e processos de um Linux de verdade | `linux` (permissão `linux`; emulado, bem mais lento) |
| Funcionar também em aparelhos de 32 bits | `Quil.pyodide` (na página) ou `linux` |

Sem `engine`: apps que declaram `linux` ou `termux` continuam no Linux (como antes da 4.3); os demais usam o nativo.
`engine: 'auto'` usa o nativo se existir, senão o Linux. O resultado diz qual motor rodou (`r.engine`).

## O que o processo isolado NÃO tem
- **Nenhum arquivo gravável** e nenhum arquivo do app: `open('x.txt', 'w')` falha. Use `quil.write_text` / `io.BytesIO`.
- **Nenhuma rede**: `socket`, `urllib`, `http.client` falham. Use `quil.fetch`.
- **Sem pip**: só a biblioteca padrão (sem `tkinter`, `idlelib`, `venv`, `ensurepip` e testes). `subprocess` só alcança
  programas do Android (`/system/bin`), também isolados.
- A linha de comando de programas externos (`subprocess`) fica visível a outros processos isolados: não passe segredos
  como argumento. O código e os `args` do app não aparecem (vão por descritor e ambiente).

## Módulo `quil` (dentro do Python)
Arquivos na **pasta privada do app** (a mesma de `Quil.fs`) e HTTP pela rede do Quil (sem CORS), com as permissões de
rede do app (`network.internet`, `network.local`...). Sem permissão, `quil.fetch` levanta `QuilError('permission_denied')`;
se o usuário ainda não decidiu, o Quil pergunta e o Python espera.
```python
import quil, json
quil.write_text('saida/relatorio.txt', 'ok')          # cria as pastas
quil.append_text('log.txt', 'linha\n')
dados = json.loads(quil.read_text('entrada.json'))
tudo = quil.read_bytes('foto.jpg')                    # até 64 MB por chamada
quil.listdir('saida')       # [{'name', 'isDir', 'size', 'mtime'}]
quil.exists('x'); quil.stat('x'); quil.mkdir('d'); quil.remove('x')
r = quil.fetch('https://api.exemplo.com/v1', method='POST', headers={'Content-Type': 'application/json'},
               body=json.dumps({'a': 1}), timeout=30)
r.status, r.ok, r.headers, r.content, r.text, r.json()
try:
    quil.read_text('../fora')
except quil.QuilError as e:
    print(e.code)   # bad_path, not_found, permission_denied, too_large...
```

## Limites
Código até 1 milhão de caracteres; `run` até 10 min e 8 MB de saída; `spawn` até 6 h; 2 programas por app ao mesmo
tempo (no Android 8 e 9, 2 no aparelho inteiro); entrada até 8 MB por envio; ~0,6 s para iniciar (medido no emulador).

## Testado
Emulador Android 17 x86_64 e as bibliotecas ARM64 no tradutor do emulador: biblioteca padrão, entrada, saída, código de
saída, traceback, arquivos e HTTP pela ponte, permissão negada, isolamento (sem disco, sem rede, sem pastas do Quil),
tempo-limite, fluxo interativo, `kill`, caminho do Android 8/9 forçado. **Não testado em aparelho físico.**
