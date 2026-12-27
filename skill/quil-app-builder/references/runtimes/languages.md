# Linguagens e ferramentas do Linux do Quil (permissão `linux` = máquina virtual; `termux` = Linux nativo)

Python e Node também rodam **nativos**, sem Linux e sem permissão: [python-native.md](python-native.md) e
[node-native.md](node-native.md). SSH/SFTP também é nativo (abaixo). Os nomes abaixo
funcionam na máquina virtual (o `Quil.packages` traduz para o Alpine) e no Linux nativo ([termux.md](termux.md)).

| Ferramenta | Pacotes | API |
|---|---|---|
| Python | `python` | `Quil.python` |
| Node.js / TypeScript | `nodejs` (ou `nodejs-lts`) | `Quil.node` |
| C/C++ | `clang` (WASM: + `lld`) | `Quil.compiler.c/cpp/wasm` |
| Rust / Go | `rust` / `golang` | `Quil.compiler.rust/go` |
| Git | `git` | `Quil.git` |
| SSH/SFTP | `openssh` | `Quil.ssh` |
| FFmpeg | `ffmpeg` | `Quil.ffmpeg` |
| OCR | `tesseract` | `Quil.ocr` |
| Ruby, PHP, Lua, Perl, Java, Go, Rust, R, Kotlin, TypeScript | `ruby`, `php`, `lua54`, `perl`, `openjdk-17`, `golang`, `rust`, `r-base`*, `kotlin` | `Quil.languages` (abaixo) |

\* os nomes são traduzidos para os da Alpine; o que ela não tem numa arquitetura dá `not_found` (confira com `pkg search`).

## Quil.languages (4.8.0): o mesmo contrato para qualquer linguagem
Uma API só para rodar código de bash, Python, Node, TypeScript, C, C++, Go, Rust, Java, Kotlin, Lua, Perl, Ruby, PHP e R
(R só na máquina virtual; Kotlin só no Linux nativo). Vale no **Linux nativo** (permissão `termux` + Modo de código confiável) e na
**máquina virtual** (permissão `linux`); sem nenhum dos dois: `unsupported`. Ela não cria poder novo: usa `Quil.linux.spawn` e
`Quil.packages`, com as permissões e confirmações deles (rede só com `network.internet`).
```js
const todas = await Quil.languages.list();                       // [{id, installed, version, supported, verified, packages}]
await Quil.languages.ensure('go');                               // instala se faltar (pede a confirmação do Quil); { install: false } só confere
const r = await Quil.languages.run('lua', 'print(io.read("a"):upper())', { stdin: 'oi', args: ['x'], timeout: 10000 });
// r = { ok, exitCode, signal, stdout, stderr, timedOut, cancelled, truncated, durationMs, engine, command, version }
const p = await Quil.languages.spawn('python', codigo, { onStdout: (t) => mostrar(t) });  // processo vivo: write/end/kill/done
```
O que o contrato garante, igual em todas as linguagens:
- **Entrada**: `stdin` inteiro (depois dele vem EOF, nunca fica esperando), `args` entregues sem interpretação do shell, `files` (outros arquivos da pasta) e `env`.
- **Saída**: `stdout`, `stderr` e `exitCode` separados; passou de 16 MB, `truncated: true`. Erro de sintaxe ou de compilação **não** vira exceção: sai no `stderr` com `exitCode` diferente de zero.
- **Eventos e fluxo**: `onStdout`/`onStderr` recebem o texto à medida que chega (medido: linhas de um programa Lua que dorme entre elas chegaram a ~1,1 s, ~2,2 s e ~3,4 s, sem esperar o fim).
- **Tempo limite e cancelamento**: `timeout` (padrão 60 s, máximo 30 min) e `signal` (AbortSignal) encerram o grupo de processos inteiro, filhos e netos incluídos (`timedOut` / `cancelled`). Medido: um programa com um processo filho dormindo, com `timeout: 4000`, terminou em ~4,0 s (`timedOut: true`, `exitCode` 137) e o filho já não existia; o cancelamento por AbortSignal também encerrou o filho (~4,1 s no teste); um sinal já cancelado nem começa (`cancelled`).
- **Limites** (`limits: { memoryMb, cpuSeconds, fileMb }`): impostos pelo sistema operacional. Medido no Linux nativo: 200 MB de alocação passam sem limite e morrem com `memoryMb: 96` (sinal 6); `cpuSeconds: 1` mata um laço em ~2,6 s; `fileMb: 1` mata o programa que escreve além de 1 MB (sinal 25). Node, TypeScript, Go e Java usam o limite do próprio runtime (`--max-old-space-size`, `GOMEMLIMIT`, `-Xmx`), porque `ulimit -v` não serve para quem reserva memória virtual de sobra.
- **Pasta própria**: cada execução roda em `~/quil/<app>/run/<token>`, apagada no fim (`keep: true` mantém). `offline: true` corta a rede só nessa execução (medido: o mesmo teste de rede deu 200 e depois 000).
- **Isolamento entre apps**: cada app usa o seu prefixo do Linux nativo; nada é compartilhado entre apps por cache.

### O que foi testado de verdade
Emulador Android 17 **x86_64**, Linux nativo, com instalação real dos pacotes (nada simulado):

| Linguagem | Resultado medido |
|---|---|
| bash | `args` sem passar pelo shell (`$1`), `stdout` e `stderr` separados e `exit 4` chega como `exitCode` 4 |
| Lua 5.4.9 | stdin, args, stderr e `exit 3` iguais ao contrato; 1ª execução 9,8 a 10,7 s (com instalação), 2ª 1,7 a 2,7 s (duas medições) |
| Perl 5.44 | idem; 1ª execução 16,6 a 18,2 s (com instalação), 2ª 1,5 a 1,8 s (duas medições) |
| Ruby, PHP | passaram no mesmo teste de contrato (stdin, args, stderr, `exit 3`) |
| TypeScript | roda no próprio Node (`--experimental-transform-types`): `42 2 a+b`, erro de sintaxe vira `SyntaxError` com exit 1, `memoryMb: 64` esgota o heap |
| C, C++ | clang 21.1.8 compila e executa; erro de compilação sai no `stderr` (`exitCode` 1); laço infinito cai no `timeout`; clang ocupa ~611 MB |
| Go | go1.27.5: compila com `go build` e executa o binário, então o `os.Exit(6)` do programa chega como `exitCode` 6 (o `go run` devolveria 1) |
| Java | OpenJDK 17.0.21.1, arquivo-fonte único; `System.exit(7)` chega como 7. Go + Java juntos ocupam ~1,1 GB (1,03 GiB) no prefixo do app |

Na **máquina virtual** (Alpine x86 sobre v86, permissão `linux`; teste inteiro em ~11 min, porque a CPU é emulada) rodaram Lua e Perl com o mesmo
contrato: `args`, `stdin`, `stderr` e código de saída (3 e 2) iguais aos do Linux nativo, laço infinito encerrado por `timeout: 4000`
(`timedOut`) e `sleep` cancelado por `AbortSignal` (`cancelled`), além do ciclo de dependências do apk (veja [dependencies.md](dependencies.md)).

**Não testado**: Rust, Kotlin e R (as receitas existem, mas nunca rodaram); Ruby, PHP, C, C++, Go e Java na máquina virtual; qualquer ARM64 real
(só x86_64); a execução de Python e Node **por `Quil.languages`** (Python e Node têm guias próprios e foram testados por lá). `list()` marca
`verified: true` só nas linguagens que rodaram por esta API num teste do projeto, e só no motor onde rodaram.

Custos para planejar: o primeiro uso instala (`pkg install` pede a confirmação do Quil e baixa de dezenas a centenas de MB; Go e Java
passam de 1 GiB). Python, Node, Git e um compilador C já vêm no Quil e instalam sem internet no Linux nativo (4.13.0).

## Python (motor linux)
Sem `engine`, apps que declaram `linux` usam este motor; passe `{ engine: 'native' }` para o nativo (mais rápido, sem
pip). O resultado diz o motor usado (`r.engine`).
```js
await Quil.python.install(['numpy']);                         // pip no venv do app (compilar pode exigir pkg install clang)
const r = await Quil.python.run('import sys; print(sys.argv[1:])', { args: ['a', 'b'] });
const soma = await Quil.python.call('print(json.dumps({"soma": sum(INPUT)}))', [1, 2, 3]);  // {soma: 6}
```
Para bibliotecas pesadas (numpy, pandas) prefira `pkg install python-numpy` quando existir.

## Node.js (motor linux)
Sem `engine`, apps que declaram `linux` usam este motor; `{ engine: 'native' }` usa o Node nativo (sem npm).
```js
await Quil.node.install(['express']);
await Quil.linux.services.start('web', 'cd ' + dir + ' && NODE_PATH="$HOME/quil/<id>/node/node_modules" node server.js');
await Quil.node.run('console.log(process.versions.node)');
await Quil.node.runTypeScript('const n: number = 2; console.log(n * 21)');
```

## Compiladores
```js
const r = await Quil.compiler.c('#include <stdio.h>\nint main(){puts("oi");}', { run: true });
r.ok ? mostrar(r.run.stdout) : mostrar(r.log);
```

## Git
```js
await Quil.git.clone('https://github.com/usuario/repo.git', dir, { depth: 1 });
await Quil.git.add(dir, '.');  await Quil.git.commit(dir, 'mudança');
await Quil.git.setCredentials({ host: 'github.com', username: 'u', token });   // cifrado no cofre do app
// só os comandos de Quil.git recebem o token; Quil.git.removeCredentials('github.com') esquece
await Quil.git.push(dir);
```
Sem Termux: isomorphic-git na página sobre `Quil.fs`.

## SSH e SFTP (4.4.0: nativos, sem Termux nem Linux)
Motor nativo (JSch dentro do Quil) para quem não declara `linux`/`termux`; permissão de rede do destino
(`network.local` para a rede de casa, `network.internet`, `network.loopback`). A chave privada fica no cofre do app e
nunca volta ao JavaScript; a chave do servidor é guardada no primeiro uso e conferida depois (`host_key_changed`).
```js
const { publicKey, fingerprint } = await Quil.ssh.keygen('servidor');   // ECDSA P-256; mostre a publicKey para o usuário autorizar
const alvo = { host: '192.168.0.10', user: 'pi', identity: 'servidor' };  // identity = NOME da chave
const r = await Quil.ssh.exec(alvo, 'uptime');                           // r.hostKey: 'SHA256:...' (confira com o usuário)
await Quil.ssh.upload(alvo, 'relatorio.pdf', '/home/pi/relatorio.pdf'); // arquivo da pasta privada do app
const itens = await Quil.ssh.list(alvo, '/home/pi');                    // [{name, isDir, size, mtime, permissions}]
await Quil.ssh.download(alvo, '/var/log/syslog', 'logs/syslog.txt');
const f = await Quil.ssh.forward(alvo, 15432, '127.0.0.1', 5432);      // network.server; f.close()
// fixe a chave esperada: { ...alvo, hostKey: 'SHA256:...' }; servidor reinstalado: Quil.ssh.forgetHost(host)
```
Testado contra o OpenSSH 10.3 do Linux interno (chave ed25519 do servidor, verificada pelo Quil). `{ engine: 'linux' }`
usa o `openssh` do Linux interno (identity = caminho do arquivo), como antes.
